package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.RadarNavScreen
import com.example.auto.TopRightAlertHudView
import com.example.db.RadarAlertDatabase
import com.example.overlays.MachEVehicleDrawable
import com.example.overlays.WzSabreMarkerDrawables
import com.example.service.RouteBreadcrumbRepository
import com.example.service.TunnelDeadReckoningEngine
import com.example.service.WzSabreBannerManager
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleStripeStyle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TelemetryAvatarAndWzSabreAlertsTest {

    private lateinit var ctx: Application
    private lateinit var db: RadarAlertDatabase
    private lateinit var breadcrumbRepo: RouteBreadcrumbRepository

    @Before
    fun setup() {
        ctx = ApplicationProvider.getApplicationContext()
        db = RadarAlertDatabase.createInMemoryForTest(ctx)
        breadcrumbRepo = RouteBreadcrumbRepository(db.routeBreadcrumbDao())
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.NO_FIX)
        MachEVehicleDrawable.clearCache()
        WzSabreMarkerDrawables.clearCache()
    }

    @After
    fun tearDown() {
        db.close()
        MachEVehicleDrawable.clearCache()
        WzSabreMarkerDrawables.clearCache()
        RadarAppState.resetSessionLifecycleForTest()
    }

    private fun makeLocation(
        lat: Double,
        lng: Double,
        speedMps: Float = 25f,
        bearingDeg: Float = 0f,
        accuracyMeters: Float = 8f,
        timeMs: Long = 1_000_000L
    ): Location = Location("gps").apply {
        latitude = lat
        longitude = lng
        speed = speedMps
        bearing = bearingDeg
        accuracy = accuracyMeters
        time = timeMs
    }

    private fun bitmapChecksum(bitmap: Bitmap): Long {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var hash = 1125899906842597L
        for (p in pixels) {
            hash = 31L * hash + p.toLong()
        }
        return hash
    }

    private fun hasVisibleNonTransparentPixels(bitmap: Bitmap): Boolean {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.any { (it ushr 24) > 0 }
    }

    // ── 1. Continuous Breadcrumb Gap-Filling ("Connect the Dots") ──

    @Test
    fun `breadcrumbs bridge brief intra-trip gaps under 120s and 1_5 miles continuously including dead-reckoned points`() =
        runBlocking {
            val baseTime = 1_700_000_000_000L
            // Initial anchor at (37.7749, -122.4194)
            assertFalse(
                breadcrumbRepo.recordLocation(
                    location = makeLocation(37.7749, -122.4194, timeMs = baseTime),
                    speedMph = 55.0,
                    tripSessionId = "trip-A",
                    nowMs = baseTime
                )
            )

            // 45s later, ~750m north (under 120s and under 1.5 mi) — should connect seamlessly via subdivided segments
            val pt2Lat = 37.78165
            assertTrue(
                breadcrumbRepo.recordLocation(
                    location = makeLocation(pt2Lat, -122.4194, timeMs = baseTime + 45_000L),
                    speedMph = 55.0,
                    tripSessionId = "trip-A",
                    nowMs = baseTime + 45_000L
                )
            )

            // Dead-reckoned tunnel point with poor accuracy (> 55m) should STILL record when isDeadReckoned = true
            val pt3Lat = 37.7832
            assertTrue(
                breadcrumbRepo.recordLocation(
                    location = makeLocation(pt3Lat, -122.4194, accuracyMeters = 120f, timeMs = baseTime + 55_000L),
                    speedMph = 50.0,
                    tripSessionId = "trip-A",
                    nowMs = baseTime + 55_000L,
                    isDeadReckoned = true
                )
            )

            val saved = breadcrumbRepo.getBreadcrumbsSince(baseTime - 1_000L).sortedBy { it.id }
            assertTrue("Expected subdivided connected hops across 750m gap + DR point", saved.size >= 4)

            // Verify unbroken endpoint chaining: each segment's start matches previous segment's end
            for (i in 1 until saved.size) {
                assertEquals(saved[i - 1].endLat, saved[i].startLat, 1e-6)
                assertEquals(saved[i - 1].endLng, saved[i].startLng, 1e-6)
            }
            assertEquals(37.7749, saved.first().startLat, 1e-6)
            assertEquals(pt3Lat, saved.last().endLat, 1e-6)
        }

    @Test
    fun `breadcrumbs start a fresh segment across different trip sessions or gaps at or above 120s or 1_5 miles`() =
        runBlocking {
            val baseTime = 1_700_000_000_000L

            assertFalse(
                RouteBreadcrumbRepository.shouldConnectGap(
                    previousTripSessionId = "trip-1",
                    currentTripSessionId = "trip-2",
                    elapsedMs = 10_000L,
                    distanceMeters = 100.0
                )
            )
            assertFalse(
                RouteBreadcrumbRepository.shouldConnectGap(
                    previousTripSessionId = "trip-1",
                    currentTripSessionId = "trip-1",
                    elapsedMs = RouteBreadcrumbRepository.MAX_GAP_DURATION_MS,
                    distanceMeters = 200.0
                )
            )
            assertFalse(
                RouteBreadcrumbRepository.shouldConnectGap(
                    previousTripSessionId = "trip-1",
                    currentTripSessionId = "trip-1",
                    elapsedMs = 30_000L,
                    distanceMeters = RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS
                )
            )

            // Anchor in trip-1
            breadcrumbRepo.recordLocation(
                location = makeLocation(37.7749, -122.4194, timeMs = baseTime),
                speedMph = 45.0,
                tripSessionId = "trip-1",
                nowMs = baseTime
            )
            // Switch to trip-2 10s later -> resets anchor instead of bridging
            assertFalse(
                breadcrumbRepo.recordLocation(
                    location = makeLocation(37.7760, -122.4194, timeMs = baseTime + 10_000L),
                    speedMph = 45.0,
                    tripSessionId = "trip-2",
                    nowMs = baseTime + 10_000L
                )
            )
            assertEquals(0, breadcrumbRepo.getBreadcrumbsSince(baseTime - 1_000L).size)

            // Exceed 120s gap within trip-2 -> resets anchor instead of bridging
            assertFalse(
                breadcrumbRepo.recordLocation(
                    location = makeLocation(37.7775, -122.4194, timeMs = baseTime + 135_000L),
                    speedMph = 45.0,
                    tripSessionId = "trip-2",
                    nowMs = baseTime + 135_000L
                )
            )
            assertEquals(0, breadcrumbRepo.getBreadcrumbsSince(baseTime - 1_000L).size)

            // Next point 5s later within trip-2 connects cleanly from the reset anchor
            assertTrue(
                breadcrumbRepo.recordLocation(
                    location = makeLocation(37.7785, -122.4194, timeMs = baseTime + 140_000L),
                    speedMph = 45.0,
                    tripSessionId = "trip-2",
                    nowMs = baseTime + 140_000L
                )
            )
            val rows = breadcrumbRepo.getBreadcrumbsSince(baseTime - 1_000L)
            assertEquals(1, rows.size)
            assertEquals(37.7775, rows.first().startLat, 1e-6)
        }

    // ── 2. Tunnel & GPS-Dropout Dead Reckoning ──

    @Test
    fun `dead reckoning snaps to route polyline, rotates heading around tunnel turn, uses CarHardware speed, and caps at 1_5 miles`() {
        val engine = TunnelDeadReckoningEngine()
        val t0 = 5_000_000L

        // L-shaped tunnel route: 100m North then 3000m East
        val p0 = LatLngPoint(37.7700, -122.4200)
        val p1 = TunnelDeadReckoningEngine.projectForward(p0.lat, p0.lng, bearingDeg = 0.0, distanceMeters = 100.0)
        val p2 = TunnelDeadReckoningEngine.projectForward(p1.lat, p1.lng, bearingDeg = 90.0, distanceMeters = 3_000.0)
        val route = listOf(p0, p1, p2)
        val tunnelCtx = TunnelDeadReckoningEngine.DeadReckoningContext(isInTomTomTunnel = true)

        engine.onLiveGnssFix(makeLocation(p0.lat, p0.lng, speedMps = 20f, bearingDeg = 0f, timeMs = t0), nowMs = t0)
        // Before 1.5s stale threshold, DR should not trigger
        assertNull(engine.tick(nowMs = t0 + 1_500L, activeRoutePoints = route, context = tunnelCtx))

        // During 4-second hold grace period (t0 + 1.5s .. t0 + 5.5s), marker stays frozen at p0
        val holdTick = engine.tick(nowMs = t0 + 3_000L, activeRoutePoints = route, context = tunnelCtx)
        assertNotNull(holdTick)
        assertTrue(holdTick!!.state.isHoldingGracePeriod)
        assertFalse(holdTick.state.isActive)
        assertEquals(p0.lat, holdTick.location.latitude, 1e-6)
        assertEquals(p0.lng, holdTick.location.longitude, 1e-6)

        // Supply fresh CarHardware speed (30 m/s) after 4s hold expires -> takes priority over GNSS steady speed (20 m/s)
        engine.onCarHardwareSpeed(30.0, nowMs = t0 + 5_500L)
        val firstDr = engine.tick(nowMs = t0 + 5_600L, activeRoutePoints = route, context = tunnelCtx)
        assertNotNull(firstDr)
        assertTrue(firstDr!!.state.isActive)
        assertTrue(firstDr.state.isRouteSnapped)
        assertEquals("CarHardware", firstDr.state.speedSource)
        assertEquals(30.0, firstDr.state.speedMps, 0.01)
        assertTrue(firstDr.location.bearing < 15f || firstDr.location.bearing > 345f)

        // Advance 3 more seconds (90m more -> 120m total): rounds the 100m corner onto Eastbound segment (~90°)
        var turnTick = firstDr
        for (stepSec in 1..3) {
            val ts = t0 + 5_600L + stepSec * 1_000L
            engine.onCarHardwareSpeed(30.0, nowMs = ts)
            turnTick = engine.tick(nowMs = ts, activeRoutePoints = route, context = tunnelCtx)!!
        }
        assertTrue(
            "Expected bearing aligned to Eastbound tunnel turn (~90°), got ${turnTick.location.bearing}",
            abs(turnTick.location.bearing - 90f) < 5f
        )

        // Advance repeatedly until 1.5-mile cap (2414.016m) is reached
        var now = t0 + 9_600L
        var lastTick = turnTick
        while (now <= t0 + 110_000L) {
            engine.onCarHardwareSpeed(30.0, nowMs = now)
            lastTick = engine.tick(nowMs = now, activeRoutePoints = route, context = tunnelCtx)!!
            now += 1_000L
        }
        assertTrue("Expected dead reckoning to cap at 1.5 miles", lastTick.state.isCapped)
        assertEquals(
            TunnelDeadReckoningEngine.MAX_DISTANCE_METERS,
            lastTick.state.imputedDistanceMeters,
            1.0
        )
    }

    @Test
    fun `dead reckoning free-drives along last heading with steady speed fallback and smoothly reconciles over 400ms on GNSS recovery`() {
        val engine = TunnelDeadReckoningEngine()
        val t0 = 8_000_000L
        val startLat = 34.0500
        val startLng = -118.2500

        engine.onLiveGnssFix(makeLocation(startLat, startLng, speedMps = 25f, bearingDeg = 90f, timeMs = t0), nowMs = t0)

        // Feed active road vibration linear accel samples confirming sustained vehicle movement
        engine.onLinearAccelerationSample(0.4, 0.9, 0.2, nowMs = t0 + 5_000L)
        engine.onLinearAccelerationSample(-0.3, 0.2, 0.5, nowMs = t0 + 5_300L)
        engine.onLinearAccelerationSample(0.5, 1.1, -0.2, nowMs = t0 + 5_600L)

        // After 4s hold + active IMU motion with no CarHardware speed -> falls back to Last Steady Speed
        val drTick = engine.tick(nowMs = t0 + 5_700L, activeRoutePoints = emptyList())
        assertNotNull(drTick)
        assertTrue(drTick!!.state.isActive)
        assertFalse(drTick.state.isRouteSnapped)
        assertEquals("Last Steady Speed", drTick.state.speedSource)
        assertTrue("Expected eastward movement in free-drive DR", drTick.location.longitude > startLng)
        val drLng = drTick.location.longitude

        // GNSS recovers slightly further East at t0 + 6_700ms
        val recoveryLng = drLng + 0.0020
        val recState = engine.onLiveGnssFix(
            makeLocation(startLat, recoveryLng, speedMps = 25f, bearingDeg = 90f, timeMs = t0 + 6_700L),
            nowMs = t0 + 6_700L
        )
        assertFalse(recState.isActive)
        assertTrue(recState.isReconciling)
        assertTrue(engine.isReconciling())

        // Halfway through 400ms blend -> smoothly between DR position and live GNSS fix
        val midSample = engine.sampleReconciliation(nowMs = t0 + 6_900L)
        assertNotNull(midSample)
        assertTrue(midSample!!.state.isReconciling)
        assertTrue(midSample.location.longitude > drLng && midSample.location.longitude < recoveryLng)

        // At 400ms -> snaps cleanly to live GNSS target and exits reconciliation
        val endSample = engine.sampleReconciliation(nowMs = t0 + 7_100L)
        assertNotNull(endSample)
        assertFalse(endSample!!.state.isReconciling)
        assertEquals(recoveryLng, endSample.location.longitude, 1e-6)
        assertFalse(engine.isReconciling())
    }

    // ── 3. Vehicle & Color/Stripe Avatar Gallery (Phone Settings ONLY) & Shared Map Puck ──

    @Test
    fun `vehicle avatar renderer supports all 4 Ford models, 10 factory paint colors, Mustang-only stripes, 150 percent scale, and DR badge`() {
        assertEquals(4, VehicleAvatarModel.entries.size)
        assertEquals(10, VehiclePaintColor.entries.size)
        assertTrue(VehiclePaintColor.entries.contains(VehiclePaintColor.GRABBER_YELLOW))
        assertTrue(VehiclePaintColor.entries.contains(VehiclePaintColor.GRABBER_BLUE))
        assertEquals(156f, MachEVehicleDrawable.DEFAULT_SIZE_DP, 0.01f)

        // Racing stripes allowed strictly on Mach-E and Mustang; Explorer & Bronco normalize to NONE
        assertTrue(VehicleAvatarModel.MACH_E.supportsStripes)
        assertTrue(VehicleAvatarModel.MUSTANG.supportsStripes)
        assertFalse(VehicleAvatarModel.EXPLORER.supportsStripes)
        assertFalse(VehicleAvatarModel.BRONCO.supportsStripes)

        assertEquals(
            VehicleStripeStyle.BLUE,
            VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.MACH_E, VehicleStripeStyle.BLUE)
        )
        assertEquals(
            VehicleStripeStyle.GOLD,
            VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.MUSTANG, VehicleStripeStyle.GOLD)
        )
        assertEquals(
            VehicleStripeStyle.NONE,
            VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.EXPLORER, VehicleStripeStyle.BLUE)
        )
        assertEquals(
            VehicleStripeStyle.NONE,
            VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.BRONCO, VehicleStripeStyle.GOLD)
        )

        // Updating RadarAppState settings normalizes disallowed stripes when switching to Bronco
        RadarAppState.updateSettings(
            RadarHudSettings(
                vehicleAvatarModel = VehicleAvatarModel.BRONCO,
                vehiclePaintColor = VehiclePaintColor.GRABBER_BLUE,
                vehicleStripeStyle = VehicleStripeStyle.GOLD
            )
        )
        assertEquals(VehicleStripeStyle.NONE, RadarAppState.settings.value.vehicleStripeStyle)
        assertEquals(VehiclePaintColor.GRABBER_BLUE, RadarAppState.settings.value.vehiclePaintColor)

        // All 4 models produce distinct non-empty bitmaps
        val modelHashes = VehicleAvatarModel.entries.map { model ->
            val bmp = MachEVehicleDrawable.createBitmap(
                sizePx = 128,
                headlightsOn = true,
                model = model,
                paintColor = VehiclePaintColor.VELOCITY_BLUE
            )
            assertTrue("Model $model bitmap should be non-empty", hasVisibleNonTransparentPixels(bmp))
            bitmapChecksum(bmp)
        }.toSet()
        assertEquals("All 4 Ford vehicle models must render distinct silhouettes", 4, modelHashes.size)

        // All 10 paint colors produce distinct bitmaps
        val colorHashes = VehiclePaintColor.entries.map { color ->
            val bmp = MachEVehicleDrawable.createBitmap(
                sizePx = 128,
                headlightsOn = false,
                model = VehicleAvatarModel.MACH_E,
                paintColor = color
            )
            bitmapChecksum(bmp)
        }.toSet()
        assertEquals("All 10 factory paint colors must render distinct bitmaps", 10, colorHashes.size)

        // Stripes (White + Blue Stripes and Black + Gold Stripes) and DR badge produce distinct visuals
        val plainWhiteMachE = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = true,
            model = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            stripeStyle = VehicleStripeStyle.NONE,
            isDeadReckoning = false
        )
        val whiteBlueStripedMachE = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = true,
            model = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            stripeStyle = VehicleStripeStyle.BLUE,
            isDeadReckoning = false
        )
        val blackGoldStripedMustang = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = true,
            model = VehicleAvatarModel.MUSTANG,
            paintColor = VehiclePaintColor.SHADOW_BLACK,
            stripeStyle = VehicleStripeStyle.GOLD,
            isDeadReckoning = false
        )
        val drMachE = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = true,
            model = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            stripeStyle = VehicleStripeStyle.NONE,
            isDeadReckoning = true
        )
        assertNotEquals("White + Blue racing stripes must alter rendered Mach-E bitmap", bitmapChecksum(plainWhiteMachE), bitmapChecksum(whiteBlueStripedMachE))
        assertTrue("Black + Gold striped Mustang must render visible pixels", hasVisibleNonTransparentPixels(blackGoldStripedMustang))
        assertNotEquals("Dead reckoning DR badge + dimmed halo must alter rendered bitmap", bitmapChecksum(plainWhiteMachE), bitmapChecksum(drMachE))
    }

    @Test
    fun `Mach-E racing stripes render strictly on front hood and rear liftgate without crossing the roof while Mustang retains full roof stripes`() {
        val size = 200
        val plainMachE = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            model = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            stripeStyle = VehicleStripeStyle.NONE
        )
        val stripedMachE = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            model = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            stripeStyle = VehicleStripeStyle.BLUE
        )

        val leftStripeX = (size * 0.453f).toInt()
        val rightStripeX = (size * 0.547f).toInt()
        val frontHoodY = (size * 0.27f).toInt()
        val rearLiftgateY = (size * 0.86f).toInt()

        // Mach-E front hood and rear liftgate MUST reflect the racing stripes
        assertNotEquals(
            "Mach-E front hood left stripe must render",
            plainMachE.getPixel(leftStripeX, frontHoodY),
            stripedMachE.getPixel(leftStripeX, frontHoodY)
        )
        assertNotEquals(
            "Mach-E front hood right stripe must render",
            plainMachE.getPixel(rightStripeX, frontHoodY),
            stripedMachE.getPixel(rightStripeX, frontHoodY)
        )
        assertNotEquals(
            "Mach-E rear liftgate left stripe must render",
            plainMachE.getPixel(leftStripeX, rearLiftgateY),
            stripedMachE.getPixel(leftStripeX, rearLiftgateY)
        )
        assertNotEquals(
            "Mach-E rear liftgate right stripe must render",
            plainMachE.getPixel(rightStripeX, rearLiftgateY),
            stripedMachE.getPixel(rightStripeX, rearLiftgateY)
        )

        // Mach-E panoramic roof panel MUST have zero stripe pixels crossing it
        val roofStartY = (size * 0.48f).toInt()
        val roofEndY = (size * 0.72f).toInt()
        val roofStartX = (size * 0.40f).toInt()
        val roofEndX = (size * 0.60f).toInt()
        for (y in roofStartY..roofEndY) {
            for (x in roofStartX..roofEndX) {
                assertEquals(
                    "Mach-E roof pixel ($x, $y) must not be altered by racing stripes",
                    plainMachE.getPixel(x, y),
                    stripedMachE.getPixel(x, y)
                )
            }
        }

        // Standard Mustang coupe MUST preserve its existing over-the-top roof stripe geometry
        val plainMustang = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            model = VehicleAvatarModel.MUSTANG,
            paintColor = VehiclePaintColor.SHADOW_BLACK,
            stripeStyle = VehicleStripeStyle.NONE
        )
        val stripedMustang = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            model = VehicleAvatarModel.MUSTANG,
            paintColor = VehiclePaintColor.SHADOW_BLACK,
            stripeStyle = VehicleStripeStyle.GOLD
        )
        val mustangRoofY = (size * 0.60f).toInt()
        assertNotEquals(
            "Mustang coupe left roof stripe must remain intact",
            plainMustang.getPixel(leftStripeX, mustangRoofY),
            stripedMustang.getPixel(leftStripeX, mustangRoofY)
        )
        assertNotEquals(
            "Mustang coupe right roof stripe must remain intact",
            plainMustang.getPixel(rightStripeX, mustangRoofY),
            stripedMustang.getPixel(rightStripeX, mustangRoofY)
        )
    }

    @Test
    fun `vehicle avatar gallery is strictly confined to phone settings and absent from Android Auto settings screens`() {
        val projectRoot = File(System.getProperty("user.dir") ?: ".")
        val autoDir = if (File(projectRoot, "src/main/java/com/example/auto").exists()) {
            File(projectRoot, "src/main/java/com/example/auto")
        } else {
            File(projectRoot, "app/src/main/java/com/example/auto")
        }
        val phoneSettings = if (File(projectRoot, "src/main/java/com/example/phone/SettingsScreen.kt").exists()) {
            File(projectRoot, "src/main/java/com/example/phone/SettingsScreen.kt")
        } else {
            File(projectRoot, "app/src/main/java/com/example/phone/SettingsScreen.kt")
        }

        assertTrue("Phone SettingsScreen.kt must exist", phoneSettings.exists())
        assertTrue(
            "Phone SettingsScreen must host VehicleAvatarGalleryCard",
            phoneSettings.readText().contains("VehicleAvatarGalleryCard")
        )

        val autoSettingsFiles = autoDir.listFiles { file ->
            file.name.contains("Settings", ignoreCase = true) && file.extension == "kt"
        }.orEmpty()
        assertTrue("Expected Android Auto settings files to exist", autoSettingsFiles.isNotEmpty())
        autoSettingsFiles.forEach { file ->
            val content = file.readText()
            assertFalse(
                "Android Auto settings file ${file.name} must NOT expose VehicleAvatarGalleryCard",
                content.contains("VehicleAvatarGalleryCard")
            )
            assertFalse(
                "Android Auto settings file ${file.name} must NOT expose VehiclePaintColor picker",
                content.contains("VehiclePaintColor")
            )
        }
    }

    // ── 4. Map-Pinned WzSabre Hazard & Police/Speed-Trap Markers ──

    @Test
    fun `WzSabre marker drawables map police and speed traps to Police Siren and hazards to Warning Triangle`() {
        assertEquals(
            WzSabreMarkerDrawables.MarkerVisualKind.POLICE_SIREN,
            WzSabreMarkerDrawables.visualKindFor(SabreAlertType.POLICE)
        )
        assertEquals(
            WzSabreMarkerDrawables.MarkerVisualKind.POLICE_SIREN,
            WzSabreMarkerDrawables.visualKindFor(SabreAlertType.SPEED_TRAP)
        )
        assertEquals(
            WzSabreMarkerDrawables.MarkerVisualKind.WARNING_TRIANGLE,
            WzSabreMarkerDrawables.visualKindFor(SabreAlertType.HAZARD)
        )
        assertEquals(
            WzSabreMarkerDrawables.MarkerVisualKind.WARNING_TRIANGLE,
            WzSabreMarkerDrawables.visualKindFor(SabreAlertType.CONSTRUCTION)
        )
        assertEquals(
            WzSabreMarkerDrawables.MarkerVisualKind.WARNING_TRIANGLE,
            WzSabreMarkerDrawables.visualKindFor(SabreAlertType.ACCIDENT)
        )

        val policeDrawable = WzSabreMarkerDrawables.createMarkerDrawable(ctx, SabreAlertType.POLICE) as BitmapDrawable
        val hazardDrawable = WzSabreMarkerDrawables.createMarkerDrawable(ctx, SabreAlertType.HAZARD) as BitmapDrawable

        assertTrue(hasVisibleNonTransparentPixels(policeDrawable.bitmap))
        assertTrue(hasVisibleNonTransparentPixels(hazardDrawable.bitmap))
        assertNotEquals(
            "Police siren and warning triangle markers must be visually distinct",
            bitmapChecksum(policeDrawable.bitmap),
            bitmapChecksum(hazardDrawable.bitmap)
        )
    }

    // ── 5. Persistent WzSabre Banners, Feet Countdown, Tap Promotion, Pass Clearing & Locked Top HUD Height ──

    @Test
    fun `WzSabre banner manager formats feet with commas, keeps both silent hazards and police persistent, promotes next on tap, and clears after passing`() {
        // Comma-formatted feet countdown even at >= 1 mile
        assertEquals("5,280 ft", WzSabreBannerManager.formatDistanceFeet(1_609.344))
        assertEquals("420 ft", WzSabreBannerManager.formatDistanceFeetFromInt(420))
        assertEquals("10,560 ft", WzSabreBannerManager.formatDistanceFeet(3_218.688))

        val carLat = 37.7700
        val carLng = -122.4200
        val carHeading = 0.0 // Heading due North

        // Alert 1: Hazard 500m ahead (~1,640 ft) — silent hazard alert
        val hazardPt = TunnelDeadReckoningEngine.projectForward(carLat, carLng, 0.0, 500.0)
        val hazardAlert = RoadAlert(
            id = "wz-hazard-1",
            type = SabreAlertType.HAZARD,
            label = "Road Hazard",
            description = "Object on road",
            lat = hazardPt.lat,
            lng = hazardPt.lng,
            timestampSec = 1_700_000_000L,
            roadName = "I-280 N"
        )

        // Alert 2: Police 1,609.344m ahead (5,280 ft) — non-silent police alert
        val policePt = TunnelDeadReckoningEngine.projectForward(carLat, carLng, 0.0, 1_609.344)
        val policeAlert = RoadAlert(
            id = "wz-police-2",
            type = SabreAlertType.POLICE,
            label = "Police Reported",
            description = "Hidden police",
            lat = policePt.lat,
            lng = policePt.lng,
            timestampSec = 1_700_000_000L,
            roadName = "I-280 N"
        )

        // Alert 3: Already passed (100m / ~328 ft directly behind vehicle -> bearing delta 180° > 100° & > 150 ft)
        val passedPt = TunnelDeadReckoningEngine.projectForward(carLat, carLng, 180.0, 100.0)
        val passedAlert = RoadAlert(
            id = "wz-passed-3",
            type = SabreAlertType.SPEED_TRAP,
            label = "Speed Trap",
            description = "Passed trap",
            lat = passedPt.lat,
            lng = passedPt.lng,
            timestampSec = 1_700_000_000L,
            roadName = "I-280 N"
        )

        val settings = RadarHudSettings(
            silentLowLevelAlerts = true,
            muteAllAlertsUnderSpeedLimit = false
        )
        RadarAppState.updateSabreAlerts(
            raw = listOf(hazardAlert, policeAlert, passedAlert),
            filtered = listOf(hazardAlert, policeAlert, passedAlert),
            mode = FilterMode.CRUISE_CONE
        )

        val eval = WzSabreBannerManager.evaluateQueue(
            carLat = carLat,
            carLng = carLng,
            carHeadingDeg = carHeading,
            aheadAlerts = listOf(hazardAlert, policeAlert, passedAlert),
            dismissedIds = emptySet(),
            alertThresholdMiles = 2.0,
            speedMph = 70.0,
            speedLimitMph = 65,
            settings = settings,
            nowMs = 10_000L
        )

        // Passed alert detected and cleared
        assertTrue(eval.passedAlertIds.contains("wz-passed-3"))
        RadarAppState.markSabreAlertsPassed(eval.passedAlertIds)
        assertFalse(RadarAppState.filteredSabreAlerts.value.any { it.id == "wz-passed-3" })

        // Queue holds nearest (silent hazard) first, followed by police at 5,280 ft
        assertEquals(2, eval.queuedBanners.size)
        val firstBanner = eval.activeBanner!!
        assertEquals("wz-hazard-1", firstBanner.id)
        assertTrue(firstBanner.isSabreAlert)
        assertTrue(firstBanner.isSilent)
        assertTrue("Expected feet countdown in title: ${firstBanner.title}", firstBanner.title.contains("1,640 ft"))

        val secondBanner = eval.queuedBanners[1]
        assertEquals("wz-police-2", secondBanner.id)
        assertTrue(secondBanner.isSabreAlert)
        assertFalse(secondBanner.isSilent)
        assertTrue("Expected 5,280 ft countdown in title: ${secondBanner.title}", secondBanner.title.contains("5,280 ft"))

        // Publish queue into RadarAppState, then tap to dismiss -> removes marker and promotes Police banner immediately
        RadarAppState.updateActiveSabreBannerQueue(eval.queuedBanners)
        assertEquals("wz-hazard-1", RadarAppState.activePersistentSabreBanner.value?.id)

        val promoted = RadarAppState.dismissSabreAlertOnTap("wz-hazard-1", nowMs = 11_000L)
        assertNotNull(promoted)
        assertEquals("wz-police-2", promoted!!.id)
        assertEquals("wz-police-2", RadarAppState.activePersistentSabreBanner.value?.id)
        assertFalse(
            "Dismissed alert marker must be removed immediately from filteredSabreAlerts",
            RadarAppState.filteredSabreAlerts.value.any { it.id == "wz-hazard-1" }
        )

        // Tapping the remaining Police banner dismisses it and clears the persistent HUD slot
        val afterSecondTap = RadarAppState.dismissSabreAlertOnTap("wz-police-2", nowMs = 12_000L)
        assertNull(afterSecondTap)
        assertNull(RadarAppState.activePersistentSabreBanner.value)
        assertTrue(RadarAppState.filteredSabreAlerts.value.isEmpty())
    }

    @Test
    fun `TopRightAlertHudView preserves locked vertical height across silent hazard, police, and live feet countdown updates`() {
        // Locked top HUD bezel invariant unchanged
        val lockedMargins = RadarNavScreen.computeLockedTopHudMarginsPx(density = 1.0f)
        assertEquals(8, lockedMargins.top)

        val hudView = TopRightAlertHudView(ctx)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)

        val silentHazard = WzSabreBannerManager.buildBannerForAlert(
            alert = RoadAlert(
                id = "h1",
                type = SabreAlertType.HAZARD,
                label = "Road Hazard",
                description = "Debris ahead",
                lat = 37.78,
                lng = -122.42,
                timestampSec = 1_700_000_000L,
                roadName = "I-280"
            ),
            distanceMeters = 1_609.344,
            speedMph = 65.0,
            speedLimitMph = 65,
            settings = RadarHudSettings(silentLowLevelAlerts = true)
        )
        hudView.updateBanner(silentHazard, isNight = true)
        hudView.measure(widthSpec, heightSpec)
        val silentHeight = hudView.measuredHeight
        assertEquals("SILENT", hudView.badgeText)
        assertTrue(hudView.titleText.contains("5,280 ft"))

        val policeFar = WzSabreBannerManager.buildBannerForAlert(
            alert = RoadAlert(
                id = "p1",
                type = SabreAlertType.POLICE,
                label = "Police Reported",
                description = "Police ahead",
                lat = 37.78,
                lng = -122.42,
                timestampSec = 1_700_000_000L,
                roadName = "I-280"
            ),
            distanceMeters = 1_609.344,
            speedMph = 72.0,
            speedLimitMph = 65,
            settings = RadarHudSettings(silentLowLevelAlerts = true, muteAllAlertsUnderSpeedLimit = false)
        )
        hudView.updateBanner(policeFar, isNight = true)
        hudView.measure(widthSpec, heightSpec)
        val policeFarHeight = hudView.measuredHeight
        assertEquals("POLICE", hudView.badgeText)

        val policeNear = policeFar.copy(
            title = "Police Reported • 420 ft",
            distanceFeet = 420
        )
        hudView.updateBanner(policeNear, isNight = true)
        hudView.measure(widthSpec, heightSpec)
        val policeNearHeight = hudView.measuredHeight

        assertEquals(
            "Top HUD alert height must remain locked across live feet countdown updates",
            policeFarHeight,
            policeNearHeight
        )
        assertEquals(
            "Top HUD alert height must remain locked between silent hazard and police banners",
            silentHeight,
            policeFarHeight
        )
    }
}
