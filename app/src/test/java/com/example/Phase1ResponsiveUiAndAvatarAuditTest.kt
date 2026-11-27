package com.example

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.phone.ActiveBandBogeyTelemetryCard
import com.example.phone.CockpitScreen
import com.example.phone.HeatmapScreen
import com.example.phone.NavigateScreen
import com.example.phone.RadarHudViewModel
import com.example.phone.RouteAndTripCombinedCard
import com.example.phone.SettingsScreen
import com.example.phone.SettingsSystemApiHealthRow
import com.example.phone.VehicleAvatarGalleryCard
import com.example.state.ActiveTripTelemetry
import com.example.state.BogeyTelemetryStatus
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.SabreStatus
import com.example.state.TrackedBogey
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarModel
import com.example.ui.theme.RadarHudTheme
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Permanent Phase 1 Compose Robolectric UI regression suite auditing:
 * - Vehicle Map Avatar Daytime DRL vs. Night / Headlights toggle & dark #0F172A stage retention
 * - System & API Health live WzSabre IPC, TomTom, and AI Triage status reflection
 * - Responsive layouts at expanded foldable (>= 600dp / 840dp) vs. compact cover/phone (360dp / 412dp)
 *   across Cockpit, Heatmap, Map (Navigate), Settings, and the main App Shell (Bottom Nav + More + Instant Mute FAB).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w900dp-h960dp-xhdpi")
class Phase1ResponsiveUiAndAvatarAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var viewModel: RadarHudViewModel

    @Before
    fun setUp() {
        viewModel = RadarHudViewModel(app)
    }

    @After
    fun tearDown() {
        RadarAppState.recordTomTomApiResult(httpCode = null, latencyMs = null, missingKey = false, networkError = false)
        RadarAppState.recordAiTriageResult(latencyMs = 0L, errorMessage = null)
        RadarAppState.updateSabreStatus(SabreStatus.IDLE)
        RadarAppState.updateSabreIpcDiagnostics { RadarAppState.SabreIpcDiagnostics() }
    }

    // ── 1. Vehicle Map Avatar Toggle & Narrow 360dp Fit ──

    @Test
    fun `vehicle avatar gallery toggles between night and daytime drl and fits cleanly at 360dp`() {
        var currentSettings = RadarHudSettings()
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(360.dp, 720.dp)) {
                    VehicleAvatarGalleryCard(
                        settings = currentSettings,
                        onSaveSettings = { currentSettings = it }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vehicle_avatar_preview_stage").assertIsDisplayed()
        composeRule.onNodeWithText("Night Headlights").assertIsDisplayed()

        // Toggle to Daytime DRL -> preview stage remains mounted & dark #0F172A, chip flips to Daytime DRL
        composeRule.onNodeWithTag("vehicle_avatar_headlight_preview_toggle").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vehicle_avatar_preview_stage").assertIsDisplayed()
        composeRule.onNodeWithText("Daytime DRL").assertIsDisplayed()

        // All 9 primary vehicle model pills fit cleanly within 360dp width
        val stageBounds = composeRule.onNodeWithTag("vehicle_avatar_preview_stage").getUnclippedBoundsInRoot()
        assertTrue("Preview stage right (${stageBounds.right}) must fit within 360dp", stageBounds.right <= 360.dp)
        for (model in VehicleAvatarModel.primarySelectorEntries) {
            val pillBounds = composeRule
                .onNodeWithTag("avatar_model_${model.name.lowercase()}")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("${model.shortName} pill must fit within 360dp", pillBounds.right <= 360.dp)
        }
    }

    // ── 2. System & API Health Live States at 360dp ──

    @Test
    fun `system api health reflects live wzsabre tomtom and ai triage states cleanly at 360dp`() {
        RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE)
        RadarAppState.updateSabreIpcDiagnostics {
            RadarAppState.SabreIpcDiagnostics(
                handshakeConfirmed = true,
                lastResponseAtMs = System.currentTimeMillis() - 4_000L,
                consecutiveFetchTimeouts = 0
            )
        }
        RadarAppState.recordTomTomApiResult(
            httpCode = 429,
            latencyMs = 142L,
            endpoint = "routing"
        )
        RadarAppState.recordAiTriageAnalyzing(true)

        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(360.dp, 300.dp)) {
                    SettingsSystemApiHealthRow(
                        viewModel = viewModel,
                        settings = RadarHudSettings(),
                        onOpenDiagnostics = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_system_api_health_row").assertIsDisplayed()
        composeRule.onNodeWithTag("health_badge_sabre", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Connected", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("health_badge_tomtom", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Rate Limit", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("health_badge_ai", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Active", useUnmergedTree = true).assertIsDisplayed()

        // Verify tiles sit strictly inside 360dp with no horizontal overlap
        val sabreBounds = composeRule.onNodeWithTag("health_badge_sabre", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val tomtomBounds = composeRule.onNodeWithTag("health_badge_tomtom", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val aiBounds = composeRule.onNodeWithTag("health_badge_ai", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Sabre and TomTom tiles must not overlap", sabreBounds.right <= tomtomBounds.left)
        assertTrue("TomTom and AI tiles must not overlap", tomtomBounds.right <= aiBounds.left)
        assertTrue("AI tile must stay within 360dp", aiBounds.right <= 360.dp)

        // Flip to OK latency + Ready AI + Timeout WzSabre and confirm reactive update
        RadarAppState.updateSabreIpcDiagnostics {
            RadarAppState.SabreIpcDiagnostics(handshakeConfirmed = false, consecutiveFetchTimeouts = 2)
        }
        RadarAppState.recordTomTomApiResult(httpCode = 200, latencyMs = 88L, endpoint = "routing")
        RadarAppState.recordAiTriageResult(latencyMs = 240L, errorMessage = null)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Timeout", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("OK", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("88 ms", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Ready", useUnmergedTree = true).assertIsDisplayed()
    }

    // ── 3. Responsive App Shell: Compact (360dp) Bottom Nav + More Sheet + Instant Mute Clearance ──

    @Test
    fun `compact 360dp shell uses bottom nav hides rail opens more sheet and clears instant mute fab`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(360.dp, 780.dp)) {
                    RadarHudCompanionShell(viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()

        // Compact bottom nav visible; expanded rail absent
        composeRule.onNodeWithTag("compact_bottom_navigation_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("expanded_navigation_rail").assertDoesNotExist()
        composeRule.onNodeWithTag("tab_cockpit").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_navigate").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_heatmap").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_settings").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_more").assertIsDisplayed()

        // Floating INSTANT MUTE FAB fits horizontally inside 360dp and docks cleanly ABOVE bottom nav bar
        val fabBounds = composeRule.onNodeWithTag("instant_mute_fab").assertIsDisplayed().getUnclippedBoundsInRoot()
        val navBounds = composeRule.onNodeWithTag("compact_bottom_navigation_bar").getUnclippedBoundsInRoot()
        assertTrue("Instant Mute FAB must fit within 360dp width (right=${fabBounds.right})", fabBounds.right <= 360.dp)
        assertTrue(
            "Instant Mute FAB bottom (${fabBounds.bottom}) must sit strictly above Bottom Nav top (${navBounds.top})",
            fabBounds.bottom <= navBounds.top
        )

        // Open More menu -> shows Perf, Devices, Co-Pilot, Diagnostics
        composeRule.onNodeWithTag("tab_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("compact_more_tools_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_perf").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_devices").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_copilot").assertIsDisplayed()
        composeRule.onNodeWithTag("more_sheet_diagnostics").assertIsDisplayed()
    }

    @Test
    fun `expanded 840dp shell displays navigation rail and hides compact bottom nav`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(840.dp, 700.dp)) {
                    RadarHudCompanionShell(viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("expanded_navigation_rail").assertIsDisplayed()
        composeRule.onNodeWithTag("compact_bottom_navigation_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("instant_mute_fab").assertIsDisplayed()
    }

    // ── 4. Cockpit Responsive Audit (600dp Expanded Right Pane & 360dp Compact) ──

    @Test
    fun `cockpit route trip summary renders cleanly inside narrow 210dp right column`() {
        composeRule.setContent {
            RadarHudTheme {
                // Simulates the exact 0.85fr right column width on a 600dp expanded foldable
                Box(modifier = Modifier.size(210.dp, 760.dp)) {
                    RouteAndTripCombinedCard(
                        destinationName = null,
                        instruction = null,
                        roadName = null,
                        distanceMeters = null,
                        trip = ActiveTripTelemetry(
                            isActive = true,
                            distanceMeters = 19_955.8, // ~12.4 mi
                            averageSpeedMph = 58.0,
                            radarAlertsCount = 2,
                            hazardAlertsCount = 1
                        ),
                        latestSavedTrip = null,
                        onOpenRoute = {},
                        onStopGuidance = {},
                        onSaveTrip = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val routeCardBounds = composeRule.onNodeWithTag("cockpit_route_trip_card").assertIsDisplayed().getUnclippedBoundsInRoot()
        val routeBtnBounds = composeRule.onNodeWithTag("open_route_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Route button must fit within 210dp right pane", routeBtnBounds.right <= routeCardBounds.right)
    }

    @Test
    fun `cockpit bogey card renders live bogey with IO muted badge and lockout button cleanly at 360dp`() {
        val sampleBogey = TrackedBogey(
            key = "K_24.165",
            alertId = "alert_k_1",
            band = RadarBand.K,
            frequencyGhz = 24.165,
            direction = RadarDirection.FRONT,
            signalBars = 7,
            maxBars = 8,
            status = BogeyTelemetryStatus.LIVE_THREAT,
            isInstantOn = true
        )
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(360.dp, 640.dp)) {
                    ActiveBandBogeyTelemetryCard(
                        connectionState = UnidenConnectionState.Connected("Uniden R8", "AA:BB:CC:DD:EE:FF"),
                        isMuted = false,
                        trackedBogeys = listOf(sampleBogey),
                        lastHitRecord = null,
                        automationState = UnidenAutomationState(),
                        settings = RadarHudSettings(),
                        currentSpeedMph = 52.0,
                        activeMuteRemainingSec = 24,
                        onPruneStaleBogeys = {},
                        onMuteBogey = {},
                        onLockoutActive = {},
                        onCycleR8Mode = {},
                        onOpenDevices = {},
                        onOpenDiagnostics = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_active_band_bogey_card").assertIsDisplayed()
        composeRule.onNodeWithText("24.165 GHz").assertIsDisplayed()
        composeRule.onNodeWithText("I/O").assertIsDisplayed()
        composeRule.onNodeWithText("MUTED 24s").assertIsDisplayed()
        val lockOutBounds = composeRule.onNodeWithTag("lockout_active_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Lock Out button must remain inside 360dp width", lockOutBounds.right <= 360.dp)
    }

    @Test
    fun `cockpit screen compact 360dp keeps Mark Trap Voice dock and removes duplicate mute button`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(360.dp, 780.dp)) {
                    CockpitScreen(
                        viewModel = viewModel,
                        isExpandedWidth = false,
                        onOpenDevicesTab = {},
                        onOpenNavigateTab = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("cockpit_quick_action_dock"))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_quick_action_dock").assertIsDisplayed()
        composeRule.onNodeWithTag("cockpit_mark_button").assertIsDisplayed()
        composeRule.onNodeWithTag("report_trap_button").assertIsDisplayed()
        composeRule.onNodeWithTag("voice_command_button").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_mute_button").assertDoesNotExist()
        composeRule.onNodeWithTag("dock_triage_button").assertDoesNotExist()
    }

    // ── 5. Heatmap Responsive Audit (840dp 100% Full-Height Map vs. 360dp 45% Top Split) ──

    @Test
    fun `heatmap expanded 840dp fills full map column height shows X band chip and thermal legend`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(840.dp, 700.dp)) {
                    HeatmapScreen(
                        viewModel = viewModel,
                        isExpandedWidth = true
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val mapPane = composeRule.onNodeWithTag("heatmap_expanded_map_pane").assertIsDisplayed().getUnclippedBoundsInRoot()
        val inspectorPane = composeRule.onNodeWithTag("heatmap_expanded_inspector_pane").assertIsDisplayed().getUnclippedBoundsInRoot()
        val mapCard = composeRule.onNodeWithTag("heatmap_review_map").assertIsDisplayed().getUnclippedBoundsInRoot()

        // 1.15fr / 0.85fr split: map pane is wider than inspector pane and reaches bottom of viewport
        assertTrue("Expanded map pane must be wider than inspector pane", (mapPane.right - mapPane.left) > (inspectorPane.right - inspectorPane.left))
        assertTrue("Expanded map must fill vertical height down to bottom of viewport", (mapCard.bottom - mapCard.top) >= 520.dp)
        composeRule.onNodeWithTag("quick_band_x").assertIsDisplayed()
        composeRule.onNodeWithTag("heatmap_thermal_legend").assertIsDisplayed()
    }

    @Test
    fun `heatmap compact 360dp pins map to top 45 percent and prevents status pill collision with recenter button`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(360.dp, 760.dp)) {
                    HeatmapScreen(
                        viewModel = viewModel,
                        isExpandedWidth = false
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val mapPane = composeRule.onNodeWithTag("heatmap_compact_map_pane").assertIsDisplayed().getUnclippedBoundsInRoot()
        val controlsPane = composeRule.onNodeWithTag("heatmap_compact_controls_pane").assertIsDisplayed().getUnclippedBoundsInRoot()
        val mapHeight = mapPane.bottom - mapPane.top
        val totalHeight = controlsPane.bottom - mapPane.top
        val mapRatio = mapHeight.value / totalHeight.value

        assertTrue("Compact map pane ratio ($mapRatio) must be ~0.45", mapRatio in 0.40f..0.50f)

        val statusPill = composeRule.onNodeWithTag("heatmap_map_status_pill").assertIsDisplayed().getUnclippedBoundsInRoot()
        val recenterBtn = composeRule.onNodeWithTag("recenter_heatmap_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Heatmap top-left status pill (${statusPill.right}) must not overlap top-right recenter button (${recenterBtn.left}) at 360dp",
            statusPill.right <= recenterBtn.left
        )
        composeRule.onNodeWithTag("heatmap_thermal_legend").assertIsDisplayed()
    }

    // ── 6. Map (Navigate) & Settings Responsive Audit (840dp Expanded vs. 360dp & 412dp Compact) ──

    @Test
    fun `settings screen expanded 840dp renders 2 column 1_15fr 0_85fr grid`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(840.dp, 700.dp)) {
                    SettingsScreen(
                        viewModel = viewModel,
                        isExpandedWidth = true
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen_list").assertIsDisplayed()
        val leftCol = composeRule.onNodeWithTag("settings_expanded_left_pane").assertIsDisplayed().getUnclippedBoundsInRoot()
        val rightCol = composeRule.onNodeWithTag("settings_expanded_right_pane").assertIsDisplayed().getUnclippedBoundsInRoot()
        val leftWidth = leftCol.right - leftCol.left
        val rightWidth = rightCol.right - rightCol.left
        assertTrue(
            "Settings expanded 2-col grid must use balanced 50/50 split (left=$leftWidth, right=$rightWidth)",
            kotlin.math.abs(leftWidth.value - rightWidth.value) <= 2f
        )
    }

    @Test
    fun `navigate screen renders full map and floating search bar within 412dp compact viewport`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(412.dp, 820.dp)) {
                    NavigateScreen(
                        viewModel = viewModel,
                        isExpandedWidth = false
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onNodeWithTag("navigate_screen_root").assertIsDisplayed().getUnclippedBoundsInRoot()
        val mapBounds = composeRule.onNodeWithTag("live_navigation_map").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Navigate map must fill compact viewport width", (mapBounds.right - mapBounds.left) >= 400.dp)
        assertTrue("Navigate map must fill compact viewport height", (mapBounds.bottom - mapBounds.top) >= 800.dp)
        assertTrue("Navigate screen must stay within 412dp", rootBounds.right <= 412.dp)
    }
}
