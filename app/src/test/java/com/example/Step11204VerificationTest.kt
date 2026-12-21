package com.example

import com.example.auto.AutoRouteOverviewOverlayView
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.TurnManeuverHudView
import com.example.auto.TurnSubPillBinder
import com.example.db.LearnedRoadControlEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.phone.formatAutoLockoutsIoSubSummary
import com.example.phone.formatAutoMuteDelaysTonesSubSummary
import com.example.phone.formatHudGaugesTimingAccordionSummary
import com.example.phone.formatQuietRideSubSummary
import com.example.phone.formatRadarModesBsmSubSummary
import com.example.service.ExternalRoadControlNode
import com.example.service.IgnoredStopSignEntry
import com.example.service.MapTileCacheManager
import com.example.service.MapTileCachePolicy
import com.example.service.NavigatorHolder
import com.example.service.ResolvedRoadControl
import com.example.service.RoadControlLearningEngine
import com.example.service.TomTomRoutingClient
import com.example.state.ActiveTripTelemetry
import com.example.state.AdapterType
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.EvEfficiencyUnit
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.EvVehicleConfig
import com.example.state.LatLngPoint
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.StandardMasterToggleState
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.TwistyDetourCap
import com.example.state.TwistyLevel
import com.example.state.UpcomingRoadControl
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleProfile
import com.example.state.sanitizeMapTileCacheMaxMb
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import com.example.uniden.V1Gen2Adapter
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite (zero Robolectric) for Phase 11.20.4 (`4a`–`4g`)
 * and non-regression safety guardrails.
 */
