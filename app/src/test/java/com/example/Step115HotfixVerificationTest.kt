package com.example

import android.graphics.Color
import com.example.auto.CarMapOverlayRenderer
import com.example.overlays.MachEVehicleDrawable
import com.example.service.RouteBreadcrumbRepository
import com.example.service.TelemetryGaugeTracker
import com.example.state.MysteryAnimationFrame
import com.example.state.MysteryVehicleVariant
import com.example.state.RadarBand
import com.example.state.ReactiveAlertHaloMode
import com.example.state.ReactiveAlertHaloStage
import com.example.state.ReactiveAvatarEffectsState
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.uniden.BlePacketLogger
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Step115HotfixVerificationTest {

    @After
    fun tearDown() {
        MachEVehicleDrawable.clearCache()
    }

    @Test
    fun `r8w tx flag 120ms stagger and 6EB675AB multi bogey csv slots`() {
        assertTrue(UnidenPacketParser.UNIDEN_R8W_EXPERIMENTAL_TX_ENABLED)
        assertEquals(120L, UnidenR8BleManager.R8W_FALLBACK_TX_STAGGER_MS)

        val muteCmds = UnidenPacketParser.buildMuteCommandsForProfile("R8w Native GATT (6EB675AB)")
        val unmuteCmds = UnidenPacketParser.buildUnmuteCommandsForProfile("R8w Native GATT (6EB675AB)")
        assertEquals(2, muteCmds.size)
        assertEquals(2, unmuteCmds.size)

        val multiCsv = "1,00,Ka,6,85,34.7120&1,00,K,4,50,24.1500&1,00,X,2,25,10.5250&0"
        val parsed = UnidenPacketParser.parseAsciiCsvAlertPacket(multiCsv.toByteArray(Charsets.US_ASCII))
        assertTrue(parsed is UnidenPacketParser.ParsedR8Packet.Alert)
        val alertPacket = parsed as UnidenPacketParser.ParsedR8Packet.Alert
        assertEquals(3, alertPacket.allAlerts.size)
        assertEquals(RadarBand.KA, alertPacket.allAlerts[0].band)
        assertEquals(RadarBand.K, alertPacket.allAlerts[1].band)
        assertEquals(RadarBand.X, alertPacket.allAlerts[2].band)

        val bogeys = alertPacket.allAlerts.mapIndexed { idx, a ->
            com.example.state.Bogey(
                id = a.id,
                band = a.band,
                frequencyMhz = a.frequencyMhz,
                signalStrength = a.signalBars,
                direction = a.direction,
                isPriority = idx == 0,
                isMuted = a.isMuted
            )
        }
        val summary = BlePacketLogger.formatMultiBogeySummary(
            protoTag = "R8w CSV",
            bogeys = bogeys,
            rawStrengths = alertPacket.allRawStrengths
        )
        assertTrue("Expected multi-bogey slot summary, got: $summary", summary.contains("#2"))
        assertTrue("Expected slot #3 in summary, got: $summary", summary.contains("#3"))
    }

    @Test
    fun `urban canyon altimeter damping attenuates degraded accuracy and low speed spikes`() {
        // 1. GPS-only path: degraded horizontal accuracy (> 8.0m) uses 0.04 alpha
        val gpsTracker = TelemetryGaugeTracker()
        gpsTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = 100.0,
            hasAccuracy = true,
            accuracyMeters = 4.0f,
            nowMs = 1_000L,
            speedMph = 35.0
        )
        val dampedGpsState = gpsTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = 104.0,
            hasAccuracy = true,
            accuracyMeters = 12.0f,
            nowMs = 2_000L,
            speedMph = 35.0
        )
        // 100.0 + (104.0 - 100.0) * 0.04 = 100.16 m
        assertEquals(100.16, dampedGpsState.currentAltitudeMeters ?: 0.0, 0.02)

        // 2. Baro + low-speed crawling (< 5 mph): 4.5m jump gate rejects 5.0m spike, 0.005 anchor damps small shift
        val baroTracker = TelemetryGaugeTracker()
        baroTracker.onBarometricPressureSample(pressureHpa = 1013.25f, nowMs = 1_000L)
        baroTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = 200.0,
            hasAccuracy = true,
            accuracyMeters = 4.0f,
            nowMs = 1_100L,
            speedMph = 25.0
        )
        // Stopped/crawling 5.0m single-sample spike (> 4.5m gate) must be gated out
        val gatedLowSpeed = baroTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = 205.0,
            hasAccuracy = true,
            accuracyMeters = 5.0f,
            nowMs = 2_100L,
            speedMph = 2.0
        )
        assertEquals(200.0, gatedLowSpeed.currentAltitudeMeters ?: 0.0, 0.05)

        // Small 2.0m shift under low-speed crawling damps via 0.005 alpha -> 200.01 m
        val dampedBaroAnchor = baroTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = 202.0,
            hasAccuracy = true,
            accuracyMeters = 5.0f,
            nowMs = 3_100L,
            speedMph = 2.0
        )
        assertEquals(200.01, dampedBaroAnchor.currentAltitudeMeters ?: 0.0, 0.02)
    }

    @Test
    fun `zero idle night shimmer across MachE Mystery renderers and immediate NONE halo reset`() {
        assertEquals(listOf(ReactiveAlertHaloMode.OFF, ReactiveAlertHaloMode.ALERT_PULSE), ReactiveAlertHaloMode.entries)
        assertEquals(ReactiveAlertHaloMode.ALERT_PULSE, ReactiveAlertHaloMode.fromStorageName("NIGHT_GLOW_AND_ALERT"))
        assertEquals(ReactiveAlertHaloMode.ALERT_PULSE, ReactiveAlertHaloMode.fromStorageName("Night Glow + Alert"))

        val haloEnabledAppearance = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MACH_E,
            reactiveAlertHaloMode = ReactiveAlertHaloMode.ALERT_PULSE
        )
        val idleEffects = ReactiveAvatarEffectsState.resolve(
            appearance = haloEnabledAppearance,
            speedMph = 65.0,
            longitudinalG = 0f,
            hasLiveBogeyOrPoliceAlert = false,
            headlightsOn = true,
            rawPhaseTick = 0
        )
        assertEquals(ReactiveAlertHaloStage.NONE, idleEffects.alertHaloStage)

        val size = 200
        MachEVehicleDrawable.clearCache()
        val machENightIdle = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = true,
            model = VehicleAvatarModel.MACH_E,
            isDeadReckoning = false,
            appearance = haloEnabledAppearance,
            reactiveEffects = idleEffects
        )
        // Side-margin outside body silhouette must be completely transparent (no idle light-cyan oval)
        assertEquals(0, Color.alpha(machENightIdle.getPixel((size * 0.16f).toInt(), (size * 0.50f).toInt())))

        val batmobileNightIdle = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = true,
            model = VehicleAvatarModel.MYSTERY,
            isDeadReckoning = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.MYSTERY,
                mysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE,
                reactiveAlertHaloMode = ReactiveAlertHaloMode.ALERT_PULSE
            ),
            mysteryAnimationFrame = MysteryAnimationFrame.STATIC
        )
        assertEquals(0, Color.alpha(batmobileNightIdle.getPixel((size * 0.16f).toInt(), (size * 0.50f).toInt())))

        val ufoNightIdle = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = true,
            model = VehicleAvatarModel.MYSTERY,
            isDeadReckoning = false,
            appearance = VehicleAvatarAppearance(
                model = VehicleAvatarModel.MYSTERY,
                mysteryVehicleVariant = MysteryVehicleVariant.UFO,
                reactiveAlertHaloMode = ReactiveAlertHaloMode.ALERT_PULSE
            ),
            mysteryAnimationFrame = MysteryAnimationFrame.STATIC
        )
        // Outer saucer margin (discRadius=0.375w -> left edge 0.125w) must have 0 alpha when idle
        assertEquals(0, Color.alpha(ufoNightIdle.getPixel((size * 0.06f).toInt(), (size * 0.52f).toInt())))
        assertFalse(ufoNightIdle.isRecycled)
    }

    @Test
    fun `satellite hybrid breadcrumb contrast casing alpha and 20m active route mask`() {
        assertEquals(20.0, RouteBreadcrumbRepository.ACTIVE_ROUTE_MASK_RADIUS_METERS, 0.001)
        assertEquals(20.0, CarMapOverlayRenderer.ACTIVE_ROUTE_BREADCRUMB_MASK_METERS, 0.001)
        assertEquals(192, Color.alpha(CarMapOverlayRenderer.BREADCRUMB_SATELLITE_CASING_COLOR_ARGB))
        assertEquals(204, Color.alpha(CarMapOverlayRenderer.breadcrumbColorForTier(1, isSatelliteOrHybrid = true)))
        assertEquals(1.9f + 0.7f, CarMapOverlayRenderer.breadcrumbWidthDpForTier(1, isSatelliteOrHybrid = true), 0.001f)
    }
}
