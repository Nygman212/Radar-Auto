package com.example

import android.graphics.Rect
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.auto.AutoViewportClass
import com.example.auto.AutoViewportMetrics
import com.example.phone.VehicleAvatarGalleryCard
import com.example.state.ClusterTelemetryMode
import com.example.state.DetectorSessionMode
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.state.VehicleProfileJsonCodec
import com.example.ui.theme.RadarHudTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w420dp-h1200dp-xhdpi")
class Phase3C1RentalProfileAndAutoViewportTest {

    @get:Rule
    val composeRule = createComposeRule()

    // ── 1. Automatic Rental / Guest Vehicle Profile Creation & Family Isolation ───────────

    @Test
    fun unrecognizedVehicleCreatesDedicatedRentalProfileWithoutOverwritingFiveFamilyVehicles() {
        // Phase 3D Confirmed Decision: Standalone + all 5 family vehicles are pre-seeded
        val base = VehicleProfileClassifier.ensureBaseProfiles(emptyMap())
        assertEquals(6, base.size)
        assertTrue(base.containsKey(VehicleProfile.DEFAULT_STANDALONE_ID))
        assertTrue(base.containsKey(VehicleProfile.PRESET_MACH_E_ID))
        assertTrue(base.containsKey(VehicleProfile.PRESET_MUSTANG_ID))
        assertTrue(base.containsKey(VehicleProfile.PRESET_FORD_FLEX_ID))
        assertTrue(base.containsKey(VehicleProfile.PRESET_BMW_E93_ID))
        assertTrue(base.containsKey(VehicleProfile.PRESET_LUCID_AIR_ID))

        // Populate all 5 saved family vehicles (Mach-E, Mustang, Ford Flex, BMW E93, Lucid Air)
        val savedMachE = base[VehicleProfile.PRESET_MACH_E_ID]!!.copy(paintColor = VehiclePaintColor.RAPID_RED)
        val savedFlex = base[VehicleProfile.PRESET_FORD_FLEX_ID]!!.copy(paintColor = VehiclePaintColor.SHADOW_BLACK)
        val savedMustang = VehicleProfile(
            id = "bt:AA:00:00:00:00:01",
            displayName = "2024 Ford Mustang GT",
            avatarModel = VehicleAvatarModel.MUSTANG,
            paintColor = VehiclePaintColor.GRABBER_BLUE,
            bluetoothAddress = "AA:00:00:00:00:01",
            carMake = "Ford",
            carModel = "Mustang"
        )
        val savedBmwE93 = VehicleProfile(
            id = "bt:AA:00:00:00:00:02",
            displayName = "BMW E93 335i CIC",
            avatarModel = VehicleAvatarModel.BMW_E93,
            paintColor = VehiclePaintColor.ICONIC_SILVER,
            bluetoothAddress = "AA:00:00:00:00:02",
            carMake = "BMW",
            carModel = "335i E93"
        )
        val savedLucidAir = VehicleProfile(
            id = "bt:AA:00:00:00:00:03",
            displayName = "Lucid Air Touring",
            avatarModel = VehicleAvatarModel.LUCID_AIR,
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            bluetoothAddress = "AA:00:00:00:00:03",
            carMake = "Lucid",
            carModel = "Air"
        )
        val familyGarage = linkedMapOf(
            VehicleProfile.DEFAULT_STANDALONE_ID to base[VehicleProfile.DEFAULT_STANDALONE_ID]!!,
            savedMachE.id to savedMachE,
            savedFlex.id to savedFlex,
            savedMustang.id to savedMustang,
            savedBmwE93.id to savedBmwE93,
            savedLucidAir.id to savedLucidAir
        )

        // Connect to unrecognized Hertz rental via BT HFP + CarInfo
        val rentalIdentity = VehicleIdentity(
            bluetoothAddress = "CC:DD:EE:11:22:33",
            bluetoothName = "Toyota Multimedia",
            carMake = "Toyota",
            carModel = "Camry",
            carYear = 2025
        )
        val (rentalProfile, shouldPersist) = VehicleProfileClassifier.matchOrCreateProfile(
            identity = rentalIdentity,
            profiles = familyGarage
        )
        assertTrue(shouldPersist)
        assertEquals("bt:CC:DD:EE:11:22:33", rentalProfile.id)
        assertEquals("2025 Toyota Camry", rentalProfile.displayName)
        assertEquals(VehicleAvatarModel.GENERIC_SEDAN, rentalProfile.avatarModel)
        assertEquals(ClusterTelemetryMode.CONTINUOUS_FULL_TRIP, rentalProfile.clusterTelemetryMode)
        assertEquals(
            EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP,
            VehicleProfileClassifier.resolveEffectiveClusterMode(
                telemetryMode = rentalProfile.clusterTelemetryMode,
                profile = rentalProfile,
                identity = rentalIdentity
            )
        )
        assertTrue(rentalProfile.isRentalGuest)
        assertFalse(rentalProfile.isBuiltInPreset)

        // All 5 saved family profiles remain 100% untouched
        val merged = familyGarage + (rentalProfile.id to rentalProfile)
        assertEquals(savedMachE, merged[savedMachE.id])
        assertEquals(savedFlex, merged[savedFlex.id])
        assertEquals(savedMustang, merged[savedMustang.id])
        assertEquals(savedBmwE93, merged[savedBmwE93.id])
        assertEquals(savedLucidAir, merged[savedLucidAir.id])

        // Second unrecognized CarInfo-only rental (no BT MAC) keys to car slug cleanly
        val carInfoOnlyRental = VehicleIdentity(
            carMake = "Chevrolet",
            carModel = "Malibu",
            carYear = 2024
        )
        val (malibuProfile, malibuPersist) = VehicleProfileClassifier.matchOrCreateProfile(
            identity = carInfoOnlyRental,
            profiles = merged
        )
        assertTrue(malibuPersist)
        assertEquals("car:chevrolet_malibu_2024", malibuProfile.id)
        assertEquals(VehicleAvatarModel.GENERIC_SEDAN, malibuProfile.avatarModel)
        assertEquals(ClusterTelemetryMode.CONTINUOUS_FULL_TRIP, malibuProfile.clusterTelemetryMode)
        assertTrue(malibuProfile.isRentalGuest)

        // First-time connection to BMW E93 or Lucid Air binds cleanly to their pre-seeded family presets
        val firstBmwIdentity = VehicleIdentity(
            bluetoothAddress = "77:88:99:AA:BB:CC",
            bluetoothName = "BMW CIC Android 13"
        )
        val (bmwMatched, _) = VehicleProfileClassifier.matchOrCreateProfile(firstBmwIdentity, base)
        assertEquals(VehicleProfile.PRESET_BMW_E93_ID, bmwMatched.id)
        assertEquals(VehicleAvatarModel.BMW_E93, bmwMatched.avatarModel)
        assertFalse(bmwMatched.isRentalGuest)
        assertTrue(bmwMatched.isBuiltInPreset)

        val firstLucidIdentity = VehicleIdentity(
            carMake = "Lucid",
            carModel = "Air Grand Touring",
            carYear = 2025
        )
        val (lucidMatched, _) = VehicleProfileClassifier.matchOrCreateProfile(firstLucidIdentity, base)
        assertEquals(VehicleProfile.PRESET_LUCID_AIR_ID, lucidMatched.id)
        assertEquals(VehicleAvatarModel.LUCID_AIR, lucidMatched.avatarModel)
        assertFalse(lucidMatched.isRentalGuest)
        assertTrue(lucidMatched.isBuiltInPreset)

        // JSON codec round-trips isRentalGuest with ZERO detector fields
        val encoded = VehicleProfileJsonCodec.encode(merged + (malibuProfile.id to malibuProfile))
        assertFalse(encoded.contains("uniden", ignoreCase = true))
        assertFalse(encoded.contains("detector", ignoreCase = true))
        val decoded = VehicleProfileJsonCodec.decode(encoded)
        assertTrue(decoded[rentalProfile.id]!!.isRentalGuest)
        assertTrue(decoded[malibuProfile.id]!!.isRentalGuest)
        assertFalse(decoded[savedMachE.id]!!.isRentalGuest)
        assertFalse(decoded[savedBmwE93.id]!!.isRentalGuest)

        // Uniden R8 telemetry remains completely independent & activates normally on a Rental/Guest profile
        RadarAppState.applyActiveVehicleProfile(rentalProfile)
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected(deviceName = "Uniden R8", deviceAddress = "DE:AD:BE:EF:00:08")
        )
        val kaAlert = UnidenAlert(
            id = "rental_ka",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            signalBars = 6,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        RadarAppState.updateActiveRadarAlert(kaAlert)
        assertEquals(DetectorSessionMode.R8_ACTIVE, RadarAppState.detectorSessionMode.value)
        assertEquals(kaAlert, RadarAppState.activeRadarAlert.value)
        assertEquals(VehicleAvatarModel.GENERIC_SEDAN, RadarAppState.settings.value.vehicleAvatarModel)
        assertEquals(ClusterTelemetryMode.CONTINUOUS_FULL_TRIP, RadarAppState.settings.value.clusterTelemetryMode)
        // Clean up shared state
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
    }

