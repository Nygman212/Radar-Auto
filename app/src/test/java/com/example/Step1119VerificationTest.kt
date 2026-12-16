package com.example

import com.example.auto.TopRightAlertHudView
import com.example.phone.formatCockpitLastHitSummary
import com.example.phone.isUnidenPhoneDetectorCapabilities
import com.example.phone.normalizePhoneLaserGunLabel
import com.example.phone.resolvePhoneLaserJammerActionLabel
import com.example.phone.shouldSuppressPhoneUnidenLaserMeterAndArrows
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.DetectorCapabilities
import com.example.state.LaserJammerState
import com.example.state.R8TelemetryRecord
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.UnidenAlert
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenPacketParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.charset.StandardCharsets

class Step1119VerificationTest {
    private fun ascii(text: String) = text.toByteArray(StandardCharsets.US_ASCII)

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAdapterCoordinator.resetMuteLatchForTest()
    }

    @After
    fun tearDown() {
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun testLaserField1Field5AndNonJammerUnmuted() {
        val alert = UnidenPacketParser.parseAlertPacket(ascii("1,01,LASER,8,127,1,0,1&0&0&0"))
            as UnidenPacketParser.ParsedR8Packet.Alert
        assertFalse(alert.alert.isMuted)
        assertFalse(alert.laserJammerConnected)
        assertEquals(LaserJammerState.NONE, alert.laserJammerState)
        assertEquals(1, alert.laserGunIdCode)
        assertEquals("LTI 20/20", alert.laserGunName)
        assertEquals(RadarDirection.UNKNOWN, alert.alert.direction)

        val field5Bogeys = UnidenPacketParser.parseNormalizedBogeyFrame(ascii("1,01,LASER,8,127,2,0,1&0&0&0"))
        assertEquals(1, field5Bogeys.size)
        assertEquals(2, field5Bogeys[0].laserGunIdCode)
        assertEquals("Stalker", field5Bogeys[0].laserGunName)
        assertEquals(RadarDirection.UNKNOWN, field5Bogeys[0].direction)

        val noGunFromField1 = UnidenPacketParser.parseNormalizedBogeyFrame(ascii("1,02,LASER,8,127,0,0,1&0&0&0"))
        assertNull(noGunFromField1[0].laserGunIdCode)
        assertNull(noGunFromField1[0].laserGunName)
        assertEquals("DragonEye", UnidenPacketParser.resolveLaserGunDisplayName("DE-DragonEye Compact"))
        assertEquals("LIDAR #16", UnidenPacketParser.resolveLaserGunDisplayName("16"))
        assertNull(UnidenPacketParser.resolveLaserGunDisplayName("0"))
        assertNull(UnidenPacketParser.resolveLaserGunDisplayName("   "))
    }

    @Test
    fun testLaserJammerPulseAutoDisarmReceiveOnlyAndRecovery() {
        val jamming = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,02,LASER,5,127,1,F,1,0&0&0&0"),
            capabilities = DetectorCapabilities.UNIDEN_R9
        ).single()
        assertEquals(LaserJammerState.JAMMING, jamming.laserJammerState)
        assertEquals(RadarDirection.UNKNOWN, jamming.direction)

        val autoDisarmed = UnidenPacketParser.parseAlertPacket(ascii("1,01,LASER,5,127,1,F,1,0&0&0&0"))
            as UnidenPacketParser.ParsedR8Packet.Alert
        assertEquals(LaserJammerState.DISARMED, autoDisarmed.laserJammerState)

        val receiveOnly = UnidenPacketParser.parseAlertPacket(ascii("1,01,LASER,5,127,1,F,1,-1&0&0&0"))
            as UnidenPacketParser.ParsedR8Packet.Alert
        assertEquals(LaserJammerState.RECEIVE_ONLY, receiveOnly.laserJammerState)

        RadarAppState.updateLaserJammerState(LaserJammerState.RECEIVE_ONLY)
        RadarAppState.clearTransientLaserJammerState()
        assertEquals(LaserJammerState.RECEIVE_ONLY, RadarAppState.laserJammerState.value)
        RadarAppState.updateLaserJammerState(LaserJammerState.JAMMING)
        RadarAppState.updateLaserJammerState(LaserJammerState.DISARMED)
        RadarAppState.clearTransientLaserJammerState()
        assertEquals(LaserJammerState.NONE, RadarAppState.laserJammerState.value)
    }

    @Test
    fun testResponse5987DualPrefixAndRDrptSetc() {
        val setc = UnidenPacketParser.parseCommandResponse(ascii("RDrptSETC:1"))
        assertEquals("RDrptSETC", setc.responsePrefix)
        assertFalse(setc.isNak)
        assertTrue(setc.isRecognized)
        assertTrue(setc.isSettingsReport)
        assertNull(setc.reportedMuted)
        assertNull(setc.jammerModeReport)
        assertFalse(setc.isHardwareJammerRearmed)
        assertFalse(setc.isMuteRefused)

        for (prefix in listOf("RDrptMUTE", "BTdnGDEND")) {
            val rcvOnly = UnidenPacketParser.parseCommandResponse(ascii("$prefix:4=1"))
            assertEquals(LaserJammerState.RECEIVE_ONLY, rcvOnly.jammerModeReport)
            assertNull(rcvOnly.reportedMuted)

            val rearm = UnidenPacketParser.parseCommandResponse(ascii("$prefix:3=1"))
            assertTrue(rearm.isHardwareJammerRearmed)
            assertNull(rearm.reportedMuted)

            val refused = UnidenPacketParser.parseCommandResponse(ascii("$prefix:1=0"))
            assertTrue(refused.isMuteRefused)
            assertNull(refused.reportedMuted)
        }
    }

    @Test
    fun testPostMuteSilenceHoldoverAndSilentR8FrontPanelMute() {
        assertEquals(4_000L, RadarAdapterCoordinator.POST_MUTE_TX_SILENCE_HOLDOVER_MS)
        assertEquals(4_000L, UnidenTelemetryCoordinator.POST_MUTE_TX_SILENCE_HOLDOVER_MS)
        val t0 = 1_900_000_000_000L
        RadarAdapterCoordinator.openPostMuteTxSilenceHoldover(expectedMuted = true, nowMs = t0)
        assertTrue(RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(t0 + 2_000L))
        assertEquals(true, RadarAdapterCoordinator.getPostMuteTxHoldoverExpectedMuted(t0 + 2_000L))
        assertFalse(RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(t0 + 4_000L))
        RadarAdapterCoordinator.openPostMuteTxSilenceHoldover(expectedMuted = true, nowMs = t0)
        RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
        assertFalse(RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(t0 + 100L))

        for (band in listOf(RadarBand.K, RadarBand.KA, RadarBand.LASER)) {
            RadarAdapterCoordinator.resetMuteLatchForTest()
            RadarAppState.updateR8MutedValue(false)
            UnidenTelemetryCoordinator.reconcileField7HardwareMuteState(
                band = band, hardwareMuteCode = 2, isMutedFlag = true,
                hasConflictingUnmutedThreat = false, nowMs = t0
            )
            assertTrue("Expected $band field[7]==2 mute", RadarAppState.r8Muted.value)
        }
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateR8MutedValue(false)
        UnidenTelemetryCoordinator.reconcileField7HardwareMuteState(
            band = RadarBand.K, hardwareMuteCode = 2, isMutedFlag = true,
            hasConflictingUnmutedThreat = true, nowMs = t0 + 10L
        )
        assertFalse(RadarAppState.r8Muted.value)

        RadarAdapterCoordinator.openUnmuteHardwareGraceWindow(t0 + 100L)
        assertTrue(RadarAdapterCoordinator.isUnmuteGraceWindowActive(t0 + 200L))
        UnidenTelemetryCoordinator.reconcileField7HardwareMuteState(
            band = RadarBand.KA, hardwareMuteCode = 1, isMutedFlag = false,
            hasConflictingUnmutedThreat = false, nowMs = t0 + 300L
        )
        assertFalse(RadarAdapterCoordinator.isUnmuteGraceWindowActive(t0 + 300L))
        UnidenTelemetryCoordinator.reconcileField7HardwareMuteState(
            band = RadarBand.KA, hardwareMuteCode = 2, isMutedFlag = true,
            hasConflictingUnmutedThreat = false, nowMs = t0 + 400L
        )
        assertTrue(RadarAppState.r8Muted.value)
    }

    @Test
    fun testUnidenPlainLaserDisplayVsV1Preservation() {
        val r8 = DetectorCapabilities.UNIDEN_R8
        val v1 = DetectorCapabilities.VALENTINE_V1_GEN2
        assertTrue(TopRightAlertHudView.isUnidenDetectorCapabilities(r8))
        assertTrue(isUnidenPhoneDetectorCapabilities(r8))
        assertTrue(TopRightAlertHudView.shouldSuppressUnidenLaserMeterAndArrows(r8, RadarBand.LASER))
        assertTrue(shouldSuppressPhoneUnidenLaserMeterAndArrows(r8, RadarBand.LASER))
        assertFalse(TopRightAlertHudView.shouldSuppressUnidenLaserMeterAndArrows(r8, RadarBand.KA))
        assertFalse(shouldSuppressPhoneUnidenLaserMeterAndArrows(r8, RadarBand.K))
        assertFalse(TopRightAlertHudView.shouldSuppressUnidenLaserMeterAndArrows(v1, RadarBand.LASER))
        assertFalse(shouldSuppressPhoneUnidenLaserMeterAndArrows(v1, RadarBand.LASER))

        assertEquals("LTI 20/20", TopRightAlertHudView.normalizeLaserGunDisplayLabel("1"))
        assertEquals("Stalker", normalizePhoneLaserGunLabel(null, laserGunIdCode = 2))
        assertEquals("DISARM", TopRightAlertHudView.resolveLaserJammerActionLabel(true, LaserJammerState.JAMMING))
        assertEquals("MUTE", resolvePhoneLaserJammerActionLabel(false, LaserJammerState.NONE, isMuted = false, hasActiveLaserAlert = true))
        assertEquals(TopRightAlertHudView.JAMMER_ACTION_UNMUTE, resolvePhoneLaserJammerActionLabel(true, LaserJammerState.DISARMED, isMuted = true))

        val r8Hit = R8TelemetryRecord(
            alert = UnidenAlert("id1", RadarBand.LASER, null, 8, 8, RadarDirection.FRONT, isMuted = false, laserGunIdCode = 1, laserGunName = "1"),
            speedMph = 65.0,
            recordedAtMs = 10_000L
        )
        val r8Summary = formatCockpitLastHitSummary(r8Hit, 15_000L, supportsArrows = true, detectorCapabilities = r8)
        assertTrue(r8Summary.contains("LTI 20/20") && !r8Summary.contains("Front") && !r8Summary.contains("8/8"))
        val v1Summary = formatCockpitLastHitSummary(
            r8Hit.copy(alert = r8Hit.alert.copy(laserGunIdCode = null, laserGunName = null)),
            15_000L, supportsArrows = true, detectorCapabilities = v1
        )
        assertTrue(v1Summary.contains("904 nm") && v1Summary.contains("Front") && v1Summary.contains("8/8"))
    }
}
