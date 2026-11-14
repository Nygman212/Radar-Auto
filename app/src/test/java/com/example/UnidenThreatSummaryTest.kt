package com.example

import com.example.ai.RadarAiRepository
import com.example.service.UnidenThreatSummaryService
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.R8TelemetryRecord
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.voice.VoiceCommandParser
import com.example.voice.VoiceIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnidenThreatSummaryTest {

    @Test
    fun `RadarAppState coalesces burst hits and prunes stale R8 telemetry`() {
        RadarAppState.clearRecentR8Telemetry()
        val t0 = 1_700_000_000_000L

        val weakKa = UnidenAlert(
            id = "ka-1",
            band = RadarBand.KA,
            frequencyGhz = 34.720,
            signalBars = 2,
            direction = RadarDirection.FRONT,
            isMuted = false,
            timestampMs = t0
        )
        val strongerKaSameBurst = weakKa.copy(signalBars = 6, timestampMs = t0 + 1_500L)
        val laserHit = UnidenAlert(
            id = "laser-1",
            band = RadarBand.LASER,
            frequencyGhz = null,
            signalBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false,
            timestampMs = t0 + 8_000L
        )

        RadarAppState.recordRecentR8Telemetry(weakKa, 68.0, t0)
        RadarAppState.recordRecentR8Telemetry(strongerKaSameBurst, 69.0, t0 + 1_500L)
        RadarAppState.recordRecentR8Telemetry(laserHit, 67.0, t0 + 8_000L)

        val records = RadarAppState.recentR8Telemetry.value
        assertEquals(2, records.size)
        assertEquals(6, records[0].alert.signalBars)
        assertEquals(RadarBand.LASER, records[1].alert.band)

        // Recording an alert 15 minutes later prunes the older 10-minute-expired records
        val laterK = UnidenAlert(
            id = "k-later",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            signalBars = 3,
            direction = RadarDirection.SIDE,
            isMuted = true,
            timestampMs = t0 + 900_000L
        )
        RadarAppState.recordRecentR8Telemetry(laterK, 45.0, laterK.timestampMs)
        assertEquals(1, RadarAppState.recentR8Telemetry.value.size)
        assertEquals("k-later", RadarAppState.recentR8Telemetry.value.first().alert.id)
        RadarAppState.clearRecentR8Telemetry()
    }

    @Test
    fun `RadarAiRepository formats R8 telemetry prompt and parses threat summary JSON`() {
        val nowMs = 1_700_000_060_000L
        val record = R8TelemetryRecord(
            alert = UnidenAlert(
                id = "ka-hit",
                band = RadarBand.KA,
                frequencyGhz = 34.715,
                signalBars = 7,
                direction = RadarDirection.FRONT,
                isMuted = false,
                timestampMs = nowMs - 12_000L
            ),
            speedMph = 72.0,
            recordedAtMs = nowMs - 12_000L
        )

        val prompt = RadarAiRepository.buildR8TelemetryPrompt(
            records = listOf(record),
            r8State = UnidenConnectionState.Connected("Uniden R8", "AA:BB:CC:DD:EE:FF", isMuted = false),
            currentSpeedMph = 70.0,
            nowMs = nowMs
        )
        assertTrue(prompt.contains("12s ago"))
        assertTrue(prompt.contains("34.715 GHz"))
        assertTrue(prompt.contains("signal=7/8"))
        assertTrue(prompt.contains("dir=Front"))

        val parsed = RadarAiRepository.parseR8ThreatSummaryJson(
            rawJson = """
                {
                  "threatLevel": "high",
                  "headline": "Strong Front Ka Threat",
                  "spokenSummary": "High threat level. Strong Ka band at 34.7 gigahertz ahead. Reduce speed now.",
                  "recommendation": "Monitor front traffic closely."
                }
            """.trimIndent(),
            alertsAnalyzed = 1,
            nowMs = nowMs
        )
        assertEquals("HIGH", parsed.threatLevel)
        assertEquals("Strong Front Ka Threat", parsed.headline)
        assertTrue(parsed.spokenSummary.contains("34.7 gigahertz"))
        assertEquals(1, parsed.alertsAnalyzed)
    }

    @Test
    fun `UnidenThreatSummaryService enforces cooldown, mute, and severity thresholds`() {
        val t0 = 1_700_000_000_000L
        val settings = RadarHudSettings(autoAiR8ThreatSummary = true)

        val strongKa = UnidenAlert("ka", RadarBand.KA, 34.7, 5, direction = RadarDirection.FRONT, isMuted = false)
        val weakX = UnidenAlert("x", RadarBand.X, 10.525, 2, direction = RadarDirection.SIDE, isMuted = false)
        val mutedKa = strongKa.copy(isMuted = true)

        assertTrue(UnidenThreatSummaryService.shouldAutoTrigger(strongKa, t0, 0L, settings))
        assertFalse(UnidenThreatSummaryService.shouldAutoTrigger(weakX, t0, 0L, settings))
        assertFalse(UnidenThreatSummaryService.shouldAutoTrigger(mutedKa, t0, 0L, settings))
        assertFalse(UnidenThreatSummaryService.shouldAutoTrigger(strongKa, t0 + 30_000L, t0, settings))
        assertTrue(UnidenThreatSummaryService.shouldAutoTrigger(strongKa, t0 + 61_000L, t0, settings))
        assertFalse(
            UnidenThreatSummaryService.shouldAutoTrigger(
                strongKa,
                t0 + 120_000L,
                t0,
                settings.copy(autoAiR8ThreatSummary = false)
            )
        )
    }

    @Test
    fun `VoiceCommandParser maps threat summary phrases to SummarizeR8Threat`() {
        assertEquals(VoiceIntent.SummarizeR8Threat, VoiceCommandParser.parse("Threat summary"))
        assertEquals(VoiceIntent.SummarizeR8Threat, VoiceCommandParser.parse("Summarize radar alerts"))
        assertEquals(VoiceIntent.SummarizeR8Threat, VoiceCommandParser.parse("What is the radar threat level"))
    }
}
