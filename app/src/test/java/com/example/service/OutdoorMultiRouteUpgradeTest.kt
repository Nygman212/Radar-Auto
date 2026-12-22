package com.example.service

import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.PoiCategory
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RoutePoi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite (zero Robolectric) for Build 108 Slice 3 (`107.11.20.6c`):
 * 1. Bug E — `OutdoorMultiRouteUpgradeGate` continuous 4_000 ms live non-DR GNSS (`<= 35.0f` m,
 *    `!isGpsLost`, `!rawMultipathJump`) + validated internet hold & transient drop reset.
 * 2. Bug E — `shouldArmOutdoorMultiRouteUpgrade` arming triggers & `resolveOutdoorMultiRouteUpgradeOutcome`
 *    180 s ETA swap deadband (preserving active corridor & split-point traffic telemetry below 180 s,
 *    swapping primary at >= 180 s).
 * 3. Bug E — Immediate cancellation of `pendingOutdoorMultiRouteUpgrade` on manual route cycle,
 *    pit-stop edit, preference toggle, and `stopRoute()`.
 * 4. Bug D (Nav-Side) — Highway road & speed-limit precedence inside `motorwayPointRanges` vs.
 *    transient `SURFACE` readings, while preserving parallel-highway rejection on surface routes.
 */
class OutdoorMultiRouteUpgradeTest {

    private val testDestination = RouteDestination(
        placeId = "dest_slice3",
        name = "Downtown Office",
        address = "100 Main Plaza",
        lat = 41.2000,
        lng = -73.7000
    )

    private val testPitStop = RoutePoi(
        id = "poi_ev_1",
        name = "Fast Charger Plaza",
        category = PoiCategory.EV_CHARGING,
        address = "50 Charger Way",
        lat = 41.1200,
        lng = -73.7800
    )

