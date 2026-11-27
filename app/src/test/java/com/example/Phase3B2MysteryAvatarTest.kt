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
import com.example.state.BandIntensitySnapshot
import com.example.state.MysteryAnimationFrame
import com.example.state.MysterySpeedStage
import com.example.state.MysteryVehicleVariant
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarBandDashboardState
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileJsonCodec
import com.example.ui.theme.RadarHudTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class Phase3B2MysteryAvatarTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        MachEVehicleDrawable.clearCache()
    }

    // ── 1. Speed Stages, Alert Sources, and Preview-Only Test Animations Isolation ────────

    @Test
    fun mysteryAnimationResolverEnforcesSpeedStagesAlertSourcesAndPreviewOnlyTestToggle() {
        // Exact 3-stage speed thresholds
        assertEquals(MysterySpeedStage.PILOT_LOW, MysteryAnimationFrame.resolveSpeedStage(0.0))
        assertEquals(MysterySpeedStage.PILOT_LOW, MysteryAnimationFrame.resolveSpeedStage(50.0))
        assertEquals(MysterySpeedStage.AFTERBURNER_MID, MysteryAnimationFrame.resolveSpeedStage(51.0))
        assertEquals(MysterySpeedStage.AFTERBURNER_MID, MysteryAnimationFrame.resolveSpeedStage(74.0))
        assertEquals(MysterySpeedStage.SHOCK_DIAMOND_HIGH, MysteryAnimationFrame.resolveSpeedStage(74.1))

        // Alert sources: R8 bogeys and WzSabre POLICE / SPEED_TRAP trigger; generic hazards do NOT
        val r8Alert = UnidenAlert(
            id = "ka_1",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            signalBars = 5,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        val kaDashboard = RadarBandDashboardState(
            kaBand = BandIntensitySnapshot(band = RadarBand.KA, isActive = true, signalBars = 4),
            bogeyCount = 1
        )
        val policeAlert = RoadAlert(
            id = "p1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Police ahead",
            lat = 42.0,
            lng = -83.0,
            timestampSec = 1000L
        )
        val speedTrapAlert = policeAlert.copy(id = "st1", type = SabreAlertType.SPEED_TRAP)
        val hazardOnly = policeAlert.copy(id = "h1", type = SabreAlertType.HAZARD)

        assertFalse(MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(null, RadarBandDashboardState(), emptyList()))
        assertFalse(MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(null, RadarBandDashboardState(), listOf(hazardOnly)))
        assertTrue(MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(r8Alert, null, emptyList()))
        assertTrue(MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(null, kaDashboard, emptyList()))
        assertTrue(MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(null, null, listOf(policeAlert)))
        assertTrue(MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(null, null, listOf(speedTrapAlert)))

        // Confirmed behavior: Test Animations simulates > 74 mph + active bogey on Settings preview card ONLY;
        // live maps (isPreviewCard = false) ignore mysteryTestAnimationsEnabled and stay strictly real telemetry.
        val batmobileTestOn = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE,
            mysteryTestAnimationsEnabled = true
        )
        val previewFrame = MysteryAnimationFrame.resolve(
            appearance = batmobileTestOn,
            speedMph = 0.0,
            hasLiveBogeyOrPoliceAlert = false,
            headlightsOn = true,
            rawPhaseTick = 2,
            isPreviewCard = true
        )
        assertEquals(MysterySpeedStage.SHOCK_DIAMOND_HIGH, previewFrame.speedStage)
        assertTrue(previewFrame.alertActive)
        assertTrue(previewFrame.isBeaconFlashOn)

        val liveMapFrame = MysteryAnimationFrame.resolve(
            appearance = batmobileTestOn,
            speedMph = 35.0,
            hasLiveBogeyOrPoliceAlert = false,
            headlightsOn = true,
            rawPhaseTick = 2,
            isPreviewCard = false
        )
        assertEquals(MysterySpeedStage.PILOT_LOW, liveMapFrame.speedStage)
        assertFalse(liveMapFrame.alertActive)
        assertFalse(liveMapFrame.isBeaconFlashOn)
        assertEquals(0, liveMapFrame.phaseStep)
    }

    // ── 2. Pixel-Level Verification of All 5 Mystery Vehicles & Reactive Animations ───────

    @Test
    fun batmobileRendersThreeStageAfterburnerAndThreeHzBogeyBatBeacon() {
        val size = 200
        val baseAppearance = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE
        )

        val stage1Pilot = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = baseAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.PILOT_LOW, alertActive = false, phaseStep = 0)
        )
        val stage2Mid = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = baseAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.AFTERBURNER_MID, alertActive = false, phaseStep = 0)
        )
        val stage3HighStep0 = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = baseAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.SHOCK_DIAMOND_HIGH, alertActive = true, phaseStep = 0)
        )
        val stage3HighStep1 = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = baseAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.SHOCK_DIAMOND_HIGH, alertActive = true, phaseStep = 1)
        )

        val cx = size / 2
        // Stage 1 has NO long jet flame at y=0.92; Stage 2 has bright orange-red plume at y=0.92
        val stage1Rear = stage1Pilot.getPixel(cx, (size * 0.92f).toInt())
        val stage2Rear = stage2Mid.getPixel(cx, (size * 0.92f).toInt())
        assertTrue("Stage 1 pilot glow must NOT extend to y=0.92", Color.alpha(stage1Rear) < 30)
        assertTrue(
            "Stage 2 (51-74 mph) must render orange-red jet plume at y=0.92",
            Color.alpha(stage2Rear) > 150 && Color.red(stage2Rear) > 180 && Color.red(stage2Rear) > Color.blue(stage2Rear) + 60
        )

        // Stage 3 (> 74 mph) extends elongated blue-white/orange shock-diamond plume to y=0.955
        val stage2FarRear = stage2Mid.getPixel(cx, (size * 0.965f).toInt())
        val stage3FarRear = stage3HighStep0.getPixel(cx, (size * 0.965f).toInt())
        assertTrue("Stage 2 flame must not reach y=0.965", Color.alpha(stage2FarRear) < 30)
        assertTrue(
            "Stage 3 shock-diamond plume must extend to y=0.965 with blue-white plasma",
            Color.alpha(stage3FarRear) > 120 && Color.blue(stage3FarRear) > 130
        )

        // Bogey Trigger: ~3 Hz Bat-Beacon flashes bright at center hood (cx, 0.355) on even step, dims on odd step
        val beaconFlashOn = stage3HighStep0.getPixel(cx, (size * 0.355f).toInt())
        val beaconFlashOff = stage3HighStep1.getPixel(cx, (size * 0.355f).toInt())
        assertTrue("Bat-Beacon must flash bright on alert strobe step", Color.red(beaconFlashOn) > 220)
        assertTrue("Bat-Beacon must dim on alternating 3 Hz off step", Color.red(beaconFlashOff) < 160)
        assertNotEquals(beaconFlashOn, beaconFlashOff)
    }

    @Test
    fun bluesmobileWienermobileUfoAndTimeMachineRenderDistinctSilhouettesAndDayNightRules() {
        val size = 200

        // 1. Bluesmobile roof strobe OFF during calm cruise vs bright red strobe ON during alert
        val bluesAppearance = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BLUESMOBILE
        )
        val bluesCalm = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = bluesAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(alertActive = false, phaseStep = 0)
        )
        val bluesAlertOn = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = bluesAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(alertActive = true, phaseStep = 0)
        )
        val beaconX = (size * 0.605f).toInt()
        val beaconY = (size * 0.578f).toInt()
        val calmBeacon = bluesCalm.getPixel(beaconX, beaconY)
        val alertBeacon = bluesAlertOn.getPixel(beaconX, beaconY)
        assertTrue("Bluesmobile roof beacon must stay dark during normal cruising", Color.red(calmBeacon) < 100)
        assertTrue("Bluesmobile roof beacon must flash bright on alert", Color.red(alertBeacon) > 220)

        // 2. Wienermobile renders signature orange frankfurter center + golden-yellow bun flank
        val wienerBmp = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.MYSTERY,
                mysteryVehicleVariant = MysteryVehicleVariant.WIENERMOBILE
            )
        )
        val frankfurterPixel = wienerBmp.getPixel(size / 2, (size * 0.72f).toInt())
        val bunFlankPixel = wienerBmp.getPixel((size * 0.30f).toInt(), (size * 0.60f).toInt())
        assertTrue("Wienermobile center must be signature orange-red", Color.red(frankfurterPixel) > 170 && Color.red(frankfurterPixel) > Color.blue(frankfurterPixel) + 80)
        assertTrue("Wienermobile bun flank must be warm golden yellow", Color.red(bunFlankPixel) > 190 && Color.green(bunFlankPixel) > 140)

        // 3. UFO: NO automotive headlights in Day OR Night; Day = bright brushed silver, Night = dark charcoal + lit dome ring
        val ufoAppearance = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.UFO
        )
        val ufoDay = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = ufoAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame.STATIC
        )
        val ufoNightCalm = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = true,
            appearance = ufoAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(alertActive = false, phaseStep = 0)
        )
        val ufoNightAlert = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = true,
            appearance = ufoAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(alertActive = true, phaseStep = 1)
        )
        val beamX = (size * 0.30f).toInt()
        val beamY = (size * 0.08f).toInt()
        assertEquals("UFO Day must have ZERO automotive headlight beam", 0, Color.alpha(ufoDay.getPixel(beamX, beamY)))
        assertEquals("UFO Night must have ZERO automotive headlight beam", 0, Color.alpha(ufoNightCalm.getPixel(beamX, beamY)))

        // Outer disc metallic flank (mid-panel between radial hull seams & dome lights) is bright silver in Day, dark charcoal in Night
        val discFlankDay = ufoDay.getPixel((size * 0.24f).toInt(), (size * 0.42f).toInt())
        val discFlankNight = ufoNightCalm.getPixel((size * 0.24f).toInt(), (size * 0.42f).toInt())
        assertTrue("UFO Daytime disc must be bright brushed silver", Color.red(discFlankDay) > 165 && Color.blue(discFlankDay) > 165)
        assertTrue("UFO Night disc must be dark charcoal gray", Color.red(discFlankNight) < 95 && Color.blue(discFlankNight) < 110)

        // Top 12 o'clock dome-ring light (cx, cy - 0.61 * 0.375 * size) glows bright cyan in Night mode
        val ringLightY = (size * (0.52f - 0.375f * 0.61f)).toInt()
        val nightRingLight = ufoNightCalm.getPixel(size / 2, ringLightY)
        assertTrue("UFO Night dome ring must illuminate bright cyan/amber lights", Color.blue(nightRingLight) > 180 || Color.red(nightRingLight) > 180)
        assertNotEquals(ufoNightCalm.getPixel(size / 2, ringLightY), ufoNightAlert.getPixel(size / 2, ringLightY))

        // 4. Time Machine: cyan flux bands intensify above 74 mph / on alert
        val deloreanAppearance = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.TIME_MACHINE
        )
        val deloreanCruise = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = deloreanAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.PILOT_LOW, alertActive = false, phaseStep = 0)
        )
        val deloreanSurge = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = deloreanAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.SHOCK_DIAMOND_HIGH, alertActive = false, phaseStep = 0)
        )
        val rearFluxCruise = deloreanCruise.getPixel(size / 2, (size * 0.95f).toInt())
        val rearFluxSurge = deloreanSurge.getPixel(size / 2, (size * 0.95f).toInt())
        assertTrue("Time Machine high-speed surge must emit rear cyan plasma glow", Color.alpha(rearFluxSurge) > Color.alpha(rearFluxCruise) + 40)

        // 5. All 4 road-going Mystery vehicles enforce Day DRL (beams OFF, taillights ON) & Night (beams ON)
        listOf(
            MysteryVehicleVariant.BATMOBILE,
            MysteryVehicleVariant.BLUESMOBILE,
            MysteryVehicleVariant.WIENERMOBILE,
            MysteryVehicleVariant.TIME_MACHINE
        ).forEach { roadVariant ->
            val app = VehicleAvatarAppearance(
                model = VehicleAvatarModel.MYSTERY,
                mysteryVehicleVariant = roadVariant
            )
            val dayBmp = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = false, appearance = app)
            val nightBmp = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = true, appearance = app)
            assertEquals("Daytime DRL must turn OFF front headlight beams for $roadVariant", 0, Color.alpha(dayBmp.getPixel(beamX, beamY)))
            assertTrue("Night mode must turn ON front headlight beams for $roadVariant", Color.alpha(nightBmp.getPixel(beamX, beamY)) > 40)

            var foundDayCrimson = false
            for (y in (size * 0.84f).toInt()..(size * 0.92f).toInt()) {
                for (x in (size * 0.25f).toInt()..(size * 0.75f).toInt()) {
                    val p = dayBmp.getPixel(x, y)
                    if (Color.alpha(p) > 150 && Color.red(p) > 200 && Color.red(p) - Color.blue(p) > 80) {
                        foundDayCrimson = true
                        break
                    }
                }
                if (foundDayCrimson) break
            }
            assertTrue("Daytime DRL must keep crimson taillights illuminated for $roadVariant", foundDayCrimson)
        }
    }

    // ── 3. Per-Vehicle Profile Persistence & Compose Studio Interaction ───────────────────

    @Test
    fun mysterySelectionSubToggleAndPreviewStatePersistPerProfileWithoutDetectorState() {
        val mysteryProfile = VehicleProfile(
            id = "bt:11:22:33:44:55:66",
            displayName = "Weekend Cruiser",
            avatarModel = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BLUESMOBILE,
            mysteryTestAnimationsEnabled = true
        )
        val encoded = VehicleProfileJsonCodec.encode(mapOf(mysteryProfile.id to mysteryProfile))
        assertFalse(encoded.contains("uniden", ignoreCase = true))
        assertFalse(encoded.contains("detector", ignoreCase = true))

        val decoded = VehicleProfileJsonCodec.decode(encoded)[mysteryProfile.id]!!
        assertEquals(VehicleAvatarModel.MYSTERY, decoded.avatarModel)
        assertEquals(MysteryVehicleVariant.BLUESMOBILE, decoded.mysteryVehicleVariant)
        assertTrue(decoded.mysteryTestAnimationsEnabled)

        RadarAppState.applyActiveVehicleProfile(decoded)
        assertEquals(VehicleAvatarModel.MYSTERY, RadarAppState.settings.value.vehicleAvatarModel)
        assertEquals(MysteryVehicleVariant.BLUESMOBILE, RadarAppState.settings.value.mysteryVehicleVariant)
        assertTrue(RadarAppState.settings.value.mysteryTestAnimationsEnabled)
    }

    @Test
    fun galleryCardShowsFiveOptionMysterySubSelectorHidesStandardControlsAndTogglesTestAnimations() {
        var activeProfile by mutableStateOf(VehicleProfile.presetMachE())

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
                        onSelectProfileToEdit = {},
                        onSaveVehicleProfile = { updated -> activeProfile = updated }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Tap "?" in primary selector strip
        composeRule.onNodeWithTag("avatar_model_mystery").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Standard paint, stripe, and Phase 3B1 model-specific controls are hidden
        composeRule.onNodeWithTag("vehicle_avatar_paint_section").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_stripes_section").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_lucid_section").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_flex_section").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_avatar_mustang_section").assertDoesNotExist()

        // Mystery Vehicle toggle strip shows all 5 novelty options + Test Animations toggle
        composeRule.onNodeWithTag("vehicle_avatar_mystery_section").performScrollTo().assertIsDisplayed()
        MysteryVehicleVariant.entries.forEach { variant ->
            composeRule.onNodeWithTag("avatar_mystery_${variant.name.lowercase()}").assertIsDisplayed()
        }
        composeRule.onNodeWithTag("avatar_mystery_test_animations_toggle").performScrollTo().assertIsDisplayed()

        // Select UFO & toggle Test Animations ON -> persists directly to active VehicleProfile
        composeRule.onNodeWithTag("avatar_mystery_ufo").performClick()
        composeRule.waitForIdle()
        assertEquals(MysteryVehicleVariant.UFO, activeProfile.mysteryVehicleVariant)
        composeRule.onNodeWithText("UFO Flying Saucer").assertIsDisplayed()

        composeRule.onNodeWithTag("avatar_mystery_test_animations_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(activeProfile.mysteryTestAnimationsEnabled)
        composeRule.onNodeWithTag("avatar_mystery_test_active_badge").performScrollTo().assertIsDisplayed()

        // Select Time Machine -> updates immediately while keeping Test Animations persisted
        composeRule.onNodeWithTag("avatar_mystery_time_machine").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(MysteryVehicleVariant.TIME_MACHINE, activeProfile.mysteryVehicleVariant)
        assertTrue(activeProfile.mysteryTestAnimationsEnabled)
    }
}
