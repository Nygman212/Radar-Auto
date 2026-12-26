package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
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
import com.example.heatmap.AlertEncounterStore
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.phone.ClusterInspectorCard
import com.example.phone.HeatmapDensityLegendPill
import com.example.phone.HudSpeedRadarGaugeOverlay
import com.example.phone.MapLayersControlCard
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.HeatMapCluster
import com.example.state.HeatmapFilterMode
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HeatmapHudComposeAndPerfTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `HeatmapDensityLegendPill and MapLayersControlCard display trap density and dispatch interactions`() {
        val sampleCluster = HeatMapCluster(
            id = "cluster_trap_1",
            centerLat = 34.0522,
            centerLng = -118.2437,
            roadName = "I-10 East",
            encounterCount = 5,
            threatScore = 18.5,
            dominantBand = RadarBand.KA,
            dominantFrequencyGhz = 34.705,
            dominantTags = listOf(AlertClassTag.LEO_KA_STALKER_347, AlertClassTag.INSTANT_ON_TRAP),
            peakHoursSummary = "Morning (6 AM–12 PM)",
            latestAiExplanation = "Frequent CHP Stalker 34.7 speed trap behind overpass.",
            encounters = emptyList()
        )

        var selectedCluster: HeatMapCluster? = null
        var toggledHeatmap = false
        var selectedFilter: HeatmapFilterMode? = null

        composeRule.setContent {
            RadarHudTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    HeatmapDensityLegendPill(clusterCount = 3, encounterCount = 12)
                    MapLayersControlCard(
                        settings = RadarHudSettings(showHeatmapLayer = true),
                        heatmapFilterMode = HeatmapFilterMode.ALL,
                        totalEncounters = 12,
                        filteredEncountersCount = 12,
                        clusters = listOf(sampleCluster),
                        aircraftTargets = emptyList(),
                        selectedClusterId = null,
                        isTaggingEncounters = false,
                        onToggleHeatmap = { toggledHeatmap = true },
                        onToggleWeatherRadar = {},
                        onToggleAircraft = {},
                        onSelectHeatmapFilter = { selectedFilter = it },
                        onAiTagEncounters = {},
                        onSelectCluster = { selectedCluster = it }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("heatmap_density_legend").assertIsDisplayed()
        composeRule.onNodeWithText("TRAP DENSITY").assertIsDisplayed()
        composeRule.onNodeWithText("3 zones • 12 hits").assertIsDisplayed()

        composeRule.onNodeWithTag("heatmap_filter_ka_leo").performScrollTo().performClick()
        composeRule.onNodeWithTag("hotspot_chip_${sampleCluster.id}").performScrollTo().performClick()
        composeRule.onNodeWithTag("toggle_heatmap_layer").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(HeatmapFilterMode.KA_LEO, selectedFilter)
        assertEquals(sampleCluster.id, selectedCluster?.id)
        assertTrue(toggledHeatmap)
    }

    @Test
    fun `ClusterInspectorCard enforces Ka Laser safety invariant while allowing K lockout`() {
        val kaCluster = HeatMapCluster(
            id = "ka_c",
            centerLat = 34.05,
            centerLng = -118.25,
            roadName = "US-101",
            encounterCount = 4,
            threatScore = 14.0,
            dominantBand = RadarBand.KA,
            dominantFrequencyGhz = 34.702,
            dominantTags = listOf(AlertClassTag.LEO_KA_STALKER_347),
            peakHoursSummary = "Afternoon (12–6 PM)",
            latestAiExplanation = "Repeated Ka 34.7 GHz trap.",
            encounters = emptyList()
        )
        val kCluster = kaCluster.copy(
            id = "k_c",
            dominantBand = RadarBand.K,
            dominantFrequencyGhz = 24.150,
            dominantTags = listOf(AlertClassTag.FIXED_DOOR_OPENER)
        )

        var activeCluster by mutableStateOf(kaCluster)
        var lockedOutId: String? = null
        composeRule.setContent {
            RadarHudTheme {
                ClusterInspectorCard(
                    cluster = activeCluster,
                    isTaggingEncounters = false,
                    onAiTag = {},
                    onLockoutCluster = { lockedOutId = it.id },
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cluster_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithText("Ka/Laser Always On").assertIsDisplayed()
        composeRule.onNodeWithTag("lockout_cluster_button").assertDoesNotExist()

        composeRule.runOnUiThread {
            activeCluster = kCluster
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lockout_cluster_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("k_c", lockedOutId)
    }

    @Test
    fun `Compact HUD Speed Radar Gauge renders on Navigation map overlay`() {
        val kaAlert = UnidenAlert(
            id = "ka_live",
            band = RadarBand.KA,
            frequencyGhz = 34.702,
            signalBars = 6,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        composeRule.setContent {
            RadarHudTheme {
                HudSpeedRadarGaugeOverlay(
                    speedMph = 72.0,
                    speedLimitMph = 65,
                    activeRadar = kaAlert,
                    unidenState = UnidenConnectionState.Connected("Uniden R8", "00:11:22:33:44:55"),
                    isMuted = false,
                    compact = true
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("map_hud_speed_gauge_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("hud_actual_speed_box").assertIsDisplayed()
        composeRule.onNodeWithTag("hud_speed_limit_box").assertIsDisplayed()
        composeRule.onNodeWithText("72").assertIsDisplayed()
        composeRule.onNodeWithText("65").assertIsDisplayed()
    }

    @Test
    fun `AlertEncounterStore filters corrupt coordinates and persists 400-encounter batch cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AlertEncounterStore(context)
        store.clearAll()

        val corrupt = AlertEncounter(id = "bad_nan", lat = Double.NaN, lng = -118.25, band = RadarBand.KA)
        val outOfBounds = AlertEncounter(id = "bad_oob", lat = 95.0, lng = -118.25, band = RadarBand.KA)
        val valid = AlertEncounter(
            id = "good_1",
            lat = 34.0522,
            lng = -118.2437,
            roadName = "I-110",
            band = RadarBand.KA,
            frequencyGhz = 34.705,
            peakBars = 6,
            tags = listOf(AlertClassTag.LEO_KA_STALKER_347)
        )

        store.saveEncounter(corrupt)
        store.saveEncounter(outOfBounds)
        store.saveEncounter(valid)

        val stored = store.encountersFlow.first()
        assertEquals(1, stored.size)
        assertEquals("good_1", stored.first().id)

        // Batch serialize/deserialize check at MAX_ENCOUNTERS cap
        val largeBatch = (1..420).map { idx ->
            valid.copy(
                id = "enc_$idx",
                lat = 34.0 + idx * 0.0005,
                lng = -118.2 - idx * 0.0005
            )
        }
        val json = AlertEncounterStore.serializeEncounters(largeBatch)
        val decoded = AlertEncounterStore.deserializeEncounters(json)
        assertEquals(400, decoded.size)
        assertEquals("enc_1", decoded.first().id)
        assertEquals(listOf(AlertClassTag.LEO_KA_STALKER_347), decoded.first().tags)

        store.clearAll()
    }

    @Test
    fun `RadarHeatmapTileProvider detects coordinate and AI tag updates and HeatmapClusterEngine handles antimeridian wrap`() {
        val base = AlertEncounter(
            id = "mut_1",
            lat = 34.0500,
            lng = -118.2500,
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 3
        )
        val provider = RadarHeatmapTileProvider(listOf(base))
        assertFalse(provider.updateEncounters(listOf(base)))

        val retagged = base.copy(tags = listOf(AlertClassTag.BSM_FALSE_POSITIVE))
        assertFalse(provider.updateEncounters(listOf(retagged)))
        val moved = retagged.copy(lat = 34.0600)
        assertTrue(provider.updateEncounters(listOf(moved)))

        // Antimeridian clustering verification (+179.9995 and -179.9995 are ~111m apart at equator)
        val westEdge = AlertEncounter(id = "w1", lat = 0.0, lng = 179.9995, band = RadarBand.KA, peakBars = 6)
        val eastEdge = AlertEncounter(id = "e1", lat = 0.0, lng = -179.9995, band = RadarBand.KA, peakBars = 6)
        val antimeridianClusters = HeatmapClusterEngine.buildClusters(listOf(westEdge, eastEdge))
        assertEquals(1, antimeridianClusters.size)
        assertEquals(2, antimeridianClusters.first().encounterCount)

        // Multi-segment route corridor early-break test
        val route = (0..50).map { step ->
            LatLngPoint(34.0000 + step * 0.002, -118.2500)
        }
        val trapCluster = HeatMapCluster(
            id = "trap_ahead",
            centerLat = 34.0200,
            centerLng = -118.2500,
            roadName = "I-5",
            encounterCount = 3,
            threatScore = 10.5,
            dominantBand = RadarBand.KA,
            dominantFrequencyGhz = 34.702,
            dominantTags = listOf(AlertClassTag.LEO_KA_STALKER_347),
            peakHoursSummary = "Evening (6 PM–12 AM)",
            latestAiExplanation = null,
            encounters = emptyList()
        )
        val offRouteCluster = trapCluster.copy(
            id = "off_route",
            centerLat = 34.0200,
            centerLng = -118.2100
        )
        val found = HeatmapClusterEngine.findUpcomingThreatClusters(
            carLocation = LatLngPoint(34.0000, -118.2500),
            routePoints = route,
            clusters = listOf(trapCluster, offRouteCluster),
            corridorWidthMeters = 100.0,
            lookaheadMiles = 3.0
        )
        assertEquals(1, found.size)
        assertEquals("trap_ahead", found.first().first.id)
    }
}
