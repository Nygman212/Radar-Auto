package com.example

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.location.Location
import android.view.View
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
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
import com.example.audio.AlertAudioManager
import com.example.auto.AutoRightActionRailView
import com.example.auto.AutoViewportMetrics
import com.example.auto.DrivingSessionPanelView
import com.example.auto.HudSpeedRadarGaugeView
import com.example.auto.RadarNavScreen
import com.example.auto.TurnManeuverHudView
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.lockout.LockoutEngine
import com.example.phone.AboutScreen
import com.example.phone.CockpitScreen
import com.example.phone.HELP_GUIDE_TOPICS
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.phone.VersionTapTracker
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.PerformanceTelemetryEngine
import com.example.service.TelemetryLogRepository
import com.example.service.TelemetryLogSample
import com.example.service.TelemetryTripPeakMetadata
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatSource
import com.example.state.ActiveThreatUiState
import com.example.state.ActiveTripTelemetry
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.PerformanceSummaryState
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SettingsStore
import com.example.state.StandaloneLockoutCue
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripMode
import com.example.state.UnidenAlert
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
class Phase7IntegratedVerificationTest {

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
        RadarAppState.updateActiveStandaloneLockoutCue(null)
        RadarAppState.setR8Muted(false)
        RadarAppState.cancelInstantMute()
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = 0.0,
            speedLimitMph = 55,
            snapshot = RadarAppState.speedSourceSnapshot.value
        )
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
        RadarAppState.updatePerformanceSummary(PerformanceSummaryState())
        RadarAppState.updateDriverModeState(DriverModeProfilesState())
        val baselineSettings = RadarHudSettings(diagnosticsUnlocked = false)
        RadarAppState.updateSettings(baselineSettings)
        val store = SettingsStore(appContext)
        runBlocking {
            store.switchDriverMode(DriverMode.ENTHUSIAST)
            store.saveSettings(baselineSettings)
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
        RadarAppState.updateActiveStandaloneLockoutCue(null)
        RadarAppState.setR8Muted(false)
        RadarAppState.cancelInstantMute()
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = 0.0,
            speedLimitMph = 55,
            snapshot = RadarAppState.speedSourceSnapshot.value
        )
    }

    // ── Item 1: Mode Silo, Snapshots, Passenger Gate & Phase 6 Hooks ─────────────────────────────

    @Test
    fun item1_v34UpgradeDefaultsToEnthusiast_standardDefaultsGaugeNone_andSnapshotsPersistAcrossRestarts() = runBlocking {
        // Fresh/upgraded v34 store without active_driver_mode key defaults to ENTHUSIAST
        val store1 = SettingsStore(appContext)
        val initialState = store1.getDriverModeState()
        assertEquals(DriverMode.ENTHUSIAST, initialState.activeMode)
        assertEquals(TelemetrySlotMode.NONE, initialState.standardProfile.telemetrySlotMode)
        assertEquals(TelemetrySlotMode.BOTH, initialState.enthusiastProfile.telemetrySlotMode)

        // Fine-tune Enthusiast values
        val fineTunedEnthusiast = initialState.enthusiastProfile.copy(
            xKAutoMuteDelaySec = 14,
            kaMrcdOtherAutoMuteDelaySec = 17,
            lowSpeedQuietMph = 33,
            telemetrySlotMode = TelemetrySlotMode.G_FORCE_ONLY,
            showHeatmapLayer = false,
            bsmSuppressionThreshold = 6
        )
        store1.saveSettings(fineTunedEnthusiast)

        // Switch to STANDARD and tweak simplified settings
        val loadedStandard = store1.switchDriverMode(DriverMode.STANDARD)
        assertEquals(TelemetrySlotMode.NONE, loadedStandard.telemetrySlotMode)
        val modifiedStandard = DriverModeSilo.applySimplifiedAutoMuteToggle(loadedStandard, enabled = true)
            .copy(
                ttsEnabled = false,
                telemetrySlotMode = TelemetrySlotMode.ALTIMETER_ONLY
            )
        store1.saveSettings(modifiedStandard)

        // Re-create a fresh SettingsStore instance to verify DataStore persistence across restarts
        val store2 = SettingsStore(appContext)
        val persistedState = store2.getDriverModeState()
        assertEquals(DriverMode.STANDARD, persistedState.activeMode)
        assertEquals(false, persistedState.standardProfile.ttsEnabled)
        assertEquals(TelemetrySlotMode.ALTIMETER_ONLY, persistedState.standardProfile.telemetrySlotMode)
        assertEquals(DriverModeSilo.DEFAULT_STANDARD_XK_AUTO_MUTE_SEC, persistedState.standardProfile.xKAutoMuteDelaySec)
        // Enthusiast fine-tuned values remain intact while in STANDARD mode
        assertEquals(14, persistedState.enthusiastProfile.xKAutoMuteDelaySec)
        assertEquals(17, persistedState.enthusiastProfile.kaMrcdOtherAutoMuteDelaySec)
        assertEquals(33, persistedState.enthusiastProfile.lowSpeedQuietMph)
        assertEquals(TelemetrySlotMode.G_FORCE_ONLY, persistedState.enthusiastProfile.telemetrySlotMode)
        assertFalse(persistedState.enthusiastProfile.showHeatmapLayer)
        assertEquals(6, persistedState.enthusiastProfile.bsmSuppressionThreshold)

        // Switching back to ENTHUSIAST restores all fine-tuned values and keeps STANDARD edits intact
        val restoredEnthusiast = store2.switchDriverMode(DriverMode.ENTHUSIAST)
        assertEquals(14, restoredEnthusiast.xKAutoMuteDelaySec)
        assertEquals(17, restoredEnthusiast.kaMrcdOtherAutoMuteDelaySec)
        assertEquals(33, restoredEnthusiast.lowSpeedQuietMph)
        assertEquals(TelemetrySlotMode.G_FORCE_ONLY, restoredEnthusiast.telemetrySlotMode)
        assertFalse(restoredEnthusiast.showHeatmapLayer)
        assertEquals(6, restoredEnthusiast.bsmSuppressionThreshold)

        val stateAfterSwitchBack = store2.getDriverModeState()
        assertEquals(DriverMode.ENTHUSIAST, stateAfterSwitchBack.activeMode)
        assertEquals(false, stateAfterSwitchBack.standardProfile.ttsEnabled)
        assertEquals(TelemetrySlotMode.ALTIMETER_ONLY, stateAfterSwitchBack.standardProfile.telemetrySlotMode)
    }

    @Test
    fun item1_settingsModeSelectorPlacement_andPassengerGateAbove5Mph() {
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = 42.0,
            speedLimitMph = 55,
            snapshot = RadarAppState.speedSourceSnapshot.value
        )
        viewModel.clearPassengerOverride()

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

        val vehicleBounds = composeRule.onNodeWithTag("settings_vehicle_context_card")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val modeCardBounds = composeRule.onNodeWithTag("settings_driver_mode_card")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Driver Mode selector card must sit directly below the read-only active-vehicle summary card",
            modeCardBounds.top >= vehicleBounds.bottom
        )
        composeRule.onNodeWithTag("settings_driver_mode_motion_banner").assertIsDisplayed()

        // Tapping Standard above 5 mph must show "I'm a Passenger" dialog and NOT switch until confirmed
        composeRule.onNodeWithTag("settings_driver_mode_standard").performClick()
        composeRule.waitForIdle()
        assertEquals(DriverMode.ENTHUSIAST, RadarAppState.driverMode.value)
        composeRule.onNodeWithTag("garage_dialog_confirm_passenger_button").assertIsDisplayed()

        // Confirming passenger override switches to STANDARD
        composeRule.onNodeWithTag("garage_dialog_confirm_passenger_button").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { }
        assertEquals(DriverMode.STANDARD, RadarAppState.driverMode.value)
    }

    @Test
    fun item1_diagnosticsSnapshotIncludesDriverMode_andAboutScreenCoversPhase7WithoutDiagnosticsSpoilers() {
        val enthusiastSnapshot = buildDiagnosticsSystemSnapshot(
            context = appContext,
            driverMode = DriverMode.ENTHUSIAST
        )
        assertTrue(
            enthusiastSnapshot.formatFullSystemSnapshotReport().contains("Driver Mode: ENTHUSIAST")
        )
        val standardSnapshot = buildDiagnosticsSystemSnapshot(
            context = appContext,
            driverMode = DriverMode.STANDARD
        )
        assertTrue(
            standardSnapshot.formatFullSystemSnapshotReport().contains("Driver Mode: STANDARD")
        )

        // All Help Guide topics must avoid Diagnostics or 7-tap unlock spoilers
        val spoilerKeywords = listOf("7-tap", "seven tap", "easter egg", "diagnostics", "debug menu", "secret tap")
        HELP_GUIDE_TOPICS.forEach { topic ->
            val combined = (listOf(
                appContext.getString(topic.titleRes),
                appContext.getString(topic.subtitleRes)
            ) + topic.bullets.flatMap { listOf(it.first, it.second) })
                .joinToString(" ")
                .lowercase()
            spoilerKeywords.forEach { kw ->
                assertFalse("About Help Guide topic ${topic.key} must not mention '$kw'", combined.contains(kw))
            }
        }

        // Compose AboutScreen -> Co-Pilot card present, all topics start collapsed, Settings mentions Standard vs Enthusiast
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    AboutScreen(isExpandedWidth = false)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("about_screen_list")
            .performScrollToNode(hasTestTag("about_help_card_copilot"))
        composeRule.onNodeWithTag("about_help_card_copilot").assertIsDisplayed()
        assertEquals(
            "Co-Pilot topic must default to collapsed",
            0,
            composeRule.onAllNodesWithText("Live Drive Threat Briefs").fetchSemanticsNodes().size
        )
        assertEquals(
            "Settings topic must default to collapsed",
            0,
            composeRule.onAllNodesWithText("Driver Mode (Enthusiast vs. Standard)").fetchSemanticsNodes().size
        )

        // Expanding Settings topic shows Enthusiast vs. Standard explanation
        composeRule.onNodeWithTag("about_screen_list")
            .performScrollToNode(hasTestTag("about_help_card_settings"))
        composeRule.onNodeWithTag("about_help_card_settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Driver Mode (Enthusiast vs. Standard)").assertIsDisplayed()
    }

    // ── Item 2: Tiered Controls & Performance Tab Gating ─────────────────────────────────────────

    @Test
    fun item2_standardModeHidesAdvancedControlsWithoutWipingValues_andGatesPerformanceTabWithFifoIntact() = runBlocking {
        // Seed Enthusiast values + verify Performance policy
        val seededEnthusiast = RadarHudSettings(
            xKAutoMuteDelaySec = 11,
            kaMrcdOtherAutoMuteDelaySec = 13,
            lowSpeedQuietMph = 28,
            bsmSuppressionThreshold = 5,
            autoLockoutPassCount = 4,
            telemetrySlotMode = TelemetrySlotMode.BOTH
        )
        val store = SettingsStore(appContext)
        store.saveSettings(seededEnthusiast)
        assertTrue(DriverModeSilo.uiPolicyFor(DriverMode.ENTHUSIAST).showPerformanceTab)
        assertFalse(DriverModeSilo.uiPolicyFor(DriverMode.STANDARD).showPerformanceTab)
        assertFalse(DriverModeSilo.uiPolicyFor(DriverMode.STANDARD).showAdvancedTelemetryControls)
        assertFalse(DriverModeSilo.uiPolicyFor(DriverMode.STANDARD).showFullBsmManufacturerDrawerAndLockoutSliders)

        // Verify background PerformanceTelemetryEngine & 25 MB FIFO telemetry repository stay active regardless of mode
        store.switchDriverMode(DriverMode.STANDARD)
        val engine = PerformanceTelemetryEngine()
        val t0 = 1_700_000_000_000L
        engine.onSpeedSample(speedMph = 0.2, timestampMs = t0)
        engine.onSpeedSample(speedMph = 32.0, timestampMs = t0 + 1800L)
        val (_, perfSummary) = engine.onSpeedSample(speedMph = 61.0, timestampMs = t0 + 4200L)
        assertNotNull("Background Performance engine must keep recording in STANDARD mode", perfSummary.bestZeroTo60)

        val logDir = File(appContext.filesDir, "telemetry_logs_phase7_verify").apply { deleteRecursively() }
        val logRepo = TelemetryLogRepository(baseDir = logDir)
        try {
            logRepo.appendSampleSync(
                TelemetryLogSample(
                    timestamp = t0,
                    avgLongitudinalG = 0.25,
                    peakLongitudinalG = 0.65,
                    avgLateralG = 0.05,
                    peakLateralG = 0.12,
                    altitude = 120.0,
                    tripSlot = TelemetryTripMode.TRIP_1
                )
            )
            logRepo.saveTripPeakMetadataSync(
                TelemetryTripPeakMetadata.fromBucket(
                    TelemetryTripMode.TRIP_1,
                    TelemetryGaugeBucket(peakAccelG = 0.65, gSampleCount = 1)
                ),
                TelemetryTripPeakMetadata(TelemetryTripMode.TRIP_2)
            )
            assertTrue(logRepo.readSamplesSync().isNotEmpty())

            // Expanded rail (>= 600dp): Performance hidden in STANDARD, Diagnostics stays tied to diagnosticsUnlocked
            composeRule.setContent {
                RadarHudTheme {
                    Box(modifier = Modifier.size(840.dp, 720.dp)) {
                        RadarHudCompanionShell(viewModel = viewModel)
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("expanded_navigation_rail").assertIsDisplayed()
            assertEquals(0, composeRule.onAllNodesWithTag("tab_performance").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithTag("rail_diagnostics").fetchSemanticsNodes().size)

            // Switching back to ENTHUSIAST restores Performance without wiping Enthusiast fine-tuned values
            store.switchDriverMode(DriverMode.ENTHUSIAST)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tab_performance").performScrollTo().assertIsDisplayed()
            assertEquals(11, RadarAppState.settings.value.xKAutoMuteDelaySec)
            assertEquals(5, RadarAppState.settings.value.bsmSuppressionThreshold)

            // Navigate onto Performance in ENTHUSIAST, then switch to STANDARD -> back-stack pops back to Cockpit
            composeRule.onNodeWithTag("tab_performance").performScrollTo().performClick()
            composeRule.waitForIdle()
            store.switchDriverMode(DriverMode.STANDARD)
            composeRule.waitForIdle()
            assertEquals(0, composeRule.onAllNodesWithTag("tab_performance").fetchSemanticsNodes().size)
            // Stored FIFO data stayed untouched through switches
            assertEquals(1, logRepo.readSamplesSync().size)
            assertEquals(0.65, logRepo.loadTripPeakMetadataSync().first.peakAccelG, 0.001)
        } finally {
            logRepo.shutdown()
            logDir.deleteRecursively()
        }
    }

    @Test
    fun item2_compactBottomBarPreservesFiveSlots_andMoreMenuHidesPerformanceInStandardMode() = runBlocking {
        val store = SettingsStore(appContext)
        store.switchDriverMode(DriverMode.STANDARD)
        store.saveSettings(RadarAppState.settings.value.copy(diagnosticsUnlocked = false))

        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(390.dp, 820.dp)) {
                    RadarHudCompanionShell(viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()

        // 5-slot bottom bar untouched
        composeRule.onNodeWithTag("compact_bottom_navigation_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_cockpit").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_navigate").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_heatmap").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_settings").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_more").assertIsDisplayed()

        // More sheet hides Performance and locked Diagnostics, keeps Garage/Devices/Co-Pilot/About
        composeRule.onNodeWithTag("tab_more").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("more_sheet_perf").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("more_sheet_diagnostics").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("more_sheet_garage").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_devices").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_about").assertIsDisplayed()

        // Unlocking Diagnostics independently exposes Diagnostics in STANDARD mode More sheet
        store.saveSettings(RadarAppState.settings.value.copy(diagnosticsUnlocked = true))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("more_sheet_diagnostics").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("more_sheet_perf").fetchSemanticsNodes().size)
    }

    // ── Item 3: Standard Cockpit, STANDALONE_GPS Lockout Cue & Clearances ───────────────────────

    @Test
    fun item3_standaloneGpsLockoutConeFiltering_suppressesPhoneThreatAudioAndRestoresOnExit() {
        val zoneLat = 40.7500
        val zoneLng = -73.9900
        val zone = AutoMuteZoneEntity(
            id = "lockout_k_24150",
            source = AlertSource.RADAR.name,
            lat = zoneLat,
            lng = zoneLng,
            radiusMeters = 120.0,
            radarBand = RadarBand.K.name,
            frequencyGhz = 24.150,
            bearingDeg = 0.0, // Northbound
            headingToleranceDeg = 45.0,
            matchHeading = true,
            roadName = "I-280 North",
            origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
            hitCount = 4,
            enabled = true
        )
        val settings = RadarHudSettings(autoLockoutsEnabled = true)

        fun loc(lat: Double, lng: Double, bearing: Float): Location = Location("gps").apply {
            latitude = lat
            longitude = lng
            this.bearing = bearing
        }

        // 1. Outside radius (~550m away) -> null
        val outsideCue = LockoutEngine.evaluateStandaloneGpsLockoutCue(
            location = loc(zoneLat - 0.005, zoneLng, 0f),
            vehicleHeadingDeg = 0.0,
            settings = settings,
            isBleDetectorConnected = false,
            autoMuteZones = listOf(zone),
            lockoutRules = emptyList()
        )
        assertNull(outsideCue)

        // 2. Inside radius, wrong heading (Eastbound 90 deg vs Northbound 0 deg +/-45 deg) -> null
        val wrongHeadingCue = LockoutEngine.evaluateStandaloneGpsLockoutCue(
            location = loc(zoneLat, zoneLng, 90f),
            vehicleHeadingDeg = 90.0,
            settings = settings,
            isBleDetectorConnected = false,
            autoMuteZones = listOf(zone),
            lockoutRules = emptyList()
        )
        assertNull(wrongHeadingCue)

        // 3. Inside radius with BLE detector connected -> null (STANDALONE_GPS cue is only when no BLE detector)
        val bleConnectedCue = LockoutEngine.evaluateStandaloneGpsLockoutCue(
            location = loc(zoneLat, zoneLng, 5f),
            vehicleHeadingDeg = 5.0,
            settings = settings,
            isBleDetectorConnected = true,
            autoMuteZones = listOf(zone),
            lockoutRules = emptyList()
        )
        assertNull(bleConnectedCue)

        // 4. Inside radius, matching heading cone, STANDALONE_GPS (no BLE) -> active cue
        val activeCue = LockoutEngine.evaluateStandaloneGpsLockoutCue(
            location = loc(zoneLat, zoneLng, 10f),
            vehicleHeadingDeg = 10.0,
            settings = settings,
            isBleDetectorConnected = false,
            autoMuteZones = listOf(zone),
            lockoutRules = emptyList()
        )
        assertNotNull(activeCue)
        assertEquals("lockout_k_24150", activeCue?.zoneId)
        assertEquals(
            "LOCKOUT ZONE • IGNORE DETECTOR",
            DriverModeSilo.formatStandaloneLockoutPillText(DriverMode.STANDARD, activeCue!!)
        )
        assertEquals(
            "KNOWN LOCKOUT • IGNORE R7 • K 24.150 GHz",
            DriverModeSilo.formatStandaloneLockoutPillText(DriverMode.ENTHUSIAST, activeCue)
        )

        // Phone threat audio suppression while activeStandaloneLockoutCue is set, and auto-restore on clear
        val audioManager = AlertAudioManager(appContext)
        try {
            val kAlert = UnidenAlert(
                id = "k_false",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                signalBars = 5,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
            val policeAlert = RoadAlert(
                id = "sabre_police_test",
                type = SabreAlertType.POLICE,
                label = "Police",
                description = "Speed trap",
                lat = zoneLat,
                lng = zoneLng,
                timestampSec = 1000L,
                distanceMiles = 0.3,
                roadName = "I-280 North"
            )
            RadarAppState.updateActiveStandaloneLockoutCue(activeCue)
            assertFalse(audioManager.shouldAnnounceRadar(kAlert, nowMs = 10_000L))
            assertFalse(audioManager.shouldAnnounceSabre(policeAlert, nowMs = 10_000L))
            audioManager.speak("Red light camera ahead.", queueFlush = false, isThreatAlert = true)
            assertEquals(0, audioManager.activeUtteranceCountForTest)

            // Exiting lockout radius clears cue and restores phone threat audio
            val exitedCue = LockoutEngine.evaluateStandaloneGpsLockoutCue(
                location = loc(zoneLat + 0.004, zoneLng, 0f), // > 400m past center moving away
                vehicleHeadingDeg = 0.0,
                settings = settings,
                isBleDetectorConnected = false,
                autoMuteZones = listOf(zone),
                lockoutRules = emptyList()
            )
            assertNull(exitedCue)
            RadarAppState.updateActiveStandaloneLockoutCue(null)
            assertTrue(audioManager.shouldAnnounceRadar(kAlert, nowMs = 20_000L))
            assertTrue(audioManager.shouldAnnounceSabre(policeAlert, nowMs = 20_000L))
        } finally {
            audioManager.shutdown()
        }
    }

    @Test
    fun item3_phoneCockpitAndAndroidAutoLockoutPillsRenderAndAutoClearWithCleanClearances() = runBlocking {
        val cue = StandaloneLockoutCue(
            zoneId = "zone_k_1",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            roadName = "I-280 North",
            radiusMeters = 120.0
        )
        val store = SettingsStore(appContext)
        store.switchDriverMode(DriverMode.STANDARD)
        store.saveSettings(
            RadarAppState.settings.value.copy(
                telemetrySlotMode = TelemetrySlotMode.BOTH,
                telemetryTripMode = TelemetryTripMode.LIVE
            )
        )
        RadarAppState.updateTelemetryGaugeState(
            TelemetryGaugeState(
                slotMode = TelemetrySlotMode.BOTH
            )
        )
        RadarAppState.updateActiveStandaloneLockoutCue(cue)

        // Phone Cockpit UI clearances
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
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
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("cockpit_hud_speed_gauge_overlay"))
        composeRule.waitForIdle()
        val initialGaugeBounds = composeRule.onNodeWithTag("cockpit_hud_speed_gauge_overlay")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("cockpit_standalone_lockout_pill"))
        composeRule.waitForIdle()
        val pillBounds = composeRule.onNodeWithTag("cockpit_standalone_lockout_pill")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        composeRule.onNodeWithText("LOCKOUT ZONE • IGNORE DETECTOR").assertIsDisplayed()
        val gaugeNodesAfterScroll = composeRule.onAllNodesWithTag("cockpit_hud_speed_gauge_overlay").fetchSemanticsNodes()
        if (gaugeNodesAfterScroll.isNotEmpty()) {
            assertTrue(
                "Cockpit lockout pill must render cleanly below speedometer + single-slot telemetry tile",
                pillBounds.top >= gaugeNodesAfterScroll.first().boundsInRoot.bottom
            )
        } else {
            assertTrue("Gauge card rendered above lockout pill", initialGaugeBounds.bottom > 0f && pillBounds.height > 0f)
        }

        // Auto-clears cleanly when exiting zone
        RadarAppState.updateActiveStandaloneLockoutCue(null)
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("cockpit_standalone_lockout_pill").fetchSemanticsNodes().size)

        // Android Auto: SYNC 3 (800x480 @ 160dpi) & SYNC 4A (1200x1600 @ 240dpi) clearances + footer pill
        val sync3Metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = Rect(0, 0, 732, 480)
        )
        assertTrue(sync3Metrics.isCompactLowDpi)

        val sync4aMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1600,
            surfaceDpi = 240,
            visibleArea = Rect(0, 0, 1200, 1600),
            stableArea = Rect(0, 0, 1200, 1480)
        )
        assertFalse(sync4aMetrics.isCompactLowDpi)

        val sync3Context = appContext.createConfigurationContext(
            Configuration(appContext.resources.configuration).apply {
                densityDpi = 160
            }
        )
        val sessionPanel = DrivingSessionPanelView(sync3Context).apply {
            setCompactLowDpiMode(true)
            setCompactTopBarMode(true)
            updateSession(
                trip = ActiveTripTelemetry(),
                isNight = true,
                driverMode = DriverMode.STANDARD,
                standaloneLockoutCue = cue
            )
        }
        assertTrue(sessionPanel.isStandaloneLockoutBannerVisible)
        assertEquals("LOCKOUT ZONE • IGNORE DETECTOR", sessionPanel.standaloneLockoutBannerText)
        assertFalse("STANDARD mode hides session band hit counter badges", sessionPanel.isBandsRowVisible)

        val turnView = TurnManeuverHudView(sync3Context).apply {
            setCompactLowDpiMode(true)
            setCompactTopBarMode(true)
            updateManeuver(
                step = NavStepPreview(
                    instruction = "Turn right onto I-280",
                    roadName = "I-280 North",
                    distanceMeters = 450,
                    maneuverDirection = ManeuverDirection.RIGHT,
                    remainingMeters = 5200,
                    remainingSeconds = 360
                ),
                isNight = true
            )
        }
        val rightRail = AutoRightActionRailView(sync3Context).apply {
            updateState(isNight = true, isNavigating = true)
        }
        val gaugeView = HudSpeedRadarGaugeView(sync3Context).apply {
            setCompactLowDpiMode(true)
        }

        // Measure SYNC 3 overlays side-by-side inside topMergedBarMaxWidthPx and ensure top cards fit cleanly above bottom gauge row
        val halfTopWidth = ((sync3Metrics.topMergedBarMaxWidthPx - 6) / 2).coerceAtLeast(160)
        turnView.measure(
            View.MeasureSpec.makeMeasureSpec(halfTopWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(sync3Metrics.surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        sessionPanel.measure(
            View.MeasureSpec.makeMeasureSpec(halfTopWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(sync3Metrics.surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        rightRail.measure(
            View.MeasureSpec.makeMeasureSpec(sync3Metrics.surfaceWidthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(sync3Metrics.surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        gaugeView.measure(
            View.MeasureSpec.makeMeasureSpec(sync3Metrics.surfaceWidthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(sync3Metrics.surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        val topCardBottom = maxOf(turnView.measuredHeight, sessionPanel.measuredHeight) + sync3Metrics.topContainerTopMarginPx
        val maxAllowedBottom = sync3Metrics.surfaceHeightPx - gaugeView.measuredHeight
        assertTrue(
            "Top cards (turn=${turnView.measuredHeight}, session=${sessionPanel.measuredHeight}, topMargin=${sync3Metrics.topContainerTopMarginPx}, bottom=$topCardBottom) must fit above gauge row (maxAllowed=$maxAllowedBottom, gaugeH=${gaugeView.measuredHeight}) on SYNC 3 800x480",
            topCardBottom < maxAllowedBottom
        )

        // Footer ticker shows lockout pill when no higher-priority threat/Waze alert overrides it
        val standardFooter = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "VECTOR",
            riskScore = 0,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            driverMode = DriverMode.STANDARD,
            standaloneLockoutCue = cue
        )
        assertEquals("LOCKOUT ZONE • IGNORE DETECTOR", standardFooter)

        val enthusiastFooterWithThreat = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "VECTOR",
            riskScore = 80,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            primaryThreat = ActiveThreatItem(
                id = "t1",
                category = ActiveThreatCategory.RADAR,
                badgeLabel = "RADAR",
                shortLabel = "Ka 34.7",
                primaryHeader = "Ka 34.700 GHz",
                contextSubtitle = "Stalker • Front",
                source = ActiveThreatSource.UNIDEN_R8,
                distanceMeters = null,
                isRadar = true,
                radarBand = RadarBand.KA
            ),
            driverMode = DriverMode.ENTHUSIAST,
            standaloneLockoutCue = cue
        )
        assertTrue(enthusiastFooterWithThreat.contains("Ka 34.700 GHz • RADAR"))

        // Auto-clears on Android Auto panel when exiting zone
        sessionPanel.updateSession(
            trip = ActiveTripTelemetry(),
            isNight = true,
            driverMode = DriverMode.STANDARD,
            standaloneLockoutCue = null
        )
        assertFalse(sessionPanel.isStandaloneLockoutBannerVisible)
    }

    // ── Item 4: Cross-Phase Regression Guard ─────────────────────────────────────────────────────

    @Test
    fun item4_crossPhaseRegressionGuard_versionBumpPackageIdsNavigationAndPhase6UnlockIntact() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertTrue(BuildConfig.VERSION_CODE >= 35)
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())

        // Phase 6 navigation contract: GARAGE directly above DEVICES; Diagnostics off primary tab enum
        val tabs = HudTab.entries
        assertEquals(tabs.indexOf(HudTab.GARAGE) + 1, tabs.indexOf(HudTab.DEVICES))
        assertFalse(tabs.any { it.route == ROUTE_DIAGNOSTICS })

        // Phase 6 7-tap Diagnostics unlock tracker remains deterministic
        val tracker = VersionTapTracker()
        repeat(3) {
            val r = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = 1_000L + it * 100L)
            assertNull(r.feedbackMessage)
            assertFalse(r.unlockedNow)
        }
        assertEquals("Three to go", tracker.registerTap(false, 1_400L).feedbackMessage)
        assertEquals("Two to go", tracker.registerTap(false, 1_500L).feedbackMessage)
        assertEquals("One to go", tracker.registerTap(false, 1_600L).feedbackMessage)
        val unlockResult = tracker.registerTap(false, 1_700L)
        assertEquals("Congratulations", unlockResult.feedbackMessage)
        assertTrue(unlockResult.unlockedNow)
    }
}
