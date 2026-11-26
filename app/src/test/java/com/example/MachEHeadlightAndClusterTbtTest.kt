package com.example

import android.graphics.Color
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import com.example.auto.CarClusterAndHeadlightSettingsScreen
import com.example.auto.ClusterGatingInput
import com.example.auto.ClusterGatingStateMachine
import com.example.auto.ClusterNavigationController
import com.example.overlays.MachEHeadlightController
import com.example.overlays.MachEVehicleDrawable
import com.example.service.DrivingEnvironmentMode
import com.example.state.ClusterTbtMode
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
        assertEquals(ClusterTbtMode.SMART_HYBRID_GATED, defaults.clusterTbtMode)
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

    // ── 4. Smart Hybrid Gating State Machine & Hysteresis ────────────────────────────────

    @Test
    fun highwayGatingTriggersAtThreeMilesOr120SecondsAndClearsAfterCompletion() {
        val sm = ClusterGatingStateMachine()
        val highwayExit = NavStepPreview(
            instruction = "Take exit 42A toward I-94 East",
            roadName = "I-94 E",
            distanceMeters = 6_000, // ~3.73 mi and at 31 m/s (~194s) -> outside 3.0 mi / 120s window
            remainingMeters = 25_000,
            remainingSeconds = 900,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "42A",
            isHighwayRoad = true
        )

        // 3.73 mi & 194s out -> OFF
        val farDecision = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = highwayExit,
                currentSpeedMps = 31.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
            )
        )
        assertFalse(farDecision.shouldBeActive)

        // 1.4 mi out (2,250 m <= 2,414.016 m default 1.5 mi) -> ON via highway distance trigger
        val triggerDecision = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = highwayExit.copy(distanceMeters = 2_250),
                currentSpeedMps = 15.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
            )
        )
        assertTrue(triggerDecision.shouldBeActive)
        assertEquals("highway_distance", triggerDecision.triggerReason)

        // Completed exit -> next highway step is 6 miles away (~311s at 31 m/s) -> OFF
        val nextLongStep = NavStepPreview(
            instruction = "Take exit 50 toward M-39",
            roadName = "M-39 S",
            distanceMeters = 9650,
            remainingMeters = 22_000,
            remainingSeconds = 780,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "50",
            isHighwayRoad = true
        )
        val afterTurnDecision = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = nextLongStep,
                currentSpeedMps = 31.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
            )
        )
        assertFalse(afterTurnDecision.shouldBeActive)

        // Time-based highway trigger: 5,200 m (~3.23 mi) at 45 m/s (~115.6s <= 120s) -> ON
        val smTime = ClusterGatingStateMachine()
        val timeDecision = smTime.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = highwayExit.copy(distanceMeters = 5_200),
                currentSpeedMps = 45.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
            )
        )
        assertTrue(timeDecision.shouldBeActive)
        assertEquals("highway_time_120s", timeDecision.triggerReason)
    }

    @Test
    fun surfaceStreetTriggersByTimeOrDistanceAndHoldsHysteresisLatch() {
        val sm = ClusterGatingStateMachine()
        val surfaceTurn = NavStepPreview(
            instruction = "Turn left onto Michigan Ave",
            roadName = "Michigan Ave",
            distanceMeters = 500, // 1,640 ft (> 750 ft)
            remainingMeters = 4500,
            remainingSeconds = 360,
            maneuverDirection = ManeuverDirection.LEFT,
            isHighwayRoad = false
        )

        // 500m at 15 m/s (~33.5 mph) -> 33.3s (> 25s) and > 750 ft -> OFF
        val farSurface = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = surfaceTurn,
                currentSpeedMps = 15.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY
            )
        )
        assertFalse(farSurface.shouldBeActive)

        // 500m at 22 m/s (~49 mph) -> 22.7s <= 25s -> ON (time trigger)
        val timeTriggered = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = surfaceTurn,
                currentSpeedMps = 22.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY
            )
        )
        assertTrue(timeTriggered.shouldBeActive)
        assertEquals("surface_time_25s", timeTriggered.triggerReason)

        // Driver slows down to 10 m/s (~22 mph) at 420m (now 42s and >750 ft):
        // Hysteresis latch MUST keep cluster active without flapping off!
        val slowedHysteresis = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = surfaceTurn.copy(distanceMeters = 420),
                currentSpeedMps = 10.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY
            )
        )
        assertTrue(slowedHysteresis.shouldBeActive)
        assertEquals("hysteresis_latched", slowedHysteresis.triggerReason)

        // Separate surface turn at slow speed (5 m/s = 11 mph) triggers by 750 ft (228.6 m) distance
        val sm2 = ClusterGatingStateMachine()
        val distTriggered = sm2.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = surfaceTurn.copy(distanceMeters = 220),
                currentSpeedMps = 5.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY
            )
        )
        assertTrue(distTriggered.shouldBeActive)
        assertEquals("surface_distance", distTriggered.triggerReason)
    }

    @Test
    fun alwaysOnModeStaysActiveAndClearsOnArrivalOrEndTrip() {
        val sm = ClusterGatingStateMachine()
        val farStep = NavStepPreview(
            instruction = "Continue on US-12",
            roadName = "US-12",
            distanceMeters = 12_000,
            remainingMeters = 12_000,
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.STRAIGHT,
            isHighwayRoad = true
        )

        val activeDecision = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.ALWAYS_ON,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = farStep,
                currentSpeedMps = 25.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
            )
        )
        assertTrue(activeDecision.shouldBeActive)
        assertEquals("always_on", activeDecision.triggerReason)

        // Arrival -> OFF
        val arrivedDecision = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.ALWAYS_ON,
                hasActiveDestination = true,
                isTripCompleted = true,
                step = farStep,
                currentSpeedMps = 0.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY
            )
        )
        assertFalse(arrivedDecision.shouldBeActive)

        // No destination (END TRIP) -> OFF
        val endedDecision = sm.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.ALWAYS_ON,
                hasActiveDestination = false,
                isTripCompleted = false,
                step = null,
                currentSpeedMps = 0.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY
            )
        )
        assertFalse(endedDecision.shouldBeActive)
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
}
