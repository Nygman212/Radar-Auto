package com.example

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.db.AlertDatabaseRepository
import com.example.phone.CollapsibleSectionCard
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsAppearanceCard
import com.example.phone.SettingsAutoLockoutsSection
import com.example.phone.SettingsCorridorFiltersSection
import com.example.phone.SettingsScreen
import com.example.state.AppThemeMode
import com.example.state.GeoLockoutRule
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Phase 3C2 Robolectric Compose layout regression tests verifying:
 * 1. Even 50/50 split on unfolded two-column Settings while keeping folded single-column intact.
 * 2. Slider value readouts (< 35 mph, 6.0 mi, 3 passes, 1.5 mi, 45 m, 50 mph) never stack vertically.
 * 3. Saved GPS Lockouts "Clear All" renders horizontally on a single line.
 * 4. Appearance pill ("Auto" / "Day" / "Night") never wraps or shrinks.
 * 5. Collapsible section header titles wrap cleanly up to 2 lines without mid-word ellipsis.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w860dp-h1400dp-xhdpi")
class Phase3C2UnfoldedSettingsLayoutTest {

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
        runBlocking {
            AlertDatabaseRepository.getInstance(app).clearAllAutoMuteZones()
        }
    }

    private fun SemanticsNodeInteraction.requireTextLayoutResult(): TextLayoutResult {
        val node = fetchSemanticsNode("Expected semantics node with text layout")
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)
            ?: error("Node does not expose GetTextLayoutResult")
        val results = mutableListOf<TextLayoutResult>()
        action.action?.invoke(results)
        return results.firstOrNull() ?: error("GetTextLayoutResult returned empty list")
    }

    private fun assertSingleHorizontalLine(
        label: String,
        node: SemanticsNodeInteraction,
        requireTabularNums: Boolean = false
    ) {
        node.assertIsDisplayed()
        val layout = node.requireTextLayoutResult()
        val bounds = node.getUnclippedBoundsInRoot()
        val width = bounds.right - bounds.left
        val height = bounds.bottom - bounds.top
        assertEquals("$label must render on a single line", 1, layout.lineCount)
        assertEquals("$label must enforce maxLines = 1", 1, layout.layoutInput.maxLines)
        assertFalse("$label must disable softWrap (whitespace-nowrap)", layout.layoutInput.softWrap)
        assertFalse("$label must not ellipsize", layout.isLineEllipsized(0))
        assertTrue(
            "$label must receive generous unweighted maxWidth (shrink-0, actual=${layout.layoutInput.constraints.maxWidth}px)",
            layout.layoutInput.constraints.maxWidth >= 200
        )
        assertTrue("$label must have positive width ($width)", width > 0.dp)
        if (requireTabularNums) {
            assertEquals(
                "$label must apply tabular numerals (tnum)",
                "tnum",
                layout.layoutInput.style.fontFeatureSettings
            )
        }
    }

    @Test
    fun `unfolded settings uses even 50 50 split while folded remains single column`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(840.dp, 800.dp)) {
                    SettingsScreen(
                        viewModel = viewModel,
                        isExpandedWidth = true
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val leftBounds = composeRule.onNodeWithTag("settings_expanded_left_pane")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val rightBounds = composeRule.onNodeWithTag("settings_expanded_right_pane")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        val leftWidth = leftBounds.right - leftBounds.left
        val rightWidth = rightBounds.right - rightBounds.left
        assertTrue(
            "Unfolded 2-column Settings must be evenly split 50/50 (left=$leftWidth, right=$rightWidth)",
            abs(leftWidth.value - rightWidth.value) <= 2f
        )
        assertTrue(
            "Right pane must have generous breathing room >= 380dp at 840dp viewport (actual=$rightWidth)",
            rightWidth >= 380.dp
        )
    }

    @Test
    fun `folded settings stays single column without expanded panes`() {
        composeRule.setContent {
            RadarHudTheme {
                Box(modifier = Modifier.size(412.dp, 820.dp)) {
                    SettingsScreen(
                        viewModel = viewModel,
                        isExpandedWidth = false
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_screen_list").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_expanded_left_pane").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_expanded_right_pane").assertDoesNotExist()
    }

    @Test
    fun `unfolded right pane slider readouts and clear all button never wrap vertically`() {
        runBlocking {
            AlertDatabaseRepository.getInstance(app).saveGeoLockoutRule(
                GeoLockoutRule(
                    id = "phase3c2-lockout-1",
                    lat = 37.3346,
                    lng = -122.0090,
                    band = RadarBand.K,
                    frequencyGhz = 24.150,
                    roadName = "N Tantau Ave",
                    isAutoLearned = true,
                    passCount = 3,
                    enabled = true
                )
            )
        }

        val settings = RadarHudSettings(
            lowSpeedQuietMph = 35,
            lookaheadMiles = 6.0f,
            autoLockoutPassCount = 3,
            alertThresholdMiles = 1.5f,
            corridorWidthMeters = 45f,
            highwayMinMph = 50,
            autoR8ModeEnabled = true
        )

        // Realistic unfolded half-column width on an 840dp tablet/foldable: (840 - 32 - 16) / 2 = 396dp
        composeRule.setContent {
            RadarHudTheme {
                Column(
                    modifier = Modifier
                        .width(396.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    SettingsCorridorFiltersSection(viewModel = viewModel, settings = settings)
                    SettingsAutoLockoutsSection(viewModel = viewModel, settings = settings)
                }
            }
        }
        composeRule.waitForIdle()

        // Expand both collapsible sections
        composeRule.onNodeWithText("Driving & Corridor Filters").performClick()
        composeRule.onNodeWithText("Auto-Lockouts & Quiet Ride").performClick()
        composeRule.waitForIdle()

        // Wait briefly for Room flow emission of seeded lockout rule
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithTag("clear_lockouts_button").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }

        val expectedSliderPairs = listOf(
            "Heads-Up Alert Proximity" to "1.5 mi",
            "Route Corridor Half-Width" to "45 m",
            "Forward Lookahead Horizon" to "6.0 mi",
            "Auto-Lockout Pass Count" to "3 passes",
            "Low-Speed Quiet Ride (K/X)" to "< 35 mph",
            "Highway Mode Min Speed" to "50 mph"
        )

        expectedSliderPairs.forEach { (title, valueText) ->
            val valueNode = composeRule.onNodeWithText(valueText)
            valueNode.performScrollTo()
            composeRule.waitForIdle()
            assertSingleHorizontalLine(
                label = "Slider readout '$valueText' for '$title'",
                node = valueNode,
                requireTabularNums = true
            )

            val titleNode = composeRule.onNodeWithText(title)
            titleNode.assertIsDisplayed()
            val titleBounds = titleNode.getUnclippedBoundsInRoot()
            val valueBounds = valueNode.getUnclippedBoundsInRoot()
            assertTrue(
                "Slider title '$title' right (${titleBounds.right}) must stay left of value '$valueText' (${valueBounds.left})",
                titleBounds.right <= valueBounds.left + 1.dp
            )
        }

        // Verify "Clear All" renders strictly horizontally and does not collide with Saved GPS Lockouts header
        val clearAllTextNode = composeRule.onNodeWithText("Clear All", useUnmergedTree = true)
        composeRule.onNodeWithTag("clear_lockouts_button").performScrollTo()
        composeRule.waitForIdle()
        assertSingleHorizontalLine("Saved GPS Lockouts Clear All button", clearAllTextNode)

        val lockoutsTitleBounds = composeRule.onNodeWithText("Saved GPS Lockouts (1)")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val clearAllButtonBounds = composeRule.onNodeWithTag("clear_lockouts_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Saved GPS Lockouts title right (${lockoutsTitleBounds.right}) must stay left of Clear All button (${clearAllButtonBounds.left})",
            lockoutsTitleBounds.right <= clearAllButtonBounds.left + 1.dp
        )
    }

    @Test
    fun `appearance theme pill renders single line for Auto Day and Night in unfolded column`() {
        val modesToExpected = listOf(
            AppThemeMode.SYSTEM to "Auto",
            AppThemeMode.DAY to "Day",
            AppThemeMode.NIGHT to "Night"
        )

        composeRule.setContent {
            RadarHudTheme {
                Column(
                    modifier = Modifier
                        .width(396.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    modesToExpected.forEach { (mode, _) ->
                        SettingsAppearanceCard(
                            viewModel = viewModel,
                            settings = RadarHudSettings(appThemeMode = mode),
                            onSaveSettings = {}
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val pillNodes = composeRule.onAllNodes(
            androidx.compose.ui.test.hasTestTag("appearance_theme_status_pill"),
            useUnmergedTree = true
        )
        assertEquals("Expected 3 Appearance pills", 3, pillNodes.fetchSemanticsNodes().size)

        modesToExpected.forEachIndexed { index, (_, expectedLabel) ->
            pillNodes[index].performScrollTo()
            composeRule.waitForIdle()
            val pillBounds = pillNodes[index].getUnclippedBoundsInRoot()
            val pillWidth = pillBounds.right - pillBounds.left
            assertTrue(
                "Appearance pill '$expectedLabel' must stay inside unfolded 396dp column (right=${pillBounds.right})",
                pillBounds.right <= 396.dp
            )
            assertTrue(
                "Appearance pill '$expectedLabel' must have full pill horizontal padding >= 20dp (width=$pillWidth)",
                pillWidth >= 20.dp
            )
            // Verify pill text child renders on 1 line with softWrap = false and zero width overflow
            val textNodes = composeRule.onAllNodes(
                androidx.compose.ui.test.hasText(expectedLabel) and
                    androidx.compose.ui.test.hasAnyAncestor(
                        androidx.compose.ui.test.hasTestTag("appearance_theme_status_pill")
                    ),
                useUnmergedTree = true
            )
            assertEquals("Expected pill text '$expectedLabel'", 1, textNodes.fetchSemanticsNodes().size)
            assertSingleHorizontalLine("Appearance status pill '$expectedLabel'", textNodes[0])
        }
    }

    @Test
    fun `collapsible section headers wrap cleanly up to 2 lines without mid-word ellipsis`() {
        val headers = listOf(
            Triple("Auto-Lockouts & Quiet Ride", "Auto On", Icons.Default.GpsFixed),
            Triple("Driving & Corridor Filters", "Highway", Icons.Default.Tune),
            Triple("Audio & Voice Alerts", "Voice On", Icons.Default.RecordVoiceOver),
            Triple("TomTom Map Style & Overlays", "Adaptive", Icons.Default.Layers)
        )

        // Stress-test at a tight 320dp column width (even narrower than unfolded 396dp)
        composeRule.setContent {
            RadarHudTheme {
                Column(modifier = Modifier.width(320.dp)) {
                    headers.forEach { (title, badge, icon) ->
                        CollapsibleSectionCard(
                            title = title,
                            subtitle = "Active configuration summary",
                            icon = icon,
                            badgeText = badge,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Body")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        headers.forEach { (title, _, _) ->
            val titleNode = composeRule.onNodeWithText(title, useUnmergedTree = true)
            titleNode.assertIsDisplayed()
            val layout = titleNode.requireTextLayoutResult()
            assertEquals(
                "Collapsible header '$title' must allow wrapping up to 2 lines",
                2,
                layout.layoutInput.maxLines
            )
            assertTrue(
                "Collapsible header '$title' must keep softWrap enabled",
                layout.layoutInput.softWrap
            )
            assertTrue(
                "Collapsible header '$title' must not use TextOverflow.Ellipsis",
                layout.layoutInput.overflow != androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            assertTrue(
                "Collapsible header '$title' must wrap cleanly within 1..2 lines (actual=${layout.lineCount})",
                layout.lineCount in 1..2
            )
            assertTrue(
                "Collapsible header '$title' must receive weighted available width (actual=${layout.layoutInput.constraints.maxWidth}px)",
                layout.layoutInput.constraints.maxWidth >= 200
            )
            assertTrue(
                "Collapsible header '$title' must not ellipsize any line",
                (0 until layout.lineCount).none { layout.isLineEllipsized(it) }
            )
        }
    }
}
