package com.example

import android.app.Application
import android.content.Context
import android.location.Location
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.phone.AboutScreen
import com.example.phone.BleRawPacketConsoleCard
import com.example.phone.CockpitScreen
import com.example.phone.DiagnosticsContent
import com.example.phone.IntersectionThumbnailRenderer
import com.example.phone.NavigateScreen
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.phone.VersionTapTracker
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.DrivingEnvironmentMode
import com.example.service.LocationDrivingModeClassifier
import com.example.state.ActiveThreatResolver
import com.example.state.ActiveThreatUiState
import com.example.state.AppThemeMode
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.EnforcementRiskState
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavSdkStatus
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.SettingsStore
import com.example.state.UnidenConnectionState
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.BleHexPacketEntry
import com.example.uniden.BlePacketDirection
import kotlinx.coroutines.Dispatchers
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
@Config(sdk = [34], qualifiers = "w900dp-h960dp-xhdpi")
class Phase75IntegratedVerificationTest {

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
        IntersectionThumbnailRenderer.resetForTesting(Dispatchers.Default)
        RadarAppState.stopNavigation(markTripEnded = false)
        RadarAppState.onCarDisconnected()
        RadarAppState.cancelInstantMute()
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
        RadarAppState.updateDriverModeState(DriverModeProfilesState())
        val baseline = RadarHudSettings(
            appThemeMode = AppThemeMode.NIGHT,
            diagnosticsUnlocked = false
        )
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
        IntersectionThumbnailRenderer.resetForTesting(Dispatchers.Default)
        RadarAppState.stopNavigation(markTripEnded = false)
        RadarAppState.onCarDisconnected()
        RadarAppState.cancelInstantMute()
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
    }

    private fun buildSampleRoutePlan(stepCount: Int = 6): OpenRoutePlan {
        val dest = RouteDestination(
            placeId = "dest_phase75_1",
            name = "Midtown Garage",
            address = "100 Main St",
            lat = 40.7600,
            lng = -73.9800
        )
        val steps = (0 until stepCount).map { idx ->
            OpenRouteStep(
                instruction = if (idx == 0) "Turn right onto 5th Ave" else "Turn left onto ${idx + 1}th St",
                roadName = if (idx == 0) "5th Ave" else "${idx + 1}th St",
                maneuverLat = 40.7500 + idx * 0.002,
                maneuverLng = -73.9900 + idx * 0.002,
                distanceMeters = 450 + idx * 300,
                durationSeconds = 40 + idx * 25,
                maneuverDirection = if (idx % 2 == 0) ManeuverDirection.RIGHT else ManeuverDirection.LEFT,
                exitNumber = if (idx == 1) "14B" else null,
                isHighwayApproach = idx == 1
            )
        }
        val pts = (0..12).map { i ->
            LatLngPoint(40.7480 + i * 0.001, -73.9920 + i * 0.001)
        }
        return OpenRoutePlan(
            destination = dest,
            points = pts,
            steps = steps,
            totalDistanceMeters = 4200,
            totalDurationSeconds = 360
        )
    }

    @Test
    fun item1_intersectionThumbnailRenderer_offscreenBitmaps_andCleanRecycling() = runBlocking {
        val plan = buildSampleRoutePlan(stepCount = 6)

        val batchNight = IntersectionThumbnailRenderer.regenerateNow(
            plan = plan,
            activeStepIndex = 0,
            isDarkMapTheme = true,
            density = 2.0f
        )
        assertNotNull(batchNight)
        val primaryNight = batchNight!!.primaryThumbnail
        assertNotNull(primaryNight)
        assertEquals(IntersectionThumbnailRenderer.PRIMARY_THUMBNAIL_SIZE_DP, primaryNight!!.sizeDp)
        assertEquals(168, primaryNight.bitmap.width)
        assertEquals(168, primaryNight.bitmap.height)
        assertFalse(primaryNight.bitmap.isRecycled)
        assertEquals(IntersectionThumbnailRenderer.MAX_SUBSEQUENT_THUMBNAILS, batchNight.subsequentThumbnails.size)
        batchNight.subsequentThumbnails.forEach { item ->
            assertEquals(IntersectionThumbnailRenderer.SUBSEQUENT_THUMBNAIL_SIZE_DP, item.sizeDp)
            assertEquals(112, item.bitmap.width)
            assertFalse(item.bitmap.isRecycled)
        }

        // Theme switch (Night -> Day) regenerates a fresh batch cleanly without HWUI-unsafe manual .recycle()
        val batchDay = IntersectionThumbnailRenderer.regenerateNow(
            plan = plan,
            activeStepIndex = 0,
            isDarkMapTheme = false,
            density = 2.0f
        )
        assertNotNull(batchDay)
        assertTrue(batchDay!! !== batchNight)
        assertTrue(batchDay.primaryThumbnail!!.bitmap !== primaryNight.bitmap)
        assertFalse(batchDay.primaryThumbnail!!.bitmap.isRecycled)

        // Step advance replaces prior Day batch cleanly
        val prevDayBitmap = batchDay.primaryThumbnail!!.bitmap
        val batchStep1 = IntersectionThumbnailRenderer.regenerateNow(
            plan = plan,
            activeStepIndex = 1,
            isDarkMapTheme = false,
            density = 2.0f
        )
        assertNotNull(batchStep1)
        assertTrue(batchStep1!!.primaryThumbnail!!.bitmap !== prevDayBitmap)
        assertFalse(batchStep1.primaryThumbnail!!.bitmap.isRecycled)

        // Route clear drops active batch cleanly
        val cleared = IntersectionThumbnailRenderer.regenerateNow(
            plan = null,
            activeStepIndex = 0,
            isDarkMapTheme = false,
            density = 2.0f
        )
        assertNull(cleared)
        assertNull(IntersectionThumbnailRenderer.currentBatch.value)
    }

    @Test
    fun item2_cockpitNextTurnCard_rendersRegardlessOfCarSession_expands3Or4_defaultsCollapsed_andInstantMuteBottomRight() = runBlocking {
        val store = SettingsStore(appContext)
        store.switchDriverMode(DriverMode.ENTHUSIAST)
        store.saveSettings(
            RadarAppState.settings.value.copy(
                cockpitUpcomingStepsCount = 3
            )
        )
        val plan = buildSampleRoutePlan(stepCount = 6)
        RadarAppState.onCarDisconnected()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Guidance active")
        RadarAppState.updateActiveDestination(plan.destination)
        RadarAppState.updateActiveRouteStepState(plan, 0)
        RadarAppState.updateNavStepPreview(
            NavStepPreview(
                instruction = "Turn right onto 5th Ave",
                roadName = "5th Ave",
                distanceMeters = 450,
                remainingMeters = 3800,
                remainingSeconds = 300,
                maneuverDirection = ManeuverDirection.RIGHT
            )
        )

        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    RadarHudCompanionShell(viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()

        // Renders with carSessionActive == false, defaults collapsed with +3 badge
        composeRule.onNodeWithTag("cockpit_next_turn_preview_card").assertIsDisplayed()
        composeRule.onNodeWithTag("cockpit_next_turn_upcoming_badge", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("+3", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("cockpit_next_turn_upcoming_drawer").fetchSemanticsNodes().size)

        // Instant Mute FAB sits cleanly at the bottom-right corner
        val rootBounds = composeRule.onNodeWithTag("main_content_pane").fetchSemanticsNode().boundsInRoot
        val fabBounds = composeRule.onNodeWithTag("instant_mute_fab").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(
            "INSTANT MUTE FAB must sit in bottom-right quadrant (fabCenterX=${fabBounds.center.x}, rootCenterX=${rootBounds.center.x})",
            fabBounds.center.x > rootBounds.center.x && fabBounds.center.y > rootBounds.center.y
        )

        // Expand drawer -> 3 upcoming steps shown
        composeRule.onNodeWithTag("cockpit_next_turn_expand_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cockpit_next_turn_upcoming_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("cockpit_upcoming_step_row_2").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("cockpit_upcoming_step_row_3").fetchSemanticsNodes().size)

        // Switch Cockpit Upcoming Steps to 4 -> 4 upcoming steps shown
        store.saveSettings(RadarAppState.settings.value.copy(cockpitUpcomingStepsCount = 4))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("+4", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("cockpit_upcoming_step_row_3").assertIsDisplayed()

        // Switching to STANDARD mode defaults drawer back to collapsed
        store.switchDriverMode(DriverMode.STANDARD)
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("cockpit_next_turn_upcoming_drawer").fetchSemanticsNodes().size)
    }

    @Test
    fun item3_settingsStandardMode_formatsNumericStrings_showsPrimarySliders_hidesCorridorAndSpeedTriggers_andLocksHysteresis() = runBlocking {
        val store = SettingsStore(appContext)
        val enthusiast = RadarHudSettings(
            xKAutoMuteDelaySec = 12,
            kaMrcdOtherAutoMuteDelaySec = 18,
            lowSpeedQuietMph = 31,
            bsmSuppressionThreshold = 7,
            cityMaxMph = 42,
            highwayMinMph = 64,
            corridorWidthMeters = 55f,
            lookaheadMiles = 7.5f,
            alertThresholdMiles = 2.0f,
            sabrePollingIntervalSec = 12
        )
        store.saveSettings(enthusiast)
        store.switchDriverMode(DriverMode.STANDARD)
        store.saveSettings(
            DriverModeSilo.applySimplifiedAutoMuteToggle(
                DriverModeSilo.applySimplifiedLowSpeedQuietToggle(
                    RadarAppState.settings.value.copy(bsmFilterEnabled = true),
                    enabled = true
                ),
                enabled = true
            )
        )

        // Verify raw resource strings format cleanly without unresolved %1$d / %2$d tokens
        val lowSpeedFormatted = appContext.getString(R.string.settings_standard_low_speed_quiet_subtitle, 25)
        val bsmFormatted = appContext.getString(R.string.settings_standard_bsm_subtitle, 4, 3)
        val autoMuteFormatted = appContext.getString(R.string.settings_standard_auto_mute_subtitle, 4, 10)
        assertFalse(lowSpeedFormatted.contains("%1$"))
        assertFalse(bsmFormatted.contains("%1$") || bsmFormatted.contains("%2$"))
        assertFalse(autoMuteFormatted.contains("%1$") || autoMuteFormatted.contains("%2$"))

        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    SettingsScreen(
                        viewModel = viewModel,
                        isExpandedWidth = false,
                        onOpenDiagnostics = {},
                        onOpenCopilot = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Corridor Filters card & speed-trigger sliders are hidden in STANDARD mode
        assertEquals(0, composeRule.onAllNodesWithTag("section_corridor_filters").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("slider_r8_city_max_speed").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("slider_r8_highway_min_speed").fetchSemanticsNodes().size)

        // Expand Audio & Voice -> primary Auto-Mute slider is visible when toggled ON
        composeRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("section_audio_voice"))
        composeRule.onNodeWithTag("section_audio_voice").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("slider_auto_mute_xk"))
        composeRule.onNodeWithTag("slider_auto_mute_xk").assertIsDisplayed()

        // Expand Auto-Lockouts -> primary Low-Speed Quiet & BSM sliders visible when toggled ON, speed triggers remain hidden
        composeRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("section_lockouts"))
        composeRule.onNodeWithTag("section_lockouts").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("slider_low_speed_quiet"))
        composeRule.onNodeWithTag("slider_low_speed_quiet").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("slider_bsm_threshold"))
        composeRule.onNodeWithTag("slider_bsm_threshold").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("slider_r8_city_max_speed").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("slider_r8_highway_min_speed").fetchSemanticsNodes().size)

        // Verify STANDARD hysteresis: >= 55 mph (sustained 3s) -> Highway; <= 38 mph -> City
        val classifier = LocationDrivingModeClassifier(DrivingEnvironmentMode.CITY)
        val p1 = classifier.evaluate(
            roadName = null,
            roadUseTags = emptyList(),
            speedLimitMph = null,
            speedMph = 56.0,
            nowMs = 1_000L,
            driverMode = DriverMode.STANDARD,
            settings = RadarAppState.settings.value
        )
        assertEquals(DrivingEnvironmentMode.CITY, p1.mode)
        val p2 = classifier.evaluate(
            roadName = null,
            roadUseTags = emptyList(),
            speedLimitMph = null,
            speedMph = 56.0,
            nowMs = 4_100L,
            driverMode = DriverMode.STANDARD,
            settings = RadarAppState.settings.value
        )
        assertEquals(DrivingEnvironmentMode.HIGHWAY, p2.mode)
        val p3 = classifier.evaluate(
            roadName = null,
            roadUseTags = emptyList(),
            speedLimitMph = null,
            speedMph = 37.0,
            nowMs = 5_000L,
            driverMode = DriverMode.STANDARD,
            settings = RadarAppState.settings.value
        )
        assertEquals(DrivingEnvironmentMode.CITY, p3.mode)

        // Switching back to ENTHUSIAST restores untouched enthusiastProfile keys
        val restored = store.switchDriverMode(DriverMode.ENTHUSIAST)
        assertEquals(42, restored.cityMaxMph)
        assertEquals(64, restored.highwayMinMph)
        assertEquals(55f, restored.corridorWidthMeters, 0.01f)
        assertEquals(7.5f, restored.lookaheadMiles, 0.01f)
        assertEquals(2.0f, restored.alertThresholdMiles, 0.01f)
        assertEquals(12, restored.sabrePollingIntervalSec)
        assertEquals(12, restored.xKAutoMuteDelaySec)
        assertEquals(18, restored.kaMrcdOtherAutoMuteDelaySec)
        assertEquals(31, restored.lowSpeedQuietMph)
        assertEquals(7, restored.bsmSuppressionThreshold)
    }

    @Test
    fun item4_daytimeContrastAndTruncation_fixesAcrossDevicesDiagnosticsAndCockpit() {
        val samplePackets = listOf(
            BleHexPacketEntry(
                id = 1L,
                timestampMs = 1_730_000_000_000L,
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = "6EB675AB",
                byteCount = 12,
                hexBytes = "31 2C 30 2C 4B 41",
                asciiPreview = "1,0,KA,F,6,34.702",
                parseSummary = "Ka 34.702 GHz Front 6/8",
                isParserMatch = true
            )
        )

        var stage by mutableIntStateOf(0)
        val carPt = LatLngPoint(40.7500, -73.9900)
        val alert = RoadAlert(
            id = "waze_sync_1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Speed trap",
            lat = 40.7572, // ~0.5 mi north
            lng = -73.9900,
            timestampSec = 1000L,
            distanceMiles = 1.9, // intentionally stale to test synchronization
            roadName = "I-280"
        )
        val loc = Location("gps").apply {
            latitude = carPt.lat
            longitude = carPt.lng
        }
        val resolved = ActiveThreatResolver.resolve(
            carPoint = carPt,
            carHeadingDeg = 0.0,
            activeRadar = null,
            aheadAlerts = listOf(alert),
            dismissedAlertIds = emptySet(),
            dismissedHotspotIds = emptySet(),
            trafficIncidents = emptyList(),
            upcomingHotspot = null,
            clusters = emptyList(),
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            routePoints = emptyList(),
            speedMph = 50.0,
            speedLimitMph = 55,
            alertThresholdMiles = 2.0,
            settings = RadarHudSettings(appThemeMode = AppThemeMode.DAY, riskScoreEnabled = true)
        )
        RadarAppState.updateSettings(RadarHudSettings(appThemeMode = AppThemeMode.DAY, riskScoreEnabled = true))
        RadarAppState.updateLocation(loc)
        RadarAppState.updateSabreAlerts(listOf(alert), listOf(alert), FilterMode.CRUISE_CONE)
        RadarAppState.updateActiveThreatUiState(resolved)

        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.DAY) {
                when (stage) {
                    0 -> Box(modifier = Modifier.size(411.dp, 860.dp)) {
                        DiagnosticsContent(
                            entries = samplePackets,
                            totalCaptured = 1L,
                            isPaused = false,
                            unidenState = UnidenConnectionState.Disconnected,
                            telemetryStats = com.example.state.TelemetryStats(),
                            isScanningBle = false,
                            r8Muted = false,
                            onNavigateBack = {},
                            onTogglePause = {},
                            onClear = {},
                            onExportText = { "" },
                            onSendMuteTx = {},
                            onSendMarkTx = {},
                            onToggleScanBle = {},
                            initialBleConsoleExpanded = true
                        )
                    }
                    1 -> Box(modifier = Modifier.size(411.dp, 420.dp)) {
                        BleRawPacketConsoleCard(
                            entries = samplePackets,
                            totalCaptured = 1L,
                            isPaused = false,
                            onTogglePause = {},
                            onClear = {},
                            onExportText = { "" }
                        )
                    }
                    else -> Box(modifier = Modifier.size(411.dp, 860.dp)) {
                        CockpitScreen(
                            viewModel = viewModel,
                            isExpandedWidth = false,
                            onOpenDevicesTab = {},
                            onOpenNavigateTab = {},
                            onOpenDiagnostics = {}
                        )
                    }
                }
            }
        }

        // Stage 0: Daytime DiagnosticsContent renders cleanly
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Diagnostics").assertIsDisplayed()
        composeRule.onNodeWithText("Radar BLE Hex & SABRE v1.2 IPC Trace").assertIsDisplayed()

        // Stage 1: Daytime BleRawPacketConsoleCard in DevicesScreen
        composeRule.runOnUiThread { stage = 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Radar Raw BLE Hex Log").assertIsDisplayed()

        // Stage 2: Cockpit Daytime: Ahead on My Road, NO DETECTOR, single-line ENFORCEMENT RISK, synchronized alert distance
        composeRule.runOnUiThread { stage = 2 }
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("cockpit_scan_detector_chip"))
        composeRule.onNodeWithText("NO DETECTOR", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("enforcement_risk_card"))
        val riskLabelNode = composeRule.onNodeWithText("ENFORCEMENT RISK", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(riskLabelNode.fetchSemanticsNode().boundsInRoot.height < 80f)

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("cockpit_ahead_header_row"))
        composeRule.onNodeWithText("Ahead on My Road").assertIsDisplayed()

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("road_alert_card_waze_sync_1"))
        val syncedDistance = resolved.primaryThreat?.formattedDistance!!
        assertEquals(2, composeRule.onAllNodesWithText(syncedDistance, substring = true).fetchSemanticsNodes().size.coerceAtMost(2))
        assertTrue(
            "Stale 1.9 mi distance must be synchronized to $syncedDistance",
            composeRule.onAllNodesWithText("1.9 mi").fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun item5_versionBump52_andCrossPhaseRegressionGuard() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(63, BuildConfig.VERSION_CODE)
        assertEquals("63.9.9.5", BuildConfig.VERSION_NAME)

        // AboutScreen & Diagnostics Full System Snapshot reflect 63.9.9.5 dynamically
        val snapshotReport = buildDiagnosticsSystemSnapshot(context = appContext).formatFullSystemSnapshotReport()
        assertTrue(snapshotReport.contains("63.9.9.5"))
        assertTrue(snapshotReport.contains("Build 63"))

        var stage by mutableIntStateOf(0)
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    if (stage == 0) {
                        AboutScreen(isExpandedWidth = false)
                    } else {
                        NavigateScreen(viewModel = viewModel, isExpandedWidth = false)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("v63.9.9.5 (Build 63)").assertIsDisplayed()

        // NavigateScreen composes cleanly
        composeRule.runOnUiThread { stage = 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("navigate_screen_root").assertIsDisplayed()

        // Phase 6 7-tap Diagnostics unlock intact
        val tracker = VersionTapTracker()
        repeat(6) { tracker.registerTap(false, 1000L + it * 100L) }
        assertTrue(tracker.registerTap(false, 1700L).unlockedNow)
    }
}
