package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.heatmap.ChartTimeWindow
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.RadarFrequencyChartEngine
import com.example.phone.InstantMuteHudFab
import com.example.phone.MapLayersControlCard
import com.example.phone.RadarFrequencyChartCard
import com.example.state.AlertEncounter
import com.example.state.HeatmapFilterMode
import com.example.state.R8TelemetryRecord
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.UnidenAlert
import com.example.ui.theme.RadarHudTheme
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChartBandFilterAndInstantMuteTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun `RadarFrequencyChartEngine builds 24h 7d and session buckets tracking when and where`() {
        val nowMs = 1_730_000_000_000L
        val hourMs = 3_600_000L
        val encounters = listOf(
            AlertEncounter(
                id = "e1",
                lat = 34.05,
                lng = -118.24,
                roadName = "I-10 East",
                band = RadarBand.KA,
                frequencyGhz = 34.705,
                startedAtMs = nowMs - 2 * hourMs,
                endedAtMs = nowMs - 2 * hourMs
            ),
            AlertEncounter(
                id = "e2",
                lat = 34.06,
                lng = -118.25,
                roadName = "I-10 East",
                band = RadarBand.LASER,
                startedAtMs = nowMs - 1 * hourMs,
                endedAtMs = nowMs - 1 * hourMs
            ),
            AlertEncounter(
                id = "e3",
                lat = 34.08,
                lng = -118.28,
                roadName = "US-101 North",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                startedAtMs = nowMs - 10 * hourMs,
                endedAtMs = nowMs - 10 * hourMs
            )
        )
        // Duplicate live telemetry within 5s of e1 should be deduplicated; new K hit at -20s should be included
        val liveTelemetry = listOf(
            R8TelemetryRecord(
                alert = UnidenAlert("dup", RadarBand.KA, 34.705, 5, 8, RadarDirection.FRONT, false, nowMs - 2 * hourMs + 2_000L),
                speedMph = 70.0,
                recordedAtMs = nowMs - 2 * hourMs + 2_000L
            ),
            R8TelemetryRecord(
                alert = UnidenAlert("live_k", RadarBand.K, 24.150, 3, 8, RadarDirection.FRONT, false, nowMs - 20_000L),
                speedMph = 65.0,
                recordedAtMs = nowMs - 20_000L
            )
        )

        val series24h = RadarFrequencyChartEngine.buildSeries(
            encounters = encounters,
            recentTelemetry = liveTelemetry,
            window = ChartTimeWindow.LAST_24H,
            visibleBands = RadarBandFilterGroup.ALL_BANDS,
            nowMs = nowMs
        )
        assertEquals(8, series24h.points.size)
        assertEquals(4, series24h.totalHits)
        assertEquals(2, series24h.kaLaserHits)
        assertEquals("I-10 East", series24h.topCorridorOverall)
        assertNotNull(series24h.peakPoint)
        assertEquals("Now", series24h.peakPoint?.label)
        assertEquals("I-10 East", series24h.peakPoint?.topRoadName)
        assertEquals(3, series24h.peakPoint?.totalCount)

        // Filtering out K-Band removes both K hits cleanly
        val kaLaserOnlySeries = RadarFrequencyChartEngine.buildSeries(
            encounters = encounters,
            recentTelemetry = liveTelemetry,
            window = ChartTimeWindow.LAST_24H,
            visibleBands = setOf(RadarBand.KA, RadarBand.LASER),
            nowMs = nowMs
        )
        assertEquals(2, kaLaserOnlySeries.totalHits)
        assertEquals(2, kaLaserOnlySeries.kaLaserHits)

        // 7d and Session windows
        val series7d = RadarFrequencyChartEngine.buildSeries(
            encounters = encounters,
            window = ChartTimeWindow.LAST_7D,
            nowMs = nowMs
        )
        assertEquals(7, series7d.points.size)
        assertEquals("Today", series7d.points.last().label)

        val seriesSession = RadarFrequencyChartEngine.buildSeries(
            encounters = encounters,
            window = ChartTimeWindow.SESSION,
            nowMs = nowMs
        )
        assertEquals(6, seriesSession.points.size)
        assertEquals(2, seriesSession.totalHits) // e1 + e2 within 4h session window

        // Empty bands returns zeroed points safely
        val hiddenSeries = RadarFrequencyChartEngine.buildSeries(
            encounters = encounters,
            visibleBands = emptySet(),
            nowMs = nowMs
        )
        assertEquals(0, hiddenSeries.totalHits)
        assertNull(hiddenSeries.peakPoint)
    }

    @Test
    fun `HeatmapClusterEngine and RadarAppState respect visible band toggles`() {
        val encounters = listOf(
            AlertEncounter(id = "ka", lat = 34.01, lng = -118.21, band = RadarBand.KA),
            AlertEncounter(id = "k", lat = 34.02, lng = -118.22, band = RadarBand.K),
            AlertEncounter(id = "laser", lat = 34.03, lng = -118.23, band = RadarBand.LASER),
            AlertEncounter(id = "mrcd", lat = 34.04, lng = -118.24, band = RadarBand.MRCD)
        )

        RadarAppState.toggleHeatmapBandGroup(RadarBandFilterGroup.K_BAND)
        assertFalse(RadarBand.K in RadarAppState.visibleHeatmapBands.value)
        val withoutK = HeatmapClusterEngine.filterEncounters(
            encounters = encounters,
            mode = HeatmapFilterMode.ALL,
            visibleBands = RadarAppState.visibleHeatmapBands.value
        )
        assertEquals(listOf("ka", "laser", "mrcd"), withoutK.map { it.id })

        RadarAppState.setVisibleHeatmapBands(RadarBandFilterGroup.THREAT_BANDS)
        val threatsOnly = HeatmapClusterEngine.filterEncounters(
            encounters = encounters,
            mode = HeatmapFilterMode.ALL,
            visibleBands = RadarAppState.visibleHeatmapBands.value
        )
        assertEquals(4 - 1, threatsOnly.size)

        RadarAppState.setVisibleHeatmapBands(emptySet())
        assertTrue(
            HeatmapClusterEngine.filterEncounters(
                encounters = encounters,
                mode = HeatmapFilterMode.ALL,
                visibleBands = RadarAppState.visibleHeatmapBands.value
            ).isEmpty()
        )
    }

    @Test
    fun `Instant Mute enforces 30s max countdown deadline and suppresses radar TTS without burning cooldown`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = AlertAudioManager(context)
        val alert = UnidenAlert(
            id = "ka_347",
            band = RadarBand.KA,
            frequencyGhz = 34.705,
            signalBars = 6,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )

        val t0 = 5_000_000L
        assertFalse(RadarAppState.isInstantMuteActive(t0))
        assertEquals(0, RadarAppState.remainingInstantMuteSeconds(t0))

        RadarAppState.activateInstantMute(durationMs = RadarAppState.INSTANT_MUTE_DURATION_MS, nowMs = t0)
        assertTrue(RadarAppState.isInstantMuteActive(t0))
        assertEquals(30, RadarAppState.remainingInstantMuteSeconds(t0))
        assertEquals(1, RadarAppState.remainingInstantMuteSeconds(t0 + 29_500L))
        assertFalse(audioManager.shouldAnnounceRadar(alert, nowMs = t0 + 10_000L))

        // At exact 30s expiration boundary, Instant Mute auto-expires and radar alert announces immediately
        assertFalse(RadarAppState.isInstantMuteActive(t0 + 30_000L))
        assertEquals(0, RadarAppState.remainingInstantMuteSeconds(t0 + 30_000L))
        assertTrue(audioManager.shouldAnnounceRadar(alert, nowMs = t0 + 30_000L))

        // Early cancellation restores audio immediately
        RadarAppState.activateInstantMute(nowMs = t0 + 100_000L)
        assertTrue(RadarAppState.isInstantMuteActive(t0 + 101_000L))
        RadarAppState.cancelInstantMute()
        assertFalse(RadarAppState.isInstantMuteActive(t0 + 101_000L))
        audioManager.shutdown()
    }

    @Test
    fun `RadarFrequencyChartCard, BandFilterMenu, and InstantMuteHudFab work interactively in Compose`() {
        val nowMs = 1_730_000_000_000L
        val encounters = listOf(
            AlertEncounter(
                id = "c1",
                lat = 34.05,
                lng = -118.24,
                roadName = "I-10 East",
                band = RadarBand.KA,
                frequencyGhz = 34.702,
                startedAtMs = nowMs - 1_200_000L,
                endedAtMs = nowMs - 1_200_000L
            ),
            AlertEncounter(
                id = "c2",
                lat = 34.05,
                lng = -118.24,
                roadName = "I-10 East",
                band = RadarBand.LASER,
                startedAtMs = nowMs - 600_000L,
                endedAtMs = nowMs - 600_000L
            )
        )
        var selectedWindow by mutableStateOf(ChartTimeWindow.LAST_24H)
        var visibleBands by mutableStateOf(RadarBandFilterGroup.ALL_BANDS)
        var muteRemaining by mutableIntStateOf(0)

        composeRule.setContent {
            val series = RadarFrequencyChartEngine.buildSeries(
                encounters = encounters,
                window = selectedWindow,
                visibleBands = visibleBands,
                nowMs = nowMs
            )
            RadarHudTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    RadarFrequencyChartCard(
                        series = series,
                        selectedWindow = selectedWindow,
                        onSelectWindow = { selectedWindow = it }
                    )
                    MapLayersControlCard(
                        settings = RadarHudSettings(showHeatmapLayer = true),
                        heatmapFilterMode = HeatmapFilterMode.ALL,
                        totalEncounters = encounters.size,
                        filteredEncountersCount = encounters.size,
                        clusters = emptyList(),
                        aircraftTargets = emptyList(),
                        selectedClusterId = null,
                        isTaggingEncounters = false,
                        onToggleHeatmap = {},
                        onToggleWeatherRadar = {},
                        onToggleAircraft = {},
                        onSelectHeatmapFilter = {},
                        onAiTagEncounters = {},
                        onSelectCluster = {},
                        visibleBands = visibleBands,
                        onToggleBandGroup = { group ->
                            val present = group.bands.all { it in visibleBands }
                            visibleBands = if (present) visibleBands - group.bands else visibleBands + group.bands
                        },
                        onSetVisibleBands = { visibleBands = it }
                    )
                    InstantMuteHudFab(
                        remainingSeconds = muteRemaining,
                        onClick = {
                            muteRemaining = if (muteRemaining > 0) 0 else 30
                        }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Verify RadarFrequencyChartCard displays peak, corridor name, and switches windows
        composeRule.onNodeWithTag("radar_frequency_chart_card").assertIsDisplayed()
        composeRule.onNodeWithTag("radar_frequency_chart_canvas").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("chart_selected_bucket_detail").assertIsDisplayed()
        composeRule.onNodeWithText("PEAK 2").assertIsDisplayed()
        composeRule.onNodeWithTag("chart_window_last_7d").performClick()
        composeRule.waitForIdle()
        assertEquals(ChartTimeWindow.LAST_7D, selectedWindow)

        // 2. Verify Band Filter Menu opens and toggles K-Band + Ka/Laser preset + Show All
        composeRule.onNodeWithTag("layers_band_filter_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("band_filter_item_k_band").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertFalse(RadarBand.K in visibleBands)
        composeRule.onNodeWithTag("band_filter_preset_threats").performClick()
        composeRule.waitForIdle()
        assertEquals(RadarBandFilterGroup.THREAT_BANDS, visibleBands)
        composeRule.onNodeWithTag("band_filter_preset_all").performClick()
        composeRule.waitForIdle()
        assertEquals(RadarBandFilterGroup.ALL_BANDS, visibleBands)

        // 3. Verify High-Contrast Instant Mute FAB starts 30s countdown on 1 tap and unmutes on 2nd tap
        composeRule.onNodeWithTag("instant_mute_fab").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("INSTANT MUTE").assertIsDisplayed()
        composeRule.onNodeWithTag("instant_mute_fab").performClick()
        composeRule.waitForIdle()
        assertEquals(30, muteRemaining)
        composeRule.onNodeWithText("MUTED • 30s").assertIsDisplayed()
        composeRule.onNodeWithTag("instant_mute_fab").performClick()
        composeRule.waitForIdle()
        assertEquals(0, muteRemaining)
        composeRule.onNodeWithText("INSTANT MUTE").assertIsDisplayed()
    }
}
