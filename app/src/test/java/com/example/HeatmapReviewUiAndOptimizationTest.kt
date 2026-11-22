package com.example

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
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
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.example.db.AlertDatabaseRepository
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.RadarAlertDatabase
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.AutoMuteSuggestion
import com.example.heatmap.HeatmapAlertGroup
import com.example.phone.AutoMuteSuggestionCard
import com.example.phone.HeatmapGroupInspectorCard
import com.example.phone.SavedAutoMuteZoneCard
import com.example.sabre.SabreBroadcastReceiver
import com.example.state.AlertEncounter
import com.example.state.FilterMode
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HeatmapReviewUiAndOptimizationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var db: RadarAlertDatabase
    private lateinit var repository: AlertDatabaseRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = RadarAlertDatabase.createInMemoryForTest(app)
        repository = AlertDatabaseRepository(db, appContext = null)
        SabreBroadcastReceiver.activeZonesOverrideForTest = null
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.NO_FIX)
    }

    @After
    fun tearDown() {
        SabreBroadcastReceiver.activeZonesOverrideForTest = null
        db.close()
    }

    @Test
    fun `HeatmapGroupInspectorCard allows radius selection and auto-mute for K band while protecting Ka band`() {
        val kGroup = HeatmapAlertGroup(
            id = "rgrp_k_cvs",
            source = AlertSource.RADAR,
            centerLat = 34.0522,
            centerLng = -118.2437,
            roadName = "Ventura Blvd",
            hitCount = 6,
            radarBand = RadarBand.K,
            frequencyGhz = 24.150,
            avgPeakBars = 2.1,
            maxPeakBars = 3,
            peakHoursSummary = "Afternoon (12–6 PM)",
            isProtectedKaOrLaser = false,
            canAutoMute = true,
            suggestedRadiusMeters = 180.0
        )
        val kaGroup = HeatmapAlertGroup(
            id = "rgrp_ka_chp",
            source = AlertSource.RADAR,
            centerLat = 34.0600,
            centerLng = -118.2500,
            roadName = "US-101 North",
            hitCount = 4,
            radarBand = RadarBand.KA,
            frequencyGhz = 34.705,
            avgPeakBars = 6.0,
            maxPeakBars = 8,
            peakHoursSummary = "Morning (6 AM–12 PM)",
            isProtectedKaOrLaser = true,
            canAutoMute = false,
            suggestedRadiusMeters = 180.0
        )

        var activeGroup by mutableStateOf(kGroup)
        var mutedGroupId: String? = null
        var mutedRadius = 0.0
        var dismissed = false

        composeRule.setContent {
            RadarHudTheme {
                HeatmapGroupInspectorCard(
                    group = activeGroup,
                    onAutoMuteGroup = { g, radius ->
                        mutedGroupId = g.id
                        mutedRadius = radius
                    },
                    onDismiss = { dismissed = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("heatmap_group_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("zone_radius_400").performClick()
        composeRule.onNodeWithTag("auto_mute_group_button").performClick()
        composeRule.waitForIdle()

        assertEquals(kGroup.id, mutedGroupId)
        assertEquals(400.0, mutedRadius, 0.01)
        composeRule.onNodeWithTag("protected_ka_laser_badge").assertDoesNotExist()

        // Switch to protected Ka group -> Auto-Mute button must disappear and crimson protection badge must show
        composeRule.runOnIdle { activeGroup = kaGroup }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("protected_ka_laser_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("auto_mute_group_button").assertDoesNotExist()

        composeRule.onNodeWithTag("close_group_inspector_button").performClick()
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun `AutoMuteSuggestionCard and SavedAutoMuteZoneCard dispatch accept, reject, locate, toggle, and delete actions`() {
        val suggestion = AutoMuteSuggestion(
            id = "sug_K_24.15_34052_-118244",
            fingerprintKey = "K_24.15_34052_-118244",
            centerLat = 34.0522,
            centerLng = -118.2437,
            roadName = "Pharmacy Automatic Door",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            hitCount = 4,
            distinctPasses = 4,
            avgPeakBars = 2.0,
            maxPeakBars = 3,
            spanDays = 5,
            recommendedRadiusMeters = 180.0,
            confidencePercent = 94,
            reasonSummary = "Static low-signal K 24.150 GHz • 4 passes over 5 days • avg 2.0/8 bars",
            lastSeenMs = 1_750_000_000_000L
        )
        val savedZone = AutoMuteZoneEntity(
            id = "zone_k_1",
            source = AlertSource.RADAR.name,
            lat = 34.0522,
            lng = -118.2437,
            radiusMeters = 250.0,
            radarBand = RadarBand.K.name,
            frequencyGhz = 24.150,
            roadName = "Pharmacy Automatic Door",
            origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
            enabled = true
        )

        var focusedSuggestion: String? = null
        var acceptedSuggestion: String? = null
        var rejectedSuggestion: String? = null
        var locatedZoneId: String? = null
        var toggledZoneId: String? = null
        var deletedZoneId: String? = null

        composeRule.setContent {
            RadarHudTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    AutoMuteSuggestionCard(
                        suggestion = suggestion,
                        onFocusOnMap = { focusedSuggestion = it.fingerprintKey },
                        onAccept = { acceptedSuggestion = it.fingerprintKey },
                        onReject = { rejectedSuggestion = it.fingerprintKey }
                    )
                    SavedAutoMuteZoneCard(
                        zone = savedZone,
                        onFocusOnMap = { locatedZoneId = it.id },
                        onToggleEnabled = { toggledZoneId = it },
                        onDelete = { deletedZoneId = it }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("suggestion_card_${suggestion.fingerprintKey}").performScrollTo().performClick()
        composeRule.onNodeWithTag("accept_suggestion_${suggestion.fingerprintKey}").performScrollTo().performClick()
        composeRule.onNodeWithTag("reject_suggestion_${suggestion.fingerprintKey}").performScrollTo().performClick()
        composeRule.onNodeWithTag("locate_zone_${savedZone.id}").performScrollTo().performClick()
        composeRule.onNodeWithTag("toggle_zone_${savedZone.id}").performScrollTo().performClick()
        composeRule.onNodeWithTag("delete_zone_${savedZone.id}").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(suggestion.fingerprintKey, focusedSuggestion)
        assertEquals(suggestion.fingerprintKey, acceptedSuggestion)
        assertEquals(suggestion.fingerprintKey, rejectedSuggestion)
        assertEquals(savedZone.id, locatedZoneId)
        assertEquals(savedZone.id, toggledZoneId)
        assertEquals(savedZone.id, deletedZoneId)
    }

    @Test
    fun `5-tab phone navigation includes dedicated Heatmap tab route`() {
        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            RadarHudTheme {
                NavHost(navController = navController, startDestination = "cockpit") {
                    composable("cockpit") {}
                    composable("navigate") {}
                    composable("heatmap") {}
                    composable("devices") {}
                    composable("settings") {}
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            navigateToTab(navController, "heatmap")
        }
        composeRule.waitForIdle()
        assertEquals("heatmap", navController.currentDestination?.route)
        assertEquals("Heatmap", app.getString(R.string.nav_heatmap))
    }

    @Test
    fun `AlertDatabaseRepository SABRE delta upserts write only inserted or changed rows`() = runBlocking {
        val t0 = 1_760_000_000_000L
        val police1 = RoadAlert(
            id = "sabre_p1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Hidden on median",
            lat = 34.0500,
            lng = -118.2500,
            timestampSec = t0 / 1_000L,
            confidenceThumbs = 4,
            roadName = "I-10"
        )
        val cam1 = RoadAlert(
            id = "sabre_c1",
            type = SabreAlertType.CAMERA,
            label = "Camera",
            description = "Red light cam",
            lat = 34.0900,
            lng = -118.2900,
            timestampSec = t0 / 1_000L,
            confidenceThumbs = 3,
            roadName = "Sunset Blvd"
        )

        // First poll inserts both rows
        val firstDelta = repository.recordSabreAlertsDeltaCount(listOf(police1, cam1), nowMs = t0)
        assertEquals(2, firstDelta)

        // Identical poll at same timestamp produces 0 SQLite writes
        val unchangedDelta = repository.recordSabreAlertsDeltaCount(listOf(police1, cam1), nowMs = t0)
        assertEquals(0, unchangedDelta)

        // Adding 1 brand-new alert alongside unchanged alerts writes only the 1 new row
        val hazardNew = RoadAlert(
            id = "sabre_h1",
            type = SabreAlertType.HAZARD,
            label = "Hazard",
            description = "Debris",
            lat = 34.1300,
            lng = -118.3300,
            timestampSec = t0 / 1_000L,
            confidenceThumbs = 2,
            roadName = "US-101"
        )
        val incrementalDelta = repository.recordSabreAlertsDeltaCount(
            listOf(police1, cam1, hazardNew),
            nowMs = t0
        )
        assertEquals(1, incrementalDelta)
        assertEquals(3, repository.getRollingAlertsSnapshot(nowMs = t0).size)
    }

    @Test
    fun `SabreBroadcastReceiver ignores broadcast SABRE alerts inside active auto-mute zones`() {
        val pluginUid = 10455
        val shadowPm = shadowOf(app.packageManager)
        val appInfo = ApplicationInfo().apply {
            packageName = "app.sabre.wzsabre"
            uid = pluginUid
        }
        val pkgInfo = PackageInfo().apply {
            packageName = "app.sabre.wzsabre"
            applicationInfo = appInfo
        }
        shadowPm.installPackage(pkgInfo)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        // Configure an active SABRE auto-mute zone covering the first alert
        SabreBroadcastReceiver.activeZonesOverrideForTest = listOf(
            AutoMuteZoneEntity(
                id = "sabre_zone_muted",
                source = AlertSource.SABRE.name,
                lat = 37.3382,
                lng = -121.8863,
                radiusMeters = 250.0,
                sabreType = SabreAlertType.POLICE.name,
                roadName = "I-280 N",
                enabled = true
            )
        )

        val payload = """
            {
              "protocol_version": 1,
              "data": [
                {
                  "alert_id": "wz-muted-police",
                  "type": "POLICE",
                  "latitude": 37.3383,
                  "longitude": -121.8864,
                  "reliability": 6,
                  "road_name": "I-280 N"
                },
                {
                  "alert_id": "wz-active-camera",
                  "type": "CAMERA",
                  "latitude": 37.3600,
                  "longitude": -121.9100,
                  "reliability": 8,
                  "road_name": "US-101 S"
                }
              ]
            }
        """.trimIndent()

        val intent = Intent("${app.packageName}.SABRE_FETCH_RESPONSE").apply {
            putExtra("data", payload)
        }
        val outcome = SabreBroadcastReceiver.processValidatedIntent(
            context = app,
            intent = intent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = pluginUid
        )

        assertTrue(outcome.accepted)
        val published = RadarAppState.rawSabreAlerts.value
        assertEquals(1, published.size)
        assertEquals("wz-active-camera", published.first().id)
    }

    @Test
    fun `AutoMuteIntelligenceEngine bounding-box fast path matches geometry including antimeridian and pre-filtered equivalence`() {
        // Inside 200m radius (~90m apart)
        assertTrue(
            AutoMuteIntelligenceEngine.isWithinBoundingBox(
                lat1 = 34.0522,
                lng1 = -118.2437,
                lat2 = 34.0530,
                lng2 = -118.2437,
                radiusMeters = 200.0
            )
        )
        // Far away (different city) -> rejected immediately before haversine
        assertFalse(
            AutoMuteIntelligenceEngine.isWithinBoundingBox(
                lat1 = 34.0522,
                lng1 = -118.2437,
                lat2 = 40.7128,
                lng2 = -74.0060,
                radiusMeters = 200.0
            )
        )
        // Antimeridian wraparound (~180m across +/-180 deg)
        assertTrue(
            AutoMuteIntelligenceEngine.isWithinBoundingBox(
                lat1 = 0.0,
                lng1 = 179.9992,
                lat2 = 0.0,
                lng2 = -179.9992,
                radiusMeters = 250.0
            )
        )

        // Pre-filtered buildUnifiedHeatmapGroups matches unfiltered buildUnifiedHeatmapGroups identically
        val now = 1_760_000_000_000L
        val radarEncounters = listOf(
            AlertEncounter(
                id = "r1",
                lat = 34.0500,
                lng = -118.2500,
                band = RadarBand.K,
                frequencyGhz = 24.150,
                peakBars = 2,
                startedAtMs = now - 5_000L,
                endedAtMs = now
            ),
            AlertEncounter(
                id = "r2",
                lat = 34.1000,
                lng = -118.3000,
                band = RadarBand.KA,
                frequencyGhz = 34.700,
                peakBars = 6,
                startedAtMs = now - 4_000L,
                endedAtMs = now
            )
        )
        val sabreHistory = listOf(
            SabreHistoricalAlert(
                id = "s1",
                lat = 34.0700,
                lng = -118.2700,
                type = SabreAlertType.POLICE,
                roadName = "I-10",
                hitCount = 2,
                firstSeenMs = now - 10_000L,
                lastSeenMs = now
            )
        )
        val zones = listOf(
            AutoMuteZoneEntity(
                id = "z1",
                source = AlertSource.RADAR.name,
                lat = 34.0500,
                lng = -118.2500,
                radiusMeters = 200.0,
                radarBand = RadarBand.K.name,
                frequencyGhz = 24.150,
                enabled = true
            )
        )

        val direct = AutoMuteIntelligenceEngine.buildUnifiedHeatmapGroups(
            radarEncounters = radarEncounters,
            sabreAlerts = sabreHistory,
            zones = zones
        )
        val preFilteredRadar = AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(radarEncounters, zones)
        val preFilteredSabre = AutoMuteIntelligenceEngine.filterUnmutedSabreHistory(sabreHistory, zones)
        val preFiltered = AutoMuteIntelligenceEngine.buildUnifiedHeatmapGroups(
            radarEncounters = preFilteredRadar,
            sabreAlerts = preFilteredSabre,
            zones = emptyList(),
            alreadyZoneFiltered = true
        )

        assertEquals(direct, preFiltered)
        assertEquals(2, preFiltered.size) // Ka radar + SABRE (muted K excluded)
    }
}
