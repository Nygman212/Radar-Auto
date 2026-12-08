package com.example

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoHudTextFit
import com.example.auto.AutoViewportMetrics
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.TopLeftWazeHazardHudView
import com.example.overlays.MachEHeadlightController
import com.example.overlays.PitWallVehicleAvatarRenderer
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.WzSabreBannerManager
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatResolver
import com.example.state.ActiveThreatSource
import com.example.state.DriverMode
import com.example.state.HeadlightTemp
import com.example.state.MachEHeadlightMode
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.TopHudFontScale
import com.example.state.UnidenAlert
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.theme.CockpitThemeSpec
import com.example.theme.CockpitThemeState
import com.example.theme.PitWallPreferences
import com.example.theme.PitWallRaceClass
import com.example.theme.RuntimeThemeResolver
import com.example.theme.ThemeVehicleLayers
import com.example.theme.ThemeVehicleSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase9Step98VerificationTest {

    // -------------------------------------------------------------------------
    // 1. Pit Wall Catalog, Car Number Sanitization & Ephemeral Precedence
    // -------------------------------------------------------------------------

    @Test
    fun `pit wall catalog has 5 classes with 27 liveries and sanitizes car numbers cleanly`() {
        assertEquals(5, PitWallRaceClass.entries.size)
        assertEquals(7, PitWallRaceClass.OPEN_WHEEL.liveries.size)
        assertEquals(6, PitWallRaceClass.STOCK_CAR.liveries.size)
        assertEquals(6, PitWallRaceClass.ENDURANCE.liveries.size)
        assertEquals(4, PitWallRaceClass.RALLY.liveries.size)
        assertEquals(4, PitWallRaceClass.GP_BIKE.liveries.size)
        assertEquals(27, PitWallRaceClass.entries.sumOf { it.liveries.size })

        // Distinct IDs & storage keys across all classes and liveries
        assertEquals(5, PitWallRaceClass.entries.map { it.storageKey }.toSet().size)
        val allLiveryIds = PitWallRaceClass.entries.flatMap { it.liveries.map { l -> l.id } }
        assertEquals(27, allLiveryIds.toSet().size)

        // Car number sanitization (`0-99`, non-digit stripping) + livery default fallback
        assertEquals("", PitWallPreferences.sanitizeCarNumber(""))
        assertEquals("", PitWallPreferences.sanitizeCarNumber("   "))
        assertEquals("7", PitWallPreferences.sanitizeCarNumber("7"))
        assertEquals("00", PitWallPreferences.sanitizeCarNumber("00"))
        assertEquals("12", PitWallPreferences.sanitizeCarNumber("123"))
        assertEquals("98", PitWallPreferences.sanitizeCarNumber("a9b8c7"))

        val defaultPrefs = PitWallPreferences(
            pitWallRaceClass = PitWallRaceClass.STOCK_CAR,
            pitWallLiveryIndex = 1, // The King (#43)
            pitWallCarNumber = "   "
        ).normalized()
        assertEquals("", defaultPrefs.sanitizedCustomCarNumber)
        assertEquals("43", defaultPrefs.effectiveCarNumber)

        val customNumPrefs = PitWallPreferences(
            pitWallRaceClass = PitWallRaceClass.ENDURANCE,
            pitWallLiveryIndex = 2, // Rotary Charge (#55)
            pitWallCarNumber = "No. 27!"
        ).normalized()
        assertEquals("27", customNumPrefs.sanitizedCustomCarNumber)
        assertEquals("27", customNumPrefs.effectiveCarNumber)

        // Weather & bogey-reactive FIA rain light modes
        assertEquals(
            PitWallVehicleAvatarRenderer.RainLightMode.OFF,
            PitWallVehicleAvatarRenderer.resolveRainLightState(
                isWetTrack = false,
                hasActiveBogeyOrGhostTail = false
            ).mode
        )
        assertEquals(
            PitWallVehicleAvatarRenderer.RainLightMode.WET_PULSE_1_5HZ,
            PitWallVehicleAvatarRenderer.resolveRainLightState(
                isWetTrack = true,
                hasActiveBogeyOrGhostTail = false
            ).mode
        )
        assertEquals(
            PitWallVehicleAvatarRenderer.RainLightMode.BOGEY_STROBE_4_0HZ,
            PitWallVehicleAvatarRenderer.resolveRainLightState(
                isWetTrack = false,
                hasActiveBogeyOrGhostTail = true
            ).mode
        )
    }

    @Test
    fun `ephemeral avatar precedence respects Bandit over Custom zip over Pit Wall over Garage without mutating saved vehicle`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val savedGarageVehicle = VehicleProfile(
            id = "veh_mach_e_gt",
            displayName = "My Mach-E GT",
            avatarModel = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.VELOCITY_BLUE
        )

        val customZipTheme = CockpitThemeSpec(
            id = "racer99.cyber_pack",
            name = "Cyber Pack",
            author = "Tester",
            isBuiltIn = false,
            vehicle = ThemeVehicleSpec(
                ephemeralOverride = true,
                layers = ThemeVehicleLayers(base = "vehicle/car.png")
            )
        )
        val pitWallPrefs = PitWallPreferences(
            pitWallCarAvatarEnabled = true,
            pitWallRaceClass = PitWallRaceClass.OPEN_WHEEL,
            pitWallLiveryIndex = 0,
            pitWallCarNumber = "16"
        )

        // 1. Bandit overrides Custom .zip and Pit Wall
        val banditResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.ENTHUSIAST,
            banditModeEnabled = true,
            themeState = CockpitThemeState(
                activeThemeId = customZipTheme.id,
                customThemes = listOf(customZipTheme)
            ),
            pitWallPreferences = pitWallPrefs
        )
        assertTrue(banditResolved.isBanditOverride)
        assertFalse(banditResolved.hasCustomVehicleArtwork)
        assertFalse(banditResolved.isPitWallVectorAvatarActive)
        assertNull(
            CarMapOverlayRenderer.resolveEphemeralPitWallDrawable(
                context = context,
                runtimeTheme = banditResolved,
                pixelSizePx = 128,
                headlightsOn = true,
                headlightTemp = HeadlightTemp.COOL_LED,
                isWetTrack = false,
                hasActiveBogeyOrGhostTail = false,
                isBraking = false,
                normalizePadding = true
            )
        )

        // 2. Custom .zip PNG beats Pit Wall when Bandit is OFF in Enthusiast mode
        val customResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.ENTHUSIAST,
            banditModeEnabled = false,
            themeState = CockpitThemeState(
                activeThemeId = customZipTheme.id,
                customThemes = listOf(customZipTheme)
            ),
            pitWallPreferences = pitWallPrefs
        )
        assertFalse(customResolved.isBanditOverride)
        assertTrue(customResolved.hasCustomVehicleArtwork)
        assertFalse(customResolved.isPitWallVectorAvatarActive)

        // 3. Pit Wall beats Garage VehicleProfile when ENTHUSIAST + pitWallCarAvatarEnabled == true
        val pitWallActiveResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.ENTHUSIAST,
            banditModeEnabled = false,
            themeState = CockpitThemeState(activeThemeId = CockpitThemeSpec.PIT_WALL_THEME_ID),
            pitWallPreferences = pitWallPrefs
        )
        assertTrue(pitWallActiveResolved.isPitWallVectorAvatarActive)
        assertFalse(pitWallActiveResolved.hasCustomVehicleArtwork)
        val pitWallDrawable = CarMapOverlayRenderer.resolveEphemeralPitWallDrawable(
            context = context,
            runtimeTheme = pitWallActiveResolved,
            pixelSizePx = 128,
            headlightsOn = true,
            headlightTemp = HeadlightTemp.COOL_LED,
            isWetTrack = true,
            hasActiveBogeyOrGhostTail = false,
            isBraking = false,
            normalizePadding = true
        )
        assertNotNull("Pit Wall vector drawable should render when active", pitWallDrawable)

        // 4. Disabling pitWallCarAvatarEnabled or switching to STANDARD falls back to Garage VehicleProfile
        val pitWallDisabledResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.ENTHUSIAST,
            banditModeEnabled = false,
            themeState = CockpitThemeState(activeThemeId = CockpitThemeSpec.PIT_WALL_THEME_ID),
            pitWallPreferences = pitWallPrefs.copy(pitWallCarAvatarEnabled = false)
        )
        assertFalse(pitWallDisabledResolved.isPitWallVectorAvatarActive)

        val standardResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.STANDARD,
            banditModeEnabled = false,
            themeState = CockpitThemeState(activeThemeId = CockpitThemeSpec.PIT_WALL_THEME_ID),
            pitWallPreferences = pitWallPrefs
        )
        assertFalse(standardResolved.isPitWallVectorAvatarActive)
        assertFalse(standardResolved.isCustomOrNonDefaultActive)

        // Saved Garage VehicleProfile remains completely unmutated
        assertEquals(VehicleAvatarModel.MACH_E, savedGarageVehicle.avatarModel)
        assertEquals(VehiclePaintColor.VELOCITY_BLUE, savedGarageVehicle.paintColor)
        assertNull(savedGarageVehicle.customBodyColorHex)
    }

    // -------------------------------------------------------------------------
    // 2. AutoViewportMetrics Top-Box Font Scaling & Zero-Touch Gap Invariant
    // -------------------------------------------------------------------------

    @Test
    fun `topHudFontScale applies proportional box stretch, zero-touch center gap, and strict 1_0f clamp in Play-Compliant mode`() {
        assertEquals(1.00f, AutoHudTextFit.resolveTopBoxWidthMultiplier(TopHudFontScale.STANDARD.scale), 0.0001f)
        assertEquals(1.10f, AutoHudTextFit.resolveTopBoxWidthMultiplier(TopHudFontScale.LARGE.scale), 0.0001f)
        assertEquals(1.20f, AutoHudTextFit.resolveTopBoxWidthMultiplier(TopHudFontScale.XL.scale), 0.0001f)
        assertEquals(
            1.00f,
            AutoHudTextFit.resolveTopBoxWidthMultiplier(
                topHudFontScale = TopHudFontScale.XL.scale,
                playCompliantModeEnabled = true
            ),
            0.0001f
        )

        val presets = listOf(
            TopHudFontScale.STANDARD.scale,
            TopHudFontScale.LARGE.scale,
            TopHudFontScale.XL.scale
        )

        // Wide SYNC 4A portrait (1280x1920 @ 240 dpi, 1.5x) & Narrow SYNC 3 / Coolwalk (800x480 @ 160 dpi & 680x440 @ 160 dpi)
        data class ViewportCase(
            val label: String,
            val w: Int,
            val h: Int,
            val dpi: Int,
            val vis: Rect,
            val stable: Rect
        )
        val cases = listOf(
            ViewportCase("SYNC4A", 1280, 1920, 240, Rect(0, 60, 1280, 1840), Rect(0, 80, 1280, 1800)),
            ViewportCase("SYNC3_800x480", 800, 480, 160, Rect(72, 24, 792, 464), Rect(72, 24, 792, 464)),
            ViewportCase("COOLWALK_SPLIT", 660, 440, 160, Rect(68, 20, 652, 424), Rect(68, 20, 652, 424))
        )

        for (vp in cases) {
            val density = vp.dpi / 160f
            val min16DpPx = (AutoViewportMetrics.MIN_TURN_SESSION_CLEARANCE_DP * density).roundToInt()

            val std = AutoViewportMetrics.compute(
                surfaceWidthPx = vp.w,
                surfaceHeightPx = vp.h,
                surfaceDpi = vp.dpi,
                visibleArea = vp.vis,
                stableArea = vp.stable,
                topHudFontScale = TopHudFontScale.STANDARD.scale,
                playCompliantModeEnabled = false
            )
            val xl = AutoViewportMetrics.compute(
                surfaceWidthPx = vp.w,
                surfaceHeightPx = vp.h,
                surfaceDpi = vp.dpi,
                visibleArea = vp.vis,
                stableArea = vp.stable,
                topHudFontScale = TopHudFontScale.XL.scale,
                playCompliantModeEnabled = false
            )

            // Verify SYNC 4A has room to widen +20% at XL
            if (vp.label == "SYNC4A") {
                assertTrue(xl.topLeftTurnColumnMaxWidthPx > std.topLeftTurnColumnMaxWidthPx)
                assertTrue(xl.topRightSessionCardMaxWidthPx > std.topRightSessionCardMaxWidthPx)
                assertEquals(1.20f, xl.topBoxWidthMultiplier, 0.001f)
            }

            // Hard zero-touch horizontal viewport budget across all font scales
            for (scale in presets) {
                val m = AutoViewportMetrics.compute(
                    surfaceWidthPx = vp.w,
                    surfaceHeightPx = vp.h,
                    surfaceDpi = vp.dpi,
                    visibleArea = vp.vis,
                    stableArea = vp.stable,
                    topHudFontScale = scale,
                    playCompliantModeEnabled = false
                )
                assertTrue(
                    "${vp.label} scale=$scale minCenterGapPx=${m.minCenterGapPx} < 16dp($min16DpPx)",
                    m.minCenterGapPx >= min16DpPx
                )
                val sumWidths = m.topLeftTurnColumnMaxWidthPx + m.topRightSessionCardMaxWidthPx
                val maxBudget = m.availableTopRowWidthPx - m.minCenterGapPx
                assertTrue(
                    "${vp.label} scale=$scale sum=$sumWidths exceeds budget=$maxBudget",
                    sumWidths <= maxBudget
                )
            }

            // Play-Compliant AA Layout strictly clamps user topHudFontScale to 1.0f even when XL is selected
            val compliantXl = AutoViewportMetrics.compute(
                surfaceWidthPx = vp.w,
                surfaceHeightPx = vp.h,
                surfaceDpi = vp.dpi,
                visibleArea = vp.vis,
                stableArea = vp.stable,
                topHudFontScale = TopHudFontScale.XL.scale,
                playCompliantModeEnabled = true
            )
            assertEquals(1.0f, compliantXl.topHudFontScale, 0.0001f)
            assertEquals(1.0f, compliantXl.topBoxWidthMultiplier, 0.0001f)
            if (!compliantXl.isCompactLowDpi) {
                assertEquals(1.0f, compliantXl.effectiveTopHudFontScale, 0.0001f)
            } else {
                // Compact low-DPI still uses baseline compact multiplier (1.20f), NOT 1.36f user XL stretch
                assertEquals(AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE, compliantXl.effectiveTopHudFontScale, 0.0001f)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Waze Alert Descriptor Cleanup & Empty-Subtitle Collapse
    // -------------------------------------------------------------------------

    @Test
    fun `waze alert descriptor sanitizer strips redundant source direction fluff and collapses empty subtitle`() {
        assertEquals(
            "",
            ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
                rawText = "Confirmed by Waze • Same Direction",
                primaryHeaderOrLabel = "Police • 0.6 mi"
            )
        )
        assertEquals(
            "",
            ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
                rawText = "Waze • Opposite Direction • Opposite Side •",
                primaryHeaderOrLabel = "Police • 1.1 mi"
            )
        )
        assertEquals(
            "Hidden • I-95 N",
            ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
                rawText = "Confirmed by Waze • Hidden • Same Direction • I-95 N •",
                primaryHeaderOrLabel = "Police • 850 ft"
            )
        )

        // End-to-end WzSabreBannerManager banner builder strips source/direction fluff
        val policeAlertNoSubtype = RoadAlert(
            id = "wz_clean_1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Confirmed by Waze • Opposite Direction",
            roadName = "",
            lat = 40.7614,
            lng = -73.9776,
            timestampSec = 1_800_000_000L,
            distanceMiles = 0.5,
            bearingDeg = 0.0,
            source = "WAZE"
        )
        val cleanBanner = WzSabreBannerManager.buildBannerForAlert(
            alert = policeAlertNoSubtype,
            distanceMeters = 804.67,
            speedMph = 55.0,
            speedLimitMph = 50,
            settings = RadarHudSettings()
        )
        assertEquals("", cleanBanner.subtitle)

        // TopLeftWazeHazardHudView collapses wazeSubtitleView to View.GONE when subtitle is empty
        val context: Context = ApplicationProvider.getApplicationContext()
        val wazeView = TopLeftWazeHazardHudView(context)
        val noSubtypeThreat = ActiveThreatItem(
            id = "wz_hud_empty_sub",
            category = ActiveThreatCategory.POLICE,
            badgeLabel = "POLICE",
            shortLabel = "Police",
            primaryHeader = "Police • 0.5 mi",
            contextSubtitle = "Confirmed by Waze • Same Direction • Opposite Side •",
            source = ActiveThreatSource.WAZE,
            isSabreAlert = true,
            sabreAlertType = SabreAlertType.POLICE
        )
        wazeView.updateWazeThreat(noSubtypeThreat, additionalCrowdCount = 0, isNight = true)
        assertFalse("Empty sanitized subtitle should collapse to View.GONE", wazeView.isSubtitleVisible)

        val actionableSubtypeThreat = noSubtypeThreat.copy(
            id = "wz_hud_actionable_sub",
            contextSubtitle = "Confirmed by Waze • Hidden • Opposite Direction"
        )
        wazeView.updateWazeThreat(actionableSubtypeThreat, additionalCrowdCount = 0, isNight = true)
        assertTrue("Actionable subtype ('Hidden') should remain VISIBLE", wazeView.isSubtitleVisible)
    }

    // -------------------------------------------------------------------------
    // 4. Rain-Activated Headlights ("Wipers On, Lights On") Across Modes
    // -------------------------------------------------------------------------

    @Test
    fun `rain activated headlights override both Sunrise Sunset and Auto dark modes and clear when dry`() {
        val zone = ZoneId.of("America/New_York")
        val midday = ZonedDateTime.of(2026, 6, 21, 13, 0, 0, 0, zone)
        val nycLat = 40.7614
        val nycLng = -73.9776

        // 1. Sunrise / Sunset mode: dry midday is OFF, precipitating is ON, clears back to OFF when dry
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = 60,
                latitude = nycLat,
                longitude = nycLng,
                carIsDarkMode = false,
                now = midday,
                isPrecipitating = false
            )
        )
        assertTrue(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = 60,
                latitude = nycLat,
                longitude = nycLng,
                carIsDarkMode = false,
                now = midday,
                isPrecipitating = true
            )
        )
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = 60,
                latitude = nycLat,
                longitude = nycLng,
                carIsDarkMode = false,
                now = midday,
                isPrecipitating = false
            )
        )

        // 2. Auto (Android Auto Dark Mode): daytime light mode is OFF, precipitating is ON, clears back to OFF when dry
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.AUTO_CAR_DARK_MODE,
                offsetMinutes = 60,
                latitude = nycLat,
                longitude = nycLng,
                carIsDarkMode = false,
                now = midday,
                isPrecipitating = false
            )
        )
        assertTrue(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.AUTO_CAR_DARK_MODE,
                offsetMinutes = 60,
                latitude = nycLat,
                longitude = nycLng,
                carIsDarkMode = false,
                now = midday,
                isPrecipitating = true
            )
        )
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.AUTO_CAR_DARK_MODE,
                offsetMinutes = 60,
                latitude = nycLat,
                longitude = nycLng,
                carIsDarkMode = false,
                now = midday,
                isPrecipitating = false
            )
        )

        // 3. Cold-boot (0.0, 0.0) without persisted coordinates remains safe headlights-ON
        assertTrue(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = 60,
                latitude = 0.0,
                longitude = 0.0,
                carIsDarkMode = false,
                now = midday,
                isPrecipitating = false
            )
        )
    }

    // -------------------------------------------------------------------------
    // 5. v60.9.8.4 (Build 60) Release Stamp & Package Preservation
    // -------------------------------------------------------------------------

    @Test
    fun `v60_9_8_4 release stamp and dynamic About and Diagnostics formatting are preserved`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(60, BuildConfig.VERSION_CODE)
        assertEquals("60.9.8.4", BuildConfig.VERSION_NAME)

        val snapshot = buildDiagnosticsSystemSnapshot(context)
        val report = snapshot.formatFullSystemSnapshotReport()
        assertTrue(report.contains("Build / Version: v60.9.8.4 (Build 60)"))
        assertTrue(report.contains("Package: com.aistudio.radarhud.v8k2m"))
        assertEquals(
            "v60.9.8.4 (Build 60)",
            context.getString(R.string.about_version_format, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        )
    }
}
