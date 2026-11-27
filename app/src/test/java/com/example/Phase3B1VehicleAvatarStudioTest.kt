package com.example

import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.unit.dp
import com.example.overlays.MachEVehicleDrawable
import com.example.phone.VehicleAvatarGalleryCard
import com.example.service.AmbientWeatherRepository
import com.example.state.AmbientWeatherSnapshot
import com.example.state.ConvertibleInteriorColor
import com.example.state.ConvertibleRoofMode
import com.example.state.ConvertibleSoftTopColor
import com.example.state.FlexRoofFinish
import com.example.state.FlexRoofRails
import com.example.state.LucidRoofArchTrim
import com.example.state.LucidRoofStyle
import com.example.state.ModelPaintCatalog
import com.example.state.MustangBodyStyle
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileJsonCodec
import com.example.state.VehicleStripeStyle
import com.example.ui.theme.RadarHudTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w420dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase3B1VehicleAvatarStudioTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        MachEVehicleDrawable.clearCache()
    }

    // ── 1. Garage & Rental Lineup + Model-Aware Paint Palettes ───────────────────────────

    @Test
    fun primaryVehicleSelectorContainsExactFamilyRentalAndMysteryLineup() {
        val labels = VehicleAvatarModel.primarySelectorEntries.map { it.shortName }
        assertEquals(
            listOf(
                "Mach-E",
                "Mustang",
                "Ford Flex",
                "BMW E93",
                "Lucid Air",
                "Generic Sedan",
                "Generic SUV",
                "Generic Pickup Truck",
                "?"
            ),
            labels
        )
        // Legacy Explorer/Bronco remain deserializable without cluttering the primary selector
        assertEquals(VehicleAvatarModel.EXPLORER, VehicleAvatarModel.fromStorageName("EXPLORER"))
        assertEquals(VehicleAvatarModel.BRONCO, VehicleAvatarModel.fromStorageName("BRONCO"))
        assertFalse(VehicleAvatarModel.EXPLORER in VehicleAvatarModel.primarySelectorEntries)
        assertFalse(VehicleAvatarModel.BRONCO in VehicleAvatarModel.primarySelectorEntries)
    }

    @Test
    fun lucidAirFiltersToEightAuthenticFactoryColorsAndNormalizesExcludedSwatches() {
        val lucidSwatches = ModelPaintCatalog.swatchesFor(VehicleAvatarModel.LUCID_AIR)
        assertEquals(8, lucidSwatches.size)
        assertEquals(
            listOf(
                "Stellar White",
                "Cosmos Silver",
                "Quantum Grey",
                "Infinite Black",
                "Zenith Red",
                "Fathom Blue",
                "Sapphire Blue",
                "Eureka Gold"
            ),
            lucidSwatches.map { it.displayName }
        )
        // Bright orange and green swatches are excluded on Lucid Air
        assertFalse(lucidSwatches.any { it.paintColor == VehiclePaintColor.ERUPTION_GREEN })
        assertFalse(lucidSwatches.any { it.paintColor == VehiclePaintColor.CYBER_ORANGE })

        // Switching to Lucid Air from an excluded color auto-normalizes to a valid Lucid color
        val normalizedFromGreen = ModelPaintCatalog.normalizePaintForModel(
            VehicleAvatarModel.LUCID_AIR,
            VehiclePaintColor.ERUPTION_GREEN
        )
        assertEquals(VehiclePaintColor.OXFORD_WHITE, normalizedFromGreen)
        assertEquals(
            "Stellar White",
            ModelPaintCatalog.resolveSwatch(VehicleAvatarModel.LUCID_AIR, normalizedFromGreen).displayName
        )
    }

    @Test
    fun bmwE93UsesAllTenAuthenticFactoryNamesAndStandardModelsKeepTenColorPalette() {
        val bmwSwatches = ModelPaintCatalog.swatchesFor(VehicleAvatarModel.BMW_E93)
        assertEquals(10, bmwSwatches.size)
        assertEquals(
            listOf(
                "Titanium Silver",
                "Alpine White",
                "Black Sapphire",
                "Crimson Red",
                "Le Mans Blue",
                "Deep Sea Blue",
                "Space Gray",
                "Vermilion Red",
                "Atacama Yellow",
                "Tasman Green"
            ),
            bmwSwatches.map { it.displayName }
        )

        listOf(
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MUSTANG,
            VehicleAvatarModel.FLEX,
            VehicleAvatarModel.GENERIC_SEDAN,
            VehicleAvatarModel.GENERIC_SUV,
            VehicleAvatarModel.GENERIC_PICKUP
        ).forEach { standardModel ->
            val swatches = ModelPaintCatalog.swatchesFor(standardModel)
            assertEquals("Expected 10 swatches for $standardModel", 10, swatches.size)
            assertEquals("Velocity Blue", swatches.first().displayName)
        }
    }

    // ── 2. Model-Specific Racing Stripes (Mach-E & Mustang Only, 6 Colors + None) ────────

    @Test
    fun racingStripesHaveSixColorsPlusNoneAndAreStrictlyRestrictedToMachEAndMustang() {
        assertEquals(
            listOf("None", "Gold", "Blue", "White", "Black", "Red", "Silver"),
            VehicleStripeStyle.entries.map { it.shortLabel }
        )
        assertTrue(VehicleAvatarModel.MACH_E.supportsStripes)
        assertTrue(VehicleAvatarModel.MUSTANG.supportsStripes)

        listOf(
            VehicleAvatarModel.FLEX,
            VehicleAvatarModel.BMW_E93,
            VehicleAvatarModel.LUCID_AIR,
            VehicleAvatarModel.GENERIC_SEDAN,
            VehicleAvatarModel.GENERIC_SUV,
            VehicleAvatarModel.GENERIC_PICKUP,
            VehicleAvatarModel.MYSTERY
        ).forEach { nonStripeModel ->
            assertFalse("$nonStripeModel must not support stripes", nonStripeModel.supportsStripes)
            assertEquals(
                VehicleStripeStyle.NONE,
                VehicleStripeStyle.normalizeForModel(nonStripeModel, VehicleStripeStyle.RED)
            )
            assertEquals(
                VehicleStripeStyle.NONE,
                VehicleStripeStyle.normalizeForModel(nonStripeModel, VehicleStripeStyle.SILVER)
            )
        }
    }

    @Test
    fun racingStripesAreClippedStrictlyToPaintedPanelsNeverAcrossGlassOrSoftTop() {
        val size = 200
        // Mach-E with bright WHITE stripes: hood has white stripe, panoramic glass roof stays dark glass
        val machEStriped = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.MACH_E,
                paintColor = VehiclePaintColor.SHADOW_BLACK,
                stripeStyle = VehicleStripeStyle.WHITE
            )
        )
        val hoodPixel = machEStriped.getPixel((size * 0.45f).toInt(), (size * 0.28f).toInt())
        val roofGlassPixel = machEStriped.getPixel((size * 0.45f).toInt(), (size * 0.56f).toInt())
        assertTrue("Mach-E hood stripe must be bright white", Color.red(hoodPixel) > 200)
        assertTrue("Mach-E panoramic glass roof must stay dark glass", Color.red(roofGlassPixel) < 80)

        // Mustang Convertible with bright WHITE stripes and BLACK soft top: hood has stripe, soft top stays dark
        val mustangConvStriped = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.MUSTANG,
                paintColor = VehiclePaintColor.VELOCITY_BLUE,
                stripeStyle = VehicleStripeStyle.WHITE,
                mustangBodyStyle = MustangBodyStyle.CONVERTIBLE,
                convertibleSoftTopColor = ConvertibleSoftTopColor.BLACK,
                convertibleRoofMode = ConvertibleRoofMode.TOP_UP
            ),
            convertibleTopDown = false
        )
        val convHoodPixel = mustangConvStriped.getPixel((size * 0.45f).toInt(), (size * 0.25f).toInt())
        val convSoftTopPixel = mustangConvStriped.getPixel((size * 0.45f).toInt(), (size * 0.60f).toInt())
        assertTrue("Mustang Convertible hood stripe must be bright white", Color.red(convHoodPixel) > 200)
        assertTrue("Mustang Convertible soft top must NOT have stripes", Color.red(convSoftTopPixel) < 80)
    }

    // ── 3. Day/Night Headlights + Model-Specific Roofs, Trim & Convertibles ──────────────

    @Test
    fun dayModeTurnsOffFrontHeadlightBeamsWhileKeepingRearTaillightsIlluminatedForAllStandardVehicles() {
        val size = 200
        val standardModels = listOf(
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MUSTANG,
            VehicleAvatarModel.FLEX,
            VehicleAvatarModel.BMW_E93,
            VehicleAvatarModel.LUCID_AIR,
            VehicleAvatarModel.GENERIC_SEDAN,
            VehicleAvatarModel.GENERIC_SUV,
            VehicleAvatarModel.GENERIC_PICKUP
        )
        standardModels.forEach { model ->
            val dayBmp = MachEVehicleDrawable.createBitmap(
                sizePx = size,
                headlightsOn = false,
                appearance = VehicleAvatarAppearance(model = model, paintColor = VehiclePaintColor.SHADOW_BLACK)
            )
            val nightBmp = MachEVehicleDrawable.createBitmap(
                sizePx = size,
                headlightsOn = true,
                appearance = VehicleAvatarAppearance(model = model, paintColor = VehiclePaintColor.SHADOW_BLACK)
            )
            // Forward beam cone pixel strictly ahead of the front bumper (y = 0.08 * size)
            val beamX = (size * 0.30f).toInt()
            val beamY = (size * 0.08f).toInt()
            val dayBeamAlpha = Color.alpha(dayBmp.getPixel(beamX, beamY))
            val nightBeamAlpha = Color.alpha(nightBmp.getPixel(beamX, beamY))
            assertEquals("Daytime DRL must have ZERO front beam alpha for $model", 0, dayBeamAlpha)
            assertTrue("Night mode must illuminate front beam cones for $model", nightBeamAlpha > 40)

            // Scan rear taillight band (y = 0.87..0.93) for illuminated crimson taillight pixels in Daytime DRL
            var foundDayCrimson = false
            for (y in (size * 0.87f).toInt()..(size * 0.93f).toInt()) {
                for (x in (size * 0.25f).toInt()..(size * 0.75f).toInt()) {
                    val p = dayBmp.getPixel(x, y)
                    if (Color.alpha(p) > 150 && Color.red(p) > 200 && Color.red(p) - Color.blue(p) > 80) {
                        foundDayCrimson = true
                        break
                    }
                }
                if (foundDayCrimson) break
            }
            assertTrue("Daytime DRL must keep crimson taillights illuminated for $model", foundDayCrimson)
        }
    }

    @Test
    fun lucidAirFlexMustangAndBmwE93RenderDistinctRoofTrimAndConvertibleStates() {
        val size = 200

        // Lucid Air: Glass Canopy vs Solid Metal + Platinum Chrome vs Stealth Dark arch trim
        val lucidGlassChrome = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.LUCID_AIR,
                paintColor = VehiclePaintColor.OXFORD_WHITE,
                lucidRoofStyle = LucidRoofStyle.GLASS_CANOPY,
                lucidRoofArchTrim = LucidRoofArchTrim.PLATINUM_CHROME
            )
        )
        val lucidSolidStealth = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.LUCID_AIR,
                paintColor = VehiclePaintColor.OXFORD_WHITE,
                lucidRoofStyle = LucidRoofStyle.SOLID_METAL,
                lucidRoofArchTrim = LucidRoofArchTrim.STEALTH_DARK
            )
        )
        val roofCenterGlass = lucidGlassChrome.getPixel(size / 2, (size * 0.60f).toInt())
        val roofCenterSolid = lucidSolidStealth.getPixel(size / 2, (size * 0.60f).toInt())
        assertTrue("Lucid Glass Canopy center must be dark tinted glass", Color.red(roofCenterGlass) < 80)
        assertTrue("Lucid Solid Metal center in Stellar White must be bright white", Color.red(roofCenterSolid) > 200)

        // Ford Flex: Body-Color Vista Roof vs Gloss Black cap & Roof Rails default NONE vs SILVER
        val flexDefault = VehicleAvatarAppearance(
            model = VehicleAvatarModel.FLEX,
            paintColor = VehiclePaintColor.OXFORD_WHITE
        )
        assertEquals(FlexRoofFinish.BODY_COLOR_VISTA, flexDefault.flexRoofFinish)
        assertEquals(FlexRoofRails.NONE, flexDefault.flexRoofRails)
        val flexVistaBmp = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = false, appearance = flexDefault)
        val flexGlossBlackBmp = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = flexDefault.copy(flexRoofFinish = FlexRoofFinish.GLOSS_BLACK, flexRoofRails = FlexRoofRails.SILVER)
        )
        // Center bridge between dual middle Vista Roof skylights is body-color white on Vista, black on Gloss Black
        val flexBridgeVista = flexVistaBmp.getPixel(size / 2, (size * 0.64f).toInt())
        val flexBridgeBlack = flexGlossBlackBmp.getPixel(size / 2, (size * 0.64f).toInt())
        assertTrue("Flex Body-Color Vista Roof bridge should be white body color", Color.red(flexBridgeVista) > 180)
        assertTrue("Flex Gloss Black roof cap should be dark gloss black", Color.red(flexBridgeBlack) < 70)

        // BMW E93 closed hardtop ALWAYS matches selected exterior body paint color
        val e93RedUp = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.BMW_E93,
                paintColor = VehiclePaintColor.RAPID_RED,
                convertibleInteriorColor = ConvertibleInteriorColor.CORAL_CARMINE_RED,
                convertibleRoofMode = ConvertibleRoofMode.TOP_UP
            ),
            convertibleTopDown = false
        )
        val e93WhiteUp = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.BMW_E93,
                paintColor = VehiclePaintColor.OXFORD_WHITE,
                convertibleInteriorColor = ConvertibleInteriorColor.CORAL_CARMINE_RED,
                convertibleRoofMode = ConvertibleRoofMode.TOP_UP
            ),
            convertibleTopDown = false
        )
        val e93RedRoof = e93RedUp.getPixel(size / 2, (size * 0.55f).toInt())
        val e93WhiteRoof = e93WhiteUp.getPixel(size / 2, (size * 0.55f).toInt())
        assertTrue("Red BMW E93 hardtop must match red exterior paint", Color.red(e93RedRoof) > Color.blue(e93RedRoof) + 80)
        assertTrue("White BMW E93 hardtop must match white exterior paint", Color.red(e93WhiteRoof) > 200 && Color.blue(e93WhiteRoof) > 200)

        // BMW E93 Top Down renders Coral / Carmine Red leather seat pixels
        val e93WhiteTopDown = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.BMW_E93,
                paintColor = VehiclePaintColor.OXFORD_WHITE,
                convertibleInteriorColor = ConvertibleInteriorColor.CORAL_CARMINE_RED,
                convertibleRoofMode = ConvertibleRoofMode.TOP_DOWN
            ),
            convertibleTopDown = true
        )
        val seatPixel = e93WhiteTopDown.getPixel((size * 0.415f).toInt(), (size * 0.61f).toInt())
        assertTrue(
            "Retracted BMW E93 must render Coral / Carmine Red interior seat",
            Color.red(seatPixel) > 150 && Color.red(seatPixel) > Color.blue(seatPixel) + 70
        )
        assertNotEquals(e93WhiteRoof, seatPixel)
    }

    // ── 4. Weather-Triggered Convertible Automation & Open-Meteo Parsing ────────────────

    @Test
    fun convertibleWeatherAutomationEnforcesStrictThresholdAndDryCondition() {
        val e93Auto = VehicleAvatarAppearance(
            model = VehicleAvatarModel.BMW_E93,
            convertibleRoofMode = ConvertibleRoofMode.AUTO_WEATHER,
            convertibleMinTempF = 56
        )
        assertEquals(ConvertibleInteriorColor.CORAL_CARMINE_RED, ConvertibleInteriorColor.defaultForModel(VehicleAvatarModel.BMW_E93))
        assertEquals(ConvertibleInteriorColor.BLACK, ConvertibleInteriorColor.defaultForModel(VehicleAvatarModel.MUSTANG))

        // Null weather -> Top Up
        assertFalse(e93Auto.isConvertibleTopDown(null))
        // Exactly 56.0°F (NOT strictly above 56°F) -> Top Up
        assertFalse(e93Auto.isConvertibleTopDown(AmbientWeatherSnapshot(temperatureF = 56.0, isPrecipitating = false)))
        // 56.1°F and dry -> Top Down!
        assertTrue(e93Auto.isConvertibleTopDown(AmbientWeatherSnapshot(temperatureF = 56.1, isPrecipitating = false)))
        // 75.0°F but actively raining -> Top Up!
        assertFalse(e93Auto.isConvertibleTopDown(AmbientWeatherSnapshot(temperatureF = 75.0, isPrecipitating = true)))

        // Manual overrides ignore weather
        assertTrue(
            e93Auto.copy(convertibleRoofMode = ConvertibleRoofMode.TOP_DOWN)
                .isConvertibleTopDown(AmbientWeatherSnapshot(temperatureF = 40.0, isPrecipitating = true))
        )
        assertFalse(
            e93Auto.copy(convertibleRoofMode = ConvertibleRoofMode.TOP_UP)
                .isConvertibleTopDown(AmbientWeatherSnapshot(temperatureF = 78.0, isPrecipitating = false))
        )

        // Mustang Fastback is NOT convertible even in warm weather
        val mustangFastback = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MUSTANG,
            mustangBodyStyle = MustangBodyStyle.FASTBACK,
            convertibleRoofMode = ConvertibleRoofMode.TOP_DOWN
        )
        assertFalse(mustangFastback.isConvertibleActive)
        assertFalse(mustangFastback.isConvertibleTopDown(AmbientWeatherSnapshot(80.0, false)))

        // Open-Meteo JSON parsing for dry vs. rainy weather
        val dryJson = """{"current":{"temperature_2m":68.4,"precipitation":0.0,"rain":0.0,"showers":0.0,"snowfall":0.0,"weather_code":1}}"""
        val drySnap = AmbientWeatherRepository.parseOpenMeteoJson(dryJson, 42.3, -83.1, 1000L)
        assertNotNull(drySnap)
        assertEquals(68.4, drySnap!!.temperatureF, 0.01)
        assertFalse(drySnap.isPrecipitating)

        val rainJson = """{"current":{"temperature_2m":72.0,"precipitation":0.4,"rain":0.4,"showers":0.0,"snowfall":0.0,"weather_code":61}}"""
        val rainSnap = AmbientWeatherRepository.parseOpenMeteoJson(rainJson, 42.3, -83.1, 2000L)
        assertNotNull(rainSnap)
        assertTrue(rainSnap!!.isPrecipitating)
    }

    // ── 5. Binding to Phase 3A Per-Vehicle Profile Map ──────────────────────────────────

    @Test
    fun phase3B1CustomizationsPersistPerVehicleProfileWithoutDetectorStateAndSyncToLiveAppState() {
        val lucidProfile = VehicleProfile(
            id = "bt:AA:BB:CC:DD:EE:01",
            displayName = "Lucid Air Touring",
            avatarModel = VehicleAvatarModel.LUCID_AIR,
            paintColor = VehiclePaintColor.GRABBER_YELLOW, // Eureka Gold
            lucidRoofStyle = LucidRoofStyle.SOLID_METAL,
            lucidRoofArchTrim = LucidRoofArchTrim.STEALTH_DARK
        )
        val e93Profile = VehicleProfile(
            id = "bt:AA:BB:CC:DD:EE:02",
            displayName = "BMW 335i E93",
            avatarModel = VehicleAvatarModel.BMW_E93,
            paintColor = VehiclePaintColor.VELOCITY_BLUE, // Deep Sea Blue
            convertibleInteriorColor = ConvertibleInteriorColor.CORAL_CARMINE_RED,
            convertibleRoofMode = ConvertibleRoofMode.AUTO_WEATHER,
            convertibleMinTempF = 62
        )
        val mustangProfile = VehicleProfile(
            id = "bt:AA:BB:CC:DD:EE:03",
            displayName = "Mustang GT Conv",
            avatarModel = VehicleAvatarModel.MUSTANG,
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            stripeStyle = VehicleStripeStyle.RED,
            mustangBodyStyle = MustangBodyStyle.CONVERTIBLE,
            convertibleSoftTopColor = ConvertibleSoftTopColor.BURGUNDY_RED,
            convertibleInteriorColor = ConvertibleInteriorColor.TAN_CREAM,
            convertibleRoofMode = ConvertibleRoofMode.TOP_DOWN,
            convertibleMinTempF = 58
        )
        val flexProfile = VehicleProfile.presetFordFlex().copy(
            flexRoofFinish = FlexRoofFinish.GLOSS_BLACK,
            flexRoofRails = FlexRoofRails.BLACK
        )

        val encoded = VehicleProfileJsonCodec.encode(
            linkedMapOf(
                lucidProfile.id to lucidProfile,
                e93Profile.id to e93Profile,
                mustangProfile.id to mustangProfile,
                flexProfile.id to flexProfile
            )
        )
        // Strict Phase 3A purity: zero radar detector fields serialized in vehicle profiles
        assertFalse(encoded.contains("uniden", ignoreCase = true))
        assertFalse(encoded.contains("detector", ignoreCase = true))

        val decoded = VehicleProfileJsonCodec.decode(encoded)
        assertEquals(LucidRoofStyle.SOLID_METAL, decoded[lucidProfile.id]?.lucidRoofStyle)
        assertEquals(LucidRoofArchTrim.STEALTH_DARK, decoded[lucidProfile.id]?.lucidRoofArchTrim)
        assertEquals(ConvertibleInteriorColor.CORAL_CARMINE_RED, decoded[e93Profile.id]?.convertibleInteriorColor)
        assertEquals(62, decoded[e93Profile.id]?.convertibleMinTempF)
        assertEquals(MustangBodyStyle.CONVERTIBLE, decoded[mustangProfile.id]?.mustangBodyStyle)
        assertEquals(ConvertibleSoftTopColor.BURGUNDY_RED, decoded[mustangProfile.id]?.convertibleSoftTopColor)
        assertEquals(VehicleStripeStyle.RED, decoded[mustangProfile.id]?.effectiveStripeStyle)
        assertEquals(FlexRoofFinish.GLOSS_BLACK, decoded[flexProfile.id]?.flexRoofFinish)
        assertEquals(FlexRoofRails.BLACK, decoded[flexProfile.id]?.flexRoofRails)

        // Switching active vehicle profile immediately updates RadarAppState.settings for live map markers
        RadarAppState.applyActiveVehicleProfile(decoded[e93Profile.id]!!)
        assertEquals(VehicleAvatarModel.BMW_E93, RadarAppState.settings.value.vehicleAvatarModel)
        assertEquals(ConvertibleInteriorColor.CORAL_CARMINE_RED, RadarAppState.settings.value.convertibleInteriorColor)
        assertEquals(62, RadarAppState.settings.value.convertibleMinTempF)

        RadarAppState.applyActiveVehicleProfile(decoded[lucidProfile.id]!!)
        assertEquals(VehicleAvatarModel.LUCID_AIR, RadarAppState.settings.value.vehicleAvatarModel)
        assertEquals(LucidRoofStyle.SOLID_METAL, RadarAppState.settings.value.lucidRoofStyle)
        assertEquals(LucidRoofArchTrim.STEALTH_DARK, RadarAppState.settings.value.lucidRoofArchTrim)
    }

    @Test
    fun galleryCardEnforcesModelFilteredSwatchesRoofsConvertibleControlsAndStripesVisibility() {
        var activeProfile by mutableStateOf(VehicleProfile.presetMachE())
        val savedProfiles = mutableListOf<VehicleProfile>()

        composeRule.setContent {
            RadarHudTheme {
                Box(
                    modifier = Modifier
                        .size(400.dp, 1180.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    VehicleAvatarGalleryCard(
                        settings = RadarHudSettings(),
                        onSaveSettings = {},
                        editingProfile = activeProfile,
                        allProfiles = listOf(activeProfile),
                        activeProfileId = activeProfile.id,
                        ambientWeather = AmbientWeatherSnapshot(temperatureF = 72.0, isPrecipitating = false),
                        onSelectProfileToEdit = {},
                        onSaveVehicleProfile = { updated ->
                            activeProfile = updated
                            savedProfiles += updated
                        }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Mach-E shows Racing Stripes (6 colors + None)
        composeRule.onNodeWithTag("vehicle_avatar_stripes_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_stripe_red").assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_stripe_silver").assertIsDisplayed()

        // 2. Select Lucid Air -> filters out green/orange, shows Roof Style & Roof Arch Trim, hides Stripes
        composeRule.onNodeWithTag("avatar_model_lucid_air").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("avatar_color_eruption_green").assertDoesNotExist()
        composeRule.onNodeWithTag("avatar_color_cyber_orange").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_stripes_section").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_lucid_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_lucid_roof_solid_metal").performClick()
        composeRule.onNodeWithTag("avatar_lucid_arch_stealth_dark").performClick()
        composeRule.waitForIdle()
        assertEquals(LucidRoofStyle.SOLID_METAL, activeProfile.lucidRoofStyle)
        assertEquals(LucidRoofArchTrim.STEALTH_DARK, activeProfile.lucidRoofArchTrim)

        // 3. Select BMW E93 -> hides Stripes & Soft-Top Color picker, shows hardtop note + Convertible controls
        composeRule.onNodeWithTag("avatar_model_bmw_e93").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vehicle_avatar_stripes_section").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_soft_top_section").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_bmw_hardtop_note").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vehicle_avatar_convertible_controls").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_convertible_min_temp_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_convertible_weather_badge").performScrollTo().assertIsDisplayed()
        assertEquals(ConvertibleInteriorColor.CORAL_CARMINE_RED, activeProfile.convertibleInteriorColor)

        // 4. Select Mustang -> shows Body Style & Stripes; Soft-Top Color appears ONLY in Convertible mode
        composeRule.onNodeWithTag("avatar_model_mustang").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vehicle_avatar_mustang_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vehicle_avatar_stripes_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vehicle_avatar_soft_top_section").assertDoesNotExist()
        composeRule.onNodeWithTag("avatar_mustang_body_convertible").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vehicle_avatar_soft_top_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_soft_top_tan_saddle").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(MustangBodyStyle.CONVERTIBLE, activeProfile.mustangBodyStyle)
        assertEquals(ConvertibleSoftTopColor.TAN_SADDLE, activeProfile.convertibleSoftTopColor)

        // 5. Select Ford Flex -> hides Stripes, shows Roof Finish & Roof Rails (default None)
        composeRule.onNodeWithTag("avatar_model_flex").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vehicle_avatar_stripes_section").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_flex_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_flex_roof_gloss_black").performScrollTo().performClick()
        composeRule.onNodeWithTag("avatar_flex_rails_silver").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(FlexRoofFinish.GLOSS_BLACK, activeProfile.flexRoofFinish)
        assertEquals(FlexRoofRails.SILVER, activeProfile.flexRoofRails)
        assertTrue("Profile edits must persist immediately via Phase 3A callback", savedProfiles.isNotEmpty())
    }
}
