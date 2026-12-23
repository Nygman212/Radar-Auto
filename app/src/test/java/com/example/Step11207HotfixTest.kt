package com.example

import com.example.auto.TurnSubPillBinder
import com.example.service.AddressDisplayFormatter
import com.example.service.ExternalRoadControlNode
import com.example.service.RadarForegroundService
import com.example.service.SpeedLimitProvider
import com.example.service.TomTomRoutingClient
import com.example.state.ActiveNavigationState
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.RoadControlCacheSyncState
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * JUnit 4 verification suite for Build 109 (`109.11.20.7`) hotfixes HF-01 through HF-05.
 * Uses RobolectricTestRunner (matching existing JSON-parsing tests in this repo) because
 * android.jar stubs out org.json.JSONObject on the bare JVM unit-test classpath.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step11207HotfixTest {

    @Test
    fun hf01ManualSyncPreemptsBackgroundSelfHealsStaleAndPreservesManualError() {
        assertEquals(
            RadarForegroundService.Companion.RoadControlManualSyncDecision.IGNORE_ACTIVE_MANUAL,
            RadarForegroundService.evaluateRoadControlManualSyncPreemption(
                isSyncing = true,
                jobActive = true,
                jobIsManual = true
            )
        )
        assertEquals(
            RadarForegroundService.Companion.RoadControlManualSyncDecision.PREEMPT_AND_LAUNCH_MANUAL,
            RadarForegroundService.evaluateRoadControlManualSyncPreemption(
                isSyncing = true,
                jobActive = true,
                jobIsManual = false
            )
        )
        assertEquals(
            RadarForegroundService.Companion.RoadControlManualSyncDecision.LAUNCH,
            RadarForegroundService.evaluateRoadControlManualSyncPreemption(
                isSyncing = true,
                jobActive = false,
                jobIsManual = false
            )
        )
        assertEquals(
            RadarForegroundService.Companion.RoadControlManualSyncDecision.LAUNCH,
            RadarForegroundService.evaluateRoadControlManualSyncPreemption(
                isSyncing = false,
                jobActive = false,
                jobIsManual = false
            )
        )

        val manualFailureState = RoadControlCacheSyncState(
            isSyncing = false,
            cachedTrafficLightCount = 4,
            cachedStopSignCount = 2,
            lastSyncEpochMs = 1_000L,
            lastProviderName = "Overpass",
            lastError = "HTTP 504 timeout"
        )
        val nodes = listOf(
            ExternalRoadControlNode("n1", RoadControlType.TRAFFIC_LIGHT, 41.03, -73.76, "Main St"),
            ExternalRoadControlNode("n2", RoadControlType.STOP_SIGN, 41.031, -73.761, "Oak St")
        )

        val preservedOnFailure = RadarForegroundService.applyOpportunisticRoadControlOutcome(
            previousState = manualFailureState,
            success = false,
            providerName = "Overpass Mirror",
            effectiveNodes = nodes,
            nowMs = 2_000L
        )
        assertEquals(manualFailureState, preservedOnFailure)
        assertEquals("HTTP 504 timeout", preservedOnFailure.lastError)

        val preservedOnEmpty = RadarForegroundService.applyOpportunisticRoadControlOutcome(
            previousState = manualFailureState,
            success = true,
            providerName = "Overpass Mirror",
            effectiveNodes = emptyList(),
            nowMs = 2_500L
        )
        assertEquals(manualFailureState, preservedOnEmpty)
        assertEquals("HTTP 504 timeout", preservedOnEmpty.lastError)

        val healedOnSuccess = RadarForegroundService.applyOpportunisticRoadControlOutcome(
            previousState = manualFailureState,
            success = true,
            providerName = "Overpass Mirror",
            effectiveNodes = nodes,
            nowMs = 3_000L
        )
        assertFalse(healedOnSuccess.isSyncing)
        assertEquals(1, healedOnSuccess.cachedTrafficLightCount)
        assertEquals(1, healedOnSuccess.cachedStopSignCount)
        assertEquals(3_000L, healedOnSuccess.lastSyncEpochMs)
        assertEquals("Overpass Mirror", healedOnSuccess.lastProviderName)
        assertNull(healedOnSuccess.lastError)
    }

    @Test
    fun hf02GarageExitBlindNullReleaseAndOrphanEviction() {
        val homeLat = 41.0260
        val homeLng = -73.7600
        val fav = FavoriteDestination(
            id = "fav_home",
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination(
                placeId = "p_home",
                name = "Home",
                address = "14 Guernsey Ave, White Plains, NY",
                lat = homeLat,
                lng = homeLng
            )
        )
        val favorites = listOf(fav)

        // ~30m north @ 5 mph -> locked on favorite street
        val lat30m = homeLat + (30.0 / 111_320.0)
        val step30m = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = lat30m,
            lng = homeLng,
            candidateStreet = null,
            speedMph = 5.0,
            favorites = favorites,
            nowMs = 1_000L,
            isGarageMuteActive = false
        )
        assertTrue(step30m.isLocked)
        assertEquals("14 Guernsey Ave", step30m.resolvedStreet)

        // ~45m north @ 22 mph (> 17 mph exit threshold) with candidateStreet = null -> released
        val lat45m = homeLat + (45.0 / 111_320.0)
        val step45m = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = lat45m,
            lng = homeLng,
            candidateStreet = null,
            speedMph = 22.0,
            favorites = favorites,
            nowMs = 3_000L,
            previousState = step30m.nextState,
            isGarageMuteActive = false
        )
        assertFalse(step45m.isLocked)
        assertNull(step45m.resolvedStreet)
        assertEquals("fav_home", step45m.nextState.releasedFavoriteId)

        // ~65m north @ 25 mph -> outside 60m radius, stays unlocked with live road
        val lat65m = homeLat + (65.0 / 111_320.0)
        val step65m = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = lat65m,
            lng = homeLng,
            candidateStreet = "Bryant Ave",
            speedMph = 25.0,
            favorites = favorites,
            nowMs = 5_000L,
            previousState = step45m.nextState,
            isGarageMuteActive = false
        )
        assertFalse(step65m.isLocked)
        assertEquals("Bryant Ave", step65m.resolvedStreet)

        // Orphan eviction: stale garage-locked street evicted when transitioning out into Active Nav
        val evictedReseed = RadarForegroundService.resolveStaleGarageStreetEviction(
            staleLockedStreet = "Guernsey Ave",
            currentRoadName = "14 Guernsey Ave",
            isActiveNav = true,
            activeRouteStepRoadName = "Bryant Ave",
            knownCity = "White Plains"
        )
        assertTrue(evictedReseed.shouldEvictCurrentRoad)
        assertEquals("Bryant Ave", evictedReseed.replacementRoadName)

        val evictedClear = RadarForegroundService.resolveStaleGarageStreetEviction(
            staleLockedStreet = "Guernsey Ave",
            currentRoadName = "Guernsey Ave",
            isActiveNav = false,
            activeRouteStepRoadName = "Bryant Ave",
            knownCity = "White Plains"
        )
        assertTrue(evictedClear.shouldEvictCurrentRoad)
        assertNull(evictedClear.replacementRoadName)
    }

    @Test
    fun hf03StepAdvanceLatchCommitsTurnImmediatelyAfterSameStreetTick() {
        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()

        // Seed step 2 on Main St
        val seeded = debouncer.evaluate(
            currentStreet = "Main St",
            candidateStreet = "Main St",
            speedMph = 25.0,
            lat = 41.0500,
            lng = -73.5400,
            bearingDeg = 90.0,
            nowMs = 10_000L,
            activeRouteLegBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 2
        )
        assertEquals("Main St", seeded)

        // Advance to step 3 while reverse-geocoder still reports same street "Main St"
        // Latch must remain armed across this same-street tick
        val sameStreetAfterAdvance = debouncer.evaluate(
            currentStreet = "Main St",
            candidateStreet = "120 Main St",
            speedMph = 1.0,
            lat = 41.0500,
            lng = -73.5398,
            bearingDeg = 90.0,
            nowMs = 10_600L,
            activeRouteLegBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 3,
            activeStepIndexAdvanced = true
        )
        assertEquals("120 Main St", sameStreetAfterAdvance)

        // Next tick (< 2_500 ms later) reports "Hoyt St" -> commits immediately on Tick 1!
        val committed = debouncer.evaluate(
            currentStreet = "120 Main St",
            candidateStreet = "Hoyt St",
            speedMph = 1.0,
            lat = 41.0500,
            lng = -73.5395,
            bearingDeg = 92.0,
            nowMs = 11_200L,
            activeRouteLegBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 3
        )
        assertEquals("Hoyt St", committed)
    }

    @Test
    fun hf04StationaryFreezeBlocksCrossStreetWhileAllowingHouseNumberAndTieBreaker() {
        val freeDriveDebouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
        val activeNavDebouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()

        // Hold "S State St" against "Greenwich Ave" at 0.0 mph over 10 seconds in both Free Drive & Active Nav
        for (sec in 0..10) {
            val t = 20_000L + sec * 1_000L
            assertEquals(
                "S State St",
                freeDriveDebouncer.evaluate(
                    currentStreet = "S State St",
                    candidateStreet = "Greenwich Ave",
                    speedMph = 0.0,
                    lat = 41.0510,
                    lng = -73.5380,
                    bearingDeg = 90.0,
                    nowMs = t,
                    committedStreetBearingDeg = 90.0,
                    isActiveNav = false
                )
            )
            assertEquals(
                "S State St",
                activeNavDebouncer.evaluate(
                    currentStreet = "S State St",
                    candidateStreet = "Greenwich Ave",
                    speedMph = 0.0,
                    lat = 41.0510,
                    lng = -73.5380,
                    bearingDeg = 90.0,
                    nowMs = t,
                    activeRouteLegBearingDeg = 90.0,
                    isActiveNav = true,
                    activeStepIndex = 1
                )
            )
        }

        // Same-street house number enrichment still commits immediately at 0.0 mph
        assertEquals(
            "677 Washington Blvd",
            freeDriveDebouncer.evaluate(
                currentStreet = "Washington Blvd",
                candidateStreet = "677 Washington Blvd",
                speedMph = 0.0,
                lat = 41.0510,
                lng = -73.5380,
                bearingDeg = 90.0,
                nowMs = 31_000L,
                isActiveNav = false
            )
        )

        // TomTom reverse geocode < 5 mph committed-road tie-breaker prefers committed road over index 0 cross-street
        val reverseJson = """
            {
              "addresses": [
                {
                  "address": {
                    "streetName": "Greenwich Ave",
                    "municipality": "Stamford",
                    "countrySubdivisionCode": "CT",
                    "speedLimit": "25 MPH"
                  }
                },
                {
                  "address": {
                    "streetName": "S State St",
                    "municipality": "Stamford",
                    "countrySubdivisionCode": "CT",
                    "speedLimit": "30 MPH"
                  }
                }
              ]
            }
        """.trimIndent()

        val speedLimitProvider = SpeedLimitProvider()
        val tiedAtLowSpeed = speedLimitProvider.parseTomTomReverseGeocodeJson(
            rawJson = reverseJson,
            currentSpeedMph = 2.0,
            isHighwayContext = false,
            currentCommittedRoadName = "S State St"
        )
        assertEquals("S State St", tiedAtLowSpeed.roadName)
        assertEquals(30, tiedAtLowSpeed.limitMph)

        // At >= 5.0 mph (Build 111 / Carbon 110.11.21.1e), committed-road continuity prefers the
        // matching committed road over index-0 cross-streets unless expectedRouteRoadName overrides it.
        val continuityAtSpeed = speedLimitProvider.parseTomTomReverseGeocodeJson(
            rawJson = reverseJson,
            currentSpeedMph = 5.0,
            isHighwayContext = false,
            currentCommittedRoadName = "S State St"
        )
        assertEquals("S State St", continuityAtSpeed.roadName)
        assertEquals(30, continuityAtSpeed.limitMph)

        val expectedRouteOverride = speedLimitProvider.parseTomTomReverseGeocodeJson(
            rawJson = reverseJson,
            currentSpeedMph = 5.0,
            isHighwayContext = false,
            currentCommittedRoadName = "S State St",
            expectedRouteRoadName = "Greenwich Ave"
        )
        assertEquals("Greenwich Ave", expectedRouteOverride.roadName)
        assertEquals(25, expectedRouteOverride.limitMph)
    }

    @Test
    fun hf05TomTomInterchangePromotesI95NAndPreservesKeepLAndLookahead() {
        val origin = LatLngPoint(41.0000, -73.6800)
        val destination = RouteDestination(
            placeId = "dest_stamford",
            name = "Stamford Station",
            address = "30 Station Pl, Stamford, CT",
            lat = 41.0469,
            lng = -73.5415
        )
        val json = """
            {
              "routes": [
                {
                  "summary": {
                    "lengthInMeters": 14000,
                    "travelTimeInSeconds": 720,
                    "trafficDelayInSeconds": 0,
                    "historicTrafficTravelTimeInSeconds": 720,
                    "noTrafficTravelTimeInSeconds": 720
                  },
                  "legs": [
                    {
                      "points": [
                        {"latitude": 41.0000, "longitude": -73.6800},
                        {"latitude": 41.0100, "longitude": -73.6500},
                        {"latitude": 41.0450, "longitude": -73.5450},
                        {"latitude": 41.0469, "longitude": -73.5415}
                      ]
                    }
                  ],
                  "guidance": {
                    "instructions": [
                      {
                        "maneuver": "DEPART",
                        "roadNumbers": ["I-287 E"],
                        "message": "Head east on I-287 E",
                        "routeOffsetInMeters": 0,
                        "travelTimeInSeconds": 0,
                        "point": {"latitude": 41.0000, "longitude": -73.6800}
                      },
                      {
                        "maneuver": "KEEP_LEFT",
                        "roadNumbers": ["I-287 E"],
                        "signpostText": "I-95 N / New Haven",
                        "message": "Keep left onto I-95 N toward New Haven",
                        "routeOffsetInMeters": 1500,
                        "travelTimeInSeconds": 80,
                        "point": {"latitude": 41.0100, "longitude": -73.6500}
                      },
                      {
                        "maneuver": "MOTORWAY_EXIT_RIGHT",
                        "exitNumber": "7",
                        "street": "EXIT 7 S State St",
                        "message": "Take exit 7 toward S State St",
                        "routeOffsetInMeters": 13500,
                        "travelTimeInSeconds": 680,
                        "point": {"latitude": 41.0450, "longitude": -73.5450}
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val plans = TomTomRoutingClient.parseTomTomRoutesJson(json, destination, origin)
        assertEquals(1, plans.size)
        val steps = plans.first().steps
        assertEquals(3, steps.size)

        val interchangeStep = steps[1]
        assertEquals(ManeuverDirection.FORK_LEFT, interchangeStep.maneuverDirection)
        assertEquals("I-95 N", interchangeStep.roadName)
        assertEquals("KEEP L", TurnSubPillBinder.conciseActionBadgeLabel(interchangeStep.maneuverDirection))
        assertTrue(interchangeStep.isHighwayApproach)

        // From step 0: nextStep must expose I-95 N and thenStep must expose EXIT 7 S State St without collapsing
        val navFromStart = ActiveNavigationState.fromRoute(
            destination = destination,
            steps = steps,
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 1500,
            destinationRemainingMeters = 14000,
            destinationRemainingSeconds = 720,
            nowEpochMs = 100_000L
        )
        assertNotNull(navFromStart.nextStep)
        assertEquals("I-95 N", navFromStart.nextStep?.roadName)
        assertEquals(ManeuverDirection.FORK_LEFT, navFromStart.nextStep?.maneuverDirection)
        assertNotNull(navFromStart.thenStep)
        assertEquals("EXIT 7 S State St", navFromStart.thenStep?.roadName)
        assertEquals("7", navFromStart.thenStep?.exitNumber)

        // From step 1: primary exposes I-95 N and nextStep exposes EXIT 7 S State St
        val navAtFork = ActiveNavigationState.fromRoute(
            destination = destination,
            steps = steps,
            requestedStepIndex = 1,
            remainingManeuverDistanceMeters = 12000,
            destinationRemainingMeters = 12500,
            destinationRemainingSeconds = 640,
            nowEpochMs = 100_000L
        )
        assertEquals("I-95 N", navAtFork.activeStep?.roadName)
        assertEquals("EXIT 7 S State St", navAtFork.nextStep?.roadName)
    }

    @Test
    fun hf05OsrmInterchangeAndSwitchMotorwayMapping() {
        assertEquals(
            ManeuverDirection.FORK_LEFT,
            TomTomRoutingClient.mapTomTomManeuver("SWITCH_MOTORWAY_LEFT")
        )
        assertEquals(
            ManeuverDirection.FORK_RIGHT,
            TomTomRoutingClient.mapTomTomManeuver("SWITCH_MOTORWAY_RIGHT")
        )
        assertEquals(
            ManeuverDirection.FORK_LEFT,
            TomTomRoutingClient.mapTomTomManeuver("SWITCH_MOTORWAY", message = "Keep left onto I-95 N")
        )
        assertEquals(
            ManeuverDirection.FORK_RIGHT,
            TomTomRoutingClient.mapTomTomManeuver("SWITCH_MOTORWAY", turnAngleDeg = 18.5)
        )
        assertEquals(
            ManeuverDirection.FORK_LEFT,
            TomTomRoutingClient.mapTomTomManeuver("SWITCH_MOTORWAY", turnAngleDeg = -18.5)
        )
        assertEquals(
            ManeuverDirection.MERGE,
            TomTomRoutingClient.mapTomTomManeuver("SWITCH_MOTORWAY")
        )

        val origin = LatLngPoint(41.0000, -73.6800)
        val destination = RouteDestination(
            placeId = "dest_osrm",
            name = "Stamford",
            address = "S State St, Stamford, CT",
            lat = 41.0469,
            lng = -73.5415
        )
        val osrmJson = """
            {
              "routes": [
                {
                  "distance": 14000.0,
                  "duration": 720.0,
                  "geometry": {
                    "coordinates": [[-73.6800, 41.0000], [-73.6500, 41.0100], [-73.5450, 41.0450]]
                  },
                  "legs": [
                    {
                      "steps": [
                        {
                          "distance": 1500.0,
                          "duration": 80.0,
                          "name": "",
                          "ref": "I-287 E",
                          "maneuver": { "type": "depart", "location": [-73.6800, 41.0000] }
                        },
                        {
                          "distance": 12000.0,
                          "duration": 600.0,
                          "name": "",
                          "ref": "I-287 E",
                          "destinations": "I-95 N: New Haven",
                          "maneuver": { "type": "fork", "modifier": "slight left", "location": [-73.6500, 41.0100] }
                        },
                        {
                          "distance": 500.0,
                          "duration": 40.0,
                          "name": "S State St",
                          "exits": "7",
                          "destinations": "S State St",
                          "maneuver": { "type": "off ramp", "modifier": "right", "location": [-73.5450, 41.0450] }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val plans = TomTomRoutingClient.parseOsrmRoutesJson(osrmJson, destination, origin)
        assertEquals(1, plans.size)
        val steps = plans.first().steps
        assertEquals(3, steps.size)

        assertEquals(ManeuverDirection.FORK_LEFT, steps[1].maneuverDirection)
        assertEquals("I-95 N", steps[1].roadName)
        assertTrue(steps[1].isHighwayApproach)

        assertEquals(ManeuverDirection.RAMP_RIGHT, steps[2].maneuverDirection)
        assertEquals("7", steps[2].exitNumber)
        assertEquals("S State St", steps[2].roadName)
        assertTrue(steps[2].isHighwayApproach)
    }
}
