package com.example

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.location.Location
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoRightActionRailView
import com.example.auto.AutoViewportMetrics
import com.example.auto.RadarBandMeterRenderer
import com.example.auto.RightRailAction
import com.example.lockout.LockoutEngine
import com.example.service.TunnelDeadReckoningEngine
import com.example.state.Bogey
import com.example.state.DetectorAdapterState
import com.example.state.DetectorCapabilities
import com.example.state.GeoLockoutRule
import com.example.state.GpsLossMuteState
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.UnidenDetectorModel
import com.example.uniden.RadarDetectorAdapter
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

/**
 * Phase 8 Step 8.5 Focused Headless JVM Unit Verification Suite (No UI Mock Buttons):
 * a) Uniden Lineup & Capabilities (`UnidenAdapter` for `R8@*`, `R9@*`, `R4@*`, priority ordering,
 *    native Laser telemetry, and `LockoutEngine` omnidirectional `360°` fallback).
 * b) Watchdog & Reconnect Lifecycle (`RadarDetectorAdapter` `5,000ms` heartbeat timeout -> `STALE`,
 *    malformed checksum rejection, `3,000ms` backoff -> `RECONNECTING`, and recovery -> `CONNECTED`).
 * c) Tiered Dead-Reckoning Cutoffs (`TunnelDeadReckoningEngine` `0s` garage/low-speed `< 15 mph` freeze,
 *    `6s` urban/under-bridge `15–35 mph` cap + immediate turn/brake halt, `90s` highway `> 35 mph` cap,
 *    and `120s` / `1.5 mi` TomTom-flagged tunnel cap).
 * d) Compact Right-Rail Clearance (`AutoViewportMetrics.clampRightRailTopOffsetPx` /
 *    `AutoRightActionRailView` `>= 8.dp` vertical separation above `HudSpeedRadarGaugeView` `LIMIT`
 *    tile on compact/low-DPI viewports while preserving `>= 48.dp` touch hit-test bounds).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase85HeadlessVerificationTest {

    @Before
    fun setUp() {
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
    }

    @After
    fun tearDown() {
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
    }

    // =========================================================================
    // 2a. Uniden Lineup & Capabilities (R8@*, R9@*, R4@*, Priority, Lockout 360°)
    // =========================================================================

    @Test
    fun task2a_unidenR8AndR9NormalizeArrowsPriorityOrderingAndNativeLaserTelemetry() {
        val adapter = UnidenAdapter(initialAdvertisedName = "R8@9A1F")
        assertEquals(UnidenDetectorModel.R8, adapter.detectedModel)
        assertEquals(DetectorCapabilities.UNIDEN_R8, adapter.capabilities)
        assertTrue(adapter.capabilities.supportsArrows)
        assertTrue(adapter.capabilities.supportsFrequency)

        val emittedFrames = mutableListOf<List<Bogey>>()
        adapter.onBogeyFrame { frame -> emittedFrames.add(frame) }

        // Feed R8 FRONT Ka (34.712 GHz -> 34712 MHz), SIDE K (24.150 GHz -> 24150 MHz), REAR X (10.525 GHz -> 10525 MHz)
        val kaFrontFrame = UnidenPacketParser.buildChecksummedAlertFrame(
            bandByte = 0x03, // KA
            signalBars = 6,
            directionByte = 0x01, // FRONT
            isMuted = false,
            frequencyMhz = 34712
        )
        adapter.feedRawPacketForTest(kaFrontFrame)
        val kaBogey = emittedFrames.last().single()
        assertEquals(RadarBand.KA, kaBogey.band)
        assertEquals(RadarDirection.FRONT, kaBogey.direction)
        assertEquals(34712, kaBogey.frequencyMhz)
        assertEquals(6, kaBogey.signalStrength)

        val kSideFrame = UnidenPacketParser.buildChecksummedAlertFrame(
            bandByte = 0x02, // K
            signalBars = 5,
            directionByte = 0x02, // SIDE
            isMuted = false,
            frequencyMhz = 24150
        )
        adapter.feedRawPacketForTest(kSideFrame)
        val kBogey = emittedFrames.last().single()
        assertEquals(RadarBand.K, kBogey.band)
        assertEquals(RadarDirection.SIDE, kBogey.direction)
        assertEquals(24150, kBogey.frequencyMhz)

        val xRearFrame = UnidenPacketParser.buildChecksummedAlertFrame(
            bandByte = 0x01, // X
            signalBars = 4,
            directionByte = 0x03, // REAR
            isMuted = false,
            frequencyMhz = 10525
        )
        adapter.feedRawPacketForTest(xRearFrame)
        val xBogey = emittedFrames.last().single()
        assertEquals(RadarBand.X, xBogey.band)
        assertEquals(RadarDirection.REAR, xBogey.direction)
        assertEquals(10525, xBogey.frequencyMhz)

        // Switch to R9@* and verify supportsArrows = true, MRCD + native Laser band telemetry
        val r9Caps = adapter.onAdvertisedDeviceName("R9@0042")
        assertEquals(UnidenDetectorModel.R9, adapter.detectedModel)
        assertEquals(DetectorCapabilities.UNIDEN_R9, r9Caps)
        assertTrue(r9Caps.supportsArrows)

        val mrcdSideFrame = UnidenPacketParser.buildChecksummedAlertFrame(
            bandByte = 0x06, // MRCD
            signalBars = 5,
            directionByte = 0x02, // SIDE
            isMuted = false,
            frequencyMhz = 24100
        )
        adapter.feedRawPacketForTest(mrcdSideFrame)
        val mrcdBogey = emittedFrames.last().single()
        assertEquals(RadarBand.MRCD, mrcdBogey.band)
        assertEquals(RadarDirection.SIDE, mrcdBogey.direction)

        // Native Laser packet on R9@*
        val laserRearFrame = UnidenPacketParser.buildChecksummedAlertFrame(
            bandByte = 0x04, // LASER
            signalBars = 8,
            directionByte = 0x03, // REAR
            isMuted = false,
            frequencyMhz = 0
        )
        adapter.feedRawPacketForTest(laserRearFrame)
        val laserBogey = emittedFrames.last().single()
        assertEquals(RadarBand.LASER, laserBogey.band)
        assertEquals(RadarDirection.REAR, laserBogey.direction)
        assertEquals(8, laserBogey.signalStrength)
        assertNull("Native Laser bogey must not display microwave MHz frequency", laserBogey.frequencyMhz)
        assertEquals("LASER", laserBogey.formattedFrequency())

        // Verify strict multi-bogey priority ordering: Laser > Ka > K > MRCD > X
        val unsorted = listOf(xBogey, mrcdBogey, kBogey, kaBogey, laserBogey)
        val sorted = RadarBandMeterRenderer.sortNormalizedBogeysByPriority(unsorted)
        assertEquals(
            listOf(RadarBand.LASER, RadarBand.KA, RadarBand.K, RadarBand.MRCD, RadarBand.X),
            sorted.map { it.band }
        )
    }

    @Test
    fun task2a_unidenR4NormalizesUnknownArrowsAndTriggersOmnidirectional360Lockout() {
        val adapter = UnidenAdapter(initialAdvertisedName = "R4@0123")
        assertEquals(UnidenDetectorModel.R4, adapter.detectedModel)
        assertEquals(DetectorCapabilities.UNIDEN_R4, adapter.capabilities)
        assertFalse("Uniden R4 lacks directional arrows", adapter.capabilities.supportsArrows)
        assertTrue(adapter.capabilities.supportsFrequency)

        // Even if the raw binary packet encodes FRONT (0x01), R4 normalizes direction to UNKNOWN
        val kFrameWithFrontByte = UnidenPacketParser.buildChecksummedAlertFrame(
            bandByte = 0x02, // K band
            signalBars = 5,
            directionByte = 0x01, // FRONT byte in frame
            isMuted = false,
            frequencyMhz = 24150
        )
        adapter.feedRawPacketForTest(kFrameWithFrontByte)
        val r4Bogey = adapter.activeBogeys.single()
        assertEquals(RadarBand.K, r4Bogey.band)
        assertEquals(24150, r4Bogey.frequencyMhz)
        assertEquals(RadarDirection.UNKNOWN, r4Bogey.direction)

        // Saved directional K-band lockout rule recorded facing North (0° bearing)
        val northFacingLockoutRule = GeoLockoutRule(
            id = "lockout_k_24150",
            lat = 37.3318,
            lng = -122.0312,
            radiusMeters = 150.0,
            band = RadarBand.K,
            frequencyGhz = 24.150,
            frequencyMhz = 24150,
            bearingDeg = 0.0, // Northbound rule
            headingToleranceDeg = 45.0,
            roadName = "De Anza Blvd",
            passCount = 3,
            enabled = true
        )

        // Vehicle is inside the 150m radius but driving Southbound (180° — opposite of rule's 0° bearing)
        val southboundLocation = Location("gps").apply {
            latitude = 37.3322 // ~45m away from zone center (past the 35m deadzone)
            longitude = -122.0312
            bearing = 180f
            speed = 15f
        }

        // With R8 (supportsArrows = true, direction = FRONT), opposite-heading approach is rejected
        val r8Bogey = r4Bogey.copy(direction = RadarDirection.FRONT)
        val r8Match = LockoutEngine.findMatchingLockout(
            bogey = r8Bogey,
            location = southboundLocation,
            lockouts = listOf(northFacingLockoutRule),
            capabilities = DetectorCapabilities.UNIDEN_R8
        )
        assertNull("Directional R8 must reject opposite-heading approach outside 45° cone", r8Match)

        // With R4 (supportsArrows = false), LockoutEngine falls back to 360° omnidirectional radius matching
        val r4Match = LockoutEngine.findMatchingLockout(
            bogey = r4Bogey,
            location = southboundLocation,
            lockouts = listOf(northFacingLockoutRule),
            capabilities = adapter.capabilities
        )
        assertNotNull("Uniden R4 (supportsArrows = false) must match lockout across 360° radius", r4Match)
        assertEquals(northFacingLockoutRule.id, r4Match?.id)

        val r4LegacyAlert = adapter.activeBogeys.single().let { bogey ->
            com.example.state.UnidenAlert(
                id = bogey.id,
                band = bogey.band,
                frequencyGhz = bogey.frequencyGhz,
                frequencyMhz = bogey.frequencyMhz,
                signalBars = bogey.signalStrength,
                maxBars = 8,
                direction = bogey.direction,
                isMuted = bogey.isMuted
            )
        }
        val decision = LockoutEngine.evaluateSuppression(
            alert = r4LegacyAlert,
            location = southboundLocation,
            speedMph = 35.0,
            speedLimitMph = 35,
            settings = RadarHudSettings(autoLockoutsEnabled = true),
            lockouts = listOf(northFacingLockoutRule),
            capabilities = adapter.capabilities
        )
        assertTrue(decision.shouldMuteAudio)
        assertTrue(
            "Expected 360° Omni reason suffix, got: ${decision.reason}",
            decision.reason?.contains("360° Omni") == true
        )
    }

    // =========================================================================
    // 2b. Watchdog & Reconnect Lifecycle (RadarDetectorAdapter)
    // =========================================================================

    @Test
    fun task2b_watchdogTimeoutTransitionsToStaleRejectsMalformedChecksumAndRecoversToConnected() {
        var reconnectTriggeredCount = 0
        val adapter = UnidenAdapter(
            initialAdvertisedName = "R8@9A1F",
            onConnectRequested = { reconnectTriggeredCount++ }
        )

        val observedStates = mutableListOf<DetectorAdapterState>()
        adapter.onStateChange { state -> observedStates.add(state) }

        assertEquals(DetectorAdapterState.DISCONNECTED, adapter.state)

        // 1. Feed valid checksummed Ka frame -> transitions to CONNECTED
        val validKaFrame = UnidenPacketParser.buildChecksummedAlertFrame(
            bandByte = 0x03,
            signalBars = 7,
            directionByte = 0x01,
            isMuted = false,
            frequencyMhz = 34700
        )
        adapter.feedRawPacketForTest(validKaFrame)
        assertEquals(DetectorAdapterState.CONNECTED, adapter.state)
        assertEquals(1L, adapter.validPacketCount)
        assertEquals(0L, adapter.droppedPacketCount)
        assertEquals(1, adapter.activeBogeys.size)

        // 2. Advance 4,999ms (< 5,000ms timeout) -> remains CONNECTED with active bogeys intact
        assertEquals(
            DetectorAdapterState.CONNECTED,
            adapter.advanceWatchdogForTest(RadarDetectorAdapter.HEARTBEAT_WATCHDOG_TIMEOUT_MS - 1L)
        )
        assertEquals(1, adapter.activeBogeys.size)

        // 3. Advance remaining 1ms to reach 5,000ms of silence -> transitions to STALE & clears bogeys
        assertEquals(
            DetectorAdapterState.STALE,
            adapter.advanceWatchdogForTest(1L)
        )
        assertTrue("Active bogeys must clear on STALE watchdog timeout", adapter.activeBogeys.isEmpty())

        // 4. Feed malformed checksum frame while STALE -> rejected cleanly, remains STALE
        val corruptedFrame = validKaFrame.copyOf().apply {
            this[this.lastIndex] = (this.last().toInt() xor 0xFF).toByte()
        }
        adapter.feedRawPacketForTest(corruptedFrame)
        assertEquals(1L, adapter.droppedPacketCount)
        assertEquals(1L, adapter.validPacketCount)
        assertEquals("Malformed frame must not recover adapter from STALE", DetectorAdapterState.STALE, adapter.state)

        // 5. Advance 3,000ms reconnect backoff -> transitions STALE -> RECONNECTING
        assertEquals(
            DetectorAdapterState.RECONNECTING,
            adapter.advanceWatchdogForTest(RadarDetectorAdapter.RECONNECT_BACKOFF_DELAY_MS)
        )
        assertEquals(1, reconnectTriggeredCount)

        // 6. Feed valid frame -> recovers back to CONNECTED
        adapter.feedRawPacketForTest(validKaFrame)
        assertEquals(DetectorAdapterState.CONNECTED, adapter.state)
        assertEquals(2L, adapter.validPacketCount)
        assertEquals(1, adapter.activeBogeys.size)
        assertEquals(
            listOf(
                DetectorAdapterState.CONNECTED,
                DetectorAdapterState.STALE,
                DetectorAdapterState.RECONNECTING,
                DetectorAdapterState.CONNECTED
            ),
            observedStates
        )
    }

    // =========================================================================
    // 2c. Tiered Dead-Reckoning Cutoffs (TunnelDeadReckoningEngine)
    // =========================================================================

    private fun buildLiveGpsFix(
        lat: Double = 37.7749,
        lng: Double = -122.4194,
        speedMph: Double,
        bearingDeg: Float = 90f,
        accuracyMeters: Float = 6f,
        timeMs: Long
    ): Location = Location("gps").apply {
        latitude = lat
        longitude = lng
        speed = (speedMph * 0.44704).toFloat()
        bearing = bearingDeg
        accuracy = accuracyMeters
        time = timeMs
    }

    private fun confirmActiveForwardMotion(
        engine: TunnelDeadReckoningEngine,
        baseTimeMs: Long
    ) {
        // Feed 3 active linear acceleration samples so ImuMotionTracker.isMotionConfirmed == true
        engine.onLinearAccelerationSample(ax = 0.0, ay = 0.45, az = 0.0, nowMs = baseTimeMs - 200L)
        engine.onLinearAccelerationSample(ax = 0.0, ay = 0.65, az = 0.0, nowMs = baseTimeMs - 100L)
        engine.onLinearAccelerationSample(ax = 0.0, ay = 0.50, az = 0.0, nowMs = baseTimeMs)
    }

    @Test
    fun task2c_immediateZeroSecondFreezeWhenGarageMuteActiveOrSpeedBelow15Mph() {
        // Case 1: Garage Mute Active at 28 mph -> immediate 0s freeze at last valid coordinate
        val garageEngine = TunnelDeadReckoningEngine()
        val t0 = 10_000L
        garageEngine.onLiveGnssFix(buildLiveGpsFix(speedMph = 28.0, timeMs = t0), nowMs = t0)

        val lossCheckMs = t0 + TunnelDeadReckoningEngine.STALE_FIX_TRIGGER_MS + 6_000L
        confirmActiveForwardMotion(garageEngine, lossCheckMs)
        val garageTick = garageEngine.tick(
            nowMs = lossCheckMs,
            context = TunnelDeadReckoningEngine.DeadReckoningContext(isGarageMuteActive = true)
        )
        assertNotNull(garageTick)
        assertFalse("Garage Mute must enforce 0s dead reckoning", garageTick!!.state.isActive)
        assertEquals(0.0, garageTick.state.imputedDistanceMeters, 1e-4)
        assertEquals(0.0, garageTick.state.speedMps, 1e-4)
        assertEquals("Garage Hold", garageTick.state.speedSource)
        assertEquals(37.7749, garageTick.location.latitude, 1e-6)
        assertEquals(-122.4194, garageTick.location.longitude, 1e-6)

        // Case 2: Low speed (< 15 mph, e.g. 12 mph) -> immediate 0s freeze at last valid coordinate
        val lowSpeedEngine = TunnelDeadReckoningEngine()
        lowSpeedEngine.onLiveGnssFix(buildLiveGpsFix(speedMph = 12.0, timeMs = t0), nowMs = t0)
        confirmActiveForwardMotion(lowSpeedEngine, lossCheckMs)
        val lowSpeedTick = lowSpeedEngine.tick(
            nowMs = lossCheckMs,
            context = TunnelDeadReckoningEngine.DeadReckoningContext(isGarageMuteActive = false)
        )
        assertNotNull(lowSpeedTick)
        assertFalse("Speed < 15 mph must enforce 0s dead reckoning", lowSpeedTick!!.state.isActive)
        assertEquals(0.0, lowSpeedTick.state.imputedDistanceMeters, 1e-4)
        assertEquals(0.0, lowSpeedTick.state.speedMps, 1e-4)
        assertEquals("Low-Speed Hold (<15 mph)", lowSpeedTick.state.speedSource)
        assertEquals(37.7749, lowSpeedTick.location.latitude, 1e-6)
        assertEquals(-122.4194, lowSpeedTick.location.longitude, 1e-6)
    }

    @Test
    fun task2c_urban15To35MphCapsAt6SecondsAfterGraceAndHaltsImmediatelyOnTurnOrBraking() {
        val engine = TunnelDeadReckoningEngine()
        val t0 = 100_000L
        // 25 mph (15–35 mph urban/under-bridge tier)
        engine.onLiveGnssFix(buildLiveGpsFix(speedMph = 25.0, timeMs = t0), nowMs = t0)
        val lossOnsetMs = t0 + TunnelDeadReckoningEngine.STALE_FIX_TRIGGER_MS

        // Within 4s grace window (3.0s after loss onset) -> holds at anchor
        val duringGraceMs = lossOnsetMs + 3_000L
        confirmActiveForwardMotion(engine, duringGraceMs)
        val graceTick = engine.tick(nowMs = duringGraceMs)!!
        assertFalse(graceTick.state.isActive)
        assertTrue(graceTick.state.isHoldingGracePeriod)
        assertEquals(0.0, graceTick.state.imputedDistanceMeters, 1e-4)

        // At 4.0s after loss onset -> active dead reckoning starts (elapsedDrMs = 0)
        val drStartMs = lossOnsetMs + TunnelDeadReckoningEngine.HOLD_GRACE_PERIOD_MS
        confirmActiveForwardMotion(engine, drStartMs)
        val startTick = engine.tick(nowMs = drStartMs)!!
        assertTrue(startTick.state.isActive)
        assertFalse(startTick.state.isCapped)
        assertTrue(startTick.state.imputedDistanceMeters > 0.0)

        // At +5.0s of active DR (<= 6s urban cap) -> still extrapolating
        val dr5sMs = drStartMs + 5_000L
        confirmActiveForwardMotion(engine, dr5sMs)
        val tick5s = engine.tick(nowMs = dr5sMs)!!
        assertTrue(tick5s.state.isActive)
        assertTrue(tick5s.state.speedMps > 0.0)
        val distAt5s = tick5s.state.imputedDistanceMeters

        // At +6.5s of active DR (> 6s urban cap) -> capped, velocity drops to 0 and position holds
        val dr65sMs = drStartMs + 6_500L
        confirmActiveForwardMotion(engine, dr65sMs)
        val tick65s = engine.tick(nowMs = dr65sMs)!!
        assertTrue("15-35 mph urban dropout must cap after 6s of extrapolation", tick65s.state.isCapped)
        assertEquals(0.0, tick65s.state.speedMps, 1e-4)
        assertEquals(distAt5s, tick65s.state.imputedDistanceMeters, 1e-3)

        // Sub-case A: Immediate halt on sustained yaw/turn (>= 4.5° step yaw) during 15–35 mph urban DR
        val turnEngine = TunnelDeadReckoningEngine()
        turnEngine.onLiveGnssFix(buildLiveGpsFix(speedMph = 24.0, timeMs = t0), nowMs = t0)
        confirmActiveForwardMotion(turnEngine, drStartMs)
        assertTrue(turnEngine.tick(nowMs = drStartMs)!!.state.isActive)

        // Feed gyroscope yaw of ~0.25 rad/s over 400ms (~5.7° >= 4.5° step threshold)
        turnEngine.onGyroscopeSample(0.0, 0.0, 0.25, nowMs = drStartMs + 600L)
        turnEngine.onGyroscopeSample(0.0, 0.0, 0.25, nowMs = drStartMs + 1_000L)
        confirmActiveForwardMotion(turnEngine, drStartMs + 1_000L)
        val turnTick = turnEngine.tick(nowMs = drStartMs + 1_000L)!!
        assertTrue("Urban turn >= 4.5° must immediately cap dead reckoning", turnTick.state.isCapped)
        assertEquals(0.0, turnTick.state.speedMps, 1e-4)
        assertEquals("Turn Halt", turnTick.state.speedSource)

        // Sub-case B: Immediate halt on hard braking to stop during 15–35 mph urban DR
        val brakeEngine = TunnelDeadReckoningEngine()
        brakeEngine.onLiveGnssFix(buildLiveGpsFix(speedMph = 20.0, timeMs = t0), nowMs = t0)
        confirmActiveForwardMotion(brakeEngine, drStartMs)
        assertTrue(brakeEngine.tick(nowMs = drStartMs)!!.state.isActive)

        // Apply strong longitudinal braking (-6.0 m/s² over 2.0s in 400ms steps -> speed < 2 mph)
        for (step in 1..5) {
            brakeEngine.onLinearAccelerationSample(
                ax = 0.0,
                ay = -6.0,
                az = 0.0,
                nowMs = drStartMs + step * 400L
            )
        }
        val brakeTick = brakeEngine.tick(nowMs = drStartMs + 2_000L)!!
        assertEquals(0.0, brakeTick.state.speedMps, 1e-4)
        assertTrue(brakeTick.state.isImuStopped)
        assertEquals("IMU Stopped", brakeTick.state.speedSource)
    }

    @Test
    fun task2c_highwayOver35MphAllows90SecondsAndTomTomTunnelAllows120SecondsOr1Point5Miles() {
        val t0 = 500_000L
        val lossOnsetMs = t0 + TunnelDeadReckoningEngine.STALE_FIX_TRIGGER_MS
        val drStartMs = lossOnsetMs + TunnelDeadReckoningEngine.HOLD_GRACE_PERIOD_MS

        // 1. Highway (> 35 mph, e.g. 45 mph = 20.1168 m/s) non-tunnel: extrapolates past 6s up to 90s
        val hwyEngine = TunnelDeadReckoningEngine()
        hwyEngine.onLiveGnssFix(buildLiveGpsFix(speedMph = 45.0, timeMs = t0), nowMs = t0)
        confirmActiveForwardMotion(hwyEngine, drStartMs)
        val hwyStart = hwyEngine.tick(nowMs = drStartMs)!!
        assertTrue(hwyStart.state.isActive)

        // At +20s (> 6s urban cap, < 90s highway cap) -> still actively extrapolating
        val hwy20sMs = drStartMs + 20_000L
        confirmActiveForwardMotion(hwyEngine, hwy20sMs)
        val hwy20s = hwyEngine.tick(nowMs = hwy20sMs)!!
        assertTrue(hwy20s.state.isActive)
        assertFalse("Highway (>35 mph) must not cap at 6s", hwy20s.state.isCapped)
        assertTrue(hwy20s.state.speedMps > 15.0)

        // At +91s (> 90s highway cap) -> caps
        val hwy91sMs = drStartMs + 91_000L
        confirmActiveForwardMotion(hwyEngine, hwy91sMs)
        val hwy91s = hwyEngine.tick(nowMs = hwy91sMs)!!
        assertTrue("Highway non-tunnel dropout must cap after 90s", hwy91s.state.isCapped)
        assertEquals(0.0, hwy91s.state.speedMps, 1e-4)

        // 2. TomTom-flagged tunnel segment (`isInTomTomTunnel = true`): extrapolates past 90s up to 120s / 1.5 mi
        val tunnelEngine = TunnelDeadReckoningEngine()
        val tunnelCtx = TunnelDeadReckoningEngine.DeadReckoningContext(isInTomTomTunnel = true)
        // Use 38 mph (16.987 m/s) so 100s is ~1,700m (< 2,414m / 1.5 mi distance cap)
        tunnelEngine.onLiveGnssFix(buildLiveGpsFix(speedMph = 38.0, timeMs = t0), nowMs = t0)
        val tunnelStart = tunnelEngine.tick(nowMs = drStartMs, context = tunnelCtx)!!
        assertTrue(tunnelStart.state.isActive)

        // Advance in 4s increments up to 100s (> 90s highway cap, < 120s tunnel cap)
        var currentMs = drStartMs
        while (currentMs < drStartMs + 100_000L) {
            currentMs += 4_000L
            tunnelEngine.tick(nowMs = currentMs, context = tunnelCtx)
        }
        val tunnel100s = tunnelEngine.tick(nowMs = drStartMs + 100_500L, context = tunnelCtx)!!
        assertTrue(tunnel100s.state.isActive)
        assertFalse("TomTom tunnel segment must continue past 90s up to 120s", tunnel100s.state.isCapped)
        assertTrue(tunnel100s.state.speedMps > 0.0)

        // Advance past 120s -> caps cleanly at MAX_DURATION_MS (120,000ms)
        val tunnel121s = tunnelEngine.tick(nowMs = drStartMs + 121_000L, context = tunnelCtx)!!
        assertTrue("TomTom tunnel segment must cap after 120s", tunnel121s.state.isCapped)
        assertEquals(0.0, tunnel121s.state.speedMps, 1e-4)
        assertEquals(TunnelDeadReckoningEngine.MAX_DURATION_MS, tunnel121s.state.elapsedMs)
    }

    // =========================================================================
    // 2d. Compact Right-Rail Clearance (AutoViewportMetrics / AutoRightActionRailView)
    // =========================================================================

    @Test
    fun task2d_compactRightRailEnforcesAtLeast8DpClearanceAboveBottomLimitPodAnd48DpTouchBounds() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val dpi160Config = Configuration(baseContext.resources.configuration).apply {
            densityDpi = 160
            screenWidthDp = 800
            screenHeightDp = 480
        }
        val compactContext = baseContext.createConfigurationContext(dpi160Config)

        // 1. Compact/Low-DPI viewport (Ford SYNC 3 800x480 @ 160dpi, density = 1.0)
        val metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = Rect(0, 0, 800, 480)
        )
        assertTrue(metrics.isCompactLowDpi)
        val density = metrics.surfaceDensity
        val minClearancePx = (8f * density).roundToInt()

        // Measure AutoRightActionRailView in compact mode
        val railView = AutoRightActionRailView(compactContext).apply {
            setCompactLowDpiMode(true)
        }
        railView.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.AT_MOST)
        )
        val railHeightPx = railView.measuredHeight
        assertEquals(
            AutoRightActionRailView.expectedHeightPx(density, isCompactLowDpi = true),
            railHeightPx
        )

        // Bottom-right HudSpeedRadarGaugeView (LIMIT tile pod) top coordinate on 800x480 compact screen
        val compactPodHeightPx = (128f * density).roundToInt()
        val bottomPodTopPx = metrics.surfaceHeightPx - metrics.bottomSafeMarginPx - compactPodHeightPx

        // Even when dynamic top clearance pushes desiredTopPx downward, clampRightRailTopOffsetPx
        // strictly enforces >= 8.dp separation above bottomPodTopPx
        val clampedTopPx = metrics.clampRightRailTopOffsetPx(
            desiredTopPx = bottomPodTopPx - railHeightPx + 24, // intentionally colliding desired top
            railHeightPx = railHeightPx,
            bottomPodTopPx = bottomPodTopPx
        )
        val railBottomPx = clampedTopPx + railHeightPx
        val verticalSeparationPx = bottomPodTopPx - railBottomPx
        assertTrue(
            "Expected >= ${minClearancePx}px (8.dp) vertical separation between AutoRightActionRailView bottom ($railBottomPx) and HudSpeedRadarGaugeView top ($bottomPodTopPx), got ${verticalSeparationPx}px",
            verticalSeparationPx >= minClearancePx
        )

        //Also verify default metrics.rightRailTopOffsetPx satisfies >= 8.dp clearance above bottomPodTopPx
        val defaultRailBottomPx = metrics.rightRailTopOffsetPx + railHeightPx
        assertTrue(
            "Default compact rightRailTopOffsetPx must maintain >= 8.dp clearance above bottom pod",
            (bottomPodTopPx - defaultRailBottomPx) >= minClearancePx
        )

        // 2. Layout railView at its clamped position and verify >= 48.dp effective touch hit-test bounds
        val railWidthPx = railView.measuredWidth
        val railLeftPx = metrics.surfaceWidthPx - metrics.rightRailRightMarginPx - railWidthPx
        railView.layout(railLeftPx, clampedTopPx, railLeftPx + railWidthPx, clampedTopPx + railHeightPx)

        val minTouchPx = AutoRightActionRailView.MIN_TOUCH_TARGET_DP * density
        assertTrue(
            "Rail container width ($railWidthPx) must accommodate >= 48.dp touch target ($minTouchPx)",
            railWidthPx >= minTouchPx.roundToInt()
        )

        for (action in RightRailAction.entries) {
            val buttonBounds = railView.getRenderedButtonScreenBounds(action)
            assertNotNull("Expected rendered bounds for $action", buttonBounds)
            val centerX = buttonBounds!!.centerX()
            val centerY = buttonBounds.centerY()
            assertEquals(action, railView.hitTest(centerX, centerY))

            // Verify expanded hit-test reaches across the 48dp touch width even though compact visual button is 46x44dp
            val leftEdgeHit = railView.hitTest(centerX - (minTouchPx * 0.48f), centerY)
            val rightEdgeHit = railView.hitTest(centerX + (minTouchPx * 0.48f), centerY)
            assertEquals("Left 48dp touch periphery must hit $action", action, leftEdgeHit)
            assertEquals("Right 48dp touch periphery must hit $action", action, rightEdgeHit)
        }

        // Verify taps below the rail (in the >= 8.dp gap or on the bottom pod) never hit the rail
        assertNull(railView.hitTest(railLeftPx + railWidthPx * 0.5f, railBottomPx + 2f))
        assertNull(railView.hitTest(railLeftPx + railWidthPx * 0.5f, bottomPodTopPx + 10f))
    }

    @Test
    fun task2e_versionBump55AndDiagnosticsSystemSnapshotVerification() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(63, BuildConfig.VERSION_CODE)
        assertEquals("63.9.9.5", BuildConfig.VERSION_NAME)

        val snapshotReport = com.example.phone.buildDiagnosticsSystemSnapshot(context = baseContext)
            .formatFullSystemSnapshotReport()
        assertTrue(
            "Diagnostics Full System Snapshot must report v63.9.9.5 (Build 63)",
            snapshotReport.contains("v63.9.9.5 (Build 63)")
        )
    }
}