    // ── 2. Phone Profile Selector Rental/Guest Badge & One-Tap Delete UI ──────────────────

    @Test
    fun rentalGuestProfileDisplaysBadgeAndOneTapDeleteWithoutAffectingBuiltInPresets() {
        val machE = VehicleProfile.presetMachE()
        val rental = VehicleProfile(
            id = "bt:CC:DD:EE:11:22:33",
            displayName = "2025 Toyota Camry",
            avatarModel = VehicleAvatarModel.GENERIC_SEDAN,
            paintColor = VehiclePaintColor.ICONIC_SILVER,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            isBuiltInPreset = false,
            isRentalGuest = true
        )
        var profiles by mutableStateOf(listOf(machE, rental))
        var editingId by mutableStateOf(machE.id)
        var deletedIds by mutableStateOf(emptyList<String>())

        composeRule.setContent {
            RadarHudTheme {
                Box(
                    modifier = Modifier
                        .size(400.dp, 1180.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    val editing = profiles.firstOrNull { it.id == editingId } ?: machE
                    VehicleAvatarGalleryCard(
                        settings = RadarHudSettings(),
                        onSaveSettings = {},
                        editingProfile = editing,
                        allProfiles = profiles,
                        activeProfileId = editing.id,
                        onSelectProfileToEdit = { editingId = it },
                        onSaveVehicleProfile = {},
                        onDeleteVehicleProfile = { id ->
                            deletedIds = deletedIds + id
                            profiles = profiles.filterNot { it.id == id }
                            editingId = machE.id
                        }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Built-in Mach-E preset must NOT show Rental/Guest banner or delete button
        composeRule.onNodeWithTag("vehicle_profile_rental_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_profile_delete_rental_button").assertDoesNotExist()

        // Tap auto-created Rental/Guest profile chip
        composeRule.onNodeWithTag("vehicle_profile_chip_${rental.id}").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Rental/Guest badge & one-tap delete button appear
        composeRule.onNodeWithTag("vehicle_profile_rental_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vehicle_profile_rental_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("vehicle_profile_delete_rental_button").performScrollTo().assertIsDisplayed()

        // Tap one-tap Delete -> removes rental profile cleanly and preserves Mach-E preset
        composeRule.onNodeWithTag("vehicle_profile_delete_rental_button").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(rental.id), deletedIds)
        assertEquals(listOf(machE), profiles)
        composeRule.onNodeWithTag("vehicle_profile_rental_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("vehicle_profile_chip_${machE.id}").assertIsDisplayed()
    }

    // ── 3. Adaptive Android Auto Multi-Display Viewport Scaling ───────────────────────────

    @Test
    fun ultrawideBmwCicAndLucidAirCapBannersPreventStretchingAndScaleAvatarProportionally() {
        // BMW E93 10.33" Android 13 CIC (1920x720 @ 240 dpi) with left Coolwalk dock (120px)
        val bmwCic = AutoViewportMetrics.compute(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            visibleArea = Rect(120, 0, 1920, 720),
            stableArea = Rect(120, 0, 1840, 700),
            fallbackDensity = 1.0f // SurfaceContainer DPI (240 -> 1.5x) must override stale context density
        )
        assertEquals(AutoViewportClass.ULTRAWIDE, bmwCic.viewportClass)
        assertEquals(1.5f, bmwCic.surfaceDensity, 0.01f)
        // Top HUD anchored strictly inside visibleArea left dock & capped so it never stretches across 1800px
        assertTrue("BMW CIC top bar must respect left Coolwalk dock", bmwCic.topContainerLeftMarginPx >= 120)
        assertTrue(
            "BMW CIC ultrawide top bar width must be capped well below full visible width",
            bmwCic.topMergedBarMaxWidthPx < bmwCic.visibleRect.width() - 400
        )
        assertTrue(
            "BMW CIC threat banner must fit comfortably inside visibleArea",
            bmwCic.threatBannerWidthPx in 300..520
        )
        // Avatar scales proportionally to 14% of stableArea height, clamped to 72..140px
        assertEquals(
            "BMW CIC avatar px should be 14% of 700px stableArea height (98px)",
            98,
            bmwCic.vehicleAvatarSizePx
        )
        assertTrue(bmwCic.vehicleAvatarSizePx in 72..140)
        // 2D camera focal offset shifts right to compensate for left Coolwalk dock
        val bmwFocal = bmwCic.computeCameraFocalOffset(
            topOccupiedPx = 96,
            bottomOccupiedPx = 110,
            leftOccupiedPx = 0,
            rightOccupiedPx = 64
        )
        assertTrue("Asymmetric left dock should shift camera center right (offsetX > 0)", bmwFocal.offsetX > 0)

        // Lucid Air UX 3.0 Widescreen (2560x840 @ 280 dpi) with asymmetric side/top/bottom insets
        val lucidAir = AutoViewportMetrics.compute(
            surfaceWidthPx = 2560,
            surfaceHeightPx = 840,
            surfaceDpi = 280,
            visibleArea = Rect(140, 24, 2460, 816),
            stableArea = Rect(140, 24, 2380, 796)
        )
        assertEquals(AutoViewportClass.ULTRAWIDE, lucidAir.viewportClass)
        assertEquals(1.75f, lucidAir.surfaceDensity, 0.01f)
        assertTrue(lucidAir.topContainerLeftMarginPx >= 140)
        assertTrue(lucidAir.topContainerTopMarginPx >= 24)
        assertTrue(lucidAir.topContainerRightMarginPx >= 100)
        assertTrue(
            "Lucid Air ultrawide top bar must cap max width instead of spanning 2320px",
            lucidAir.topMergedBarMaxWidthPx <= (720f * 1.75f).toInt() + 1
        )
        assertTrue(
            "Lucid Air route overview card must cap width on ultrawide",
            lucidAir.routeOverviewWidthPx < lucidAir.visibleRect.width()
        )
        assertTrue(
            "Lucid Air avatar pixel size scales proportionally with 280dpi",
            lucidAir.vehicleAvatarSizePx > bmwCic.vehicleAvatarSizePx
        )
    }

    @Test
    fun portraitMachEAndStandardSync3EnforceZeroClippingWithinVisibleArea() {
        // Mustang Mach-E 15.5" SYNC 4A Tall Portrait (1200x1920 @ 240 dpi) with top/bottom system bars
        val machEPortrait = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            surfaceDpi = 240,
            visibleArea = Rect(0, 64, 1200, 1740),
            stableArea = Rect(0, 64, 1200, 1700)
        )
        assertEquals(AutoViewportClass.PORTRAIT, machEPortrait.viewportClass)
        assertTrue(machEPortrait.topContainerTopMarginPx >= 64)
        assertTrue(machEPortrait.bottomSafeMarginPx >= (1920 - 1700))
        assertTrue(
            "Portrait threat banner + margins must never exceed visible width",
            machEPortrait.threatBannerWidthPx < machEPortrait.visibleRect.width()
        )
        assertTrue(
            "Portrait incident overlay must never exceed visible width",
            machEPortrait.incidentOverlayWidthPx <= machEPortrait.visibleRect.width()
        )
        assertTrue(
            "Portrait trip summary must fit inside visibleArea with side clearances",
            machEPortrait.tripSummaryWidthPx <= machEPortrait.visibleRect.width()
        )
        assertEquals(
            "Mach-E 15.5\" tall portrait avatar clamps cleanly at 140px max",
            140,
            machEPortrait.vehicleAvatarSizePx
        )

        // Ford Flex 8" SYNC 3 / Standard 16:9 Rental (800x480 @ 160 dpi) with bottom nav bar
        val flexSync3 = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 440),
            stableArea = Rect(0, 0, 740, 430)
        )
        assertEquals(AutoViewportClass.STANDARD_LANDSCAPE, flexSync3.viewportClass)
        assertEquals(1.0f, flexSync3.surfaceDensity, 0.01f)
        assertTrue(flexSync3.bottomSafeMarginPx >= 50)
        assertTrue(flexSync3.bottomRightMarginPx >= 60)
        assertTrue(flexSync3.topMergedBarMaxWidthPx <= flexSync3.visibleRect.width())
        assertTrue(flexSync3.threatBannerWidthPx < flexSync3.visibleRect.width() - 64)
        assertTrue(flexSync3.fasterRoutePromptWidthPx <= flexSync3.visibleRect.width())
        assertNotEquals(
            "Different DPI/screen classes must yield distinct pixel avatar scales",
            flexSync3.vehicleAvatarSizePx,
            machEPortrait.vehicleAvatarSizePx
        )
    }
}
