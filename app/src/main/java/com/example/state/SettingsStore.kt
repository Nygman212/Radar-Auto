package com.example.state

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.radarSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radar_hud_settings"
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val ALERT_THRESHOLD_MILES = floatPreferencesKey("alert_threshold_miles")
        val CORRIDOR_WIDTH_METERS = floatPreferencesKey("corridor_width_meters")
        val LOOKAHEAD_MILES = floatPreferencesKey("lookahead_miles")
        val SABRE_POLL_SEC = intPreferencesKey("sabre_poll_sec")
        val STANDALONE_FALLBACK = booleanPreferencesKey("standalone_fallback")
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val AUDIO_DUCKING = booleanPreferencesKey("audio_ducking")
        val PREFERRED_R8_ADDRESS = stringPreferencesKey("preferred_r8_address")
        val MAP_STYLE_MODE = stringPreferencesKey("map_style_mode")
        val MAP_VIEW_THEME = stringPreferencesKey("map_view_theme")
        val AUTO_AI_R8_THREAT_SUMMARY = booleanPreferencesKey("auto_ai_r8_threat_summary")
        val AUTO_LOCKOUTS_ENABLED = booleanPreferencesKey("auto_lockouts_enabled")
        val LOW_SPEED_QUIET_MPH = intPreferencesKey("low_speed_quiet_mph")
        val QUIET_BELOW_SPEED_LIMIT = booleanPreferencesKey("quiet_below_speed_limit")
        val SHOW_HEATMAP_LAYER = booleanPreferencesKey("show_heatmap_layer")
        val SHOW_SABRE_HEATMAP_LAYER = booleanPreferencesKey("show_sabre_heatmap_layer")
        val SHOW_WEATHER_RADAR_LAYER = booleanPreferencesKey("show_weather_radar_layer")
        val SHOW_AIRCRAFT_LAYER = booleanPreferencesKey("show_aircraft_layer")
    }

    val settingsFlow: Flow<RadarHudSettings> = context.radarSettingsDataStore.data.map { prefs ->
        val rawMapMode = prefs[Keys.MAP_STYLE_MODE]
        val mapMode = MapStyleMode.entries.firstOrNull { it.name == rawMapMode } ?: MapStyleMode.AUTO
        val rawViewTheme = prefs[Keys.MAP_VIEW_THEME]
        val mapViewTheme = MapViewTheme.entries.firstOrNull { it.name == rawViewTheme } ?: MapViewTheme.AUTO_ADAPTIVE
        RadarHudSettings(
            alertThresholdMiles = prefs[Keys.ALERT_THRESHOLD_MILES] ?: 1.5f,
            corridorWidthMeters = prefs[Keys.CORRIDOR_WIDTH_METERS] ?: 45.0f,
            lookaheadMiles = prefs[Keys.LOOKAHEAD_MILES] ?: 5.0f,
            sabrePollingIntervalSec = prefs[Keys.SABRE_POLL_SEC] ?: 20,
            useStandaloneSabreFallback = prefs[Keys.STANDALONE_FALLBACK] ?: true,
            ttsEnabled = prefs[Keys.TTS_ENABLED] ?: true,
            audioDuckingEnabled = prefs[Keys.AUDIO_DUCKING] ?: true,
            preferredR8Address = prefs[Keys.PREFERRED_R8_ADDRESS] ?: "",
            mapStyleMode = mapMode,
            mapViewTheme = mapViewTheme,
            autoAiR8ThreatSummary = prefs[Keys.AUTO_AI_R8_THREAT_SUMMARY] ?: true,
            autoLockoutsEnabled = prefs[Keys.AUTO_LOCKOUTS_ENABLED] ?: true,
            lowSpeedQuietMph = prefs[Keys.LOW_SPEED_QUIET_MPH] ?: 25,
            quietBelowSpeedLimit = prefs[Keys.QUIET_BELOW_SPEED_LIMIT] ?: false,
            showHeatmapLayer = prefs[Keys.SHOW_HEATMAP_LAYER] ?: true,
            showSabreHeatmapLayer = prefs[Keys.SHOW_SABRE_HEATMAP_LAYER] ?: true,
            showWeatherRadarLayer = prefs[Keys.SHOW_WEATHER_RADAR_LAYER] ?: false,
            showAircraftLayer = prefs[Keys.SHOW_AIRCRAFT_LAYER] ?: false
        )
    }

    suspend fun saveSettings(settings: RadarHudSettings) {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.ALERT_THRESHOLD_MILES] = settings.alertThresholdMiles
            prefs[Keys.CORRIDOR_WIDTH_METERS] = settings.corridorWidthMeters
            prefs[Keys.LOOKAHEAD_MILES] = settings.lookaheadMiles
            prefs[Keys.SABRE_POLL_SEC] = settings.sabrePollingIntervalSec
            prefs[Keys.STANDALONE_FALLBACK] = settings.useStandaloneSabreFallback
            prefs[Keys.TTS_ENABLED] = settings.ttsEnabled
            prefs[Keys.AUDIO_DUCKING] = settings.audioDuckingEnabled
            prefs[Keys.PREFERRED_R8_ADDRESS] = settings.preferredR8Address
            prefs[Keys.MAP_STYLE_MODE] = settings.mapStyleMode.name
            prefs[Keys.MAP_VIEW_THEME] = settings.mapViewTheme.name
            prefs[Keys.AUTO_AI_R8_THREAT_SUMMARY] = settings.autoAiR8ThreatSummary
            prefs[Keys.AUTO_LOCKOUTS_ENABLED] = settings.autoLockoutsEnabled
            prefs[Keys.LOW_SPEED_QUIET_MPH] = settings.lowSpeedQuietMph
            prefs[Keys.QUIET_BELOW_SPEED_LIMIT] = settings.quietBelowSpeedLimit
            prefs[Keys.SHOW_HEATMAP_LAYER] = settings.showHeatmapLayer
            prefs[Keys.SHOW_SABRE_HEATMAP_LAYER] = settings.showSabreHeatmapLayer
            prefs[Keys.SHOW_WEATHER_RADAR_LAYER] = settings.showWeatherRadarLayer
            prefs[Keys.SHOW_AIRCRAFT_LAYER] = settings.showAircraftLayer
        }
        RadarAppState.updateSettings(settings)
    }

    suspend fun savePreferredR8Address(address: String) {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.PREFERRED_R8_ADDRESS] = address
        }
        val updated = RadarAppState.settings.value.copy(preferredR8Address = address)
        RadarAppState.updateSettings(updated)
    }
}
