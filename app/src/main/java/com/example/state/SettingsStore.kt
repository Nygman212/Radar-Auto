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
        val APP_THEME_MODE = stringPreferencesKey("app_theme_mode")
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
        val MAP_HEADING_UP = booleanPreferencesKey("map_heading_up")
        val AUTO_AI_R8_THREAT_SUMMARY = booleanPreferencesKey("auto_ai_r8_threat_summary")
        val AUTO_LOCKOUTS_ENABLED = booleanPreferencesKey("auto_lockouts_enabled")
        val LOW_SPEED_QUIET_MPH = intPreferencesKey("low_speed_quiet_mph")
        val QUIET_BELOW_SPEED_LIMIT = booleanPreferencesKey("quiet_below_speed_limit")
        val SHOW_HEATMAP_LAYER = booleanPreferencesKey("show_heatmap_layer")
        val SHOW_SABRE_HEATMAP_LAYER = booleanPreferencesKey("show_sabre_heatmap_layer")
        val SHOW_WEATHER_RADAR_LAYER = booleanPreferencesKey("show_weather_radar_layer")
        val SHOW_AIRCRAFT_LAYER = booleanPreferencesKey("show_aircraft_layer")
        val SHOW_TRAFFIC_LAYER = booleanPreferencesKey("show_traffic_layer")
        val SHOW_DRIVING_SESSION_PANEL = booleanPreferencesKey("show_driving_session_panel")
        val SILENT_LOW_LEVEL_ALERTS = booleanPreferencesKey("silent_low_level_alerts")
        val SILENT_X_BAND_ALERTS = booleanPreferencesKey("silent_x_band_alerts")
        val SILENT_K_BAND_ALERTS = booleanPreferencesKey("silent_k_band_alerts")
        val ENABLED_POI_CATEGORIES = stringPreferencesKey("enabled_poi_categories")
        val AVOID_TOLLS = booleanPreferencesKey("avoid_tolls")
        val AVOID_HIGHWAYS = booleanPreferencesKey("avoid_highways")
        val ALERT_TONES_ENABLED = booleanPreferencesKey("alert_tones_enabled")
        val GEIGER_TICKS_ENABLED = booleanPreferencesKey("geiger_ticks_enabled")
        val BSM_FILTER_ENABLED = booleanPreferencesKey("bsm_filter_enabled")
        val AUTO_R8_MODE_ENABLED = booleanPreferencesKey("auto_r8_mode_enabled")
        val CITY_MAX_MPH = intPreferencesKey("city_max_mph")
        val HIGHWAY_MIN_MPH = intPreferencesKey("highway_min_mph")
        val ADAPTIVE_POLLING_ENABLED = booleanPreferencesKey("adaptive_polling_enabled")
        val RISK_SCORE_ENABLED = booleanPreferencesKey("risk_score_enabled")
        val AVERAGE_SPEED_ZONES_ENABLED = booleanPreferencesKey("average_speed_zones_enabled")
        val SPEED_AUTO_ZOOM_ENABLED = booleanPreferencesKey("speed_auto_zoom_enabled")
        val SPEED_THRESHOLD_SUPPRESSION_ENABLED = booleanPreferencesKey("speed_threshold_suppression_enabled")
        val SPEED_THRESHOLD_MARGIN_PERCENT = intPreferencesKey("speed_threshold_margin_percent")
        val HEATMAP_WEAK_SIGNAL_THRESHOLD_TEN = intPreferencesKey("heatmap_weak_signal_threshold_ten")
        val WEAR_COMPANION_ENABLED = booleanPreferencesKey("wear_companion_enabled")
        val WEAR_BRIDGED_ALERTS_ENABLED = booleanPreferencesKey("wear_bridged_alerts_enabled")
    }

    val settingsFlow: Flow<RadarHudSettings> = context.radarSettingsDataStore.data.map { prefs ->
        val rawAppTheme = prefs[Keys.APP_THEME_MODE]
        val appThemeMode = AppThemeMode.entries.firstOrNull { it.name == rawAppTheme } ?: AppThemeMode.SYSTEM
        val rawMapMode = prefs[Keys.MAP_STYLE_MODE]
        val mapMode = MapStyleMode.entries.firstOrNull { it.name == rawMapMode } ?: MapStyleMode.AUTO
        val mapViewTheme = MapViewTheme.fromStorageName(prefs[Keys.MAP_VIEW_THEME])
        val rawPois = prefs[Keys.ENABLED_POI_CATEGORIES].orEmpty()
        val enabledPois = rawPois.split(',')
            .mapNotNull { token -> PoiCategory.entries.firstOrNull { it.name == token.trim() } }
            .toSet()
        val cityMax = (prefs[Keys.CITY_MAX_MPH] ?: 35).coerceIn(15, 50)
        val highwayMin = (prefs[Keys.HIGHWAY_MIN_MPH] ?: 55).coerceIn(cityMax + 10, 80)
        RadarHudSettings(
            appThemeMode = appThemeMode,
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
            mapHeadingUp = prefs[Keys.MAP_HEADING_UP] ?: true,
            autoAiR8ThreatSummary = prefs[Keys.AUTO_AI_R8_THREAT_SUMMARY] ?: true,
            autoLockoutsEnabled = prefs[Keys.AUTO_LOCKOUTS_ENABLED] ?: true,
            lowSpeedQuietMph = prefs[Keys.LOW_SPEED_QUIET_MPH] ?: 25,
            quietBelowSpeedLimit = prefs[Keys.QUIET_BELOW_SPEED_LIMIT] ?: false,
            showHeatmapLayer = prefs[Keys.SHOW_HEATMAP_LAYER] ?: true,
            showSabreHeatmapLayer = prefs[Keys.SHOW_SABRE_HEATMAP_LAYER] ?: true,
            showWeatherRadarLayer = prefs[Keys.SHOW_WEATHER_RADAR_LAYER] ?: false,
            showAircraftLayer = prefs[Keys.SHOW_AIRCRAFT_LAYER] ?: false,
            showTrafficLayer = prefs[Keys.SHOW_TRAFFIC_LAYER] ?: true,
            showDrivingSessionPanel = prefs[Keys.SHOW_DRIVING_SESSION_PANEL] ?: true,
            silentLowLevelAlerts = prefs[Keys.SILENT_LOW_LEVEL_ALERTS] ?: false,
            silentXBandAlerts = prefs[Keys.SILENT_X_BAND_ALERTS] ?: false,
            silentKBandAlerts = prefs[Keys.SILENT_K_BAND_ALERTS] ?: false,
            enabledPoiCategories = enabledPois,
            avoidTolls = prefs[Keys.AVOID_TOLLS] ?: false,
            avoidHighways = prefs[Keys.AVOID_HIGHWAYS] ?: false,
            alertTonesEnabled = prefs[Keys.ALERT_TONES_ENABLED] ?: true,
            geigerTicksEnabled = prefs[Keys.GEIGER_TICKS_ENABLED] ?: true,
            bsmFilterEnabled = prefs[Keys.BSM_FILTER_ENABLED] ?: true,
            autoR8ModeEnabled = prefs[Keys.AUTO_R8_MODE_ENABLED] ?: false,
            cityMaxMph = cityMax,
            highwayMinMph = highwayMin,
            adaptivePollingEnabled = prefs[Keys.ADAPTIVE_POLLING_ENABLED] ?: true,
            riskScoreEnabled = prefs[Keys.RISK_SCORE_ENABLED] ?: true,
            averageSpeedZonesEnabled = prefs[Keys.AVERAGE_SPEED_ZONES_ENABLED] ?: true,
            speedAutoZoomEnabled = prefs[Keys.SPEED_AUTO_ZOOM_ENABLED] ?: true,
            speedThresholdSuppressionEnabled = prefs[Keys.SPEED_THRESHOLD_SUPPRESSION_ENABLED] ?: true,
            speedThresholdMarginPercent = (prefs[Keys.SPEED_THRESHOLD_MARGIN_PERCENT] ?: 3).coerceIn(-15, 25),
            heatmapWeakSignalThresholdTen = (prefs[Keys.HEATMAP_WEAK_SIGNAL_THRESHOLD_TEN] ?: 2).coerceIn(1, 4),
            wearCompanionEnabled = prefs[Keys.WEAR_COMPANION_ENABLED] ?: true,
            wearBridgedAlertsEnabled = prefs[Keys.WEAR_BRIDGED_ALERTS_ENABLED] ?: true
        )
    }

    suspend fun saveSettings(settings: RadarHudSettings) {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.APP_THEME_MODE] = settings.appThemeMode.name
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
            prefs[Keys.MAP_HEADING_UP] = settings.mapHeadingUp
            prefs[Keys.AUTO_AI_R8_THREAT_SUMMARY] = settings.autoAiR8ThreatSummary
            prefs[Keys.AUTO_LOCKOUTS_ENABLED] = settings.autoLockoutsEnabled
            prefs[Keys.LOW_SPEED_QUIET_MPH] = settings.lowSpeedQuietMph
            prefs[Keys.QUIET_BELOW_SPEED_LIMIT] = settings.quietBelowSpeedLimit
            prefs[Keys.SHOW_HEATMAP_LAYER] = settings.showHeatmapLayer
            prefs[Keys.SHOW_SABRE_HEATMAP_LAYER] = settings.showSabreHeatmapLayer
            prefs[Keys.SHOW_WEATHER_RADAR_LAYER] = settings.showWeatherRadarLayer
            prefs[Keys.SHOW_AIRCRAFT_LAYER] = settings.showAircraftLayer
            prefs[Keys.SHOW_TRAFFIC_LAYER] = settings.showTrafficLayer
            prefs[Keys.SHOW_DRIVING_SESSION_PANEL] = settings.showDrivingSessionPanel
            prefs[Keys.SILENT_LOW_LEVEL_ALERTS] = settings.silentLowLevelAlerts
            prefs[Keys.SILENT_X_BAND_ALERTS] = settings.silentXBandAlerts
            prefs[Keys.SILENT_K_BAND_ALERTS] = settings.silentKBandAlerts
            prefs[Keys.ENABLED_POI_CATEGORIES] = settings.enabledPoiCategories.joinToString(",") { it.name }
            prefs[Keys.AVOID_TOLLS] = settings.avoidTolls
            prefs[Keys.AVOID_HIGHWAYS] = settings.avoidHighways
            prefs[Keys.ALERT_TONES_ENABLED] = settings.alertTonesEnabled
            prefs[Keys.GEIGER_TICKS_ENABLED] = settings.geigerTicksEnabled
            prefs[Keys.BSM_FILTER_ENABLED] = settings.bsmFilterEnabled
            prefs[Keys.AUTO_R8_MODE_ENABLED] = settings.autoR8ModeEnabled
            prefs[Keys.CITY_MAX_MPH] = settings.cityMaxMph
            prefs[Keys.HIGHWAY_MIN_MPH] = settings.highwayMinMph
            prefs[Keys.ADAPTIVE_POLLING_ENABLED] = settings.adaptivePollingEnabled
            prefs[Keys.RISK_SCORE_ENABLED] = settings.riskScoreEnabled
            prefs[Keys.AVERAGE_SPEED_ZONES_ENABLED] = settings.averageSpeedZonesEnabled
            prefs[Keys.SPEED_AUTO_ZOOM_ENABLED] = settings.speedAutoZoomEnabled
            prefs[Keys.SPEED_THRESHOLD_SUPPRESSION_ENABLED] = settings.speedThresholdSuppressionEnabled
            prefs[Keys.SPEED_THRESHOLD_MARGIN_PERCENT] = settings.speedThresholdMarginPercent.coerceIn(-15, 25)
            prefs[Keys.HEATMAP_WEAK_SIGNAL_THRESHOLD_TEN] = settings.heatmapWeakSignalThresholdTen.coerceIn(1, 4)
            prefs[Keys.WEAR_COMPANION_ENABLED] = settings.wearCompanionEnabled
            prefs[Keys.WEAR_BRIDGED_ALERTS_ENABLED] = settings.wearBridgedAlertsEnabled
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
