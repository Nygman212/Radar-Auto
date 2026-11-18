package com.example

import android.content.Context
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.HudSpeedRadarGaugeView
import com.example.service.SpeedLimitProvider
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.SpeedLimitEvaluator
import com.example.state.SpeedZone
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HudSpeedGaugeTest {

    @Test
    fun `evaluateSpeedZone applies exact 1mph over to 8 percent rounded up Orange and over 8 percent Red thresholds`() {
        // When limit is unavailable, speed remains NORMAL
        assertEquals(SpeedZone.NORMAL, SpeedLimitEvaluator.evaluateSpeedZone(85.0, null))
        assertEquals(SpeedZone.NORMAL, SpeedLimitEvaluator.evaluateSpeedZone(85.0, 0))

        // Limit 65 mph: 65*1.08 = 70.2 -> ceil = 71; Orange = 66..71, Red = 72+
        assertEquals(71, SpeedLimitEvaluator.orangeMaxMph(65))
        assertEquals(SpeedZone.NORMAL, SpeedLimitEvaluator.evaluateSpeedZone(65.0, 65))
        assertEquals(SpeedZone.WARNING_ORANGE, SpeedLimitEvaluator.evaluateSpeedZone(66.0, 65))
        assertEquals(SpeedZone.WARNING_ORANGE, SpeedLimitEvaluator.evaluateSpeedZone(70.0, 65))
        assertEquals(SpeedZone.WARNING_ORANGE, SpeedLimitEvaluator.evaluateSpeedZone(71.0, 65))
        assertEquals(SpeedZone.DANGER_RED, SpeedLimitEvaluator.evaluateSpeedZone(72.0, 65))

        // Limit 50 mph: 50*1.08 = 54.0 -> ceil = 54; Orange = 51..54, Red = 55+
        assertEquals(54, SpeedLimitEvaluator.orangeMaxMph(50))
        assertEquals(SpeedZone.NORMAL, SpeedLimitEvaluator.evaluateSpeedZone(50.0, 50))
        assertEquals(SpeedZone.WARNING_ORANGE, SpeedLimitEvaluator.evaluateSpeedZone(51.0, 50))
        assertEquals(SpeedZone.WARNING_ORANGE, SpeedLimitEvaluator.evaluateSpeedZone(54.0, 50))
        assertEquals(SpeedZone.DANGER_RED, SpeedLimitEvaluator.evaluateSpeedZone(55.0, 50))

        // Limit 55 mph: 55*1.08 = 59.4 -> ceil = 60; Orange = 56..60, Red = 61+
        assertEquals(60, SpeedLimitEvaluator.orangeMaxMph(55))
        assertEquals(SpeedZone.WARNING_ORANGE, SpeedLimitEvaluator.evaluateSpeedZone(56.0, 55))
        assertEquals(SpeedZone.WARNING_ORANGE, SpeedLimitEvaluator.evaluateSpeedZone(60.0, 55))
        assertEquals(SpeedZone.DANGER_RED, SpeedLimitEvaluator.evaluateSpeedZone(61.0, 55))
    }

    @Test
    fun `computeGaugeSnapshot calculates speed progress and radar alert intensity accurately`() {
        val kaAlert = UnidenAlert(
            id = "ka_1",
            band = RadarBand.KA,
            frequencyGhz = 34.720,
            signalBars = 6,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        val snap = SpeedLimitEvaluator.computeGaugeSnapshot(
            speedMph = 70.0,
            speedLimitMph = 65,
            activeRadar = kaAlert,
            unidenState = UnidenConnectionState.Connected("Uniden R8", "AA:BB:CC:DD:EE:FF", isMuted = false),
            isMuted = false
        )

        assertEquals(70, snap.actualSpeedMph)
        assertEquals(65, snap.speedLimitMph)
        assertEquals(SpeedZone.WARNING_ORANGE, snap.speedZone)
        assertEquals(120, snap.maxGaugeSpeedMph)
        assertEquals(70f / 120f, snap.speedGaugeProgress, 0.001f)
        assertEquals(65f / 120f, snap.speedLimitGaugeProgress ?: -1f, 0.001f)
        assertEquals(0.75f, snap.radarIntensity, 0.001f)
        assertTrue(snap.isRadarAlertActive)
        assertFalse(snap.isLaserAlert)
        assertEquals("KA", snap.radarTitle)

        // Laser alert drives radar intensity to full 1.0
        val laserAlert = kaAlert.copy(band = RadarBand.LASER, frequencyGhz = null, signalBars = 1)
        val laserSnap = SpeedLimitEvaluator.computeGaugeSnapshot(
            speedMph = 124.0,
            speedLimitMph = 70,
            activeRadar = laserAlert,
            unidenState = UnidenConnectionState.Connected("Uniden R8", "AA:BB:CC:DD:EE:FF"),
            isMuted = false
        )
        assertEquals(SpeedZone.DANGER_RED, laserSnap.speedZone)
        assertEquals(160, laserSnap.maxGaugeSpeedMph)
        assertEquals(1.0f, laserSnap.radarIntensity, 0.001f)
        assertTrue(laserSnap.isLaserAlert)
    }

    @Test
    fun `parseOsmMaxspeedToMph and SpeedLimitProvider JSON parser extract real road speed limits`() {
        assertEquals(65, SpeedLimitEvaluator.parseOsmMaxspeedToMph("65 mph"))
        assertEquals(45, SpeedLimitEvaluator.parseOsmMaxspeedToMph("45mph"))
        assertEquals(55, SpeedLimitEvaluator.parseOsmMaxspeedToMph("55 mph; 45 mph"))
        assertEquals(60, SpeedLimitEvaluator.parseOsmMaxspeedToMph("60 mph | 50 mph"))
        assertEquals(31, SpeedLimitEvaluator.parseOsmMaxspeedToMph("50 km/h"))
        assertEquals(62, SpeedLimitEvaluator.parseOsmMaxspeedToMph("100"))
        assertNull(SpeedLimitEvaluator.parseOsmMaxspeedToMph("signals"))
        assertNull(SpeedLimitEvaluator.parseOsmMaxspeedToMph("US:urban"))
        assertNull(SpeedLimitEvaluator.parseOsmMaxspeedToMph(null))

        assertEquals(25, SpeedLimitEvaluator.parseImplicitZoneMph("US:urban"))
        assertEquals(65, SpeedLimitEvaluator.parseImplicitZoneMph("US:motorway"))
        assertEquals(31, SpeedLimitEvaluator.parseImplicitZoneMph("DE:urban"))
        assertEquals(65, SpeedLimitEvaluator.inferDefaultMphFromHighwayClass("motorway"))
        assertEquals(25, SpeedLimitEvaluator.inferDefaultMphFromHighwayClass("residential"))
        assertNull(SpeedLimitEvaluator.inferDefaultMphFromHighwayClass("footway"))

        val json = """
            {
              "version": 0.6,
              "elements": [
                { "type": "way", "id": 100, "tags": { "highway": "footway", "maxspeed": "10 mph" } },
                { "type": "way", "id": 101, "tags": { "highway": "motorway", "ref": "I 405", "maxspeed": "70 mph" } }
              ]
            }
        """.trimIndent()
        val provider = SpeedLimitProvider()
        val resolved = provider.resolveOverpassRoadLimit(json)
        assertEquals(70, resolved.limitMph)
        assertEquals("I 405", resolved.roadName)
        assertEquals("OSM_MAXSPEED", resolved.source)

        // Fallback when road lacks explicit maxspeed tag in OSM
        val noMaxspeedJson = """
            {
              "elements": [
                { "type": "way", "id": 201, "tags": { "highway": "primary", "name": "Ventura Blvd" } }
              ]
            }
        """.trimIndent()
        val fallbackResolved = provider.resolveOverpassRoadLimit(noMaxspeedJson)
        assertEquals(45, fallbackResolved.limitMph)
        assertEquals("Ventura Blvd", fallbackResolved.roadName)
        assertTrue(fallbackResolved.source.startsWith("OSM_CLASS_"))

        assertNull(provider.parseOverpassMaxspeedResponse("""{"elements":[]}"""))
    }

    @Test
    fun `inferSpeedLimitFromNavSdkPercentage snaps inferred limit cleanly`() {
        // Driving 71.5 mph while 10% over 65 mph limit
        val inferred = SpeedLimitEvaluator.inferSpeedLimitFromNavSdkPercentage(
            currentSpeedMph = 71.5,
            percentageAboveLimit = 10.0f
        )
        assertEquals(65, inferred)
        assertNull(SpeedLimitEvaluator.inferSpeedLimitFromNavSdkPercentage(70.0, 0f))
    }

    @Test
    fun `RadarAppState syncs speedLimitMphLiveData and HudSpeedRadarGaugeView measures cleanly`() {
        RadarAppState.updateSpeedLimitMph(55)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(55, RadarAppState.speedLimitMph.value)
        assertEquals(55, RadarAppState.speedLimitMphLiveData.value)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val gaugeView = HudSpeedRadarGaugeView(context)
        gaugeView.updateTelemetry(
            speedMph = 60.0,
            speedLimitMph = 55,
            activeRadar = null,
            unidenState = UnidenConnectionState.Connected("R8", "11:22:33:44:55:66"),
            isMuted = false,
            isNight = true
        )
        gaugeView.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST)
        )
        assertTrue(gaugeView.measuredWidth > 0)
        assertTrue(gaugeView.measuredHeight > 0)

        RadarAppState.updateSpeedLimitMph(null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNull(RadarAppState.speedLimitMphLiveData.value)
    }

    @Test
    fun `RadarForegroundService enrichLocationSpeed derives speed from LocationListener deltas when GPS speed absent`() {
        val service = org.robolectric.Robolectric.buildService(com.example.service.RadarForegroundService::class.java).get()

        val loc1 = android.location.Location("gps").apply {
            latitude = 34.0500
            longitude = -118.2500
            time = 1_000_000L
            accuracy = 8f
        }
        val first = service.enrichLocationSpeed(loc1)
        assertFalse(first.hasSpeed())

        // Move ~111 meters north in 4 seconds => ~27.8 m/s (~62 mph)
        val loc2 = android.location.Location("gps").apply {
            latitude = 34.0510
            longitude = -118.2500
            time = 1_004_000L
            accuracy = 8f
        }
        val second = service.enrichLocationSpeed(loc2)
        assertTrue(second.hasSpeed())
        assertTrue(second.speed in 24f..32f)

        // Explicit sensor speed is preserved verbatim
        val loc3 = android.location.Location("gps").apply {
            latitude = 34.0520
            longitude = -118.2500
            time = 1_008_000L
            speed = 19.5f
        }
        val third = service.enrichLocationSpeed(loc3)
        assertEquals(19.5f, third.speed, 0.01f)
    }
}
