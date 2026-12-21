package com.example

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.location.Location
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.auto.AutoRouteOverviewOverlayView
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.HotspotCountdownAlertView
import com.example.auto.RadarNavSurfaceController
import com.example.auto.RouteOverviewAutoStartController
import com.example.auto.TurnSubPillBinder
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.phone.AboutHeaderCard
import com.example.phone.RDFORUM_URL
import com.example.phone.RouteDeltaPillModel
import com.example.phone.formatCockpitEvEfficiencySummary
import com.example.phone.openExternalWebPage
import com.example.service.AddressDisplayFormatter
import com.example.service.OsmCameraSyncLogger
import com.example.service.SpeedAutoZoomController
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.ActiveTripTelemetry
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.DriverModeSilo
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.GpsLossMuteState
import com.example.state.HighwayFollowZoomMode
import com.example.state.LatLngPoint
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RouteDestination
import com.example.state.UnidenConnectionState
import com.example.state.VehicleProfile
import com.example.trip.TripSessionTracker
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1118VerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetSharedState()
    }

    @After
    fun tearDown() {
        resetSharedState()
    }

    private fun resetSharedState() {
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.setR8Muted(false, dispatchHardwareCommand = false)
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.applyActiveVehicleProfile(VehicleProfile.presetMachE())
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.UNIDEN_R8)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateCarHardwareEnergyProfile(null)
        RadarAppState.resetEvTripBaseline(clearEnergyReadings = true)
        RadarAppState.updateActiveTrip(ActiveTripTelemetry())
        RadarAppState.updateLocation(Location("reset").apply { speed = 0f })
        RadarAppState.clearThreatBanner()
    }

    @Test
    fun item1_evEfficiencyAndCachedRouteEstimate_stayAccurateWithoutFlickering() {
        val avgMiPerKwh = EvRangeEstimator.computeTripAvgMiPerKwh(
            tripDrivenMiles = 14.0,
            startBatteryPercent = 80f,
            currentBatteryPercent = 75f,
            usableBatteryKwh = 88.0
        )
        assertNotNull(avgMiPerKwh)
        assertEquals(14.0 / 4.4, avgMiPerKwh!!, 0.01)

        // Rolling efficiency ignores duplicate <0.05% SoC ticks and computes valid >=2.0 mi window
        var samples: List<EvRangeEstimator.EvEfficiencySample> = emptyList()
        samples = EvRangeEstimator.appendEfficiencySample(samples, 0.0, 80.0f, 1_000L)
        samples = EvRangeEstimator.appendEfficiencySample(samples, 0.5, 80.02f, 20_000L)
        assertEquals(1, samples.size)
        samples = EvRangeEstimator.appendEfficiencySample(samples, 2.5, 79.0f, 95_000L)
        val recMiPerKwh = EvRangeEstimator.computeRecentWindowMiPerKwh(samples, usableBatteryKwh = 88.0)
        assertNotNull(recMiPerKwh)
        assertEquals(2.5 / 0.88, recMiPerKwh!!, 0.01)

        // Imperial and Metric formatting across AA Free-Drive and Phone Cockpit
        val nowMs = 500_000L
        val evState = EvTelemetryState(
            batteryPercent = 75f,
            currentRangeMiles = 200.0,
            tripAvgMiPerKwh = 3.2,
            recentWindowMiPerKwh = 3.8,
            isElectricSourceActive = true,
            updatedAtMs = nowMs
        )
        assertEquals(
            "⚡ 75% • 200 mi",
            TurnSubPillBinder.formatFreeDriveEvTelemetry(evState, useMetricUnits = false, nowMs = nowMs)
        )
        assertEquals(
            "Avg: 5.1 • Ins: 6.1",
            TurnSubPillBinder.formatEvEfficiencySummary(
                evState,
                useMetricUnits = true,
                nowMs = nowMs,
                efficiencyUnit = com.example.state.EvEfficiencyUnit.KM_PER_KWH
            )
        )
        assertEquals(
            "Avg: 3.2 • Ins: 3.8",
            formatCockpitEvEfficiencySummary(evState, useMetricUnits = false, nowMs = nowMs)
        )

        // Cached EV route estimate survives null live EnergyLevel tick and stays steady across 1s countdown binds
        RadarAppState.updateActiveTrip(
            ActiveTripTelemetry(startedAtMs = 1_000L, distanceMeters = 10.0 * 1609.344)
        )
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 76f,
            rangeRemainingMeters = 321_868f,
            isLow = false,
            updatedAtMs = nowMs
        )
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = null,
            rangeRemainingMeters = null,
            isLow = null,
            updatedAtMs = nowMs + 1_000L
        )
        val cachedEstimate = RadarAppState.estimateRouteEvUsage(distanceMeters = 32_187, useMetricUnits = false)
        assertNotNull(cachedEstimate)

        val overview = AutoRouteOverviewOverlayView(context)
        val dest = RouteDestination(
            placeId = "dest_1",
            name = "Home",
            address = "123 Main St",
            lat = 37.33,
            lng = -122.03
        )
        val plan = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(37.30, -122.00), LatLngPoint(37.33, -122.03)),
            steps = emptyList(),
            totalDistanceMeters = 32_187,
            totalDurationSeconds = 1_800,
            routeSummary = "I-280 N"
        )
        overview.updateState(
            destination = dest,
            alternatives = listOf(plan),
            selectedIndex = 0,
            autoStartSnapshot = RouteOverviewAutoStartController.Snapshot(
                isOverviewActive = true,
                isCountingDown = true,
                remainingSeconds = 5
            ),
            isNight = true,
            evUsageEstimate = cachedEstimate
        )
        val firstChipText = overview.evChipText
        assertEquals(View.VISIBLE, overview.evChipVisibility)
        assertTrue(firstChipText.contains("⚡"))

        overview.updateState(
            destination = dest,
            alternatives = listOf(plan),
            selectedIndex = 0,
            autoStartSnapshot = RouteOverviewAutoStartController.Snapshot(
                isOverviewActive = true,
                isCountingDown = true,
                remainingSeconds = 4
            ),
            isNight = true,
            evUsageEstimate = null
        )
        assertEquals(View.VISIBLE, overview.evChipVisibility)
        assertEquals(firstChipText, overview.evChipText)
    }

    @Test
    fun item2_aaAltRoutePills_heatmapDimming_andHighwayFollowZoom() {
        assertEquals(25.0f, RadarNavSurfaceController.ENLARGED_ROUTE_PILL_TEXT_SIZE_SP, 0.01f)

        val savingDelta = EvRangeEstimator.computeRouteBatteryDelta(
            primaryDistanceMeters = 16_093,
            alternativeDistanceMeters = 12_875,
            milesPerPercent = 2.0
        )
        val negligibleDelta = EvRangeEstimator.computeRouteBatteryDelta(
            primaryDistanceMeters = 16_093,
            alternativeDistanceMeters = 16_050,
            milesPerPercent = 2.0
        )
        val basePill = RouteDeltaPillModel(
            text = "+2 min",
            deltaMinutes = 2,
            totalMinutes = 24,
            isFaster = false,
            isSameEta = false
        )
        assertEquals("+2 min • ⚡ +1.0%", RadarNavSurfaceController.formatRouteOverviewPillLabel(basePill.text, savingDelta))
        assertEquals("+2 min", RadarNavSurfaceController.formatRouteOverviewPillLabel(basePill.text, negligibleDelta))

        // Both RF and WzSabre heatmaps dim to ~28% (71) and render below AA route overview pills
        val mapView = MapView(context)
        val rfOverlay = HeatmapOsmdroidOverlay(RadarHeatmapTileProvider(), HeatmapOsmdroidOverlay.LAYER_ID_RADAR_RF)
        val sabreOverlay = HeatmapOsmdroidOverlay(
            RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP),
            HeatmapOsmdroidOverlay.LAYER_ID_SABRE_TRAP
        )
        val pillMarker = Marker(mapView)
        val overlays = mutableListOf<Overlay>(pillMarker, rfOverlay, sabreOverlay)

        CarMapOverlayRenderer.enforcePersistentLayerOrder(
            overlays = overlays,
            rfHeatmapOverlay = rfOverlay,
            sabreHeatmapOverlay = sabreOverlay,
            routeOverviewPillMarkers = listOf(pillMarker),
            isActiveNavigation = false,
            isRouteOverview = true
        )
        assertEquals(HeatmapOsmdroidOverlay.ROUTE_OVERVIEW_DIMMED_ALPHA, rfOverlay.currentEffectiveDrawAlpha())
        assertEquals(HeatmapOsmdroidOverlay.ROUTE_OVERVIEW_DIMMED_ALPHA, sabreOverlay.currentEffectiveDrawAlpha())
        assertTrue(overlays.indexOf(pillMarker) > overlays.indexOf(rfOverlay))
        assertTrue(overlays.indexOf(pillMarker) > overlays.indexOf(sabreOverlay))

        // HighwayFollowZoomMode: TIGHT default (migrated), per-profile JSON persistence, TIGHT 14.8 floor across 45-50 mph
        val defaultSettings = RadarHudSettings()
        assertEquals(HighwayFollowZoomMode.TIGHT, defaultSettings.highwayFollowZoomMode)
        val wideProfileJson = DriverModeSilo.encodeProfileSnapshot(
            defaultSettings.copy(highwayFollowZoomMode = HighwayFollowZoomMode.WIDE)
        )
        assertEquals(
            HighwayFollowZoomMode.WIDE,
            DriverModeSilo.decodeProfileSnapshot(wideProfileJson, defaultSettings).highwayFollowZoomMode
        )

        val wideOffset = RadarNavSurfaceController.resolveEffectiveZoomOffset(
            speedMph = 65.0,
            baseZoomOffset = 0.0,
            highwayFollowZoomMode = HighwayFollowZoomMode.WIDE
        )
        val tightOffset = RadarNavSurfaceController.resolveEffectiveZoomOffset(
            speedMph = 65.0,
            baseZoomOffset = 0.0,
            highwayFollowZoomMode = HighwayFollowZoomMode.TIGHT
        )
        assertEquals(0.0, wideOffset, 0.001)
        val tightZoom = SpeedAutoZoomController.targetZoomForSpeed(
            speedMph = 65.0,
            distanceToNextTurnMeters = null,
            isSatelliteMode = false,
            zoomOffset = tightOffset
        )
        assertTrue(tightZoom >= RadarNavSurfaceController.TIGHT_HIGHWAY_ZOOM_FLOOR - 0.01)
    }

    @Test
    fun item3_sessionNonBsmCounter_countsDistinctHitsOnceAndExcludesBsmFalses() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val audioManager = AlertAudioManager(context)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val tripTracker = TripSessionTracker()
        val tripStartMs = 1_000_000L
        tripTracker.startSession(nowMs = tripStartMs)
        RadarAppState.updateActiveTrip(ActiveTripTelemetry(startedAtMs = tripStartMs))

        val coordinator = UnidenTelemetryCoordinator(
            context = context,
            scope = scope,
            bleManager = bleManager,
            audioManager = audioManager,
            tripTracker = tripTracker,
            sendActiveAdapterCommand = { true },
            clockMs = { tripStartMs + 5_000L }
        )
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }

        try {
            val movingLoc = Location("test").apply {
                latitude = 37.330
                longitude = -122.030
                speed = 20.0f // ~44.7 mph
            }
            RadarAppState.updateLocation(movingLoc)
            RadarAppState.updateSettings(RadarHudSettings(bsmFilterEnabled = true, autoLockoutsEnabled = true))

            // 1. Locked-out non-BSM K hit (code = 4) repeated twice within continuity window -> counts once
            val lockedOutK = Bogey(
                id = "k_lockout",
                band = RadarBand.K,
                frequencyMhz = 24_150,
                signalStrength = 5,
                direction = RadarDirection.FRONT,
                isPriority = true,
                isMuted = true,
                hardwareMuteCode = 4
            )
            coordinator.handleBogeyFrame(
                bogeys = listOf(lockedOutK),
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R8,
                nowMs = tripStartMs + 5_000L,
                onCompletedEncounter = {}
            )
            coordinator.handleBogeyFrame(
                bogeys = listOf(lockedOutK),
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R8,
                nowMs = tripStartMs + 6_000L,
                onCompletedEncounter = {}
            )

            // 2. Quiet-Ride Ka hit (code = 6) -> counts once
            val quietRideKa = Bogey(
                id = "ka_qr",
                band = RadarBand.KA,
                frequencyMhz = 34_710,
                signalStrength = 6,
                direction = RadarDirection.FRONT,
                isPriority = true,
                isMuted = true,
                hardwareMuteCode = 6
            )
            coordinator.handleBogeyFrame(
                bogeys = listOf(quietRideKa),
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R8,
                nowMs = tripStartMs + 7_000L,
                onCompletedEncounter = {}
            )

            // 3. BSM-filtered K-band false (Honda/Acura 24.200 GHz at 2/8 bars) -> excluded
            val hondaBsm = Bogey(
                id = "k_bsm",
                band = RadarBand.K,
                frequencyMhz = 24_200,
                signalStrength = 2,
                direction = RadarDirection.SIDE,
                isPriority = true
            )
            coordinator.handleBogeyFrame(
                bogeys = listOf(hondaBsm),
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R8,
                nowMs = tripStartMs + 20_000L,
                onCompletedEncounter = {}
            )

            val counts = RadarAppState.activeTrip.value.radarBandCounts
            assertEquals(1, counts[RadarBand.K] ?: 0)
            assertEquals(1, counts[RadarBand.KA] ?: 0)
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun item4_drivewayStreetDebounce_hotspotPrecision_andOsmSyncLogPersistence() {
        // 4a. Low-speed (<10 mph) driveway cross-street debounce (>=2.5s stable heading or >=25m)
        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
        assertEquals(
            "Oak Ln",
            debouncer.evaluate("Oak Ln", "Elm Ave", speedMph = 4.0, lat = 37.3000, lng = -122.0000, bearingDeg = 90.0, nowMs = 1_000L)
        )
        assertEquals(
            "Oak Ln",
            debouncer.evaluate("Oak Ln", "Elm Ave", speedMph = 4.0, lat = 37.3000, lng = -122.0000, bearingDeg = 92.0, nowMs = 2_500L)
        )
        assertEquals(
            "Elm Ave",
            debouncer.evaluate("Oak Ln", "Elm Ave", speedMph = 4.0, lat = 37.3000, lng = -122.0000, bearingDeg = 91.0, nowMs = 3_600L)
        )

        // Active route start preference (<=20 m)
        assertEquals(
            "Pine St",
            AddressDisplayFormatter.resolveRouteStartPreferredStreet(
                currentLat = 37.30005,
                currentLng = -122.00005,
                routeStartLat = 37.30000,
                routeStartLng = -122.00000,
                activeNavCurrentRoad = "Pine St",
                activeStepRoadName = "Pine St",
                firstStepRoadName = "Pine St"
            )
        )
        assertNull(
            AddressDisplayFormatter.resolveRouteStartPreferredStreet(
                currentLat = 37.30100,
                currentLng = -122.00100,
                routeStartLat = 37.30000,
                routeStartLng = -122.00000,
                activeNavCurrentRoad = "Pine St",
                activeStepRoadName = "Pine St",
                firstStepRoadName = "Pine St"
            )
        )

        // 4b. HotspotCountdownAlertView 3-decimal GHz precision
        assertEquals(
            "K 24.119 GHz • 7×",
            HotspotCountdownAlertView.formatCompactHotspotSubtitle(RadarBand.K, 24.1194, 7)
        )

        // 4c. OsmCameraSyncLogger persists entries across simulated restart
        OsmCameraSyncLogger.clearLog(context)
        OsmCameraSyncLogger.logSyncSuccess(
            context = context,
            speedCount = 42,
            redLightCount = 11,
            combinedCount = 2,
            totalCount = 55,
            mirrorLabel = "Primary",
            nowMs = 1_700_000_000_000L
        )
        val statsAfterRestart = OsmCameraSyncLogger.refreshStats(context)
        assertEquals(1, statsAfterRestart.entryCount)
        assertTrue(OsmCameraSyncLogger.readLogContent(context).contains("SC=42 RLC=11 Total=55"))
    }

    @Test
    fun item5_aboutScreenCredits_includesVortexAndRdForumLink_withoutSpoilers() {
        composeRule.setContent {
            RadarHudTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    AboutHeaderCard(onVersionTap = {})
                }
            }
        }

        composeRule.onNodeWithTag("about_attribution_row").performScrollTo().performClick()
        composeRule.onNodeWithTag("about_attribution_expanded_text", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Vortex", substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("about_credits_rdforum_link").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("https://www.rdforum.org/", substring = true, useUnmergedTree = true).assertIsDisplayed()

        val creditsText = context.getString(R.string.about_credits_vortex_thanks)
        assertFalse(creditsText.contains("7-tap", ignoreCase = true))
        assertFalse(creditsText.contains("Diagnostics", ignoreCase = true))

        // Verify ACTION_VIEW intent dispatch & graceful no-browser Toast fallback
        Shadows.shadowOf(context as Application).clearNextStartedActivities()
        val launched = openExternalWebPage(
            context = context,
            url = RDFORUM_URL,
            fallbackToastMessage = context.getString(R.string.about_credits_rdforum_no_browser_toast)
        )
        assertTrue(launched)
        val startedIntent = Shadows.shadowOf(context as Application).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(RDFORUM_URL, startedIntent.dataString)

        val throwingContext = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent?) {
                throw ActivityNotFoundException("No browser")
            }
        }
        val fallbackLaunched = openExternalWebPage(
            context = throwingContext,
            url = RDFORUM_URL,
            fallbackToastMessage = "No web browser available to open rdforum.org"
        )
        assertFalse(fallbackLaunched)
        assertEquals("No web browser available to open rdforum.org", ShadowToast.getTextOfLatestToast())
    }
}