    private fun buildCorridorPlan(
        summary: String,
        midpointLatOffset: Double,
        totalDistanceMeters: Int,
        totalDurationSeconds: Int,
        noTrafficDurationSeconds: Int,
        trafficDelaySeconds: Int,
        routingProvider: String = "TomTom Traffic",
        motorwayRanges: List<IntRange> = emptyList(),
        isDriversRoute: Boolean = false
    ): OpenRoutePlan {
        val start = LatLngPoint(41.0500, -73.8500)
        val mid1 = LatLngPoint(41.1000 + midpointLatOffset, -73.8000)
        val mid2 = LatLngPoint(41.1500 + midpointLatOffset, -73.7500)
        val end = LatLngPoint(testDestination.lat, testDestination.lng)
        val pts = listOf(start, mid1, mid2, end)
        val halfDist = (totalDistanceMeters / 2).coerceAtLeast(1)
        val halfDur = (totalDurationSeconds / 2).coerceAtLeast(1)
        val steps = listOf(
            OpenRouteStep(
                instruction = "Continue on $summary",
                roadName = summary,
                maneuverLat = mid1.lat,
                maneuverLng = mid1.lng,
                distanceMeters = halfDist,
                durationSeconds = halfDur,
                maneuverDirection = ManeuverDirection.STRAIGHT,
                routeOffsetMeters = halfDist,
                cumulativeTravelTimeSeconds = halfDur
            ),
            OpenRouteStep(
                instruction = "Arrive at ${testDestination.name}",
                roadName = "Main Plaza",
                maneuverLat = end.lat,
                maneuverLng = end.lng,
                distanceMeters = totalDistanceMeters - halfDist,
                durationSeconds = totalDurationSeconds - halfDur,
                maneuverDirection = ManeuverDirection.ARRIVE,
                routeOffsetMeters = totalDistanceMeters,
                cumulativeTravelTimeSeconds = totalDurationSeconds
            )
        )
        return OpenRoutePlan(
            destination = testDestination,
            points = pts,
            steps = steps,
            totalDistanceMeters = totalDistanceMeters,
            totalDurationSeconds = totalDurationSeconds,
            routeSummary = summary,
            trafficDelaySeconds = trafficDelaySeconds,
            historicDurationSeconds = noTrafficDurationSeconds + (trafficDelaySeconds / 2),
            noTrafficDurationSeconds = noTrafficDurationSeconds,
            routingProvider = routingProvider,
            motorwayPointRanges = motorwayRanges,
            isDriversRoute = isDriversRoute
        )
    }

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
        NavigatorHolder.cleanup()
    }

    @After
    fun tearDown() {
        NavigatorHolder.cleanup()
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun outdoorMultiRouteUpgradeGate_rejectsIneligibleSamplesAndRequiresContinuous4000msHold() {
        assertEquals(35.0f, NavigatorHolder.OUTDOOR_UPGRADE_MAX_ACCURACY_METERS)
        assertEquals(4_000L, NavigatorHolder.OUTDOOR_UPGRADE_HOLD_MS)

        val gate = OutdoorMultiRouteUpgradeGate()
        val t0 = 50_000L

        // Reject accuracy > 35f, null/zero/NaN accuracy, GPS lost, DR, multipath jump, or unvalidated network
        assertFalse(gate.evaluate(t0, accuracyMeters = 35.1f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertNull(gate.holdStartTimestampMs())
        assertFalse(gate.evaluate(t0 + 500L, accuracyMeters = null, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertFalse(gate.evaluate(t0 + 1_000L, accuracyMeters = 0f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertFalse(gate.evaluate(t0 + 1_500L, accuracyMeters = Float.NaN, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertFalse(gate.evaluate(t0 + 2_000L, accuracyMeters = 12f, isGpsLost = true, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertFalse(gate.evaluate(t0 + 2_500L, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = true, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertFalse(gate.evaluate(t0 + 3_000L, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = true, isValidatedInternetConnected = true))
        assertFalse(gate.evaluate(t0 + 3_500L, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = false))
        assertNull(gate.holdStartTimestampMs())

        // Continuous eligible hold: acc == 35.0f boundary starts hold, holds across 3_999 ms, fires at 4_000 ms
        val holdStart = 100_000L
        assertFalse(gate.evaluate(holdStart, accuracyMeters = 35.0f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertEquals(holdStart, gate.holdStartTimestampMs())
        assertFalse(gate.evaluate(holdStart + 2_000L, accuracyMeters = 18.0f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertFalse(
            "Gate must still hold at 3_999 ms elapsed",
            gate.evaluate(holdStart + 3_999L, accuracyMeters = 15.0f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true)
        )
        assertTrue(
            "Gate must fire at exact 4_000 ms continuous hold",
            gate.evaluate(holdStart + 4_000L, accuracyMeters = 15.0f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true)
        )
    }

    @Test
    fun outdoorMultiRouteUpgradeGate_resetsHoldTimerOnAnyTransientDrop() {
        val gate = OutdoorMultiRouteUpgradeGate()
        val t0 = 200_000L

        assertFalse(gate.evaluate(t0, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertFalse(gate.evaluate(t0 + 3_500L, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertEquals(t0, gate.holdStartTimestampMs())

        // Transient unvalidated network drop resets hold timer
        assertFalse(gate.evaluate(t0 + 3_800L, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = false))
        assertNull(gate.holdStartTimestampMs())

        // Recovery starts a brand-new 4_000 ms window
        val tRecover = t0 + 4_000L
        assertFalse(gate.evaluate(tRecover, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertEquals(tRecover, gate.holdStartTimestampMs())
        assertFalse(gate.evaluate(tRecover + 3_999L, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))

        // Transient multipath jump resets again
        assertFalse(gate.evaluate(tRecover + 3_999L, accuracyMeters = 12f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = true, isValidatedInternetConnected = true))
        assertNull(gate.holdStartTimestampMs())

        val tRecover2 = tRecover + 5_000L
        assertFalse(gate.evaluate(tRecover2, accuracyMeters = 10f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertFalse(gate.evaluate(tRecover2 + 3_999L, accuracyMeters = 10f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
        assertTrue(gate.evaluate(tRecover2 + 4_000L, accuracyMeters = 10f, isGpsLost = false, isDeadReckoning = false, rawMultipathJump = false, isValidatedInternetConnected = true))
    }

    @Test
    fun shouldArmOutdoorMultiRouteUpgrade_triggersForAllSixDegradedStartConditions() {
        assertFalse(
            "Healthy outdoor multi-route TomTom start should not arm upgrade",
            NavigatorHolder.shouldArmOutdoorMultiRouteUpgrade(
                isGpsLost = false,
                usedFallbackOrigin = false,
                isValidatedInternetConnected = true,
                isUsingCachedOfflineRoute = false,
                usedOsrmFallback = false,
                rankedPlanCount = 2,
                maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES
            )
        )
        assertTrue(NavigatorHolder.shouldArmOutdoorMultiRouteUpgrade(true, false, true, false, false, 2))
        assertTrue(NavigatorHolder.shouldArmOutdoorMultiRouteUpgrade(false, true, true, false, false, 2))
        assertTrue(NavigatorHolder.shouldArmOutdoorMultiRouteUpgrade(false, false, false, false, false, 2))
        assertTrue(NavigatorHolder.shouldArmOutdoorMultiRouteUpgrade(false, false, true, true, false, 2))
        assertTrue(NavigatorHolder.shouldArmOutdoorMultiRouteUpgrade(false, false, true, false, true, 2))
        assertTrue(NavigatorHolder.shouldArmOutdoorMultiRouteUpgrade(false, false, true, false, false, 1))
    }

    @Test
    fun etaSwapDeadband_keepsPrimaryAt179sAndPreservesPerPlanTrafficMetrics_swapsAt180s() {
        assertEquals(180, NavigatorHolder.OUTDOOR_UPGRADE_SWAP_MIN_SAVINGS_SECONDS)

        val currentOfflinePrimary = buildCorridorPlan(
            summary = "I-95 N",
            midpointLatOffset = 0.0,
            totalDistanceMeters = 20_000,
            totalDurationSeconds = 1_200,
            noTrafficDurationSeconds = 1_200,
            trafficDelaySeconds = 0,
            routingProvider = NavigatorHolder.CACHED_OFFLINE_LABEL
        )
        val matchedLiveCorridor = buildCorridorPlan(
            summary = "I-95 N",
            midpointLatOffset = 0.0,
            totalDistanceMeters = 12_000,
            totalDurationSeconds = 900,
            noTrafficDurationSeconds = 780,
            trafficDelaySeconds = 120,
            routingProvider = "TomTom Traffic"
        )
        val altSaves179s = buildCorridorPlan(
            summary = "Merritt Pkwy",
            midpointLatOffset = 0.04,
            totalDistanceMeters = 11_500,
            totalDurationSeconds = 721, // 900 - 721 = 179s (< 180s deadband)
            noTrafficDurationSeconds = 661,
            trafficDelaySeconds = 60,
            routingProvider = "TomTom Traffic"
        )
        val thrillingAlt = buildCorridorPlan(
            summary = "Scenic Ridge Rd",
            midpointLatOffset = -0.05,
            totalDistanceMeters = 14_000,
            totalDurationSeconds = 960,
            noTrafficDurationSeconds = 930,
            trafficDelaySeconds = 30,
            routingProvider = "TomTom Traffic",
            isDriversRoute = true
        )

        // Case 1: New fastest distinct corridor saves 179 s -> keep active corridor primary & attach alternatives
        val kept = NavigatorHolder.resolveOutdoorMultiRouteUpgradeOutcome(
            currentPlan = currentOfflinePrimary,
            currentRemainingSeconds = 900,
            currentRemainingDistanceMeters = 12_000,
            fetchedPlans = listOf(altSaves179s, matchedLiveCorridor, thrillingAlt)
        )
        assertNotNull(kept)
        kept!!
        assertFalse("179 s savings must NOT swap primary corridor", kept.shouldSwapPrimary)
        assertEquals(0, kept.activeAlternativeIndex)
        assertEquals(179, kept.savedSeconds)
        assertSame("Active corridor geometry must stay untouched", currentOfflinePrimary.points, kept.primaryPlan.points)
        assertSame("Active corridor turn steps must stay untouched", currentOfflinePrimary.steps, kept.primaryPlan.steps)
        assertEquals("TomTom Traffic", kept.primaryPlan.routingProvider)
        assertEquals(3, kept.alternativePlans.size)

        // Build 109 hook: verify split-point durationSeconds, noTrafficDurationSeconds, trafficDelaySeconds preserved
        val altPrimarySummary = kept.alternativePlans[0]
        assertEquals(900, altPrimarySummary.totalDurationSeconds)
        assertEquals(780, altPrimarySummary.noTrafficDurationSeconds)
        assertEquals(120, altPrimarySummary.trafficDelaySeconds)

        val altFastest = kept.alternativePlans[1]
        assertEquals("Merritt Pkwy", altFastest.routeSummary)
        assertEquals(721, altFastest.totalDurationSeconds)
        assertEquals(661, altFastest.noTrafficDurationSeconds)
        assertEquals(60, altFastest.trafficDelaySeconds)

        val altThrilling = kept.alternativePlans[2]
        assertTrue(altThrilling.isDriversRoute)
        assertEquals(960, altThrilling.totalDurationSeconds)
        assertEquals(930, altThrilling.noTrafficDurationSeconds)
        assertEquals(30, altThrilling.trafficDelaySeconds)

        // Case 2: Distinct new fastest corridor saves exactly 180 s -> swap primary cleanly
        val altSaves180s = altSaves179s.copy(
            totalDurationSeconds = 720, // 900 - 720 = 180s (>= 180s threshold)
            noTrafficDurationSeconds = 670,
            trafficDelaySeconds = 50
        )
        val swapped = NavigatorHolder.resolveOutdoorMultiRouteUpgradeOutcome(
            currentPlan = currentOfflinePrimary,
            currentRemainingSeconds = 900,
            currentRemainingDistanceMeters = 12_000,
            fetchedPlans = listOf(matchedLiveCorridor, altSaves180s, thrillingAlt)
        )
        assertNotNull(swapped)
        swapped!!
        assertTrue("180 s savings must swap primary corridor", swapped.shouldSwapPrimary)
        assertEquals(0, swapped.activeAlternativeIndex)
        assertEquals(180, swapped.savedSeconds)
        assertEquals("Merritt Pkwy", swapped.primaryPlan.routeSummary)
        assertEquals(720, swapped.primaryPlan.totalDurationSeconds)
        assertEquals(670, swapped.primaryPlan.noTrafficDurationSeconds)
        assertEquals(50, swapped.primaryPlan.trafficDelaySeconds)
        assertEquals(3, swapped.alternativePlans.size)
        assertEquals("Merritt Pkwy", swapped.alternativePlans[0].routeSummary)
        assertEquals(900, swapped.alternativePlans[1].totalDurationSeconds)
        assertEquals(780, swapped.alternativePlans[1].noTrafficDurationSeconds)
        assertEquals(120, swapped.alternativePlans[1].trafficDelaySeconds)
    }

    @Test
    fun cancellation_clearsPendingOutdoorMultiRouteUpgradeOnCyclePitStopPrefToggleAndStopRoute() {
        val planA = buildCorridorPlan(
            summary = "I-95 N",
            midpointLatOffset = 0.0,
            totalDistanceMeters = 16_000,
            totalDurationSeconds = 1_000,
            noTrafficDurationSeconds = 900,
            trafficDelaySeconds = 100
        )
        val planB = buildCorridorPlan(
            summary = "Merritt Pkwy",
            midpointLatOffset = 0.04,
            totalDistanceMeters = 17_000,
            totalDurationSeconds = 1_080,
            noTrafficDurationSeconds = 1_020,
            trafficDelaySeconds = 60
        )
        RadarAppState.startNavigation(testDestination)
        NavigatorHolder.seedAlternativePlansForTest(listOf(planA, planB), selectedIndex = 0)

        // 1. Manual route cycle cancels pending upgrade immediately
        NavigatorHolder.armPendingOutdoorMultiRouteUpgradeForTest(true)
        assertTrue(NavigatorHolder.isPendingOutdoorMultiRouteUpgrade())
        assertTrue(NavigatorHolder.selectRouteAlternative(1))
        assertFalse(
            "Manual route cycle must cancel pendingOutdoorMultiRouteUpgrade immediately",
            NavigatorHolder.isPendingOutdoorMultiRouteUpgrade()
        )

        // 2. Pit-stop add & clear cancel pending upgrade immediately
        NavigatorHolder.armPendingOutdoorMultiRouteUpgradeForTest(true)
        assertTrue(NavigatorHolder.isPendingOutdoorMultiRouteUpgrade())
        NavigatorHolder.setPitStopWaypoint(testPitStop)
        assertFalse(
            "Adding a pit-stop must cancel pendingOutdoorMultiRouteUpgrade immediately",
            NavigatorHolder.isPendingOutdoorMultiRouteUpgrade()
        )

        NavigatorHolder.armPendingOutdoorMultiRouteUpgradeForTest(true)
        assertTrue(NavigatorHolder.isPendingOutdoorMultiRouteUpgrade())
        NavigatorHolder.clearPitStopWaypoint("Skipped in test")
        assertFalse(
            "Clearing a pit-stop must cancel pendingOutdoorMultiRouteUpgrade immediately",
            NavigatorHolder.isPendingOutdoorMultiRouteUpgrade()
        )

        // 3. Preference toggle recalculation cancels pending upgrade immediately
        NavigatorHolder.armPendingOutdoorMultiRouteUpgradeForTest(true)
        assertTrue(NavigatorHolder.isPendingOutdoorMultiRouteUpgrade())
        NavigatorHolder.recalculateForRoutePreferences()
        assertFalse(
            "Route preference toggle must cancel pendingOutdoorMultiRouteUpgrade immediately",
            NavigatorHolder.isPendingOutdoorMultiRouteUpgrade()
        )

        // 4. stopRoute() cancels pending upgrade immediately
        NavigatorHolder.armPendingOutdoorMultiRouteUpgradeForTest(true)
        assertTrue(NavigatorHolder.isPendingOutdoorMultiRouteUpgrade())
        NavigatorHolder.stopRoute()
        assertFalse(
            "stopRoute() must cancel pendingOutdoorMultiRouteUpgrade immediately",
            NavigatorHolder.isPendingOutdoorMultiRouteUpgrade()
        )
    }

    @Test
    fun highwayPrecedence_protectsMotorwayRoadNameAndPostedLimitWhilePreservingParallelSurfaceRejection() {
        val highwayPlan = buildCorridorPlan(
            summary = "I-95 N",
            midpointLatOffset = 0.0,
            totalDistanceMeters = 15_000,
            totalDurationSeconds = 800,
            noTrafficDurationSeconds = 760,
            trafficDelaySeconds = 40,
            motorwayRanges = listOf(1..2)
        )

        // Inside motorwayPointRanges: transient SURFACE tier cannot downgrade isHighway
        assertTrue(NavigatorHolder.isCarInsideMotorwayPointRanges(highwayPlan, carPointIndex = 1))
        assertTrue(
            "carPointIndex inside motorwayPointRanges must keep isHighway = true despite transient SURFACE tier",
            NavigatorHolder.resolveEffectiveHighwaySegmentState(
                rawIsHighway = true,
                isInsideMotorwayPointRanges = true,
                currentRoadTier = OverpassRoadTier.SURFACE,
                hasTraversedRampLink = false,
                isRampManeuver = false
            )
        )

        // Exited motorwayPointRanges: releases normally on SURFACE tier
        assertFalse(NavigatorHolder.isCarInsideMotorwayPointRanges(highwayPlan, carPointIndex = 3))
        assertFalse(
            "Exiting motorwayPointRanges must release downgrade guard on SURFACE tier",
            NavigatorHolder.resolveEffectiveHighwaySegmentState(
                rawIsHighway = true,
                isInsideMotorwayPointRanges = false,
                currentRoadTier = OverpassRoadTier.SURFACE,
                hasTraversedRampLink = false,
                isRampManeuver = false
            )
        )

        // Road-name precedence: non-highway currentRoadName cannot override motorway currentStep.roadName when isHighway == true
        assertEquals(
            "I-95 N",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "Main St",
                activeStepRoadName = "I-95 N",
                isHighway = true
            )
        )
        assertEquals(
            "Garden State Pkwy",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "Oak Ave",
                activeStepRoadName = "Garden State Pkwy",
                isHighway = true
            )
        )
        // Valid highway currentRoadName is accepted when isHighway == true
        assertEquals(
            "I-95 North",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "I-95 North",
                activeStepRoadName = "I-95 N",
                isHighway = true
            )
        )
        // Released on surface segment (isHighway == false)
        assertEquals(
            "Columbus Ave",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "Columbus Ave",
                activeStepRoadName = "I-95 N",
                isHighway = false
            )
        )

        // Speed-limit precedence: posted >= 45 mph highway limit is never overwritten by fallbackSurfaceLimitMph = 25
        assertEquals(
            65,
            NavigatorHolder.resolveActiveRouteSegmentLockedSpeedLimitMph(
                candidateSpeedLimitMph = 25,
                candidateRoadName = "Main St",
                activeStepRoadName = "I-95 N",
                activeSegmentIsHighway = true,
                lateralDistanceMeters = 10.0,
                activeSegmentBearingDeg = 0.0,
                candidateBearingDeg = 0.0,
                fallbackSurfaceLimitMph = 25,
                existingPostedSpeedLimitMph = 65
            )
        )
        assertEquals(
            55,
            NavigatorHolder.resolveActiveRouteSegmentLockedSpeedLimitMph(
                candidateSpeedLimitMph = null,
                candidateRoadName = "Main St",
                activeStepRoadName = "Exit 14",
                activeSegmentIsHighway = true,
                lateralDistanceMeters = 8.0,
                activeSegmentBearingDeg = 0.0,
                candidateBearingDeg = 0.0,
                fallbackSurfaceLimitMph = 25,
                existingPostedSpeedLimitMph = 55
            )
        )
        assertEquals(
            55,
            NavigatorHolder.resolveActiveRouteSegmentLockedSpeedLimitMph(
                candidateSpeedLimitMph = 55,
                candidateRoadName = "Main St",
                activeStepRoadName = "I-95 N",
                activeSegmentIsHighway = true,
                lateralDistanceMeters = 30.0,
                activeSegmentBearingDeg = 0.0,
                candidateBearingDeg = 45.0,
                fallbackSurfaceLimitMph = 25,
                existingPostedSpeedLimitMph = 55
            )
        )

        // Parallel surface route STILL rejects adjacent 50 mph highway down to 25 mph when activeSegmentIsHighway == false
        assertEquals(
            25,
            NavigatorHolder.resolveActiveRouteSegmentLockedSpeedLimitMph(
                candidateSpeedLimitMph = 50,
                candidateRoadName = "NY-9A / Henry Hudson Pkwy",
                activeStepRoadName = "Columbus Ave",
                activeSegmentIsHighway = false,
                lateralDistanceMeters = 18.0,
                activeSegmentBearingDeg = 15.0,
                candidateBearingDeg = 16.0,
                fallbackSurfaceLimitMph = 25,
                existingPostedSpeedLimitMph = 50
            )
        )

        // Exiting motorway onto surface street releases cleanly to valid locked surface speed limit
        assertEquals(
            30,
            NavigatorHolder.resolveActiveRouteSegmentLockedSpeedLimitMph(
                candidateSpeedLimitMph = 30,
                candidateRoadName = "Columbus Ave",
                activeStepRoadName = "Columbus Ave",
                activeSegmentIsHighway = false,
                lateralDistanceMeters = 6.0,
                activeSegmentBearingDeg = 15.0,
                candidateBearingDeg = 18.0,
                fallbackSurfaceLimitMph = 25,
                existingPostedSpeedLimitMph = 55
            )
        )
    }
}
