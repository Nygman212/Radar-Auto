package com.example

import android.content.Intent
import android.location.Location
import androidx.car.app.CarContext
import androidx.car.app.model.Distance
import com.example.auto.CarEvChargerDetailScreen
import com.example.auto.ClusterNavigationController
import com.example.auto.RadarNavScreen
import com.example.service.DrivingEnvironmentMode
import com.example.service.PlacesAutocompleteRepository
import com.example.service.TomTomRoutingClient
import com.example.service.TunnelDeadReckoningEngine
import com.example.state.ClusterTbtMode
import com.example.state.EvChargingAvailability
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.PoiCategory
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RoutePoi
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
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Pass1NavigationAndSensorTest {

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    private fun makeLocation(
        lat: Double,
        lng: Double,
        speedMps: Float = 20f,
        bearingDeg: Float = 0f,
        accuracyM: Float = 6f,
        timeMs: Long = 1_000_000L
    ): Location = Location("gps").apply {
        latitude = lat
        longitude = lng
        speed = speedMps
        bearing = bearingDeg
        accuracy = accuracyM
        time = timeMs
    }

    // ── 1. Instrument Cluster Miles-to-Destination Countdown (TBT Regression Fix) ──────────

    @Test
    fun gatedTripOmitsTurnStepWhileKeepingLiveDestinationMilesAndEtaCountdown() {
        val destination = RouteDestination(
            placeId = "dest-mach-e",
            name = "Dearborn Supercharger",
            address = "5001 Auto Club Dr, Dearborn, MI",
            lat = 42.3174,
            lng = -83.2104
        )
        // 9.8 miles remaining (~15,772 m), next highway exit 5.0 miles away (outside 3.0 mi / 120s gate)
        val step98Mi = NavStepPreview(
            instruction = "Take exit 42A toward I-94 East",
            roadName = "I-94 E",
            distanceMeters = 8_047,
            remainingMeters = 15_772,
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "42A",
            isHighwayRoad = true
        )

        val gatedTrip1 = ClusterNavigationController.buildNativeTrip(
            destination = destination,
            step = step98Mi,
            currentRoadName = "I-94 W",
            currentSpeedMps = 30.0,
            nowEpochMs = 1_750_000_000_000L,
            timeZone = TimeZone.getTimeZone("America/Detroit"),
            includeManeuverStep = false
        )

        assertEquals(1, gatedTrip1.destinations.size)
        assertEquals(1, gatedTrip1.destinationTravelEstimates.size)
        assertTrue("Gated trip must suppress turn step cards between thresholds", gatedTrip1.steps.isEmpty())
        assertTrue(gatedTrip1.stepTravelEstimates.isEmpty())
        assertEquals("I-94 W", gatedTrip1.currentRoad?.toString())

        val est1 = gatedTrip1.destinationTravelEstimates.first()
        assertEquals(Distance.UNIT_MILES_P1, est1.remainingDistance?.displayUnit)
        assertEquals(9.8, est1.remainingDistance?.displayDistance ?: 0.0, 0.05)
        assertEquals(600L, est1.remainingTimeSeconds)

        // Decrements smoothly as vehicle drives down the highway (9.3 mi remaining)
        val gatedTrip2 = ClusterNavigationController.buildNativeTrip(
            destination = destination,
            step = step98Mi.copy(distanceMeters = 7_242, remainingMeters = 14_967, remainingSeconds = 570),
            currentRoadName = "I-94 W",
            currentSpeedMps = 30.0,
            nowEpochMs = 1_750_000_030_000L,
            timeZone = TimeZone.getTimeZone("America/Detroit"),
            includeManeuverStep = false
        )
        val est2 = gatedTrip2.destinationTravelEstimates.first()
        assertTrue(gatedTrip2.steps.isEmpty())
        assertEquals(9.3, est2.remainingDistance?.displayDistance ?: 0.0, 0.05)
        assertTrue(est2.remainingDistance!!.displayDistance < est1.remainingDistance!!.displayDistance)
        assertEquals(570L, est2.remainingTimeSeconds)

        // Once inside 3.0 mi highway window, maneuver step appears alongside destination countdown
        val activeStepTrip = ClusterNavigationController.buildNativeTrip(
            destination = destination,
            step = step98Mi.copy(distanceMeters = 4_023, remainingMeters = 11_748, remainingSeconds = 450),
            currentRoadName = "I-94 W",
            currentSpeedMps = 30.0,
            nowEpochMs = 1_750_000_150_000L,
            timeZone = TimeZone.getTimeZone("America/Detroit"),
            includeManeuverStep = true
        )
        assertEquals(1, activeStepTrip.destinations.size)
        assertEquals(1, activeStepTrip.steps.size)
        assertEquals(7.3, activeStepTrip.destinationTravelEstimates.first().remainingDistance?.displayDistance ?: 0.0, 0.05)
    }

    // ── 2. DC Charger Precondition Handoff (Google Maps Integration) ───────────────────────

    @Test
    fun googleMapsPreconditionIntentMatchesGeoSpecAndHandoffReleasesClusterWhileKeepingRoute() {
        val intent = CarEvChargerDetailScreen.buildGoogleMapsPreconditionIntent(
            lat = 42.3174,
            lng = -83.2104,
            name = "Electrify America - Dearborn"
        )
        assertEquals(CarContext.ACTION_NAVIGATE, intent.action)
        assertEquals(
            "geo:0,0?q=42.3174,-83.2104(Electrify%20America%20-%20Dearborn)",
            intent.dataString
        )

        // Simulate active internal destination kept silently during handoff
        val existingDest = RouteDestination("dest-1", "Home", "123 Main St", 42.40, -83.10)
        RadarAppState.updateActiveDestination(existingDest)

        var endedClusterCount = 0
        var launchedIntent: Intent? = null
        var toastMessage: String? = null

        val ok = CarEvChargerDetailScreen.performPreconditionHandoff(
            lat = 42.3174,
            lng = -83.2104,
            name = "Electrify America - Dearborn",
            onEndClusterNavigation = { endedClusterCount++ },
            onStartCarApp = { launchedIntent = it },
            onShowToast = { toastMessage = it }
        )

        assertTrue(ok)
        assertEquals(1, endedClusterCount)
        assertNotNull(launchedIntent)
        assertEquals(CarContext.ACTION_NAVIGATE, launchedIntent?.action)
        assertTrue(RadarAppState.clusterHandedOffToExternalNav.value)
        // Internal route remains active silently without cluster ownership
        assertEquals(existingDest, RadarAppState.activeDestination.value)
        assertNotNull(toastMessage)
    }

    @Test
    fun preconditionHandoffRestoresClusterFlagAndShowsToastWhenNoExternalNavResponds() {
        var endedClusterCount = 0
        var toastMessage: String? = null

        val ok = CarEvChargerDetailScreen.performPreconditionHandoff(
            lat = 42.3174,
            lng = -83.2104,
            name = "Tesla Supercharger",
            onEndClusterNavigation = { endedClusterCount++ },
            onStartCarApp = { throw IllegalStateException("No external car nav app") },
            onShowToast = { toastMessage = it }
        )

        assertFalse(ok)
        assertEquals(1, endedClusterCount)
        assertFalse(RadarAppState.clusterHandedOffToExternalNav.value)
        assertEquals(CarEvChargerDetailScreen.FALLBACK_NO_NAV_HANDLER_TOAST, toastMessage)
    }

    @Test
    fun tomTomSearchIdentifiesEvChargingStationsByCategoryAndBrandName() {
        val rawJson = """
            {
              "results": [
                {
                  "id": "ev1",
                  "dist": 2400,
                  "position": { "lat": 42.3174, "lon": -83.2104 },
                  "poi": {
                    "name": "Electrify America Charging Station",
                    "categorySet": [{ "id": 7309 }],
                    "categories": ["electric vehicle station"]
                  },
                  "address": { "freeformAddress": "5001 Auto Club Dr, Dearborn, MI" }
                },
                {
                  "id": "coffee1",
                  "dist": 800,
                  "position": { "lat": 42.3200, "lon": -83.2000 },
                  "poi": {
                    "name": "Starbucks",
                    "categorySet": [{ "id": 9376 }],
                    "categories": ["cafe/pub"]
                  },
                  "address": { "freeformAddress": "100 Michigan Ave, Dearborn, MI" }
                }
              ]
            }
        """.trimIndent()

        val parsed = PlacesAutocompleteRepository.parseTomTomSearchResponse(rawJson)
        assertEquals(2, parsed.size)
        assertTrue(parsed[0].isEvChargingStation)
        assertFalse(parsed[1].isEvChargingStation)
    }

    // ── 3. Sensor-Gated Dead Reckoning (Overpass Hold, IMU Stop/Turn, Tunnel/Garage) ───────

    @Test
    fun overpassBriefDropoutAndDegradedAccuracyFreezeMarkerForFullFourSeconds() {
        val engine = TunnelDeadReckoningEngine()
        val t0 = 10_000_000L
        val p0 = LatLngPoint(42.3300, -83.0500)
        val p1 = TunnelDeadReckoningEngine.projectForward(p0.lat, p0.lng, bearingDeg = 90.0, distanceMeters = 500.0)
        val route = listOf(p0, p1)

        engine.onLiveGnssFix(
            makeLocation(p0.lat, p0.lng, speedMps = 28f, bearingDeg = 90f, accuracyM = 5f, timeMs = t0),
            nowMs = t0
        )

        // Degraded multipath fix (> 35m accuracy) arrives under overpass at t0 + 500ms -> triggers immediate hold
        val degradedFix = makeLocation(p0.lat + 0.005, p0.lng + 0.005, speedMps = 28f, accuracyM = 52f, timeMs = t0 + 500L)
        assertTrue(engine.isDegradedAccuracyFix(degradedFix))
        engine.onLiveGnssFix(degradedFix, nowMs = t0 + 500L)

        // Check ticks across 3.5 seconds of overpass dropout -> marker MUST remain frozen at p0 with 0 displacement
        for (elapsedMs in listOf(1_000L, 2_000L, 3_000L, 3_800L)) {
            val tick = engine.tick(
                nowMs = t0 + 500L + elapsedMs,
                activeRoutePoints = route,
                context = TunnelDeadReckoningEngine.DeadReckoningContext(isInTomTomTunnel = false)
            )
            assertNotNull(tick)
            assertTrue("Must remain in 4-second grace hold at ${elapsedMs}ms", tick!!.state.isHoldingGracePeriod)
            assertFalse("Must not extrapolate during 4-second overpass hold", tick.state.isActive)
            assertEquals(p0.lat, tick.location.latitude, 1e-6)
            assertEquals(p0.lng, tick.location.longitude, 1e-6)
            assertEquals(0.0, tick.state.imputedDistanceMeters, 1e-6)
        }

        // Healthy fix returns after overpass (< 4s) -> exits hold cleanly without false reconciliation drift
        val healthyAfterOverpass = makeLocation(p0.lat, p0.lng + 0.001, speedMps = 28f, accuracyM = 6f, timeMs = t0 + 4_200L)
        val recovered = engine.onLiveGnssFix(healthyAfterOverpass, nowMs = t0 + 4_200L)
        assertFalse(recovered.isActive)
        assertFalse(recovered.isHoldingGracePeriod)
        assertFalse(recovered.isReconciling)
    }

    @Test
    fun imuBrakingAndRedLightStopZeroesVelocityAndGyroscopeUpdatesTurnHeadingUnderBridge() {
        val engine = TunnelDeadReckoningEngine()
        val t0 = 20_000_000L
        val startLat = 42.3314
        val startLng = -83.0458

        engine.onLiveGnssFix(
            makeLocation(startLat, startLng, speedMps = 12f, bearingDeg = 90f, accuracyM = 5f, timeMs = t0),
            nowMs = t0
        )

        // Enter stale dropout (> 1500ms) and hold through 4s while vehicle brakes to a red light under a bridge
        engine.tick(nowMs = t0 + 2_000L) // starts dropout & seeds IMU at 12 m/s
        // Strong braking deceleration (-3.5 m/s² for 4 seconds brings speed well below 2 mph -> 0)
        for (i in 1..10) {
            engine.onLinearAccelerationSample(0.0, -3.5, 0.0, nowMs = t0 + 2_000L + i * 400L)
        }

        val stoppedTick = engine.tick(
            nowMs = t0 + 6_200L,
            activeRoutePoints = emptyList(),
            context = TunnelDeadReckoningEngine.DeadReckoningContext(isInTomTomTunnel = true)
        )
        assertNotNull(stoppedTick)
        assertTrue("IMU stop gate must flag vehicle stopped at red light", stoppedTick!!.state.isImuStopped)
        assertEquals(0.0, stoppedTick.state.speedMps, 1e-6)
        assertEquals(startLat, stoppedTick.location.latitude, 1e-6)
        assertEquals(startLng, stoppedTick.location.longitude, 1e-6)

        // Now verify gyroscope z-axis yaw-rate integration turns heading smoothly under an overpass
        val gyroEngine = TunnelDeadReckoningEngine()
        gyroEngine.onLiveGnssFix(
            makeLocation(startLat, startLng, speedMps = 10f, bearingDeg = 90f, accuracyM = 5f, timeMs = t0),
            nowMs = t0
        )
        // Right turn (negative Z angular velocity = -0.5236 rad/s ≈ -30 deg/s for 1.5s -> +45° clockwise heading)
        gyroEngine.onGyroscopeSample(0.0, 0.0, -0.5235987, nowMs = t0 + 2_000L)
        gyroEngine.onGyroscopeSample(0.0, 0.0, -0.5235987, nowMs = t0 + 2_500L)
        gyroEngine.onGyroscopeSample(0.0, 0.0, -0.5235987, nowMs = t0 + 3_000L)
        gyroEngine.onGyroscopeSample(0.0, 0.0, -0.5235987, nowMs = t0 + 3_500L)

        val turnedTick = gyroEngine.tick(nowMs = t0 + 3_600L)
        assertNotNull(turnedTick)
        // Starting from 90° East + ~45° clockwise right turn -> ~135° Southeast
        assertTrue(
            "Expected gyroscope yaw integration to rotate heading near 135°, got ${turnedTick!!.location.bearing}",
            abs(turnedTick.location.bearing - 135f) < 6f
        )
    }

    @Test
    fun tomTomTunnelSectionParsingAndParkingGarageProximityEnablePostHoldDeadReckoning() {
        val url = TomTomRoutingClient.buildRoutingUrl(
            origin = LatLngPoint(42.33, -83.05),
            destination = RouteDestination("d1", "Garage", "Detroit", 42.34, -83.04),
            apiKey = "test-key"
        )
        assertTrue("TomTom routing request must include sectionType=tunnel", url.contains("sectionType=tunnel"))

        val routeJson = """
            {
              "routes": [
                {
                  "summary": { "lengthInMeters": 1000, "travelTimeInSeconds": 60 },
                  "legs": [{
                    "points": [
                      { "latitude": 42.3300, "longitude": -83.0500 },
                      { "latitude": 42.3310, "longitude": -83.0500 },
                      { "latitude": 42.3320, "longitude": -83.0500 },
                      { "latitude": 42.3330, "longitude": -83.0500 }
                    ]
                  }],
                  "sections": [
                    { "sectionType": "TUNNEL", "startPointIndex": 1, "endPointIndex": 2 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsedPlans = TomTomRoutingClient.parseTomTomRoutesJson(
            rawJson = routeJson,
            destination = RouteDestination("d1", "Windsor", "ON", 42.3330, -83.0500),
            origin = LatLngPoint(42.3300, -83.0500)
        )
        assertEquals(1, parsedPlans.size)
        assertEquals(listOf(1..2), parsedPlans.first().tunnelPointRanges)

        val insideTunnel = TunnelDeadReckoningEngine.isPointInTomTomTunnel(
            point = LatLngPoint(42.3315, -83.0500),
            routePoints = parsedPlans.first().points,
            tunnelPointRanges = parsedPlans.first().tunnelPointRanges
        )
        assertTrue(insideTunnel)

        val garageDest = RouteDestination("g1", "Z-Lot Parking Garage", "1234 Library St", 42.3340, -83.0460)
        val within100m = TunnelDeadReckoningEngine.projectForward(garageDest.lat, garageDest.lng, 180.0, 100.0)
        val beyond250m = TunnelDeadReckoningEngine.projectForward(garageDest.lat, garageDest.lng, 180.0, 250.0)

        assertTrue(
            TunnelDeadReckoningEngine.isWithinParkingGarageProximity(
                point = within100m,
                activeDestination = garageDest,
                routePois = emptyList()
            )
        )
        assertFalse(
            TunnelDeadReckoningEngine.isWithinParkingGarageProximity(
                point = beyond250m,
                activeDestination = garageDest,
                routePois = emptyList()
            )
        )

        // Verify post-4s hold does NOT extrapolate if neither IMU motion nor tunnel/garage is active
        val engine = TunnelDeadReckoningEngine()
        val t0 = 30_000_000L
        engine.onLiveGnssFix(makeLocation(42.3300, -83.0500, speedMps = 15f, bearingDeg = 0f, timeMs = t0), nowMs = t0)
        val ineligibleTick = engine.tick(
            nowMs = t0 + 6_000L,
            activeRoutePoints = emptyList(),
            context = TunnelDeadReckoningEngine.DeadReckoningContext(
                isInTomTomTunnel = false,
                isNearDestinationParkingGarage = false
            )
        )
        assertNotNull(ineligibleTick)
        assertFalse("Must not extrapolate without IMU motion, tunnel, or garage", ineligibleTick!!.state.isActive)
        assertEquals(0.0, ineligibleTick.state.imputedDistanceMeters, 1e-6)

        // Confirm 68dp ActionStrip clearance remains preserved
        assertEquals(68, RadarNavScreen.computeTopHudActionStripClearancePx(density = 1f))

        // Confirm parking POI fallback within 150m also triggers garage eligibility
        val parkingPoi = RoutePoi(
            id = "park-1",
            name = "Renaissance Center Parking Deck",
            category = PoiCategory.REST_PARKING,
            address = "100 Beaubien St",
            lat = 42.3295,
            lng = -83.0400,
            evAvailability = EvChargingAvailability(4, 6, 150.0, "CCS")
        )
        assertTrue(
            TunnelDeadReckoningEngine.isWithinParkingGarageProximity(
                point = TunnelDeadReckoningEngine.projectForward(parkingPoi.lat, parkingPoi.lng, 0.0, 80.0),
                activeDestination = null,
                routePois = listOf(parkingPoi)
            )
        )
    }

    @Test
    fun degradedGnssFixPreservesImuStoppedSnapshotAndOffRouteDropoutDoesNotTeleportToRoute() {
        val engine = TunnelDeadReckoningEngine()
        val t0 = 40_000_000L
        // Route runs north along lng = -83.0500, while vehicle is 250m east off-route in a parking lot
        val routeStart = LatLngPoint(42.3300, -83.0500)
        val routeEnd = TunnelDeadReckoningEngine.projectForward(routeStart.lat, routeStart.lng, 0.0, 600.0)
        val offRouteStart = TunnelDeadReckoningEngine.projectForward(routeStart.lat, routeStart.lng, 90.0, 250.0)
        val route = listOf(routeStart, routeEnd)

        engine.onLiveGnssFix(
            makeLocation(offRouteStart.lat, offRouteStart.lng, speedMps = 10f, bearingDeg = 0f, accuracyM = 5f, timeMs = t0),
            nowMs = t0
        )
        assertFalse("Healthy GNSS must not report dropout risk", engine.isPotentiallyInDropout(nowMs = t0 + 500L))

        // Degraded accuracy fix starts dropout -> IMU sensor needed
        val degraded1 = makeLocation(offRouteStart.lat + 0.01, offRouteStart.lng + 0.01, speedMps = 10f, accuracyM = 55f, timeMs = t0 + 600L)
        engine.onLiveGnssFix(degraded1, nowMs = t0 + 600L)
        assertTrue("Degraded GNSS must report dropout risk for on-demand IMU registration", engine.isPotentiallyInDropout(nowMs = t0 + 700L))

        // First hold tick latches anchor -> MUST stay at offRouteStart (not jump 250m west onto route!)
        val holdTick = engine.tick(nowMs = t0 + 1_600L, activeRoutePoints = route)
        assertNotNull(holdTick)
        assertFalse("Off-route anchor (>65m) must not route-snap", holdTick!!.state.isRouteSnapped)
        assertEquals(offRouteStart.lat, holdTick.location.latitude, 1e-6)
        assertEquals(offRouteStart.lng, holdTick.location.longitude, 1e-6)

        // Brake to full stop via IMU linear acceleration during hold window
        for (i in 1..10) {
            engine.onLinearAccelerationSample(0.0, -3.5, 0.0, nowMs = t0 + 1_600L + i * 350L)
        }
        val stoppedTick = engine.tick(nowMs = t0 + 5_500L, activeRoutePoints = route)
        assertNotNull(stoppedTick)
        assertTrue(stoppedTick!!.state.isImuStopped)
        assertEquals("IMU Stopped", stoppedTick.state.speedSource)

        // Another degraded GPS fix arrives while still stopped -> snapshot must preserve IMU Stopped (no flicker to GPS Hold)
        val degraded2 = makeLocation(offRouteStart.lat + 0.02, offRouteStart.lng + 0.02, speedMps = 8f, accuracyM = 60f, timeMs = t0 + 5_800L)
        val snapshotDuringStop = engine.onLiveGnssFix(degraded2, nowMs = t0 + 5_800L)
        assertTrue("Degraded fix must preserve isImuStopped", snapshotDuringStop.isImuStopped)
        assertFalse("Degraded fix after 4s stop must not flip back to holding grace period", snapshotDuringStop.isHoldingGracePeriod)
        assertEquals("IMU Stopped", snapshotDuringStop.speedSource)
        assertEquals(0.0, snapshotDuringStop.speedMps, 1e-6)
    }
}
