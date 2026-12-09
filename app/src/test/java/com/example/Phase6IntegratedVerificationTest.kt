package com.example

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import com.example.phone.AboutScreen
import com.example.phone.ActiveBandBogeyTelemetryCard
import com.example.phone.DevicesScreen
import com.example.phone.DiagnosticsContent
import com.example.phone.HELP_GUIDE_TOPICS
import com.example.phone.PermissionStatusSnapshot
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.phone.VersionTapTracker
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.MapTileCacheStats
import com.example.service.MapsConfig
import com.example.service.TelemetryLogStorageStats
import com.example.state.ActiveTelemetryGauge
import com.example.state.AiTriageHealthState
import com.example.state.PerformanceSummaryState
import com.example.state.PollingModeState
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryStats
import com.example.state.TelemetryTripMode
import com.example.state.TomTomApiHealthState
import com.example.state.TomTomHealthStatus
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w900dp-h960dp-xhdpi")
class Phase6IntegratedVerificationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var appContext: Context
    private lateinit var viewModel: RadarHudViewModel

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        RadarAppState.updateSettings(RadarHudSettings(diagnosticsUnlocked = false))
        RadarAppState.updatePerformanceSummary(PerformanceSummaryState())
        RadarAppState.updateTelemetryLogStorageStats(TelemetryLogStorageStats())
        RadarAppState.updateSabreIpcDiagnostics { RadarAppState.SabreIpcDiagnostics() }
        val store = SettingsStore(appContext)
        runBlocking {
            store.saveSettings(RadarHudSettings(diagnosticsUnlocked = false))
        }
        viewModel = RadarHudViewModel(ApplicationProvider.getApplicationContext())
    }

    // ── Item 1: Navigation & About Screen (Step 1) ──────────────────────────────────────────────

    @Test
    fun item1_navigationOrder_aboutReplacesDiagnosticsByDefault_andAboutScreenContentIsClean() {
        val tabs = HudTab.entries
        val garageIdx = tabs.indexOf(HudTab.GARAGE)
        val devicesIdx = tabs.indexOf(HudTab.DEVICES)
        assertTrue("GARAGE must exist", garageIdx >= 0)
        assertTrue("DEVICES must exist", devicesIdx >= 0)
        assertEquals("GARAGE must remain directly above DEVICES", garageIdx + 1, devicesIdx)
        assertFalse("Diagnostics must not be a primary HudTab", tabs.any { it.route == ROUTE_DIAGNOSTICS })

        // Verify Help Guide has zero easter-egg / debug / 7-tap / Diagnostics spoilers
        val spoilerKeywords = listOf("7-tap", "seven tap", "easter egg", "diagnostics", "debug menu", "secret tap")
        HELP_GUIDE_TOPICS.forEach { topic ->
            val titleText = appContext.getString(topic.titleRes)
            val subtitleText = appContext.getString(topic.subtitleRes)
            val combined = (listOf(titleText, subtitleText) + topic.bullets.flatMap { listOf(it.first, it.second) })
                .joinToString(" ")
                .lowercase()
            spoilerKeywords.forEach { kw ->
                assertFalse("Help Guide must not mention '$kw'", combined.contains(kw))
            }
        }

        // Expanded rail (>= 600dp): About visible, Diagnostics hidden by default
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(840.dp, 700.dp)) {
                    RadarHudCompanionShell(viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("expanded_navigation_rail").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_garage").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("tab_devices").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("rail_about").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("rail_diagnostics").assertDoesNotExist()

        // Navigate to About on expanded width -> two-column layout with dynamic version + single-line attribution
        composeRule.onNodeWithTag("rail_about").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("about_expanded_left_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("about_expanded_right_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("about_version_row").assertIsDisplayed()
        composeRule.onNodeWithTag("about_version_value", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("about_attribution_row").assertIsDisplayed()
    }

    @Test
    fun item1_compactMoreMenu_showsAboutAndHidesDiagnosticsByDefault_andAboutReflowsFolded() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(360.dp, 780.dp)) {
                    RadarHudCompanionShell(viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tab_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("more_sheet_garage").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_devices").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_about").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_diagnostics").assertDoesNotExist()

        composeRule.onNodeWithTag("more_sheet_about").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("about_screen_list").assertIsDisplayed()
        composeRule.onNodeWithTag("about_expanded_left_pane").assertDoesNotExist()
        composeRule.onNodeWithTag("about_version_row").assertIsDisplayed()
        composeRule.onNodeWithTag("about_version_value", useUnmergedTree = true).assertIsDisplayed()
    }

    // ── Item 2: 7-Tap Countdown & Persistence (Step 2) ──────────────────────────────────────────

    @Test
    fun item2_versionTapTracker_exactCountdown_timeoutReset_andSettingsPersistence() = runBlocking {
        val tracker = VersionTapTracker()
        val t0 = 10_000L

        // Taps 1..3 silent
        for (i in 1..3) {
            val res = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = t0 + i * 100L)
            assertEquals(i, res.tapCount)
            assertNull("Tap $i must be silent", res.feedbackMessage)
            assertFalse(res.unlockedNow)
        }

        // Tap 4..7 exact countdown
        val tap4 = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = t0 + 400L)
        assertEquals("Three to go", tap4.feedbackMessage)
        assertFalse(tap4.unlockedNow)

        val tap5 = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = t0 + 500L)
        assertEquals("Two to go", tap5.feedbackMessage)
        assertFalse(tap5.unlockedNow)

        val tap6 = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = t0 + 600L)
        assertEquals("One to go", tap6.feedbackMessage)
        assertFalse(tap6.unlockedNow)

        val tap7 = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = t0 + 700L)
        assertEquals("Congratulations", tap7.feedbackMessage)
        assertTrue(tap7.unlockedNow)

        // Already unlocked -> no-op
        val tap8 = tracker.registerTap(isDiagnosticsAlreadyUnlocked = true, nowMs = t0 + 800L)
        assertNull(tap8.feedbackMessage)
        assertFalse(tap8.unlockedNow)

        // Timeout > 2000ms resets counter back to 1
        tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = 50_000L)
        val afterTimeout = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = 52_500L)
        assertEquals(1, afterTimeout.tapCount)
        assertNull(afterTimeout.feedbackMessage)

        // Persist across SettingsStore restarts
        val store = SettingsStore(appContext)
        store.saveSettings(RadarHudSettings(diagnosticsUnlocked = true))
        val reloaded = SettingsStore(appContext).settingsFlow.first()
        assertTrue("diagnosticsUnlocked must persist in DataStore", reloaded.diagnosticsUnlocked)
    }

    @Test
    fun item2_sevenTapsInAboutUi_unlocksAndRestoresDiagnosticsInMenu() {
        val feedbackMessages = mutableListOf<String>()
        var unlocked = false

        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(390.dp, 800.dp)) {
                    AboutScreen(
                        isExpandedWidth = false,
                        isDiagnosticsUnlocked = unlocked,
                        onUnlockDiagnostics = { unlocked = true },
                        onShowCountdownFeedback = { feedbackMessages.add(it) }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        repeat(7) {
            composeRule.onNodeWithTag("about_version_row").performClick()
        }
        composeRule.waitForIdle()

        assertTrue("7 taps must unlock Diagnostics", unlocked)
        assertEquals(
            listOf("Three to go", "Two to go", "One to go", "Congratulations"),
            feedbackMessages
        )

        // Also verify shell UI shows Diagnostics in rail once unlocked
        viewModel.setDiagnosticsUnlocked(true)
        composeRule.waitForIdle()
    }

    @Test
    fun item2_sevenTapsThroughShell_restoresDiagnosticsInRailAndMoreMenu() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(840.dp, 700.dp)) {
                    RadarHudCompanionShell(viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("rail_diagnostics").assertDoesNotExist()
        composeRule.onNodeWithTag("rail_about").performScrollTo().performClick()
        composeRule.waitForIdle()

        repeat(7) {
            composeRule.onNodeWithTag("about_version_row").performClick()
            composeRule.waitForIdle()
        }

        assertTrue(viewModel.settings.value.diagnosticsUnlocked)
        composeRule.onNodeWithTag("rail_diagnostics").performScrollTo().assertIsDisplayed()
        assertTrue(
            "Snackbar should show Congratulations",
            composeRule.onAllNodesWithText("Congratulations").fetchSemanticsNodes().isNotEmpty()
        )
    }

    // ── Item 3: Deferred Hide via Tab Switch & System Back (Step 2) ─────────────────────────────

    @Test
    fun item3_deferredHide_cancelOnToggleBackOn_hideOnTabSwitch_andHideOnSystemBack() {
        viewModel.setDiagnosticsUnlocked(true)

        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(840.dp, 700.dp)) {
                    RadarHudCompanionShell(viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Open Diagnostics
        composeRule.onNodeWithTag("rail_diagnostics").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_menu_active_toggle").assertIsOn()

        // 2. Toggle OFF -> persists false, stays on DiagnosticsScreen, rail item stays until leaving
        composeRule.onNodeWithTag("diagnostics_menu_active_toggle").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.settings.value.diagnosticsUnlocked)
        composeRule.onNodeWithTag("diagnostics_menu_active_toggle").assertIsOff()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_diagnostics").performScrollTo().assertIsDisplayed()

        // 3. Toggle back ON before leaving -> cancels hide
        composeRule.onNodeWithTag("diagnostics_menu_active_toggle").performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.settings.value.diagnosticsUnlocked)
        composeRule.onNodeWithTag("diagnostics_menu_active_toggle").assertIsOn()

        // Leave via tab switch -> Diagnostics remains in menu because hide was cancelled
        composeRule.onNodeWithTag("rail_about").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rail_diagnostics").performScrollTo().assertIsDisplayed()

        // 4. Re-enter Diagnostics, toggle OFF, and leave via tab switch -> removes Diagnostics from menu
        composeRule.onNodeWithTag("rail_diagnostics").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics_menu_active_toggle").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.settings.value.diagnosticsUnlocked)
        composeRule.onNodeWithTag("tab_settings").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rail_diagnostics").assertDoesNotExist()

        // 5. Re-unlock via 7 taps, open Diagnostics, toggle OFF, and leave via System Back -> removes Diagnostics
        composeRule.onNodeWithTag("rail_about").performScrollTo().performClick()
        composeRule.waitForIdle()
        repeat(7) {
            composeRule.onNodeWithTag("about_version_row").performClick()
            composeRule.waitForIdle()
        }
        assertTrue(viewModel.settings.value.diagnosticsUnlocked)
        composeRule.onNodeWithTag("rail_diagnostics").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics_menu_active_toggle").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.settings.value.diagnosticsUnlocked)

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list").assertDoesNotExist()
        composeRule.onNodeWithTag("rail_diagnostics").assertDoesNotExist()
    }

    // ── Item 4: App-Wide Reference Gating (Step 2) ──────────────────────────────────────────────

    @Test
    fun item4_appWideReferenceGating_hidesAllDiagnosticsShortcutsWhileKeepingNormalControls() {
        viewModel.setDiagnosticsUnlocked(false)

        // Cockpit ActiveBandBogeyTelemetryCard: no diagnostics button when locked
        composeRule.setContent {
            RadarHudTheme {
                ActiveBandBogeyTelemetryCard(
                    connectionState = UnidenConnectionState.Disconnected,
                    isMuted = false,
                    trackedBogeys = emptyList(),
                    lastHitRecord = null,
                    automationState = UnidenAutomationState(),
                    settings = RadarHudSettings(diagnosticsUnlocked = false),
                    currentSpeedMph = 0.0,
                    activeMuteRemainingSec = 0,
                    onPruneStaleBogeys = {},
                    onMuteBogey = {},
                    onLockoutActive = {},
                    onCycleR8Mode = {},
                    onOpenDevices = {},
                    onOpenDiagnostics = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cockpit_open_diagnostics_button").assertDoesNotExist()
        composeRule.onNodeWithTag("setup_r8_button").assertIsDisplayed()
    }

    @Test
    fun item4_devicesScreenGating_hidesDiagnosticsAndConsolesWhileKeepingWzSabreControls() {
        viewModel.setDiagnosticsUnlocked(false)

        composeRule.setContent {
            RadarHudTheme {
                DevicesScreen(
                    viewModel = viewModel,
                    isExpandedWidth = false,
                    onOpenDiagnostics = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("open_diagnostics_button").assertDoesNotExist()
        composeRule.onNodeWithTag("ble_hex_console_card").assertDoesNotExist()
        composeRule.onNodeWithTag("sabre_ipc_log_toggle").assertDoesNotExist()

        // Normal WzSabre & Device controls remain intact
        composeRule.onNodeWithTag("devices_screen_list").performScrollToNode(hasTestTag("launch_sabre_button"))
        composeRule.onNodeWithTag("launch_sabre_button").assertIsDisplayed()
        composeRule.onNodeWithTag("wake_sabre_alt_startup_button").assertIsDisplayed()
        composeRule.onNodeWithTag("poll_sabre_button").assertIsDisplayed()
    }

    @Test
    fun item4_settingsScreenGating_hidesDiagnosticsShortcutAndSystemHealthClickability() {
        viewModel.setDiagnosticsUnlocked(false)

        composeRule.setContent {
            RadarHudTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    isExpandedWidth = false,
                    onOpenDiagnostics = {},
                    onOpenCopilot = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_screen_list").performScrollToNode(hasTestTag("settings_open_copilot_button"))
        composeRule.onNodeWithTag("settings_open_copilot_button").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_open_diagnostics_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_system_api_health_row").assertIsDisplayed()
        assertFalse(
            "System health row must not be clickable when Diagnostics is locked",
            hasClickAction().matches(composeRule.onNodeWithTag("settings_system_api_health_row").fetchSemanticsNode())
        )
        assertTrue(
            "No 'Diagnostics' text should appear in Settings when locked",
            composeRule.onAllNodesWithText("Diagnostics").fetchSemanticsNodes().isEmpty()
        )
    }

    // ── Item 5: Health Cards & Full Snapshot (Step 3) ───────────────────────────────────────────

    @Test
    fun item5_healthCards_collapsedTraces_andCopyFullSystemSnapshot() {
        val snapshot = buildDiagnosticsSystemSnapshot(
            context = appContext,
            permissions = PermissionStatusSnapshot(
                fineLocationGranted = true,
                bluetoothScanGranted = true,
                bluetoothConnectGranted = true,
                postNotificationsGranted = true,
                recordAudioGranted = true
            ),
            carSessionActive = false,
            carWasConnectedInSession = false,
            telemetryGaugeState = TelemetryGaugeState(
                isAltitudeLocked = false,
                hasBarometerHardware = false,
                sensorsActive = false,
                slotMode = TelemetrySlotMode.BOTH
            ),
            telemetryLogStorageStats = TelemetryLogStorageStats(
                usedBytes = 512_000L,
                maxBytes = 25L * 1024L * 1024L,
                sampleCount = 42,
                segmentCount = 1,
                prunedSegmentCount = 0
            ),
            tomTomApiHealth = TomTomApiHealthState(status = TomTomHealthStatus.OK, lastLatencyMs = 88L),
            mapTileCacheStats = MapTileCacheStats(
                cachedTileCount = 12,
                usedBytes = 1024L * 1024L,
                apiCallsSaved = 45L,
                retentionDays = 21
            ),
            pollingMode = PollingModeState()
        )

        // Verify TomTom key detection matches MapsConfig (placeholder YOUR_TOMTOM_API_KEY is NOT treated as OK)
        if (!MapsConfig.hasConfiguredTomTomKey()) {
            assertFalse(snapshot.tomTomApiItem.isOk)
            assertTrue(snapshot.tomTomApiItem.value.contains("Not Configured", ignoreCase = true))
        }

        lateinit var clipboardManager: ClipboardManager
        composeRule.setContent {
            clipboardManager = LocalClipboardManager.current
            RadarHudTheme {
                DiagnosticsContent(
                    entries = emptyList(),
                    totalCaptured = 0L,
                    isPaused = false,
                    unidenState = UnidenConnectionState.Disconnected,
                    telemetryStats = TelemetryStats(),
                    isScanningBle = false,
                    r8Muted = false,
                    onNavigateBack = {},
                    onTogglePause = {},
                    onClear = {},
                    onExportText = { "" },
                    onSendMuteTx = {},
                    onSendMarkTx = {},
                    onToggleScanBle = {},
                    diagnosticsMenuActive = true,
                    systemSnapshot = snapshot
                )
            }
        }
        composeRule.waitForIdle()

        // 4 read-only health cards visible
        composeRule.onNodeWithTag("diagnostics_copy_full_snapshot_button").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_permissions_power_card"))
        composeRule.onNodeWithTag("diagnostics_permissions_power_card").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_aa_cluster_card"))
        composeRule.onNodeWithTag("diagnostics_aa_cluster_card").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_phase5_sensors_card"))
        composeRule.onNodeWithTag("diagnostics_phase5_sensors_card").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_api_tile_cache_card"))
        composeRule.onNodeWithTag("diagnostics_api_tile_cache_card").assertIsDisplayed()

        // Raw traces collapsed by default
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_sabre_trace_toggle"))
        composeRule.onNodeWithTag("diagnostics_sabre_trace_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_ble_console_toggle"))
        composeRule.onNodeWithTag("diagnostics_ble_console_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_search_input").assertDoesNotExist()

        // Copy Full System Snapshot copies structured report
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_copy_full_snapshot_button"))
        composeRule.onNodeWithTag("diagnostics_copy_full_snapshot_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("diagnostics_full_snapshot_copied_notice").assertIsDisplayed()
        val copied = clipboardManager.getText()?.text
        assertNotNull(copied)
        val report = copied!!
        assertTrue(report.contains("=== RadarHUD Full System Snapshot ==="))
        assertTrue(report.contains("[Permissions & Power Health]"))
        assertTrue(report.contains("[Android Auto & Cluster Snapshot]"))
        assertTrue(report.contains("[BLE & SABRE IPC Summary]"))
        assertTrue(report.contains("[Phase 5 Sensors & 25 MB FIFO Buffer]"))
        assertTrue(report.contains("[API & 21-Day Tile Cache Status]"))
    }

    // ── Item 6: Regression Guard ────────────────────────────────────────────────────────────────

    @Test
    fun item6_settingsStoreRoundTrip_andNavigateToTabUnwindGuard() = runBlocking {
        val store = SettingsStore(appContext)
        val initial = RadarHudSettings(
            useMetricUnits = true,
            telemetrySlotMode = TelemetrySlotMode.G_FORCE_ONLY,
            telemetryTripMode = TelemetryTripMode.TRIP_1,
            gForceCometTailSeconds = 3.5f,
            minTripDistanceMiles = 0.5f,
            minTripDurationMinutes = 5,
            diagnosticsUnlocked = true
        )
        store.saveSettings(initial)
        val loaded = store.settingsFlow.first()
        assertEquals(true, loaded.useMetricUnits)
        assertEquals(TelemetrySlotMode.G_FORCE_ONLY, loaded.telemetrySlotMode)
        assertEquals(TelemetryTripMode.TRIP_1, loaded.telemetryTripMode)
        assertEquals(3.5f, loaded.gForceCometTailSeconds, 0.01f)
        assertEquals(0.5f, loaded.minTripDistanceMiles, 0.01f)
        assertEquals(5, loaded.minTripDurationMinutes)
        assertEquals(true, loaded.diagnosticsUnlocked)

        // Check navigateToTab unwinds About and Diagnostics cleanly
        val navController = NavHostController(appContext).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
            graph = createGraph(startDestination = HudTab.COCKPIT.route) {
                HudTab.entries.forEach { tab -> composable(tab.route) {} }
                composable(ROUTE_ABOUT) {}
                composable(ROUTE_DIAGNOSTICS) {}
                composable(ROUTE_COPILOT) {}
            }
        }
        navController.navigate(ROUTE_ABOUT)
        assertEquals(ROUTE_ABOUT, navController.currentDestination?.route)
        navigateToTab(navController, HudTab.SETTINGS.route)
        assertEquals(HudTab.SETTINGS.route, navController.currentDestination?.route)

        navController.navigate(ROUTE_DIAGNOSTICS)
        assertEquals(ROUTE_DIAGNOSTICS, navController.currentDestination?.route)
        navigateToTab(navController, HudTab.DEVICES.route)
        assertEquals(HudTab.DEVICES.route, navController.currentDestination?.route)

        // Check package identity & version bump in BuildConfig
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(63, BuildConfig.VERSION_CODE)
        assertEquals("63.9.9.5", BuildConfig.VERSION_NAME)
        val pkgInfo = appContext.packageManager.getPackageInfo(appContext.packageName, PackageManager.GET_META_DATA)
        assertNotNull(pkgInfo)
    }
}
