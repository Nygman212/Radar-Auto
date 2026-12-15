package com.example

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.db.RouteBreadcrumbEntity
import com.example.heatmap.AlertEncounterTracker
import com.example.overlays.WzSabreMarkerDrawables
import com.example.service.NavigatorHolder
import com.example.service.RouteBreadcrumbRepository
import com.example.service.SessionGeospatialExporter
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.ActiveTripTelemetry
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.EvRangeAlertTier
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.EvVehicleConfig
import com.example.state.FilterMode
import com.example.state.GpsLossMuteState
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleProfile
import com.example.trip.TripSessionTracker
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenR8BleManager
import com.example.auto.TurnSubPillBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1116VerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetSharedState()
    }

    @After
    fun tearDown() {
        resetSharedState()
    }

    private fun resetSharedState() {
        NavigatorHolder.cleanup()
        RadarAppState.clearTransientLaserJammerState()
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.setR8Muted(false, dispatchHardwareCommand = false)
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateSpeedLimitMph(null)
        RadarAppState.applyActiveVehicleProfile(VehicleProfile.presetMachE())
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.UNIDEN_R8)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateCarHardwareEnergyProfile(null)
        RadarAppState.resetEvTripBaseline(clearEnergyReadings = true)
        RadarAppState.updateActiveTrip(ActiveTripTelemetry())
        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
        RadarAppState.updateActiveSabreBannerQueue(emptyList())
        RadarAppState.clearThreatBanner()
    }

    // -------------------------------------------------------------------------
    // 1. EvRangeEstimator: Blended Arrival %/Range, Low-Energy/kWh Fallback & Charge Reset
    // -------------------------------------------------------------------------

    @Test
    fun evRangeEstimator_blendsTripEfficiencyFallsBackToKwhAndResetsOnBatteryRise() {
        // 1a. GOM (70% / 210 mi = 0.3333%/mi) blended 50% with live trip burn (15% over 15 mi = 1.0%/mi)
        // => blendedPctPerMile = 0.6667%/mi => 30 mi remaining costs 20% => 50% arrival & 150 mi equivalent range.
        val blended = EvRangeEstimator.compute(
            batteryPercent = 70f,
            rangeRemainingMeters = (210.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLowEnergy = false,
            evConfig = EvVehicleConfig(isElectricVehicle = true),
            avatarModel = VehicleAvatarModel.MACH_E,
            carHardwareIsElectric = true,
            remainingRouteMiles = 30.0,
            tripDrivenMiles = 15.0,
            tripStartBatteryPercent = 85f,
            updatedAtMs = 1_000L
        )
        assertTrue(blended.isElectricSourceActive)
        assertEquals(70f, blended.batteryPercent!!, 0.01f)
        assertEquals(210.0, blended.currentRangeMiles!!, 0.5)
        assertEquals(50, blended.estimatedArrivalPercent)
        assertEquals(150.0, blended.estimatedArrivalRangeMiles!!, 1.0)
        assertEquals(EvRangeAlertTier.NORMAL, blended.freeDriveAlertTier)
        assertEquals(EvRangeAlertTier.NORMAL, blended.arrivalAlertTier)

        // 1b. Omitted rangeRemainingMeters -> falls back to evUsableBatteryKwh * evBaselineMiPerKwh
        // + lowEnergy flag escalates NORMAL -> AMBER
        val kwhFallback = EvRangeEstimator.compute(
            batteryPercent = 80f,
            rangeRemainingMeters = null,
            isLowEnergy = true,
            evConfig = EvVehicleConfig(
                isElectricVehicle = true,
                evUsableBatteryKwh = 90.0,
                evBaselineMiPerKwh = 3.0
            ),
            avatarModel = VehicleAvatarModel.SEDAN,
            carHardwareIsElectric = true,
            remainingRouteMiles = 27.0,
            updatedAtMs = 2_000L
        )
        assertTrue(kwhFallback.isElectricSourceActive)
        assertEquals(216.0, kwhFallback.currentRangeMiles!!, 0.5)
        assertEquals(70, kwhFallback.estimatedArrivalPercent)
        assertEquals(189.0, kwhFallback.estimatedArrivalRangeMiles!!, 0.5)
        assertEquals(EvRangeAlertTier.AMBER, kwhFallback.freeDriveAlertTier)
        assertEquals(EvRangeAlertTier.NORMAL, kwhFallback.arrivalAlertTier)

        // Built-in known-EV pack default resolves automatically when evUsableBatteryKwh == null
        val presetKwhFallback = EvRangeEstimator.compute(
            batteryPercent = 50f,
            rangeRemainingMeters = null,
            evConfig = EvVehicleConfig(isElectricVehicle = null, evUsableBatteryKwh = null, evBaselineMiPerKwh = 3.0),
            avatarModel = VehicleAvatarModel.MACH_E, // 91.0 kWh default
            carHardwareIsElectric = null,
            updatedAtMs = 3_000L
        )
        assertEquals((91.0 * 3.0) * 0.5, presetKwhFallback.currentRangeMiles!!, 0.5)

        // 1c. Battery-rise charging baseline reset in RadarAppState
        assertEquals(2.0, EvRangeEstimator.CHARGING_RESET_RISE_PCT, 0.001)
        val dest = RouteDestination("dest_ev", "Charger", "1 Main St", 40.78, -73.98)
        RadarAppState.updateActiveDestination(dest)
        RadarAppState.updateNavStepPreview(
            NavStepPreview(
                instruction = "Continue",
                roadName = "I-95",
                distanceMeters = 5_000,
                remainingMeters = (60.0 * EvRangeEstimator.METERS_PER_MILE).roundToInt(),
                remainingSeconds = 3_600
            )
        )
        RadarAppState.updateCarHardwareEnergyProfile(true)
        RadarAppState.updateActiveTrip(
            ActiveTripTelemetry(isActive = true, startedAtMs = 10_000L, distanceMeters = 0.0)
        )
        // Baseline: 80% @ 240 mi GOM (0.3333%/mi), 60 mi left -> 60% arrival
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 80f,
            rangeRemainingMeters = (240.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = 10_000L
        )
        assertEquals(60, RadarAppState.evTelemetryState.value.estimatedArrivalPercent)

        // Heavy 15% drop over 15 mi -> 65% @ 195 mi GOM blended with 1.0%/mi = 0.6667%/mi => 60 mi costs ~40% => ~25% arrival
        RadarAppState.updateActiveTrip(
            ActiveTripTelemetry(
                isActive = true,
                startedAtMs = 10_000L,
                distanceMeters = 15.0 * EvRangeEstimator.METERS_PER_MILE
            )
        )
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 65f,
            rangeRemainingMeters = (195.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = 20_000L
        )
        val preChargeArrival = RadarAppState.evTelemetryState.value.estimatedArrivalPercent!!
        assertTrue("Expected heavy trip blend to drop arrival estimate well below GOM (45%), got $preChargeArrival", preChargeArrival <= 30)

        // Small regen fluctuation (+0.5% < CHARGING_RESET_RISE_PCT) must NOT reset the burn baseline
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 65.5f,
            rangeRemainingMeters = (196.5 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = 21_000L
        )
        val afterSmallRegenArrival = RadarAppState.evTelemetryState.value.estimatedArrivalPercent!!
        assertTrue("Minor regen jitter must not discard trip efficiency baseline ($afterSmallRegenArrival)", afterSmallRegenArrival < 40)

        // Fast-charge stop / battery rise >= CHARGING_RESET_RISE_PCT (+2.0%): baseline resets cleanly
        // Re-anchor baseline at 70% @ 210 mi GOM => 60 mi left uses pure GOM -> 50% arrival (not penalized by prior leg)
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 70f,
            rangeRemainingMeters = (210.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = 30_000L
        )
        assertEquals(50, RadarAppState.evTelemetryState.value.estimatedArrivalPercent)
    }

    // -------------------------------------------------------------------------
    // 2. EV Alert Tier Thresholds (< 50 mi / < 80 km Amber, < 20 mi / < 32 km Red)
    //    & Android Auto Active-Trip Arrival-Percentage-Only Formatting
    // -------------------------------------------------------------------------

    @Test
    fun evAlertTiersAndAaActiveTripArrivalPercentFormatting_enforceThresholdsAndCompactText() {
        fun evStateAtRange(rangeMi: Double?, battPct: Float = 84f, arrivalPct: Int? = 84, arrivalMi: Double? = rangeMi) =
            EvTelemetryState(
                batteryPercent = battPct,
                currentRangeMiles = rangeMi,
                estimatedArrivalPercent = arrivalPct,
                estimatedArrivalRangeMiles = arrivalMi,
                isElectricSourceActive = true,
                updatedAtMs = 10_000L
            )

        // Free-Drive Imperial thresholds (< 50 mi Amber, < 20 mi Red)
        assertEquals(
            EvRangeAlertTier.NORMAL,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(evStateAtRange(50.0), useMetricUnits = false)
        )
        assertEquals(
            EvRangeAlertTier.AMBER,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(evStateAtRange(49.5), useMetricUnits = false)
        )
        assertEquals(
            EvRangeAlertTier.AMBER,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(evStateAtRange(20.0), useMetricUnits = false)
        )
        assertEquals(
            EvRangeAlertTier.RED,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(evStateAtRange(19.5), useMetricUnits = false)
        )

        // Free-Drive Metric thresholds (< 80 km Amber, < 32 km Red)
        val milesPerKm = 1.0 / 1.609344
        assertEquals(
            EvRangeAlertTier.NORMAL,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(evStateAtRange(80.5 * milesPerKm), useMetricUnits = true)
        )
        assertEquals(
            EvRangeAlertTier.AMBER,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(evStateAtRange(79.5 * milesPerKm), useMetricUnits = true)
        )
        assertEquals(
            EvRangeAlertTier.AMBER,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(evStateAtRange(32.5 * milesPerKm), useMetricUnits = true)
        )
        assertEquals(
            EvRangeAlertTier.RED,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(evStateAtRange(31.5 * milesPerKm), useMetricUnits = true)
        )

        // Low-energy escalation elevates NORMAL -> AMBER while preserving RED
        assertEquals(
            EvRangeAlertTier.AMBER,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(
                evStateAtRange(180.0),
                useMetricUnits = false,
                isLowEnergy = true
            )
        )
        assertEquals(
            EvRangeAlertTier.RED,
            TurnSubPillBinder.resolveFreeDriveEvAlertTier(
                evStateAtRange(15.0),
                useMetricUnits = false,
                isLowEnergy = true
            )
        )

        // Arrival alert tier thresholds
        assertEquals(EvRangeAlertTier.NORMAL, TurnSubPillBinder.resolveArrivalEvAlertTier(evStateAtRange(55.0)))
        assertEquals(EvRangeAlertTier.AMBER, TurnSubPillBinder.resolveArrivalEvAlertTier(evStateAtRange(48.0)))
        assertEquals(EvRangeAlertTier.RED, TurnSubPillBinder.resolveArrivalEvAlertTier(evStateAtRange(19.0)))

        // AA active-trip formatting must be arrival-percentage-only (never miles, km, or kWh)
        val formatted84 = TurnSubPillBinder.formatActiveTripArrivalEvPercent(
            evStateAtRange(rangeMi = 210.0, battPct = 92f, arrivalPct = 84, arrivalMi = 176.4),
            nowMs = 15_000L
        )
        assertEquals("⚡ 84%", formatted84)
        assertFalse(formatted84.contains("mi", ignoreCase = true))
        assertFalse(formatted84.contains("km", ignoreCase = true))
        assertFalse(formatted84.contains("kwh", ignoreCase = true))

        // Upper clamp to 99% and stale telemetry (> 15 min) hide guard
        assertEquals(
            "⚡ 99%",
            TurnSubPillBinder.formatActiveTripArrivalEvPercent(
                evStateAtRange(rangeMi = 250.0, arrivalPct = 100),
                nowMs = 15_000L
            )
        )
        assertEquals(
            "",
            TurnSubPillBinder.formatActiveTripArrivalEvPercent(
                evStateAtRange(rangeMi = 210.0, arrivalPct = 84),
                nowMs = 10_000L + TurnSubPillBinder.EV_TELEMETRY_STALE_WINDOW_MS + 1L
            )
        )
    }

    // -------------------------------------------------------------------------
    // 3. Quick Reroute: Rejected-Corridor Expiry (60 s / 300 m) & Straight-Ahead ETA Cap
    // -------------------------------------------------------------------------

    @Test
    fun quickReroute_enforcesRejectedCorridor60s300mExpiryAndStraightAheadEtaCap() {
        assertEquals(60_000L, NavigatorHolder.REJECTED_CORRIDOR_TTL_MS)
        assertEquals(300.0, NavigatorHolder.REJECTED_CORRIDOR_EXPIRE_DISTANCE_METERS, 0.001)
        assertEquals(300, NavigatorHolder.STRAIGHT_AHEAD_ETA_EXTRA_SECONDS)
        assertEquals(1.25, NavigatorHolder.STRAIGHT_AHEAD_ETA_MAX_MULTIPLIER, 0.001)

        val origin = LatLngPoint(40.7642, -73.9964)
        val northPt = LatLngPoint(40.7687, -73.9964) // ~500m north
        val dest = RouteDestination("dest_nav", "Target", "100 Main St", 40.78, -73.99)
        val plan = OpenRoutePlan(
            destination = dest,
            points = listOf(origin, northPt),
            steps = listOf(
                OpenRouteStep(
                    instruction = "Turn left onto W 48th St",
                    roadName = "W 48th St",
                    maneuverLat = 40.7646,
                    maneuverLng = -73.9964,
                    distanceMeters = 500,
                    durationSeconds = 60,
                    maneuverDirection = ManeuverDirection.LEFT
                )
            ),
            totalDistanceMeters = 500,
            totalDurationSeconds = 60,
            routeSummary = "W 48th St"
        )
        val fingerprint = NavigatorHolder.computeRouteCorridorFingerprint(plan)

        val recordMethod = NavigatorHolder::class.java.declaredMethods
            .first { it.name == "recordRejectedCorridor" }
            .apply { isAccessible = true }
        val isRejectedMethod = NavigatorHolder::class.java.declaredMethods
            .first { it.name == "isCorridorFingerprintRejected" }
            .apply { isAccessible = true }

        val t0 = 100_000L
        recordMethod.invoke(NavigatorHolder, plan, origin, t0)

        // Within 60 s and <= 300 m -> still rejected
        val nearbyOrigin150m = NavigatorHolder.projectPointAhead(origin, 0.0, 150.0)
        assertTrue(isRejectedMethod.invoke(NavigatorHolder, fingerprint, t0 + 59_000L, nearbyOrigin150m) as Boolean)

        // Past 60 s TTL -> expired cleanly
        assertFalse(isRejectedMethod.invoke(NavigatorHolder, fingerprint, t0 + 60_001L, origin) as Boolean)

        // Re-record at t1, then move > 300 m -> expired cleanly by displacement
        val t1 = 200_000L
        recordMethod.invoke(NavigatorHolder, plan, origin, t1)
        val movedOrigin320m = NavigatorHolder.projectPointAhead(origin, 0.0, 320.0)
        assertTrue(isRejectedMethod.invoke(NavigatorHolder, fingerprint, t1 + 5_000L, nearbyOrigin150m) as Boolean)
        assertFalse(isRejectedMethod.invoke(NavigatorHolder, fingerprint, t1 + 5_000L, movedOrigin320m) as Boolean)

        // Straight-ahead continuation ETA cap: max(baseline + 5 min, baseline * 1.25)
        // Short route (10 min = 600s): max = max(900s, 750s) = 900s (+5 min governs)
        assertTrue(NavigatorHolder.isStraightAheadEtaAcceptable(candidateDurationSec = 900, baselineRemainingSec = 600))
        assertFalse(NavigatorHolder.isStraightAheadEtaAcceptable(candidateDurationSec = 901, baselineRemainingSec = 600))
        // Longer route (40 min = 2400s): max = max(2700s, 3000s) = 3000s (1.25x governs)
        assertTrue(NavigatorHolder.isStraightAheadEtaAcceptable(candidateDurationSec = 3_000, baselineRemainingSec = 2_400))
        assertFalse(NavigatorHolder.isStraightAheadEtaAcceptable(candidateDurationSec = 3_001, baselineRemainingSec = 2_400))
    }

    // -------------------------------------------------------------------------
    // 4. Breadcrumbs: < 1.5 mph Stationary Drift Gate & Monotonic Arc-Length Timestamps
    // -------------------------------------------------------------------------

    @Test
    fun breadcrumbs_suppressStationaryDriftAndEmitMonotonicProportionalTimestamps() {
        assertEquals(1.5, RouteBreadcrumbRepository.STATIONARY_DRIFT_SPEED_MPH, 0.001)

        // 4a. Stationary red-light drift gate (< 1.5 mph)
        assertFalse(RouteBreadcrumbRepository.shouldAllowSlowOrStationaryRecord(0.0, 4.0f, 15.0))
        assertFalse(RouteBreadcrumbRepository.shouldAllowSlowOrStationaryRecord(1.2, 20.0f, 15.0))
        assertFalse(RouteBreadcrumbRepository.shouldAllowSlowOrStationaryRecord(1.2, 6.0f, 8.0))
        assertTrue(RouteBreadcrumbRepository.shouldAllowSlowOrStationaryRecord(1.2, 8.0f, 14.0))
        assertTrue(RouteBreadcrumbRepository.shouldAllowSlowOrStationaryRecord(1.6, 25.0f, 3.0))

        // 4b. Distance-proportional monotonic polyline timestamps without 1 ms leaps
        val p0 = LatLngPoint(40.7642, -73.9964)
        val p1 = NavigatorHolder.projectPointAhead(p0, 0.0, 25.0)
        val p2 = NavigatorHolder.projectPointAhead(p0, 0.0, 75.0)
        val p3 = NavigatorHolder.projectPointAhead(p0, 0.0, 100.0)
        val prevTs = 1_000_000L
        val nowMs = 1_010_000L // 10 seconds total

        val segments = RouteBreadcrumbRepository.buildTimedPolylineSegments(
            path = listOf(p0, p1, p2, p3),
            prevTs = prevTs,
            nowMs = nowMs
        )
        assertEquals(3, segments.size)
        assertEquals(1_002_500L, segments[0].third)
        assertEquals(1_007_500L, segments[1].third)
        assertEquals(1_010_000L, segments[2].third)

        // Every consecutive timestamp strictly increases by well over 10 ms
        var lastTs = prevTs
        for ((a, b, ts) in segments) {
            assertTrue("Expected strictly increasing timestamp ($ts > $lastTs)", ts > lastTs)
            assertTrue("Expected non-1ms spacing (dt=${ts - lastTs} ms)", (ts - lastTs) > 10L)
            assertTrue(com.example.sabre.AheadFilter.haversineMeters(a, b) >= 1.5)
            lastTs = ts
        }

        // Spatial leap > 2m in <= 10 ms is rejected cleanly
        val syntheticLeap = RouteBreadcrumbRepository.buildTimedPolylineSegments(
            path = listOf(p0, p2),
            prevTs = 1_000L,
            nowMs = 1_005L
        )
        assertTrue("<= 10 ms > 2m spatial leap must return emptyList", syntheticLeap.isEmpty())

        // Exporter trackpoint materialization also produces strictly monotonic timestamps without <= 5ms leaps > 5m
        val entities = segments.mapIndexed { idx, (a, b, ts) ->
            RouteBreadcrumbEntity(
                id = (idx + 1).toLong(),
                startLat = a.lat,
                startLng = a.lng,
                endLat = b.lat,
                endLng = b.lng,
                corridorKey = "k$idx",
                recordedAtMs = ts,
                tripSessionId = "trip_1"
            )
        }
        val trackPoints = SessionGeospatialExporter.materializeSanitizedTrackpoints(entities)
        assertEquals(4, trackPoints.size)
        for (i in 1 until trackPoints.size) {
            val dt = trackPoints[i].third - trackPoints[i - 1].third
            assertTrue("Exporter timestamps must strictly increase (dt=$dt)", dt > 1L)
        }
    }

    // -------------------------------------------------------------------------
    // 5. Speed-Limit Auto-Mute Hysteresis & MRCD 10s / 150m / <=35° Coalescing
    // -------------------------------------------------------------------------

    @Test
    fun speedLimitAutoMuteHysteresis_andMrcdInMotionCoalescing_workAsSpecified() {
        assertEquals(2.0, UnidenTelemetryCoordinator.SPEED_LIMIT_MUTE_ENTER_MARGIN_MPH, 0.001)
        assertEquals(3.0, UnidenTelemetryCoordinator.SPEED_LIMIT_MUTE_EXIT_MARGIN_MPH, 0.001)
        assertEquals(2_000L, UnidenTelemetryCoordinator.SPEED_LIMIT_MUTE_DWELL_MS)
        assertEquals(1_500L, UnidenTelemetryCoordinator.AUTO_BLE_MUTE_COOLDOWN_MS)

        // 5a. Speed-Limit Auto-Mute Hysteresis + 2,000ms Dwell + 1,500ms Cooldown + Protected Band Exempt
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val audioManager = AlertAudioManager(context)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val txCommands = mutableListOf<DetectorCommand>()
        var fakeClockMs = 10_000L
        val coordinator = UnidenTelemetryCoordinator(
            context = context,
            scope = scope,
            bleManager = bleManager,
            audioManager = audioManager,
            tripTracker = TripSessionTracker(),
            sendActiveAdapterCommand = { cmd ->
                txCommands.add(cmd)
                true
            },
            clockMs = { fakeClockMs }
        )
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }

        try {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected("R8w Test", "AA:BB:CC:DD:EE:01", isMuted = false)
            )
            RadarAppState.updateSettings(
                RadarHudSettings(
                    quietBelowSpeedLimit = true,
                    muteAllAlertsUnderSpeedLimit = false,
                    speedThresholdSuppressionEnabled = false,
                    autoLockoutsEnabled = true,
                    bsmFilterEnabled = false,
                    lowSpeedQuietMph = 0,
                    ttsEnabled = false
                )
            )
            RadarAppState.updateSpeedLimitMph(50)

            fun pushKAlert(
                speedMph: Double,
                nowMs: Long,
                alertId: String = "k_hyst_1",
                isMuted: Boolean = false
            ) {
                fakeClockMs = nowMs
                RadarAppState.updateLocation(
                    Location("gps").apply {
                        latitude = 40.7642
                        longitude = -73.9964
                        speed = (speedMph / 2.23693629).toFloat()
                        accuracy = 5f
                        time = nowMs
                    }
                )
                coordinator.handleAlert(
                    alert = UnidenAlert(
                        id = alertId,
                        band = RadarBand.K,
                        frequencyGhz = 24.150,
                        signalBars = 5,
                        direction = RadarDirection.FRONT,
                        isMuted = isMuted,
                        timestampMs = nowMs
                    ),
                    cachedAutoMuteZones = emptyList(),
                    cachedLockoutRules = emptyList(),
                    capabilities = DetectorCapabilities.UNIDEN_R8,
                    nowMs = nowMs,
                    onCompletedEncounter = {}
                )
            }

            // Promote K-band alert through 1,500ms SessionManager debounce at 45 mph (<= 50 onset -> muted)
            pushKAlert(speedMph = 45.0, nowMs = 10_000L)
            pushKAlert(speedMph = 45.0, nowMs = 11_700L)
            assertTrue(RadarAppState.activeAlertSuppressionReason.value?.contains("Quiet <= Speed Limit") == true)
            assertEquals(listOf(DetectorCommand.Mute), txCommands)

            // Simulate detector confirming hardware mute
            RadarAppState.setR8Muted(true, dispatchHardwareCommand = false)

            // 52 mph (< 50 + 3 = 53) must stay muted even after > 2,000 ms
            txCommands.clear()
            fakeClockMs = 14_000L
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(52.0, 50, emptyList(), emptyList(), 14_000L)
            fakeClockMs = 16_500L
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(52.0, 50, emptyList(), emptyList(), 16_500L)
            assertTrue(RadarAppState.activeAlertSuppressionReason.value?.contains("Quiet <= Speed Limit") == true)
            assertTrue("52 mph (< limit + 3) must not send Unmute", txCommands.isEmpty())

            // 53 mph (>= limit + 3): dwell starts at 17_000, still held muted at 18_800 (< 2,000ms), unmutes at 19_100 (>= 2,000ms)
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(53.0, 50, emptyList(), emptyList(), 17_000L)
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(53.0, 50, emptyList(), emptyList(), 18_800L)
            assertTrue(RadarAppState.activeAlertSuppressionReason.value?.contains("Quiet <= Speed Limit") == true)
            assertTrue("Dwell 1,800ms < 2,000ms must not unmute yet", txCommands.isEmpty())

            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(53.0, 50, emptyList(), emptyList(), 19_100L)
            assertNull(RadarAppState.activeAlertSuppressionReason.value)
            assertEquals(listOf(DetectorCommand.Unmute), txCommands)

            // Dropping to 49 mph (> limit - 2 = 48) stays unmuted even after > 2,000ms
            txCommands.clear()
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(49.0, 50, emptyList(), emptyList(), 20_000L)
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(49.0, 50, emptyList(), emptyList(), 23_000L)
            assertNull(RadarAppState.activeAlertSuppressionReason.value)
            assertTrue("49 mph (> limit - 2) must stay unmuted", txCommands.isEmpty())

            // Dropping to 48 mph (<= limit - 2) re-mutes only after 2,000ms dwell
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(48.0, 50, emptyList(), emptyList(), 24_000L)
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(48.0, 50, emptyList(), emptyList(), 25_800L)
            assertNull(RadarAppState.activeAlertSuppressionReason.value)
            coordinator.reevaluateActiveAlertForSpeedOrLimitChange(48.0, 50, emptyList(), emptyList(), 26_100L)
            assertTrue(RadarAppState.activeAlertSuppressionReason.value?.contains("Quiet <= Speed Limit") == true)
            assertEquals(listOf(DetectorCommand.Mute), txCommands)

            // Verify 1,500ms BLE cooldown blocks a follow-up auto-mute write for same signature within 1,500ms
            txCommands.clear()
            RadarAppState.setR8Muted(false, dispatchHardwareCommand = false)
            pushKAlert(speedMph = 45.0, nowMs = 27_000L, alertId = "k_hyst_cooldown", isMuted = false)
            assertTrue("Follow-up BLE mute within 1,500ms cooldown must be suppressed", txCommands.isEmpty())

            // Verify Laser, Ka, and POP remain strictly exempt even with muteAllAlertsUnderSpeedLimit = true
            txCommands.clear()
            RadarAppState.updateSettings(
                RadarHudSettings(
                    quietBelowSpeedLimit = true,
                    muteAllAlertsUnderSpeedLimit = true,
                    speedThresholdSuppressionEnabled = false,
                    bsmFilterEnabled = false,
                    ttsEnabled = false
                )
            )
            for ((bandIdx, protectedBand) in listOf(RadarBand.LASER, RadarBand.KA, RadarBand.POP).withIndex()) {
                val baseTime = 40_000L + bandIdx * 10_000L
                val freq = when (protectedBand) {
                    RadarBand.KA -> 34.712
                    RadarBand.POP -> 33.800
                    else -> null
                }
                RadarAppState.updateLocation(
                    Location("gps").apply {
                        latitude = 40.7642
                        longitude = -73.9964
                        speed = (25.0 / 2.23693629).toFloat()
                        accuracy = 5f
                        time = baseTime
                    }
                )
                coordinator.handleAlert(
                    alert = UnidenAlert(
                        id = "protected_${protectedBand.name}",
                        band = protectedBand,
                        frequencyGhz = freq,
                        signalBars = 6,
                        direction = RadarDirection.FRONT,
                        isMuted = false,
                        timestampMs = baseTime
                    ),
                    cachedAutoMuteZones = emptyList(),
                    cachedLockoutRules = emptyList(),
                    capabilities = DetectorCapabilities.UNIDEN_R8,
                    nowMs = baseTime,
                    onCompletedEncounter = {}
                )
                assertNull(
                    "${protectedBand.name} must remain unmuted under speed limit",
                    RadarAppState.activeAlertSuppressionReason.value
                )
            }
            assertTrue(
                "Protected bands must never emit speed-limit BLE Mute TX (actual=$txCommands)",
                txCommands.none { it == DetectorCommand.Mute }
            )
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }

        // 5b. MRCD in-motion encounter coalescing (<= 10 s / <= 150 m / <= 35°)
        assertEquals(10_000L, AlertEncounterTracker.IN_MOTION_RELOCK_WINDOW_MS)
        assertEquals(150.0, AlertEncounterTracker.IN_MOTION_RELOCK_MAX_DISPLACEMENT_METERS, 0.001)
        assertEquals(35.0, AlertEncounterTracker.IN_MOTION_RELOCK_MAX_HEADING_DELTA_DEG, 0.001)
        assertTrue(AlertEncounterTracker.isInMotionCoalesceEligibleBand(RadarBand.MRCD))

        val tracker = AlertEncounterTracker("trip_mrcd")
        val p0 = LatLngPoint(40.7642, -73.9964)
        fun locAt(pt: LatLngPoint, bearingDeg: Float, timeMs: Long) = Location("gps").apply {
            latitude = pt.lat
            longitude = pt.lng
            bearing = bearingDeg
            speed = (35.0 / 2.23693629).toFloat()
            accuracy = 5f
            time = timeMs
        }
        fun mrcdAlert(nowMs: Long) = UnidenAlert(
            id = "mrcd_$nowMs",
            band = RadarBand.MRCD,
            frequencyGhz = 24.100,
            signalBars = 5,
            direction = RadarDirection.FRONT,
            isMuted = false,
            timestampMs = nowMs
        )

        tracker.onAlertPacket(mrcdAlert(1_000L), locAt(p0, 0f, 1_000L), 35.0, 45, "NY-9A", emptyList(), 1_000L)
        val firstClosed = tracker.onAlertPacket(null, locAt(p0, 0f, 2_600L), 35.0, 45, "NY-9A", emptyList(), 2_600L)
        assertNotNull(firstClosed)

        // Re-detect within 6s (gap 6s <= 10s), 100m (<= 150m), +25° heading (<= 35°) -> coalesces back to SAME encounter ID
        val pWithin = NavigatorHolder.projectPointAhead(p0, 0.0, 100.0)
        val resumed = tracker.onAlertPacket(
            mrcdAlert(7_000L),
            locAt(pWithin, 25f, 7_000L),
            35.0,
            45,
            "NY-9A",
            emptyList(),
            7_000L
        )
        assertNull("Resumed MRCD session should stay open rather than emitting a split encounter", resumed)
        val coalescedFinal = tracker.forceFlush()!!
        assertEquals(firstClosed!!.id, coalescedFinal.id)

        // Exceed heading delta (> 35°): 50° vs 25° = 25°, try 70° vs 25° = 45° -> splits into NEW encounter ID
        tracker.reset()
        tracker.onAlertPacket(mrcdAlert(10_000L), locAt(p0, 0f, 10_000L), 35.0, 45, "NY-9A", emptyList(), 10_000L)
        val splitHeadingBase = tracker.onAlertPacket(null, locAt(p0, 0f, 11_600L), 35.0, 45, "NY-9A", emptyList(), 11_600L)!!
        val pShort = NavigatorHolder.projectPointAhead(p0, 0.0, 60.0)
        tracker.onAlertPacket(mrcdAlert(14_000L), locAt(pShort, 45f, 14_000L), 35.0, 45, "NY-9A", emptyList(), 14_000L)
        val splitHeadingNew = tracker.forceFlush()!!
        assertNotEquals("Heading delta > 35° must start a new encounter", splitHeadingBase.id, splitHeadingNew.id)

        // Exceed distance (> 150 m) -> splits into NEW encounter ID
        tracker.reset()
        tracker.onAlertPacket(mrcdAlert(20_000L), locAt(p0, 0f, 20_000L), 35.0, 45, "NY-9A", emptyList(), 20_000L)
        val splitDistBase = tracker.onAlertPacket(null, locAt(p0, 0f, 21_600L), 35.0, 45, "NY-9A", emptyList(), 21_600L)!!
        val pFar = NavigatorHolder.projectPointAhead(p0, 0.0, 175.0)
        tracker.onAlertPacket(mrcdAlert(24_000L), locAt(pFar, 0f, 24_000L), 35.0, 45, "NY-9A", emptyList(), 24_000L)
        val splitDistNew = tracker.forceFlush()!!
        assertNotEquals("Displacement > 150m must start a new encounter", splitDistBase.id, splitDistNew.id)

        // Exceed time window (> 10 s) -> splits into NEW encounter ID
        tracker.reset()
        tracker.onAlertPacket(mrcdAlert(30_000L), locAt(p0, 0f, 30_000L), 35.0, 45, "NY-9A", emptyList(), 30_000L)
        val splitTimeBase = tracker.onAlertPacket(null, locAt(p0, 0f, 31_600L), 35.0, 45, "NY-9A", emptyList(), 31_600L)!!
        tracker.onAlertPacket(mrcdAlert(40_500L), locAt(pShort, 0f, 40_500L), 35.0, 45, "NY-9A", emptyList(), 40_500L)
        val splitTimeNew = tracker.forceFlush()!!
        assertNotEquals("Gap > 10s must start a new encounter", splitTimeBase.id, splitTimeNew.id)
    }

    // -------------------------------------------------------------------------
    // 6. Trip-Scoped Waze Dismissal Across Polls & Grayed-Out Map Marker Until > 150 ft
    // -------------------------------------------------------------------------

    @Test
    fun tripScopedWazeDismissal_persistsAcrossPollsAndKeepsGrayedOutPinUntilPassed150Ft() {
        assertEquals(0.48f, WzSabreMarkerDrawables.DISMISSED_MARKER_ALPHA, 0.001f)
        assertEquals(150.0, WzSabreMarkerDrawables.PASSED_CULL_FEET, 0.001)

        val policeLat = 40.7660
        val policeLng = -73.9964
        val policeAlert = RoadAlert(
            id = "wz_police_1",
            type = SabreAlertType.POLICE,
            label = "Police Ahead",
            description = "Hidden",
            lat = policeLat,
            lng = policeLng,
            timestampSec = 100L
        )
        val hazardAlert = RoadAlert(
            id = "wz_hazard_2",
            type = SabreAlertType.HAZARD,
            label = "Debris",
            description = "Right lane",
            lat = 40.7700,
            lng = -73.9964,
            timestampSec = 100L
        )
        val carPtAhead = LatLngPoint(40.7642, -73.9964) // South of police, heading North (0°)
        RadarAppState.updateLocation(
            Location("gps").apply {
                latitude = carPtAhead.lat
                longitude = carPtAhead.lng
                bearing = 0f
                speed = 15f
                time = 100_000L
            }
        )
        RadarAppState.updateSabreAlerts(
            raw = listOf(policeAlert, hazardAlert),
            filtered = listOf(policeAlert, hazardAlert),
            mode = FilterMode.ROUTE_CORRIDOR
        )
        val policeBanner = ThreatBanner(
            id = policeAlert.id,
            title = "Police Ahead",
            subtitle = "0.1 mi",
            isRadar = false,
            isSabreAlert = true,
            sabreAlertType = SabreAlertType.POLICE
        )
        val hazardBanner = ThreatBanner(
            id = hazardAlert.id,
            title = "Debris",
            subtitle = "0.4 mi",
            isRadar = false,
            isSabreAlert = true,
            sabreAlertType = SabreAlertType.HAZARD
        )
        RadarAppState.updateActiveSabreBannerQueue(listOf(policeBanner, hazardBanner))

        // Dismiss police alert: clears banner & promotes hazard without engaging 30s timed mute
        val nextBanner = RadarAppState.dismissSabreAlert(policeAlert, nowMs = 101_000L)
        assertEquals("wz_hazard_2", nextBanner?.id)
        assertFalse("Waze dismissal must never trigger 30s radar mute", RadarAppState.isAlertMuted(policeAlert.id, 101_000L))
        assertTrue(RadarAppState.isSabreAlertDismissed(policeAlert))
        assertTrue("Dismissed alert remains in filteredSabreAlerts for grayed-out map rendering", RadarAppState.filteredSabreAlerts.value.any { it.id == "wz_police_1" })

        // Re-posting the dismissed alert's banner must be suppressed
        RadarAppState.postThreatBanner(policeBanner)
        assertNotEquals("wz_police_1", RadarAppState.activeThreatEvent.value?.id)

        // Poll 1: momentary drop from IPC feed must NOT erase dismissal memory; Poll 2 returns refreshed ID at ~same spot
        RadarAppState.updateSabreAlerts(raw = listOf(hazardAlert), filtered = listOf(hazardAlert), mode = FilterMode.ROUTE_CORRIDOR)
        val refreshedPoliceAlert = policeAlert.copy(id = "wz_police_1_refreshed")
        RadarAppState.updateSabreAlerts(
            raw = listOf(refreshedPoliceAlert, hazardAlert),
            filtered = listOf(refreshedPoliceAlert, hazardAlert),
            mode = FilterMode.ROUTE_CORRIDOR
        )
        assertTrue(RadarAppState.isSabreAlertDismissed(refreshedPoliceAlert))
        assertTrue("Refreshed co-located ID should fold into dismissedSabreAlertIds", "wz_police_1_refreshed" in RadarAppState.dismissedSabreAlertIds.value)
        assertTrue(RadarAppState.filteredSabreAlerts.value.any { it.id == "wz_police_1_refreshed" })

        // Map marker retains grayed-out pin while ahead and <= 150 ft behind; culls strictly > 150 ft behind
        val policeCoord = LatLngPoint(policeLat, policeLng)
        val past100Ft = NavigatorHolder.projectPointAhead(policeCoord, 0.0, 30.48) // ~100 ft north (heading 0°)
        assertFalse(
            WzSabreMarkerDrawables.isEventCulledAfterPassing(
                eventLat = policeLat,
                eventLng = policeLng,
                carPoint = past100Ft,
                carHeadingDeg = 0.0
            )
        )
        val past165Ft = NavigatorHolder.projectPointAhead(policeCoord, 0.0, 50.3) // ~165 ft north (heading 0°)
        assertTrue(
            WzSabreMarkerDrawables.isEventCulledAfterPassing(
                eventLat = policeLat,
                eventLng = policeLng,
                carPoint = past165Ft,
                carHeadingDeg = 0.0
            )
        )

        // Passing refreshed event (> 150 ft) removes marker + active ID from dismissedSabreAlertIds
        RadarAppState.markSabreAlertsPassed(setOf("wz_police_1_refreshed"))
        assertFalse(RadarAppState.filteredSabreAlerts.value.any { it.id == "wz_police_1_refreshed" })
        assertFalse("wz_police_1_refreshed" in RadarAppState.dismissedSabreAlertIds.value)

        // Direct (stable-ID) dismissed alert clears both filtered marker and spatial signature when passed
        val directPoliceAlert = RoadAlert(
            id = "wz_police_direct_3",
            type = SabreAlertType.POLICE,
            label = "Police Ahead",
            description = "Shoulder",
            lat = 40.7850,
            lng = -73.9800,
            timestampSec = 200L
        )
        RadarAppState.updateSabreAlerts(
            raw = listOf(directPoliceAlert),
            filtered = listOf(directPoliceAlert),
            mode = FilterMode.ROUTE_CORRIDOR
        )
        RadarAppState.dismissSabreAlert(directPoliceAlert, nowMs = 102_000L)
        assertTrue(RadarAppState.isSabreAlertDismissed(directPoliceAlert))
        RadarAppState.markSabreAlertsPassed(setOf("wz_police_direct_3"))
        assertFalse(RadarAppState.filteredSabreAlerts.value.any { it.id == "wz_police_direct_3" })
        assertFalse(RadarAppState.isSabreAlertDismissed(directPoliceAlert))
    }
}
