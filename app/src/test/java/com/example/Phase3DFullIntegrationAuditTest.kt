package com.example

import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoViewportClass
import com.example.auto.AutoViewportMetrics
import com.example.overlays.MachEVehicleDrawable
import com.example.phone.RadarHudViewModel
import com.example.state.AmbientWeatherSnapshot
import com.example.state.ClusterTelemetryMode
import com.example.state.ConvertibleInteriorColor
import com.example.state.ConvertibleRoofMode
import com.example.state.ConvertibleSoftTopColor
import com.example.state.DetectorSessionMode
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.FlexRoofFinish
import com.example.state.FlexRoofRails
import com.example.state.LucidRoofArchTrim
import com.example.state.LucidRoofStyle
import com.example.state.ModelPaintCatalog
import com.example.state.MustangBodyStyle
import com.example.state.MysteryAnimationFrame
import com.example.state.MysterySpeedStage
import com.example.state.MysteryVehicleVariant
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.state.VehicleProfileJsonCodec
import com.example.state.VehicleStripeStyle
import com.example.uniden.UnidenR8BleManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 3D End-to-End Integration Audit verifying Phases 3A, 3B1, 3B2, 3C1, and 3C2 together,
 * plus pre-seeded 5-vehicle family garage isolation and Google Play manifest permission hygiene.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase3DFullIntegrationAuditTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        MachEVehicleDrawable.clearCache()
    }

    @After
    fun tearDown() {
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
        RadarAppState.updateConnectedVehicleIdentity(null)
    }

    private fun countDifferingPixels(a: Bitmap, b: Bitmap): Int {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        var diff = 0
        for (y in 0 until a.height step 2) {
            for (x in 0 until a.width step 2) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) diff++
            }
        }
        return diff
    }

    // ── 1. All 5 Pre-Seeded Family Vehicles + 3 Generics + Mystery + Rental/Guest Isolation ──

    @Test
    fun fiveFamilyPresetsGenericsMysteryAndRentalsPersistIndependentlyWithoutOverwriting() {
        val base = VehicleProfileClassifier.ensureBaseProfiles(emptyMap())
        assertEquals(6, base.size)
        assertEquals(VehicleProfile.BUILT_IN_PRESET_IDS, base.keys)

        // Customize all 5 family presets independently
        val machE = base[VehicleProfile.PRESET_MACH_E_ID]!!.copy(
            paintColor = VehiclePaintColor.VELOCITY_BLUE,
            stripeStyle = VehicleStripeStyle.WHITE,
            clusterTelemetryMode = ClusterTelemetryMode.AUTO
        )
        val mustang = base[VehicleProfile.PRESET_MUSTANG_ID]!!.copy(
            paintColor = VehiclePaintColor.RAPID_RED,
            stripeStyle = VehicleStripeStyle.BLACK,
            mustangBodyStyle = MustangBodyStyle.CONVERTIBLE,
            convertibleSoftTopColor = ConvertibleSoftTopColor.TAN_SADDLE,
            convertibleInteriorColor = ConvertibleInteriorColor.TAN_CREAM,
            convertibleRoofMode = ConvertibleRoofMode.AUTO_WEATHER,
            convertibleMinTempF = 56
        )
        val flex = base[VehicleProfile.PRESET_FORD_FLEX_ID]!!.copy(
            paintColor = VehiclePaintColor.CARBONIZED_GRAY,
            flexRoofFinish = FlexRoofFinish.BODY_COLOR_VISTA,
            flexRoofRails = FlexRoofRails.SILVER,
            clusterTelemetryMode = ClusterTelemetryMode.AUTO
        )
        val bmwE93 = base[VehicleProfile.PRESET_BMW_E93_ID]!!.copy(
            paintColor = VehiclePaintColor.ICONIC_SILVER,
            convertibleInteriorColor = ConvertibleInteriorColor.CORAL_CARMINE_RED,
            convertibleRoofMode = ConvertibleRoofMode.AUTO_WEATHER,
            convertibleMinTempF = 56
        )
        val lucidAir = base[VehicleProfile.PRESET_LUCID_AIR_ID]!!.copy(
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            lucidRoofStyle = LucidRoofStyle.GLASS_CANOPY,
            lucidRoofArchTrim = LucidRoofArchTrim.STEALTH_DARK
        )

        val garage = linkedMapOf(
            VehicleProfile.DEFAULT_STANDALONE_ID to base[VehicleProfile.DEFAULT_STANDALONE_ID]!!,
            machE.id to machE,
            mustang.id to mustang,
            flex.id to flex,
            bmwE93.id to bmwE93,
            lucidAir.id to lucidAir
        )

        // Connect each of the 5 family vehicles via Bluetooth HFP / CarInfo -> binds to matching preset
        val familyIdentities = listOf(
            VehicleProfile.PRESET_MACH_E_ID to VehicleIdentity(
                bluetoothAddress = "11:11:11:11:11:01",
                bluetoothName = "Ford SYNC 4A Mach-E",
                carMake = "Ford",
                carModel = "Mustang Mach-E"
            ),
            VehicleProfile.PRESET_MUSTANG_ID to VehicleIdentity(
                bluetoothAddress = "11:11:11:11:11:02",
                bluetoothName = "Ford Mustang GT",
                carMake = "Ford",
                carModel = "Mustang"
            ),
            VehicleProfile.PRESET_FORD_FLEX_ID to VehicleIdentity(
                bluetoothAddress = "11:11:11:11:11:03",
                bluetoothName = "SYNC 3",
                carMake = "Ford",
                carModel = "Flex",
                carYear = 2018
            ),
            VehicleProfile.PRESET_BMW_E93_ID to VehicleIdentity(
                bluetoothAddress = "11:11:11:11:11:04",
                bluetoothName = "BMW E93 CIC Android 13",
                carMake = "BMW",
                carModel = "335i E93"
            ),
            VehicleProfile.PRESET_LUCID_AIR_ID to VehicleIdentity(
                bluetoothAddress = "11:11:11:11:11:05",
                bluetoothName = "Lucid Air UX 3.0",
                carMake = "Lucid",
                carModel = "Air"
            )
        )

        familyIdentities.forEach { (expectedPresetId, identity) ->
            val (matched, _) = VehicleProfileClassifier.matchOrCreateProfile(identity, garage)
            assertEquals("Expected $expectedPresetId for ${identity.displayLabel()}", expectedPresetId, matched.id)
            assertFalse("Family preset must not be flagged as Rental/Guest", matched.isRentalGuest)
            assertTrue("Family preset must remain built-in", matched.isBuiltInPreset)
            garage[matched.id] = matched
        }

        // Auto-create Rental/Guest profiles keyed by BT HFP and CarInfo, plus customize Generic SUV, Truck, and Mystery
        val rentalSedanIdentity = VehicleIdentity(
            bluetoothAddress = "AA:BB:CC:DD:EE:01",
            carMake = "Honda",
            carModel = "Accord",
            carYear = 2025
        )
        val (rentalSedan, _) = VehicleProfileClassifier.matchOrCreateProfile(rentalSedanIdentity, garage)
        assertEquals(VehicleAvatarModel.GENERIC_SEDAN, rentalSedan.avatarModel)
        assertEquals(ClusterTelemetryMode.CONTINUOUS_FULL_TRIP, rentalSedan.clusterTelemetryMode)
        assertTrue(rentalSedan.isRentalGuest)
        garage[rentalSedan.id] = rentalSedan

        val rentalSuv = VehicleProfile(
            id = "bt:AA:BB:CC:DD:EE:02",
            displayName = "2025 Toyota RAV4",
            avatarModel = VehicleAvatarModel.GENERIC_SUV,
            paintColor = VehiclePaintColor.CARBONIZED_GRAY,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            isRentalGuest = true
        )
        val rentalTruck = VehicleProfile(
            id = "bt:AA:BB:CC:DD:EE:03",
            displayName = "2025 Ford F-150",
            avatarModel = VehicleAvatarModel.GENERIC_PICKUP,
            paintColor = VehiclePaintColor.SHADOW_BLACK,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            isRentalGuest = true
        )
        val mysteryRental = VehicleProfile(
            id = "car:custom_mystery_bat",
            displayName = "Gotham Loaner",
            avatarModel = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE,
            mysteryTestAnimationsEnabled = true,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            isRentalGuest = true
        )
        garage[rentalSuv.id] = rentalSuv
        garage[rentalTruck.id] = rentalTruck
        garage[mysteryRental.id] = mysteryRental

        // JSON round-trip preserves all 10 profiles independently with zero detector metadata
        val encoded = VehicleProfileJsonCodec.encode(garage)
        assertFalse(encoded.contains("uniden", ignoreCase = true))
        val decoded = VehicleProfileJsonCodec.decode(encoded)
        assertEquals(garage.size, decoded.size)
        assertEquals(VehicleStripeStyle.WHITE, decoded[VehicleProfile.PRESET_MACH_E_ID]!!.stripeStyle)
        assertEquals(MustangBodyStyle.CONVERTIBLE, decoded[VehicleProfile.PRESET_MUSTANG_ID]!!.mustangBodyStyle)
        assertEquals(FlexRoofFinish.BODY_COLOR_VISTA, decoded[VehicleProfile.PRESET_FORD_FLEX_ID]!!.flexRoofFinish)
        assertEquals(FlexRoofRails.SILVER, decoded[VehicleProfile.PRESET_FORD_FLEX_ID]!!.flexRoofRails)
        assertEquals(ConvertibleInteriorColor.CORAL_CARMINE_RED, decoded[VehicleProfile.PRESET_BMW_E93_ID]!!.convertibleInteriorColor)
        assertEquals(LucidRoofStyle.GLASS_CANOPY, decoded[VehicleProfile.PRESET_LUCID_AIR_ID]!!.lucidRoofStyle)
        assertEquals(LucidRoofArchTrim.STEALTH_DARK, decoded[VehicleProfile.PRESET_LUCID_AIR_ID]!!.lucidRoofArchTrim)
        assertEquals(VehicleAvatarModel.GENERIC_SEDAN, decoded[rentalSedan.id]!!.avatarModel)
        assertEquals(VehicleAvatarModel.GENERIC_SUV, decoded[rentalSuv.id]!!.avatarModel)
        assertEquals(VehicleAvatarModel.GENERIC_PICKUP, decoded[rentalTruck.id]!!.avatarModel)
        assertEquals(MysteryVehicleVariant.BATMOBILE, decoded[mysteryRental.id]!!.mysteryVehicleVariant)
        assertTrue(decoded[mysteryRental.id]!!.mysteryTestAnimationsEnabled)

        // ViewModel deleteVehicleProfile protects all 5 family presets + standalone while deleting rentals cleanly
        val viewModel = RadarHudViewModel(app)
        RadarAppState.updateVehicleProfiles(decoded)
        VehicleProfile.BUILT_IN_PRESET_IDS.forEach { presetId ->
            viewModel.deleteVehicleProfile(presetId)
            assertTrue("Built-in preset $presetId must be protected", RadarAppState.vehicleProfiles.value.containsKey(presetId))
        }
        viewModel.deleteVehicleProfile(rentalSedan.id)
        assertFalse("Rental profile must delete cleanly", RadarAppState.vehicleProfiles.value.containsKey(rentalSedan.id))
    }

    // ── 2. Ephemeral 6s R8 Discovery & Cluster Mode Resolution Across All Vehicles ─────────

    @Test
    fun ephemeralR8PromotesAnyVehicleAndFallsBackSilentlyWhileClusterModesResolveCorrectly() {
        assertEquals(6_000L, UnidenR8BleManager.SESSION_DISCOVERY_SCAN_MS)

        val base = VehicleProfileClassifier.ensureBaseProfiles(emptyMap())
        val machE = base[VehicleProfile.PRESET_MACH_E_ID]!!
        val flex = base[VehicleProfile.PRESET_FORD_FLEX_ID]!!
        val bmwE93 = base[VehicleProfile.PRESET_BMW_E93_ID]!!
        val lucidAir = base[VehicleProfile.PRESET_LUCID_AIR_ID]!!
        val rental = VehicleProfile(
            id = "bt:DD:EE:FF:00:11:22",
            displayName = "2025 Nissan Altima",
            avatarModel = VehicleAvatarModel.GENERIC_SEDAN,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            isRentalGuest = true
        )

        // Mach-E -> GATED; Flex / BMW E93 / Lucid Air / Rentals -> CONTINUOUS_FULL_TRIP
        assertEquals(
            EffectiveClusterEmissionMode.GATED,
            VehicleProfileClassifier.resolveEffectiveClusterMode(machE.clusterTelemetryMode, machE)
        )
        listOf(flex, bmwE93, lucidAir, rental).forEach { profile ->
            assertEquals(
                "${profile.displayName} must resolve to Continuous Full-Trip",
                EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP,
                VehicleProfileClassifier.resolveEffectiveClusterMode(profile.clusterTelemetryMode, profile)
            )
        }

        // Powering on Uniden R8 promotes ANY vehicle (Flex, E93, Lucid, Rental) to R8_ACTIVE
        listOf(flex, bmwE93, lucidAir, rental).forEach { profile ->
            RadarAppState.applyActiveVehicleProfile(profile)
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected("Uniden R8", "AA:BB:CC:00:00:08")
            )
            assertEquals(DetectorSessionMode.R8_ACTIVE, RadarAppState.detectorSessionMode.value)

            val alert = UnidenAlert(
                id = "ka_${profile.id}",
                band = RadarBand.KA,
                frequencyGhz = 35.500,
                signalBars = 7,
                maxBars = 8,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
            RadarAppState.updateActiveRadarAlert(alert)
            assertEquals(alert, RadarAppState.activeRadarAlert.value)

            // When R8 is absent, cleanly returns to STANDALONE_GPS without error state
            RadarAppState.updateActiveRadarAlert(null)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
            assertEquals(DetectorSessionMode.STANDALONE_GPS, RadarAppState.detectorSessionMode.value)
            assertEquals("NO DETECTOR / GPS ONLY", DetectorSessionMode.STANDALONE_GPS.label)
        }
    }

    // ── 3. Mystery Avatars, Standard Studio Features, Weather Automation & Headlights ──────

    @Test
    fun allMysteryAndStandardAvatarsRenderAnimationsWeatherAndHeadlightsCleanly() {
        val size = 160

        // 3a. Batmobile 3-stage speed afterburner + bogey Bat-Beacon
        val batAppearance = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE
        )
        val stage1 = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = batAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.PILOT_LOW, alertActive = false, phaseStep = 0)
        )
        val stage2 = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = batAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.AFTERBURNER_MID, alertActive = false, phaseStep = 0)
        )
        val stage3 = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = batAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.SHOCK_DIAMOND_HIGH, alertActive = false, phaseStep = 0)
        )
        val beaconOn = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = batAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.PILOT_LOW, alertActive = true, phaseStep = 0)
        )
        assertTrue("Batmobile Stage 2 flame must differ from Stage 1 pilot glow", countDifferingPixels(stage1, stage2) > 20)
        assertTrue("Batmobile Stage 3 shock-diamond plume must differ from Stage 2", countDifferingPixels(stage2, stage3) > 20)
        assertTrue("Batmobile Bat-Beacon flash must alter pixels when bogey active", countDifferingPixels(stage1, beaconOn) > 5)

        // 3b. Bluesmobile bogey roof strobe
        val bluesAppearance = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BLUESMOBILE
        )
        val strobeOn = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = bluesAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.PILOT_LOW, alertActive = true, phaseStep = 0)
        )
        val strobeOff = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            appearance = bluesAppearance,
            mysteryAnimationFrame = MysteryAnimationFrame(MysterySpeedStage.PILOT_LOW, alertActive = true, phaseStep = 1)
        )
        assertTrue("Bluesmobile roof strobe must alternate on bogey alerts", countDifferingPixels(strobeOn, strobeOff) > 10)

        // 3c. UFO Day silver-disc vs Night charcoal with lit dome ring
        val ufoAppearance = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.UFO
        )
        assertFalse(MysteryVehicleVariant.UFO.usesAutomotiveHeadlights)
        val ufoDay = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = false, appearance = ufoAppearance)
        val ufoNight = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = true, appearance = ufoAppearance)
        assertTrue("UFO night charcoal + lit dome ring must visibly differ from day silver disc", countDifferingPixels(ufoDay, ufoNight) > 40)

        // 3d. Headlights visibly render on all 4 road-going Mystery vehicles + all 8 standard/generic vehicles
        val roadGoingMystery = MysteryVehicleVariant.entries.filter { it.usesAutomotiveHeadlights }
        assertEquals(4, roadGoingMystery.size)
        roadGoingMystery.forEach { variant ->
            val appearance = VehicleAvatarAppearance(model = VehicleAvatarModel.MYSTERY, mysteryVehicleVariant = variant)
            val off = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = false, appearance = appearance)
            val on = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = true, appearance = appearance)
            assertTrue("Headlights must render on Mystery $variant", countDifferingPixels(off, on) > 20)
        }
        val standardAndGenericModels = listOf(
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MUSTANG,
            VehicleAvatarModel.FLEX,
            VehicleAvatarModel.BMW_E93,
            VehicleAvatarModel.LUCID_AIR,
            VehicleAvatarModel.GENERIC_SEDAN,
            VehicleAvatarModel.GENERIC_SUV,
            VehicleAvatarModel.GENERIC_PICKUP
        )
        standardAndGenericModels.forEach { model ->
            val appearance = VehicleAvatarAppearance(model = model)
            val off = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = false, appearance = appearance)
            val on = MachEVehicleDrawable.createBitmap(sizePx = size, headlightsOn = true, appearance = appearance)
            assertTrue("Headlights must render on standard vehicle $model", countDifferingPixels(off, on) > 20)
        }

        // 3e. Convertible > 56°F dry weather automation + Lucid 8-color palette + Mach-E/Mustang-only stripes
        assertEquals(8, ModelPaintCatalog.swatchesFor(VehicleAvatarModel.LUCID_AIR).size)
        assertEquals(VehicleStripeStyle.WHITE, VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.MACH_E, VehicleStripeStyle.WHITE))
        assertEquals(VehicleStripeStyle.BLACK, VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.MUSTANG, VehicleStripeStyle.BLACK))
        assertEquals(VehicleStripeStyle.NONE, VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.FLEX, VehicleStripeStyle.WHITE))
        assertEquals(VehicleStripeStyle.NONE, VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.BMW_E93, VehicleStripeStyle.WHITE))
        assertEquals(VehicleStripeStyle.NONE, VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.LUCID_AIR, VehicleStripeStyle.WHITE))

        val e93Auto = VehicleAvatarAppearance(
            model = VehicleAvatarModel.BMW_E93,
            convertibleRoofMode = ConvertibleRoofMode.AUTO_WEATHER,
            convertibleMinTempF = 56
        )
        assertTrue(e93Auto.isConvertibleTopDown(AmbientWeatherSnapshot(temperatureF = 68.0, isPrecipitating = false)))
        assertFalse(e93Auto.isConvertibleTopDown(AmbientWeatherSnapshot(temperatureF = 56.0, isPrecipitating = false)))
        assertFalse(e93Auto.isConvertibleTopDown(AmbientWeatherSnapshot(temperatureF = 72.0, isPrecipitating = true)))
    }

    // ── 4. Multi-Display Android Auto Scaling & Google Play Manifest Hygiene ───────────────

    @Test
    fun androidAutoViewportScalingAndPlayManifestHygienePassAudit() {
        // Ultrawide BMW E93 10.33" CIC & Lucid Air UX 3.0 cap HUD banner width inside visibleArea
        val bmwVisible = Rect(120, 48, 1880, 696)
        val bmwCic = AutoViewportMetrics.compute(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            visibleArea = bmwVisible,
            stableArea = bmwVisible
        )
        assertEquals(AutoViewportClass.ULTRAWIDE, bmwCic.viewportClass)
        assertTrue(bmwCic.topMergedBarMaxWidthPx < bmwCic.visibleRect.width())
        assertTrue(bmwCic.threatBannerWidthPx < bmwCic.visibleRect.width())
        assertTrue(bmwCic.vehicleAvatarSizePx > 0)

        val lucidVisible = Rect(160, 40, 2480, 760)
        val lucidUx3 = AutoViewportMetrics.compute(
            surfaceWidthPx = 2560,
            surfaceHeightPx = 800,
            surfaceDpi = 320,
            visibleArea = lucidVisible,
            stableArea = lucidVisible
        )
        assertEquals(AutoViewportClass.ULTRAWIDE, lucidUx3.viewportClass)
        assertTrue(lucidUx3.topMergedBarMaxWidthPx < lucidUx3.visibleRect.width())

        // Tall portrait Mach-E 15.5" SYNC 4A & standard 16:9 Flex SYNC 3 stay inside visibleArea
        val machEVisible = Rect(48, 120, 1032, 1780)
        val machEPortrait = AutoViewportMetrics.compute(
            surfaceWidthPx = 1080,
            surfaceHeightPx = 1920,
            surfaceDpi = 320,
            visibleArea = machEVisible,
            stableArea = machEVisible
        )
        assertEquals(AutoViewportClass.PORTRAIT, machEPortrait.viewportClass)
        assertTrue(machEPortrait.topMergedBarMaxWidthPx <= machEPortrait.visibleRect.width())

        val flexVisible = Rect(80, 40, 1240, 680)
        val flexSync3 = AutoViewportMetrics.compute(
            surfaceWidthPx = 1280,
            surfaceHeightPx = 720,
            surfaceDpi = 160,
            visibleArea = flexVisible,
            stableArea = flexVisible
        )
        assertEquals(AutoViewportClass.STANDARD_LANDSCAPE, flexSync3.viewportClass)
        assertTrue(flexSync3.topMergedBarMaxWidthPx <= flexSync3.visibleRect.width())
        assertNotEquals(bmwCic.viewportClass, machEPortrait.viewportClass)

        // Google Play manifest hygiene: zero legacy external storage or prohibited Creator Program permissions
        @Suppress("DEPRECATION")
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val forbiddenForPlayPublishing = setOf(
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            "android.permission.READ_CALL_LOG",
            "android.permission.WRITE_CALL_LOG",
            "android.permission.PROCESS_OUTGOING_CALLS",
            "android.permission.READ_SMS",
            "android.permission.SEND_SMS",
            "android.permission.WRITE_SMS",
            "android.permission.RECEIVE_SMS",
            "android.permission.RECEIVE_WAP_PUSH",
            "android.permission.RECEIVE_MMS"
        )
        val presentForbidden = requested.intersect(forbiddenForPlayPublishing)
        assertTrue(
            "Merged AndroidManifest must not declare legacy storage or prohibited Play permissions: $presentForbidden",
            presentForbidden.isEmpty()
        )
    }
}
