package com.example

import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.location.Location
import android.location.LocationManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoHudTextFit
import com.example.auto.AutoViewportMetrics
import com.example.auto.ClusterNavigationController
import com.example.db.RouteBreadcrumbEntity
import com.example.overlays.BanditAvatarRenderState
import com.example.overlays.PitWallVehicleAvatarRenderer
import com.example.phone.GarageCockpitThemeSection
import com.example.phone.RadarHudViewModel
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.NavigatorHolder
import com.example.service.SessionGeospatialExporter
import com.example.service.SpeedSourceArbitrator
import com.example.service.TomTomRoutingClient
import com.example.state.AmbientWeatherSnapshot
import com.example.state.DeadReckoningState
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteSlotType
import com.example.state.GpsLossMuteState
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.MysteryAnimationFrame
import com.example.state.MysteryVehicleVariant
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.ReactiveAlertHaloMode
import com.example.state.RouteDestination
import com.example.state.SettingsStore
import com.example.state.TelemetrySpeedSource
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.theme.CockpitThemeRepository
import com.example.theme.CockpitThemeSpec
import com.example.theme.CockpitThemeState
import com.example.theme.RuntimeThemeResolver
import com.example.theme.ThemeImportResult
import com.example.theme.ThemePackImporter
import com.example.theme.ThemeUiSpec
import com.example.theme.ThemeVehicleLayers
import com.example.theme.ThemeVehicleSpec
import com.example.theme.ThemeVehicleOverlayCompositor
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.RadarSignalIntelligence
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase9Step99VerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Context

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        clearAllMutes(nowMs = 10_000L)
        RadarAppState.updatePlayCompliantAaLayoutEnabled(false)
        RadarAppState.updateFavoriteDestinations(emptyList())
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
    }

    @After
    fun tearDown() {
        clearAllMutes(nowMs = 20_000L)
        RadarAppState.updatePlayCompliantAaLayoutEnabled(false)
        RadarAppState.updateFavoriteDestinations(emptyList())
    }

    private fun clearAllMutes(nowMs: Long) {
        if (RadarAppState.isUnifiedHudMuted(nowMs)) {
            RadarAppState.toggleUnifiedHudMute(nowMs = nowMs)
        }
        RadarAppState.setManualMuteDeadline(null)
        RadarAppState.cancelInstantMute()
        RadarAppState.clearAutoMuteHold()
        RadarAppState.clearMutedAlertDeadlines()
        RadarAppState.clearManualAlertSuppressionReason()
        RadarAppState.setR8Muted(false)
    }

    // -------------------------------------------------------------------------
    // 1. ClusterNavigationController.buildNativeTrip() Loading Guard
    // -------------------------------------------------------------------------

    @Test
    fun `1 cluster buildNativeTrip skips steps and step estimates while setLoading true`() {
        val dest = RouteDestination("d_cluster", "White Plains", "Mamaroneck Ave", 41.03, -73.76)
        val reroutingStep = NavStepPreview(
            instruction = "Turn right onto Mamaroneck Ave",
            roadName = "Mamaroneck Ave",
            distanceMeters = 320,
            remainingMeters = 4_200,
            remainingSeconds = 240,
            maneuverDirection = ManeuverDirection.RIGHT,
            isRecalculating = true,
            nextStep = NextNavStepPreview(
                instruction = "Continue onto I-287",
                roadName = "I-287 E",
                distanceMeters = 600,
                maneuverDirection = ManeuverDirection.MERGE
            )
        )

        val loadingTrip = ClusterNavigationController.buildNativeTrip(
            destination = dest,
            step = reroutingStep,
            currentRoadName = "Post Rd",
            currentSpeedMps = 18.0,
            includeManeuverStep = true
        )
        assertTrue("Trip must set isLoading=true while recalculating", loadingTrip.isLoading)
        assertTrue("Loading Trip must never attach steps", loadingTrip.steps.isEmpty())
        assertTrue("Loading Trip must never attach stepTravelEstimates", loadingTrip.stepTravelEstimates.isEmpty())
        assertEquals(1, loadingTrip.destinations.size)
        assertEquals(1, loadingTrip.destinationTravelEstimates.size)

        val activeTrip = ClusterNavigationController.buildNativeTrip(
            destination = dest,
            step = reroutingStep.copy(isRecalculating = false),
            currentRoadName = "Post Rd",
            currentSpeedMps = 18.0,
            includeManeuverStep = true
        )
        assertFalse(activeTrip.isLoading)
        assertEquals(2, activeTrip.steps.size)
        assertEquals(2, activeTrip.stepTravelEstimates.size)
    }

    // -------------------------------------------------------------------------
    // 2. Risk Circle Two-Way Unified Mute Toggle
    // -------------------------------------------------------------------------

    @Test
    fun `2 toggleUnifiedHudMute cleanly toggles unmuted to muted and back clearing all mutes`() {
        assertFalse(RadarAppState.isUnifiedHudMuted(10_000L))

        // First tap -> Mutes HUD cleanly
        val muteFeedback = RadarAppState.toggleUnifiedHudMute(nowMs = 10_000L)
        assertEquals("MUTE", muteFeedback.command)
        assertTrue(RadarAppState.isUnifiedHudMuted(10_000L))
        assertTrue(RadarAppState.r8Muted.value)

        // Simulate lingering secondary mute channels alongside unified mute
        RadarAppState.activateInstantMute(durationMs = 30_000L, nowMs = 10_500L)
        RadarAppState.startAutoMuteHold(durationMs = 8_000L, nowMs = 10_500L)
        RadarAppState.muteAlertOnTap(alertId = "alert_k_1", isRadar = true, nowMs = 10_500L)
        RadarAppState.updateRfIntelligence(bogeys = 1, instantOn = false, suppressionReason = "Manual HUD mute")
        assertTrue(RadarAppState.isUnifiedHudMuted(10_500L))

        // Second tap -> Clears all unified, instant, auto, manual, and detector mutes cleanly
        val unmuteFeedback = RadarAppState.toggleUnifiedHudMute(nowMs = 11_000L)
        assertEquals("UNMUTE", unmuteFeedback.command)
        assertFalse(RadarAppState.isUnifiedHudMuted(11_000L))
        assertFalse(RadarAppState.isInstantMuteActive(11_000L))
        assertFalse(RadarAppState.isAutoMuteHoldActive(11_000L))
        assertTrue(RadarAppState.mutedAlertDeadlines.value.isEmpty())
        assertNull(RadarAppState.activeAlertSuppressionReason.value)
        assertFalse(RadarAppState.r8Muted.value)
    }

    // -------------------------------------------------------------------------
    // 3. GPX 1.1 Equal-Timestamp Traversal Order & Vertex Deduplication
    // -------------------------------------------------------------------------

    @Test
    fun `3 gpx export preserves equal-timestamp forward order and deduplicates consecutive vertices`() {
        val equalTs = 1_750_000_000_000L
        val crumbs = listOf(
            // Deliberately insert higher-id / later segment before earlier id to verify forward traversal order
            RouteBreadcrumbEntity(
                id = 2L,
                startLat = 41.001000,
                startLng = -73.800000,
                endLat = 41.002000,
                endLng = -73.800000,
                corridorKey = "41.00:-73.80",
                recordedAtMs = equalTs,
                tripSessionId = "s1"
            ),
            RouteBreadcrumbEntity(
                id = 1L,
                startLat = 41.000000,
                startLng = -73.800000,
                endLat = 41.001000,
                endLng = -73.800000,
                corridorKey = "41.00:-73.80",
                recordedAtMs = equalTs,
                tripSessionId = "s1"
            )
        )

        val ordered = SessionGeospatialExporter.orderBreadcrumbsForward(crumbs)
        assertEquals(listOf(1L, 2L), ordered.map { it.id })

        val gpx = SessionGeospatialExporter.buildGpx11Xml(
            breadcrumbs = crumbs,
            encounters = emptyList(),
            sabreAlerts = emptyList(),
            generatedAtMs = equalTs
        )
        val trkpts = Regex("""<trkpt lat="([^"]+)" lon="([^"]+)"""")
            .findAll(gpx)
            .map { match -> match.groupValues[1] to match.groupValues[2] }
            .toList()

        // Segment 1 end (41.001000) == Segment 2 start (41.001000) -> deduplicated into 3 vertices in forward order
        assertEquals(
            listOf(
                "41.000000" to "-73.800000",
                "41.001000" to "-73.800000",
                "41.002000" to "-73.800000"
            ),
            trkpts
        )
    }

    // -------------------------------------------------------------------------
    // 4. WzSabre Police Corroboration Band/Strength Gating
    // -------------------------------------------------------------------------

    @Test
    fun `4 wzSabre police corroboration rejects weak K or X falses and accepts enforcement threats`() {
        assertFalse(
            "Weak 1-bar K false must not be corroborated",
            RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(RadarBand.K, signalBars = 1, maxBars = 8)
        )
        assertFalse(
            "Weak 2-bar K false must not be corroborated",
            RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(RadarBand.K, signalBars = 2, maxBars = 8)
        )
        assertFalse(
            "Likely BSM K alert must not be corroborated even at high bars",
            RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(
                RadarBand.K,
                signalBars = 6,
                maxBars = 8,
                isLikelyBsm = true
            )
        )
        assertFalse(
            "X-band false must never be corroborated",
            RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(RadarBand.X, signalBars = 7, maxBars = 8)
        )
        assertTrue(
            "Strong >=3/8 non-BSM K band alert is eligible",
            RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(RadarBand.K, signalBars = 3, maxBars = 8)
        )
        assertTrue(RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(RadarBand.KA, signalBars = 1, maxBars = 8))
        assertTrue(RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(RadarBand.LASER, signalBars = 1, maxBars = 8))
        assertTrue(RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(RadarBand.MRCD, signalBars = 1, maxBars = 8))
        assertTrue(RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(RadarBand.GATSO, signalBars = 1, maxBars = 8))
    }

    // -------------------------------------------------------------------------
    // 5. Cross-Theme Alert Perimeter Halo Flash Gate & Wienermobile ~3 Hz Halos
    // -------------------------------------------------------------------------

    @Test
    fun `5 alert perimeter halo off suppresses flashes across Pit Wall Bandit Custom and Wienermobile`() {
        val weatherWet = AmbientWeatherSnapshot(temperatureF = 62.0, isPrecipitating = true)

        // Pit Wall: Alert Perimeter Halo == Off suppresses 4.0 Hz bogey strobe while keeping 1.5 Hz rain light
        val pitWallSuppressed = PitWallVehicleAvatarRenderer.resolveRainLightState(
            isWetTrack = true,
            hasActiveBogeyOrGhostTail = true,
            alertFlashesAllowed = false,
            nowMs = 1_000L
        )
        assertEquals(PitWallVehicleAvatarRenderer.RainLightMode.WET_PULSE_1_5HZ, pitWallSuppressed.mode)

        val pitWallAllowed = PitWallVehicleAvatarRenderer.resolveRainLightState(
            isWetTrack = true,
            hasActiveBogeyOrGhostTail = true,
            alertFlashesAllowed = true,
            nowMs = 1_000L
        )
        assertEquals(PitWallVehicleAvatarRenderer.RainLightMode.BOGEY_STROBE_4_0HZ, pitWallAllowed.mode)

        // Bandit: alertFlashesAllowed == false suppresses flash phase while preserving active override
        val banditSuppressed = BanditAvatarRenderState.resolve(
            banditModeEnabled = true,
            banditCarAvatarEnabled = true,
            banditAlertFlashesEnabled = true,
            weather = weatherWet,
            hasLiveBogeyOrPoliceAlert = true,
            rawPhaseTick = 1,
            alertFlashesAllowed = false
        )
        assertTrue(banditSuppressed.isOverrideActive)
        assertEquals(BanditAvatarRenderState.FLASH_PHASE_OFF, banditSuppressed.alertFlashPhase)

        // Custom .zip theme: alertFlashesAllowed == false suppresses ticker & flash overlay
        val customTheme = CockpitThemeSpec(
            id = "zip.test_pack",
            name = "Zip Pack",
            ui = ThemeUiSpec(),
            vehicle = ThemeVehicleSpec(
                layers = ThemeVehicleLayers(base = "base.png", alertFlash = "flash.png"),
                alertFlashHz = 3.0f
            )
        )
        val resolvedZip = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.STANDARD,
            banditModeEnabled = false,
            themeState = CockpitThemeState(activeThemeId = customTheme.id, customThemes = listOf(customTheme))
        )
        assertFalse(
            ThemeVehicleOverlayCompositor.isAlertFlashOn(
                runtimeTheme = resolvedZip,
                hasLiveBogeyOrPoliceAlert = true,
                nowMs = 0L,
                alertFlashesAllowed = false
            )
        )
        assertTrue(
            ThemeVehicleOverlayCompositor.isAlertFlashOn(
                runtimeTheme = resolvedZip,
                hasLiveBogeyOrPoliceAlert = true,
                nowMs = 0L,
                alertFlashesAllowed = true
            )
        )

        // Mystery Wienermobile: ~3 Hz ketchup/mustard alternation gated cleanly by Alert Perimeter Halo
        val wienerOff = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.WIENERMOBILE,
            reactiveAlertHaloMode = ReactiveAlertHaloMode.OFF
        )
        val wienerOn = wienerOff.copy(reactiveAlertHaloMode = ReactiveAlertHaloMode.ALERT_PULSE)
        assertFalse(
            MysteryAnimationFrame.resolve(wienerOff, hasLiveBogeyOrPoliceAlert = true, rawPhaseTick = 0).alertActive
        )
        val tick0 = MysteryAnimationFrame.resolve(wienerOn, hasLiveBogeyOrPoliceAlert = true, rawPhaseTick = 0)
        val tick1 = MysteryAnimationFrame.resolve(wienerOn, hasLiveBogeyOrPoliceAlert = true, rawPhaseTick = 1)
        assertTrue(tick0.alertActive && tick0.isKetchupFlashPhase && !tick0.isMustardFlashPhase)
        assertTrue(tick1.alertActive && tick1.isMustardFlashPhase && !tick1.isKetchupFlashPhase)
    }

    // -------------------------------------------------------------------------
    // 6. Custom .zip Themes in Standard Mode + Pit Wall Fallback Preservation
    // -------------------------------------------------------------------------

    @Test
    fun `6 standard mode allows custom zip themes while falling back pit wall without erasing selection`() {
        val customZip = CockpitThemeSpec(
            id = "user.custom_zip",
            name = "Custom Zip",
            isBuiltIn = false,
            ui = ThemeUiSpec()
        )
        val zipState = CockpitThemeState(activeThemeId = customZip.id, customThemes = listOf(customZip))
        val standardZip = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.STANDARD,
            banditModeEnabled = false,
            themeState = zipState
        )
        assertEquals(customZip.id, standardZip.spec.id)
        assertTrue(standardZip.isCustomOrNonDefaultActive)

        val pitWallState = CockpitThemeState(activeThemeId = CockpitThemeSpec.PIT_WALL_THEME_ID)
        val standardPitWall = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.STANDARD,
            banditModeEnabled = false,
            themeState = pitWallState
        )
        assertEquals(CockpitThemeSpec.DEFAULT_THEME_ID, standardPitWall.spec.id)
        assertFalse(standardPitWall.isCustomOrNonDefaultActive)
        assertEquals(CockpitThemeSpec.PIT_WALL_THEME_ID, pitWallState.activeThemeId)

        val enthusiastPitWall = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.ENTHUSIAST,
            banditModeEnabled = false,
            themeState = pitWallState
        )
        assertEquals(CockpitThemeSpec.PIT_WALL_THEME_ID, enthusiastPitWall.spec.id)
        assertTrue(enthusiastPitWall.isCustomOrNonDefaultActive)
    }

    // -------------------------------------------------------------------------
    // 7. 12s Route Timeout, Heading Sanitization & Anti-Detour Selection
    // -------------------------------------------------------------------------

    @Test
    fun `7 reroute 12s timeout heading omission under 5 mph and anti detour ranking`() {
        assertEquals(12_000L, TomTomRoutingClient.ROUTE_REQUEST_TIMEOUT_MS)

        val nowMs = 5_000_000L
        val slowLoc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 40.75
            longitude = -73.98
            accuracy = 6f
            speed = 1.5f // ~3.35 mph (< 5 mph)
            bearing = 180f
            time = nowMs
        }
        assertNull(
            "Heading must be omitted below 5 mph",
            NavigatorHolder.resolveSanitizedVehicleHeadingDeg(
                location = slowLoc,
                speedMph = 3.35,
                recentMultipathJump = false,
                nowMs = nowMs
            )
        )

        val inaccurateLoc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 40.75
            longitude = -73.98
            accuracy = 48f // > 35m dead zone
            speed = 15f
            bearing = 180f
            time = nowMs
        }
        assertNull(
            "Heading must be omitted when accuracy > 35m",
            NavigatorHolder.resolveSanitizedVehicleHeadingDeg(
                location = inaccurateLoc,
                speedMph = 33.5,
                recentMultipathJump = false,
                nowMs = nowMs
            )
        )

        val cleanMovingLoc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 40.75
            longitude = -73.98
            accuracy = 5f
            speed = 15f // ~33.5 mph
            bearing = 272.4f
            time = nowMs
        }
        assertEquals(
            272,
            NavigatorHolder.resolveSanitizedVehicleHeadingDeg(
                location = cleanMovingLoc,
                speedMph = 33.5,
                recentMultipathJump = false,
                nowMs = nowMs
            )
        )

        // Anti-detour rejects >= 25% longer detour when direct route is within <= 120s ETA
        val dest = RouteDestination("d_antidetour", "Target", "Main St", 40.80, -73.95)
        val longDetour = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(40.75, -73.98), LatLngPoint(40.80, -73.95)),
            steps = emptyList(),
            totalDistanceMeters = 14_000, // +40% distance detour
            totalDurationSeconds = 600,
            routeSummary = "Detour Loop"
        )
        val directRoute = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(40.75, -73.98), LatLngPoint(40.80, -73.95)),
            steps = emptyList(),
            totalDistanceMeters = 10_000,
            totalDurationSeconds = 660, // Only +60s slower (<= 120s threshold)
            routeSummary = "Direct Corridor"
        )
        val ranked = TomTomRoutingClient.rankRoutesAntiDetour(listOf(longDetour, directRoute))
        assertEquals("Direct Corridor", ranked.first().routeSummary)
    }

    // -------------------------------------------------------------------------
    // 8. Favorite Entrance Pin Persistence & Routing Precedence
    // -------------------------------------------------------------------------

    @Test
    fun `8 favorite entrance pin persists cleanly and overrides routing coordinates`() = runBlocking {
        val store = FavoriteDestinationsStore(appContext)
        val baseDest = RouteDestination("place_garage", "Office Tower", "100 Main St", 40.7510, -73.9910)
        val savedList = store.saveFavorite(
            slotType = FavoriteSlotType.WORK,
            label = "Work",
            destination = baseDest,
            entranceLat = 40.75142,
            entranceLon = -73.99185
        )
        val loaded = store.favoriteDestinationsFlow.first()
        assertEquals(1, loaded.size)
        val fav = loaded.first()
        assertTrue(fav.hasEntrancePin)
        assertEquals(40.75142, fav.entranceLat!!, 1e-6)
        assertEquals(-73.99185, fav.entranceLon!!, 1e-6)

        val routed = NavigatorHolder.resolveDestinationWithFavoriteEntrancePin(baseDest, savedList)
        assertEquals("Office Tower", routed.name)
        assertEquals(40.75142, routed.lat, 1e-6)
        assertEquals(-73.99185, routed.lng, 1e-6)
    }

    // -------------------------------------------------------------------------
    // 9. SpeedSourceArbitrator CAR_HARDWARE Dead-Zone Speed Fallback
    // -------------------------------------------------------------------------

    @Test
    fun `9 speedSourceArbitrator promotes CAR_HARDWARE speed in GPS dead zones`() {
        val arbitrator = SpeedSourceArbitrator()
        val t0 = 1_000_000L

        // Normal live GPS fix -> TOMTOM_GPS wins over CAR_HARDWARE
        arbitrator.onGpsSpeed(speedMph = 42.0, nowMs = t0, accuracyMeters = 6f, isGpsLost = false)
        arbitrator.onCarHardwareSpeedMps(speedMps = 17.8816, nowMs = t0) // ~40.0 mph
        val liveResolved = arbitrator.resolve(r8Connected = false, nowMs = t0 + 200L)
        assertEquals(TelemetrySpeedSource.TOMTOM_GPS, liveResolved.snapshot.speedSource)
        assertEquals(42.0, liveResolved.speedMph, 0.1)

        // GPS signal lost / garage accuracy > 35m -> CAR_HARDWARE wheel speed takes over cleanly
        arbitrator.onGpsCondition(accuracyMeters = 52f, isGpsLost = true)
        val deadZoneResolved = arbitrator.resolve(r8Connected = false, nowMs = t0 + 400L)
        assertEquals(TelemetrySpeedSource.CAR_HARDWARE, deadZoneResolved.snapshot.speedSource)
        assertEquals(40.0, deadZoneResolved.speedMph, 0.2)
    }

    // -------------------------------------------------------------------------
    // 10. Play-Compliant AA Layout ActionStrip Clearance & Font Clamping
    // -------------------------------------------------------------------------

    @Test
    fun `10 play compliant AA layout clears ActionStrip and clamps topHudFontScale to 1_0f`() {
        val playMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            surfaceDpi = 240,
            visibleArea = Rect(0, 64, 1200, 1920),
            stableArea = Rect(0, 64, 1200, 1720),
            topHudFontScale = 1.30f,
            playCompliantModeEnabled = true
        )
        assertEquals(
            "Play-Compliant mode must clamp topHudFontScale multiplier to 1.0f",
            1.0f,
            AutoHudTextFit.resolveTopBoxWidthMultiplier(1.30f, playCompliantModeEnabled = true),
            0.001f
        )
        assertEquals(
            1.0f,
            AutoHudTextFit.resolveEffectiveTopHudFontScale(1.30f, isCompactLowDpi = false, playCompliantModeEnabled = true),
            0.001f
        )

        val expectedTopStripClearance =
            64 + (AutoViewportMetrics.PLAY_COMPLIANT_ACTION_STRIP_HEIGHT_DP * playMetrics.surfaceDensity).toInt() +
                (8f * playMetrics.surfaceDensity).toInt()
        assertTrue(
            "Play-Compliant AA topContainerTopMarginPx (${playMetrics.topContainerTopMarginPx}px) must clear top ActionStrip ($expectedTopStripClearance px)",
            playMetrics.topContainerTopMarginPx >= expectedTopStripClearance
        )
        val expectedTopRightActionStripClearance = (68f * playMetrics.surfaceDensity).toInt()
        assertTrue(
            "Play-Compliant AA rightAlertRightMarginPx (${playMetrics.rightAlertRightMarginPx}px) must preserve 68dp ActionStrip clearance ($expectedTopRightActionStripClearance px)",
            playMetrics.rightAlertRightMarginPx >= expectedTopRightActionStripClearance
        )
        val expectedFlushRightMargin = (AutoViewportMetrics.PLAY_COMPLIANT_FLUSH_RIGHT_MARGIN_DP * playMetrics.surfaceDensity).toInt()
        assertEquals(
            "Play-Compliant AA bottomRightMarginPx must sit flush at 14dp when native +/- rail auto-hides",
            expectedFlushRightMargin,
            playMetrics.bottomRightMarginPx
        )
        assertEquals(1.0f, playMetrics.topHudFontScale, 0.001f)
    }

    // -------------------------------------------------------------------------
    // 11. Build 62 Release Stamp & Immutable Identity Checks
    // -------------------------------------------------------------------------

    @Test
    fun `11 build 62 release stamp and application identity are intact`() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(62, BuildConfig.VERSION_CODE)
        assertEquals("61.9.9.4", BuildConfig.VERSION_NAME)

        val snapshot = buildDiagnosticsSystemSnapshot(appContext).formatFullSystemSnapshotReport()
        assertTrue(snapshot.contains("Build / Version: v61.9.9.4 (Build 62)"))
        assertTrue(snapshot.contains("Package: com.aistudio.radarhud.v8k2m"))
        assertEquals(
            "v61.9.9.4 (Build 62)",
            appContext.getString(R.string.about_version_format, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        )
    }

    // -------------------------------------------------------------------------
    // 12. Round-Trip Theme Selection Across Standard & Enthusiast Modes
    // -------------------------------------------------------------------------

    @Test
    fun `12 round trip theme switching default zipA zipB default preserves garage profiles`(): Unit = runBlocking {
        ThemePackImporter.themesRootDir(appContext).deleteRecursively()
        val settingsStore = SettingsStore(appContext)
        val repository = CockpitThemeRepository(appContext, settingsStore)
        RadarAppState.updateBanditModeEnabled(false)
        settingsStore.saveCockpitThemeState(CockpitThemeState())

        val vehicleProfilesBefore = RadarAppState.vehicleProfiles.value

        val alphaZip = buildTestThemeZipBytes(
            id = "driver.alpha_track",
            name = "Alpha Track",
            author = "TrackLab",
            accentHex = "#FF6B00",
            backgroundHex = "#10080C"
        )
        val bravoZip = buildTestThemeZipBytes(
            id = "driver.bravo_night",
            name = "Bravo Night",
            author = "NightOps",
            accentHex = "#22C55E",
            backgroundHex = "#07130C"
        )

        val importA = repository.importThemeZipBytes(alphaZip, "alpha_track.zip")
        val importB = repository.importThemeZipBytes(bravoZip, "bravo_night.zip")
        assertTrue("Alpha theme import must succeed", importA is ThemeImportResult.Success)
        assertTrue("Bravo theme import must succeed", importB is ThemeImportResult.Success)

        for (mode in listOf(DriverMode.STANDARD, DriverMode.ENTHUSIAST)) {
            RadarAppState.updateDriverModeState(DriverModeProfilesState(activeMode = mode))

            // Start on default
            repository.selectTheme(CockpitThemeSpec.DEFAULT_THEME_ID)
            assertEquals(CockpitThemeSpec.DEFAULT_THEME_ID, RadarAppState.activeCockpitThemeId.value)
            assertEquals(
                CockpitThemeSpec.DEFAULT_THEME_ID,
                RuntimeThemeResolver.resolve(driverMode = mode, banditModeEnabled = false).spec.id
            )

            // default -> zip A
            repository.selectTheme("driver.alpha_track")
            assertEquals("driver.alpha_track", RadarAppState.activeCockpitThemeId.value)
            assertEquals("driver.alpha_track", settingsStore.getCockpitThemeState().activeThemeId)
            assertEquals(
                "driver.alpha_track",
                RuntimeThemeResolver.resolve(driverMode = mode, banditModeEnabled = false).spec.id
            )

            // zip A -> zip B
            repository.selectTheme("driver.bravo_night")
            assertEquals("driver.bravo_night", RadarAppState.activeCockpitThemeId.value)
            assertEquals("driver.bravo_night", settingsStore.getCockpitThemeState().activeThemeId)
            assertEquals(
                "driver.bravo_night",
                RuntimeThemeResolver.resolve(driverMode = mode, banditModeEnabled = false).spec.id
            )

            // zip B -> default
            repository.selectTheme(CockpitThemeSpec.DEFAULT_THEME_ID)
            assertEquals(CockpitThemeSpec.DEFAULT_THEME_ID, RadarAppState.activeCockpitThemeId.value)
            assertEquals(CockpitThemeSpec.DEFAULT_THEME_ID, settingsStore.getCockpitThemeState().activeThemeId)
            assertEquals(
                CockpitThemeSpec.DEFAULT_THEME_ID,
                RuntimeThemeResolver.resolve(driverMode = mode, banditModeEnabled = false).spec.id
            )
        }

        // Verify Pit Wall remains selectable in Enthusiast and falls back non-destructively in Standard
        repository.selectTheme(CockpitThemeSpec.PIT_WALL_THEME_ID)
        assertEquals(
            CockpitThemeSpec.PIT_WALL_THEME_ID,
            RuntimeThemeResolver.resolve(driverMode = DriverMode.ENTHUSIAST, banditModeEnabled = false).spec.id
        )
        assertEquals(
            CockpitThemeSpec.DEFAULT_THEME_ID,
            RuntimeThemeResolver.resolve(driverMode = DriverMode.STANDARD, banditModeEnabled = false).spec.id
        )
        assertEquals(CockpitThemeSpec.PIT_WALL_THEME_ID, RadarAppState.activeCockpitThemeId.value)

        // Switching themes must NEVER mutate Garage VehicleProfiles
        assertEquals(vehicleProfilesBefore, RadarAppState.vehicleProfiles.value)

        // Clean up back to Default
        repository.selectTheme(CockpitThemeSpec.DEFAULT_THEME_ID)
        ThemePackImporter.themesRootDir(appContext).deleteRecursively()
        Unit
    }

    // -------------------------------------------------------------------------
    // 13. Compose UI Dropdown Interaction While Imported .zip Theme Is Active
    // -------------------------------------------------------------------------

    @Test
    fun `13 garage theme dropdown opens and switches themes while zip theme is active`() {
        ThemePackImporter.themesRootDir(appContext).deleteRecursively()
        val settingsStore = SettingsStore(appContext)
        val repository = CockpitThemeRepository(appContext, settingsStore)

        runBlocking {
            settingsStore.switchDriverMode(DriverMode.STANDARD)
            RadarAppState.updateBanditModeEnabled(false)
            settingsStore.saveCockpitThemeState(CockpitThemeState())
            val importA = repository.importThemeZipBytes(
                buildTestThemeZipBytes(
                    id = "driver.alpha_track",
                    name = "Alpha Track",
                    author = "TrackLab",
                    accentHex = "#FF6B00",
                    backgroundHex = "#10080C"
                ),
                "alpha_track.zip"
            )
            val importB = repository.importThemeZipBytes(
                buildTestThemeZipBytes(
                    id = "driver.bravo_night",
                    name = "Bravo Night",
                    author = "NightOps",
                    accentHex = "#22C55E",
                    backgroundHex = "#07130C"
                ),
                "bravo_night.zip"
            )
            assertTrue(importA is ThemeImportResult.Success)
            assertTrue(importB is ThemeImportResult.Success)
            repository.selectTheme("driver.alpha_track")
        }

        val viewModelStore = ViewModelStore()
        val viewModel = ViewModelProvider(
            viewModelStore,
            ViewModelProvider.AndroidViewModelFactory.getInstance(appContext as Application)
        )[RadarHudViewModel::class.java]

        try {
            composeRule.setContent {
                RadarHudTheme {
                    // Constrain to compact 360dp phone width to verify expanded header never crushes the trigger
                    Box(
                        modifier = Modifier
                            .width(360.dp)
                            .padding(16.dp)
                    ) {
                        GarageCockpitThemeSection(
                            viewModel = viewModel,
                            areSetupEditsLocked = false,
                            onRequestPassengerUnlock = {}
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Expanded card must show full-width clickable Theme trigger while custom .zip theme is active
            composeRule.onNodeWithTag("garage_expanded_theme_card").assertIsDisplayed()
            val triggerNode = composeRule.onNodeWithTag("appearance_theme_dropdown_trigger")
            triggerNode.assertIsDisplayed()
            val triggerBounds = triggerNode.getUnclippedBoundsInRoot()
            assertTrue(
                "Dropdown trigger width (${triggerBounds.width}) must stay full-width (>= 240.dp) on compact 360dp screen",
                triggerBounds.width >= 240.dp
            )
            assertTrue(
                "Dropdown trigger height (${triggerBounds.height}) must be >= 48.dp",
                triggerBounds.height >= 48.dp
            )
            composeRule.onNodeWithTag("appearance_active_theme_header", useUnmergedTree = true)
                .assertTextEquals("Theme: Alpha Track")

            // Open dropdown in STANDARD mode: Default + custom themes A/B visible, Pit Wall hidden
            triggerNode.performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("appearance_theme_dropdown_menu").assertIsDisplayed()
            composeRule.onNodeWithTag("theme_option_default").assertIsDisplayed()
            composeRule.onNodeWithTag("theme_option_driver.alpha_track").assertIsDisplayed()
            composeRule.onNodeWithTag("theme_option_driver.bravo_night").assertIsDisplayed()
            assertTrue(
                "Pit Wall must remain hidden in STANDARD mode",
                composeRule.onAllNodesWithTag("theme_option_pit_wall").fetchSemanticsNodes().isEmpty()
            )

            // Switch from custom theme A -> custom theme B
            composeRule.onNodeWithTag("theme_option_driver.bravo_night").performClick()
            composeRule.waitForIdle()
            assertEquals("driver.bravo_night", RadarAppState.activeCockpitThemeId.value)
            composeRule.onNodeWithTag("garage_expanded_theme_card").assertIsDisplayed()
            composeRule.onNodeWithTag("appearance_active_theme_header", useUnmergedTree = true)
                .assertTextEquals("Theme: Bravo Night")

            // Re-open dropdown while custom theme B is active -> switch back to Default -> collapses to slim bar
            composeRule.onNodeWithTag("appearance_theme_dropdown_trigger").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("theme_option_default").performClick()
            composeRule.waitForIdle()
            assertEquals(CockpitThemeSpec.DEFAULT_THEME_ID, RadarAppState.activeCockpitThemeId.value)
            composeRule.onNodeWithTag("garage_collapsed_default_theme_bar").assertIsDisplayed()

            // Switch to ENTHUSIAST mode -> Default, Pit Wall, and custom packs all selectable
            runBlocking { settingsStore.switchDriverMode(DriverMode.ENTHUSIAST) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("appearance_theme_dropdown_trigger").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("theme_option_default").assertIsDisplayed()
            composeRule.onNodeWithTag("theme_option_pit_wall").assertIsDisplayed()
            composeRule.onNodeWithTag("theme_option_driver.alpha_track").assertIsDisplayed()
            composeRule.onNodeWithTag("theme_option_driver.bravo_night").assertIsDisplayed()

            // Select Pit Wall -> re-open dropdown -> switch back to Default
            composeRule.onNodeWithTag("theme_option_pit_wall").performClick()
            composeRule.waitForIdle()
            assertEquals(CockpitThemeSpec.PIT_WALL_THEME_ID, RadarAppState.activeCockpitThemeId.value)
            composeRule.onNodeWithTag("garage_expanded_theme_card").assertIsDisplayed()
            composeRule.onNodeWithTag("appearance_active_theme_header", useUnmergedTree = true)
                .assertTextEquals("Theme: Pit Wall")

            composeRule.onNodeWithTag("appearance_theme_dropdown_trigger").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("theme_option_default").performClick()
            composeRule.waitForIdle()
            assertEquals(CockpitThemeSpec.DEFAULT_THEME_ID, RadarAppState.activeCockpitThemeId.value)
            composeRule.onNodeWithTag("garage_collapsed_default_theme_bar").assertIsDisplayed()
        } finally {
            viewModelStore.clear()
            runBlocking { settingsStore.saveCockpitThemeState(CockpitThemeState()) }
            ThemePackImporter.themesRootDir(appContext).deleteRecursively()
        }
    }

    private fun buildTestThemeZipBytes(
        id: String,
        name: String,
        author: String,
        accentHex: String,
        backgroundHex: String
    ): ByteArray {
        val manifestJson = """
            {
              "schemaVersion": 1,
              "id": "$id",
              "name": "$name",
              "author": "$author",
              "version": "1.0.0",
              "ui": {
                "backgroundColor": "$backgroundHex",
                "cardSurfaceColor": "#1A2234",
                "borderColor": "$accentHex",
                "borderWidthDp": 1.5,
                "cornerRadiusDp": 10,
                "headerAccentColor": "$accentHex",
                "routeColorPreset": "electric_cyan",
                "headerFont": "space_grotesk",
                "telemetryFont": "jetbrains_mono"
              }
            }
        """.trimIndent()
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry(ThemePackImporter.THEME_MANIFEST_FILE))
            zos.write(manifestJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
    }
}
