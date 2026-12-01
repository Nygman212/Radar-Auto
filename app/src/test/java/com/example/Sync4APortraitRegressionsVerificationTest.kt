package com.example

import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.car.app.CarContext
import androidx.car.app.navigation.model.Trip
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoViewportClass
import com.example.auto.AutoViewportMetrics
import com.example.auto.CascadingTurnHudStage
import com.example.auto.CascadingTurnPreviewEvaluator
import com.example.auto.ClusterGatingInput
import com.example.auto.ClusterGatingStateMachine
import com.example.auto.ClusterNavigationController
import com.example.auto.TopLeftCascadingTurnStackView
import com.example.overlays.WzSabreMarkerDrawables
import com.example.service.DrivingEnvironmentMode
import com.example.service.LocationDrivingModeClassifier
import com.example.service.ResolvedRoadLimit
import com.example.service.SpeedLimitProvider
import com.example.service.TbtStepWatchdog
import com.example.service.TbtWatchdogAction
import com.example.state.ClusterTbtMode
import com.example.state.ClusterTelemetryMode
import com.example.state.DriverMode
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarHudSettings
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sun.misc.Unsafe

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Sync4APortraitRegressionsVerificationTest {

    private lateinit var appContext: Context

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        WzSabreMarkerDrawables.clearCache()
    }

    private fun allocateCarContext(): CarContext {
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null) as Unsafe
        return unsafe.allocateInstance(CarContext::class.java) as CarContext
    }

    @Test
    fun regression1_sync4aTopRowGapAndTopLeftVerticalStackWith6dpSpacing() {
        // SYNC 4A Portrait: 1200x1920 @ 240 dpi (density = 1.5f)
        val sync4aVisible = Rect(0, 64, 1200, 1920)
        val sync4aStable = Rect(0, 64, 1200, 1720)
        val sync4aMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            surfaceDpi = 240,
            visibleArea = sync4aVisible,
            stableArea = sync4aStable
        )
        assertEquals(AutoViewportClass.PORTRAIT, sync4aMetrics.viewportClass)
        assertFalse(sync4aMetrics.isCompactLowDpi)

        // Verify top-row separation: at least 16dp-24dp (20dp * 1.5 = 30px) clear map gap
        val minGapPx = (16f * sync4aMetrics.surfaceDensity).toInt()
        assertTrue(
            "Top row inter-card gap (${sync4aMetrics.topRowInterCardGapPx}px) must be >= 16dp ($minGapPx px)",
            sync4aMetrics.topRowInterCardGapPx >= minGapPx
        )
        val actualRemainingGapPx = sync4aMetrics.topMergedBarMaxWidthPx -
            sync4aMetrics.topLeftTurnColumnMaxWidthPx -
            sync4aMetrics.topRightSessionCardMaxWidthPx
        assertTrue(
            "Actual remaining clear map gap ($actualRemainingGapPx px) between Turn Card and SESSION card must be >= 16dp",
            actualRemainingGapPx >= minGapPx
        )

        // Verify SYNC 3 (800x480 @ 160 dpi) compact clearances remain intact
        val sync3Metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = Rect(64, 0, 800, 420)
        )
        assertTrue(sync3Metrics.isCompactLowDpi)
        assertEquals(8, sync3Metrics.topRowInterCardGapPx)

        // Verify TopLeftCascadingTurnStackView anchors Turn Card + NEXT/THEN pill + Hazard Banner
        // in a single vertical Column with 6.dp vertical spacing and matching column width constraint
        val stack = TopLeftCascadingTurnStackView(appContext)
        stack.setCompactLowDpiMode(false)
        stack.applyViewportConstraints(sync4aMetrics, measuredBottomControlsHeightPx = 72)
        assertEquals(sync4aMetrics.topLeftTurnColumnMaxWidthPx, stack.maxConstrainedWidthPx)
        assertEquals(4, stack.childCount)
        assertEquals(6f, TopLeftCascadingTurnStackView.STACK_GAP_STANDARD_DP, 0.001f)
        assertEquals(4f, TopLeftCascadingTurnStackView.STACK_GAP_COMPACT_DP, 0.001f)

        val primaryStep = NavStepPreview(
            instruction = "Take exit 14 toward Saw Mill River Pkwy",
            roadName = "Saw Mill River Pkwy",
            distanceMeters = 320,
            remainingMeters = 8_500,
            remainingSeconds = 420,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            isHighwayRoad = true,
            nextStep = NextNavStepPreview(
                instruction = "Merge onto NY-9A S",
                roadName = "NY-9A S",
                distanceMeters = 140,
                maneuverDirection = ManeuverDirection.MERGE,
                isHighwayRoad = true
            )
        )
        val decision = CascadingTurnPreviewEvaluator.evaluate(
            step = primaryStep,
            hasActiveRoute = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.STANDARD,
            settings = RadarHudSettings(),
            highwayPrimaryGateMiles = 1.5f,
            cityPrimaryGateFeet = 750,
            activeRoutePlan = null,
            activeRouteStepIndex = 0
        )
        assertEquals(CascadingTurnHudStage.STAGE_2_PRIMARY_WITH_THEN, decision.stage)
        stack.applyCascadingDecision(
            decision = decision,
            step = primaryStep,
            isNight = true
        )
        stack.hazardAlertView.updateBanner(
            banner = ThreatBanner(
                id = "waze_police_1",
                title = "POLICE AHEAD • 0.4 MI",
                subtitle = "Henry Hudson Pkwy S • 5 thumbs",
                isRadar = false,
                isCritical = true,
                isSabreAlert = true,
                sabreAlertType = SabreAlertType.POLICE
            ),
            isNight = true,
            mutedRemainingSeconds = 0,
            driverMode = DriverMode.STANDARD
        )
        stack.setHazardAlertVisible(true)

        assertEquals(View.VISIBLE, stack.visibility)
        assertEquals(View.VISIBLE, stack.primaryTurnView.visibility)
        assertEquals(View.VISIBLE, stack.secondaryPillView.visibility)
        assertEquals(View.VISIBLE, stack.hazardAlertView.visibility)

        val secondaryLp = stack.secondaryPillView.layoutParams as android.widget.LinearLayout.LayoutParams
        val hazardLp = stack.hazardAlertView.layoutParams as android.widget.LinearLayout.LayoutParams
        val expectedGapPx = Math.round(6f * appContext.resources.displayMetrics.density)
        assertEquals(expectedGapPx, secondaryLp.topMargin)
        assertEquals(expectedGapPx, hazardLp.topMargin)
    }

    @Test
    fun regression2_enlargedHazardMarkersHave36To44DpVisualDiameter() {
        assertEquals(44f, WzSabreMarkerDrawables.DEFAULT_MARKER_SIZE_DP, 0.01f)
        assertEquals(42f, WzSabreMarkerDrawables.INLINE_HAZARD_MARKER_SIZE_DP, 0.01f)
        assertEquals(36f, WzSabreMarkerDrawables.OFF_CORRIDOR_MARKER_SIZE_DP, 0.01f)
        assertEquals(2.5f, WzSabreMarkerDrawables.HAZARD_BADGE_BORDER_DP, 0.01f)

        assertEquals(
            44f,
            WzSabreMarkerDrawables.recommendedSizeDpFor(SabreAlertType.POLICE, offCorridor = false),
            0.01f
        )
        assertEquals(
            44f,
            WzSabreMarkerDrawables.recommendedSizeDpFor(SabreAlertType.HAZARD, offCorridor = false),
            0.01f
        )
        assertEquals(
            36f,
            WzSabreMarkerDrawables.recommendedSizeDpFor(SabreAlertType.HAZARD, offCorridor = true),
            0.01f
        )
        assertEquals(
            22f,
            WzSabreMarkerDrawables.recommendedSizeDpFor(SabreAlertType.POLICE, offCorridor = false, hazardIconScale = 1.0f),
            0.01f
        )
        assertEquals(
            88f,
            WzSabreMarkerDrawables.recommendedSizeDpFor(SabreAlertType.POLICE, offCorridor = false, hazardIconScale = 4.0f),
            0.01f
        )

        val policeBmp = WzSabreMarkerDrawables.createBitmap(
            kind = WzSabreMarkerDrawables.MarkerVisualKind.POLICE_SIREN,
            sizePx = 88,
            dimmed = false
        )
        val hazardBmp = WzSabreMarkerDrawables.createBitmap(
            kind = WzSabreMarkerDrawables.MarkerVisualKind.WARNING_TRIANGLE,
            sizePx = 84,
            dimmed = false
        )
        assertEquals(88, policeBmp.width)
        assertEquals(84, hazardBmp.width)
    }

    @Test
    fun regression3_clusterManeuverClearsOnPassedRecedingAndOutside3MileGateWhileSync3StaysContinuous() {
        // 1) Receding maneuver pass unlatches frozen turn (e.g. 235 ft NY-9A S / 225 ft Saw Mill River Pkwy)
        val gating = ClusterGatingStateMachine()
        val sawMillStep = NavStepPreview(
            instruction = "Take ramp onto Saw Mill River Pkwy",
            roadName = "Saw Mill River Parkw",
            distanceMeters = 70, // ~230 ft
            remainingMeters = 12_000,
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            isHighwayRoad = true
        )
        val approached = gating.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = sawMillStep,
                currentSpeedMps = 22.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
                highwayTriggerMeters = ClusterGatingStateMachine.HIGHWAY_TRIGGER_METERS
            )
        )
        assertTrue(approached.shouldBeActive)

        // Vehicle passes the ramp apex and distance recedes from 70m (~230 ft) to 95m (~312 ft)
        val receded = gating.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = sawMillStep.copy(distanceMeters = 95),
                currentSpeedMps = 22.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
                highwayTriggerMeters = ClusterGatingStateMachine.HIGHWAY_TRIGGER_METERS
            )
        )
        assertFalse(
            "Receding passed maneuver must immediately unlatch and clear cluster TBT",
            receded.shouldBeActive
        )
        assertEquals("maneuver_passed_receding", receded.triggerReason)

        // 2) TbtStepWatchdog forces step advance when receding from <= 95m (~310 ft) by >= 15.24m (+50 ft)
        val watchdog = TbtStepWatchdog()
        val actionApproach = watchdog.evaluateStep(
            stepIndex = 0,
            totalSteps = 2,
            distanceToManeuverMeters = 68.0, // ~223 ft
            distanceToNextManeuverMeters = 2_250.0,
            speedMph = 52.0,
            vehicleBearingDeg = 185.0,
            nextLegBearingDeg = 188.0,
            currentLegBearingDeg = 180.0,
            nowMs = 1_000L
        )
        assertEquals(TbtWatchdogAction.None, actionApproach)

        val actionReceded = watchdog.evaluateStep(
            stepIndex = 0,
            totalSteps = 2,
            distanceToManeuverMeters = 90.0, // Receded by +22m (> 15.24m)
            distanceToNextManeuverMeters = 2_140.0, // Getting closer to next step
            speedMph = 52.0,
            vehicleBearingDeg = 185.0,
            nextLegBearingDeg = 188.0,
            currentLegBearingDeg = 180.0,
            nowMs = 2_000L
        )
        assertTrue(
            "Watchdog must force-advance past completed receding maneuver",
            actionReceded is TbtWatchdogAction.ForceAdvanceNextStep
        )

        // 3) ClusterNavigationController completely clears and hides SYNC 4A cluster when next step is outside 3.0 mi gate
        val emittedTrips = mutableListOf<Trip>()
        val controller = ClusterNavigationController(
            carContext = allocateCarContext(),
            tripSinkOverride = { emittedTrips.add(it) },
            onStopNavigationFromCar = {}
        )
        val dest = RouteDestination("hudson_dest", "Midtown", "NY-9A S", 40.76, -73.99)
        val machEProfile = VehicleProfile(
            id = VehicleProfile.PRESET_MACH_E_ID,
            displayName = "2024 Mustang Mach-E",
            avatarModel = VehicleAvatarModel.MACH_E,
            carMake = "Ford",
            carModel = "Mustang Mach-E",
            carYear = 2024
        )

        // Step 1 inside gate -> active cluster maneuver
        controller.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = sawMillStep,
            currentRoadName = "Saw Mill River Pkwy",
            currentSpeedMps = 24.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            isHandedOffToExternalNav = false,
            highwayAdvanceMiles = 3.0f,
            telemetryMode = ClusterTelemetryMode.AUTO,
            activeVehicleProfile = machEProfile
        )
        assertTrue(controller.isClusterNavigationActive)
        assertEquals(1, emittedTrips.last().steps.size)

        // Step 2 is 4.2 miles away (6,760m > 3.0 mi and 281s > 120s) -> completely clear & hide cluster card
        val farNextStep = NavStepPreview(
            instruction = "Take exit toward W 79th St",
            roadName = "W 79th St",
            distanceMeters = 6_760,
            remainingMeters = 8_000,
            remainingSeconds = 350,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            isHighwayRoad = true
        )
        controller.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = farNextStep,
            currentRoadName = "Henry Hudson Pkwy",
            currentSpeedMps = 24.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            isHandedOffToExternalNav = false,
            highwayAdvanceMiles = 3.0f,
            telemetryMode = ClusterTelemetryMode.AUTO,
            activeVehicleProfile = machEProfile
        )
        assertEquals(0, emittedTrips.last().steps.size)
        assertTrue(
            "SYNC 4A cluster session must stay open without calling navigationEnded() after emitting 0-step clear Trip",
            controller.isClusterNavigationActive
        )
        assertTrue(controller.centerHudNavigationState.value.isActive)
        assertTrue(controller.gatedManeuverClearCount >= 1)

        // 4) SYNC 3 (Ford Flex) preserves Continuous Full-Trip mode even outside 3.0 mi gate
        val flexProfile = VehicleProfile(
            id = VehicleProfile.PRESET_FORD_FLEX_ID,
            displayName = "2018 Ford Flex",
            avatarModel = VehicleAvatarModel.FLEX,
            carMake = "Ford",
            carModel = "Flex",
            carYear = 2018
        )
        val flexPlan = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(40.85, -73.94), LatLngPoint(40.76, -73.99)),
            steps = listOf(
                OpenRouteStep(
                    instruction = "Continue on NY-9A S",
                    roadName = "NY-9A S",
                    distanceMeters = 200,
                    durationSeconds = 10,
                    maneuverLat = 40.8500,
                    maneuverLng = -73.9400,
                    maneuverDirection = ManeuverDirection.STRAIGHT
                ),
                OpenRouteStep(
                    instruction = "Take exit toward W 79th St",
                    roadName = "W 79th St",
                    distanceMeters = 6_760,
                    durationSeconds = 260,
                    maneuverLat = 40.7850,
                    maneuverLng = -73.9800,
                    maneuverDirection = ManeuverDirection.RAMP_RIGHT
                )
            ),
            totalDistanceMeters = 8_000,
            totalDurationSeconds = 350
        )
        controller.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = farNextStep,
            currentRoadName = "Henry Hudson Pkwy",
            currentSpeedMps = 24.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            isHandedOffToExternalNav = false,
            highwayAdvanceMiles = 3.0f,
            telemetryMode = ClusterTelemetryMode.AUTO,
            activeVehicleProfile = flexProfile,
            activeRoutePlan = flexPlan
        )
        assertTrue(controller.isClusterNavigationActive)
        assertTrue(emittedTrips.last().steps.isNotEmpty())
    }

    @Test
    fun regression4_corridorTransitionsToHighwayAt55MphAndGuardsAgainstParallel25MphLocalSnap() {
        // 1) STANDARD mode: sustained >= 55 mph for 3s transitions to HIGHWAY even if reverse-geocode
        //    momentarily reported a parallel 25 mph LocalStreet ("Riverside Dr")
        val classifier = LocationDrivingModeClassifier(initialMode = DrivingEnvironmentMode.CITY)
        val m0 = classifier.evaluate(
            roadName = "Riverside Dr",
            roadUseTags = listOf("LocalStreet"),
            speedLimitMph = 25,
            speedMph = 58.0,
            nowMs = 1_000L,
            driverMode = DriverMode.STANDARD
        )
        assertEquals(DrivingEnvironmentMode.CITY, m0.mode) // t=0s starts dwell timer

        val m1 = classifier.evaluate(
            roadName = "Riverside Dr",
            roadUseTags = listOf("LocalStreet"),
            speedLimitMph = 25,
            speedMph = 59.0,
            nowMs = 4_200L, // 3.2s >= 3.0s highway dwell
            driverMode = DriverMode.STANDARD
        )
        assertEquals(
            "Sustained >= 55 mph for 3s must transition corridor to HIGHWAY despite parallel LocalStreet snap",
            DrivingEnvironmentMode.HIGHWAY,
            m1.mode
        )

        // Dropping <= 38 mph for 5s transitions back to CITY
        classifier.evaluate(
            roadName = "W 96th St",
            roadUseTags = listOf("LocalStreet"),
            speedLimitMph = 30,
            speedMph = 32.0,
            nowMs = 10_000L,
            driverMode = DriverMode.STANDARD
        )
        val mCity = classifier.evaluate(
            roadName = "W 96th St",
            roadUseTags = listOf("LocalStreet"),
            speedLimitMph = 30,
            speedMph = 30.0,
            nowMs = 15_500L,
            driverMode = DriverMode.STANDARD
        )
        assertEquals(DrivingEnvironmentMode.CITY, mCity.mode)

        // 2) Parallel-road speed limit snapping guard: above 45 mph on a highway, hold last confirmed
        //    highway speed limit (50 mph on Henry Hudson Pkwy / NY-9A) when reverse geocoding snaps to
        //    Riverside Dr (25 mph LocalStreet)
        val provider = SpeedLimitProvider()
        val confirmedHwy = provider.applyHighwayParallelRoadGuard(
            candidate = ResolvedRoadLimit(
                limitMph = 50,
                roadName = "Henry Hudson Pkwy",
                source = "TOMTOM_SPEED_LIMIT",
                roadUseTags = listOf("LimitedAccess"),
                city = "New York",
                state = "NY"
            ),
            currentSpeedMph = 55.0
        )
        assertEquals(Integer.valueOf(50), confirmedHwy.limitMph)

        val guarded = provider.applyHighwayParallelRoadGuard(
            candidate = ResolvedRoadLimit(
                limitMph = 25,
                roadName = "Riverside Dr",
                source = "TOMTOM_SPEED_LIMIT",
                roadUseTags = listOf("LocalStreet"),
                city = "New York",
                state = "NY"
            ),
            currentSpeedMph = 57.0
        )
        assertEquals(
            "Parallel 25 mph local street snap at 57 mph must hold last confirmed 50 mph highway limit",
            Integer.valueOf(50),
            guarded.limitMph
        )
        assertEquals("Henry Hudson Pkwy", guarded.roadName)
        assertEquals("HELD_HIGHWAY_GUARD", guarded.source)

        // Multi-candidate TomTom Reverse Geocode parser prefers highway candidate over parallel local street at > 45 mph
        val multiCandidateJson = """
            {
              "addresses": [
                {
                  "address": {
                    "streetName": "Riverside Dr",
                    "speedLimit": "25 MPH",
                    "municipality": "New York",
                    "countrySubdivision": "NY",
                    "roadUse": ["LocalStreet"]
                  }
                },
                {
                  "address": {
                    "streetName": "Henry Hudson Pkwy",
                    "routeNumbers": ["NY-9A"],
                    "speedLimit": "50 MPH",
                    "municipality": "New York",
                    "countrySubdivision": "NY",
                    "roadUse": ["LimitedAccess"]
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = provider.parseTomTomReverseGeocodeJson(
            rawJson = multiCandidateJson,
            currentSpeedMph = 56.0,
            isHighwayContext = true
        )
        assertEquals(Integer.valueOf(50), parsed.limitMph)
        assertEquals("NY-9A • Henry Hudson Pkwy", parsed.roadName)
    }
}
