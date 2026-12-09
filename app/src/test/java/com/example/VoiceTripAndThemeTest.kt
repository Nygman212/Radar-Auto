package com.example

import android.content.Context
import android.location.Location
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.MapThemeResolver
import com.example.state.MapStyleMode
import com.example.state.RadarAppState
import com.example.state.RadarCommand
import com.example.state.TripSummary
import com.example.trip.TripSessionTracker
import com.example.trip.TripSummaryStore
import com.example.voice.VoiceCommandCoordinator
import com.example.voice.VoiceCommandParser
import com.example.voice.VoiceIntent
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceTripAndThemeTest {

    @Test
    fun `MapThemeResolver switches between light and dark based on headlights and time of day`() {
        val headlightsOnDay = MapThemeResolver.resolve(
            mode = MapStyleMode.AUTO,
            carHeadlightsDarkMode = true,
            hourOfDay = 13
        )
        assertTrue(headlightsOnDay.isDark)

        val nightNoHeadlightsSignal = MapThemeResolver.resolve(
            mode = MapStyleMode.AUTO,
            carHeadlightsDarkMode = false,
            hourOfDay = 22
        )
        assertTrue(nightNoHeadlightsSignal.isDark)

        val earlyMorning = MapThemeResolver.resolve(
            mode = MapStyleMode.AUTO,
            carHeadlightsDarkMode = false,
            hourOfDay = 5
        )
        assertTrue(earlyMorning.isDark)

        val daytime = MapThemeResolver.resolve(
            mode = MapStyleMode.AUTO,
            carHeadlightsDarkMode = false,
            hourOfDay = 14
        )
        assertFalse(daytime.isDark)

        val forcedLightAtNight = MapThemeResolver.resolve(
            mode = MapStyleMode.LIGHT,
            carHeadlightsDarkMode = true,
            hourOfDay = 23
        )
        assertFalse(forcedLightAtNight.isDark)

        val forcedDarkAtNoon = MapThemeResolver.resolve(
            mode = MapStyleMode.DARK,
            carHeadlightsDarkMode = false,
            hourOfDay = 12
        )
        assertTrue(forcedDarkAtNoon.isDark)
        val darkStack = MapThemeResolver.resolveTileStack(isDark = true, tomTomApiKeyOverride = "demo_key")
        val lightStack = MapThemeResolver.resolveTileStack(isDark = false, tomTomApiKeyOverride = "demo_key")
        assertEquals("TomTomBasicNight", darkStack.baseTileSource.name())
        assertEquals("TomTomBasicMain", lightStack.baseTileSource.name())
        assertTrue(MapThemeResolver.resolveTileStack(isDark = true, tomTomApiKeyOverride = null).requiresTomTomKey)
    }

    @Test
    fun `VoiceCommandParser maps driving commands and destination queries accurately`() {
        assertEquals(VoiceIntent.MuteRadar, VoiceCommandParser.parse("Mute Radar"))
        assertEquals(VoiceIntent.UnmuteRadar, VoiceCommandParser.parse("unmute r8"))
        assertEquals(VoiceIntent.UserMark, VoiceCommandParser.parse("drop user mark"))
        assertEquals(VoiceIntent.StopNavigation, VoiceCommandParser.parse("Stop navigation"))
        assertEquals(VoiceIntent.AiDriveBrief, VoiceCommandParser.parse("Brief me"))
        assertEquals(VoiceIntent.SaveTrip, VoiceCommandParser.parse("Save trip"))

        assertEquals(
            VoiceIntent.FindNearest("gas station"),
            VoiceCommandParser.parse("  Find   nearest gas station! ")
        )
        assertEquals(
            VoiceIntent.FindNearest("gas station"),
            VoiceCommandParser.parse("Find closest gas station")
        )
        assertEquals(
            VoiceIntent.FindNearest("Starbucks"),
            VoiceCommandParser.parse("Navigate to the nearest Starbucks")
        )
        assertEquals(
            VoiceIntent.AskCopilot("Any radar activity ahead"),
            VoiceCommandParser.parse("Any radar activity ahead")
        )
    }

    @Test
    fun `VoiceCommandCoordinator syncs Android Auto LiveData and executes Mute Radar command`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val audioManager = AlertAudioManager(context)
        val coordinator = VoiceCommandCoordinator(context, scope, audioManager)
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var silenceCalls = 0
        var detectorMuteCalls = 0
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { cmd ->
                if (cmd is RadarCommand.SilenceAudio) silenceCalls++
                if (cmd is RadarCommand.SendDetectorCommand &&
                    cmd.command == com.example.state.DetectorCommand.Mute
                ) {
                    detectorMuteCalls++
                }
            }
        }
        try {
            RadarAppState.unmuteFromQuickHook()
            RadarAppState.updateUnidenConnectionState(
                com.example.state.UnidenConnectionState.Connected(
                    deviceName = "Uniden R8",
                    deviceAddress = "AA:BB:CC:DD:EE:FF",
                    isMuted = false
                )
            )
            RadarAppState.updateActiveRadarAlert(
                com.example.state.UnidenAlert(
                    id = "voice_mute_k",
                    band = com.example.state.RadarBand.K,
                    frequencyGhz = 24.150,
                    signalBars = 4,
                    direction = com.example.state.RadarDirection.FRONT,
                    isMuted = false
                )
            )
            val initialSilenceCalls = silenceCalls
            val initialDetectorMuteCalls = detectorMuteCalls

            coordinator.handleTranscript("Mute Radar")
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue(RadarAppState.isInstantMuteActive())
            assertEquals(initialSilenceCalls + 1, silenceCalls)
            assertEquals(initialDetectorMuteCalls + 1, detectorMuteCalls)
            val voiceState = RadarAppState.voiceStateLiveData.value
            assertTrue(voiceState is VoiceListeningState.Executed)
            assertEquals("MUTED 30s", (voiceState as VoiceListeningState.Executed).feedback)
        } finally {
            RadarAppState.unmuteFromQuickHook()
            RadarAppState.updateActiveRadarAlert(null)
            RadarAppState.updateUnidenConnectionState(com.example.state.UnidenConnectionState.Disconnected)
            collectJob.cancel()
            collectorScope.cancel()
            coordinator.destroy()
            audioManager.shutdown()
        }
    }

    @Test
    fun `TripSessionTracker calculates distance, average speed, and deduplicates alerts`() {
        val tracker = TripSessionTracker()
        val startMs = 1_700_000_000_000L
        tracker.startSession(nowMs = startMs, destination = "Austin Downtown")

        // ~445 meters north per step (~0.004 deg lat) every 20 seconds -> ~49.7 mph
        var t = startMs
        for (i in 0..9) {
            val loc = Location("gps").apply {
                latitude = 30.2672 + (i * 0.004)
                longitude = -97.7431
                speed = 22.0f
            }
            tracker.onLocationSample(loc, t)
            t += 20_000L
        }

        // Same radar key within 15s cooldown counts once; 16s after last packet counts again; distinct key counts
        tracker.onRadarAlert("KA_FRONT_34720", startMs + 5_000L)
        tracker.onRadarAlert("KA_FRONT_34720", startMs + 10_000L)
        tracker.onRadarAlert("KA_FRONT_34720", startMs + 26_000L)
        tracker.onRadarAlert("LASER_FRONT", startMs + 28_000L)

        // Same SABRE ID deduplicates; new ID adds
        tracker.onSabreAlert("sabre-1", startMs + 12_000L)
        tracker.onSabreAlert("sabre-1", startMs + 30_000L)
        tracker.onSabreAlert("sabre-2", startMs + 35_000L)

        val summary = tracker.finishSession(nowMs = startMs + 180_000L)
        assertNotNull(summary)
        summary!!
        assertEquals("Austin Downtown", summary.destinationName)
        assertTrue(summary.distanceMiles > 1.0)
        assertTrue(summary.averageSpeedMph in 35.0..65.0)
        assertEquals(3, summary.radarAlertsCount)
        assertEquals(2, summary.hazardAlertsCount)
        assertEquals(5, summary.totalAlerts)
        assertNull(tracker.finishSession(nowMs = startMs + 90_000L))
    }

    @Test
    fun `TripSummaryStore serializes and persists trip summaries in DataStore`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = TripSummaryStore(context)
        store.clearHistory()

        val trip = TripSummary(
            id = "trip-101",
            startedAtMs = 1_700_000_000_000L,
            endedAtMs = 1_700_001_800_000L,
            distanceMiles = 24.6,
            averageSpeedMph = 49.2,
            maxSpeedMph = 71.5,
            radarAlertsCount = 3,
            hazardAlertsCount = 2,
            destinationName = "Shell Station"
        )

        val serialized = TripSummaryStore.serializeTrips(listOf(trip))
        val parsed = TripSummaryStore.deserializeTrips(serialized)
        assertEquals(listOf(trip), parsed)

        store.saveTrip(trip)
        val stored = store.tripHistoryFlow.first()
        assertEquals(1, stored.size)
        assertEquals("trip-101", stored.first().id)
        assertEquals("Shell Station", stored.first().destinationName)

        store.clearHistory()
        assertTrue(store.tripHistoryFlow.first().isEmpty())
    }
}
