package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.state.AmbientWeatherSnapshot
import com.example.state.AppThemeMode
import com.example.state.BrakeLightHysteresisGate
import com.example.state.ConvertibleRoofMode
import com.example.state.DriverMode
import com.example.state.GarageBackupCodec
import com.example.state.GenericRoofStyle
import com.example.state.HeadlightTemp
import com.example.state.PaintFinish
import com.example.state.RadarAppState
import com.example.state.ReactiveAlertHaloMode
import com.example.state.RoofCargoBoxStyle
import com.example.state.SettingsStore
import com.example.state.SunroofPanelType
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleStripeStyle
import com.example.theme.CockpitThemeRepository
import com.example.theme.CockpitThemeSpec
import com.example.theme.CockpitThemeState
import com.example.theme.RuntimeThemeResolver
import com.example.theme.ThemeAssetNormalizer
import com.example.theme.ThemeAudioTrimmer
import com.example.theme.ThemeImportResult
import com.example.theme.ThemePackImporter
import com.example.ui.theme.DayRadarColors
import com.example.ui.theme.NightRadarColors
import com.example.ui.theme.RadarColorPalette
import com.example.ui.theme.RadarHudTheme
import com.example.ui.theme.RadarTheme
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
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/**
 * Phase 9.6 Step 9.6.7 Verification Suite:
 * 1. Theme ID `<username>.<theme_name>` regex + reserved ID blocklist
 * 2. `.zip`-only importer security (JSON reject, path traversal, UNIX symlinks, 5 MB cap)
 * 3. 10-slot cap + in-place overwrite at 10/10 + A–Z catalog sort below Default/Pit Wall
 * 4. 256×256 PNG normalization, locked artwork vs per-swatch PNGs, & audio cue trimmings (500/1000 ms + 35 ms fade)
 * 5. Ephemeral theme isolation, Enthusiast gating, Bandit precedence, Day fallback & tactical safety colors
 * 6. GarageBackupCodec JSON round-trip + Garage 2.0 roof/cargo collision guard & brake hysteresis gate
 * 7. Release bump invariants (`v58.9.6.7 (Build 58)`, `com.aistudio.radarhud.v8k2m`)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase9Step96VerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var settingsStore: SettingsStore
    private lateinit var themeRepository: CockpitThemeRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settingsStore = SettingsStore(context)
        themeRepository = CockpitThemeRepository(context, settingsStore)
        ThemePackImporter.themesRootDir(context).deleteRecursively()
        RadarAppState.updateDriverMode(DriverMode.ENTHUSIAST)
        RadarAppState.updateBanditModeEnabled(false)
        RadarAppState.updateCockpitThemeState(CockpitThemeState())
    }

    @After
    fun tearDown() {
        ThemePackImporter.themesRootDir(context).deleteRecursively()
        RadarAppState.updateBanditModeEnabled(false)
        RadarAppState.updateCockpitThemeState(CockpitThemeState())
    }

    @Test
    fun `theme id validator enforces 5-char username dot theme format and blocks reserved ids`() {
        assertTrue(CockpitThemeSpec.isValidCustomThemeId("pilot1.gulf_917"))
        assertTrue(CockpitThemeSpec.isValidCustomThemeId("a1234.x_y9z"))
        assertTrue(CockpitThemeSpec.isValidCustomThemeId("driver_99.night-run"))

        assertFalse(CockpitThemeSpec.isValidCustomThemeId("usr.theme_one"))       // username < 5
        assertFalse(CockpitThemeSpec.isValidCustomThemeId("driver.thme"))         // theme < 5
        assertFalse(CockpitThemeSpec.isValidCustomThemeId("Driver1.GulfTheme"))   // uppercase disallowed
        assertFalse(CockpitThemeSpec.isValidCustomThemeId("_driver.gulf917"))     // leading underscore disallowed
        assertFalse(CockpitThemeSpec.isValidCustomThemeId("driver1.gulf.917"))    // multiple dots
        assertFalse(CockpitThemeSpec.isValidCustomThemeId(" pilot1.gulf_917 "))   // whitespace

        listOf(
            "default",
            "standard",
            "pit_wall",
            "motorsport",
            "bandit",
            "channel_19",
            "system",
            "builtin",
            "system.custom_one",
            "builtin.pit_wall_2"
        ).forEach { reserved ->
            assertTrue("Expected reserved ID '$reserved' to be blocked", CockpitThemeSpec.isReservedThemeId(reserved))
            assertFalse("Expected reserved ID '$reserved' to fail valid custom check", CockpitThemeSpec.isValidCustomThemeId(reserved))
        }
    }

    @Test
    fun `zip importer rejects standalone json, traversal, unix symlinks, and payloads above 5 MB`() {
        val rawJson = """{"schemaVersion":1,"id":"pilot1.gulf_917","name":"Gulf"}""".toByteArray()
        val jsonFail = ThemePackImporter.importFromBytes(
            context = context,
            archiveBytes = rawJson,
            displayName = "gulf.json",
            existingCustomThemeIds = emptySet()
        )
        assertTrue(jsonFail is ThemeImportResult.Failure)

        val traversalZip = buildZipBytes(
            mapOf(
                "theme.json" to minimalManifestJson("pilot1.gulf_917", "Gulf Racing"),
                "../evil.txt" to "pwn".toByteArray()
            )
        )
        val traversalFail = ThemePackImporter.importFromBytes(
            context = context,
            archiveBytes = traversalZip,
            displayName = "traversal.zip",
            existingCustomThemeIds = emptySet()
        )
        assertTrue(traversalFail is ThemeImportResult.Failure)

        val symlinkZip = buildZipWithSingleUnixSymlink(entryName = "assets/car.png")
        val symlinkFail = ThemePackImporter.importFromBytes(
            context = context,
            archiveBytes = symlinkZip,
            displayName = "symlink.zip",
            existingCustomThemeIds = emptySet()
        )
        assertTrue(symlinkFail is ThemeImportResult.Failure)
        assertTrue(
            (symlinkFail as ThemeImportResult.Failure).reason.contains("symbolic link", ignoreCase = true)
        )

        val oversizedPayload = ByteArray(5 * 1024 * 1024 + 4096) { 0x41 }
        val oversizedZip = buildZipBytes(
            mapOf(
                "theme.json" to minimalManifestJson("pilot1.gulf_917", "Big Pack"),
                "assets/base.png" to oversizedPayload
            )
        )
        val sizeFail = ThemePackImporter.importFromBytes(
            context = context,
            archiveBytes = oversizedZip,
            displayName = "oversized.zip",
            existingCustomThemeIds = emptySet()
        )
        assertTrue(sizeFail is ThemeImportResult.Failure)
    }

    @Test
    fun `zip importer enforces 10-slot cap, permits in-place overwrite at 10-of-10, and sorts A-Z below built-ins`() = runBlocking {
        val pngBytes = createTestPngBytes(width = 180, height = 320, fillLeft = 40, fillTop = 60, fillRight = 140, fillBottom = 260, color = Color.CYAN)
        val installedNames = listOf(
            "Zulu Pack", "Alpha Pack", "Hotel Pack", "Bravo Pack", "Lima Pack",
            "Charlie Pack", "Sierra Pack", "Delta Pack", "Oscar Pack", "Echo Pack"
        )
        installedNames.forEachIndexed { idx, name ->
            val id = "user_${1000 + idx}.theme_${1000 + idx}"
            val zip = buildZipBytes(
                mapOf(
                    "theme.json" to minimalManifestJson(id = id, name = name, swatches = listOf("Cyan" to "#00E5FF", "Gold" to "#F59E0B")),
                    "assets/car.png" to pngBytes
                )
            )
            val result = themeRepository.importThemeZipBytes(zip, "$name.zip")
            assertTrue("Expected install #$idx to succeed: $result", result is ThemeImportResult.Success)
        }

        // Preserve swatch index 1 on an existing theme before hitting 10/10
        val overwriteId = "user_1001.theme_1001"
        themeRepository.selectThemeSwatch(overwriteId, 1)

        // 11th distinct theme must be rejected at 10/10
        val eleventhZip = buildZipBytes(
            mapOf(
                "theme.json" to minimalManifestJson(id = "user_9999.theme_9999", name = "Xray Pack"),
                "assets/car.png" to pngBytes
            )
        )
        val capFail = themeRepository.importThemeZipBytes(eleventhZip, "eleventh.zip")
        assertTrue(capFail is ThemeImportResult.Failure)
        assertTrue((capFail as ThemeImportResult.Failure).reason.contains("10/10"))

        // Re-importing existing ID at 10/10 must succeed in-place and preserve swatch index
        val overwriteZip = buildZipBytes(
            mapOf(
                "theme.json" to minimalManifestJson(
                    id = overwriteId,
                    name = "Alpha Pack Updated",
                    swatches = listOf("Cyan" to "#00E5FF", "Gold" to "#F59E0B")
                ),
                "assets/car.png" to pngBytes
            )
        )
        val overwriteResult = themeRepository.importThemeZipBytes(overwriteZip, "overwrite.zip")
        assertTrue(overwriteResult is ThemeImportResult.Success)
        assertTrue((overwriteResult as ThemeImportResult.Success).replacedExisting)

        val state = settingsStore.getCockpitThemeState()
        assertEquals(10, state.customSlotCount)
        assertEquals(1, state.selectedSwatchIndexFor(overwriteId))

        val catalogIds = state.catalogThemes.map { it.id }
        assertEquals(CockpitThemeSpec.DEFAULT_THEME_ID, catalogIds[0])
        assertEquals(CockpitThemeSpec.PIT_WALL_THEME_ID, catalogIds[1])

        val customNames = state.customThemes.map { it.name }
        assertEquals(customNames.sortedBy { it.lowercase() }, customNames)
        assertTrue(customNames.contains("Alpha Pack Updated"))
    }

    @Test
    fun `asset normalizer produces centered 256x256 pngs, handles locked artwork vs per-swatch assets, and trims audio cues`() = runBlocking {
        val wideImg = createTestPngBytes(width = 320, height = 180, fillLeft = 20, fillTop = 50, fillRight = 280, fillBottom = 130, color = Color.BLUE)
        val altSwatchImg = createTestPngBytes(width = 200, height = 400, fillLeft = 40, fillTop = 20, fillRight = 160, fillBottom = 360, color = Color.RED)
        val shortPreWav = createToneWavBytes(durationMs = 240, sampleRateHz = 16_000)
        val longPreWav = createToneWavBytes(durationMs = 820, sampleRateHz = 16_000)
        val longPostWav = createToneWavBytes(durationMs = 1450, sampleRateHz = 16_000)

        // 1) Locked artwork theme (no colorSwatches) + over-duration preCue & postCue
        val lockedId = "pilot1.locked_livery"
        val lockedZip = buildZipBytes(
            mapOf(
                "theme.json" to minimalManifestJson(
                    id = lockedId,
                    name = "Locked Livery",
                    swatches = emptyList(),
                    preCueFile = "assets/pre_long.wav",
                    postCueFile = "assets/post_long.wav"
                ),
                "assets/car.png" to wideImg,
                "assets/pre_long.wav" to longPreWav,
                "assets/post_long.wav" to longPostWav
            )
        )
        val lockedRes = themeRepository.importThemeZipBytes(lockedZip, "locked.zip")
        assertTrue(lockedRes is ThemeImportResult.Success)
        val lockedSuccess = lockedRes as ThemeImportResult.Success
        assertTrue(lockedSuccess.theme.vehicle.isLockedArtwork)
        assertEquals(2, lockedSuccess.warnings.size)
        assertTrue(lockedSuccess.warnings.any { it.contains("500 ms") && it.contains("35 ms") })
        assertTrue(lockedSuccess.warnings.any { it.contains("1000 ms") && it.contains("35 ms") })

        val normalizedPng = themeRepository.resolveThemeAssetFile(lockedId, "assets/car.png")
        assertNotNull(normalizedPng)
        val decoded = BitmapFactory.decodeFile(normalizedPng!!.absolutePath)
        assertNotNull(decoded)
        assertEquals(ThemeAssetNormalizer.NORMALIZED_SIZE_PX, decoded.width)
        assertEquals(ThemeAssetNormalizer.NORMALIZED_SIZE_PX, decoded.height)
        decoded.recycle()

        // Verify trimmed preCue <= 500 ms and postCue <= 1000 ms with 35 ms linear fade-out to ~0 at end
        val preOutFile = themeRepository.resolveThemeAssetFile(lockedId, "assets/pre_long.wav")!!
        val postOutFile = themeRepository.resolveThemeAssetFile(lockedId, "assets/post_long.wav")!!
        assertTrue(readWavDurationMs(preOutFile.readBytes()) <= 500L)
        assertTrue(readWavDurationMs(postOutFile.readBytes()) <= 1000L)
        assertEquals(0, abs(readLastPcm16Sample(preOutFile.readBytes())))

        // 2) Unlocked swatch theme + valid short preCue (< 500 ms) + > 128 KB fallback test
        val swatchId = "pilot2.swatch_pack"
        val swatchZip = buildZipBytes(
            mapOf(
                "theme.json" to minimalManifestJson(
                    id = swatchId,
                    name = "Swatch Pack",
                    swatches = listOf("Blue" to "#2563EB", "Red" to "#DC2626"),
                    swatchAssets = listOf("assets/car_blue.png", "assets/car_red.png"),
                    preCueFile = "assets/pre_short.wav"
                ),
                "assets/car.png" to wideImg,
                "assets/car_blue.png" to wideImg,
                "assets/car_red.png" to altSwatchImg,
                "assets/pre_short.wav" to shortPreWav
            )
        )
        val swatchRes = themeRepository.importThemeZipBytes(swatchZip, "swatch.zip")
        assertTrue(swatchRes is ThemeImportResult.Success)
        val swatchTheme = (swatchRes as ThemeImportResult.Success).theme
        assertFalse(swatchTheme.vehicle.isLockedArtwork)
        assertEquals("assets/car_blue.png", swatchTheme.vehicle.resolveAssetForSwatch(0))
        assertEquals("assets/car_red.png", swatchTheme.vehicle.resolveAssetForSwatch(1))
        assertTrue(swatchRes.warnings.isEmpty())

        // Verify > 128 KB pre-cue falls back to preset cleanly
        val oversizedPreCue = ByteArray(ThemeAudioTrimmer.PRE_CUE_MAX_BYTES + 512)
        val trimFallback = ThemeAudioTrimmer.processCueAudio(
            slot = ThemeAudioTrimmer.CueSlot.PRE_CUE,
            relativePath = "assets/too_big.wav",
            rawBytes = oversizedPreCue,
            themeRootDir = ThemePackImporter.themeDirectory(context, swatchId),
            scratchDir = File(context.cacheDir, "audio_scratch_test")
        )
        assertTrue(trimFallback is ThemeAudioTrimmer.AudioProcessResult.FallbackToPreset)
    }

    @Test
    fun `themes remain strictly ephemeral, obey Bandit and Enthusiast precedence, and preserve day safety palette`() {
        val savedGarageProfile = VehicleProfile(
            id = "garage_mach_e",
            displayName = "Interceptor",
            avatarModel = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.CUSTOM,
            customBodyColorHex = "#2563EB",
            paintFinish = PaintFinish.METALLIC,
            headlightTemp = HeadlightTemp.WARM_HALOGEN,
            mapIconScale = 2.5f
        )
        RadarAppState.updateVehicleProfiles(mapOf(savedGarageProfile.id to savedGarageProfile))
        RadarAppState.applyActiveVehicleProfile(savedGarageProfile)

        val customTheme = CockpitThemeSpec.PIT_WALL.copy(
            id = "pilot1.track_day",
            name = "Track Day",
            isBuiltIn = false,
            ui = CockpitThemeSpec.PIT_WALL.ui.copy(
                backgroundColor = "#0A0A12",
                cardSurfaceColor = "#141428",
                headerAccentColor = "#FACC15"
            )
        )
        val themeState = CockpitThemeState(
            activeThemeId = customTheme.id,
            customThemes = listOf(customTheme)
        )
        RadarAppState.updateCockpitThemeState(themeState)

        // Garage VehicleProfile untouched by custom theme activation
        val profileAfterTheme = RadarAppState.vehicleProfiles.value[savedGarageProfile.id]!!
        assertEquals(savedGarageProfile, profileAfterTheme)

        // Precedence: ENTHUSIAST and STANDARD resolve imported .zip themes; Pit Wall falls back to DEFAULT in STANDARD; BANDIT overrides all
        val enthusiastResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.ENTHUSIAST,
            banditModeEnabled = false,
            themeState = themeState
        )
        assertEquals("pilot1.track_day", enthusiastResolved.spec.id)
        assertTrue(enthusiastResolved.isCustomOrNonDefaultActive)

        val standardResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.STANDARD,
            banditModeEnabled = false,
            themeState = themeState
        )
        assertEquals("pilot1.track_day", standardResolved.spec.id)
        assertTrue(standardResolved.isCustomOrNonDefaultActive)

        val pitWallStandardResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.STANDARD,
            banditModeEnabled = false,
            themeState = CockpitThemeState(activeThemeId = CockpitThemeSpec.PIT_WALL_THEME_ID)
        )
        assertEquals(CockpitThemeSpec.DEFAULT_THEME_ID, pitWallStandardResolved.spec.id)
        assertFalse(pitWallStandardResolved.isCustomOrNonDefaultActive)

        val banditResolved = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.ENTHUSIAST,
            banditModeEnabled = true,
            themeState = themeState
        )
        assertTrue(banditResolved.isBanditOverride)

        // Compose palette verification: Night keeps protected tactical colors; Day enforces glare-safe light canvas
        RadarAppState.updateDriverMode(DriverMode.ENTHUSIAST)
        RadarAppState.updateBanditModeEnabled(false)
        var capturedNight: RadarColorPalette? = null
        var capturedDay: RadarColorPalette? = null
        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT, banditModeEnabled = false) {
                capturedNight = RadarTheme.colors
            }
            RadarHudTheme(appThemeMode = AppThemeMode.DAY, banditModeEnabled = false) {
                capturedDay = RadarTheme.colors
            }
        }
        composeRule.waitForIdle()

        assertNotNull(capturedNight)
        assertTrue(capturedNight!!.isDark)
        assertEquals(NightRadarColors.dangerBg, capturedNight!!.dangerBg)
        assertEquals(NightRadarColors.warningBg, capturedNight!!.warningBg)
        assertEquals(NightRadarColors.successBg, capturedNight!!.successBg)

        assertNotNull(capturedDay)
        assertFalse(capturedDay!!.isDark)
        assertEquals(DayRadarColors.canvas, capturedDay!!.canvas)
        assertEquals(DayRadarColors.card, capturedDay!!.card)
        assertEquals(DayRadarColors.dangerBg, capturedDay!!.dangerBg)
    }

    @Test
    fun `GarageBackupCodec round-trips Garage 2_0 fields and collision guard blocks sunroof under cargo box`() {
        val customCar = VehicleProfile(
            id = "car_99",
            displayName = "Touring Wagon",
            avatarModel = VehicleAvatarModel.STATION_WAGON,
            paintColor = VehiclePaintColor.CUSTOM,
            customBodyColorHex = "#FF3B30",
            stripeStyle = VehicleStripeStyle.CUSTOM,
            customStripeColorHex = "#FDE047",
            paintFinish = PaintFinish.METALLIC,
            genericRoofStyle = GenericRoofStyle.SUNROOF,
            sunroofPanelType = SunroofPanelType.GLASS,
            roofCargoBoxStyle = RoofCargoBoxStyle.BODY_COLOR,
            convertibleRoofMode = ConvertibleRoofMode.TOP_DOWN,
            headlightTemp = HeadlightTemp.FRENCH_YELLOW,
            reactiveBrakeLightsEnabled = true,
            reactiveAlertHaloMode = ReactiveAlertHaloMode.ALERT_PULSE,
            reactiveSlipstreamEnabled = true,
            reactiveSlipstreamMinMph = 80,
            mapIconScale = 2.5f,
            hazardIconScale = 2.0f,
            hasCustomName = true,
            isRentalGuest = false,
            sortOrder = 0
        )

        // Collision guard: cargo box blocks sunroof open even in clear weather or TOP_DOWN preview
        val appearance = customCar.toAvatarAppearance()
        assertTrue(appearance.isSunroofWeatherActive)
        assertTrue(appearance.isRoofCargoBoxBlockingSunroof)
        assertFalse(appearance.isRoofEffectivelyOpen(true))
        assertFalse(
            appearance.isConvertibleTopDown(
                AmbientWeatherSnapshot(temperatureF = 78.0, isPrecipitating = false)
            )
        )

        // Brake hysteresis gate: engage <= -0.15G only when > 3 mph, release >= -0.08G
        BrakeLightHysteresisGate.reset()
        assertFalse(BrakeLightHysteresisGate.resolveLiveBraking(longitudinalG = -0.35f, speedMph = 1.5))
        assertTrue(BrakeLightHysteresisGate.resolveLiveBraking(longitudinalG = -0.16f, speedMph = 25.0))
        assertTrue(BrakeLightHysteresisGate.resolveLiveBraking(longitudinalG = -0.11f, speedMph = 25.0)) // stays latched inside hysteresis band
        assertFalse(BrakeLightHysteresisGate.resolveLiveBraking(longitudinalG = -0.05f, speedMph = 25.0))

        // Export & re-import round trip via GarageBackupCodec
        val (json, count) = GarageBackupCodec.exportToJson(
            profiles = mapOf(customCar.id to customCar),
            activeVehicleId = customCar.id,
            exportedAtMs = 1_760_000_000_000L
        )
        assertEquals(1, count)

        val importResult = GarageBackupCodec.importAndMergeFromJson(
            rawJson = json,
            existingProfiles = emptyMap()
        )
        assertTrue("Expected Success, got $importResult", importResult is GarageBackupCodec.ImportResult.Success)
        val restored = (importResult as GarageBackupCodec.ImportResult.Success).mergedProfiles[customCar.id]!!
        assertEquals("#FF3B30", restored.normalizedCustomBodyColorHex)
        assertEquals("#FDE047", restored.normalizedCustomStripeColorHex)
        assertEquals(PaintFinish.METALLIC, restored.paintFinish)
        assertEquals(HeadlightTemp.FRENCH_YELLOW, restored.headlightTemp)
        assertEquals(GenericRoofStyle.SUNROOF, restored.genericRoofStyle)
        assertEquals(RoofCargoBoxStyle.BODY_COLOR, restored.roofCargoBoxStyle)
        assertEquals(ReactiveAlertHaloMode.ALERT_PULSE, restored.reactiveAlertHaloMode)
        assertEquals(
            ReactiveAlertHaloMode.ALERT_PULSE,
            ReactiveAlertHaloMode.fromStorageName("NIGHT_GLOW_AND_ALERT")
        )
        assertTrue(restored.reactiveSlipstreamEnabled)
        assertEquals(80, restored.reactiveSlipstreamMinMph)
        assertEquals(2.5f, restored.mapIconScale, 0.01f)
    }

    @Test
    fun `release build config and diagnostics snapshot expose valid version and preserved package id`() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertTrue(BuildConfig.VERSION_CODE >= 58)
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())

        val expectedVersionLabel = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})"
        val snapshot = buildDiagnosticsSystemSnapshot(context)
        val report = snapshot.formatFullSystemSnapshotReport()
        assertTrue(report.contains("Build / Version: $expectedVersionLabel"))
        assertTrue(report.contains("Package: com.aistudio.radarhud.v8k2m"))

        val formattedAbout = context.getString(
            R.string.about_version_format,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        assertEquals(expectedVersionLabel, formattedAbout)
    }

    // -------------------------------------------------------------------------
    // Test Fixture Helpers
    // -------------------------------------------------------------------------

    private fun minimalManifestJson(
        id: String,
        name: String,
        swatches: List<Pair<String, String>> = emptyList(),
        swatchAssets: List<String>? = null,
        preCueFile: String? = null,
        postCueFile: String? = null
    ): ByteArray {
        val swatchArrayJson = swatches.mapIndexed { idx, (sName, hex) ->
            val assetEntry = swatchAssets?.getOrNull(idx)?.let { ""","asset":"$it"""" }.orEmpty()
            """{"name":"$sName","hex":"$hex"$assetEntry}"""
        }.joinToString(",")
        val preJson = preCueFile?.let { ""","preCueFile":"$it"""" }.orEmpty()
        val postJson = postCueFile?.let { ""","postCueFile":"$it"""" }.orEmpty()
        return """
            {
              "schemaVersion": 1,
              "id": "$id",
              "name": "$name",
              "author": "TestAuthor",
              "version": "1.0.0",
              "ui": {
                "backgroundColor": "#0A0C14",
                "cardSurfaceColor": "#141826",
                "borderColor": "#334155",
                "borderWidthDp": 1.5,
                "cornerRadiusDp": 10,
                "headerAccentColor": "#38BDF8",
                "routeColorPreset": "electric_cyan"
              },
              "vehicle": {
                "layers": {
                  "base": "assets/car.png"
                },
                "colorSwatches": [$swatchArrayJson]
              },
              "audio": {
                "preCuePreset": "none",
                "postCuePreset": "none"
                $preJson
                $postJson
              }
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
    }

    private fun createTestPngBytes(
        width: Int,
        height: Int,
        fillLeft: Int,
        fillTop: Int,
        fillRight: Int,
        fillBottom: Int,
        color: Int
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint().apply { this.color = color }
        canvas.drawRect(fillLeft.toFloat(), fillTop.toFloat(), fillRight.toFloat(), fillBottom.toFloat(), paint)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    private fun createToneWavBytes(durationMs: Int, sampleRateHz: Int): ByteArray {
        val sampleCount = (sampleRateHz * durationMs) / 1000
        val samples = ShortArray(sampleCount) { 12_000 }
        return ThemeAudioTrimmer.encodePcm16Wav(samples, sampleRateHz, channelCount = 1)
    }

    private fun readWavDurationMs(wavBytes: ByteArray): Long {
        val bb = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        val sampleRate = bb.getInt(24)
        val channels = bb.getShort(22).toInt() and 0xFFFF
        val dataBytes = bb.getInt(40)
        val frames = dataBytes / (channels * 2)
        return (frames * 1000L) / sampleRate
    }

    private fun readLastPcm16Sample(wavBytes: ByteArray): Int {
        val bb = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        return bb.getShort(wavBytes.size - 2).toInt()
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, data) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    /**
     * Constructs a minimal valid ZIP archive containing one UNIX symbolic link entry
     * (`externalFileAttributes` upper 16 bits = `0xA1FF`, `versionMadeBy` = UNIX `0x031E`).
     */
    private fun buildZipWithSingleUnixSymlink(entryName: String): ByteArray {
        val nameBytes = entryName.toByteArray(Charsets.UTF_8)
        val payload = "/etc/passwd".toByteArray(Charsets.UTF_8)
        val crc = CRC32().apply { update(payload) }.value.toInt()

        val lfh = ByteBuffer.allocate(30 + nameBytes.size + payload.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x04034B50)
            putShort(20)
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(crc)
            putInt(payload.size)
            putInt(payload.size)
            putShort(nameBytes.size.toShort())
            putShort(0)
            put(nameBytes)
            put(payload)
        }.array()

        val cen = ByteBuffer.allocate(46 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x02014B50)
            putShort(0x031E.toShort()) // UNIX host OS (3)
            putShort(20)
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(crc)
            putInt(payload.size)
            putInt(payload.size)
            putShort(nameBytes.size.toShort())
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(0xA1FF0000.toInt()) // S_IFLNK (0xA000) << 16
            putInt(0)
            put(nameBytes)
        }.array()

        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054B50)
            putShort(0)
            putShort(0)
            putShort(1)
            putShort(1)
            putInt(cen.size)
            putInt(lfh.size)
            putShort(0)
        }.array()

        return lfh + cen + eocd
    }
}
