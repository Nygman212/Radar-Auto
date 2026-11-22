package com.example

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AlertAudioManagerTest {

    @Test
    fun `formats radar speech naturally for Ka and Laser alerts`() {
        val kaAlert = UnidenAlert(
            id = "ka_front",
            band = RadarBand.KA,
            frequencyGhz = 34.712,
            signalBars = 6,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        assertEquals(
            "K A band, Stalker D S R, 34.7, ahead",
            AlertAudioManager.formatRadarSpeech(kaAlert)
        )

        val laserAlert = UnidenAlert(
            id = "laser_rear",
            band = RadarBand.LASER,
            frequencyGhz = null,
            signalBars = 8,
            direction = RadarDirection.REAR,
            isMuted = false
        )
        assertEquals("Laser alert, behind", AlertAudioManager.formatRadarSpeech(laserAlert))
    }

    @Test
    fun `formats SABRE hazard speech with road name and singular mile`() {
        val policeAlert = RoadAlert(
            id = "sabre_1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Speed trap",
            lat = 37.33,
            lng = -122.03,
            timestampSec = 1000L,
            distanceMiles = 1.0,
            roadName = "I-280 North"
        )
        assertEquals(
            "Police reported 1.0 mile ahead on I-280 North",
            AlertAudioManager.formatSabreSpeech(policeAlert)
        )
    }

    @Test
    fun `configures navigation guidance attributes and transient ducking focus`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AlertAudioManager(context)
        try {
            assertEquals(
                AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
                manager.navAudioAttributes.usage
            )
            assertEquals(
                AudioAttributes.CONTENT_TYPE_SPEECH,
                manager.navAudioAttributes.contentType
            )
            assertEquals(
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                manager.focusRequest.focusGain
            )
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `enforces cooldown deduplication for repeated radar and hazard alerts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AlertAudioManager(context)
        try {
            val radar = UnidenAlert(
                id = "ka_1",
                band = RadarBand.KA,
                frequencyGhz = 34.700,
                signalBars = 5,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
            assertTrue(manager.shouldAnnounceRadar(radar, nowMs = 20_000L))
            assertFalse(manager.shouldAnnounceRadar(radar, nowMs = 25_000L))
            assertTrue(manager.shouldAnnounceRadar(radar, nowMs = 35_000L))

            val hazard = RoadAlert(
                id = "haz_1",
                type = SabreAlertType.HAZARD,
                label = "Road Hazard",
                description = "Debris",
                lat = 37.0,
                lng = -122.0,
                timestampSec = 1000L,
                distanceMiles = 0.7
            )
            assertTrue(manager.shouldAnnounceSabre(hazard, nowMs = 200_000L))
            assertFalse(manager.shouldAnnounceSabre(hazard, nowMs = 250_000L))
            assertTrue(manager.shouldAnnounceSabre(hazard, nowMs = 400_000L))
        } finally {
            manager.shutdown()
        }
    }
}
