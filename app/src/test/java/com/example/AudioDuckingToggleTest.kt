package com.example

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.state.DriverModeSilo
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.UnidenAlert
import com.example.state.radarSettingsDataStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AudioDuckingToggleTest {

    @After
    fun tearDown() {
        AlertToneSynthesizer.playbackRunnerForTest = null
        AlertToneSynthesizer.stopActiveTone()
        RadarAppState.updateSettings(RadarHudSettings())
    }

    @Test
    fun `tone playback ducking is controlled by tone toggle independently of master TTS ducking`() {
        for (masterDucking in listOf(false, true)) {
            for (toneDucking in listOf(false, true)) {
                val settings = RadarHudSettings(
                    audioDuckingEnabled = masterDucking,
                    duckMusicOnAlertTones = toneDucking
                )
                assertEquals(
                    "master=$masterDucking tone=$toneDucking",
                    toneDucking,
                    AlertAudioManager.tonePlaybackRequestsAudioFocus(settings)
                )
            }
        }
    }

    @Test
    fun `duck music on alert tones survives DataStore round trips`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.radarSettingsDataStore.edit { prefs -> prefs.clear() }
        val store = SettingsStore(context)

        try {
            store.saveSettings(RadarHudSettings(duckMusicOnAlertTones = true))
            assertTrue(store.settingsFlow.first().duckMusicOnAlertTones)

            store.saveSettings(RadarHudSettings(duckMusicOnAlertTones = false))
            assertFalse(store.settingsFlow.first().duckMusicOnAlertTones)
        } finally {
            context.radarSettingsDataStore.edit { prefs -> prefs.clear() }
        }
    }

    @Test
    fun `driver mode silo restores duck music on alert tones after serialization round trip`() {
        val original = RadarHudSettings(
            audioDuckingEnabled = false,
            duckMusicOnAlertTones = true
        )
        val encoded = DriverModeSilo.encodeProfileSnapshot(original)
        val decoded = DriverModeSilo.decodeProfileSnapshot(
            rawJson = encoded,
            fallback = RadarHudSettings(duckMusicOnAlertTones = false)
        )
        assertTrue(decoded.duckMusicOnAlertTones)
        assertFalse(decoded.audioDuckingEnabled)

        val disabledRoundTrip = DriverModeSilo.decodeProfileSnapshot(
            rawJson = DriverModeSilo.encodeProfileSnapshot(
                original.copy(duckMusicOnAlertTones = false)
            ),
            fallback = RadarHudSettings(duckMusicOnAlertTones = true)
        )
        assertFalse(disabledRoundTrip.duckMusicOnAlertTones)
    }

    @Test
    fun `geiger tick episode acquires one lease holds it across ticks and releases after quiet timeout`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        RadarAppState.updateSettings(
            RadarHudSettings(
                audioDuckingEnabled = false,
                duckMusicOnAlertTones = true,
                alertTonesEnabled = true,
                geigerTicksEnabled = true
            )
        )
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        val manager = AlertAudioManager(context)
        try {
            val alert = geigerAlert()
            manager.maybePlayGeigerTick(alert, nowMs = 10_000L)

            assertTrue(manager.geigerEpisodeLeaseActiveForTest)
            assertEquals(1, manager.activeCueLeaseCountForTest)

            // At 8 bars the minimum tick spacing is 240ms. A closely spaced follow-up refreshes
            // the same episode lease rather than acquiring or abandoning focus per tick.
            manager.maybePlayGeigerTick(alert, nowMs = 10_240L)
            assertTrue(manager.geigerEpisodeLeaseActiveForTest)
            assertEquals(1, manager.activeCueLeaseCountForTest)

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(
                AlertAudioManager.GEIGER_FOCUS_QUIET_TIMEOUT_MS - 1L,
                TimeUnit.MILLISECONDS
            )
            assertTrue(manager.geigerEpisodeLeaseActiveForTest)
            assertEquals(1, manager.activeCueLeaseCountForTest)

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(2L, TimeUnit.MILLISECONDS)
            assertFalse(manager.geigerEpisodeLeaseActiveForTest)
            assertEquals(0, manager.activeCueLeaseCountForTest)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `geiger ticks never acquire episode lease when tone ducking toggle is off`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        RadarAppState.updateSettings(
            RadarHudSettings(
                audioDuckingEnabled = true,
                duckMusicOnAlertTones = false,
                alertTonesEnabled = true,
                geigerTicksEnabled = true
            )
        )
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        val manager = AlertAudioManager(context)
        try {
            val alert = geigerAlert()
            manager.maybePlayGeigerTick(alert, nowMs = 20_000L)
            manager.maybePlayGeigerTick(alert, nowMs = 20_240L)

            assertFalse(manager.geigerEpisodeLeaseActiveForTest)
            assertEquals(0, manager.activeCueLeaseCountForTest)

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(
                AlertAudioManager.GEIGER_FOCUS_QUIET_TIMEOUT_MS + 10L,
                TimeUnit.MILLISECONDS
            )
            assertFalse(manager.geigerEpisodeLeaseActiveForTest)
            assertEquals(0, manager.activeCueLeaseCountForTest)
        } finally {
            manager.shutdown()
        }
    }

    private fun geigerAlert(): UnidenAlert = UnidenAlert(
        id = "ka_geiger_test",
        band = RadarBand.KA,
        frequencyGhz = 34.700,
        signalBars = 8,
        direction = RadarDirection.FRONT,
        isMuted = false
    )
}