class Step11204VerificationTest {

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun phase4c1_twistyEnumsCacheSanitizerMasterToggleAndUnifiedSettingsMigration() {
        // Twisty enums & storage round-trip
        assertEquals(TwistyLevel.LOW, TwistyLevel.fromStorageName("low"))
        assertEquals(TwistyLevel.HIGH, TwistyLevel.fromStorageName("HIGH"))
        assertEquals(TwistyLevel.NORMAL, TwistyLevel.fromStorageName("unknown"))
        assertEquals("high", TwistyLevel.HIGH.apiParam)

        assertEquals(TwistyDetourCap.TIGHT, TwistyDetourCap.fromStorageName("tight"))
        assertEquals(TwistyDetourCap.OPEN, TwistyDetourCap.fromStorageName("OPEN"))
        assertEquals(TwistyDetourCap.BALANCED, TwistyDetourCap.fromStorageName(null))
        assertEquals(0.25, TwistyDetourCap.TIGHT.maxPercentOver, 1e-6)
        assertEquals(15, TwistyDetourCap.TIGHT.maxExtraMinutes)

        // Tile cache cap sanitizer: 250..750 MB snapped to 50 MB increments
        assertEquals(250, sanitizeMapTileCacheMaxMb(100))
        assertEquals(250, sanitizeMapTileCacheMaxMb(274))
        assertEquals(300, sanitizeMapTileCacheMaxMb(275))
        assertEquals(500, sanitizeMapTileCacheMaxMb(500))
        assertEquals(750, sanitizeMapTileCacheMaxMb(999))

        // OpenRoutePlan Driver's Route flag defaults false
        val dest = RouteDestination("p1", "Tail of the Dragon", "US-129", 35.466, -83.920)
        val basePlan = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(35.40, -83.90), LatLngPoint(35.466, -83.920)),
            steps = emptyList(),
            totalDistanceMeters = 18_000,
            totalDurationSeconds = 1_200,
            routeSummary = "US-129"
        )
        assertFalse(basePlan.isDriversRoute)
        assertTrue(basePlan.copy(isDriversRoute = true).isDriversRoute)

        // Tri-state StandardMasterToggleState & non-destructive cycleStandardMasterToggle
        assertEquals(
            StandardMasterToggleState.OFF,
            DriverModeSilo.resolveStandardMasterToggleState(isActive = false, matchesStandardPreset = false)
        )
        assertEquals(
            StandardMasterToggleState.ON,
            DriverModeSilo.resolveStandardMasterToggleState(isActive = true, matchesStandardPreset = true)
        )
        assertEquals(
            StandardMasterToggleState.CUSTOM,
            DriverModeSilo.resolveStandardMasterToggleState(isActive = true, matchesStandardPreset = false)
        )

        val customToOff = DriverModeSilo.cycleStandardMasterToggle(
            currentValue = 35,
            offValue = 0,
            standardDefaultValue = 25,
            retainedCustomValue = null
        )
        assertEquals(StandardMasterToggleState.OFF, customToOff.nextState)
        assertEquals(0, customToOff.nextValue)
        assertEquals(35, customToOff.retainedCustomValue)

        val offBackToCustom = DriverModeSilo.cycleStandardMasterToggle(
            currentValue = 0,
            offValue = 0,
            standardDefaultValue = 25,
            retainedCustomValue = customToOff.retainedCustomValue
        )
        assertEquals(StandardMasterToggleState.CUSTOM, offBackToCustom.nextState)
        assertEquals(35, offBackToCustom.nextValue)
        assertEquals(35, offBackToCustom.retainedCustomValue)

        val offToStandardOn = DriverModeSilo.cycleStandardMasterToggle(
            currentValue = 0,
            offValue = 0,
            standardDefaultValue = 25,
            retainedCustomValue = null
        )
        assertEquals(StandardMasterToggleState.ON, offToStandardOn.nextState)
        assertEquals(25, offToStandardOn.nextValue)
        assertNull(offToStandardOn.retainedCustomValue)

        // Option A unified settings migration preserves Enthusiast customizations from STANDARD live state
        val standardLive = DriverModeSilo.createDefaultStandardProfile()
        val customEnthusiast = RadarHudSettings(
            cityMaxMph = 32,
            highwayMinMph = 60,
            defaultLockoutRadiusMeters = 500, // clamps to 300
            defaultLockoutHeadingConeDeg = 10, // clamps to 20
            ioKaGhostTailDurationSec = 20 // clamps to 10
        )
        val migrated = DriverModeSilo.migrateToUnifiedSettings(
            activeMode = DriverMode.STANDARD,
            liveSettings = standardLive,
            enthusiastProfile = customEnthusiast
        )
        assertEquals(32, migrated.cityMaxMph)
        assertEquals(60, migrated.highwayMinMph)
        assertEquals(300, DriverModeSilo.effectiveDefaultLockoutRadiusMeters(DriverMode.STANDARD, customEnthusiast))
        assertEquals(20, DriverModeSilo.effectiveDefaultLockoutHeadingConeDeg(DriverMode.STANDARD, customEnthusiast))
        assertEquals(10, DriverModeSilo.effectiveIoKaGhostTailDurationSec(DriverMode.STANDARD, customEnthusiast))
    }

    @Test
    fun phase4c2_tomTomThrillingUrlRetryAndDriversRouteFiltering() {
        val origin = LatLngPoint(37.3318, -122.0312)
        val destination = RouteDestination("dest_sc", "Santa Cruz", "CA-17", 36.9741, -122.0308)

        val tunedUrl = TomTomRoutingClient.buildThrillingRoutingUrl(
            origin = origin,
            destination = destination,
            apiKey = "test_key",
            windingness = TwistyLevel.HIGH,
            hilliness = TwistyLevel.NORMAL,
            includeTuningParams = true
        )
        assertTrue(tunedUrl.contains("routeType=thrilling"))
        assertTrue(tunedUrl.contains("&windingness=high"))
        assertTrue(tunedUrl.contains("&hilliness=normal"))

        val plainUrl = TomTomRoutingClient.buildThrillingRoutingUrl(
            origin = origin,
            destination = destination,
            apiKey = "test_key",
            windingness = TwistyLevel.HIGH,
            hilliness = TwistyLevel.HIGH,
            includeTuningParams = false
        )
        assertTrue(plainUrl.contains("routeType=thrilling"))
        assertFalse(plainUrl.contains("windingness="))
        assertFalse(plainUrl.contains("hilliness="))

        assertTrue(TomTomRoutingClient.shouldRetryThrillingWithoutTuningParams(400, includeTuningParams = true))
        assertTrue(TomTomRoutingClient.shouldRetryThrillingWithoutTuningParams(422, includeTuningParams = true))
        assertFalse(TomTomRoutingClient.shouldRetryThrillingWithoutTuningParams(400, includeTuningParams = false))
        assertFalse(TomTomRoutingClient.shouldRetryThrillingWithoutTuningParams(500, includeTuningParams = true))

        // Eligibility gate: 5..500 mi, twisty enabled, initial plan, TomTom active
        assertTrue(
            NavigatorHolder.isEligibleForDriversRoute(
                twistyEnabled = true,
                primaryDistanceMeters = 25_000.0,
                isInitialPlan = true,
                isTomTomActive = true
            )
        )
        assertFalse(
            NavigatorHolder.isEligibleForDriversRoute(
                twistyEnabled = false,
                primaryDistanceMeters = 25_000.0,
                isInitialPlan = true,
                isTomTomActive = true
            )
        )
        assertFalse(
            NavigatorHolder.isEligibleForDriversRoute(
                twistyEnabled = true,
                primaryDistanceMeters = 2_000.0, // < 5 mi
                isInitialPlan = true,
                isTomTomActive = true
            )
        )
        assertFalse(
            NavigatorHolder.isEligibleForDriversRoute(
                twistyEnabled = true,
                primaryDistanceMeters = 25_000.0,
                isInitialPlan = false,
                isTomTomActive = true
            )
        )

        val fastest = OpenRoutePlan(
            destination = destination,
            points = listOf(
                LatLngPoint(37.330, -122.030),
                LatLngPoint(37.200, -122.030),
                LatLngPoint(36.974, -122.030)
            ),
            steps = emptyList(),
            totalDistanceMeters = 40_000,
            totalDurationSeconds = 2_400,
            routeSummary = "CA-17 S"
        )
        val divergentThrilling = OpenRoutePlan(
            destination = destination,
            points = listOf(
                LatLngPoint(37.330, -122.030),
                LatLngPoint(37.200, -122.140), // clearly divergent scenic corridor
                LatLngPoint(36.974, -122.030)
            ),
            steps = emptyList(),
            totalDistanceMeters = 46_000,
            totalDurationSeconds = 2_880, // +8 min (+20%) within TIGHT (+25%/+15m)
            routeSummary = "CA-9 S / Skyline Blvd",
            isDriversRoute = true
        )
        assertTrue(NavigatorHolder.computeRoutePathDivergenceRatio(fastest, divergentThrilling) > 0.5)
        assertTrue(NavigatorHolder.shouldIncludeDriversRouteAlternative(fastest, divergentThrilling, TwistyDetourCap.TIGHT))

        // Exceeding detour cap is rejected
        val tooSlowThrilling = divergentThrilling.copy(totalDurationSeconds = 4_000) // +26.7 min > 15m cap
        assertFalse(NavigatorHolder.shouldIncludeDriversRouteAlternative(fastest, tooSlowThrilling, TwistyDetourCap.TIGHT))

        // Duplicate polyline is rejected
        assertFalse(NavigatorHolder.shouldIncludeDriversRouteAlternative(fastest, fastest.copy(isDriversRoute = true), TwistyDetourCap.OPEN))
    }

    @Test
    fun phase4d1_mapTileCachePolicyAndAutoDriversRouteBadge() {
        val mib = 1024L * 1024L
        assertEquals(250L * mib, MapTileCachePolicy.computeCacheMaxBytes(250))
        assertEquals(225L * mib, MapTileCachePolicy.computeTrimTargetBytes(250))
        assertEquals(500L * mib, MapTileCacheManager.computeCacheMaxBytes(500))
        assertEquals(450L * mib, MapTileCacheManager.computeTrimTargetBytes(500))
        assertEquals(750L * mib, MapTileCacheManager.computeCacheMaxBytes(900))
        assertEquals(675L * mib, MapTileCacheManager.computeTrimTargetBytes(900))

        assertEquals("Driver's Route", AutoRouteOverviewOverlayView.formatDriversRouteBadgeLabel(0))
        assertEquals("Driver's Route • +7 min", AutoRouteOverviewOverlayView.formatDriversRouteBadgeLabel(7))
        assertEquals("Driver's Route • -2 min", AutoRouteOverviewOverlayView.formatDriversRouteBadgeLabel(-2))
    }

    @Test
    fun phase4d2_projectionMotionLockAndStopSignAutoIgnorePersistence() {
        val nowMs = 1_750_000_000_000L

        // Projection motion lock: unlocked when phone-only (carSessionActive == false)
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = false,
                speedMph = 35.0,
                accuracyMeters = 5f,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 3,
                lastValidSpeedMs = nowMs - 500L,
                nowMs = nowMs
            )
        )
        // Locked on active projection with >= 2 consecutive > 5 mph ticks and crisp GNSS or car speed
        assertTrue(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 12.0,
                accuracyMeters = 10f,
                isCarHardwareSpeed = false,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = nowMs - 1_000L,
                nowMs = nowMs
            )
        )
        // Unlocks on <= 5 mph, poor GPS accuracy without car speed, or stale > 5_000 ms
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 5.0,
                accuracyMeters = 8f,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = nowMs - 500L,
                nowMs = nowMs
            )
        )
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 20.0,
                accuracyMeters = 45f,
                isCarHardwareSpeed = false,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = nowMs - 500L,
                nowMs = nowMs
            )
        )
        assertFalse(
            RadarAppState.evaluateProjectionMotionLock(
                carSessionActive = true,
                speedMph = 20.0,
                accuracyMeters = 8f,
                isCarHardwareSpeed = true,
                consecutiveAboveTicks = 2,
                lastValidSpeedMs = nowMs - 6_000L,
                nowMs = nowMs
            )
        )

        // Stop-sign auto-ignore: 2x > 10 mph ±35° >= 5 min apart; excludes TRAFFIC_LIGHT and USER_LOCKED
        val route = listOf(
            LatLngPoint(42.3000, -83.2000),
            LatLngPoint(42.3100, -83.2000) // due north (0°)
        )
        val osmStop = ExternalRoadControlNode(
            id = "osm_stop_1",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 42.3020,
            longitude = -83.2000,
            roadName = "Main St"
        )
        val osmLight = ExternalRoadControlNode(
            id = "osm_light_1",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = 42.3020,
            longitude = -83.2000,
            roadName = "Main St"
        )
        val lockedStopNode = ExternalRoadControlNode(
            id = "osm_stop_locked",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 42.3040,
            longitude = -83.2000,
            roadName = "Main St"
        )
        val userLockedEntity = LearnedRoadControlEntity(
            id = "user_lock_1",
            controlType = RoadControlType.STOP_SIGN.name,
            latitude = 42.3040,
            longitude = -83.2000,
            headingDeg = 0.0,
            roadName = "Main St",
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true
        )

        // Pass 1 at <= 10 mph does NOT record
        val slowResult = RoadControlLearningEngine.recordStopSignPassAndEvaluateAutoIgnore(
            existingEntries = emptyList(),
            externalNodes = listOf(osmStop, osmLight),
            localOverrides = listOf(userLockedEntity),
            carPt = LatLngPoint(42.3020, -83.2000),
            carHeadingDeg = 5.0,
            speedMph = 10.0,
            routePoints = route,
            nowMs = nowMs
        )
        assertFalse(slowResult.changed)
        assertTrue(slowResult.updatedEntries.isEmpty())

        // Pass 1 at 25 mph records pending count = 1 strictly for STOP_SIGN (never TRAFFIC_LIGHT)
        val pass1 = RoadControlLearningEngine.recordStopSignPassAndEvaluateAutoIgnore(
            existingEntries = emptyList(),
            externalNodes = listOf(osmStop, osmLight),
            localOverrides = listOf(userLockedEntity),
            carPt = LatLngPoint(42.3020, -83.2000),
            carHeadingDeg = 5.0,
            speedMph = 25.0,
            routePoints = route,
            nowMs = nowMs
        )
        assertTrue(pass1.changed)
        assertEquals(1, pass1.updatedEntries.size)
        assertEquals("osm_stop_1", pass1.updatedEntries[0].nodeId)
        assertFalse(pass1.updatedEntries[0].isConfirmedIgnored)

        // Pass 2 >= 5 min later promotes to confirmed auto-ignore
        val pass2 = RoadControlLearningEngine.recordStopSignPassAndEvaluateAutoIgnore(
            existingEntries = pass1.updatedEntries,
            externalNodes = listOf(osmStop, osmLight),
            localOverrides = listOf(userLockedEntity),
            carPt = LatLngPoint(42.3020, -83.2000),
            carHeadingDeg = 10.0,
            speedMph = 28.0,
            routePoints = route,
            nowMs = nowMs + RoadControlLearningEngine.AUTO_IGNORE_MIN_PASS_INTERVAL_MS + 1_000L
        )
        assertTrue(pass2.changed)
        assertEquals(listOf("osm_stop_1"), pass2.newlyIgnoredNodeIds)
        assertTrue(
            RoadControlLearningEngine.isStopSignIgnoredForHeading(
                nodeId = "osm_stop_1",
                latitude = osmStop.latitude,
                longitude = osmStop.longitude,
                headingDeg = 15.0,
                ignoredEntries = pass2.updatedEntries
            )
        )
        // Opposite direction (180°) is NOT ignored
        assertFalse(
            RoadControlLearningEngine.isStopSignIgnoredForHeading(
                nodeId = "osm_stop_1",
                latitude = osmStop.latitude,
                longitude = osmStop.longitude,
                headingDeg = 185.0,
                ignoredEntries = pass2.updatedEntries
            )
        )

        // USER_LOCKED location is protected from auto-ignore even after rolling passes
        val lockedPass = RoadControlLearningEngine.recordStopSignPassAndEvaluateAutoIgnore(
            existingEntries = emptyList(),
            externalNodes = listOf(lockedStopNode),
            localOverrides = listOf(userLockedEntity),
            carPt = LatLngPoint(42.3040, -83.2000),
            carHeadingDeg = 0.0,
            speedMph = 30.0,
            routePoints = route,
            nowMs = nowMs
        )
        assertFalse(lockedPass.changed)
        assertTrue(lockedPass.updatedEntries.isEmpty())

        // Atomic JSON save / load / clear round-trip
        val tempDir = Files.createTempDirectory("ignored_stop_signs_test").toFile()
        val file = File(tempDir, RoadControlLearningEngine.IGNORED_STOP_SIGNS_FILENAME)
        try {
            assertTrue(RoadControlLearningEngine.saveIgnoredStopSigns(file, pass2.updatedEntries))
            val reloaded = RoadControlLearningEngine.loadIgnoredStopSigns(file)
            assertEquals(1, reloaded.size)
            assertEquals("osm_stop_1", reloaded[0].nodeId)
            assertTrue(reloaded[0].isConfirmedIgnored)

            assertTrue(RoadControlLearningEngine.clearIgnoredStopSigns(file))
            assertTrue(RoadControlLearningEngine.loadIgnoredStopSigns(file).isEmpty())
        } finally {
            file.delete()
            tempDir.delete()
        }
    }

    @Test
    fun phase4e_settingsSubAccordionSummariesStayDeterministic() {
        assertEquals(
            "Medium HUD • 3 Steps • Alt On",
            formatHudGaugesTimingAccordionSummary(
                topHudFontLabel = "Medium",
                upcomingStepsCount = 3,
                showAltitudeInStatusPill = true,
                isStandardMode = true,
                telemetrySlotLabel = "G-Force"
            )
        )
        assertEquals(
            "Large HUD • 4 Steps • G-Force",
            formatHudGaugesTimingAccordionSummary(
                topHudFontLabel = "Large",
                upcomingStepsCount = 4,
                showAltitudeInStatusPill = false,
                isStandardMode = false,
                telemetrySlotLabel = "G-Force"
            )
        )
        assertEquals(
            "Quiet < 25 mph • +10%",
            formatQuietRideSubSummary(
                lowSpeedQuietMph = 25,
                speedThresholdSuppressionEnabled = true,
                speedThresholdMarginPercent = 10
            )
        )
        assertEquals(
            "City/Hwy • BSM Lvl 3",
            formatRadarModesBsmSubSummary(
                autoR8ModeEnabled = true,
                isV1Gen2 = false,
                bsmFilterEnabled = true,
                bsmSuppressionThreshold = 3
            )
        )
        assertEquals(
            "BSM Lvl 4",
            formatRadarModesBsmSubSummary(
                autoR8ModeEnabled = true,
                isV1Gen2 = true,
                bsmFilterEnabled = true,
                bsmSuppressionThreshold = 4
            )
        )
        assertEquals(
            "3x • 200m • ±35° • IO 6s",
            formatAutoLockoutsIoSubSummary(
                autoLockoutPassCount = 3,
                defaultLockoutRadiusMeters = 200,
                defaultLockoutHeadingConeDeg = 35,
                ioKaGhostTailDurationSec = 6,
                useMetricUnits = true
            )
        )
        assertEquals(
            "X/K 4s • Ka 10s • Band Tones On",
            formatAutoMuteDelaysTonesSubSummary(
                xKAutoMuteDelaySec = 4,
                kaMrcdOtherAutoMuteDelaySec = 10,
                alertTonesEnabled = true,
                isStandardMode = false
            )
        )
    }

    @Test
    fun phase4f1_failClosedArrivalColoredForwardTailAndScreenOffBleFilters() {
        // 1. Fail-closed arrival: remainingTurnManeuvers > 0 with null along-route MUST NOT declare arrival
        assertFalse(
            NavigatorHolder.shouldDeclareRouteArrival(
                straightLineDistToDestMeters = 18.0, // well inside 150 ft (45.72 m)
                alongRouteRemainingMeters = null,
                remainingTurnManeuvers = 1,
                speedMph = 10.0,
                horizontalAccuracyMeters = 5f
            )
        )
        assertFalse(
            NavigatorHolder.shouldDeclareRouteArrival(
                straightLineDistToDestMeters = 18.0,
                alongRouteRemainingMeters = 220.0,
                remainingTurnManeuvers = 2,
                speedMph = 10.0,
                horizontalAccuracyMeters = 5f
            )
        )
        // Final leg (remainingTurnManeuvers == 0) inside radius declares arrival
        assertTrue(
            NavigatorHolder.shouldDeclareRouteArrival(
                straightLineDistToDestMeters = 20.0,
                alongRouteRemainingMeters = null,
                remainingTurnManeuvers = 0,
                speedMph = 10.0,
                horizontalAccuracyMeters = 5f
            )
        )

        // Arrival projection fails closed on unguarded fallback when turns remain
        assertNull(
            NavigatorHolder.resolveArrivalProjectedProgressMeters(
                guardedProgressMeters = null,
                fallbackProgressMeters = 1_500.0,
                remainingTurnManeuvers = 1
            )
        )
        assertEquals(
            1_500.0,
            NavigatorHolder.resolveArrivalProjectedProgressMeters(
                guardedProgressMeters = null,
                fallbackProgressMeters = 1_500.0,
                remainingTurnManeuvers = 0
            )!!,
            1e-6
        )

        // shouldClearPassedFinalStep fails closed on null/NaN or remaining maneuvers
        assertFalse(NavigatorHolder.shouldClearPassedFinalStep(0, alongRouteRemainingMeters = null))
        assertFalse(NavigatorHolder.shouldClearPassedFinalStep(0, alongRouteRemainingMeters = Double.NaN))
        assertFalse(NavigatorHolder.shouldClearPassedFinalStep(1, alongRouteRemainingMeters = 10.0))
        assertTrue(NavigatorHolder.shouldClearPassedFinalStep(0, alongRouteRemainingMeters = 25.0))

        // 2. Colored forward route tail clipping: zero vertices behind splitPoint, index 0 anchored at splitPoint
        val fullRoute = listOf(
            LatLngPoint(42.3000, -83.2000),
            LatLngPoint(42.3020, -83.2000),
            LatLngPoint(42.3040, -83.2000),
            LatLngPoint(42.3060, -83.2000)
        )
        val splitPoint = LatLngPoint(42.3030, -83.2000) // segIdx = 1, t = 0.5
        val straddlingSegment = listOf(
            LatLngPoint(42.3010, -83.2000), // behind
            LatLngPoint(42.3020, -83.2000), // behind
            LatLngPoint(42.3040, -83.2000), // ahead
            LatLngPoint(42.3055, -83.2000)  // ahead
        )
        val trimmed = CarMapOverlayRenderer.trimThreatSegmentToForwardRoute(
            segmentPoints = straddlingSegment,
            fullRoutePoints = fullRoute,
            passedSegmentIndex = 1,
            passedSegmentT = 0.5,
            splitPoint = splitPoint
        )
        assertTrue(trimmed.size >= 2)
        assertEquals(splitPoint, trimmed.first())
        assertFalse(
            CarMapOverlayRenderer.hasColoredVerticesBehindSplitPoint(
                trimmedSegmentPoints = trimmed,
                fullRoutePoints = fullRoute,
                passedSegmentIndex = 1,
                passedSegmentT = 0.5
            )
        )
        assertTrue(
            CarMapOverlayRenderer.hasColoredVerticesBehindSplitPoint(
                trimmedSegmentPoints = straddlingSegment,
                fullRoutePoints = fullRoute,
                passedSegmentIndex = 1,
                passedSegmentT = 0.5
            )
        )

        // 3. Screen-off BLE hardware scan filters & V1 Gen2 bond-free isolation
        assertTrue(
            UnidenR8BleManager.resolveScanFiltersForMode(
                isPassive = false,
                isScreenInteractive = true,
                preferredAddress = "AA:BB:CC:DD:EE:01"
            ).isEmpty()
        )
        val screenOnSpec = UnidenR8BleManager.resolveScanFilterSpecsForMode(
            isPassive = false,
            isScreenInteractive = true,
            preferredAddress = "AA:BB:CC:DD:EE:01"
        )
        assertTrue(screenOnSpec.isEmpty)

        val screenOffManualSpec = UnidenR8BleManager.resolveScanFilterSpecsForMode(
            isPassive = false,
            isScreenInteractive = false,
            preferredAddress = "AA:BB:CC:DD:EE:01",
            bondedDetectorAddresses = setOf("11:22:33:44:55:66"),
            adapterType = AdapterType.UNIDEN
        )
        assertFalse(screenOffManualSpec.isEmpty)
        assertTrue(UnidenPacketParser.R8W_SERVICE_UUID in screenOffManualSpec.serviceUuids)
        assertTrue(screenOffManualSpec.deviceNames.isNotEmpty())
        assertTrue("AA:BB:CC:DD:EE:01" in screenOffManualSpec.deviceAddresses)
        assertTrue("11:22:33:44:55:66" in screenOffManualSpec.deviceAddresses)

        // V1 Gen2 screen-off stays strictly bond-free and omits Uniden advertised names
        val v1ScreenOffSpec = UnidenR8BleManager.resolveScanFilterSpecsForMode(
            isPassive = false,
            isScreenInteractive = false,
            preferredAddress = "",
            bondedDetectorAddresses = setOf("11:22:33:44:55:66"),
            adapterType = AdapterType.V1_GEN2
        )
        assertEquals(listOf(V1Gen2Adapter.ESP_SERVICE_UUID), v1ScreenOffSpec.serviceUuids)
        assertTrue(v1ScreenOffSpec.deviceNames.isEmpty())
        assertTrue(v1ScreenOffSpec.deviceAddresses.isEmpty())

        assertTrue(
            UnidenR8BleManager.shouldRestartScanOnScreenOff(
                isScanning = true,
                isActiveScanUnfiltered = true,
                isManualDisconnect = false
            )
        )
        assertFalse(
            UnidenR8BleManager.shouldRestartScanOnScreenOff(
                isScanning = true,
                isActiveScanUnfiltered = false,
                isManualDisconnect = false
            )
        )
        assertFalse(
            UnidenR8BleManager.shouldRestartScanOnScreenOff(
                isScanning = true,
                isActiveScanUnfiltered = true,
                isManualDisconnect = true
            )
        )
    }

    @Test
    fun phase4f1And4f2_colocatedRlcSuppressionAndSideStreetStopSignFiltering() {
        assertEquals(50.0, CarMapOverlayRenderer.RLC_TRAFFIC_LIGHT_REPLACEMENT_RADIUS_METERS, 1e-6)

        val intersectionLight = UpcomingRoadControl(
            id = "tl_1",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = 42.3020,
            longitude = -83.2000,
            distanceMeters = 200,
            roadName = "Main St",
            source = RoadControlSource.OSM
        )
        val intersectionStop = UpcomingRoadControl(
            id = "ss_1",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 42.3020,
            longitude = -83.2000,
            distanceMeters = 200,
            roadName = "Main St",
            source = RoadControlSource.OSM
        )
        val nearbyRlc = TrafficCamera(
            id = "rlc_1",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = 42.3022, // ~22 m away (<= 50 m)
            lng = -83.2000
        )
        val nearbyCombined = TrafficCamera(
            id = "comb_1",
            type = TrafficCameraType.COMBINED,
            lat = 42.3022,
            lng = -83.2000
        )
        val nearbySpeedCam = TrafficCamera(
            id = "sc_1",
            type = TrafficCameraType.SPEED_CAMERA,
            lat = 42.3021,
            lng = -83.2000
        )
        val farRlc = TrafficCamera(
            id = "rlc_far",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = 42.3027, // ~78 m away (> 50 m)
            lng = -83.2000
        )

        // Suppressed when redLightCamEnabled == true and RLC/COMBINED <= 50 m; STOP_SIGN never suppressed
        val filteredWithRlc = CarMapOverlayRenderer.filterRoadControlsSuppressedByRenderedRlc(
            controls = listOf(intersectionLight, intersectionStop),
            renderedCameras = listOf(nearbyRlc),
            redLightCamEnabled = true
        )
        assertEquals(listOf("ss_1"), filteredWithRlc.map { it.id })
        assertTrue(
            CarMapOverlayRenderer.shouldSuppressTrafficLightForColocatedRlc(
                control = intersectionLight,
                renderedCameras = listOf(nearbyCombined),
                redLightCamEnabled = true
            )
        )

        // Kept when redLightCamEnabled == false, only SPEED_CAMERA, or RLC > 50 m
        assertEquals(
            2,
            CarMapOverlayRenderer.filterRoadControlsSuppressedByRenderedRlc(
                controls = listOf(intersectionLight, intersectionStop),
                renderedCameras = listOf(nearbyRlc),
                redLightCamEnabled = false
            ).size
        )
        assertFalse(
            CarMapOverlayRenderer.shouldSuppressTrafficLightForColocatedRlc(
                control = intersectionLight,
                renderedCameras = listOf(nearbySpeedCam),
                redLightCamEnabled = true
            )
        )
        assertFalse(
            CarMapOverlayRenderer.shouldSuppressTrafficLightForColocatedRlc(
                control = intersectionLight,
                renderedCameras = listOf(farRlc),
                redLightCamEnabled = true
            )
        )

        // 4f-2 Side-street OSM STOP_SIGN rejection at 9 m vs on-route <= 7.5 m vs omnidirectional USER_LOCKED
        assertEquals(7.5, RoadControlLearningEngine.EXTERNAL_OSM_STOP_SIGN_MAX_LATERAL_METERS, 1e-6)
        val route = listOf(
            LatLngPoint(42.3000, -83.2000),
            LatLngPoint(42.3080, -83.2000) // due north along lng -83.2000
        )
        val carPt = LatLngPoint(42.3005, -83.2000)
        // At lat 42.3020, 1 deg lon ≈ 82_334 m -> 9.0 m ≈ 0.0001093 deg, 5.0 m ≈ 0.0000607 deg, 14.0 m ≈ 0.0001700 deg
        val sideStreetOsmStop9m = ResolvedRoadControl(
            id = "osm_side_9m",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 42.3025,
            longitude = -83.2000 + 0.0001093,
            roadName = "Main St",
            source = RoadControlSource.OSM,
            userLocked = false
        )
        val onRouteOsmStop5m = ResolvedRoadControl(
            id = "osm_onroute_5m",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 42.3025,
            longitude = -83.2000 + 0.0000607,
            roadName = "Main St",
            source = RoadControlSource.OSM,
            userLocked = false
        )
        val wrongStreetOsmStop = onRouteOsmStop5m.copy(
            id = "osm_wrong_street",
            roadName = "Oakwood Cross Rd"
        )
        val manualLocked90Deg = ResolvedRoadControl(
            id = "user_locked_90",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 42.3025,
            longitude = -83.2000 + 0.0001700, // ~14 m corner offset (<= 18 m)
            headingDeg = 90.0, // 90° off route tangent (0°)
            roadName = "Oakwood Cross Rd",
            source = RoadControlSource.USER_LOCKED,
            userLocked = true
        )
        val manualLocked180Deg = manualLocked90Deg.copy(
            id = "user_locked_180",
            headingDeg = 180.0 // 180° opposite route tangent
        )

        assertFalse(
            RoadControlLearningEngine.shouldDisplayRoadControlOnActiveRoute(
                control = sideStreetOsmStop9m,
                carPt = carPt,
                routePoints = route,
                requestedCorridorMeters = 25.0,
                activeRouteRoadName = "Main St"
            )
        )
        assertTrue(
            RoadControlLearningEngine.shouldDisplayRoadControlOnActiveRoute(
                control = onRouteOsmStop5m,
                carPt = carPt,
                routePoints = route,
                requestedCorridorMeters = 25.0,
                activeRouteRoadName = "Main St"
            )
        )
        assertFalse(
            RoadControlLearningEngine.shouldDisplayRoadControlOnActiveRoute(
                control = wrongStreetOsmStop,
                carPt = carPt,
                routePoints = route,
                requestedCorridorMeters = 25.0,
                activeRouteRoadName = "Main St"
            )
        )
        assertTrue(
            RoadControlLearningEngine.shouldDisplayRoadControlOnActiveRoute(
                control = manualLocked90Deg,
                carPt = carPt,
                routePoints = route,
                requestedCorridorMeters = 25.0,
                activeRouteRoadName = "Main St"
            )
        )
        assertTrue(
            RoadControlLearningEngine.shouldDisplayRoadControlOnActiveRoute(
                control = manualLocked180Deg,
                carPt = carPt,
                routePoints = route,
                requestedCorridorMeters = 25.0,
                activeRouteRoadName = "Main St"
            )
        )

        // Guardrail check: Ka / Laser / POP protected & 75 m RLC corroboration radius untouched
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.KA))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.LASER))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.POP))
        assertFalse(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.K))
        assertEquals(75.0, RoadControlLearningEngine.RLC_CORROBORATION_RADIUS_METERS, 1e-6)
    }

    @Test
    fun phase4g_evTelemetrySoCOnlySampleGatedEmaSessionLifecycleAndPlaceholderFloor() {
        assertEquals(2.0, EvRangeEstimator.RECENT_EFFICIENCY_SOC_ANCHOR_MIN_DROP_PCT, 1e-6)
        assertEquals(0.25, EvRangeEstimator.RECENT_EFFICIENCY_EMA_ALPHA, 1e-6)
        assertEquals("-.-", TurnSubPillBinder.EV_EFFICIENCY_PLACEHOLDER)

        // 1. computeTripAvgMiPerKwh stays strictly SoC-based (no GOM fallback)
        assertNull(
            EvRangeEstimator.computeTripAvgMiPerKwh(
                tripDrivenMiles = 5.0,
                startBatteryPercent = 80f,
                currentBatteryPercent = 79.5f, // < 1.0% drop
                usableBatteryKwh = 91.0
            )
        )
        assertNull(
            EvRangeEstimator.computeTripAvgMiPerKwh(
                tripDrivenMiles = 0.8, // < 1.0 mi
                startBatteryPercent = 80f,
                currentBatteryPercent = 78f,
                usableBatteryKwh = 91.0
            )
        )
        val validTripAvg = EvRangeEstimator.computeTripAvgMiPerKwh(
            tripDrivenMiles = 10.0,
            startBatteryPercent = 80f,
            currentBatteryPercent = 76f,
            usableBatteryKwh = 91.0
        )
        assertNotNull(validTripAvg)
        assertEquals(10.0 / (0.04 * 91.0), validTripAvg!!, 0.01)

        // 2. Sample-gated EMA: duplicate 1 Hz ticks (advanceRecentWindowEma = false) do NOT collapse EMA
        val t0 = 1_750_000_000_000L
        val samples = listOf(
            EvRangeEstimator.EvEfficiencySample(0.0, 80.0f, t0, (240.0 * EvRangeEstimator.METERS_PER_MILE).toFloat()),
            EvRangeEstimator.EvEfficiencySample(1.2, 79.5f, t0 + 60_000L, (238.0 * EvRangeEstimator.METERS_PER_MILE).toFloat())
        )
        val heldEstimate = EvRangeEstimator.computeWithSmoothing(
            batteryPercent = 79.5f,
            rangeRemainingMeters = (238.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            evConfig = EvVehicleConfig(evUsableBatteryKwh = 91.0, evBaselineMiPerKwh = 3.0),
            avatarModel = VehicleAvatarModel.MACH_E,
            carHardwareIsElectric = true,
            tripDrivenMiles = 1.2,
            tripStartBatteryPercent = 80.0f,
            updatedAtMs = t0 + 61_000L,
            recentEfficiencySamples = samples,
            previousRecentWindowMiPerKwh = 3.4,
            advanceRecentWindowEma = false
        ).state
        assertEquals(3.4, heldEstimate.recentWindowMiPerKwh!!, 1e-6)

        val advancedEstimate = EvRangeEstimator.computeWithSmoothing(
            batteryPercent = 79.5f,
            rangeRemainingMeters = (238.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            evConfig = EvVehicleConfig(evUsableBatteryKwh = 91.0, evBaselineMiPerKwh = 3.0),
            avatarModel = VehicleAvatarModel.MACH_E,
            carHardwareIsElectric = true,
            tripDrivenMiles = 1.2,
            tripStartBatteryPercent = 80.0f,
            updatedAtMs = t0 + 62_000L,
            recentEfficiencySamples = samples,
            previousRecentWindowMiPerKwh = 3.4,
            advanceRecentWindowEma = true
        ).state
        assertNotNull(advancedEstimate.recentWindowMiPerKwh)
        assertTrue(advancedEstimate.recentWindowMiPerKwh!! < 3.4)

        // 3. Monotonic session miles & route-transition baseline preservation
        val (acc1, obs1) = RadarAppState.advanceEvSessionMiles(0.0, 0.0, 12.0)
        assertEquals(12.0, acc1, 1e-6)
        assertEquals(12.0, obs1, 1e-6)
        // Route restart resets active trip distance to 0.0 then climbs to 3.5 -> session stays monotonic at 15.5
        val (acc2, obs2) = RadarAppState.advanceEvSessionMiles(acc1, obs1, 0.0)
        assertEquals(12.0, acc2, 1e-6)
        val (acc3, obs3) = RadarAppState.advanceEvSessionMiles(acc2, obs2, 3.5)
        assertEquals(15.5, acc3, 1e-6)
        assertEquals(3.5, obs3, 1e-6)

        assertTrue(
            RadarAppState.shouldPreserveEvBaselineAcrossRouteTransition(
                hasActiveTripBaseline = true,
                sessionDrivenMiles = 4.2,
                activeBatteryPercent = 78f
            )
        )
        assertFalse(
            RadarAppState.shouldPreserveEvBaselineAcrossRouteTransition(
                hasActiveTripBaseline = true,
                sessionDrivenMiles = 0.0,
                activeBatteryPercent = 78f
            )
        )
        assertFalse(
            RadarAppState.shouldPreserveEvBaselineAcrossRouteTransition(
                hasActiveTripBaseline = false,
                sessionDrivenMiles = 4.2,
                activeBatteryPercent = 78f
            )
        )

        // 4. Charging reset, resetEvTripBaseline, and profile switch clear session baseline cleanly
        RadarAppState.applyActiveVehicleProfile(VehicleProfile.presetMachE())
        RadarAppState.updateCarHardwareEnergyProfile(true)
        RadarAppState.updateActiveTrip(ActiveTripTelemetry(startedAtMs = t0, distanceMeters = 0.0))
        RadarAppState.updateCarHardwareEnergyLevel(80f, (240.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(), false, t0)
        RadarAppState.updateActiveTrip(ActiveTripTelemetry(startedAtMs = t0, distanceMeters = 10.0 * EvRangeEstimator.METERS_PER_MILE))
        RadarAppState.updateCarHardwareEnergyLevel(76f, (226.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(), false, t0 + 600_000L)
        assertNotNull(RadarAppState.evTelemetryState.value.tripAvgMiPerKwh)

        // Charging rise (+8% SoC) resets session baseline & tripAvg returns to null until new miles driven
        RadarAppState.updateCarHardwareEnergyLevel(84f, (252.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(), false, t0 + 1_200_000L)
        assertNull(RadarAppState.evTelemetryState.value.tripAvgMiPerKwh)

        // Profile switch clears session baseline cleanly
        val secondEv = VehicleProfile.presetMachE().copy(id = "veh_ev_2", displayName = "Lucid Air")
        RadarAppState.applyActiveVehicleProfile(secondEv)
        assertNull(RadarAppState.evTelemetryState.value.tripAvgMiPerKwh)

        // Explicit resetEvTripBaseline clears readings and baseline
        RadarAppState.resetEvTripBaseline(clearEnergyReadings = true)
        assertNull(RadarAppState.evTelemetryState.value.tripAvgMiPerKwh)

        // 5. TurnSubPillBinder & TurnManeuverHudView "-.-" floor vs ICE/stale hidden
        val freshZeroMiEv = EvTelemetryState(
            batteryPercent = 82f,
            currentRangeMiles = 235.0,
            tripAvgMiPerKwh = null,
            recentWindowMiPerKwh = null,
            isElectricSourceActive = true,
            updatedAtMs = t0
        )
        assertTrue(TurnSubPillBinder.hasActiveEvEfficiencyReadout(freshZeroMiEv, nowMs = t0 + 5_000L))
        assertEquals(
            "Avg: -.- • Ins: -.-",
            TurnSubPillBinder.formatEvEfficiencySummary(
                evTelemetry = freshZeroMiEv,
                useMetricUnits = false,
                nowMs = t0 + 5_000L,
                efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
            )
        )
        assertEquals(
            "Avg -.- • Ins -.-",
            TurnManeuverHudView.formatEvEfficiencySummary(
                evTelemetry = freshZeroMiEv,
                useMetricUnits = false,
                nowMs = t0 + 5_000L,
                efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
            )
        )
        assertEquals(
            "Avg 2.6 • Ins 3.1",
            TurnManeuverHudView.formatEvEfficiencySummary(
                evTelemetry = freshZeroMiEv.copy(tripAvgMiPerKwh = 2.6, recentWindowMiPerKwh = 3.1),
                useMetricUnits = false,
                nowMs = t0 + 5_000L,
                efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
            )
        )

        // ICE / hybrid and stale EV return "" / false
        val iceState = freshZeroMiEv.copy(isElectricSourceActive = false)
        assertFalse(TurnSubPillBinder.hasActiveEvEfficiencyReadout(iceState, nowMs = t0 + 5_000L))
        assertEquals("", TurnSubPillBinder.formatEvEfficiencySummary(iceState, nowMs = t0 + 5_000L))

        val staleNowMs = t0 + TurnSubPillBinder.EV_TELEMETRY_STALE_WINDOW_MS + 10_000L
        assertFalse(TurnSubPillBinder.hasActiveEvEfficiencyReadout(freshZeroMiEv, nowMs = staleNowMs))
        assertEquals("", TurnSubPillBinder.formatEvEfficiencySummary(freshZeroMiEv, nowMs = staleNowMs))
    }
}
