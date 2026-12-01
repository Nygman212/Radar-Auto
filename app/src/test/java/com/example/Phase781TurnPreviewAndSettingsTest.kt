package com.example

import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.activity.ComponentActivity
import androidx.car.app.navigation.model.Trip
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoViewportMetrics
import com.example.auto.CascadingTurnHudStage
import com.example.auto.CascadingTurnPreviewEvaluator
import com.example.auto.ClusterNavigationController
import com.example.auto.RadarNavScreen
import com.example.auto.SecondaryTurnPillMode
import com.example.auto.TopLeftCascadingTurnStackView
import com.example.phone.AboutScreen
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.DrivingEnvironmentMode
import com.example.state.ActiveNavigationState
import com.example.state.ActiveThreatUiState
import com.example.state.AppThemeMode
import com.example.state.ClusterTbtMode
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.FilterMode
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RouteDestination
import com.example.state.SettingsStore
import com.example.state.UnidenConnectionState
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w900dp-h960dp-xhdpi")
class Phase781TurnPreviewAndSettingsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var appContext: Context
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: RadarHudViewModel

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        val dataStoreDir = File(appContext.filesDir, "datastore")
        if (dataStoreDir.exists()) {
            dataStoreDir.deleteRecursively()
        }
        RadarAppState.stopNavigation(markTripEnded = false)
        RadarAppState.onCarDisconnected()
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
        RadarAppState.updateDriverModeState(DriverModeProfilesState())
        val baseline = RadarHudSettings(appThemeMode = AppThemeMode.NIGHT)
        RadarAppState.updateSettings(baseline)
        val store = SettingsStore(appContext)
        runBlocking {
            store.switchDriverMode(DriverMode.ENTHUSIAST)
            store.saveSettings(baseline)
        }
        viewModelStore = ViewModelStore()
        viewModel = ViewModelProvider(
            viewModelStore,
            ViewModelProvider.AndroidViewModelFactory.getInstance(appContext as Application)
        )[RadarHudViewModel::class.java]
        viewModel.clearPassengerOverride()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        RadarAppState.stopNavigation(markTripEnded = false)
        RadarAppState.onCarDisconnected()
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
    }

    @Test
    fun item1_enthusiastCorridorFiltersRendersFourTurnSliders_andStandardHidesAndLocksDefaults() {
        runBlocking {
            val store = SettingsStore(appContext)
            val customEnthusiast = RadarHudSettings(
                appThemeMode = AppThemeMode.NIGHT,
                highwayPreGateLookaheadMiles = 4.5f,
                cityPreGateLookaheadMiles = 1.1f,
                highwayCompoundTurnGapMiles = 0.9f,
                cityCompoundTurnGapMiles = 0.30f
            )
            store.saveSettings(customEnthusiast)

            // Switching to STANDARD locks runtime values to defaults while preserving isolated enthusiast keys
            val standardSettings = store.switchDriverMode(DriverMode.STANDARD)
            assertEquals(3.0f, standardSettings.highwayPreGateLookaheadMiles, 0.001f)
            assertEquals(0.5f, standardSettings.cityPreGateLookaheadMiles, 0.001f)
            assertEquals(0.5f, standardSettings.highwayCompoundTurnGapMiles, 0.001f)
            assertEquals(0.15f, standardSettings.cityCompoundTurnGapMiles, 0.001f)

            val standardTolerances = DriverModeSilo.resolveEffectiveTurnPreviewTolerances(
                mode = DriverMode.STANDARD,
                settings = customEnthusiast
            )
            assertEquals(3.0f, standardTolerances.highwayPreGateLookaheadMiles, 0.001f)
            assertEquals(0.5f, standardTolerances.cityPreGateLookaheadMiles, 0.001f)
            assertEquals(0.5f, standardTolerances.highwayCompoundTurnGapMiles, 0.001f)
            assertEquals(0.15f, standardTolerances.cityCompoundTurnGapMiles, 0.001f)

            // Switching back to ENTHUSIAST restores the custom persisted values
            val restoredEnthusiast = store.switchDriverMode(DriverMode.ENTHUSIAST)
            assertEquals(4.5f, restoredEnthusiast.highwayPreGateLookaheadMiles, 0.001f)
            assertEquals(1.1f, restoredEnthusiast.cityPreGateLookaheadMiles, 0.001f)
            assertEquals(0.9f, restoredEnthusiast.highwayCompoundTurnGapMiles, 0.001f)
            assertEquals(0.30f, restoredEnthusiast.cityCompoundTurnGapMiles, 0.001f)
        }

        // UI Verification in ENTHUSIAST mode: expandable "Driving & Corridor Filters" reveals 4 sliders
        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                SettingsScreen(viewModel = viewModel, isExpandedWidth = false)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("section_corridor_filters"))
        composeRule.onNodeWithText("Driving & Corridor Filters").assertIsDisplayed()
        composeRule.onNodeWithTag("section_corridor_filters").performClick()
        composeRule.waitForIdle()

        listOf(
            "slider_corridor_highway_pre_gate_lookahead",
            "slider_corridor_highway_compound_turn_gap",
            "slider_corridor_city_pre_gate_lookahead",
            "slider_corridor_city_compound_turn_gap"
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }

        // Switch to STANDARD mode in UI -> entire Driving & Corridor Filters & all 4 sliders disappear
        viewModel.setDriverMode(DriverMode.STANDARD)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("section_corridor_filters").assertCountEquals(0)
        composeRule.onAllNodesWithTag("slider_corridor_highway_pre_gate_lookahead").assertCountEquals(0)
        composeRule.onAllNodesWithTag("slider_corridor_highway_compound_turn_gap").assertCountEquals(0)
        composeRule.onAllNodesWithTag("slider_corridor_city_pre_gate_lookahead").assertCountEquals(0)
        composeRule.onAllNodesWithTag("slider_corridor_city_compound_turn_gap").assertCountEquals(0)
    }

    @Test
    fun item2_cascadingNextThenSecondaryPillLifecycleAndViewStack() {
        val step1Close = NextNavStepPreview(
            instruction = "Turn left onto Pine St",
            roadName = "Pine St",
            distanceMeters = 180, // ~590 ft <= 0.15 mi (241 m) city / <= 0.5 mi (805 m) highway
            maneuverDirection = ManeuverDirection.LEFT,
            isHighwayRoad = false
        )
        val step1Far = step1Close.copy(distanceMeters = 1_500) // > 0.5 mi

        // 0. No active route -> both boxes hidden
        val noRouteDecision = CascadingTurnPreviewEvaluator.evaluate(
            step = NavStepPreview(
                instruction = "Turn right",
                roadName = "Oak St",
                distanceMeters = 150,
                remainingMeters = 1_000,
                remainingSeconds = 60,
                maneuverDirection = ManeuverDirection.RIGHT
            ),
            hasActiveRoute = false
        )
        assertEquals(CascadingTurnHudStage.STAGE_0_HIDDEN, noRouteDecision.stage)
        assertFalse(noRouteDecision.showPrimaryBanner)
        assertNull(noRouteDecision.secondaryPill)

        // 1. Pre-Gate Lookahead window (Highway 2.2 mi: > 1.5 mi gate, <= 3.0 mi lookahead) -> NEXT only
        val highwayPreGateStep = NavStepPreview(
            instruction = "Take exit 14B toward Southern State Pkwy",
            roadName = "Southern State Pkwy",
            distanceMeters = 3_540, // ~2.2 mi
            remainingMeters = 20_000,
            remainingSeconds = 900,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "14B",
            isHighwayRoad = true,
            nextStep = step1Close
        )
        val stage1Decision = CascadingTurnPreviewEvaluator.evaluate(
            step = highwayPreGateStep,
            hasActiveRoute = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.STANDARD
        )
        assertEquals(CascadingTurnHudStage.STAGE_1_PRE_GATE_NEXT, stage1Decision.stage)
        assertFalse(stage1Decision.showPrimaryBanner)
        assertNotNull(stage1Decision.secondaryPill)
        assertEquals(SecondaryTurnPillMode.NEXT, stage1Decision.secondaryPill!!.mode)
        assertEquals("NEXT", stage1Decision.secondaryPill!!.badgeLabel)

        // 2. Primary turn promotes (1.0 mi <= 1.5 mi gate) + Step 1 within 0.5 mi -> THEN pill shown
        val highwayPrimaryStep = highwayPreGateStep.copy(distanceMeters = 1_609)
        val stage2ThenDecision = CascadingTurnPreviewEvaluator.evaluate(
            step = highwayPrimaryStep,
            hasActiveRoute = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.STANDARD
        )
        assertEquals(CascadingTurnHudStage.STAGE_2_PRIMARY_WITH_THEN, stage2ThenDecision.stage)
        assertTrue(stage2ThenDecision.showPrimaryBanner)
        assertEquals(SecondaryTurnPillMode.THEN, stage2ThenDecision.secondaryPill!!.mode)
        assertEquals("THEN", stage2ThenDecision.secondaryPill!!.badgeLabel)

        // 3. Primary turn promotes, Step 1 outside compound gap -> primary only, secondary pill hidden
        val stage2PrimaryOnlyDecision = CascadingTurnPreviewEvaluator.evaluate(
            step = highwayPrimaryStep.copy(nextStep = step1Far),
            hasActiveRoute = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.STANDARD
        )
        assertEquals(CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY, stage2PrimaryOnlyDecision.stage)
        assertTrue(stage2PrimaryOnlyDecision.showPrimaryBanner)
        assertNull(stage2PrimaryOnlyDecision.secondaryPill)

        // 4. Surface street Pre-Gate (1,200 ft: > 750 ft gate, <= 0.5 mi lookahead) -> NEXT only
        val surfacePreGateStep = NavStepPreview(
            instruction = "Turn right onto Main St",
            roadName = "Main St",
            distanceMeters = 366, // ~1,200 ft
            remainingMeters = 3_000,
            remainingSeconds = 240,
            maneuverDirection = ManeuverDirection.RIGHT,
            isHighwayRoad = false,
            nextStep = step1Close
        )
        val surfaceStage1 = CascadingTurnPreviewEvaluator.evaluate(
            step = surfacePreGateStep,
            hasActiveRoute = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            driverMode = DriverMode.STANDARD
        )
        assertEquals(CascadingTurnHudStage.STAGE_1_PRE_GATE_NEXT, surfaceStage1.stage)
        assertFalse(surfaceStage1.showPrimaryBanner)
        assertEquals(SecondaryTurnPillMode.NEXT, surfaceStage1.secondaryPill!!.mode)

        // Verify TopLeftCascadingTurnStackView binds & hides at most 1 secondary pill
        val stack = TopLeftCascadingTurnStackView(appContext)
        stack.applyCascadingDecision(stage2ThenDecision, highwayPrimaryStep, isNight = true)
        assertEquals(View.VISIBLE, stack.visibility)
        assertEquals(View.VISIBLE, stack.primaryTurnView.visibility)
        assertEquals(View.VISIBLE, stack.secondaryPillView.visibility)
        assertEquals(1, stack.visibleSecondaryBoxCount)
        assertEquals("THEN", stack.secondaryPillView.badgeText)

        stack.applyCascadingDecision(noRouteDecision, null, isNight = true)
        assertEquals(View.GONE, stack.visibility)
        assertEquals(View.GONE, stack.primaryTurnView.visibility)
        assertEquals(View.GONE, stack.secondaryPillView.visibility)
        assertEquals(0, stack.visibleSecondaryBoxCount)

        // Verify intentional Primary -> NEXT -> THEN stack via bindActiveNavigationState
        val routeDest = RouteDestination("d_stack", "Midtown", "Fifth Ave", 40.76, -73.97)
        val activePlan = OpenRoutePlan(
            destination = routeDest,
            points = emptyList(),
            steps = listOf(
                OpenRouteStep(
                    instruction = "Exit onto W 79th St",
                    roadName = "W 79th St",
                    maneuverLat = 40.785,
                    maneuverLng = -73.980,
                    distanceMeters = 650,
                    durationSeconds = 40,
                    maneuverDirection = ManeuverDirection.RAMP_RIGHT,
                    exitNumber = "10"
                ),
                OpenRouteStep(
                    instruction = "Turn right onto Columbus Ave",
                    roadName = "Columbus Ave",
                    maneuverLat = 40.783,
                    maneuverLng = -73.975,
                    distanceMeters = 420,
                    durationSeconds = 35,
                    maneuverDirection = ManeuverDirection.RIGHT
                ),
                OpenRouteStep(
                    instruction = "Turn left onto E 84th St",
                    roadName = "E 84th St",
                    maneuverLat = 40.780,
                    maneuverLng = -73.960,
                    distanceMeters = 310,
                    durationSeconds = 25,
                    maneuverDirection = ManeuverDirection.LEFT
                )
            ),
            totalDistanceMeters = 2_400,
            totalDurationSeconds = 180
        )
        val fullNavState = ActiveNavigationState.fromPreviewAndPlan(
            destination = routeDest,
            plan = activePlan,
            stepIndex = 0,
            preview = highwayPrimaryStep,
            currentRoad = "NY-9A"
        )
        stack.setCompactLowDpiMode(false)
        stack.bindActiveNavigationState(navState = fullNavState, isNight = true)
        assertEquals(View.VISIBLE, stack.visibility)
        assertEquals(View.VISIBLE, stack.primaryTurnView.visibility)
        assertFalse(stack.primaryTurnView.isFreeDriveMode)
        assertEquals(View.VISIBLE, stack.nextPillView.visibility)
        assertEquals(View.VISIBLE, stack.thenPillView.visibility)
        assertEquals(2, stack.visibleSecondaryBoxCount)
        assertEquals("NEXT", stack.nextPillView.badgeText)
        assertEquals("THEN", stack.thenPillView.badgeText)

        // Verify Free-Drive Status Card stays cleanly mounted when no route is active
        stack.bindActiveNavigationState(
            navState = ActiveNavigationState.INACTIVE,
            isNight = true,
            bearingDeg = 45.0,
            fallbackCurrentRoadName = "Broadway",
            freeDriveCityState = "Tarrytown, NY",
            altitudeMeters = 74.7,
            gpsAccuracyMeters = 8.0f
        )
        assertEquals(View.VISIBLE, stack.visibility)
        assertEquals(View.VISIBLE, stack.primaryTurnView.visibility)
        assertTrue(stack.primaryTurnView.isFreeDriveMode)
        assertEquals(View.GONE, stack.nextPillView.visibility)
        assertEquals(View.GONE, stack.thenPillView.visibility)
        assertEquals("Broadway", stack.primaryTurnView.freeDriveStreetText)
        assertEquals("NE", stack.primaryTurnView.freeDriveHeadingText)
        assertEquals("Tarrytown, NY", stack.primaryTurnView.freeDriveCityStateText)
        assertTrue(stack.primaryTurnView.freeDriveAltitudeWeatherText.contains("ALT 245 ft"))
    }

    @Test
    fun item3_stableAreaAndSync3ClearanceGuardZeroOverlap() {
        // SYNC 3: 800x480 @ 160 dpi (<= 520px short edge & <= 160 dpi)
        val sync3Stable = Rect(12, 0, 788, 444)
        val sync3Metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = sync3Stable
        )
        assertTrue(sync3Metrics.isCompactLowDpi)

        val sync3Stack = TopLeftCascadingTurnStackView(appContext)
        sync3Stack.setCompactLowDpiMode(sync3Metrics.isCompactLowDpi)
        sync3Stack.applyViewportConstraints(sync3Metrics, measuredBottomControlsHeightPx = 48)
        assertTrue(
            "SYNC 3 max width (${sync3Stack.maxConstrainedWidthPx}) must stay inside stableArea (${sync3Stable.width()})",
            sync3Stack.maxConstrainedWidthPx in 1..sync3Stable.width()
        )
        val sync3BottomControlsTop = sync3Stable.bottom -
            (sync3Metrics.bottomSafeMarginPx - (480 - sync3Stable.bottom)) - 48
        val sync3MaxBottom = sync3Metrics.topContainerTopMarginPx + sync3Stack.maxConstrainedHeightPx
        assertTrue(
            "SYNC 3 stack bottom ($sync3MaxBottom) must stay strictly above bottom-left controls top ($sync3BottomControlsTop)",
            sync3MaxBottom <= sync3BottomControlsTop - 12
        )

        // SYNC 4A Portrait: 1200x1920 @ 240 dpi
        val sync4aStable = Rect(0, 64, 1200, 1700)
        val sync4aMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            surfaceDpi = 240,
            visibleArea = Rect(0, 64, 1200, 1920),
            stableArea = sync4aStable
        )
        assertFalse(sync4aMetrics.isCompactLowDpi)

        val sync4aStack = TopLeftCascadingTurnStackView(appContext)
        sync4aStack.setCompactLowDpiMode(sync4aMetrics.isCompactLowDpi)
        sync4aStack.applyViewportConstraints(sync4aMetrics, measuredBottomControlsHeightPx = 72)
        assertTrue(
            "SYNC 4A max width (${sync4aStack.maxConstrainedWidthPx}) must stay inside stableArea (${sync4aStable.width()})",
            sync4aStack.maxConstrainedWidthPx in 1..sync4aStable.width()
        )
        val sync4aBottomControlsTop = sync4aStable.bottom -
            (sync4aMetrics.bottomSafeMarginPx - (1920 - sync4aStable.bottom)) - 72
        val sync4aMaxBottom = sync4aMetrics.topContainerTopMarginPx + sync4aStack.maxConstrainedHeightPx
        assertTrue(
            "SYNC 4A stack bottom ($sync4aMaxBottom) must stay strictly above bottom-left controls top ($sync4aBottomControlsTop)",
            sync4aMaxBottom <= sync4aBottomControlsTop - 18
        )
    }

    @Test
    fun item4_versionBump44_aboutAndSnapshotAndClusterGatingIntact() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(44, BuildConfig.VERSION_CODE)
        assertEquals("44.0", BuildConfig.VERSION_NAME)

        // Verify AboutScreen renders v44.0 (Build 44) dynamically
        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                AboutScreen(isExpandedWidth = false)
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("v44.0 (Build 44)", substring = true).fetchSemanticsNodes().let {
            assertTrue("AboutScreen must display v44.0 (Build 44)", it.isNotEmpty())
        }

        // Verify "Copy Full System Snapshot" report renders v44.0 (Build 44) dynamically
        val snapshot = buildDiagnosticsSystemSnapshot(context = appContext)
        val report = snapshot.formatFullSystemSnapshotReport()
        assertTrue("Full System Snapshot must display v44.0 (Build 44)", report.contains("v44.0 (Build 44)"))

        // Verify 68dp ActionStrip clearance
        assertEquals(136, RadarNavScreen.computeTopHudActionStripClearancePx(density = 2.0f))

        // Verify NavigationManager.updateTrip() cluster gating (1.5 mi highway / 750 ft surface)
        val emittedTrips = mutableListOf<Trip>()
        val clusterController = ClusterNavigationController(
            carContext = allocateCarContext(),
            tripSinkOverride = { emittedTrips.add(it) },
            onStopNavigationFromCar = {}
        )
        val dest = RouteDestination("d1", "Test Dest", "123 Main", 40.75, -73.99)
        val farHighwayStep = NavStepPreview(
            instruction = "Take exit 12",
            roadName = "I-95 N",
            distanceMeters = 4_000, // ~2.48 mi > 1.5 mi & > 120s at 20 m/s
            remainingMeters = 12_000,
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            isHighwayRoad = true
        )
        clusterController.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = farHighwayStep,
            currentRoadName = "I-95 N",
            currentSpeedMps = 20.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 10_000L
        )
        assertTrue(emittedTrips.isNotEmpty())
        assertTrue(
            "Far highway step outside 1.5 mi / 120s must suppress cluster step in Smart Hybrid Gated mode",
            emittedTrips.last().steps.isEmpty()
        )
        clusterController.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = farHighwayStep.copy(distanceMeters = 1_800), // <= 1.5 mi (2414 m)
            currentRoadName = "I-95 N",
            currentSpeedMps = 20.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 12_000L
        )
        assertEquals(1, emittedTrips.last().steps.size)
        clusterController.release()
    }

    @Suppress("UNCHECKED_CAST")
    private fun allocateCarContext(): androidx.car.app.CarContext {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocMethod.invoke(unsafe, androidx.car.app.CarContext::class.java) as androidx.car.app.CarContext
    }
}
