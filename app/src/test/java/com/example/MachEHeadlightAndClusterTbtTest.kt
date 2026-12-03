package com.example

import android.graphics.Color
import androidx.car.app.CarContext
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Trip
import com.example.auto.CarClusterAndHeadlightSettingsScreen
import com.example.auto.ClusterNavigationController
import com.example.overlays.MachEHeadlightController
import com.example.overlays.MachEVehicleDrawable
import com.example.service.ClusterPacketMirrorBus
import com.example.service.DrivingEnvironmentMode
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.MachEHeadlightMode
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarHudSettings
import com.example.state.RouteDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MachEHeadlightAndClusterTbtTest {

    // ── 1. Settings Defaults ──────────────────────────────────────────────────────────────

    @Test
    fun settingsDefaultsMatchSpecification() {
        val defaults = RadarHudSettings()
        assertEquals(MachEHeadlightMode.SUNRISE_SUNSET, defaults.machEHeadlightMode)
        assertEquals(60, defaults.headlightSolarOffsetMinutes)
        assertEquals(3.0f, defaults.highwayPreGateLookaheadMiles, 0.001f)
        assertEquals(0.5f, defaults.cityPreGateLookaheadMiles, 0.001f)
        assertEquals(0.5f, defaults.highwayCompoundTurnGapMiles, 0.001f)
        assertEquals(0.15f, defaults.cityCompoundTurnGapMiles, 0.001f)
    }

    @Test
    fun carSettingsOffsetPresetCyclesWithinBounds() {
        assertEquals(15, CarClusterAndHeadlightSettingsScreen.nextOffsetPreset(0))
        assertEquals(75, CarClusterAndHeadlightSettingsScreen.nextOffsetPreset(60))
        assertEquals(100, CarClusterAndHeadlightSettingsScreen.nextOffsetPreset(90))
        assertEquals(0, CarClusterAndHeadlightSettingsScreen.nextOffsetPreset(100))
    }

    // ── 2. Mach-E Headlight Solar Window & Auto Dark Mode Logic ──────────────────────────

    @Test
    fun solarWindowComputesRealisticSunriseAndSunsetAndAppliesOffset() {
        // Dearborn, MI on summer equinox-ish date (June 21, EDT = UTC-4)
        val lat = 42.3223
        val lng = -83.1763
        val zone = ZoneId.of("America/Detroit")
        val date = LocalDate.of(2026, 6, 21)

        val window = MachEHeadlightController.computeSolarWindow(lat, lng, date, zone)
        assertFalse(window.isPolarDay)
        assertFalse(window.isPolarNight)
        val sunrise = window.sunrise!!
        val sunset = window.sunset!!

        // Detroit summer sunrise ~5:55 AM, sunset ~9:14 PM
        assertTrue("Sunrise hour expected ~5-6 AM, got $sunrise", sunrise.hour in 5..6)
        assertTrue("Sunset hour expected ~20-21, got $sunset", sunset.hour in 20..21)

        val offsetMin = 60

        // 30 minutes after sunrise -> still inside sunrise+60m nighttime buffer -> Headlights ON
        assertTrue(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = offsetMin,
                latitude = lat,
                longitude = lng,
                carIsDarkMode = false,
                now = sunrise.plusMinutes(30)
            )
        )

        // Exact boundary sunrise + 60m -> Daytime window begins -> Headlights OFF
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = offsetMin,
                latitude = lat,
                longitude = lng,
                carIsDarkMode = true, // Ignored in Sunrise/Sunset mode
                now = sunrise.plusMinutes(60)
            )
        )

        // High noon -> Daytime -> Headlights OFF
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = offsetMin,
                latitude = lat,
                longitude = lng,
                carIsDarkMode = true,
                now = ZonedDateTime.of(2026, 6, 21, 13, 0, 0, 0, zone)
            )
        )

        // 59 minutes before sunset -> inside sunset-60m nighttime buffer -> Headlights ON
        assertTrue(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = offsetMin,
                latitude = lat,
                longitude = lng,
                carIsDarkMode = false,
                now = sunset.minusMinutes(59)
            )
        )

        // 61 minutes before sunset -> still Daytime -> Headlights OFF
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = offsetMin,
                latitude = lat,
                longitude = lng,
                carIsDarkMode = false,
                now = sunset.minusMinutes(61)
            )
        )
    }

    @Test
    fun autoCarDarkModeFollowsCarContextDarkModeDirectly() {
        val zone = ZoneId.of("America/Detroit")
        val noon = ZonedDateTime.of(2026, 6, 21, 12, 0, 0, 0, zone)

        assertTrue(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.AUTO_CAR_DARK_MODE,
                offsetMinutes = 60,
                latitude = 42.3223,
                longitude = -83.1763,
                carIsDarkMode = true,
                now = noon
            )
        )
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.AUTO_CAR_DARK_MODE,
                offsetMinutes = 60,
                latitude = 42.3223,
                longitude = -83.1763,
                carIsDarkMode = false,
                now = noon.withHour(23)
            )
        )
    }

    // ── 3. Mach-E Vehicle Drawable Daytime vs Nighttime Rendering ────────────────────────

    @Test
    fun machEVehicleDrawableRendersHeadlightBeamsOnlyInNighttimeState() {
        MachEVehicleDrawable.clearCache()
        val size = 200
        val nightBmp = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = true)
        val dayBmp = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = false)

        // Sample ahead of the front nose where the left headlight beam cone projects (x ~ 0.28w, y ~ 0.08h)
        val sampleX = (size * 0.28f).toInt()
        val sampleY = (size * 0.08f).toInt()

        val nightAlpha = Color.alpha(nightBmp.getPixel(sampleX, sampleY))
        val dayAlpha = Color.alpha(dayBmp.getPixel(sampleX, sampleY))

        assertTrue("Nighttime icon must render visible forward headlight beam (alpha=$nightAlpha)", nightAlpha > 30)
        assertEquals("Daytime icon must have zero headlight beam ahead of nose", 0, dayAlpha)

        // Verify dark-blue hood body and subtle nose DRLs are still rendered in daytime icon
        val hoodPixel = dayBmp.getPixel((size * 0.50f).toInt(), (size * 0.28f).toInt())
        assertTrue("Daytime Mach-E hood must remain opaque blue", Color.alpha(hoodPixel) > 200 && Color.blue(hoodPixel) > Color.red(hoodPixel))

        // Both states cache independently
        assertEquals(2, MachEVehicleDrawable.cachedEntryCount())
    }

    // ── 4. Continuous Full-Trip Cluster Projection Across Highway & Surface Legs ─────────

    @Test
    fun continuousFullTripProjectsHighwayManeuversAcrossAllDistancesAt1Hz() {
        val emittedTrips = mutableListOf<Trip>()
        val controller = ClusterNavigationController(
            carContext = allocateCarContext(),
            tripSinkOverride = { emittedTrips.add(it) },
            onStopNavigationFromCar = {}
        )
        val dest = RouteDestination(
            placeId = "ford-whq-hwy",
            name = "Ford World Headquarters",
            address = "1 American Rd, Dearborn, MI",
            lat = 42.3174,
            lng = -83.2104
        )
        val highwayExit = NavStepPreview(
            instruction = "Take exit 42A toward I-94 East",
            roadName = "I-94 E",
            distanceMeters = 6_000, // ~3.73 mi out -> Continuous Full-Trip still projects live Step
            remainingMeters = 25_000,
            remainingSeconds = 900,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "42A",
            isHighwayRoad = true
        )

        // Far highway leg (3.73 mi out) -> immediately active with full maneuver step + travel estimate
        controller.syncState(
            destination = dest,
            step = highwayExit,
            currentRoadName = "I-94 E",
            currentSpeedMps = 31.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 1_000L
        )
        assertTrue(controller.isClusterNavigationActive)
        assertEquals(1, emittedTrips.size)
        assertEquals(1, emittedTrips.last().steps.size)
        assertEquals(
            com.example.service.ClusterPacketMirrorGateState.FULL_TRIP,
            ClusterPacketMirrorBus.latestPacket.value.gateState
        )

        // Closer highway approach (1.4 mi out) at t=2s -> 1 Hz updateTrip() with updated distance
        controller.syncState(
            destination = dest,
            step = highwayExit.copy(distanceMeters = 2_250),
            currentRoadName = "I-94 E",
            currentSpeedMps = 30.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 2_000L
        )
        assertTrue(controller.isClusterNavigationActive)
        assertEquals(2, emittedTrips.size)
        assertEquals(1, emittedTrips.last().steps.size)

        // Next long highway leg (6 miles away) -> keeps session open and projects new maneuver continuously
        val nextLongStep = NavStepPreview(
            instruction = "Take exit 50 toward M-39",
            roadName = "M-39 S",
            distanceMeters = 9_650,
            remainingMeters = 22_000,
            remainingSeconds = 780,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "50",
            isHighwayRoad = true
        )
        controller.syncState(
            destination = dest,
            step = nextLongStep,
            currentRoadName = "M-39 S",
            currentSpeedMps = 31.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 3_000L
        )
        assertTrue(controller.isClusterNavigationActive)
        assertEquals(3, emittedTrips.size)
        assertEquals(1, emittedTrips.last().steps.size)
        controller.release()
    }

    @Test
    fun continuousFullTripProjectsSurfaceStreetsAndHoldsDuringBriefReroute() {
        val emittedTrips = mutableListOf<Trip>()
        val controller = ClusterNavigationController(
            carContext = allocateCarContext(),
            tripSinkOverride = { emittedTrips.add(it) },
            onStopNavigationFromCar = {}
        )
        val dest = RouteDestination("dearborn_downtown", "Dearborn", "Michigan Ave", 42.308, -83.245)
        val surfaceTurn = NavStepPreview(
            instruction = "Turn left onto Michigan Ave",
            roadName = "Michigan Ave",
            distanceMeters = 500, // 1,640 ft
            remainingMeters = 4_500,
            remainingSeconds = 360,
            maneuverDirection = ManeuverDirection.LEFT,
            isHighwayRoad = false
        )

        // Surface street turn at 500m -> active immediately in Continuous Full-Trip mode
        controller.syncState(
            destination = dest,
            step = surfaceTurn,
            currentRoadName = "Telegraph Rd",
            currentSpeedMps = 15.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            isTripCompleted = false,
            nowEpochMs = 10_000L
        )
        assertTrue(controller.isClusterNavigationActive)
        assertEquals(1, emittedTrips.last().steps.size)

        // Brief reroute (< 3.0s) -> holds last valid Step without dropping session or zeroing estimate
        controller.syncState(
            destination = dest,
            step = surfaceTurn.copy(distanceMeters = 0, remainingMeters = 0, remainingSeconds = 0, isRecalculating = true),
            currentRoadName = "Telegraph Rd",
            currentSpeedMps = 10.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            isTripCompleted = false,
            nowEpochMs = 11_500L
        )
        assertTrue(controller.isClusterNavigationActive)
        assertFalse(emittedTrips.last().isLoading)
        assertEquals(1, emittedTrips.last().steps.size)

        // Extended reroute (>= 3.0s) -> emits loading Trip while keeping navigationStarted() open
        controller.syncState(
            destination = dest,
            step = surfaceTurn.copy(distanceMeters = 0, remainingMeters = 0, remainingSeconds = 0, isRecalculating = true),
            currentRoadName = "Telegraph Rd",
            currentSpeedMps = 10.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            isTripCompleted = false,
            nowEpochMs = 14_500L
        )
        assertTrue(controller.isClusterNavigationActive)
        assertTrue(emittedTrips.last().isLoading)
        controller.release()
    }

    @Test
    fun continuousFullTripStaysActiveAndClearsStrictlyOnArrivalOrEndTrip() {
        val emittedTrips = mutableListOf<Trip>()
        val controller = ClusterNavigationController(
            carContext = allocateCarContext(),
            tripSinkOverride = { emittedTrips.add(it) },
            onStopNavigationFromCar = {}
        )
        val dest = RouteDestination("us12_dest", "Saline", "US-12 W", 42.166, -83.78)
        val farStep = NavStepPreview(
            instruction = "Continue on US-12",
            roadName = "US-12",
            distanceMeters = 12_000,
            remainingMeters = 12_000,
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.STRAIGHT,
            isHighwayRoad = true
        )

        controller.syncState(
            destination = dest,
            step = farStep,
            currentRoadName = "US-12",
            currentSpeedMps = 25.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 1_000L
        )
        assertTrue(controller.isClusterNavigationActive)
        assertTrue(controller.centerHudNavigationState.value.isActive)
        assertEquals(1, emittedTrips.last().steps.size)

        // Arrival -> ends cluster session
        controller.syncState(
            destination = dest,
            step = farStep,
            currentRoadName = "US-12",
            currentSpeedMps = 0.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            isTripCompleted = true,
            nowEpochMs = 2_000L
        )
        assertFalse(controller.isClusterNavigationActive)
        assertFalse(controller.centerHudNavigationState.value.isActive)

        // Restart route then explicit END TRIP (destination = null) -> ends cluster session
        controller.syncState(
            destination = dest,
            step = farStep,
            currentRoadName = "US-12",
            currentSpeedMps = 25.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 3_000L
        )
        assertTrue(controller.isClusterNavigationActive)

        controller.syncState(
            destination = null,
            step = null,
            currentRoadName = null,
            currentSpeedMps = 0.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            isTripCompleted = false,
            nowEpochMs = 4_000L
        )
        assertFalse(controller.isClusterNavigationActive)
        assertFalse(controller.centerHudNavigationState.value.isActive)
        controller.release()
    }

    // ── 5. Native Android Auto Trip & Maneuver Mapping ───────────────────────────────────

    @Test
    fun buildNativeTripMapsAllManeuversAndFormatsExitAndDistances() {
        val destination = RouteDestination(
            placeId = "ford-whq-test",
            name = "Ford World Headquarters",
            address = "1 American Rd, Dearborn, MI",
            lat = 42.3174,
            lng = -83.2104
        )

        // Verify every ManeuverDirection builds a valid native Car App Library Trip without throwing
        for (dir in ManeuverDirection.entries) {
            val step = NavStepPreview(
                instruction = "${dir.shortLabel} onto Oakwood Blvd",
                roadName = "Oakwood Blvd",
                distanceMeters = if (dir == ManeuverDirection.RAMP_RIGHT) 1609 else 150,
                remainingMeters = 8046,
                remainingSeconds = 480,
                maneuverDirection = dir,
                exitNumber = if (dir == ManeuverDirection.RAMP_RIGHT || dir == ManeuverDirection.ROUNDABOUT) "2" else null,
                isHighwayRoad = dir == ManeuverDirection.RAMP_RIGHT
            )
            val trip = ClusterNavigationController.buildNativeTrip(
                destination = destination,
                step = step,
                currentRoadName = "I-94 W",
                currentSpeedMps = 26.8,
                nowEpochMs = 1_750_000_000_000L,
                timeZone = TimeZone.getTimeZone("America/Detroit")
            )
            assertEquals(1, trip.destinations.size)
            assertEquals(1, trip.steps.size)
            assertEquals("Ford World Headquarters", trip.destinations.first().name?.toString())
            assertEquals("I-94 W", trip.currentRoad?.toString())
            assertNotNull(trip.steps.first().maneuver)
        }

        // Verify specific Maneuver type mappings and Distance units
        assertEquals(Maneuver.TYPE_TURN_NORMAL_LEFT, ClusterNavigationController.mapManeuverType(ManeuverDirection.LEFT))
        assertEquals(Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT, ClusterNavigationController.mapManeuverType(ManeuverDirection.RAMP_RIGHT, "42A"))
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, ClusterNavigationController.mapManeuverType(ManeuverDirection.ROUNDABOUT, "2"))
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_CCW, ClusterNavigationController.mapManeuverType(ManeuverDirection.ROUNDABOUT, null))

        assertEquals(Distance.UNIT_FEET, ClusterNavigationController.buildCarDistance(180).displayUnit)
        assertEquals(Distance.UNIT_MILES_P1, ClusterNavigationController.buildCarDistance(2414).displayUnit)
    }

    @Suppress("UNCHECKED_CAST")
    private fun allocateCarContext(): CarContext {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocMethod.invoke(unsafe, CarContext::class.java) as CarContext
    }
}

