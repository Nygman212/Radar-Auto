package com.example

import android.app.Application
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
import com.example.ai.GeminiApiResult
import com.example.ai.RadarAiRepository
import com.example.audio.AlertAudioManager
import com.example.audio.AlertAudioManager.Companion.TtsSpeechChunk
import com.example.auto.AutoHudTextFit
import com.example.auto.AutoViewportMetrics
import com.example.auto.ClusterNavigationController
import com.example.auto.DrivingSessionPanelView
import com.example.auto.RadarBandMeterRenderer
import com.example.auto.TopRightAlertHudView
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.RouteBreadcrumbEntity
import com.example.lockout.LockoutEngine
import com.example.overlays.BanditAvatarRenderState
import com.example.overlays.PitWallVehicleAvatarRenderer
import com.example.phone.GarageCockpitThemeSection
import com.example.phone.RadarHudViewModel
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.AddressDisplayFormatter
import com.example.service.ApiKeySource
import com.example.service.ApiKeyVault
import com.example.service.NavigatorHolder
import com.example.service.RadarForegroundService
import com.example.service.SessionGeospatialExporter
import com.example.service.SpeedSourceArbitrator
import com.example.service.TomTomRoutingClient
import com.example.state.ActiveNavigationState
import com.example.state.ActiveThreatResolver
import com.example.state.ActiveThreatUiState
import com.example.state.AlertEncounter
import com.example.state.AmbientWeatherSnapshot
import com.example.state.BogeyTelemetryStatus
import com.example.state.DeadReckoningState
import com.example.state.DetectorSessionMode
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteSlotType
import com.example.state.FilterMode
import com.example.state.GpsLossMuteState
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.ModelPaintCatalog
import com.example.state.MysteryAnimationFrame
import com.example.state.MysteryVehicleVariant
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.PairedBtDevice
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.ReactiveAlertHaloMode
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.SettingsStore
import com.example.state.TelemetrySpeedSource
import com.example.state.TrackedBogey
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenSensitivityMode
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.WazeAlertFilterConfig
import com.example.theme.CockpitThemeRepository
import com.example.theme.CockpitThemeSpec
import com.example.theme.CockpitThemeState
import com.example.theme.RuntimeThemeResolver
import com.example.theme.ThemeAssetNormalizer
import com.example.theme.ThemeAudioSpec
import com.example.theme.ThemeImportResult
import com.example.theme.ThemePackImporter
import com.example.theme.ThemeTtsTemplates
import com.example.theme.ThemeUiSpec
import com.example.theme.ThemeVehicleLayers
import com.example.theme.ThemeVehicleSpec
import com.example.theme.ThemeVehicleOverlayCompositor
import com.example.trip.TripSessionTracker
import com.example.trip.TripSummaryStore
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.BlePacketDirection
import com.example.uniden.BlePacketLogger
import com.example.uniden.DetectorAdapterState
import com.example.uniden.RadarSignalIntelligence
import com.example.uniden.SessionManager
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenPacketParser.ParsedR8Packet
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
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

        val gpxEqualTs = SessionGeospatialExporter.buildGpx11Xml(
            breadcrumbs = crumbs,
            encounters = emptyList(),
            sabreAlerts = emptyList(),
            generatedAtMs = equalTs
        )
        val trkptsEqualTs = Regex("""<trkpt lat="([^"]+)" lon="([^"]+)"""")
            .findAll(gpxEqualTs)
            .map { match -> match.groupValues[1] to match.groupValues[2] }
            .toList()
        val timesEqualTs = Regex("""<trkpt [^>]+><time>([^<]+)</time></trkpt>""")
            .findAll(gpxEqualTs)
            .map { it.groupValues[1] }
            .toList()

        // 9.9.5a GPX equal-ms deduplication guarantees strictly monotonic timestamps (no duplicate <time> values)
        assertEquals(timesEqualTs.distinct(), timesEqualTs)
        assertEquals(
            listOf(
                "41.000000" to "-73.800000",
                "41.001000" to "-73.800000"
            ),
            trkptsEqualTs
        )

        // With strictly increasing timestamps, shared junction (41.001000) deduplicates into exact 3 vertices
        val monotonicCrumbs = listOf(
            crumbs[1].copy(recordedAtMs = equalTs),
            crumbs[0].copy(recordedAtMs = equalTs + 1_000L)
        )
        val gpxMonotonic = SessionGeospatialExporter.buildGpx11Xml(
            breadcrumbs = monotonicCrumbs,
            encounters = emptyList(),
            sabreAlerts = emptyList(),
            generatedAtMs = equalTs + 1_000L
        )
        val trkptsMonotonic = Regex("""<trkpt lat="([^"]+)" lon="([^"]+)"""")
            .findAll(gpxMonotonic)
            .map { match -> match.groupValues[1] to match.groupValues[2] }
            .toList()
        assertEquals(
            listOf(
                "41.000000" to "-73.800000",
                "41.001000" to "-73.800000",
                "41.002000" to "-73.800000"
            ),
            trkptsMonotonic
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
    // 11. Build 63 Release Stamp & Immutable Identity Checks
    // -------------------------------------------------------------------------

    @Test
    fun `11 build 63 release stamp and application identity are intact`() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(63, BuildConfig.VERSION_CODE)
        assertEquals("63.9.9.5", BuildConfig.VERSION_NAME)

        val snapshot = buildDiagnosticsSystemSnapshot(appContext).formatFullSystemSnapshotReport()
        assertTrue(snapshot.contains("Build / Version: v63.9.9.5 (Build 63)"))
        assertTrue(snapshot.contains("Package: com.aistudio.radarhud.v8k2m"))
        assertEquals(
            "v63.9.9.5 (Build 63)",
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

    private fun encodeSolidRectPngBytes(
        canvasSize: Int,
        rectLeft: Int,
        rectTop: Int,
        rectRight: Int,
        rectBottom: Int,
        colorArgb: Int
    ): ByteArray {
        val bmp = Bitmap.createBitmap(canvasSize, canvasSize, Bitmap.Config.ARGB_8888)
        bmp.setHasAlpha(true)
        bmp.eraseColor(Color.TRANSPARENT)
        for (y in rectTop until rectBottom) {
            for (x in rectLeft until rectRight) {
                bmp.setPixel(x, y, colorArgb)
            }
        }
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    // -------------------------------------------------------------------------
    // 14. Remaining Distance Monotonic Calculation & DEPART Leg Offset Fix
    // -------------------------------------------------------------------------

    @Test
    fun `14 remaining trip distance DEPART offset fix avoids double counting`() {
        val rawSteps = listOf(
            OpenRouteStep(
                instruction = "Depart on Main St",
                roadName = "Main St",
                maneuverLat = 40.7500,
                maneuverLng = -73.9800,
                distanceMeters = 500,
                durationSeconds = 40,
                maneuverDirection = ManeuverDirection.STRAIGHT,
                routeOffsetMeters = 0
            ),
            OpenRouteStep(
                instruction = "Turn right onto Broadway",
                roadName = "Broadway",
                maneuverLat = 40.7545,
                maneuverLng = -73.9800,
                distanceMeters = 1_200,
                durationSeconds = 90,
                maneuverDirection = ManeuverDirection.RIGHT,
                routeOffsetMeters = 500
            ),
            OpenRouteStep(
                instruction = "Arrive at destination",
                roadName = "Broadway",
                maneuverLat = 40.7650,
                maneuverLng = -73.9800,
                distanceMeters = 1_200,
                durationSeconds = 80,
                maneuverDirection = ManeuverDirection.ARRIVE,
                routeOffsetMeters = 1_700
            )
        )

        // Step 0 has routeOffsetMeters == 0 so resolveFixedLegDistanceMeters must keep its 500m leg
        assertEquals(500, ActiveNavigationState.resolveFixedLegDistanceMeters(rawSteps, 0))
        // Step 1 uses offset delta (500 - 0 = 500) rather than overcounting upcoming leg 1200
        assertEquals(500, ActiveNavigationState.resolveFixedLegDistanceMeters(rawSteps, 1))
        // Step 2 uses offset delta (1700 - 500 = 1200)
        assertEquals(1_200, ActiveNavigationState.resolveFixedLegDistanceMeters(rawSteps, 2))

        val normalized = ActiveNavigationState.normalizeStepLegDistances(rawSteps)
        // DEPART step starts on step index 1 (upcoming maneuver at routeOffsetMeters = 500) -> never double counts 500m leg
        val remainingFromIdx1 = (500 - 100) + normalized.drop(2).sumOf { it.distanceMeters }
        val remainingFromIdx2 = (1_700 - 510) + normalized.drop(3).sumOf { it.distanceMeters }
        assertEquals(1_600, remainingFromIdx1)
        assertEquals(1_190, remainingFromIdx2)
        assertTrue(
            "Remaining trip distance must advance monotonically downward on step transition ($remainingFromIdx1 -> $remainingFromIdx2)",
            remainingFromIdx2 <= remainingFromIdx1
        )
    }

    // -------------------------------------------------------------------------
    // 15. Per-Profile X-Band Alert Threshold Gating (2..8, Default 4)
    // -------------------------------------------------------------------------

    @Test
    fun `15 xBandMinAlertBars gates X-band 2-to-8 default 4 without suppressing Ka Laser MRCD`() {
        assertEquals(4, RadarHudSettings.DEFAULT_X_BAND_MIN_ALERT_BARS)
        assertEquals(2, RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS)
        assertEquals(8, RadarHudSettings.MAX_X_BAND_MIN_ALERT_BARS)

        val x3 = UnidenAlert("x3", RadarBand.X, 10.525, signalBars = 3, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false)
        val x4 = x3.copy(id = "x4", signalBars = 4)
        val x1 = x3.copy(id = "x1", signalBars = 1)
        val ka1 = x3.copy(id = "ka1", band = RadarBand.KA, frequencyGhz = 34.700, signalBars = 1)
        val laser1 = x3.copy(id = "lsr1", band = RadarBand.LASER, frequencyGhz = null, signalBars = 1)
        val mrcd1 = x3.copy(id = "mrcd1", band = RadarBand.MRCD, frequencyGhz = 24.100, signalBars = 1)

        assertTrue(SessionManager.isXBandBelowThreshold(x3, minAlertBars = 4))
        assertFalse(SessionManager.isXBandBelowThreshold(x4, minAlertBars = 4))
        // Clamping: 0 -> min 2, 10 -> max 8
        assertTrue(SessionManager.isXBandBelowThreshold(x1, minAlertBars = 0))
        assertFalse(SessionManager.isXBandBelowThreshold(x3, minAlertBars = 0))
        // Non-X bands never suppressed even when threshold == 8 and bars == 1
        assertFalse(SessionManager.isXBandBelowThreshold(ka1, minAlertBars = 8))
        assertFalse(SessionManager.isXBandBelowThreshold(laser1, minAlertBars = 8))
        assertFalse(SessionManager.isXBandBelowThreshold(mrcd1, minAlertBars = 8))
    }

    // -------------------------------------------------------------------------
    // 16. Dynamic Quiet <= Limit Re-Evaluation & LOCKOUT Strict Precedence
    // -------------------------------------------------------------------------

    @Test
    fun `16 dynamic quiet limit reevaluation LOCKOUT precedence and explicit mute reasons`() {
        val kAlert = UnidenAlert(
            id = "k_24150",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            signalBars = 5,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        val quietSettings = RadarHudSettings(
            quietBelowSpeedLimit = true,
            lowSpeedQuietMph = 0,
            silentLowLevelAlerts = false
        )

        val underLimitState = ActiveThreatResolver.resolve(
            carPoint = LatLngPoint(40.75, -73.98),
            carHeadingDeg = 0.0,
            activeRadar = kAlert,
            aheadAlerts = emptyList(),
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
            settings = quietSettings,
            rfSuppressionReason = "Quiet <= Limit (55 mph)"
        )
        val underPrimary = underLimitState.primaryThreat!!
        assertTrue(underPrimary.isMuted)
        assertEquals(RadarMuteReason.UNDER_SPEED_LIMIT, underPrimary.muteReason)
        assertEquals("MUTED · <= LIMIT", underPrimary.muteReasonLabel)

        // Crossing above limit drops stale <= LIMIT suppression cleanly
        val overLimitState = ActiveThreatResolver.resolve(
            carPoint = LatLngPoint(40.75, -73.98),
            carHeadingDeg = 0.0,
            activeRadar = kAlert,
            aheadAlerts = emptyList(),
            dismissedAlertIds = emptySet(),
            dismissedHotspotIds = emptySet(),
            trafficIncidents = emptyList(),
            upcomingHotspot = null,
            clusters = emptyList(),
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            routePoints = emptyList(),
            speedMph = 62.0,
            speedLimitMph = 55,
            alertThresholdMiles = 2.0,
            settings = quietSettings,
            rfSuppressionReason = "Quiet <= Limit (55 mph)"
        )
        val overPrimary = overLimitState.primaryThreat!!
        assertFalse(overPrimary.isMuted)
        assertNull(overPrimary.muteReason)

        // LOCKOUT strictly takes precedence over <= LIMIT
        val lockoutReason = RadarMuteReason.resolve(
            rawReason = "GPS Lockout zone | <= LIMIT (55 mph)",
            isLockedOut = true,
            isUnderSpeedLimit = true
        )
        assertEquals(RadarMuteReason.LOCKOUT, lockoutReason)
        assertEquals("MUTED · LOCKOUT", lockoutReason?.badgeLabel)

        // Hardware detector mute with no secondary reason resolves explicitly to DETECTOR_MUTED ("MUTED · DETECTOR"), never bare "MUTED"
        val hardwareMutedState = ActiveThreatResolver.resolve(
            carPoint = LatLngPoint(40.75, -73.98),
            carHeadingDeg = 0.0,
            activeRadar = kAlert.copy(isMuted = true),
            aheadAlerts = emptyList(),
            dismissedAlertIds = emptySet(),
            dismissedHotspotIds = emptySet(),
            trafficIncidents = emptyList(),
            upcomingHotspot = null,
            clusters = emptyList(),
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            routePoints = emptyList(),
            speedMph = 65.0,
            speedLimitMph = 55,
            alertThresholdMiles = 2.0,
            settings = quietSettings
        )
        assertEquals(RadarMuteReason.DETECTOR_MUTED, hardwareMutedState.primaryRadarMuteReason)
        assertEquals("MUTED · DETECTOR", hardwareMutedState.primaryThreat?.muteReasonLabel)
        assertEquals(
            RadarMuteReason.DETECTOR_MUTED,
            RadarMuteReason.resolve(rawReason = null, isDetectorHardwareMuted = true)
        )
    }

    // -------------------------------------------------------------------------
    // 17. GPX Encounter Road Attribution + Disk-Backed BlePacketLogger + Watchdog
    // -------------------------------------------------------------------------

    @Test
    fun `17 gpx encounter Road attribution disk BlePacketLogger and raw-notify watchdog reset`() {
        val ts = 1_750_000_500_000L
        val enc = AlertEncounter(
            id = "enc_road_1",
            lat = 41.0312,
            lng = -73.7629,
            bearingDeg = 90.0,
            roadName = "18 Bryant Avenue, White Plains",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            initialBars = 3,
            peakBars = 6,
            direction = RadarDirection.FRONT,
            endDirection = RadarDirection.FRONT,
            durationMs = 4_200L,
            speedMph = 44.0,
            startedAtMs = ts,
            endedAtMs = ts + 4_200L
        )
        val gpx = SessionGeospatialExporter.buildGpx11Xml(
            breadcrumbs = emptyList(),
            encounters = listOf(enc),
            sabreAlerts = emptyList(),
            generatedAtMs = ts + 5_000L
        )
        assertTrue(
            "GPX encounter must carry stripped Road= attribute",
            gpx.contains("Road=Bryant Ave")
        )

        // Disk-backed BlePacketLogger persists rolling log in filesDir/ble_logs/radarhud_ble_rolling.log
        BlePacketLogger.setPaused(false)
        BlePacketLogger.clear()
        val rollingFile = File(appContext.filesDir, "ble_logs/radarhud_ble_rolling.log")
        rollingFile.delete()
        try {
            BlePacketLogger.init(appContext)
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                bytes = "1,00,KA,4,70,34.7000,".toByteArray(Charsets.US_ASCII),
                parseSummary = "Ka 34.700 GHz",
                isParserMatch = true
            )
            BlePacketLogger.flushToDiskNow()
            assertTrue("Rolling BLE log file must exist on disk after flush", rollingFile.exists())
            val diskContent = rollingFile.readText()
            assertTrue("Rolling BLE log must contain Ka 34.700 GHz entry", diskContent.contains("Ka 34.700 GHz"))
        } finally {
            BlePacketLogger.clear()
            rollingFile.delete()
        }

        // Raw GATT notification resets the 5,000 ms watchdog before falling stale
        val adapter = UnidenAdapter(context = appContext)
        adapter.onExternalValidHeartbeat(nowMs = 10_000L)
        assertEquals(DetectorAdapterState.CONNECTED, adapter.state)
        assertEquals(DetectorAdapterState.CONNECTED, adapter.evaluateWatchdogAt(13_500L))
        adapter.onRawGattNotificationReceived(nowMs = 13_500L)
        // +6,000 ms after original heartbeat, but only +2,500 ms after raw GATT notification -> still CONNECTED
        assertEquals(DetectorAdapterState.CONNECTED, adapter.evaluateWatchdogAt(16_000L))
        // Past 5,000 ms after raw GATT notification -> STALE
        assertEquals(DetectorAdapterState.STALE, adapter.evaluateWatchdogAt(19_000L))
    }

    // -------------------------------------------------------------------------
    // 18. Compact SESSION Labels + Phonetic "K A" Spacing + Theme Audio Routing
    // -------------------------------------------------------------------------

    @Test
    fun `18 compact session badges phonetic K A spacing and active theme audio routing`() {
        val sessionPanel = DrivingSessionPanelView(appContext)
        assertEquals("Ka 0", sessionPanel.kaBadgeText)
        assertEquals("K 0", sessionPanel.kBadgeText)
        assertEquals("L 0", sessionPanel.laserBadgeText)
        assertEquals("X 0", sessionPanel.xBadgeText)
        assertEquals("M 0", sessionPanel.mrcdBadgeText)
        assertEquals("W 0", sessionPanel.wazeBadgeText)

        assertEquals("K A band ahead", AlertAudioManager.normalizeKaPhoneticSpacing("Ka band ahead"))
        val chunks = AlertAudioManager.buildSpeechChunksForKaPronunciation("Ka band ahead")
        assertTrue(chunks.any { it is TtsSpeechChunk.Pause && it.durationMs == 120L })

        val audioManager = AlertAudioManager(appContext)
        try {
            val prevThemeState = RadarAppState.cockpitThemeState.value
            val prevDriverMode = RadarAppState.driverMode.value
            try {
                val customTheme = CockpitThemeSpec(
                    id = "driver.custom_audio_test",
                    name = "Custom Audio",
                    isBuiltIn = false,
                    audio = ThemeAudioSpec(
                        ttsTemplates = ThemeTtsTemplates(
                            radarFront = "Radio check: {band} target {frequency}",
                            useSystemVoice = true
                        )
                    )
                )
                val themeState = CockpitThemeState(
                    activeThemeId = customTheme.id,
                    customThemes = listOf(customTheme),
                    themeVoicePromptsEnabled = true
                )
                RadarAppState.updateCockpitThemeState(themeState)
                RadarAppState.updateDriverModeState(DriverModeProfilesState(activeMode = DriverMode.STANDARD))
                val resolved = RuntimeThemeResolver.resolve(
                    driverMode = DriverMode.STANDARD,
                    banditModeEnabled = false,
                    themeState = themeState
                )
                val spoken = audioManager.formatPreviewBandSpeech(
                    band = RadarBand.KA,
                    isInstantOn = false,
                    channel19VoiceActive = false,
                    runtimeTheme = resolved
                )
                assertTrue("Themed Ka preview must route through active theme template with phonetic K A: $spoken", spoken.contains("Radio check: K A target 34.7"))
            } finally {
                RadarAppState.updateCockpitThemeState(prevThemeState)
                RadarAppState.updateDriverModeState(DriverModeProfilesState(activeMode = prevDriverMode))
            }
        } finally {
            audioManager.shutdown()
        }
    }

    // -------------------------------------------------------------------------
    // 19. Saved Trips 30-FIFO + 5-Pin Cap + Auto-Save Distance/Time/Speed Filter
    // -------------------------------------------------------------------------

    @Test
    fun `19 saved trips 30 FIFO cap 5 pin limit clear protection and 0_30mi 3min 3mph filter`() = runBlocking {
        assertEquals(30, TripSummaryStore.MAX_SAVED_TRIPS)
        assertEquals(5, TripSummaryStore.MAX_PINNED_TRIPS)
        assertEquals(0.30f, RadarHudSettings.DEFAULT_MIN_TRIP_DISTANCE_MILES, 0.0001f)
        assertEquals(3, RadarHudSettings.DEFAULT_MIN_TRIP_DURATION_MINUTES)
        assertEquals(3.0, RadarHudSettings.MIN_TRIP_AVERAGE_SPEED_MPH, 0.0001)

        val store = TripSummaryStore(appContext)
        // Clear any leftover trips first (including unpinning if needed)
        val initial = store.tripHistoryFlow.first()
        initial.forEach { store.deleteTrip(it.id) }

        try {
            val baseTime = 1_750_000_000_000L
            // 35 trips: 5 old pinned trips + 30 unpinned trips (newest unpinned should push out oldest unpinned, never pinned)
            val seeded = (0 until 35).map { idx ->
                TripSummary(
                    id = "trip_$idx",
                    startedAtMs = baseTime + idx * 10_000L,
                    endedAtMs = baseTime + idx * 10_000L + 5_000L,
                    distanceMiles = 2.0 + idx,
                    averageSpeedMph = 30.0,
                    maxSpeedMph = 45.0,
                    radarAlertsCount = 0,
                    hazardAlertsCount = 0,
                    isPinned = idx < 5
                )
            }
            val retained = TripSummaryStore.enforceFifoAndSort(seeded)
            assertEquals(30, retained.size)
            assertEquals(5, retained.count { it.isPinned })
            assertTrue((0 until 5).all { idNum -> retained.any { it.id == "trip_$idNum" } })
            // Oldest unpinned trips (trip_5..trip_9) are evicted first
            assertFalse(retained.any { it.id == "trip_5" })
            assertTrue(retained.any { it.id == "trip_34" })

            // Save 6 trips to DataStore, pin 5, 6th pin must be blocked cleanly
            (0 until 6).forEach { idx ->
                store.saveTrip(
                    TripSummary(
                        id = "pin_test_$idx",
                        startedAtMs = baseTime + idx * 1_000L,
                        endedAtMs = baseTime + idx * 1_000L + 500L,
                        distanceMiles = 1.5,
                        averageSpeedMph = 25.0,
                        maxSpeedMph = 40.0,
                        radarAlertsCount = 0,
                        hazardAlertsCount = 0
                    )
                )
            }
            (0 until 5).forEach { idx ->
                assertTrue(store.toggleTripPinned("pin_test_$idx").getOrNull() == true)
            }
            val sixthPin = store.toggleTripPinned("pin_test_5")
            assertTrue(sixthPin.isFailure)
            assertEquals(TripSummaryStore.MAX_PINNED_REACHED_MESSAGE, sixthPin.exceptionOrNull()?.message)

            // Clear unpinned history must keep the 5 pinned trips
            store.clearHistory()
            val afterClear = store.tripHistoryFlow.first()
            assertEquals(5, afterClear.size)
            assertTrue(afterClear.all { it.isPinned })

            // TripSessionTracker rejects <= 0.30 mi, < 3 min, or < 3 mph
            val trackerShortDist = TripSessionTracker()
            trackerShortDist.startSession(nowMs = 0L)
            trackerShortDist.onLocationSample(Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 40.7500; longitude = -73.9800; accuracy = 5f; speed = 15f
            }, nowMs = 0L)
            trackerShortDist.onLocationSample(Location(LocationManager.GPS_PROVIDER).apply {
                // ~0.15 mi east
                latitude = 40.7500; longitude = -73.9772; accuracy = 5f; speed = 15f
            }, nowMs = 200_000L)
            assertNull(trackerShortDist.finishSession(nowMs = 200_000L))
        } finally {
            store.tripHistoryFlow.first().forEach { store.deleteTrip(it.id) }
        }
    }

    // -------------------------------------------------------------------------
    // 20. Shared-Bounds Zip Layer Alignment & Model-Aware Paint Catalog
    // -------------------------------------------------------------------------

    @Test
    fun `20 shared bounds theme normalization keeps stripes aligned and ModelPaintCatalog localizes generic paints`() {
        val baseBytes = encodeSolidRectPngBytes(200, 20, 20, 180, 180, Color.BLUE)
        val stripeBytes = encodeSolidRectPngBytes(200, 80, 30, 120, 170, Color.WHITE)
        val sharedBounds = ThemeAssetNormalizer.computeAlignedLayerBounds(
            layerBytesByPath = mapOf("base.png" to baseBytes, "stripes.png" to stripeBytes),
            basePath = "base.png"
        )!!
        assertEquals(Rect(20, 20, 180, 180), sharedBounds.contentBounds)

        val tempDir = File(appContext.cacheDir, "norm_align_test").apply { mkdirs() }
        try {
            val outBase = File(tempDir, "base_norm.png")
            val outStripe = File(tempDir, "stripes_norm.png")
            val resBase = ThemeAssetNormalizer.normalizePngTo256(baseBytes, "base.png", outBase, sharedBounds)
            val resStripe = ThemeAssetNormalizer.normalizePngTo256(stripeBytes, "stripes.png", outStripe, sharedBounds)
            assertEquals(resBase.contentBounds, resStripe.contentBounds)
        } finally {
            tempDir.deleteRecursively()
        }

        // Generic models use non-Ford paint names; Ford/BMW E93/Lucid Air preserve dedicated palettes
        val genericNames = ModelPaintCatalog.swatchesFor(VehicleAvatarModel.GENERIC_SEDAN).map { it.displayName }
        assertTrue(genericNames.contains("Glacier White"))
        assertFalse(genericNames.contains("Oxford White"))
        assertFalse(genericNames.contains("Vapor Blue"))

        val mustangNames = ModelPaintCatalog.swatchesFor(VehicleAvatarModel.MUSTANG).map { it.displayName }
        assertTrue(mustangNames.contains("Oxford White"))
        assertTrue(mustangNames.contains("Grabber Blue"))

        val bmwNames = ModelPaintCatalog.swatchesFor(VehicleAvatarModel.BMW_E93).map { it.displayName }
        assertTrue(bmwNames.contains("Alpine White"))

        val lucidSwatches = ModelPaintCatalog.swatchesFor(VehicleAvatarModel.LUCID_AIR)
        assertEquals(8, lucidSwatches.size)
        assertTrue(lucidSwatches.any { it.displayName == "Stellar White" })
    }

    // -------------------------------------------------------------------------
    // 21. ApiKeyVault + Direct Gemini REST Prompt Context & Missing-Key Handling
    // -------------------------------------------------------------------------

    @Test
    fun `21 apiKeyVault masking 3-key cap dual precedence redaction and Gemini prompt context`() = runBlocking {
        ApiKeyVault.resetForTesting()
        try {
            ApiKeyVault.init(appContext)
            assertEquals("Not configured", ApiKeyVault.maskApiKey(""))
            assertEquals("••••••••••••", ApiKeyVault.maskApiKey("123456"))
            assertEquals("••••••••••••abcdef", ApiKeyVault.maskApiKey("AIzaTestPrefix_abcdef"))
            assertNull(ApiKeyVault.sanitizeApiKey("YOUR_GEMINI_API_KEY"))
            assertNull(ApiKeyVault.sanitizeApiKey("YOUR_TOMTOM_API_KEY"))

            // Dual-source precedence IN_APP_VAULT > BUILD_CONFIG > NONE for both Gemini and TomTom
            ApiKeyVault.setBuildConfigKeysForTesting(geminiKey = "AIzaBuildGemini123456", tomTomKey = "ttBuildKey123456")
            assertEquals(ApiKeySource.BUILD_CONFIG, ApiKeyVault.geminiKeySource())
            assertEquals(ApiKeySource.BUILD_CONFIG, ApiKeyVault.tomTomKeySource())
            assertEquals("AIzaBuildGemini123456", ApiKeyVault.effectiveGeminiApiKey())
            assertEquals("ttBuildKey123456", ApiKeyVault.effectiveTomTomApiKey())

            assertTrue(ApiKeyVault.setGeminiApiKey("AIzaVaultGemini999999"))
            assertTrue(ApiKeyVault.setTomTomApiKey("ttVaultKey888888"))
            assertEquals(ApiKeySource.IN_APP_VAULT, ApiKeyVault.geminiKeySource())
            assertEquals(ApiKeySource.IN_APP_VAULT, ApiKeyVault.tomTomKeySource())
            assertEquals("AIzaVaultGemini999999", ApiKeyVault.effectiveGeminiApiKey())
            assertEquals("ttVaultKey888888", ApiKeyVault.effectiveTomTomApiKey())

            // Custom keys cap at 3
            val k1 = ApiKeyVault.addCustomKey("K1", "custom_secret_111111").getOrThrow()
            ApiKeyVault.addCustomKey("K2", "custom_secret_222222").getOrThrow()
            ApiKeyVault.addCustomKey("K3", "custom_secret_333333").getOrThrow()
            assertTrue(ApiKeyVault.addCustomKey("K4", "custom_secret_444444").isFailure)
            assertTrue(ApiKeyVault.removeCustomKey(k1.id))
            assertEquals(2, ApiKeyVault.customKeys().size)

            // RedactSecrets scrubs vault keys, custom keys, query keys, and header keys
            val dirty = "x-goog-api-key: AIzaVaultGemini999999 &key=ttVaultKey888888 custom=custom_secret_222222"
            val clean = ApiKeyVault.redactSecrets(dirty)
            assertFalse(clean.contains("AIzaVaultGemini999999"))
            assertFalse(clean.contains("ttVaultKey888888"))
            assertFalse(clean.contains("custom_secret_222222"))

            // Clearing both sources returns MissingKey cleanly without crashing
            ApiKeyVault.clearGeminiApiKey()
            ApiKeyVault.setBuildConfigKeysForTesting(geminiKey = null, tomTomKey = null)
            assertEquals(ApiKeySource.NONE, ApiKeyVault.geminiKeySource())
            val missingResult = RadarAiRepository.generateDriveBriefResult(
                speedMph = 55.0,
                destination = null,
                filterMode = FilterMode.CRUISE_CONE,
                unidenState = UnidenConnectionState.Disconnected,
                activeRadar = null,
                alertsAhead = emptyList(),
                context = appContext
            )
            assertTrue(missingResult is GeminiApiResult.MissingKey)

            // Multi-bogey + isCorrelatedThreat + RadarMuteReason context serialization
            val bogeyPrimary = TrackedBogey(
                key = "p1",
                alertId = "a_ka",
                band = RadarBand.KA,
                frequencyGhz = 34.700,
                direction = RadarDirection.FRONT,
                signalBars = 6,
                maxBars = 8,
                isCorrelatedThreat = true,
                isPriority = true
            )
            val bogeySecondary = TrackedBogey(
                key = "s1",
                alertId = "a_k",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                direction = RadarDirection.REAR,
                signalBars = 2,
                maxBars = 8,
                status = BogeyTelemetryStatus.LOCKED_OUT,
                detailLabel = "MUTED · LOCKOUT"
            )
            val promptCtx = RadarAiRepository.formatActiveBogeyLines(
                activeRadar = UnidenAlert("a_ka", RadarBand.KA, 34.700, 6, 8, RadarDirection.FRONT, isMuted = false, isCorrelatedThreat = true),
                activeBogeys = listOf(bogeyPrimary, bogeySecondary),
                primaryMuteReason = null,
                rfSuppressionReason = null,
                isDetectorMuted = false
            )
            assertTrue(promptCtx.contains("[PRIMARY]"))
            assertTrue(promptCtx.contains("[SECONDARY]"))
            assertTrue(promptCtx.contains("isCorrelatedThreat=true"))
            assertTrue(promptCtx.contains("muteReason=LOCKOUT"))
        } finally {
            ApiKeyVault.resetForTesting()
        }
    }

    // -------------------------------------------------------------------------
    // 22. Live-GPS Reroute Origin, Stationary Reroute Lockout & Preposition Cleanup
    // -------------------------------------------------------------------------

    @Test
    fun `22 live gps reroute origin stationary lockout heading guard and dangling preposition cleanup`() {
        assertEquals(3.0, NavigatorHolder.STATIONARY_REROUTE_MIN_SPEED_MPH, 0.0001)
        assertEquals("Keep straight", AddressDisplayFormatter.stripDanglingManeuverPreposition("Keep straight on"))
        assertEquals("Turn left", AddressDisplayFormatter.normalizeNavigationInstruction("Turn left onto."))

        val prevLoc = RadarAppState.currentLocation.value
        val prevDr = RadarAppState.deadReckoningState.value
        val prevGpsLoss = RadarAppState.gpsLossMuteState.value
        try {
            val nowMs = 9_000_000L
            RadarAppState.updateDeadReckoningState(DeadReckoningState(isActive = false))
            RadarAppState.updateGpsLossMuteState(GpsLossMuteState(isGpsLost = false))
            val liveFix = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 40.8123
                longitude = -73.9456
                accuracy = 6f
                speed = 5.5f // ~12.3 mph (< 18 mph guard)
                bearing = 95f
                time = nowMs
            }
            RadarAppState.updateLocation(liveFix)

            // Under 18 mph -> heading omitted to prevent stationary arrow spin
            assertNull(
                NavigatorHolder.resolveSanitizedVehicleHeadingDeg(
                    location = liveFix,
                    speedMph = 12.3,
                    recentMultipathJump = false,
                    nowMs = nowMs
                )
            )

            val rerouteOrigin = NavigatorHolder.resolveLiveOriginForOffRouteRecalculation(
                preferredOrigin = LatLngPoint(40.7000, -74.0000),
                nowMs = nowMs
            )
            assertNotNull(rerouteOrigin)
            assertEquals(40.8123, rerouteOrigin!!.lat, 1e-4)

            // During GPS loss -> must return null instead of cached Home/trip origin
            RadarAppState.updateGpsLossMuteState(GpsLossMuteState(isGpsLost = true))
            assertNull(
                NavigatorHolder.resolveLiveOriginForOffRouteRecalculation(
                    preferredOrigin = LatLngPoint(40.7000, -74.0000),
                    nowMs = nowMs
                )
            )
        } finally {
            prevLoc?.let { RadarAppState.updateLocation(it) }
            RadarAppState.updateDeadReckoningState(prevDr)
            RadarAppState.updateGpsLossMuteState(prevGpsLoss)
        }
    }

    // -------------------------------------------------------------------------
    // 23. WazeAlertFilterConfig Default & Subtype Normalization
    // -------------------------------------------------------------------------

    @Test
    fun `23 wazeAlertFilterConfig defaults stopped shoulder car OFF and normalizes subtype labels`() {
        val defaultCfg = WazeAlertFilterConfig()
        assertFalse(defaultCfg.shoulderCarEnabled)
        assertEquals(7, WazeAlertFilterConfig.TOTAL_CATEGORY_COUNT)
        assertEquals(6, defaultCfg.enabledCategoryCount)

        val shoulderAlert = RoadAlert(
            id = "waze_shoulder_1",
            type = SabreAlertType.HAZARD,
            label = "Hazard",
            description = "HAZARD_ON_SHOULDER_CAR_STOPPED",
            lat = 40.75,
            lng = -73.98,
            timestampSec = 1_750_000_000L,
            rawSubtype = "HAZARD_ON_SHOULDER_CAR_STOPPED"
        )
        assertFalse(defaultCfg.matches(shoulderAlert))
        assertTrue(defaultCfg.copy(shoulderCarEnabled = true).matches(shoulderAlert))
        assertEquals(
            "Car Stopped on Shoulder",
            WazeAlertFilterConfig.normalizeWazeSubtypeDisplay("HAZARD_ON_SHOULDER_CAR_STOPPED")
        )
    }

    // -------------------------------------------------------------------------
    // 24. Uniden R8w BLE Protocol Hardening (2C86686A, Heartbeat, Clear, 20B, Sub-24 GHz)
    // -------------------------------------------------------------------------

    @Test
    fun `24 r8w GATT pairing tx queue heartbeat clear 20B bar safety and sub-24 GHz formatting`() {
        val r8wAlerts = UnidenPacketParser.GattCharacteristicDescriptor(
            serviceUuid = UnidenPacketParser.R8W_SERVICE_UUID,
            characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
            properties = BluetoothGattCharacteristic.PROPERTY_NOTIFY
        )
        val cmdSvcUuid = UUID.fromString("1842467c-7cbc-11e9-8f9e-2a86e4085a59")
        val cmd2c86 = UnidenPacketParser.GattCharacteristicDescriptor(
            serviceUuid = cmdSvcUuid,
            characteristicUuid = UUID.fromString("2c86686a-7cbc-11e9-8f9e-2a86e4085a59"),
            properties = BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
        )
        val legacy2d86 = UnidenPacketParser.GattCharacteristicDescriptor(
            serviceUuid = UnidenPacketParser.R8W_SERVICE_UUID,
            characteristicUuid = UUID.fromString("2d86686a-7cbc-11e9-8f9e-2a86e4085a59"),
            properties = BluetoothGattCharacteristic.PROPERTY_WRITE
        )
        val gattPair = UnidenPacketParser.selectGattPair(listOf(r8wAlerts, legacy2d86, cmd2c86))
        assertEquals(cmd2c86.characteristicUuid, gattPair.command?.characteristicUuid)

        // Generation-tokened in-flight TX gate
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val bleManager = UnidenR8BleManager(appContext, scope, onAlertReceived = {}, onMuteStateUpdated = {})
            val seq = bleManager.simulateStartInFlightTxForTest()
            assertTrue(bleManager.isTxWriteInFlightForTest())
            assertFalse(bleManager.completeInFlightTxIfMatching(seq + 1))
            bleManager.completeInFlightTxIfMatching(seq)
            assertFalse(bleManager.isTxWriteInFlightForTest())
        } finally {
            scope.cancel()
        }

        // 5987B4EF command ACK/NAK response
        assertTrue(UnidenPacketParser.parseCommandResponse("RDrespACK".toByteArray(Charsets.US_ASCII)).isAck)
        assertTrue(UnidenPacketParser.parseCommandResponse("RDrespNAK".toByteArray(Charsets.US_ASCII)).isNak)

        // 6C290D2E telemetry heartbeat
        val hb = UnidenPacketParser.parseR8wTelemetryHeartbeat("12.7&1&SE,67,124,C&0&4&N&D".toByteArray(Charsets.US_ASCII))
        assertNotNull(hb)
        assertEquals(12.7, hb!!.batteryVolts!!, 0.01)
        assertTrue(hb.isMuted)
        assertEquals(67.0, hb.speedMph!!, 0.1)
        assertEquals(124.0, hb.altitudeFeet!!, 0.1)
        assertEquals(UnidenSensitivityMode.CITY, hb.sensitivityMode)

        // 0&0&0&0 alert clear frame
        val clearRaw = "0&0&0&0".toByteArray(Charsets.US_ASCII)
        assertTrue(UnidenPacketParser.isR8wAlertClearFrame(clearRaw))
        val clearParsed = UnidenPacketParser.parseAlertPacket(clearRaw)
        assertTrue(clearParsed is ParsedR8Packet.Heartbeat && clearParsed.isAlertClear)

        // 20B pre-MTU fragment must NOT read raw signal 90 as 8 bars
        val truncated20B = UnidenPacketParser.parseAlertPacket("1,00,K,,90,24.1500,".toByteArray(Charsets.US_ASCII))
        assertTrue("Missing/truncated bar count must not treat raw signal 90 as 8 bars", truncated20B is ParsedR8Packet.Heartbeat)

        // Full CSV with bars=1, raw=90, sub-24 GHz K=23.936 GHz parses cleanly and formats "K 23.936 GHz"
        val sub24Frame = UnidenPacketParser.parseAlertPacket("1,00,K,1,90,23.9360,".toByteArray(Charsets.US_ASCII))
        assertTrue(sub24Frame is ParsedR8Packet.Alert)
        val alert = (sub24Frame as ParsedR8Packet.Alert).alert
        assertEquals(1, alert.signalBars)
        assertEquals(23.936, alert.frequencyGhz!!, 0.001)
        assertEquals("K 23.936 GHz", RadarBandMeterRenderer.formatBogeyBandAndFrequency(alert.band, alert.frequencyGhz))
    }

    // -------------------------------------------------------------------------
    // 25. Standalone Lockout Banner Suppression When BLE Detector Paired / Reconnecting
    // -------------------------------------------------------------------------

    @Test
    fun `25 standalone lockout cue is suppressed for paired BLE detectors including reconnects`() {
        val zone = AutoMuteZoneEntity(
            id = "lock_k_1",
            source = AlertSource.RADAR.name,
            lat = 40.7500,
            lng = -73.9800,
            radiusMeters = 180.0,
            radarBand = RadarBand.K.name,
            frequencyGhz = 24.150,
            origin = AutoMuteOrigin.LIVE_LOCKOUT.name
        )
        val carLoc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 40.7500
            longitude = -73.9800
            accuracy = 5f
        }
        val baseSettings = RadarHudSettings(autoLockoutsEnabled = true)

        // Pure standalone GPS (no paired/active BLE detector) -> shows cue
        assertNotNull(
            LockoutEngine.evaluateStandaloneGpsLockoutCue(
                location = carLoc,
                settings = baseSettings,
                isBleDetectorConnected = false,
                autoMuteZones = listOf(zone),
                lockoutRules = emptyList()
            )
        )

        // Paired BLE detector suppresses standalone cue whether Connected, Scanning, Reconnecting, Error, or saved address
        val reconnectingSuppressed = RadarForegroundService.isStandaloneLockoutSuppressedByBleState(
            connState = UnidenConnectionState.Error("Reconnecting"),
            sessionMode = DetectorSessionMode.STANDALONE_GPS,
            wasDetectorConnectedThisSession = true,
            adapterState = DetectorAdapterState.RECONNECTING,
            preferredR8Address = "AA:BB:CC:DD:EE:FF",
            lastPairedBleUuid = "",
            pairedDevices = listOf(PairedBtDevice("Uniden R8w", "AA:BB:CC:DD:EE:FF", likelyUnidenR8 = true))
        )
        assertTrue(reconnectingSuppressed)
        assertNull(
            LockoutEngine.evaluateStandaloneGpsLockoutCue(
                location = carLoc,
                settings = baseSettings,
                isBleDetectorConnected = reconnectingSuppressed,
                autoMuteZones = listOf(zone),
                lockoutRules = emptyList()
            )
        )
    }
}
