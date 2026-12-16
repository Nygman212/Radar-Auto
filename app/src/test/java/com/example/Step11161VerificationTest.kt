package com.example

import android.content.Context
import android.location.Location
import android.view.View
import androidx.car.app.CarContext
import androidx.car.app.navigation.model.Trip
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.auto.AutoRouteOverviewOverlayView
import com.example.auto.ClusterNavigationController
import com.example.auto.HotspotCountdownAlertView
import com.example.auto.RouteOverviewAutoStartController
import com.example.auto.TopLeftCascadingTurnStackView
import com.example.auto.TurnManeuverArrowRenderer
import com.example.auto.TurnManeuverHudView
import com.example.db.RouteBreadcrumbEntity
import com.example.phone.RouteOverviewGeometry
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.AddressDisplayFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.NavigatorHolder
import com.example.service.OsmCameraSyncLogger
import com.example.service.ResolvedRoadLimit
import com.example.service.SessionGeospatialExporter
import com.example.service.SpeedLimitProvider
import com.example.service.TelemetryGaugeTracker
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.ActiveNavigationState
import com.example.state.ActiveTripTelemetry
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.EvRangeAlertTier
import com.example.state.EvRangeEstimator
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
import com.example.state.RouteDestination
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryRenderDataHub
import com.example.state.TelemetryTripEndReason
import com.example.state.TelemetryTripMode
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleProfile
import com.example.trip.TripSessionTracker
import com.example.trip.TripSummaryStore
import com.example.uniden.BlePacketLogger
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.SessionManager
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step11161VerificationTest {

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
        TelemetryRenderDataHub.clearLiveGForceMotion()
        TelemetryRenderDataHub.clearElevationBucket(TelemetryTripMode.LIVE)
        TelemetryRenderDataHub.clearElevationBucket(TelemetryTripMode.TRIP_1)
        TelemetryRenderDataHub.clearElevationBucket(TelemetryTripMode.TRIP_2)
        BlePacketLogger.clear()
    }

    private fun makeLocation(
        lat: Double,
        lng: Double,
        speedMps: Float = 0f,
        accuracyM: Float = 5f,
        altitudeM: Double? = null,
        bearingDeg: Float = 0f,
        timeMs: Long = 10_000L
    ): Location = Location("gps").apply {
        latitude = lat
        longitude = lng
        speed = speedMps
        accuracy = accuracyM
        bearing = bearingDeg
        time = timeMs
        if (altitudeM != null) {
            altitude = altitudeM
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun allocateCarContext(): CarContext {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocMethod.invoke(unsafe, CarContext::class.java) as CarContext
    }

    // -------------------------------------------------------------------------
    // Bucket 1: Max-Speed Plausibility & Garage-Exit Clamp
    // -------------------------------------------------------------------------

    @Test
    fun bucket1_maxSpeedPlausibility_blocksSingleTick123MphSpikeAndAcceptsSustainedSpeeds() {
        val tracker = TripSessionTracker()
        tracker.startSession(nowMs = 1_000L)

        // Single-tick cold-start 55 m/s (~123 mph) GNSS spike must NOT set maxSpeedMph
        val coldSpikeSnap = tracker.onLocationSample(
            location = makeLocation(40.7642, -73.9964, speedMps = 55.0f, accuracyM = 6f, timeMs = 2_000L),
            nowMs = 2_000L
        )
        assertEquals(0.0, coldSpikeSnap.maxSpeedMph, 0.01)

        // Two normal suburban ticks confirm recovery cleanly at 35 mph (~15.65 m/s)
        tracker.onLocationSample(
            location = makeLocation(40.7645, -73.9964, speedMps = 15.6464f, accuracyM = 5f, timeMs = 3_000L),
            nowMs = 3_000L
        )
        val recovery2 = tracker.onLocationSample(
            location = makeLocation(40.7648, -73.9964, speedMps = 15.6464f, accuracyM = 5f, timeMs = 4_000L),
            nowMs = 4_000L
        )
        assertEquals(35.0, recovery2.maxSpeedMph, 0.5)

        // Single-tick CAR_LOC handoff jump to 123.0 mph must also be blocked (requires 2 agreeing ticks)
        val afterCarLocSpike = tracker.onLocationSample(
            location = makeLocation(40.7651, -73.9964, speedMps = 15.6464f, accuracyM = 5f, timeMs = 5_000L),
            nowMs = 5_000L,
            corroboratedCarSpeedMph = 123.0
        )
        assertEquals(35.0, afterCarLocSpike.maxSpeedMph, 0.5)

        // Gradual real highway acceleration (55 mph -> 68 mph sustained) is accepted cleanly
        tracker.onLocationSample(
            location = makeLocation(40.7660, -73.9964, speedMps = 24.5872f, accuracyM = 4f, timeMs = 7_500L),
            nowMs = 7_500L
        )
        val highwaySnap = tracker.onLocationSample(
            location = makeLocation(40.7670, -73.9964, speedMps = 30.3988f, accuracyM = 4f, timeMs = 9_500L),
            nowMs = 9_500L
        )
        assertEquals(68.0, highwaySnap.maxSpeedMph, 0.6)
    }

    // -------------------------------------------------------------------------
    // Bucket 2: Speed-Limit Spatial/Stale Cache & Jump Debounce
    // -------------------------------------------------------------------------

    @Test
    fun bucket2_speedLimitSpatialCacheAndJumpDebounce_holdHighwayDropoutsAndDebounceBlips() {
        val provider = SpeedLimitProvider()
        val highwayLoc = makeLocation(40.9500, -73.7300, speedMps = 29f, timeMs = 10_000L)

        // Record confirmed 55 mph on I-95 S, then verify spatial cache holds across brief dropout (< 90s / < 0.75 mi)
        val initial = provider.applyLimitDebounceAndCache(
            candidate = ResolvedRoadLimit(limitMph = 55, roadName = "I-95 S", source = "TOMTOM"),
            location = highwayLoc,
            nowMs = 10_000L
        )
        assertEquals(55, initial.limitMph)

        val nearbyLoc = makeLocation(40.9502, -73.7300, speedMps = 29f, timeMs = 25_000L)
        val retained = provider.lookupRetainedLimitForRoad(nearbyLoc, "I-95 S", nowMs = 25_000L)
        assertNotNull(retained)
        assertEquals(55, retained!!.first)

        // Single-tick 55 -> 65 -> 55 highway blip on the same road must NOT flip to 65 mph
        val spikeBlip = provider.applyLimitDebounceAndCache(
            candidate = ResolvedRoadLimit(limitMph = 65, roadName = "I-95 S", source = "TOMTOM"),
            location = nearbyLoc,
            nowMs = 26_000L
        )
        assertEquals("DEBOUNCED_HELD", spikeBlip.source)
        assertEquals(55, spikeBlip.limitMph)

        val returnedTo55 = provider.applyLimitDebounceAndCache(
            candidate = ResolvedRoadLimit(limitMph = 55, roadName = "I-95 S", source = "TOMTOM"),
            location = nearbyLoc,
            nowMs = 27_000L
        )
        assertEquals(55, returnedTo55.limitMph)

        // Changing road name reacts immediately without debounce stall
        val exitRampUpdate = provider.applyLimitDebounceAndCache(
            candidate = ResolvedRoadLimit(limitMph = 35, roadName = "Mamaroneck Ave", source = "TOMTOM"),
            location = nearbyLoc,
            nowMs = 28_000L
        )
        assertEquals(35, exitRampUpdate.limitMph)
        assertEquals("TOMTOM", exitRampUpdate.source)
    }

    // -------------------------------------------------------------------------
    // Bucket 3: Residential House-Number Refresh & Street Cross-Check
    // -------------------------------------------------------------------------

    @Test
    fun bucket3_residentialHouseNumberAndStreetCrossCheck_preventStalePinningAndFormatCleanly() {
        // House-number-first formatting on residential streets
        assertEquals(
            "18 Vermont Ave",
            AddressDisplayFormatter.formatStreetAddressHouseNumberFirst("18", "Vermont Ave")
        )
        assertEquals(
            "18 Vermont Ave",
            AddressDisplayFormatter.formatStreetAddressHouseNumberFirst(null, null, "Vermont Ave 18")
        )

        // Stale prior-street pin (`110 Prospect St` when car turned onto `Vermont Ave`) must be rejected
        assertNull(
            AddressDisplayFormatter.crossCheckReverseGeocodedStreet(
                candidateAddress = "110 Prospect St",
                activeSnappedStreet = "Vermont Ave"
            )
        )
        // Matching street preserves the house number cleanly
        assertEquals(
            "18 Vermont Ave",
            AddressDisplayFormatter.crossCheckReverseGeocodedStreet(
                candidateAddress = "18 Vermont Ave",
                activeSnappedStreet = "Vermont Avenue"
            )
        )

        // Strip house number for highway / encounter / breadcrumb road labels
        assertEquals("I-95 S", AddressDisplayFormatter.stripHouseNumber("I-95 S"))
        assertEquals("Vermont Ave", AddressDisplayFormatter.stripHouseNumber("18 Vermont Ave"))

        // Residential fallback throttling constants remain configured cleanly
        assertEquals(6_000L, SpeedLimitProvider.RESIDENTIAL_FALLBACK_MIN_INTERVAL_MS)
        assertEquals(40.0f, SpeedLimitProvider.RESIDENTIAL_FALLBACK_MIN_DISPLACEMENT_METERS, 0.01f)
    }

    // -------------------------------------------------------------------------
    // Bucket 4: EV % Used, Per-Route Arrival Estimator & Dual UI
    // -------------------------------------------------------------------------

    @Test
    fun bucket4_evUsedPercentAndPerRouteEstimator_workAcrossAaPhoneAndSavedTripsWhileHiddenOnIce() {
        // Trip battery used calculation & rounding
        assertEquals(6, EvRangeEstimator.computeTripBatteryUsedPercent(80.4f, 74.2f))
        assertEquals(0, EvRangeEstimator.computeTripBatteryUsedPercent(74.0f, 76.0f))

        // Rated-range / 250 mi fallback when live GOM range is absent
        val fallbackProfile = VehicleProfile.defaultStandalone().copy(
            isElectricVehicle = true,
            evUsableBatteryKwh = null,
            evBaselineMiPerKwh = 3.0,
            avatarModel = VehicleAvatarModel.SEDAN
        )
        val resolvedFallback = EvRangeEstimator.resolveEffectiveMilesPerPercent(
            profile = fallbackProfile,
            liveRangeMiles = null,
            liveBatteryPercent = 80f,
            carHardwareIsElectric = true
        )
        assertNotNull(resolvedFallback)
        assertEquals(2.5, resolvedFallback!!.first, 0.01) // 250 mi / 100
        assertTrue(resolvedFallback.second)

        // ICE / hybrid returns null and never exposes EV estimates
        val iceProfile = VehicleProfile.defaultStandalone().copy(
            isElectricVehicle = false,
            avatarModel = VehicleAvatarModel.SEDAN
        )
        assertNull(
            EvRangeEstimator.resolveEffectiveMilesPerPercent(
                profile = iceProfile,
                liveRangeMiles = 300.0,
                liveBatteryPercent = 80f,
                carHardwareIsElectric = false
            )
        )

        // Route EV estimate formatting for AA (`⚡ -X% • Y%`) and Phone (`⚡ ~X% used • Y% arrival (...)`)
        val evEstimate = EvRangeEstimator.estimateRouteEvUsage(
            distanceMeters = (15.0 * EvRangeEstimator.METERS_PER_MILE).toInt(),
            currentSocPct = 80f,
            milesPerPercent = 2.5,
            useMetricUnits = false,
            isBaselineFallback = false
        )!!
        assertEquals(6, evEstimate.estimatedUsedPercent)
        assertEquals(74, evEstimate.estimatedArrivalPercent)
        assertEquals("⚡ -6% • 74%", evEstimate.formatAutoCompactLabel())
        assertEquals("⚡ ~6% used • 74% arrival (~185 mi)", evEstimate.formatPhoneDetailLabel())

        // AA Route Overview overlay shows EV chip on EV and hides it strictly on ICE
        val routeOverview = AutoRouteOverviewOverlayView(context)
        val dest = RouteDestination("d_ev", "ChargePoint", "100 Main St", 40.95, -73.73)
        val plan = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(40.90, -73.75), LatLngPoint(40.95, -73.73)),
            steps = emptyList(),
            totalDistanceMeters = (15.0 * EvRangeEstimator.METERS_PER_MILE).toInt(),
            totalDurationSeconds = 1_200,
            routeSummary = "I-95 S"
        )
        val snapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(listOf(plan), 0)
        routeOverview.updateState(
            destination = dest,
            alternatives = listOf(plan),
            selectedIndex = 0,
            autoStartSnapshot = RouteOverviewAutoStartController.Snapshot(isCountingDown = false, remainingSeconds = 0),
            isNight = true,
            precomputedSnapshot = snapshot,
            evUsageEstimate = evEstimate,
            evAlertTier = EvRangeAlertTier.NORMAL
        )
        assertEquals(View.VISIBLE, routeOverview.evChipVisibility)
        assertEquals("⚡ -6% • 74%", routeOverview.evChipText)

        // Switching to null (ICE) hides EV chip immediately
        routeOverview.updateState(
            destination = dest,
            alternatives = listOf(plan),
            selectedIndex = 0,
            autoStartSnapshot = RouteOverviewAutoStartController.Snapshot(isCountingDown = false, remainingSeconds = 0),
            isNight = true,
            precomputedSnapshot = snapshot,
            evUsageEstimate = null
        )
        assertEquals(View.GONE, routeOverview.evChipVisibility)
        assertEquals("", routeOverview.evChipText)

        // Saved TripSummary JSON round-trip preserves evBatteryUsedPercent
        val savedTrip = TripSummary(
            id = "trip_ev_89",
            startedAtMs = 1_000L,
            endedAtMs = 601_000L,
            distanceMiles = 15.2,
            averageSpeedMph = 45.0,
            maxSpeedMph = 66.0,
            radarAlertsCount = 1,
            hazardAlertsCount = 0,
            speedTrapsCount = 0,
            destinationName = "Home",
            evBatteryUsedPercent = 6
        )
        val restored = TripSummaryStore.deserializeTrips(TripSummaryStore.serializeTrips(listOf(savedTrip)))
        assertEquals(1, restored.size)
        assertEquals(6, restored.first().evBatteryUsedPercent)
    }

    // -------------------------------------------------------------------------
    // Bucket 5: AA Arrival Card Fit, Highway Label Dedupe, Hotspot Banner & Cluster Flush
    // -------------------------------------------------------------------------

    @Test
    fun bucket5_aaArrivalCardMidRouteTurnPreviewHighwayDedupeHotspotBannerAndClusterFlush() {
        // 5a. Regression guard: mid-route non-arrival turn < 300 ft must NEVER wipe action/NEXT/THEN
        val midRouteNearTurn = NavStepPreview(
            instruction = "Turn right onto Mamaroneck Ave",
            roadName = "Mamaroneck Ave",
            distanceMeters = 50, // ~164 ft < 300 ft
            remainingMeters = 5_000, // ~3.1 mi to destination
            remainingSeconds = 360,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        assertFalse(TurnManeuverHudView.isArrivalBadgeState(midRouteNearTurn))
        assertFalse(TurnManeuverHudView.shouldSuppressSecondaryPillsForArrival(midRouteNearTurn))

        val stackView = TopLeftCascadingTurnStackView(context)
        val dest = RouteDestination("dest_mid", "Office", "200 Oak St", 40.96, -73.72)
        val step0 = OpenRouteStep(
            instruction = "Turn right onto Mamaroneck Ave",
            roadName = "Mamaroneck Ave",
            maneuverLat = 40.950,
            maneuverLng = -73.730,
            distanceMeters = 200,
            durationSeconds = 30,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        val step1 = OpenRouteStep(
            instruction = "Turn left onto Boston Post Rd",
            roadName = "Boston Post Rd",
            maneuverLat = 40.952,
            maneuverLng = -73.728,
            distanceMeters = 450,
            durationSeconds = 45,
            maneuverDirection = ManeuverDirection.LEFT
        )
        val plan = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(40.948, -73.730), LatLngPoint(40.960, -73.720)),
            steps = listOf(step0, step1),
            totalDistanceMeters = 5_000,
            totalDurationSeconds = 360,
            routeSummary = "I-95 S"
        )
        val navStateMid = ActiveNavigationState.fromPreviewAndPlan(
            destination = dest,
            plan = plan,
            stepIndex = 0,
            preview = midRouteNearTurn,
            currentRoad = "I-95 S",
            isRerouting = false,
            nowEpochMs = 50_000L
        )
        stackView.bindActiveNavigationState(navState = navStateMid, isNight = true)
        assertEquals(View.VISIBLE, stackView.primaryTurnView.actionView.visibility)
        assertEquals(View.VISIBLE, stackView.nextPillView.visibility)

        // Arrival step < 300 ft suppresses secondary pills, and <= 150 ft engages "Arrived" badge cleanly
        val finalArrivalNear = NavStepPreview(
            instruction = "Arrive at destination",
            roadName = "200 Oak St",
            distanceMeters = 35, // ~115 ft <= 150 ft
            remainingMeters = 35,
            remainingSeconds = 5,
            maneuverDirection = ManeuverDirection.ARRIVE
        )
        assertTrue(TurnManeuverHudView.isArrivalBadgeState(finalArrivalNear))
        assertTrue(TurnManeuverHudView.shouldSuppressSecondaryPillsForArrival(finalArrivalNear))

        // 5b. Highway compound label deduplication
        assertEquals("I-95 S", TurnManeuverArrowRenderer.deduplicateRoadDisplay("I-95 S • Interstate Highway 95 S"))

        // 5c. Compact Hotspot subtitle formatting (no redundant street clipping)
        assertEquals(
            "MRCD 24.1 • 7×",
            HotspotCountdownAlertView.formatCompactHotspotSubtitle(RadarBand.MRCD, 24.100, 7)
        )

        // 5d. ClusterNavigationController immediate flush on step transition (bypassing 1 Hz cooldown)
        val emittedTrips = mutableListOf<Trip>()
        val clusterCtrl = ClusterNavigationController(
            carContext = allocateCarContext(),
            tripSinkOverride = { trip -> emittedTrips.add(trip) },
            onStopNavigationFromCar = {}
        )
        try {
            RadarAppState.updateActiveDestination(dest)
            RadarAppState.updateActiveRouteStepState(plan, 0)
            clusterCtrl.syncState(
                destination = dest,
                step = midRouteNearTurn,
                currentRoadName = "I-95 S",
                currentSpeedMps = 18.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
                isTripCompleted = false,
                nowEpochMs = 100_000L,
                activeRoutePlan = plan
            )
            assertEquals(1, emittedTrips.size)

            // Transition to step index 1 only 150 ms later (< 950 ms 1 Hz cooldown): must flush immediately
            RadarAppState.updateActiveRouteStepState(plan, 1)
            val nextPreview = NavStepPreview(
                instruction = "Turn left onto Boston Post Rd",
                roadName = "Boston Post Rd",
                distanceMeters = 450,
                remainingMeters = 4_800,
                remainingSeconds = 330,
                maneuverDirection = ManeuverDirection.LEFT
            )
            clusterCtrl.syncState(
                destination = dest,
                step = nextPreview,
                currentRoadName = "Mamaroneck Ave",
                currentSpeedMps = 15.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
                isTripCompleted = false,
                nowEpochMs = 100_150L,
                activeRoutePlan = plan
            )
            assertEquals("Step transition must flush immediately bypassing 1 Hz throttle", 2, emittedTrips.size)
        } finally {
            clusterCtrl.release()
        }
    }

    // -------------------------------------------------------------------------
    // Bucket 6: BLE Mute Arbitration, Quiet-Ride Parity & Teardown Cleanliness
    // -------------------------------------------------------------------------

    @Test
    fun bucket6_bleMuteArbitrationQuietRideParityAndTeardownCleanliness() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val audioManager = AlertAudioManager(context)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val txCommands = mutableListOf<DetectorCommand>()
        val tripTracker = TripSessionTracker()
        tripTracker.startSession(nowMs = 10_000L)
        var fakeClockMs = 10_000L
        val coordinator = UnidenTelemetryCoordinator(
            context = context,
            scope = scope,
            bleManager = bleManager,
            audioManager = audioManager,
            tripTracker = tripTracker,
            sendActiveAdapterCommand = { cmd ->
                txCommands.add(cmd)
                true
            },
            clockMs = { fakeClockMs }
        )
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }

        try {
            // 6a. RDrespNAK backoff (2,000 ms) blocks automated mute TX while manual cooldown works cleanly
            RadarAdapterCoordinator.recordAutomatedBleMuteNakBackoff(10_000L)
            assertTrue(RadarAdapterCoordinator.isAutomatedBleMuteTxBlocked(11_500L))
            assertFalse(RadarAdapterCoordinator.isAutomatedBleMuteTxBlocked(12_100L))

            // 6b. Quiet-Ride (field[7] == 6) blocks BTreqMUTE:1 TX
            val quietRideBogey = Bogey(
                id = "r8_qr_k",
                band = RadarBand.K,
                frequencyMhz = 24_150,
                signalStrength = 5,
                direction = RadarDirection.FRONT,
                isPriority = true,
                isMuted = true,
                hardwareMuteCode = 6
            )
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected("R8w Test", "AA:BB:CC:DD:EE:02", isMuted = true)
            )
            RadarAppState.updateActiveNormalizedBogeys(listOf(quietRideBogey))
            assertTrue(RadarAdapterCoordinator.isPriorityAlertQuietRideMuted())

            coordinator.handleBogeyFrame(
                bogeys = listOf(quietRideBogey),
                cachedAutoMuteZones = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R8,
                nowMs = 20_000L,
                onCompletedEncounter = {}
            )
            assertTrue("Quiet-Ride field[7]==6 must never emit BTreqMUTE:1", txCommands.none { it == DetectorCommand.Mute })

            // Brief Quiet-Ride encounter dropped during debounce still surfaces peak snapshot for GPX parity
            val sessionMgr = SessionManager()
            val qrAlert = UnidenAlert(
                id = "qr_brief_1",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                frequencyMhz = 24_150,
                signalBars = 4,
                direction = RadarDirection.FRONT,
                isMuted = true,
                hardwareMuteCode = 6,
                timestampMs = 20_000L
            )
            sessionMgr.onPacket(qrAlert, nowMs = 20_000L)
            val closedUpdate = sessionMgr.onPacket(null, nowMs = 20_500L)
            assertNotNull("Dropped debounce Quiet-Ride snapshot must surface for encounter parity", closedUpdate.droppedDebounceAlert)
            assertEquals(6, closedUpdate.droppedDebounceAlert!!.hardwareMuteCode)

            // 6c. R8w teardown emits zero V1_DISCONNECT events & Snapshot renders truthful Disconnected summary
            bleManager.disconnect(clearAdapterListenersOnTeardown = true)
            bleManager.disconnect(clearAdapterListenersOnTeardown = true)
            val bleLogs = BlePacketLogger.entries.value
            assertTrue("R8w disconnect must never emit V1_DISCONNECT", bleLogs.none { it.parseSummary.contains("V1_DISCONNECT") })

            val disconnectedSnapshot = buildDiagnosticsSystemSnapshot(
                context = context,
                unidenState = UnidenConnectionState.Disconnected
            ).formatFullSystemSnapshotReport()
            assertTrue(disconnectedSnapshot.contains("Detector: None [STANDALONE_GPS]"))
            assertTrue(disconnectedSnapshot.contains("Radar BLE: Disconnected"))
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Bucket 7: GPX Continuity, CSV TRIP_1/TRIP_2 Rollover & OSM Sync Log Persistence
    // -------------------------------------------------------------------------

    @Test
    fun bucket7_gpxContinuityCsvRolloverAndOsmSyncLogPersistence() {
        // 7a. Smooth monotonic GPX timestamps without 0.5s sawtooth spikes & no split on <=120s / <=25m stop
        val p0 = LatLngPoint(40.9500, -73.7300)
        val p1 = NavigatorHolder.projectPointAhead(p0, 0.0, 15.0)
        val p2 = NavigatorHolder.projectPointAhead(p0, 0.0, 30.0)
        val p3 = NavigatorHolder.projectPointAhead(p0, 0.0, 45.0)
        val p4 = NavigatorHolder.projectPointAhead(p0, 0.0, 60.0)
        val p5 = NavigatorHolder.projectPointAhead(p0, 0.0, 75.0)
        val baseTs = 1_700_000_000_000L
        val rawBreadcrumbs = listOf(
            RouteBreadcrumbEntity(id = 1, startLat = p0.lat, startLng = p0.lng, endLat = p1.lat, endLng = p1.lng, corridorKey = "c1", recordedAtMs = baseTs + 1_500L, tripSessionId = "trip_1"),
            RouteBreadcrumbEntity(id = 2, startLat = p1.lat, startLng = p1.lng, endLat = p2.lat, endLng = p2.lng, corridorKey = "c1", recordedAtMs = baseTs + 3_000L, tripSessionId = "trip_1"),
            RouteBreadcrumbEntity(id = 3, startLat = p2.lat, startLng = p2.lng, endLat = p3.lat, endLng = p3.lng, corridorKey = "c1", recordedAtMs = baseTs + 3_500L, tripSessionId = "trip_1"),
            RouteBreadcrumbEntity(id = 4, startLat = p3.lat, startLng = p3.lng, endLat = p4.lat, endLng = p4.lng, corridorKey = "c1", recordedAtMs = baseTs + 5_000L, tripSessionId = "trip_1"),
            // Route Overview reselection 45 s later at <=25 m displacement must stay in ONE <trkseg>
            RouteBreadcrumbEntity(id = 5, startLat = p4.lat, startLng = p4.lng, endLat = p5.lat, endLng = p5.lng, corridorKey = "c1", recordedAtMs = baseTs + 50_000L, tripSessionId = "trip_2")
        )
        val gpxXml = SessionGeospatialExporter.buildGpx11Xml(
            breadcrumbs = rawBreadcrumbs,
            encounters = emptyList(),
            sabreAlerts = emptyList(),
            generatedAtMs = baseTs + 52_000L
        )
        val trksegCount = Regex("<trkseg>").findAll(gpxXml).count()
        assertEquals("<= 120s / <= 25m stop must preserve single continuous <trkseg>", 1, trksegCount)

        val materialized = SessionGeospatialExporter.materializeSanitizedTrackpoints(rawBreadcrumbs)
        assertTrue(materialized.size >= 5)
        for (i in 1 until materialized.size) {
            assertTrue("GPX timestamps must strictly advance", materialized[i].third > materialized[i - 1].third)
        }
        // Verify Pass 2 smoothed the 500 ms sub-second burst between p2 (idx 2) and p3 (idx 3) (> 500 ms)
        assertTrue("Sub-second 500 ms burst should be smoothed", (materialized[3].third - materialized[2].third) > 500L)

        // 7b. TelemetryGaugeTracker TRIP_1 -> TRIP_2 rollover & > 12 m garage-exit altitude clamp
        var rolledOverTrip2: TelemetryGaugeBucket? = null
        val gaugeTracker = TelemetryGaugeTracker(
            onTripSlotsRolledOver = { _, trip2, _ -> rolledOverTrip2 = trip2 }
        )
        // Lock settled altitude at 100 m
        val firstAlt = gaugeTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = 100.0,
            hasAccuracy = true,
            accuracyMeters = 4f,
            speedMph = 25.0,
            nowMs = 10_000L
        )
        assertTrue(firstAlt.isAltitudeLocked)
        val settledM = firstAlt.currentAltitudeMeters!!
        // Sudden +45 m garage-exit GNSS spike within 1s must be clamped cleanly
        val clamped = gaugeTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = 145.0,
            hasAccuracy = true,
            accuracyMeters = 4f,
            speedMph = 25.0,
            nowMs = 11_000L
        )
        assertEquals(settledM, clamped.currentAltitudeMeters!!, 2.0)

        gaugeTracker.onTripEnded(TelemetryTripEndReason.DESTINATION_ARRIVAL, nowMs = 20_000L)
        gaugeTracker.onTripResumed(nowMs = 25_000L)
        assertNotNull("TRIP_1 must roll cleanly into TRIP_2 on next drive", rolledOverTrip2)
        assertEquals(0, gaugeTracker.snapshot().trip1Bucket.altSampleCount)
        assertTrue(gaugeTracker.snapshot().trip2Bucket.altSampleCount > 0)

        // 7c. OsmCameraSyncLogger persists fallback + attempt + success entries to osm_camera_sync.log
        val logFile: File = OsmCameraSyncLogger.getLogFile(context)
        if (logFile.exists()) logFile.delete()
        OsmCameraSyncLogger.init(context)
        OsmCameraSyncLogger.logServerAttempt(
            context = context,
            label = "Overpass Primary",
            url = "https://overpass-api.de/api/interpreter",
            latencyMs = 820L,
            httpStatusCode = 504,
            failureReason = "Gateway Timeout",
            overpassRemark = null,
            succeeded = false,
            nowMs = 100_000L
        )
        OsmCameraSyncLogger.logFailover(
            context = context,
            fromLabel = "Overpass Primary",
            toLabel = "Overpass Kumi Mirror",
            reason = "HTTP 504",
            nowMs = 100_100L
        )
        OsmCameraSyncLogger.logSyncSuccess(
            context = context,
            speedCount = 42,
            redLightCount = 19,
            combinedCount = 5,
            totalCount = 66,
            mirrorLabel = "Overpass Kumi Mirror",
            nowMs = 101_000L
        )
        val persistedText = logFile.readText()
        assertTrue(persistedText.contains("FAILOVER from=Overpass Primary to=Overpass Kumi Mirror"))
        assertTrue(persistedText.contains("SUCCESS: SC=42 RLC=19 Total=66 via Overpass Kumi Mirror"))
        assertTrue(OsmCameraSyncLogger.stats.value.entryCount >= 3)
    }
}
