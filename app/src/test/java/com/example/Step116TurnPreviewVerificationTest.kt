package com.example

import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoViewportMetrics
import com.example.auto.CascadingTurnPreviewEvaluator
import com.example.auto.RadarNavScreen
import com.example.auto.TopLeftCascadingTurnStackView
import com.example.auto.TurnManeuverHudView
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.service.DrivingEnvironmentMode
import com.example.state.ActiveNavigationState
import com.example.state.ActiveThreatUiState
import com.example.state.AppThemeMode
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
import com.example.state.TURN_PREVIEW_ALWAYS as TOP_LEVEL_TURN_PREVIEW_ALWAYS
import com.example.state.UnidenConnectionState
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.flow.first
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
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class Step116TurnPreviewVerificationTest {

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
    fun check1_singleSourceOfTruth_jsonSafeSentinel_andAlwaysDefaults() {
        // Single canonical sentinel (-1f) backed by RadarHudSettings.TURN_PREVIEW_ALWAYS
        assertEquals(-1f, RadarHudSettings.TURN_PREVIEW_ALWAYS, 0.0f)
        assertEquals(RadarHudSettings.TURN_PREVIEW_ALWAYS, DriverModeSilo.TURN_PREVIEW_ALWAYS, 0.0f)
        assertEquals(RadarHudSettings.TURN_PREVIEW_ALWAYS, SettingsStore.TURN_PREVIEW_ALWAYS, 0.0f)
        assertEquals(RadarHudSettings.TURN_PREVIEW_ALWAYS, RadarAppState.TURN_PREVIEW_ALWAYS, 0.0f)
        assertEquals(RadarHudSettings.TURN_PREVIEW_ALWAYS, TOP_LEVEL_TURN_PREVIEW_ALWAYS, 0.0f)

        assertTrue(RadarHudSettings.isTurnPreviewAlways(-1f))
        assertFalse(RadarHudSettings.isTurnPreviewAlways(1.5f))
        assertFalse(RadarHudSettings.isTurnPreviewAlways(Float.POSITIVE_INFINITY))
        assertFalse(RadarHudSettings.isTurnPreviewAlways(Float.NaN))

        // Fresh RadarHudSettings defaults to Always (-1f) for all 4 settings
        val defaults = RadarHudSettings()
        assertEquals(-1f, defaults.highwayPreGateLookaheadMiles, 0.0f)
        assertEquals(-1f, defaults.cityPreGateLookaheadMiles, 0.0f)
        assertEquals(-1f, defaults.highwayCompoundTurnGapMiles, 0.0f)
        assertEquals(-1f, defaults.cityCompoundTurnGapMiles, 0.0f)

        // Both STANDARD and ENTHUSIAST resolve to -1f by default
        val standardProfile = DriverModeSilo.createDefaultStandardProfile()
        assertEquals(-1f, standardProfile.highwayPreGateLookaheadMiles, 0.0f)
        assertEquals(-1f, standardProfile.cityPreGateLookaheadMiles, 0.0f)
        assertEquals(-1f, standardProfile.highwayCompoundTurnGapMiles, 0.0f)
        assertEquals(-1f, standardProfile.cityCompoundTurnGapMiles, 0.0f)

        val stdTolerances = DriverModeSilo.resolveEffectiveTurnPreviewTolerances(DriverMode.STANDARD, defaults)
        val entTolerances = DriverModeSilo.resolveEffectiveTurnPreviewTolerances(DriverMode.ENTHUSIAST, defaults)
        listOf(stdTolerances, entTolerances).forEach { tol ->
            assertEquals(-1f, tol.highwayPreGateLookaheadMiles, 0.0f)
            assertEquals(-1f, tol.cityPreGateLookaheadMiles, 0.0f)
            assertEquals(-1f, tol.highwayCompoundTurnGapMiles, 0.0f)
            assertEquals(-1f, tol.cityCompoundTurnGapMiles, 0.0f)
        }

        // JSON-safe encode/decode round-trip (no Infinity/NaN)
        val encodedAlways = DriverModeSilo.encodeProfileSnapshot(defaults)
        assertFalse(encodedAlways.contains("Infinity"))
        assertFalse(encodedAlways.contains("NaN"))
        val decodedAlways = DriverModeSilo.decodeProfileSnapshot(
            encodedAlways,
            defaults.copy(
                highwayPreGateLookaheadMiles = 2.5f,
                cityPreGateLookaheadMiles = 0.6f,
                highwayCompoundTurnGapMiles = 0.5f,
                cityCompoundTurnGapMiles = 0.2f
            )
        )
        assertEquals(-1f, decodedAlways.highwayPreGateLookaheadMiles, 0.0f)
        assertEquals(-1f, decodedAlways.cityPreGateLookaheadMiles, 0.0f)
        assertEquals(-1f, decodedAlways.highwayCompoundTurnGapMiles, 0.0f)
        assertEquals(-1f, decodedAlways.cityCompoundTurnGapMiles, 0.0f)

        // DataStore round-trip preserves -1f in Enthusiast & Standard modes, and isolates finite Enthusiast overrides
        runBlocking {
            val store = SettingsStore(appContext)
            val initial = store.settingsFlow.first()
            assertEquals(-1f, initial.highwayPreGateLookaheadMiles, 0.0f)
            assertEquals(-1f, initial.cityPreGateLookaheadMiles, 0.0f)
            assertEquals(-1f, initial.highwayCompoundTurnGapMiles, 0.0f)
            assertEquals(-1f, initial.cityCompoundTurnGapMiles, 0.0f)

            store.saveSettings(
                initial.copy(
                    highwayPreGateLookaheadMiles = 3.5f,
                    cityPreGateLookaheadMiles = -1f,
                    highwayCompoundTurnGapMiles = 0.7f,
                    cityCompoundTurnGapMiles = -1f
                )
            )
            val stdSwitched = store.switchDriverMode(DriverMode.STANDARD)
            assertEquals(-1f, stdSwitched.highwayPreGateLookaheadMiles, 0.0f)
            assertEquals(-1f, stdSwitched.cityPreGateLookaheadMiles, 0.0f)
            assertEquals(-1f, stdSwitched.highwayCompoundTurnGapMiles, 0.0f)
            assertEquals(-1f, stdSwitched.cityCompoundTurnGapMiles, 0.0f)

            val entRestored = store.switchDriverMode(DriverMode.ENTHUSIAST)
            assertEquals(3.5f, entRestored.highwayPreGateLookaheadMiles, 0.001f)
            assertEquals(-1f, entRestored.cityPreGateLookaheadMiles, 0.0f)
            assertEquals(0.7f, entRestored.highwayCompoundTurnGapMiles, 0.001f)
            assertEquals(-1f, entRestored.cityCompoundTurnGapMiles, 0.0f)
        }
    }

    @Test
    fun check2_settingsSliders_alwaysStopMapping_twoLineWrapping_andNativeAaNote() {
        // Discrete far-right "Always" slider position mapping for all 4 sliders
        assertEquals(
            RadarHudSettings.SLIDER_ALWAYS_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
            RadarHudSettings.toHighwayPreGateSliderPosition(-1f),
            0.001f
        )
        assertEquals(
            -1f,
            RadarHudSettings.fromHighwayPreGateSliderPosition(
                RadarHudSettings.SLIDER_ALWAYS_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES
            ),
            0.0f
        )
        assertEquals(2.5f, RadarHudSettings.fromHighwayPreGateSliderPosition(2.5f), 0.001f)

        assertEquals(
            RadarHudSettings.SLIDER_ALWAYS_CITY_PRE_GATE_LOOKAHEAD_MILES,
            RadarHudSettings.toCityPreGateSliderPosition(-1f),
            0.001f
        )
        assertEquals(
            -1f,
            RadarHudSettings.fromCityPreGateSliderPosition(
                RadarHudSettings.SLIDER_ALWAYS_CITY_PRE_GATE_LOOKAHEAD_MILES
            ),
            0.0f
        )
        assertEquals(0.8f, RadarHudSettings.fromCityPreGateSliderPosition(0.8f), 0.001f)

        assertEquals(
            RadarHudSettings.SLIDER_ALWAYS_HIGHWAY_COMPOUND_TURN_GAP_MILES,
            RadarHudSettings.toHighwayCompoundGapSliderPosition(-1f),
            0.001f
        )
        assertEquals(
            -1f,
            RadarHudSettings.fromHighwayCompoundGapSliderPosition(
                RadarHudSettings.SLIDER_ALWAYS_HIGHWAY_COMPOUND_TURN_GAP_MILES
            ),
            0.0f
        )
        assertEquals(0.6f, RadarHudSettings.fromHighwayCompoundGapSliderPosition(0.6f), 0.001f)

        assertEquals(
            RadarHudSettings.SLIDER_ALWAYS_CITY_COMPOUND_TURN_GAP_MILES,
            RadarHudSettings.toCityCompoundGapSliderPosition(-1f),
            0.001f
        )
        assertEquals(
            -1f,
            RadarHudSettings.fromCityCompoundGapSliderPosition(
                RadarHudSettings.SLIDER_ALWAYS_CITY_COMPOUND_TURN_GAP_MILES
            ),
            0.0f
        )
        assertEquals(0.25f, RadarHudSettings.fromCityCompoundGapSliderPosition(0.25f), 0.001f)

        // Compose UI test on narrow 360dp width: "Always" readout, 2-line wrapping without ellipsis, and muted note
        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                Box(modifier = Modifier.width(360.dp)) {
                    SettingsScreen(viewModel = viewModel, isExpandedWidth = false)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_accordion_map_header")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("section_corridor_filters")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("corridor_highway_turn_tolerances_group")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("corridor_city_turn_tolerances_group")
            .performScrollTo()
            .assertIsDisplayed()

        listOf(
            "slider_corridor_highway_pre_gate_lookahead_value",
            "slider_corridor_highway_compound_turn_gap_value",
            "slider_corridor_city_pre_gate_lookahead_value",
            "slider_corridor_city_compound_turn_gap_value"
        ).forEach { valueTag ->
            composeRule.onNodeWithTag(valueTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextEquals("Always")
        }

        // Verify slider titles wrap cleanly within 2 lines without ellipsis overflow
        val earlyNextNodes = composeRule.onAllNodesWithText("Early \"NEXT\" Preview Distance").fetchSemanticsNodes()
        val thenGapNodes = composeRule.onAllNodesWithText("Back-to-Back Turn Gap (\"THEN\")").fetchSemanticsNodes()
        assertEquals(2, earlyNextNodes.size)
        assertEquals(2, thenGapNodes.size)
        (earlyNextNodes + thenGapNodes).forEach { node ->
            val results = mutableListOf<TextLayoutResult>()
            val getLayout = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            assertNotNull(getLayout)
            getLayout!!.invoke(results)
            assertTrue(results.isNotEmpty())
            val layout = results.first()
            assertTrue("Expected <= 2 lines for '${layout.layoutInput.text}', was ${layout.lineCount}", layout.lineCount <= 2)
            assertFalse("Expected no ellipsis overflow for '${layout.layoutInput.text}'", layout.hasVisualOverflow)
        }

        composeRule.onNodeWithTag("corridor_turn_preview_native_aa_note")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(
                "Note: \"THEN\" stacking applies to the Custom Android Auto HUD. Native Android Auto supports only a single \"NEXT\" strip."
            )
    }

    @Test
    fun check3_customSurfaceHud_runtimeGating_alwaysFinite_noOrphanedThen_andCompactSync3Cap() {
        val dest = RouteDestination("d116", "Target Plaza", "100 Highway Blvd", 40.76, -73.98)
        val stepsLongGap = listOf(
            OpenRouteStep(
                instruction = "Take exit 12 toward I-95 N",
                roadName = "I-95 N",
                maneuverLat = 40.761,
                maneuverLng = -73.981,
                distanceMeters = 900,
                durationSeconds = 40,
                maneuverDirection = ManeuverDirection.RAMP_RIGHT,
                exitNumber = "12",
                isHighwayApproach = true
            ),
            OpenRouteStep(
                instruction = "Merge onto Hutchinson Pkwy",
                roadName = "Hutchinson Pkwy",
                maneuverLat = 40.790,
                maneuverLng = -73.960,
                distanceMeters = 4_000, // ~2.49 mi leg after Primary
                durationSeconds = 150,
                maneuverDirection = ManeuverDirection.MERGE_LEFT,
                isHighwayApproach = true
            ),
            OpenRouteStep(
                instruction = "Turn right onto Pelhamdale Ave",
                roadName = "Pelhamdale Ave",
                maneuverLat = 40.820,
                maneuverLng = -73.940,
                distanceMeters = 2_400, // ~1.49 mi gap after NEXT
                durationSeconds = 120,
                maneuverDirection = ManeuverDirection.RIGHT,
                isHighwayApproach = false
            )
        )
        val navLongGap = ActiveNavigationState.fromRoute(
            destination = dest,
            steps = stepsLongGap,
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 1_200, // total distance to NEXT = 5,200 m (~3.23 mi)
            destinationRemainingMeters = 7_600,
            destinationRemainingSeconds = 310
        )

        val stack = TopLeftCascadingTurnStackView(appContext)
        stack.setCompactLowDpiMode(false)

        // 1. Default "Always" mode (Standard & Enthusiast): NEXT and THEN both render even over long distances
        stack.bindActiveNavigationState(
            navState = navLongGap,
            isNight = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.STANDARD,
            settings = RadarHudSettings()
        )
        assertEquals(View.VISIBLE, stack.primaryTurnView.visibility)
        assertEquals(View.VISIBLE, stack.nextPillView.visibility)
        assertEquals(View.VISIBLE, stack.thenPillView.visibility)
        assertEquals(2, stack.visibleSecondaryBoxCount)

        // 2. Enthusiast finite Early NEXT = 2.0 mi (3219 m), THEN = Always (-1f):
        // Total distance to NEXT is 5,200 m > 2.0 mi -> NEXT hidden AND THEN must NOT render orphaned!
        val gatedOutNextSettings = RadarHudSettings(
            highwayPreGateLookaheadMiles = 2.0f,
            highwayCompoundTurnGapMiles = RadarHudSettings.TURN_PREVIEW_ALWAYS
        )
        stack.bindActiveNavigationState(
            navState = navLongGap,
            isNight = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.ENTHUSIAST,
            settings = gatedOutNextSettings
        )
        assertEquals(View.VISIBLE, stack.primaryTurnView.visibility)
        assertEquals(View.GONE, stack.nextPillView.visibility)
        assertEquals(View.GONE, stack.thenPillView.visibility)
        assertEquals(0, stack.visibleSecondaryBoxCount)
        assertFalse(
            CascadingTurnPreviewEvaluator.shouldShowThenTurnPreview(
                isNextVisible = false,
                isCompactViewport = false,
                stepToStepGapMeters = 100,
                isHighwayContext = true,
                driverMode = DriverMode.STANDARD
            )
        )

        // 3. Enthusiast Early NEXT = 4.0 mi (allows 5,200 m), THEN gap = 0.5 mi (hides 2,400 m THEN) -> NEXT only
        val nextOnlySettings = RadarHudSettings(
            highwayPreGateLookaheadMiles = 4.0f,
            highwayCompoundTurnGapMiles = 0.5f
        )
        stack.bindActiveNavigationState(
            navState = navLongGap,
            isNight = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.ENTHUSIAST,
            settings = nextOnlySettings
        )
        assertEquals(View.VISIBLE, stack.nextPillView.visibility)
        assertEquals(View.GONE, stack.thenPillView.visibility)
        assertEquals(1, stack.visibleSecondaryBoxCount)

        // 4. Enthusiast Early NEXT = 4.0 mi, THEN gap = 1.5 mi (~2,414 m >= 2,400 m) -> NEXT + THEN both visible
        stack.bindActiveNavigationState(
            navState = navLongGap,
            isNight = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.ENTHUSIAST,
            settings = nextOnlySettings.copy(highwayCompoundTurnGapMiles = 1.5f)
        )
        assertEquals(View.VISIBLE, stack.nextPillView.visibility)
        assertEquals(View.VISIBLE, stack.thenPillView.visibility)
        assertEquals(2, stack.visibleSecondaryBoxCount)

        // 5. Compact / SYNC 3 viewport cap (`min(visibleArea.w, visibleArea.h) <= 520 || surfaceDpi <= 160`):
        // strictly capped to 1 sub-pill (NEXT only) even when both sliders = Always (-1f).
        val sync3Metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = Rect(0, 0, 800, 480)
        )
        val shortEdge520Metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1280,
            surfaceHeightPx = 520,
            surfaceDpi = 240,
            visibleArea = Rect(0, 0, 1280, 520),
            stableArea = Rect(0, 0, 1280, 520)
        )
        assertTrue(sync3Metrics.isCompactLowDpi)
        assertTrue(shortEdge520Metrics.isCompactLowDpi)

        stack.setCompactLowDpiMode(sync3Metrics.isCompactLowDpi)
        stack.bindActiveNavigationState(
            navState = navLongGap,
            isNight = true,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            driverMode = DriverMode.ENTHUSIAST,
            settings = RadarHudSettings() // all Always (-1f)
        )
        assertEquals(1, stack.maxAllowedSubPills)
        assertEquals(View.VISIBLE, stack.nextPillView.visibility)
        assertEquals(View.GONE, stack.thenPillView.visibility)
        assertEquals(1, stack.visibleSecondaryBoxCount)

        // TurnManeuverHudView facade delegates match CascadingTurnPreviewEvaluator
        assertTrue(
            TurnManeuverHudView.shouldShowNextTurnPreview(
                distanceToNextStepMeters = 12_000,
                isHighwayContext = true,
                driverMode = DriverMode.STANDARD
            )
        )
        assertFalse(
            TurnManeuverHudView.shouldShowThenTurnPreview(
                isNextVisible = true,
                isCompactViewport = true,
                stepToStepGapMeters = 50,
                isHighwayContext = false,
                driverMode = DriverMode.STANDARD
            )
        )
    }

    @Test
    fun check4_nativeAndroidAuto_gating_omitsAndPopulatesNextStep_withoutThenTier() {
        val dest = RouteDestination("d_aa", "Downtown Garage", "50 Main St", 40.75, -73.99)
        val citySteps = listOf(
            OpenRouteStep(
                instruction = "Turn left onto Main St",
                roadName = "Main St",
                maneuverLat = 40.751,
                maneuverLng = -73.992,
                distanceMeters = 500,
                durationSeconds = 40,
                maneuverDirection = ManeuverDirection.LEFT,
                isHighwayApproach = false
            ),
            OpenRouteStep(
                instruction = "Turn right onto Oak Ave",
                roadName = "Oak Ave",
                maneuverLat = 40.755,
                maneuverLng = -73.990,
                distanceMeters = 900,
                durationSeconds = 70,
                maneuverDirection = ManeuverDirection.RIGHT,
                isHighwayApproach = false
            ),
            OpenRouteStep(
                instruction = "Arrive at Downtown Garage",
                roadName = "Oak Ave",
                maneuverLat = 40.757,
                maneuverLng = -73.989,
                distanceMeters = 200,
                durationSeconds = 20,
                maneuverDirection = ManeuverDirection.ARRIVE,
                isHighwayApproach = false
            )
        )
        val plan = OpenRoutePlan(
            destination = dest,
            points = emptyList(),
            steps = citySteps,
            totalDistanceMeters = 1_600,
            totalDurationSeconds = 130
        )
        val navState = ActiveNavigationState.fromRoute(
            destination = dest,
            steps = citySteps,
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 500, // 500 + 900 = 1400 m (~0.87 mi) to NEXT
            destinationRemainingMeters = 1600,
            destinationRemainingSeconds = 130
        )
        val stepPreview = NavStepPreview(
            instruction = "Turn left onto Main St",
            roadName = "Main St",
            distanceMeters = 500,
            remainingMeters = 1600,
            remainingSeconds = 130,
            maneuverDirection = ManeuverDirection.LEFT,
            isHighwayRoad = false,
            nextStep = NextNavStepPreview(
                instruction = "Turn right onto Oak Ave",
                roadName = "Oak Ave",
                distanceMeters = 900,
                maneuverDirection = ManeuverDirection.RIGHT,
                isHighwayRoad = false
            )
        )

        // Outside City Early "NEXT" gate (0.5 mi ~= 805 m < 1400 m) -> RoutingInfo.nextStep omitted
        val tightSettings = RadarHudSettings(cityPreGateLookaheadMiles = 0.5f)
        assertFalse(
            RadarNavScreen.shouldPopulateNativeNextStep(
                navState = navState,
                step = stepPreview,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
                driverMode = DriverMode.ENTHUSIAST,
                settings = tightSettings
            )
        )
        val gatedModels = RadarNavScreen.buildGatedPlayCompliantNavigationModels(
            destination = dest,
            step = stepPreview,
            currentRoadName = "Broadway",
            currentSpeedMps = 12.0,
            activeRoutePlan = plan,
            useMetricUnits = false,
            activeStepIndex = 0,
            activeNavigationState = navState,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            driverMode = DriverMode.ENTHUSIAST,
            settings = tightSettings
        )
        assertNotNull(gatedModels.routingInfo.currentStep)
        assertNull(gatedModels.routingInfo.nextStep)

        // Inside City Early "NEXT" gate (1.0 mi ~= 1609 m >= 1400 m) -> RoutingInfo.nextStep populated
        val wideSettings = RadarHudSettings(cityPreGateLookaheadMiles = 1.0f)
        assertTrue(
            RadarNavScreen.shouldPopulateNativeNextStep(
                navState = navState,
                step = stepPreview,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
                driverMode = DriverMode.ENTHUSIAST,
                settings = wideSettings
            )
        )
        val populatedEnthusiastModels = RadarNavScreen.buildGatedPlayCompliantNavigationModels(
            destination = dest,
            step = stepPreview,
            currentRoadName = "Broadway",
            currentSpeedMps = 12.0,
            activeRoutePlan = plan,
            useMetricUnits = false,
            activeStepIndex = 0,
            activeNavigationState = navState,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            driverMode = DriverMode.ENTHUSIAST,
            settings = wideSettings
        )
        assertNotNull(populatedEnthusiastModels.routingInfo.currentStep)
        assertNotNull(populatedEnthusiastModels.routingInfo.nextStep)

        // DriverMode.STANDARD ("Always" = -1f) overrides finite Enthusiast sliders & populates RoutingInfo.nextStep
        assertTrue(
            RadarNavScreen.shouldPopulateNativeNextStep(
                navState = navState,
                step = stepPreview,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
                driverMode = DriverMode.STANDARD,
                settings = tightSettings
            )
        )
        val standardModels = RadarNavScreen.buildGatedPlayCompliantNavigationModels(
            destination = dest,
            step = stepPreview,
            currentRoadName = "Broadway",
            currentSpeedMps = 12.0,
            activeRoutePlan = plan,
            useMetricUnits = false,
            activeStepIndex = 0,
            activeNavigationState = navState,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            driverMode = DriverMode.STANDARD,
            settings = tightSettings
        )
        assertNotNull(standardModels.routingInfo.currentStep)
        assertNotNull(standardModels.routingInfo.nextStep)
    }
}
