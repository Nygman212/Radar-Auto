package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.SensorManager
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoTelemetrySlotLayoutPolicy
import com.example.auto.AutoTelemetrySlotPresentation
import com.example.auto.AutoViewportMetrics
import com.example.auto.TelemetryGaugeCanvasRenderer
import com.example.service.TelemetryExportFormat
import com.example.service.TelemetryExportScope
import com.example.service.TelemetryGaugeTracker
import com.example.service.TelemetryLogExporter
import com.example.service.TelemetryLogRepository
import com.example.service.TelemetryLogSample
import com.example.service.TelemetryTripPeakMetadata
import com.example.state.ActiveTelemetryGauge
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.TelemetryElevationSeriesBuffer
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryGaugeBucketCodec
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetryRenderDataHub
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripEndReason
import com.example.state.TelemetryTripMode
import org.json.JSONObject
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
import java.io.File
import kotlin.math.abs

/**
 * Integrated Phase 5 (Steps 1–3) verification suite covering:
 * - Item 1: Four-state single-slot gauge toggle, continuous dual background tracking, AA single-purpose
 *           tap swap strictly in Both mode, compact/low-DPI (800x480 SYNC 3) scale/auto-hide policy
 * - Item 2: L / 1 / 2 trip modes (L 10s auto-clear on real trip ends only, never on speed==0 traffic stops;
 *           1 & 2 restart persistence & press-and-hold reset)
 * - Item 3: SENSOR_DELAY_GAME + idle/None unregister, gravity-vector leveling & parked zero calibration,
 *           auto-scale 1.0G->1.5G, 0.0–5.0s comet tail (2.0s default), offscreen static Bitmap caching &
 *           clean recycling, dynamic altimeter horizontal compression + 100 ft / 30 m vertical floor,
 *           complementary baro+GPS+detector fusion & GPS-only fallback, <15m cold-start gate & spike rejection
 * - Item 4: ~2-second downsampling, exact Trip 1/2 peak-hold metadata survival across restarts,
 *           strict 25 MB oldest-first FIFO cap, Play-compliant timestamped CSV/JSON export via
 *           FileProvider/SAF with zero legacy storage permissions
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase5IntegratedVerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TelemetryRenderDataHub.clearLiveGForceMotion()
        TelemetryRenderDataHub.clearElevationBucket(TelemetryTripMode.LIVE)
        TelemetryRenderDataHub.clearElevationBucket(TelemetryTripMode.TRIP_1)
        TelemetryRenderDataHub.clearElevationBucket(TelemetryTripMode.TRIP_2)
        RadarAppState.updateSettings(RadarHudSettings())
    }

    // ── Item 1: Four-State Toggle, Continuous Background Tracking & AA Touch/Layout ──────

    @Test
    fun item1_fourStateToggleContinuousTrackingAndAndroidAutoCompactLayout() {
        val defaults = RadarHudSettings()
        assertEquals(TelemetrySlotMode.BOTH, defaults.telemetrySlotMode)
        assertEquals(ActiveTelemetryGauge.G_FORCE, defaults.activeTelemetryGauge)
        assertTrue(defaults.showTelemetryGaugeOnAuto)

        // All four states resolve visible face properly
        assertEquals(ActiveTelemetryGauge.ALTIMETER, ActiveTelemetryGauge.G_FORCE.resolveForMode(TelemetrySlotMode.ALTIMETER_ONLY))
        assertEquals(ActiveTelemetryGauge.G_FORCE, ActiveTelemetryGauge.ALTIMETER.resolveForMode(TelemetrySlotMode.G_FORCE_ONLY))
        assertEquals(ActiveTelemetryGauge.G_FORCE, ActiveTelemetryGauge.G_FORCE.resolveForMode(TelemetrySlotMode.BOTH))
        assertNull(ActiveTelemetryGauge.G_FORCE.resolveForMode(TelemetrySlotMode.NONE))

        // Single-purpose tap swap works strictly in BOTH mode and is a strict no-op in single-gauge & NONE
        RadarAppState.updateSettings(defaults.copy(telemetrySlotMode = TelemetrySlotMode.BOTH, activeTelemetryGauge = ActiveTelemetryGauge.G_FORCE))
        assertEquals(ActiveTelemetryGauge.ALTIMETER, RadarAppState.swapActiveTelemetryGaugeIfBoth())
        assertEquals(ActiveTelemetryGauge.G_FORCE, RadarAppState.swapActiveTelemetryGaugeIfBoth())

        RadarAppState.updateSettings(defaults.copy(telemetrySlotMode = TelemetrySlotMode.G_FORCE_ONLY, activeTelemetryGauge = ActiveTelemetryGauge.G_FORCE))
        assertNull(RadarAppState.swapActiveTelemetryGaugeIfBoth())
        assertEquals(ActiveTelemetryGauge.G_FORCE, RadarAppState.settings.value.activeTelemetryGauge)

        RadarAppState.updateSettings(defaults.copy(telemetrySlotMode = TelemetrySlotMode.ALTIMETER_ONLY, activeTelemetryGauge = ActiveTelemetryGauge.ALTIMETER))
        assertNull(RadarAppState.swapActiveTelemetryGaugeIfBoth())

        RadarAppState.updateSettings(defaults.copy(telemetrySlotMode = TelemetrySlotMode.NONE))
        assertNull(RadarAppState.swapActiveTelemetryGaugeIfBoth())

        // Continuous background tracking in BOTH mode: while showing G-Force, altimeter still updates;
        // while showing Altimeter, G-force still updates.
        val tracker = TelemetryGaugeTracker()
        tracker.syncSettings(
            slotMode = TelemetrySlotMode.BOTH,
            activeGauge = ActiveTelemetryGauge.G_FORCE,
            tripMode = TelemetryTripMode.LIVE,
            showOnAndroidAuto = true
        )
        tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 300.0, hasAccuracy = true, accuracyMeters = 6.0f, nowMs = 1_000L)
        tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 335.0, hasAccuracy = true, accuracyMeters = 6.0f, nowMs = 4_000L)
        assertTrue("Altimeter must track continuously while hidden behind G-Force", tracker.snapshot().liveBucket.hasAltimeterData)
        assertTrue(tracker.snapshot().isAltitudeLocked)

        tracker.syncSettings(
            slotMode = TelemetrySlotMode.BOTH,
            activeGauge = ActiveTelemetryGauge.ALTIMETER,
            tripMode = TelemetryTripMode.LIVE,
            showOnAndroidAuto = true
        )
        tracker.onLinearAccelerationSample(axMps2 = 6.5, ayMps2 = 0.0, azMps2 = 0.0, nowMs = 5_000L, displayRotation = Surface.ROTATION_0)
        assertTrue("G-Force must track continuously while hidden behind Altimeter", tracker.snapshot().liveBucket.hasGForceData)
        assertTrue(tracker.snapshot().liveBucket.peakCombinedG > 0.2)

        // Compact/low-DPI Android Auto (800x480 @ 160 dpi Ford Flex SYNC 3) detection & layout policy
        val sync3Metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = null,
            stableArea = null
        )
        assertTrue("800x480 @ 160dpi must classify as compact/low-DPI", sync3Metrics.isCompactLowDpi)

        // Roomy SYNC 3 row with single gauge -> COMPACT scaled tile; BOTH defers to HIDDEN on compact SYNC 3
        val sync3Compact = AutoTelemetrySlotLayoutPolicy.resolvePresentation(
            slotMode = TelemetrySlotMode.G_FORCE_ONLY,
            showOnAndroidAuto = true,
            isCompactLowDpi = true,
            availableBottomRowWidthPx = 640,
            bottomLeftWidthPx = 180,
            speedRadarWidthPx = 212,
            density = 1.0f
        )
        assertEquals(AutoTelemetrySlotPresentation.COMPACT, sync3Compact)
        val sync3BothCompact = AutoTelemetrySlotLayoutPolicy.resolvePresentation(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = true,
            availableBottomRowWidthPx = 640,
            bottomLeftWidthPx = 180,
            speedRadarWidthPx = 212,
            density = 1.0f
        )
        assertEquals(AutoTelemetrySlotPresentation.HIDDEN, sync3BothCompact)

        // Tight SYNC 3 row -> HIDDEN so speedometer & bottom HUD bar never crowd or clip
        val sync3Tight = AutoTelemetrySlotLayoutPolicy.resolvePresentation(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = true,
            availableBottomRowWidthPx = 460,
            bottomLeftWidthPx = 180,
            speedRadarWidthPx = 212,
            density = 1.0f
        )
        assertEquals(AutoTelemetrySlotPresentation.HIDDEN, sync3Tight)

        // Phone setting showTelemetryGaugeOnAuto=false hides on AA even on spacious SYNC 4A
        val aaDisabled = AutoTelemetrySlotLayoutPolicy.resolvePresentation(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = false,
            isCompactLowDpi = false,
            availableBottomRowWidthPx = 1400,
            bottomLeftWidthPx = 240,
            speedRadarWidthPx = 310,
            density = 1.5f
        )
        assertEquals(AutoTelemetrySlotPresentation.HIDDEN, aaDisabled)

        // Spacious SYNC 4A -> STANDARD presentation
        val sync4Standard = AutoTelemetrySlotLayoutPolicy.resolvePresentation(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = false,
            availableBottomRowWidthPx = 1400,
            bottomLeftWidthPx = 240,
            speedRadarWidthPx = 310,
            density = 1.5f
        )
        assertEquals(AutoTelemetrySlotPresentation.STANDARD, sync4Standard)
    }

    // ── Item 2: L / 1 / 2 Trip Modes & Auto-Clear Lifecycle ──────────────────────────────

    @Test
    fun item2_tripModesLiveTenSecondAutoClearAndTrip1Trip2PersistenceReset() {
        val tracker = TelemetryGaugeTracker()
        val t0 = 100_000L

        // Feed G-force & altitude across all three buckets simultaneously
        tracker.onLinearAccelerationSample(axMps2 = 7.0, ayMps2 = 4.5, azMps2 = 0.0, nowMs = t0, displayRotation = Surface.ROTATION_0)
        tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 200.0, hasAccuracy = true, accuracyMeters = 5.0f, nowMs = t0 + 500L)
        tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 240.0, hasAccuracy = true, accuracyMeters = 5.0f, nowMs = t0 + 3_000L)

        assertTrue(tracker.snapshot().liveBucket.hasGForceData)
        assertTrue(tracker.snapshot().trip1Bucket.hasGForceData)
        assertTrue(tracker.snapshot().trip2Bucket.hasGForceData)

        // Temporary traffic stop (speed == 0) does NOT trigger auto-clear
        assertFalse(tracker.tickAutoClear(nowMs = t0 + 60_000L))
        assertTrue("L bucket must never clear during temporary traffic stops", tracker.snapshot().liveBucket.hasGForceData)

        // Verify all 4 strict trip-end reasons schedule 10s countdown and clear L strictly at >= 10s
        for (reason in TelemetryTripEndReason.entries) {
            val baseT = t0 + 100_000L + reason.ordinal * 30_000L
            tracker.onLinearAccelerationSample(axMps2 = 5.0, ayMps2 = 0.0, azMps2 = 0.0, nowMs = baseT, displayRotation = Surface.ROTATION_0)
            tracker.onTripEnded(reason, nowMs = baseT)
            assertEquals(baseT + TelemetryGaugeState.LIVE_AUTO_CLEAR_DELAY_MS, tracker.snapshot().liveAutoClearDeadlineMs)

            // At 9.5 seconds: still NOT cleared
            assertFalse(tracker.tickAutoClear(nowMs = baseT + 9_500L))
            assertTrue(tracker.snapshot().liveBucket.hasGForceData)

            // At 10.0 seconds: L clears, while Trip 1 & Trip 2 remain fully intact
            assertTrue(tracker.tickAutoClear(nowMs = baseT + 10_000L))
            assertTrue("L bucket should clear at 10s after ${reason.name}", tracker.snapshot().liveBucket.isEmpty())
            assertTrue("Trip 1 must survive L auto-clear", tracker.snapshot().trip1Bucket.hasGForceData)
            assertTrue("Trip 2 must survive L auto-clear", tracker.snapshot().trip2Bucket.hasGForceData)
        }

        // Trip resumed cancels pending countdown
        val tResume = t0 + 400_000L
        tracker.onLinearAccelerationSample(axMps2 = 4.0, ayMps2 = 0.0, azMps2 = 0.0, nowMs = tResume, displayRotation = Surface.ROTATION_0)
        tracker.onTripEnded(TelemetryTripEndReason.END_TRIP_ACTION, nowMs = tResume)
        tracker.onTripResumed()
        assertNull(tracker.snapshot().liveAutoClearDeadlineMs)
        assertFalse(tracker.tickAutoClear(nowMs = tResume + 15_000L))
        assertTrue(tracker.snapshot().liveBucket.hasGForceData)

        // Trip 1 & Trip 2 survive codec round-trip (app restart) including elevation profile & 4-way peaks
        val persistedPair = tracker.consumeBucketsToPersist(force = true, nowMs = tResume + 20_000L)
        assertNotNull(persistedPair)
        val (trip1Saved, trip2Saved) = persistedPair!!
        val decoded1 = TelemetryGaugeBucketCodec.decode(TelemetryGaugeBucketCodec.encode(trip1Saved))
        val decoded2 = TelemetryGaugeBucketCodec.decode(TelemetryGaugeBucketCodec.encode(trip2Saved))
        assertEquals(trip1Saved.peakRightG, decoded1.peakRightG, 0.0001)
        assertEquals(trip1Saved.peakAccelG, decoded1.peakAccelG, 0.0001)
        assertTrue(decoded1.elevationProfileMeters.isNotEmpty())
        assertEquals(trip2Saved.peakCombinedG, decoded2.peakCombinedG, 0.0001)

        // Hold-to-reset clears only the targeted Trip slot
        assertTrue(TelemetryTripMode.TRIP_1.supportsHoldReset)
        assertTrue(TelemetryTripMode.TRIP_2.supportsHoldReset)
        assertFalse(TelemetryTripMode.LIVE.supportsHoldReset)

        tracker.resetTripBucket(TelemetryTripMode.TRIP_1, nowMs = tResume + 25_000L)
        assertTrue(tracker.snapshot().trip1Bucket.isEmpty())
        assertFalse("Resetting Trip 1 must not clear Trip 2", tracker.snapshot().trip2Bucket.isEmpty())
    }

    // ── Item 3: Sensors, Leveling, Calibration, Cached Rendering & Fused Altimeter ───────

    @Test
    fun item3_sensorLifecycleLevelingCalibrationAndCachedBitmapRendering() {
        // 1. Sensor rate strictly pinned to SENSOR_DELAY_GAME
        assertEquals(SensorManager.SENSOR_DELAY_GAME, TelemetryGaugeTracker.SENSOR_RATE)
        assertEquals(60_000L, TelemetryGaugeTracker.IDLE_UNREGISTER_DELAY_MS)
        assertEquals(2.0f, TelemetryGaugeState.DEFAULT_COMET_TAIL_SECONDS, 0.001f)
        assertEquals(0.0f, TelemetryGaugeState.MIN_COMET_TAIL_SECONDS, 0.001f)
        assertEquals(5.0f, TelemetryGaugeState.MAX_COMET_TAIL_SECONDS, 0.001f)

        // 2. Idle & None lifecycle hygiene
        val tracker = TelemetryGaugeTracker()
        val t0 = 500_000L
        tracker.syncSettings(
            slotMode = TelemetrySlotMode.NONE,
            activeGauge = ActiveTelemetryGauge.G_FORCE,
            tripMode = TelemetryTripMode.LIVE,
            showOnAndroidAuto = true
        )
        assertFalse(tracker.evaluateSensorLifecycle(context, isDrivingSessionActive = true, isMoving = true, nowMs = t0))
        assertFalse(tracker.isSensorRegistered())

        tracker.syncSettings(
            slotMode = TelemetrySlotMode.BOTH,
            activeGauge = ActiveTelemetryGauge.G_FORCE,
            tripMode = TelemetryTripMode.LIVE,
            showOnAndroidAuto = true
        )
        // Stationary without car/BT/route session -> marks idle & unregisters at >= 60s
        tracker.evaluateSensorLifecycle(context, isDrivingSessionActive = false, isMoving = false, nowMs = t0)
        assertFalse(tracker.snapshot().isSessionIdle)
        tracker.evaluateSensorLifecycle(context, isDrivingSessionActive = false, isMoving = false, nowMs = t0 + 59_000L)
        assertFalse(tracker.snapshot().isSessionIdle)
        tracker.evaluateSensorLifecycle(context, isDrivingSessionActive = false, isMoving = false, nowMs = t0 + 60_000L)
        assertTrue("Session must mark idle after 60s parked with no car/BT/route session", tracker.snapshot().isSessionIdle)
        assertFalse(tracker.isSensorRegistered())

        // Motion resumes -> immediately exits idle state
        tracker.evaluateSensorLifecycle(context, isDrivingSessionActive = false, isMoving = true, nowMs = t0 + 61_000L)
        assertFalse(tracker.snapshot().isSessionIdle)

        // 3. Gravity-vector leveling removes vertical (gravity-aligned) bump component on tilted mount
        val tiltedTracker = TelemetryGaugeTracker()
        // Phone tilted 45 degrees back: gravity along (0, 6.934, 6.934)
        val gComp = TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2 * 0.70710678
        tiltedTracker.onGravityVectorSample(0.0, gComp, gComp)
        // Pure vertical bump along gravity vector -> horizontal projection must be ~0.0G
        val (latFromBump, longFromBump) = tiltedTracker.projectGravityLeveledHorizontalG(
            axMps2 = 0.0,
            ayMps2 = 4.0 * 0.70710678,
            azMps2 = 4.0 * 0.70710678,
            displayRotation = Surface.ROTATION_0
        )
        assertEquals(0.0, latFromBump, 0.02)
        assertEquals(0.0, longFromBump, 0.02)

        // Pure lateral acceleration in ROTATION_0 (+X) -> maps to +lateralG
        val (latRot0, _) = tiltedTracker.projectGravityLeveledHorizontalG(
            axMps2 = TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2 * 0.5,
            ayMps2 = 0.0,
            azMps2 = 0.0,
            displayRotation = Surface.ROTATION_0
        )
        assertEquals(0.5, latRot0, 0.03)

        // 4. Parked-only "Zero / Calibrate" rejects motion >= 2 mph and zeroes resting offset while parked
        tiltedTracker.onLinearAccelerationSample(axMps2 = 1.96, ayMps2 = 0.0, azMps2 = 0.0, nowMs = t0, displayRotation = Surface.ROTATION_0)
        assertNull("Calibration must be blocked while moving >= 2 mph", tiltedTracker.calibrateZeroWhileParked(currentSpeedMph = 12.0, nowMs = t0 + 100L))
        val calOk = tiltedTracker.calibrateZeroWhileParked(currentSpeedMph = 0.0, nowMs = t0 + 200L)
        assertNotNull("Calibration must succeed while parked", calOk)
        assertEquals(0.0, tiltedTracker.snapshot().currentCombinedG, 0.001)
        assertTrue(abs(calOk!!.first) > 0.1)

        // 5. Auto-scale 1.0G -> 1.5G
        assertEquals(1.0f, TelemetryRenderDataHub.resolveAutoScaleMaxG(0.65f, TelemetryGaugeBucket(peakCombinedG = 0.85)), 0.001f)
        assertEquals(1.5f, TelemetryRenderDataHub.resolveAutoScaleMaxG(1.12f, TelemetryGaugeBucket(peakCombinedG = 0.85)), 0.001f)
        assertEquals(1.5f, TelemetryRenderDataHub.resolveAutoScaleMaxG(0.20f, TelemetryGaugeBucket(peakCombinedG = 1.25)), 0.001f)

        // 6. Offscreen static Bitmap caching & clean recycling
        val renderer = TelemetryGaugeCanvasRenderer(density = 2.0f, densityDpi = 320)
        val targetBitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(targetBitmap)
        val state1G = TelemetryGaugeState(
            slotMode = TelemetrySlotMode.BOTH,
            activeGauge = ActiveTelemetryGauge.G_FORCE,
            liveBucket = TelemetryGaugeBucket(peakCombinedG = 0.70, peakLeftG = 0.55, peakAccelG = 0.45)
        )
        // Multiple frames at same size/DPI/theme/scale -> strictly 1 bitmap build (cache hit!)
        renderer.drawGForceDial(canvas, 0f, 0f, 120f, 120f, state1G, isNight = true, nowMs = 1_000L)
        renderer.drawGForceDial(canvas, 0f, 0f, 120f, 120f, state1G, isNight = true, nowMs = 1_016L)
        renderer.drawGForceDial(canvas, 0f, 0f, 120f, 120f, state1G, isNight = true, nowMs = 1_032L)
        assertEquals("Static G-dial bitmap must be cached across frames", 1, renderer.gDialRebuildCount)
        val firstDialBmp = renderer.currentGDialBitmap()
        assertNotNull(firstDialBmp)
        assertFalse(firstDialBmp!!.isRecycled)

        // Resize -> rebuilds once & drops reference cleanly without HWUI-unsafe manual .recycle()
        renderer.drawGForceDial(canvas, 0f, 0f, 160f, 160f, state1G, isNight = true, nowMs = 1_048L)
        assertEquals(2, renderer.gDialRebuildCount)
        val secondDialBmp = renderer.currentGDialBitmap()!!
        assertTrue("Resize must allocate a fresh cached bitmap", secondDialBmp !== firstDialBmp)
        assertFalse(secondDialBmp.isRecycled)

        // DPI change -> rebuilds cleanly
        renderer.updateDisplayMetrics(newDensity = 1.0f, newDensityDpi = 160)
        renderer.drawGForceDial(canvas, 0f, 0f, 160f, 160f, state1G, isNight = true, nowMs = 1_064L)
        assertEquals(3, renderer.gDialRebuildCount)
        val thirdDialBmp = renderer.currentGDialBitmap()!!
        assertTrue("DPI change must allocate a fresh cached bitmap", thirdDialBmp !== secondDialBmp)
        assertFalse(thirdDialBmp.isRecycled)

        // Altimeter static grid cache hit + release clearing references safely
        val altState = TelemetryGaugeState(
            slotMode = TelemetrySlotMode.BOTH,
            activeGauge = ActiveTelemetryGauge.ALTIMETER,
            isAltitudeLocked = true,
            currentAltitudeMeters = 250.0
        )
        renderer.drawAltimeterGraph(canvas, 0f, 0f, 160f, 80f, altState, useMetricUnits = false, isNight = true)
        renderer.drawAltimeterGraph(canvas, 0f, 0f, 160f, 80f, altState, useMetricUnits = false, isNight = true)
        assertEquals(1, renderer.altGridRebuildCount)

        assertTrue(renderer.hasLiveGDialBitmap())
        assertTrue(renderer.hasLiveAltGridBitmap())
        renderer.release()
        assertFalse(renderer.hasLiveGDialBitmap())
        assertFalse(renderer.hasLiveAltGridBitmap())
        targetBitmap.recycle()
    }

    @Test
    fun item3_altimeterColdStartSpikeGateComplementaryFusionAndMinimumFloor() {
        val tracker = TelemetryGaugeTracker()
        val t0 = 1_000_000L

        // 1. Cold-start gate: accuracy >= 15m holds at ALT -- / GPS <15m
        tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 250.0, hasAccuracy = true, accuracyMeters = 24.0f, nowMs = t0)
        assertFalse(tracker.snapshot().isAltitudeLocked)
        val altDisplayPreLock = tracker.snapshot().copy(activeGauge = ActiveTelemetryGauge.ALTIMETER)
        assertEquals("ALT --", altDisplayPreLock.formatPrimaryValue(useMetricUnits = false))
        assertEquals("GPS <15m", altDisplayPreLock.formatSecondarySummary(useMetricUnits = false))

        // Barometer before GPS lock must NOT prematurely unlock or plot
        tracker.onBarometricPressureSample(pressureHpa = 1005.0f, nowMs = t0 + 200L)
        assertFalse(tracker.snapshot().isAltitudeLocked)

        // 2. GPS accuracy < 15m establishes initial lock
        tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 300.0, hasAccuracy = true, accuracyMeters = 8.0f, nowMs = t0 + 1_000L)
        assertTrue(tracker.snapshot().isAltitudeLocked)
        assertEquals(300.0, tracker.snapshot().currentAltitudeMeters!!, 0.5)

        // Unit formatting: defaults to feet, switches to meters in Metric mode
        val lockedAltView = tracker.snapshot().copy(activeGauge = ActiveTelemetryGauge.ALTIMETER)
        assertTrue(lockedAltView.formatPrimaryValue(useMetricUnits = false).endsWith("ft"))
        assertTrue(lockedAltView.formatPrimaryValue(useMetricUnits = true).endsWith("m"))

        // 3. Single-sample GPS altitude spike (+180m jump in 1s) is strictly rejected
        tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 480.0, hasAccuracy = true, accuracyMeters = 7.0f, nowMs = t0 + 2_000L)
        assertEquals("Single-sample GPS altitude outlier must be rejected", 300.0, tracker.snapshot().currentAltitudeMeters!!, 2.0)

        // 4. Complementary filter: barometer drives smooth short-term delta; GPS slowly re-anchors
        tracker.onBarometricPressureSample(pressureHpa = 1004.5f, nowMs = t0 + 2_500L)
        val afterBaro1 = tracker.snapshot().currentAltitudeMeters!!
        // Dropping pressure (~0.4 hPa drop ~= +3.3m climb) raises fused altitude smoothly
        tracker.onBarometricPressureSample(pressureHpa = 1004.1f, nowMs = t0 + 3_000L)
        val afterBaro2 = tracker.snapshot().currentAltitudeMeters!!
        assertTrue("Barometer pressure drop must smoothly raise fused altitude", afterBaro2 > afterBaro1)
        assertTrue(tracker.snapshot().isBarometricAltitude)

        // Slow GPS re-anchor pulls gently (8% alpha) toward validated GPS to cancel baro drift
        tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 310.0, hasAccuracy = true, accuracyMeters = 6.0f, nowMs = t0 + 4_000L)
        val afterAnchor = tracker.snapshot().currentAltitudeMeters!!
        assertTrue(afterAnchor > afterBaro2 && afterAnchor < 310.0)

        // Optional detector altitude hook participates in fusion cleanly
        tracker.onDetectorAltitudeSample(altitudeMeters = 312.0, nowMs = t0 + 5_000L)
        assertTrue(tracker.snapshot().currentAltitudeMeters!! >= afterAnchor)

        // 5. GPS-only fallback when TYPE_PRESSURE is absent
        val gpsOnlyTracker = TelemetryGaugeTracker()
        gpsOnlyTracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 100.0, hasAccuracy = true, accuracyMeters = 6.0f, nowMs = t0)
        gpsOnlyTracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 120.0, hasAccuracy = true, accuracyMeters = 6.0f, nowMs = t0 + 2_000L)
        assertFalse(gpsOnlyTracker.snapshot().isBarometricAltitude)
        assertTrue(gpsOnlyTracker.snapshot().currentAltitudeMeters!! > 102.0)

        // 6. Dynamic horizontal compression & minimum vertical floor (100 ft Imperial / 30 m Metric)
        val series = TelemetryElevationSeriesBuffer(maxPoints = 32)
        for (i in 0 until 100) {
            series.append(200f + i * 0.5f)
        }
        assertTrue("Horizontal compression must cap series within maxPoints", series.size() in 16..32)

        val flatSamples = floatArrayOf(200f, 201f, 202f)
        val (minImp, maxImp) = TelemetryGaugeCanvasRenderer.computeAltimeterVerticalBounds(flatSamples, 3, useMetricUnits = false)
        val impSpanFeet = (maxImp - minImp) * TelemetryGaugeState.METERS_TO_FEET
        assertTrue("Imperial minimum vertical floor must be >= 100 ft (got $impSpanFeet)", impSpanFeet >= 99.5)

        val (minMet, maxMet) = TelemetryGaugeCanvasRenderer.computeAltimeterVerticalBounds(flatSamples, 3, useMetricUnits = true)
        val metSpanMeters = maxMet - minMet
        assertTrue("Metric minimum vertical floor must be >= 30 m (got $metSpanMeters)", metSpanMeters >= 29.9f)
    }

    // ── Item 4: ~2s Downsampling, Peak Preservation, 25 MB FIFO Cap & Play-Compliant Export ─

    @Test
    fun item4_downsamplingPeakPreservationFifoCapAndPlayCompliantExport() {
        val tempDir = File(context.cacheDir, "phase5_test_logs_${System.nanoTime()}").apply { mkdirs() }
        try {
            // 1. Verify ~2-second downsampling captures both averages AND unflattened signed peaks
            val emitted = mutableListOf<TelemetryLogSample>()
            val tracker = TelemetryGaugeTracker(
                onDownsampledSample = { emitted.add(it) }
            )
            tracker.syncSettings(
                slotMode = TelemetrySlotMode.BOTH,
                activeGauge = ActiveTelemetryGauge.G_FORCE,
                tripMode = TelemetryTripMode.TRIP_1,
                showOnAndroidAuto = true
            )
            tracker.onGpsAltitudeFix(hasAltitude = true, altitudeMeters = 250.0, hasAccuracy = true, accuracyMeters = 5.0f, nowMs = 1_000L)
            tracker.onGravityVectorSample(gxMps2 = 0.0, gyMps2 = 0.0, gzMps2 = TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2)

            // Simulate 2 seconds of mixed light cruising + sharp braking & cornering spike
            for (i in 0 until 20) {
                val ts = 1_000L + i * 100L
                val ax = if (i == 10) 9.80665 * 1.15 else 0.5 // 1.15G right peak spike
                val ay = if (i == 12) -9.80665 * 1.05 else 0.2 // -1.05G braking peak spike
                tracker.onLinearAccelerationSample(axMps2 = ax, ayMps2 = ay, azMps2 = 0.0, nowMs = ts, displayRotation = Surface.ROTATION_0)
            }
            // Trigger 2-second boundary flush at t = 3_050ms
            tracker.onLinearAccelerationSample(axMps2 = 0.2, ayMps2 = 0.1, azMps2 = 0.0, nowMs = 3_050L, displayRotation = Surface.ROTATION_0)

            assertTrue("Expected at least one ~2-second downsampled record", emitted.isNotEmpty())
            val firstWindow = emitted.first()
            assertEquals(TelemetryTripMode.TRIP_1, firstWindow.tripSlot)
            assertNotNull(firstWindow.altitude)
            assertTrue(
                "Window peak lateral G (${firstWindow.peakLateralG}) must exceed averaged lateral G (${firstWindow.avgLateralG})",
                abs(firstWindow.peakLateralG) > abs(firstWindow.avgLateralG)
            )
            assertTrue(
                "Window peak longitudinal G (${firstWindow.peakLongitudinalG}) must exceed averaged longitudinal G (${firstWindow.avgLongitudinalG})",
                abs(firstWindow.peakLongitudinalG) > abs(firstWindow.avgLongitudinalG)
            )

            // 2. Exact Trip 1 & Trip 2 peak-hold metadata survives 2-second averaging & app restarts
            val fullCapRepo = TelemetryLogRepository(baseDir = File(tempDir, "full_cap"))
            assertEquals(25L * 1024L * 1024L, fullCapRepo.maxStorageBytes)

            val exactTrip1 = TelemetryTripPeakMetadata(
                tripSlot = TelemetryTripMode.TRIP_1,
                peakAccelG = 0.74,
                peakBrakeG = 1.08,
                peakLeftG = 0.89,
                peakRightG = 0.96,
                peakCombinedG = 1.18,
                peakLateralG = 0.96,
                gSampleCount = 500,
                lastUpdatedMs = 5_000L
            )
            val exactTrip2 = TelemetryTripPeakMetadata(
                tripSlot = TelemetryTripMode.TRIP_2,
                peakAccelG = 0.61,
                peakBrakeG = 0.82,
                peakLeftG = 0.77,
                peakRightG = 0.71,
                peakCombinedG = 0.91,
                peakLateralG = 0.77,
                gSampleCount = 300,
                lastUpdatedMs = 6_000L
            )
            fullCapRepo.saveTripPeakMetadataSync(exactTrip1, exactTrip2)
            fullCapRepo.appendSamplesSync(
                listOf(
                    firstWindow,
                    TelemetryLogSample(
                        timestamp = 5_100L,
                        avgLongitudinalG = 0.12,
                        peakLongitudinalG = 0.45,
                        avgLateralG = -0.08,
                        peakLateralG = -0.39,
                        altitude = 262.4,
                        tripSlot = TelemetryTripMode.TRIP_2
                    )
                )
            )
            fullCapRepo.shutdown()

            // Simulate fresh process restart with a new repository instance pointing at same dir
            val restartedRepo = TelemetryLogRepository(baseDir = File(tempDir, "full_cap"))
            val (reloadedT1, reloadedT2) = restartedRepo.loadTripPeakMetadataSync()
            assertEquals(0.74, reloadedT1.peakAccelG, 0.0001)
            assertEquals(1.08, reloadedT1.peakBrakeG, 0.0001)
            assertEquals(0.89, reloadedT1.peakLeftG, 0.0001)
            assertEquals(0.96, reloadedT1.peakRightG, 0.0001)
            assertEquals(0.82, reloadedT2.peakBrakeG, 0.0001)

            val mergedBucket = TelemetryGaugeTracker.mergePersistedBucketWithMetadata(
                dataStoreBucket = TelemetryGaugeBucket(),
                sidecarMeta = reloadedT1
            )
            assertEquals(1.08, mergedBucket.peakBrakeG, 0.0001)
            assertEquals(0.89, mergedBucket.peakLeftG, 0.0001)

            // 3. Strict FIFO oldest-first pruning cap verification (deterministic small cap)
            val fifoRepo = TelemetryLogRepository(
                baseDir = File(tempDir, "fifo_cap"),
                maxStorageBytes = 3_000L,
                maxSegmentBytes = 900L
            )
            val batch = (1..45).map { idx ->
                TelemetryLogSample(
                    timestamp = 1_700_000_000_000L + idx * 2_000L,
                    avgLongitudinalG = 0.10,
                    peakLongitudinalG = 0.35,
                    avgLateralG = -0.05,
                    peakLateralG = -0.25,
                    altitude = 200.0 + idx,
                    tripSlot = TelemetryTripMode.TRIP_1
                )
            }
            val statsAfterFifo = fifoRepo.appendSamplesSync(batch)
            assertTrue(
                "Retained log size (${statsAfterFifo.usedBytes} B) must not exceed FIFO cap (3000 B)",
                statsAfterFifo.usedBytes <= 3_000L
            )
            assertTrue("Oldest segments must have been pruned automatically", statsAfterFifo.prunedSegmentCount > 0)
            val retained = fifoRepo.readSamplesSync(TelemetryExportScope.ALL)
            assertTrue(retained.isNotEmpty())
            assertEquals("Newest sample must be preserved after FIFO pruning", batch.last().timestamp, retained.last().timestamp)
            assertTrue("Oldest sample must have been pruned first (FIFO)", retained.first().timestamp > batch.first().timestamp)
            fifoRepo.shutdown()

            // 4. Play-compliant timestamped CSV & JSON export + scope filtering + FileProvider share intent
            val trip1Only = restartedRepo.readSamplesSync(TelemetryExportScope.TRIP_1)
            val trip2Only = restartedRepo.readSamplesSync(TelemetryExportScope.TRIP_2)
            assertEquals(1, trip1Only.size)
            assertEquals(1, trip2Only.size)

            val allSamples = restartedRepo.readSamplesSync(TelemetryExportScope.ALL)
            val csv = TelemetryLogExporter.buildCsv(allSamples, reloadedT1, reloadedT2, TelemetryExportScope.ALL, 1_764_343_842_000L)
            assertTrue(csv.contains("timestamp,timestampIsoUtc,avgLongitudinalG,peakLongitudinalG,avgLateralG,peakLateralG,altitude,tripSlot"))
            assertTrue(csv.contains("# trip1_peaks,peakAccelG=0.7400,peakBrakeG=1.0800,peakLeftG=0.8900,peakRightG=0.9600"))
            assertTrue(csv.contains("TRIP_1"))
            assertTrue(csv.contains("TRIP_2"))

            val jsonStr = TelemetryLogExporter.buildJson(allSamples, reloadedT1, reloadedT2, TelemetryExportScope.ALL, 1_764_343_842_000L)
            val parsedJson = JSONObject(jsonStr)
            assertEquals("RadarHUD", parsedJson.getString("generator"))
            assertEquals(2, parsedJson.getInt("sampleCount"))
            val tripMetaJson = parsedJson.getJSONObject("tripPeakMetadata")
            assertEquals(1.08, tripMetaJson.getJSONObject("TRIP_1").getDouble("peakBrakeG"), 0.0001)
            assertEquals(0.89, tripMetaJson.getJSONObject("TRIP_1").getDouble("peakLeftG"), 0.0001)
            assertEquals(2, parsedJson.getJSONArray("samples").length())

            val csvFilename = TelemetryLogExporter.buildTimestampedFilename(
                TelemetryExportScope.TRIP_1,
                TelemetryExportFormat.CSV,
                1_764_343_842_000L
            )
            assertTrue(csvFilename.startsWith("radarhud_telemetry_trip1_") && csvFilename.endsWith(".csv"))

            val exportedFile = TelemetryLogExporter.writeCacheExportFile(
                context = context,
                scope = TelemetryExportScope.ALL,
                format = TelemetryExportFormat.JSON,
                content = jsonStr,
                nowMs = 1_764_343_842_000L
            )
            assertTrue(exportedFile.exists() && exportedFile.length() > 0L)
            val chooser = TelemetryLogExporter.buildShareIntent(context, exportedFile, TelemetryExportScope.ALL, TelemetryExportFormat.JSON)
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val innerSend = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            assertNotNull(innerSend)
            assertEquals(Intent.ACTION_SEND, innerSend!!.action)
            assertEquals("application/json", innerSend.type)
            assertTrue((innerSend.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            restartedRepo.shutdown()

            // 5. Play policy check: zero legacy external storage permissions in merged manifest
            val pkgInfo = context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_PERMISSIONS
            )
            val requestedPerms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
            assertFalse(
                "WRITE_EXTERNAL_STORAGE must NOT be declared in AndroidManifest.xml",
                requestedPerms.contains(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            )
            assertFalse(
                "READ_EXTERNAL_STORAGE must NOT be declared in AndroidManifest.xml",
                requestedPerms.contains(android.Manifest.permission.READ_EXTERNAL_STORAGE)
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
