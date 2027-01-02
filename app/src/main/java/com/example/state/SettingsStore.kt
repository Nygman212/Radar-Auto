package com.example.state

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val Context.radarSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radar_hud_settings"
)

class SettingsStore(private val context: Context) {

    init {
        RadarAppState.bindAppContext(context)
    }

    private object Keys {
        val APP_THEME_MODE = stringPreferencesKey("app_theme_mode")
        val ALERT_THRESHOLD_MILES = floatPreferencesKey("alert_threshold_miles")
        val CORRIDOR_WIDTH_METERS = floatPreferencesKey("corridor_width_meters")
        val LOOKAHEAD_MILES = floatPreferencesKey("lookahead_miles")
        val SABRE_POLL_SEC = intPreferencesKey("sabre_poll_sec")
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val AUDIO_DUCKING = booleanPreferencesKey("audio_ducking")
        val PREFERRED_R8_ADDRESS = stringPreferencesKey("preferred_r8_address")
        val MAP_STYLE_MODE = stringPreferencesKey("map_style_mode")
        val MAP_VIEW_THEME = stringPreferencesKey("map_view_theme")
        val MAP_HEADING_UP = booleanPreferencesKey("map_heading_up")
        val AUTO_AI_R8_THREAT_SUMMARY = booleanPreferencesKey("auto_ai_r8_threat_summary")
        val AUTO_LOCKOUTS_ENABLED = booleanPreferencesKey("auto_lockouts_enabled")
        val AUTO_LOCKOUT_PASS_COUNT = intPreferencesKey("auto_lockout_pass_count")
        val DEFAULT_LOCKOUT_RADIUS_METERS = intPreferencesKey("default_lockout_radius_meters")
        val DEFAULT_LOCKOUT_HEADING_CONE_DEG = intPreferencesKey("default_lockout_heading_cone_deg")
        val IO_KA_GHOST_TAIL_DURATION_SEC = intPreferencesKey("io_ka_ghost_tail_duration_sec")
        val HAS_MARKED_SUPPORT_GIVEN = booleanPreferencesKey("has_marked_support_given")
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
        val X_BAND_MIN_ALERT_BARS = intPreferencesKey("x_band_min_alert_bars")
        val SILENT_K_BAND_ALERTS = booleanPreferencesKey("silent_k_band_alerts")
        val ENABLED_POI_CATEGORIES = stringPreferencesKey("enabled_poi_categories")
        val AVOID_TOLLS = booleanPreferencesKey("avoid_tolls")
        val AVOID_HIGHWAYS = booleanPreferencesKey("avoid_highways")
        val ALERT_TONES_ENABLED = booleanPreferencesKey("alert_tones_enabled")
        val GEIGER_TICKS_ENABLED = booleanPreferencesKey("geiger_ticks_enabled")
        val BSM_FILTER_ENABLED = booleanPreferencesKey("bsm_filter_enabled")
        val BSM_SUPPRESSION_THRESHOLD = intPreferencesKey("bsm_suppression_threshold")
        val ENABLED_BSM_MANUFACTURERS = stringPreferencesKey("enabled_bsm_manufacturers")
        val AUTO_R8_MODE_ENABLED = booleanPreferencesKey("auto_r8_mode_enabled")
        val CITY_MAX_MPH = intPreferencesKey("city_max_mph")
        val HIGHWAY_MIN_MPH = intPreferencesKey("highway_min_mph")
        val ADAPTIVE_POLLING_ENABLED = booleanPreferencesKey("adaptive_polling_enabled")
        val RISK_SCORE_ENABLED = booleanPreferencesKey("risk_score_enabled")
        val AVERAGE_SPEED_ZONES_ENABLED = booleanPreferencesKey("average_speed_zones_enabled")
        val SPEED_AUTO_ZOOM_ENABLED = booleanPreferencesKey("speed_auto_zoom_enabled")
        val HIGHWAY_FOLLOW_ZOOM_MODE = stringPreferencesKey("highway_follow_zoom_mode")
        val HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98 =
            booleanPreferencesKey(HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98_KEY_NAME)
        val SPEED_THRESHOLD_SUPPRESSION_ENABLED = booleanPreferencesKey("speed_threshold_suppression_enabled")
        val SPEED_THRESHOLD_MARGIN_PERCENT = intPreferencesKey("speed_threshold_margin_percent")
        val XK_AUTO_MUTE_DELAY_SEC = intPreferencesKey("xk_auto_mute_delay_sec")
        val KA_MRCD_OTHER_AUTO_MUTE_DELAY_SEC = intPreferencesKey("ka_mrcd_other_auto_mute_delay_sec")
        val HEATMAP_WEAK_SIGNAL_THRESHOLD_TEN = intPreferencesKey("heatmap_weak_signal_threshold_ten")
        val SHOW_BREADCRUMBS_7DAY = booleanPreferencesKey("show_breadcrumbs_7day")
        val ARRIVAL_DEBRIEF_DURATION_SEC = intPreferencesKey("arrival_debrief_duration_sec")
        val TBT_HIGHWAY_ADVANCE_MILES = floatPreferencesKey("tbt_highway_advance_miles")
        val TBT_SURFACE_ADVANCE_FEET = intPreferencesKey("tbt_surface_advance_feet")
        val SHOW_ALTITUDE_IN_STATUS_PILL = booleanPreferencesKey("show_altitude_in_status_pill")
        val SPEED_CAMERA_ALERTS_ENABLED = booleanPreferencesKey("speed_camera_alerts_enabled")
        val RED_LIGHT_CAMERA_ALERTS_ENABLED = booleanPreferencesKey("red_light_camera_alerts_enabled")
        val MUTE_ALL_ALERTS_UNDER_SPEED_LIMIT = booleanPreferencesKey("mute_all_alerts_under_speed_limit")
        val MACH_E_HEADLIGHT_MODE = stringPreferencesKey("mach_e_headlight_mode")
        val HEADLIGHT_SOLAR_OFFSET_MIN = intPreferencesKey("headlight_solar_offset_min")
        val LAST_PERFORMANCE_TRIP_SESSION_ID = stringPreferencesKey("last_performance_trip_session_id")
        val LAST_VALID_GPS_LAT = doublePreferencesKey("last_valid_gps_lat")
        val LAST_VALID_GPS_LNG = doublePreferencesKey("last_valid_gps_lng")
        val VEHICLE_AVATAR_MODEL = stringPreferencesKey("vehicle_avatar_model")
        val VEHICLE_PAINT_COLOR = stringPreferencesKey("vehicle_paint_color")
        val VEHICLE_STRIPE_STYLE = stringPreferencesKey("vehicle_stripe_style")
        val MUSTANG_BODY_STYLE = stringPreferencesKey("mustang_body_style")
        val CONVERTIBLE_SOFT_TOP_COLOR = stringPreferencesKey("convertible_soft_top_color")
        val CONVERTIBLE_INTERIOR_COLOR = stringPreferencesKey("convertible_interior_color")
        val CONVERTIBLE_ROOF_MODE = stringPreferencesKey("convertible_roof_mode")
        val CONVERTIBLE_MIN_TEMP_F = intPreferencesKey("convertible_min_temp_f")
        val FLEX_ROOF_FINISH = stringPreferencesKey("flex_roof_finish")
        val FLEX_ROOF_RAILS = stringPreferencesKey("flex_roof_rails")
        val LUCID_ROOF_STYLE = stringPreferencesKey("lucid_roof_style")
        val LUCID_ROOF_ARCH_TRIM = stringPreferencesKey("lucid_roof_arch_trim")
        val MYSTERY_VEHICLE_VARIANT = stringPreferencesKey("mystery_vehicle_variant")
        val MYSTERY_TEST_ANIMATIONS_ENABLED = booleanPreferencesKey("mystery_test_animations_enabled")
        val GENERIC_ROOF_STYLE = stringPreferencesKey("generic_roof_style")
        val SUNROOF_PANEL_TYPE = stringPreferencesKey("sunroof_panel_type")
        val ROOF_CARGO_BOX_STYLE = stringPreferencesKey("roof_cargo_box_style")
        val HEADLIGHT_TEMP = stringPreferencesKey("headlight_temp")
        val PICKUP_CAB_STYLE = stringPreferencesKey("pickup_cab_style")
        val PICKUP_BED_LENGTH = stringPreferencesKey("pickup_bed_length")
        val SPECIAL_MOD_ENABLED = booleanPreferencesKey("special_mod_enabled")
        val RIDER_HELMET_COLOR = stringPreferencesKey("rider_helmet_color")
        val CUSTOM_BODY_COLOR_HEX = stringPreferencesKey("custom_body_color_hex")
        val CUSTOM_STRIPE_COLOR_HEX = stringPreferencesKey("custom_stripe_color_hex")
        val PAINT_FINISH = stringPreferencesKey("paint_finish")
        val REACTIVE_BRAKE_LIGHTS_ENABLED = booleanPreferencesKey("reactive_brake_lights_enabled")
        val REACTIVE_ALERT_HALO_MODE = stringPreferencesKey("reactive_alert_halo_mode")
        val REACTIVE_SLIPSTREAM_ENABLED = booleanPreferencesKey("reactive_slipstream_enabled")
        val REACTIVE_SLIPSTREAM_MIN_MPH = intPreferencesKey("reactive_slipstream_min_mph")
        val VEHICLE_PROFILES_JSON = stringPreferencesKey("vehicle_profiles_json")
        val FORGOTTEN_VEHICLE_PRESET_IDS = stringPreferencesKey("forgotten_vehicle_preset_ids")
        val GARAGE_INITIALIZED = booleanPreferencesKey("garage_initialized")
        val USE_METRIC_UNITS = booleanPreferencesKey("use_metric_units")
        val USE_24_HOUR_TIME = booleanPreferencesKey("use_24_hour_time")
        val TELEMETRY_SLOT_MODE = stringPreferencesKey("telemetry_slot_mode")
        val ACTIVE_TELEMETRY_GAUGE = stringPreferencesKey("active_telemetry_gauge")
        val TELEMETRY_TRIP_MODE = stringPreferencesKey("telemetry_trip_mode")
        val SHOW_TELEMETRY_GAUGE_ON_AUTO = booleanPreferencesKey("show_telemetry_gauge_on_auto")
        val G_FORCE_COMET_TAIL_SEC = floatPreferencesKey("g_force_comet_tail_sec")
        val G_FORCE_CAL_LAT_OFFSET = doublePreferencesKey("g_force_cal_lat_offset")
        val G_FORCE_CAL_LONG_OFFSET = doublePreferencesKey("g_force_cal_long_offset")
        val TELEMETRY_TRIP_1_BUCKET_JSON = stringPreferencesKey("telemetry_trip_1_bucket_json")
        val TELEMETRY_TRIP_2_BUCKET_JSON = stringPreferencesKey("telemetry_trip_2_bucket_json")
        val MIN_TRIP_DISTANCE_MILES = floatPreferencesKey("min_trip_distance_miles")
        val MIN_TRIP_DURATION_MINUTES = intPreferencesKey("min_trip_duration_minutes")
        val MAP_CACHE_API_CALLS_SAVED = longPreferencesKey("map_cache_api_calls_saved")
        val MAP_CACHE_NETWORK_FETCHES = longPreferencesKey("map_cache_network_fetches")
        val MAP_CACHE_ESTIMATED_BYTES_SAVED = longPreferencesKey("map_cache_estimated_bytes_saved")
        val MAP_CACHE_AVG_TILE_BYTES = longPreferencesKey("map_cache_avg_tile_bytes")
        val DIAGNOSTICS_UNLOCKED = booleanPreferencesKey("diagnostics_unlocked")
        val DIAGNOSTIC_EXPORT_SANITIZED = booleanPreferencesKey("diagnostic_export_sanitized")
        val CAR_HARDWARE_SNOOP_ENABLED = booleanPreferencesKey("car_hardware_snoop_enabled")
        val CAR_HARDWARE_SNOOP_EXPLICIT_SET = booleanPreferencesKey("car_hardware_snoop_explicit_set")
        val ACTIVE_DRIVER_MODE = stringPreferencesKey("active_driver_mode")
        val ENTHUSIAST_PROFILE_SNAPSHOT_JSON = stringPreferencesKey("enthusiast_profile_snapshot_json")
        val STANDARD_PROFILE_SNAPSHOT_JSON = stringPreferencesKey("standard_profile_snapshot_json")
        val COCKPIT_UPCOMING_STEPS_COUNT = intPreferencesKey("cockpit_upcoming_steps_count")
        val ENTHUSIAST_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES =
            floatPreferencesKey("enthusiast_highway_pre_gate_lookahead_miles")
        val ENTHUSIAST_CITY_PRE_GATE_LOOKAHEAD_MILES =
            floatPreferencesKey("enthusiast_city_pre_gate_lookahead_miles")
        val ENTHUSIAST_HIGHWAY_COMPOUND_TURN_GAP_MILES =
            floatPreferencesKey("enthusiast_highway_compound_turn_gap_miles")
        val ENTHUSIAST_CITY_COMPOUND_TURN_GAP_MILES =
            floatPreferencesKey("enthusiast_city_compound_turn_gap_miles")
        val ADAPTER_TYPE = stringPreferencesKey("adapter_type")
        val LAST_PAIRED_BLE_UUID = stringPreferencesKey("last_paired_ble_uuid")
        val UNIDEN_DETECTOR_MODEL = stringPreferencesKey("uniden_detector_model")
        val AI_COPILOT_MODEL_ID = stringPreferencesKey("ai_copilot_model_id")
        val AI_TAGGING_MODEL_ID = stringPreferencesKey("ai_tagging_model_id")
        val AI_KEY_TIER = stringPreferencesKey("ai_key_tier")
        val BANDIT_MODE_ENABLED = booleanPreferencesKey("bandit_mode_enabled")
        val BANDIT_CAR_AVATAR_ENABLED = booleanPreferencesKey("bandit_car_avatar_enabled")
        val BANDIT_ALERT_FLASHES_ENABLED = booleanPreferencesKey("bandit_alert_flashes_enabled")
        val BANDIT_VOICE_PROMPTS_ENABLED = booleanPreferencesKey("bandit_voice_prompts_enabled")
        val BANDIT_ROGER_BEEP_ENABLED = booleanPreferencesKey("bandit_roger_beep_enabled")
        val ACTIVE_COCKPIT_THEME_ID = stringPreferencesKey("active_cockpit_theme_id")
        val INSTALLED_CUSTOM_THEMES_JSON = stringPreferencesKey("installed_custom_themes_json")
        val THEME_SELECTED_SWATCHES_JSON = stringPreferencesKey("theme_selected_swatches_json")
        val THEME_AUDIO_CUES_ENABLED = booleanPreferencesKey("theme_audio_cues_enabled")
        val THEME_CAR_AVATAR_ENABLED = booleanPreferencesKey("theme_car_avatar_enabled")
        val THEME_VOICE_PROMPTS_ENABLED = booleanPreferencesKey("theme_voice_prompts_enabled")
        val VOLUME_KEY_QUICK_MUTE_ENABLED = booleanPreferencesKey("volume_key_quick_mute_enabled")
        val PIT_WALL_CAR_AVATAR_ENABLED = booleanPreferencesKey("pit_wall_car_avatar_enabled")
        val PIT_WALL_RACE_CLASS = stringPreferencesKey("pit_wall_race_class")
        val PIT_WALL_LIVERY_INDEX = intPreferencesKey("pit_wall_livery_index")
        val PIT_WALL_CAR_NUMBER = stringPreferencesKey("pit_wall_car_number")
        val TOP_HUD_FONT_SCALE = floatPreferencesKey("top_hud_font_scale")
        val PHONE_ALERT_CARD_SIZE = stringPreferencesKey("phone_alert_card_size")
        val PLAY_COMPLIANT_AA_LAYOUT_ENABLED = booleanPreferencesKey("play_compliant_aa_layout_enabled")
        val WAZE_FILTER_POLICE = booleanPreferencesKey("waze_filter_police")
        val WAZE_FILTER_ACCIDENTS = booleanPreferencesKey("waze_filter_accidents")
        val WAZE_FILTER_ROAD_CLOSURES = booleanPreferencesKey("waze_filter_road_closures")
        val WAZE_FILTER_ROAD_HAZARDS = booleanPreferencesKey("waze_filter_road_hazards")
        val WAZE_FILTER_SHOULDER_CAR = booleanPreferencesKey("waze_filter_shoulder_car")
        val WAZE_FILTER_WEATHER_HAZARDS = booleanPreferencesKey("waze_filter_weather_hazards")
        val WAZE_FILTER_TRAFFIC_JAMS = booleanPreferencesKey("waze_filter_traffic_jams")
        val SHOW_ROAD_CONTROLS_ENABLED = booleanPreferencesKey("show_road_controls_enabled")
        val ROAD_CONTROL_LEARNING_ENABLED = booleanPreferencesKey("road_control_learning_enabled")
        val ROAD_CONTROL_DOWNLOAD_RADIUS_MI = intPreferencesKey("road_control_download_radius_mi")
        val ROAD_CONTROL_WEEKLY_WIFI_AUTO_REFRESH =
            booleanPreferencesKey("road_control_weekly_wifi_auto_refresh")
        val SHOW_WAZE_HEATMAP_ENABLED = booleanPreferencesKey("show_waze_heatmap_enabled")
        val ROAD_CONTROL_LAST_SYNC_MS = longPreferencesKey("road_control_last_sync_ms")
        val CAMERA_DOWNLOAD_RADIUS_MI = intPreferencesKey("camera_download_radius_mi")
        val CAMERA_WEEKLY_WIFI_AUTO_REFRESH_ENABLED =
            booleanPreferencesKey("camera_weekly_wifi_auto_refresh_enabled")
        val CAMERA_DB_SPEED_COUNT = intPreferencesKey("camera_db_speed_count")
        val CAMERA_DB_RED_LIGHT_COUNT = intPreferencesKey("camera_db_red_light_count")
        val CAMERA_DB_COMBINED_COUNT = intPreferencesKey("camera_db_combined_count")
        val CAMERA_DB_TOTAL_COUNT = intPreferencesKey("camera_db_total_count")
        val CAMERA_DB_LAST_UPDATED_MS = longPreferencesKey("camera_db_last_updated_ms")
        val CAMERA_DB_LAST_MIRROR_LABEL = stringPreferencesKey("camera_db_last_mirror_label")
        val OVERPASS_ENDPOINT_URL = stringPreferencesKey("overpass_endpoint_url")
        val LEGACY_LAST_OVERPASS_CAMERA_REFRESH_AT_MS =
            longPreferencesKey("last_overpass_camera_refresh_at_ms")
        val HAS_COMPLETED_FIRST_INSTALL_SETUP = booleanPreferencesKey("has_completed_first_install_setup")
        val PARKED_VEHICLE_PINS_JSON = stringPreferencesKey("parked_vehicle_pins_json")
        val GARAGE_MUTE_ALLOW_KA = booleanPreferencesKey("garage_mute_allow_ka")
        val GARAGE_MUTE_ALLOW_LASER = booleanPreferencesKey("garage_mute_allow_laser")
        val GARAGE_MUTE_ALLOW_POP = booleanPreferencesKey("garage_mute_allow_pop")
        val GARAGE_PRIORITY_EXEMPT_ZONE_IDS = stringSetPreferencesKey("garage_priority_exempt_zone_ids")
        val TWISTY_ROUTE_ENABLED = booleanPreferencesKey("twisty_route_enabled")
        val TWISTY_WINDINGNESS = stringPreferencesKey("twisty_windingness")
        val TWISTY_HILLINESS = stringPreferencesKey("twisty_hilliness")
        val TWISTY_MAX_DETOUR_CAP = stringPreferencesKey("twisty_max_detour_cap")
        val MAP_TILE_CACHE_MAX_MB = intPreferencesKey("map_tile_cache_max_mb")
        val THIN_NAV_ENABLED = booleanPreferencesKey("thin_nav_enabled")
        val THIN_NAV_ETA_DEADBAND_MINUTES = intPreferencesKey("thin_nav_eta_deadband_minutes")
        val LAST_SEEN_AA_VIEWPORT_JSON = stringPreferencesKey(LAST_SEEN_AA_VIEWPORT_JSON_KEY_NAME)
        val UNIFIED_SETTINGS_MIGRATED_V105 =
            booleanPreferencesKey(UNIFIED_SETTINGS_MIGRATED_V105_KEY_NAME)
    }

    internal data class GaragePrefsRawInput(
        val vehicleProfilesJson: String? = null,
        val forgottenVehiclePresetIdsRaw: String? = null,
        val garageInitialized: Boolean = false,
        val legacyAvatarModelRaw: String? = null,
        val legacyPaintColorRaw: String? = null,
        val legacyStripeStyleRaw: String? = null
    ) {
        val isGarageAlreadyInitialized: Boolean
            get() = garageInitialized ||
                !vehicleProfilesJson.isNullOrBlank() ||
                !forgottenVehiclePresetIdsRaw.isNullOrBlank()
    }

    private fun decodeForgottenPresetIds(raw: String?): Set<String> =
        decodeForgottenPresetIdsPure(raw)

    private fun encodeForgottenPresetIds(ids: Set<String>): String =
        ids.filter { it.isNotBlank() }.sorted().joinToString(",")

    private fun extractGaragePrefsRawInput(prefs: Preferences): GaragePrefsRawInput =
        GaragePrefsRawInput(
            vehicleProfilesJson = prefs[Keys.VEHICLE_PROFILES_JSON],
            forgottenVehiclePresetIdsRaw = prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS],
            garageInitialized = prefs[Keys.GARAGE_INITIALIZED] == true,
            legacyAvatarModelRaw = prefs[Keys.VEHICLE_AVATAR_MODEL],
            legacyPaintColorRaw = prefs[Keys.VEHICLE_PAINT_COLOR],
            legacyStripeStyleRaw = prefs[Keys.VEHICLE_STRIPE_STYLE]
        )

    internal fun isGarageAlreadyInitialized(prefs: Preferences): Boolean {
        if (prefs[Keys.GARAGE_INITIALIZED] == true) return true
        if (!prefs[Keys.VEHICLE_PROFILES_JSON].isNullOrBlank()) return true
        if (!prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS].isNullOrBlank()) return true
        return false
    }

    private fun decodeAndHydrateVehicleProfiles(
        raw: GaragePrefsRawInput
    ): Map<String, VehicleProfile> {
        val legacyModel = VehicleAvatarModel.fromStorageName(raw.legacyAvatarModelRaw)
        val legacyColor = raw.legacyPaintColorRaw?.let { VehiclePaintColor.fromStorageName(it) }
        val legacyStripe = VehicleStripeStyle.normalizeForModel(
            model = legacyModel,
            stripe = VehicleStripeStyle.fromStorageName(raw.legacyStripeStyleRaw)
        )
        val decoded = VehicleProfileJsonCodec.decode(raw.vehicleProfilesJson)
        val forgotten = decodeForgottenPresetIds(raw.forgottenVehiclePresetIdsRaw)
        val alreadyInitialized = raw.isGarageAlreadyInitialized
        val ensured = VehicleProfileClassifier.ensureBaseProfiles(
            stored = decoded,
            legacyModel = legacyModel,
            legacyColor = legacyColor,
            legacyStripe = legacyStripe,
            forgottenPresetIds = forgotten,
            activeProfileId = RadarAppState.activeVehicleProfile.value.id,
            isGarageInitialized = alreadyInitialized
        )
        RadarAppState.updateVehicleProfiles(
            profiles = ensured,
            forgottenPresets = forgotten,
            isGarageInitialized = alreadyInitialized
        )
        return ensured
    }

    val vehicleProfilesFlow: Flow<Map<String, VehicleProfile>> =
        context.radarSettingsDataStore.data
            .map { prefs -> extractGaragePrefsRawInput(prefs) }
            .distinctUntilChanged()
            .map { raw -> decodeAndHydrateVehicleProfiles(raw) }
            .distinctUntilChanged()

    private fun parseSettingsFromPreferences(prefs: Preferences): RadarHudSettings {
        val rawAppTheme = prefs[Keys.APP_THEME_MODE]
        val appThemeMode = AppThemeMode.entries.firstOrNull { it.name == rawAppTheme } ?: AppThemeMode.SYSTEM
        val rawMapMode = prefs[Keys.MAP_STYLE_MODE]
        val mapMode = MapStyleMode.entries.firstOrNull { it.name == rawMapMode } ?: MapStyleMode.AUTO
        val mapViewTheme = MapViewTheme.fromStorageName(prefs[Keys.MAP_VIEW_THEME])
        val rawPois = prefs[Keys.ENABLED_POI_CATEGORIES].orEmpty()
        val enabledPois = rawPois.split(',')
            .mapNotNull { token -> PoiCategory.entries.firstOrNull { it.name == token.trim() } }
            .toSet()
        val rawBsmMfrs = prefs[Keys.ENABLED_BSM_MANUFACTURERS]
        val enabledBsmMfrs = when {
            rawBsmMfrs == null -> BsmManufacturer.DEFAULT_ENABLED
            rawBsmMfrs == EMPTY_SET_SENTINEL || rawBsmMfrs.isBlank() -> emptySet()
            else -> rawBsmMfrs.split(',')
                .mapNotNull { token -> BsmManufacturer.entries.firstOrNull { it.name == token.trim() } }
                .toSet()
        }
        val cityMax = (prefs[Keys.CITY_MAX_MPH] ?: 40).coerceIn(15, 50)
        val highwayMin = (prefs[Keys.HIGHWAY_MIN_MPH] ?: 55).coerceIn(cityMax + 10, 80)
        return RadarHudSettings(
            appThemeMode = appThemeMode,
            alertThresholdMiles = prefs[Keys.ALERT_THRESHOLD_MILES] ?: 1.5f,
            corridorWidthMeters = prefs[Keys.CORRIDOR_WIDTH_METERS] ?: 45.0f,
            lookaheadMiles = prefs[Keys.LOOKAHEAD_MILES] ?: 5.0f,
            sabrePollingIntervalSec = prefs[Keys.SABRE_POLL_SEC] ?: 20,
            ttsEnabled = prefs[Keys.TTS_ENABLED] ?: true,
            audioDuckingEnabled = prefs[Keys.AUDIO_DUCKING] ?: true,
            preferredR8Address = prefs[Keys.PREFERRED_R8_ADDRESS] ?: "",
            mapStyleMode = mapMode,
            mapViewTheme = mapViewTheme,
            mapHeadingUp = prefs[Keys.MAP_HEADING_UP] ?: true,
            autoAiR8ThreatSummary = prefs[Keys.AUTO_AI_R8_THREAT_SUMMARY] ?: true,
            autoLockoutsEnabled = prefs[Keys.AUTO_LOCKOUTS_ENABLED] ?: true,
            autoLockoutPassCount = (prefs[Keys.AUTO_LOCKOUT_PASS_COUNT] ?: 3).coerceIn(2, 8),
            defaultLockoutRadiusMeters = (prefs[Keys.DEFAULT_LOCKOUT_RADIUS_METERS] ?: 150).coerceIn(100, 300),
            defaultLockoutHeadingConeDeg = (prefs[Keys.DEFAULT_LOCKOUT_HEADING_CONE_DEG] ?: 45).coerceIn(20, 60),
            ioKaGhostTailDurationSec = (prefs[Keys.IO_KA_GHOST_TAIL_DURATION_SEC] ?: 6).coerceIn(0, 10),
            hasMarkedSupportGiven = prefs[Keys.HAS_MARKED_SUPPORT_GIVEN] ?: false,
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
            xBandMinAlertBars = (prefs[Keys.X_BAND_MIN_ALERT_BARS]
                ?: RadarHudSettings.DEFAULT_X_BAND_MIN_ALERT_BARS)
                .coerceIn(
                    RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS,
                    RadarHudSettings.MAX_X_BAND_MIN_ALERT_BARS
                ),
            silentKBandAlerts = prefs[Keys.SILENT_K_BAND_ALERTS] ?: false,
            enabledPoiCategories = enabledPois,
            avoidTolls = prefs[Keys.AVOID_TOLLS] ?: false,
            avoidHighways = prefs[Keys.AVOID_HIGHWAYS] ?: false,
            alertTonesEnabled = prefs[Keys.ALERT_TONES_ENABLED] ?: true,
            geigerTicksEnabled = prefs[Keys.GEIGER_TICKS_ENABLED] ?: true,
            bsmFilterEnabled = prefs[Keys.BSM_FILTER_ENABLED] ?: true,
            bsmSuppressionThreshold = (prefs[Keys.BSM_SUPPRESSION_THRESHOLD] ?: 3).coerceIn(1, 8),
            enabledBsmManufacturers = enabledBsmMfrs,
            autoR8ModeEnabled = prefs[Keys.AUTO_R8_MODE_ENABLED] ?: false,
            cityMaxMph = cityMax,
            highwayMinMph = highwayMin,
            adaptivePollingEnabled = prefs[Keys.ADAPTIVE_POLLING_ENABLED] ?: true,
            riskScoreEnabled = prefs[Keys.RISK_SCORE_ENABLED] ?: true,
            averageSpeedZonesEnabled = prefs[Keys.AVERAGE_SPEED_ZONES_ENABLED] ?: true,
            speedAutoZoomEnabled = prefs[Keys.SPEED_AUTO_ZOOM_ENABLED] ?: true,
            highwayFollowZoomMode = resolveHighwayZoomDefaultTightMigration(
                alreadyMigrated = prefs[Keys.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98] == true,
                storedModeRaw = prefs[Keys.HIGHWAY_FOLLOW_ZOOM_MODE]
            ).resolvedMode,
            speedThresholdSuppressionEnabled = prefs[Keys.SPEED_THRESHOLD_SUPPRESSION_ENABLED] ?: true,
            speedThresholdMarginPercent = (prefs[Keys.SPEED_THRESHOLD_MARGIN_PERCENT] ?: 3).coerceIn(-15, 25),
            xKAutoMuteDelaySec = (prefs[Keys.XK_AUTO_MUTE_DELAY_SEC] ?: 4).coerceIn(0, 20),
            kaMrcdOtherAutoMuteDelaySec = (prefs[Keys.KA_MRCD_OTHER_AUTO_MUTE_DELAY_SEC] ?: 10).coerceIn(0, 20),
            heatmapWeakSignalThresholdTen = (prefs[Keys.HEATMAP_WEAK_SIGNAL_THRESHOLD_TEN] ?: 2).coerceIn(1, 4),
            showBreadcrumbs7Day = prefs[Keys.SHOW_BREADCRUMBS_7DAY] ?: true,
            arrivalDebriefDurationSec = (prefs[Keys.ARRIVAL_DEBRIEF_DURATION_SEC] ?: 20).coerceIn(0, 60),
            tbtHighwayAdvanceMiles = (prefs[Keys.TBT_HIGHWAY_ADVANCE_MILES] ?: 1.5f).coerceIn(0.5f, 3.0f),
            tbtSurfaceAdvanceFeet = (prefs[Keys.TBT_SURFACE_ADVANCE_FEET] ?: 750).coerceIn(300, 1500),
            showAltitudeInStatusPill = prefs[Keys.SHOW_ALTITUDE_IN_STATUS_PILL] ?: false,
            speedCameraAlertsEnabled = prefs[Keys.SPEED_CAMERA_ALERTS_ENABLED] ?: true,
            redLightCameraAlertsEnabled = prefs[Keys.RED_LIGHT_CAMERA_ALERTS_ENABLED] ?: true,
            cameraDownloadRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(
                prefs[Keys.CAMERA_DOWNLOAD_RADIUS_MI] ?: RadarHudSettings.DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI
            ),
            cameraWeeklyWifiAutoRefreshEnabled = prefs[Keys.CAMERA_WEEKLY_WIFI_AUTO_REFRESH_ENABLED] ?: true,
            overpassEndpointUrl = prefs[Keys.OVERPASS_ENDPOINT_URL]?.let { raw ->
                com.example.service.OverpassCameraClient.normalizeCustomEndpointUrl(raw) ?: raw.trim()
            }.orEmpty(),
            muteAllAlertsUnderSpeedLimit = prefs[Keys.MUTE_ALL_ALERTS_UNDER_SPEED_LIMIT] ?: false,
            machEHeadlightMode = MachEHeadlightMode.entries.firstOrNull {
                it.name == prefs[Keys.MACH_E_HEADLIGHT_MODE]
            } ?: MachEHeadlightMode.SUNRISE_SUNSET,
            headlightSolarOffsetMinutes = (prefs[Keys.HEADLIGHT_SOLAR_OFFSET_MIN] ?: 60).coerceIn(0, 100),
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            lastValidGpsLat = prefs[Keys.LAST_VALID_GPS_LAT],
            lastValidGpsLng = prefs[Keys.LAST_VALID_GPS_LNG],
            vehicleAvatarModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL]),
            vehiclePaintColor = prefs[Keys.VEHICLE_PAINT_COLOR]?.let { VehiclePaintColor.fromStorageName(it) }
                ?: VehiclePaintColor.VAPOR_BLUE,
            vehicleStripeStyle = VehicleStripeStyle.normalizeForModel(
                model = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL]),
                stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
            ),
            mustangBodyStyle = MustangBodyStyle.fromStorageName(prefs[Keys.MUSTANG_BODY_STYLE]),
            convertibleSoftTopColor = ConvertibleSoftTopColor.fromStorageName(prefs[Keys.CONVERTIBLE_SOFT_TOP_COLOR]),
            convertibleInteriorColor = ConvertibleInteriorColor.fromStorageName(prefs[Keys.CONVERTIBLE_INTERIOR_COLOR])
                ?: ConvertibleInteriorColor.defaultForModel(
                    VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL])
                ),
            convertibleRoofMode = ConvertibleRoofMode.fromStorageName(prefs[Keys.CONVERTIBLE_ROOF_MODE]),
            convertibleMinTempF = (prefs[Keys.CONVERTIBLE_MIN_TEMP_F]
                ?: VehicleAvatarAppearance.DEFAULT_CONVERTIBLE_MIN_TEMP_F)
                .coerceIn(
                    VehicleAvatarAppearance.MIN_CONVERTIBLE_TEMP_F,
                    VehicleAvatarAppearance.MAX_CONVERTIBLE_TEMP_F
                ),
            flexRoofFinish = FlexRoofFinish.fromStorageName(prefs[Keys.FLEX_ROOF_FINISH]),
            flexRoofRails = FlexRoofRails.fromStorageName(prefs[Keys.FLEX_ROOF_RAILS]),
            lucidRoofStyle = LucidRoofStyle.fromStorageName(prefs[Keys.LUCID_ROOF_STYLE]),
            lucidRoofArchTrim = LucidRoofArchTrim.fromStorageName(prefs[Keys.LUCID_ROOF_ARCH_TRIM]),
            mysteryVehicleVariant = MysteryVehicleVariant.fromStorageName(prefs[Keys.MYSTERY_VEHICLE_VARIANT]),
            mysteryTestAnimationsEnabled = prefs[Keys.MYSTERY_TEST_ANIMATIONS_ENABLED] ?: false,
            genericRoofStyle = GenericRoofStyle.fromStorageName(prefs[Keys.GENERIC_ROOF_STYLE]),
            sunroofPanelType = SunroofPanelType.fromStorageName(prefs[Keys.SUNROOF_PANEL_TYPE]),
            roofCargoBoxStyle = RoofCargoBoxStyle.fromStorageName(prefs[Keys.ROOF_CARGO_BOX_STYLE]),
            headlightTemp = HeadlightTemp.fromStorageName(prefs[Keys.HEADLIGHT_TEMP]),
            pickupCabStyle = PickupCabStyle.fromStorageName(prefs[Keys.PICKUP_CAB_STYLE]),
            pickupBedLength = PickupBedLength.fromStorageName(prefs[Keys.PICKUP_BED_LENGTH]),
            specialModEnabled = prefs[Keys.SPECIAL_MOD_ENABLED] ?: false,
            riderHelmetColor = RiderHelmetColor.fromStorageName(prefs[Keys.RIDER_HELMET_COLOR]),
            customBodyColorHex = CustomColorHexUtils.normalizeHex(prefs[Keys.CUSTOM_BODY_COLOR_HEX]),
            customStripeColorHex = CustomColorHexUtils.normalizeHex(prefs[Keys.CUSTOM_STRIPE_COLOR_HEX]),
            paintFinish = prefs[Keys.PAINT_FINISH]?.let { PaintFinish.fromStorageName(it) }
                ?: if (prefs[Keys.VEHICLE_PAINT_COLOR] == null) PaintFinish.METALLIC else PaintFinish.GLOSS,
            reactiveBrakeLightsEnabled = prefs[Keys.REACTIVE_BRAKE_LIGHTS_ENABLED]
                ?: VehicleAvatarAppearance.DEFAULT_REACTIVE_BRAKE_LIGHTS_ENABLED,
            reactiveAlertHaloMode = ReactiveAlertHaloMode.fromStorageName(prefs[Keys.REACTIVE_ALERT_HALO_MODE]),
            reactiveSlipstreamEnabled = prefs[Keys.REACTIVE_SLIPSTREAM_ENABLED]
                ?: VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_ENABLED,
            reactiveSlipstreamMinMph = VehicleAvatarAppearance.normalizeSlipstreamMinMph(
                prefs[Keys.REACTIVE_SLIPSTREAM_MIN_MPH]
                    ?: VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_MIN_MPH
            ),
            useMetricUnits = prefs[Keys.USE_METRIC_UNITS] ?: false,
            telemetrySlotMode = TelemetrySlotMode.fromStorageName(prefs[Keys.TELEMETRY_SLOT_MODE]),
            activeTelemetryGauge = ActiveTelemetryGauge.fromStorageName(prefs[Keys.ACTIVE_TELEMETRY_GAUGE]),
            telemetryTripMode = TelemetryTripMode.fromStorageName(prefs[Keys.TELEMETRY_TRIP_MODE]),
            showTelemetryGaugeOnAuto = prefs[Keys.SHOW_TELEMETRY_GAUGE_ON_AUTO] ?: true,
            gForceCometTailSeconds = (prefs[Keys.G_FORCE_COMET_TAIL_SEC]
                ?: TelemetryGaugeState.DEFAULT_COMET_TAIL_SECONDS)
                .coerceIn(
                    TelemetryGaugeState.MIN_COMET_TAIL_SECONDS,
                    TelemetryGaugeState.MAX_COMET_TAIL_SECONDS
                ),
            gForceCalibrationLatOffset = prefs[Keys.G_FORCE_CAL_LAT_OFFSET]
                ?.takeIf { it.isFinite() }?.coerceIn(-1.5, 1.5) ?: 0.0,
            gForceCalibrationLongOffset = prefs[Keys.G_FORCE_CAL_LONG_OFFSET]
                ?.takeIf { it.isFinite() }?.coerceIn(-1.5, 1.5) ?: 0.0,
            minTripDistanceMiles = (
                kotlin.math.round(
                    (prefs[Keys.MIN_TRIP_DISTANCE_MILES]
                        ?: RadarHudSettings.DEFAULT_MIN_TRIP_DISTANCE_MILES) * 20f
                ) / 20f
                ).coerceIn(
                    RadarHudSettings.MIN_TRIP_DISTANCE_MILES,
                    RadarHudSettings.MAX_TRIP_DISTANCE_MILES
                ),
            minTripDurationMinutes = (prefs[Keys.MIN_TRIP_DURATION_MINUTES]
                ?: RadarHudSettings.DEFAULT_MIN_TRIP_DURATION_MINUTES)
                .coerceIn(
                    RadarHudSettings.MIN_TRIP_DURATION_MINUTES,
                    RadarHudSettings.MAX_TRIP_DURATION_MINUTES
                ),
            diagnosticsUnlocked = prefs[Keys.DIAGNOSTICS_UNLOCKED] ?: false,
            cockpitUpcomingStepsCount = (prefs[Keys.COCKPIT_UPCOMING_STEPS_COUNT]
                ?: RadarHudSettings.DEFAULT_COCKPIT_UPCOMING_STEPS_COUNT)
                .coerceIn(
                    RadarHudSettings.MIN_COCKPIT_UPCOMING_STEPS_COUNT,
                    RadarHudSettings.MAX_COCKPIT_UPCOMING_STEPS_COUNT
                ),
            highwayPreGateLookaheadMiles = RadarHudSettings.snapHighwayPreGateLookaheadMiles(
                prefs[Keys.ENTHUSIAST_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES]
                    ?: RadarHudSettings.DEFAULT_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES
            ),
            cityPreGateLookaheadMiles = RadarHudSettings.snapCityPreGateLookaheadMiles(
                prefs[Keys.ENTHUSIAST_CITY_PRE_GATE_LOOKAHEAD_MILES]
                    ?: RadarHudSettings.DEFAULT_CITY_PRE_GATE_LOOKAHEAD_MILES
            ),
            highwayCompoundTurnGapMiles = RadarHudSettings.snapHighwayCompoundTurnGapMiles(
                prefs[Keys.ENTHUSIAST_HIGHWAY_COMPOUND_TURN_GAP_MILES]
                    ?: RadarHudSettings.DEFAULT_HIGHWAY_COMPOUND_TURN_GAP_MILES
            ),
            cityCompoundTurnGapMiles = RadarHudSettings.snapCityCompoundTurnGapMiles(
                prefs[Keys.ENTHUSIAST_CITY_COMPOUND_TURN_GAP_MILES]
                    ?: RadarHudSettings.DEFAULT_CITY_COMPOUND_TURN_GAP_MILES
            ),
            adapterType = AdapterType.fromStorageName(prefs[Keys.ADAPTER_TYPE]),
            lastPairedBleUuid = prefs[Keys.LAST_PAIRED_BLE_UUID] ?: "",
            unidenDetectorModel = UnidenDetectorModel.fromStorageName(prefs[Keys.UNIDEN_DETECTOR_MODEL]),
            volumeKeyQuickMuteEnabled = prefs[Keys.VOLUME_KEY_QUICK_MUTE_ENABLED] ?: false,
            topHudFontScale = TopHudFontScale.snap(
                prefs[Keys.TOP_HUD_FONT_SCALE] ?: TopHudFontScale.DEFAULT_SCALE
            ),
            phoneAlertCardSize = PhoneAlertCardSize.fromStorageKey(prefs[Keys.PHONE_ALERT_CARD_SIZE]),
            playCompliantAaLayoutEnabled = if (com.example.BuildConfig.IS_PLAY_STORE) {
                true
            } else {
                prefs[Keys.PLAY_COMPLIANT_AA_LAYOUT_ENABLED] ?: false
            },
            wazeAlertFilters = WazeAlertFilterConfig(
                policeEnabled = prefs[Keys.WAZE_FILTER_POLICE] ?: true,
                accidentsEnabled = prefs[Keys.WAZE_FILTER_ACCIDENTS] ?: true,
                roadClosuresEnabled = prefs[Keys.WAZE_FILTER_ROAD_CLOSURES] ?: true,
                roadHazardsEnabled = prefs[Keys.WAZE_FILTER_ROAD_HAZARDS] ?: true,
                shoulderCarEnabled = prefs[Keys.WAZE_FILTER_SHOULDER_CAR] ?: false,
                weatherHazardsEnabled = prefs[Keys.WAZE_FILTER_WEATHER_HAZARDS] ?: true,
                trafficJamsEnabled = prefs[Keys.WAZE_FILTER_TRAFFIC_JAMS] ?: true
            ),
            showRoadControlsEnabled = prefs[Keys.SHOW_ROAD_CONTROLS_ENABLED] ?: false,
            roadControlLearningEnabled = prefs[Keys.ROAD_CONTROL_LEARNING_ENABLED] ?: false,
            roadControlDownloadRadiusMi = com.example.service.sanitizeRoadControlRadiusMi(
                prefs[Keys.ROAD_CONTROL_DOWNLOAD_RADIUS_MI]
                    ?: com.example.service.DEFAULT_ROAD_CONTROL_RADIUS_MI
            ),
            roadControlWeeklyWifiAutoRefreshEnabled =
                prefs[Keys.ROAD_CONTROL_WEEKLY_WIFI_AUTO_REFRESH] ?: true,
            showWazeHeatmapEnabled = prefs[Keys.SHOW_WAZE_HEATMAP_ENABLED] ?: false,
            use24HourTime = prefs[Keys.USE_24_HOUR_TIME] ?: false,
            garageMuteAllowKa = prefs[Keys.GARAGE_MUTE_ALLOW_KA] ?: true,
            garageMuteAllowLaser = prefs[Keys.GARAGE_MUTE_ALLOW_LASER] ?: true,
            garageMuteAllowPop = prefs[Keys.GARAGE_MUTE_ALLOW_POP] ?: true,
            garagePriorityExemptZoneIds = (prefs[Keys.GARAGE_PRIORITY_EXEMPT_ZONE_IDS] ?: emptySet())
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet(),
            twistyRouteEnabled = prefs[Keys.TWISTY_ROUTE_ENABLED] ?: false,
            twistyWindingness = TwistyLevel.fromStorageName(prefs[Keys.TWISTY_WINDINGNESS]),
            twistyHilliness = TwistyLevel.fromStorageName(prefs[Keys.TWISTY_HILLINESS]),
            twistyMaxDetourCap = TwistyDetourCap.fromStorageName(prefs[Keys.TWISTY_MAX_DETOUR_CAP]),
            mapTileCacheMaxMb = sanitizeMapTileCacheMaxMb(
                prefs[Keys.MAP_TILE_CACHE_MAX_MB] ?: DEFAULT_MAP_TILE_CACHE_MAX_MB
            ),
            thinNavEnabled = prefs[Keys.THIN_NAV_ENABLED] ?: false,
            thinNavEtaDeadbandMinutes = RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(
                prefs[Keys.THIN_NAV_ETA_DEADBAND_MINUTES]
                    ?: RadarHudSettings.DEFAULT_THIN_NAV_ETA_DEADBAND_MINUTES
            )
        ).also { parsed ->
            val explicitSnoopChoice = if (prefs[Keys.CAR_HARDWARE_SNOOP_EXPLICIT_SET] == true) {
                prefs[Keys.CAR_HARDWARE_SNOOP_ENABLED]
            } else {
                null
            }
            runCatching {
                com.example.auto.CarHardwareSnoopLogger.syncDiagnosticsUnlocked(
                    context = context,
                    diagnosticsUnlocked = parsed.diagnosticsUnlocked,
                    explicitUserChoiceFromStore = explicitSnoopChoice
                )
            }
            val persistedLastSync = (prefs[Keys.ROAD_CONTROL_LAST_SYNC_MS] ?: 0L).coerceAtLeast(0L)
            if (persistedLastSync > 0L && _roadControlCacheSyncState.value.lastSyncEpochMs == 0L) {
                updateRoadControlCacheSyncState { current ->
                    if (current.lastSyncEpochMs == 0L) {
                        current.copy(lastSyncEpochMs = persistedLastSync)
                    } else {
                        current
                    }
                }
            }
        }
    }

    suspend fun saveCarHardwareSnoopUserChoice(enabled: Boolean) {
        com.example.auto.CarHardwareSnoopLogger.setUserEnabled(context, enabled)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.CAR_HARDWARE_SNOOP_EXPLICIT_SET] = true
            prefs[Keys.CAR_HARDWARE_SNOOP_ENABLED] = enabled
        }
    }

    private fun readIsolatedEnthusiastTurnTolerances(
        prefs: Preferences,
        base: RadarHudSettings
    ): RadarHudSettings {
        return base.copy(
            highwayPreGateLookaheadMiles = RadarHudSettings.snapHighwayPreGateLookaheadMiles(
                prefs[Keys.ENTHUSIAST_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES]
                    ?: base.clampedHighwayPreGateLookaheadMiles
            ),
            cityPreGateLookaheadMiles = RadarHudSettings.snapCityPreGateLookaheadMiles(
                prefs[Keys.ENTHUSIAST_CITY_PRE_GATE_LOOKAHEAD_MILES]
                    ?: base.clampedCityPreGateLookaheadMiles
            ),
            highwayCompoundTurnGapMiles = RadarHudSettings.snapHighwayCompoundTurnGapMiles(
                prefs[Keys.ENTHUSIAST_HIGHWAY_COMPOUND_TURN_GAP_MILES]
                    ?: base.clampedHighwayCompoundTurnGapMiles
            ),
            cityCompoundTurnGapMiles = RadarHudSettings.snapCityCompoundTurnGapMiles(
                prefs[Keys.ENTHUSIAST_CITY_COMPOUND_TURN_GAP_MILES]
                    ?: base.clampedCityCompoundTurnGapMiles
            )
        )
    }

    private fun parseDriverModeProfilesFromPreferences(
        prefs: Preferences,
        liveSettings: RadarHudSettings = parseSettingsFromPreferences(prefs)
    ): DriverModeProfilesState {
        // Default existing installs upgrading from v34 (where ACTIVE_DRIVER_MODE is unset) to ENTHUSIAST
        val activeMode = DriverMode.fromStorageName(prefs[Keys.ACTIVE_DRIVER_MODE])
        if (prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true) {
            return DriverModeProfilesState(
                activeMode = activeMode,
                enthusiastProfile = liveSettings,
                standardProfile = liveSettings
            )
        }

        val enthusiastLegacy = if (activeMode == DriverMode.ENTHUSIAST) {
            null
        } else {
            val isHighwayZoomMigrated = prefs[Keys.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98] == true
            val rawEnthusiastJson = if (isHighwayZoomMigrated) {
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON]
            } else {
                rewriteProfileSnapshotHighwayZoomToTight(prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON])
            }
            rawEnthusiastJson?.let { raw ->
                readIsolatedEnthusiastTurnTolerances(
                    prefs = prefs,
                    base = DriverModeSilo.mergeProfileOntoGlobalState(
                        profileSnapshot = DriverModeSilo.decodeProfileSnapshot(raw, liveSettings),
                        currentGlobal = liveSettings
                    )
                )
            }
        }

        val unifiedSettings = DriverModeSilo.migrateToUnifiedSettings(
            activeMode = activeMode,
            liveSettings = liveSettings,
            enthusiastProfile = enthusiastLegacy
        )

        return DriverModeProfilesState(
            activeMode = activeMode,
            enthusiastProfile = unifiedSettings,
            standardProfile = unifiedSettings
        )
    }

    private fun parseAiModelOverridesFromPreferences(prefs: Preferences): AiModelOverrides {
        val tier = AiKeyTier.fromStorageName(prefs[Keys.AI_KEY_TIER])
        return AiModelOverrides(
            aiCopilotModelId = AiModelOverrides.normalizeCopilotModelId(
                prefs[Keys.AI_COPILOT_MODEL_ID],
                AiModelOverrides.defaultCopilotModelForTier(tier)
            ),
            aiTaggingModelId = AiModelOverrides.normalizeTaggingModelId(
                prefs[Keys.AI_TAGGING_MODEL_ID],
                tier
            ),
            aiKeyTier = tier
        )
    }

    val aiModelOverridesFlow: Flow<AiModelOverrides> = context.radarSettingsDataStore.data
        .map { prefs -> parseAiModelOverridesFromPreferences(prefs) }
        .distinctUntilChanged()

    val aiCopilotModelIdFlow: Flow<String> = aiModelOverridesFlow
        .map { it.normalizedCopilotModelId }
        .distinctUntilChanged()

    val aiTaggingModelIdFlow: Flow<String> = aiModelOverridesFlow
        .map { it.normalizedTaggingModelId }
        .distinctUntilChanged()

    val aiKeyTierFlow: Flow<AiKeyTier> = aiModelOverridesFlow
        .map { it.aiKeyTier }
        .distinctUntilChanged()

    private fun parseBanditModePreferencesFromPreferences(prefs: Preferences): BanditModePreferences {
        return BanditModePreferences(
            banditModeEnabled = prefs[Keys.BANDIT_MODE_ENABLED]
                ?: BanditModePreferences.DEFAULT_BANDIT_MODE_ENABLED,
            banditCarAvatarEnabled = prefs[Keys.BANDIT_CAR_AVATAR_ENABLED]
                ?: BanditModePreferences.DEFAULT_BANDIT_CAR_AVATAR_ENABLED,
            banditAlertFlashesEnabled = prefs[Keys.BANDIT_ALERT_FLASHES_ENABLED]
                ?: BanditModePreferences.DEFAULT_BANDIT_ALERT_FLASHES_ENABLED,
            banditVoicePromptsEnabled = prefs[Keys.BANDIT_VOICE_PROMPTS_ENABLED]
                ?: BanditModePreferences.DEFAULT_BANDIT_VOICE_PROMPTS_ENABLED,
            banditRogerBeepEnabled = prefs[Keys.BANDIT_ROGER_BEEP_ENABLED]
                ?: BanditModePreferences.DEFAULT_BANDIT_ROGER_BEEP_ENABLED
        )
    }

    val banditModePreferencesFlow: Flow<BanditModePreferences> = context.radarSettingsDataStore.data
        .map { prefs -> parseBanditModePreferencesFromPreferences(prefs) }
        .distinctUntilChanged()

    val banditModeEnabledFlow: Flow<Boolean> = banditModePreferencesFlow
        .map { it.banditModeEnabled }
        .distinctUntilChanged()

    val banditCarAvatarEnabledFlow: Flow<Boolean> = banditModePreferencesFlow
        .map { it.banditCarAvatarEnabled }
        .distinctUntilChanged()

    val banditAlertFlashesEnabledFlow: Flow<Boolean> = banditModePreferencesFlow
        .map { it.banditAlertFlashesEnabled }
        .distinctUntilChanged()

    val banditVoicePromptsEnabledFlow: Flow<Boolean> = banditModePreferencesFlow
        .map { it.banditVoicePromptsEnabled }
        .distinctUntilChanged()

    val banditRogerBeepEnabledFlow: Flow<Boolean> = banditModePreferencesFlow
        .map { it.banditRogerBeepEnabled }
        .distinctUntilChanged()

    private fun parseCockpitThemeStateFromPreferences(
        prefs: Preferences
    ): com.example.theme.CockpitThemeState {
        val activeId = prefs[Keys.ACTIVE_COCKPIT_THEME_ID]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: com.example.theme.CockpitThemeSpec.DEFAULT_THEME_ID
        val customThemes = com.example.theme.CockpitThemePersistenceCodec.decodeCustomThemes(
            prefs[Keys.INSTALLED_CUSTOM_THEMES_JSON]
        )
        val swatches = com.example.theme.CockpitThemePersistenceCodec.decodeSelectedSwatches(
            prefs[Keys.THEME_SELECTED_SWATCHES_JSON]
        )
        return com.example.theme.CockpitThemeState(
            activeThemeId = activeId,
            customThemes = customThemes,
            selectedSwatchIndices = swatches,
            themeAudioCuesEnabled = prefs[Keys.THEME_AUDIO_CUES_ENABLED] ?: true,
            themeCarAvatarEnabled = prefs[Keys.THEME_CAR_AVATAR_ENABLED] ?: true,
            themeVoicePromptsEnabled = prefs[Keys.THEME_VOICE_PROMPTS_ENABLED] ?: true
        ).normalized()
    }

    val cockpitThemeStateFlow: Flow<com.example.theme.CockpitThemeState> =
        context.radarSettingsDataStore.data
            .map { prefs -> parseCockpitThemeStateFromPreferences(prefs) }
            .distinctUntilChanged()

    private fun parsePitWallPreferencesFromPreferences(
        prefs: Preferences
    ): com.example.theme.PitWallPreferences {
        val raceClass = com.example.theme.PitWallRaceClass.fromStorageKey(prefs[Keys.PIT_WALL_RACE_CLASS])
        val rawIndex = prefs[Keys.PIT_WALL_LIVERY_INDEX]
            ?: com.example.theme.PitWallPreferences.DEFAULT_PIT_WALL_LIVERY_INDEX
        val rawCarNumber = prefs[Keys.PIT_WALL_CAR_NUMBER]
            ?: com.example.theme.PitWallPreferences.DEFAULT_PIT_WALL_CAR_NUMBER
        return com.example.theme.PitWallPreferences(
            pitWallCarAvatarEnabled = prefs[Keys.PIT_WALL_CAR_AVATAR_ENABLED]
                ?: com.example.theme.PitWallPreferences.DEFAULT_PIT_WALL_CAR_AVATAR_ENABLED,
            pitWallRaceClass = raceClass,
            pitWallLiveryIndex = raceClass.clampLiveryIndex(rawIndex),
            pitWallCarNumber = com.example.theme.PitWallPreferences.sanitizeCarNumber(rawCarNumber)
        ).normalized()
    }

    val pitWallPreferencesFlow: Flow<com.example.theme.PitWallPreferences> =
        context.radarSettingsDataStore.data
            .map { prefs -> parsePitWallPreferencesFromPreferences(prefs) }
            .distinctUntilChanged()

    val pitWallCarAvatarEnabledFlow: Flow<Boolean> =
        pitWallPreferencesFlow
            .map { it.pitWallCarAvatarEnabled }
            .distinctUntilChanged()

    val pitWallRaceClassFlow: Flow<com.example.theme.PitWallRaceClass> =
        pitWallPreferencesFlow
            .map { it.pitWallRaceClass }
            .distinctUntilChanged()

    val pitWallLiveryIndexFlow: Flow<Int> =
        pitWallPreferencesFlow
            .map { it.clampedLiveryIndex }
            .distinctUntilChanged()

    val pitWallCarNumberFlow: Flow<String> =
        pitWallPreferencesFlow
            .map { it.sanitizedCustomCarNumber }
            .distinctUntilChanged()

    private fun parseTopHudFontScaleFromPreferences(prefs: Preferences): Float {
        return TopHudFontScale.snap(
            prefs[Keys.TOP_HUD_FONT_SCALE] ?: TopHudFontScale.DEFAULT_SCALE
        )
    }

    val topHudFontScaleFlow: Flow<Float> =
        context.radarSettingsDataStore.data
            .map { prefs -> parseTopHudFontScaleFromPreferences(prefs) }
            .distinctUntilChanged()

    private fun parsePlayCompliantAaLayoutEnabledFromPreferences(prefs: Preferences): Boolean {
        return if (com.example.BuildConfig.IS_PLAY_STORE) {
            true
        } else {
            prefs[Keys.PLAY_COMPLIANT_AA_LAYOUT_ENABLED] ?: false
        }
    }

    val playCompliantAaLayoutEnabledFlow: Flow<Boolean> =
        context.radarSettingsDataStore.data
            .map { prefs -> parsePlayCompliantAaLayoutEnabledFromPreferences(prefs) }
            .distinctUntilChanged()

    val use24HourTimeFlow: Flow<Boolean> =
        context.radarSettingsDataStore.data
            .map { prefs -> prefs[Keys.USE_24_HOUR_TIME] ?: false }
            .distinctUntilChanged()

    val diagnosticExportSanitizedFlow: Flow<Boolean> =
        context.radarSettingsDataStore.data
            .map { prefs -> prefs[Keys.DIAGNOSTIC_EXPORT_SANITIZED] ?: true }
            .distinctUntilChanged()

    private fun decodeLastSeenAaViewportDiagnostics(
        rawJson: String?
    ): AaViewportDiagnosticsSnapshot? {
        val decoded = AaViewportDiagnosticsSnapshot.JsonCodec.decode(rawJson)
            ?.takeIf { it.hasValidSurface }
            ?.asDisconnectedLastSeen()
        syncPersistedViewportGeometryKeyFromDisk(decoded?.geometryKey)
        return decoded
    }

    private fun parseLastSeenAaViewportDiagnosticsFromPreferences(
        prefs: Preferences
    ): AaViewportDiagnosticsSnapshot? =
        decodeLastSeenAaViewportDiagnostics(prefs[Keys.LAST_SEEN_AA_VIEWPORT_JSON])

    val lastSeenAaViewportDiagnosticsFlow: Flow<AaViewportDiagnosticsSnapshot?> =
        context.radarSettingsDataStore.data
            .map { prefs -> prefs[Keys.LAST_SEEN_AA_VIEWPORT_JSON] }
            .distinctUntilChanged()
            .map { rawJson ->
                decodeLastSeenAaViewportDiagnostics(rawJson).also { loaded ->
                    RadarAppState.hydrateLastSeenAaViewportDiagnosticsIfEmpty(loaded)
                }
            }
            .distinctUntilChanged()

    suspend fun saveLastSeenAaViewportDiagnostics(snapshot: AaViewportDiagnosticsSnapshot) {
        if (!snapshot.hasValidSurface) return
        val toPersist = snapshot.asDisconnectedLastSeen()
        val targetKey = toPersist.geometryKey
        val alreadyPersistedFast = synchronized(viewportPersistLock) {
            if (targetKey == lastPersistedGeometryKey && !viewportWriteMutex.isLocked) {
                viewportDebounceJob?.cancel()
                viewportDebounceJob = null
                pendingViewportSnapshot = null
                true
            } else {
                false
            }
        }
        if (alreadyPersistedFast) {
            RadarAppState.hydrateLastSeenAaViewportDiagnosticsIfEmpty(toPersist)
            return
        }
        viewportWriteMutex.withLock {
            val skipDiskWrite = synchronized(viewportPersistLock) {
                if (pendingViewportSnapshot?.geometryKey == targetKey ||
                    targetKey == lastPersistedGeometryKey
                ) {
                    viewportDebounceJob?.cancel()
                    viewportDebounceJob = null
                    pendingViewportSnapshot = null
                }
                targetKey == lastPersistedGeometryKey
            }
            if (!skipDiskWrite) {
                val encoded = AaViewportDiagnosticsSnapshot.JsonCodec.encode(toPersist)
                context.radarSettingsDataStore.edit { prefs ->
                    prefs[Keys.LAST_SEEN_AA_VIEWPORT_JSON] = encoded
                }
                synchronized(viewportPersistLock) {
                    lastPersistedGeometryKey = targetKey
                }
            }
        }
        RadarAppState.hydrateLastSeenAaViewportDiagnosticsIfEmpty(toPersist)
    }

    private fun hasOnlyMigrationKeys(prefs: Preferences): Boolean =
        prefs.asMap().keys.all {
            it == Keys.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98 ||
                it == Keys.UNIFIED_SETTINGS_MIGRATED_V105 ||
                it == Keys.LAST_SEEN_AA_VIEWPORT_JSON
        }

    /**
     * One-time v98 migration that moves existing installs from the legacy `WIDE` default to
     * [HighwayFollowZoomMode.TIGHT] (including siloed driver-mode profile snapshots) and sets
     * `highway_zoom_default_tight_migrated_v98 = true`. Once migrated, subsequent user choices
     * of [HighwayFollowZoomMode.WIDE] are never overwritten.
     */
    suspend fun ensureHighwayZoomDefaultTightMigratedOnce(): HighwayZoomTightMigrationResult {
        val current = context.radarSettingsDataStore.data.first()
        if (current[Keys.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98] == true) {
            return resolveHighwayZoomDefaultTightMigration(
                alreadyMigrated = true,
                storedModeRaw = current[Keys.HIGHWAY_FOLLOW_ZOOM_MODE],
                enthusiastProfileJson = current[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON],
                standardProfileJson = current[Keys.STANDARD_PROFILE_SNAPSHOT_JSON]
            )
        }
        var result = resolveHighwayZoomDefaultTightMigration(
            alreadyMigrated = true,
            storedModeRaw = null
        )
        context.radarSettingsDataStore.edit { prefs ->
            val decision = resolveHighwayZoomDefaultTightMigration(
                alreadyMigrated = prefs[Keys.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98] == true,
                storedModeRaw = prefs[Keys.HIGHWAY_FOLLOW_ZOOM_MODE],
                enthusiastProfileJson = prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON],
                standardProfileJson = prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON]
            )
            if (decision.didMigrate) {
                if (!hasOnlyMigrationKeys(prefs)) {
                    prefs[Keys.HIGHWAY_FOLLOW_ZOOM_MODE] = decision.resolvedMode.name
                    decision.migratedEnthusiastProfileJson?.let { migratedJson ->
                        prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = migratedJson
                    }
                    decision.migratedStandardProfileJson?.let { migratedJson ->
                        prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = migratedJson
                    }
                }
                prefs[Keys.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98] = decision.markMigratedFlag
            }
            result = decision
        }
        return result
    }

    /**
     * One-time v105 Option A migration folding legacy siloed `enthusiastProfile` / `standardProfile`
     * snapshots into one unified shared settings state without wiping user customizations, then
     * setting `unified_settings_migrated_v105 = true`.
     */
    suspend fun ensureUnifiedSettingsMigratedOnce(): UnifiedSettingsMigrationResult {
        val current = context.radarSettingsDataStore.data.first()
        if (current[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true) {
            return UnifiedSettingsMigrationResult(
                didMigrate = false,
                migratedSettings = RadarAppState.settings.value,
                markMigratedFlag = true
            )
        }
        var result = UnifiedSettingsMigrationResult(
            didMigrate = false,
            migratedSettings = RadarAppState.settings.value,
            markMigratedFlag = true
        )
        context.radarSettingsDataStore.edit { prefs ->
            if (prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true) {
                result = UnifiedSettingsMigrationResult(
                    didMigrate = false,
                    migratedSettings = RadarAppState.settings.value,
                    markMigratedFlag = true
                )
            } else {
                val live = parseSettingsFromPreferences(prefs)
                val modeState = parseDriverModeProfilesFromPreferences(prefs, live)
                val unified = modeState.unifiedSettings
                if (!hasOnlyMigrationKeys(prefs)) {
                    writeSettingsToPreferences(prefs, unified)
                    writeEnthusiastTurnTolerancesToPreferences(prefs, unified)
                    val encodedUnified = DriverModeSilo.encodeProfileSnapshot(unified)
                    prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encodedUnified
                    prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encodedUnified
                }
                prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
                result = UnifiedSettingsMigrationResult(
                    didMigrate = true,
                    migratedSettings = unified,
                    markMigratedFlag = true
                )
            }
        }
        return result
    }

    private fun projectSettingsForInMemoryUpdate(
        itUnified: RadarHudSettings
    ): RadarHudSettings {
        val gpsPreserved = RadarAppState.preserveFresherInMemoryGpsFix(
            loaded = itUnified,
            currentInMemory = RadarAppState.settings.value
        )
        return RadarAppState.resolveEffectiveProfileForSettingsProjection()?.let {
            RadarAppState.projectProfileAppearanceOntoSettings(gpsPreserved, it)
        } ?: gpsPreserved
    }

    suspend fun saveUse24HourTime(enabled: Boolean): Boolean {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.USE_24_HOUR_TIME] = enabled
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            updatedSettings = currentModeState.unifiedSettings
            updatedModeState = currentModeState
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(it)) }
        return enabled
    }

    suspend fun setGarageMuteAllowKa(enabled: Boolean): Boolean {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.GARAGE_MUTE_ALLOW_KA] = enabled
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            updatedSettings = currentModeState.unifiedSettings
            updatedModeState = currentModeState
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(it)) }
        return enabled
    }

    suspend fun setGarageMuteAllowLaser(enabled: Boolean): Boolean {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.GARAGE_MUTE_ALLOW_LASER] = enabled
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            updatedSettings = currentModeState.unifiedSettings
            updatedModeState = currentModeState
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(it)) }
        return enabled
    }

    suspend fun setGarageMuteAllowPop(enabled: Boolean): Boolean {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.GARAGE_MUTE_ALLOW_POP] = enabled
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            updatedSettings = currentModeState.unifiedSettings
            updatedModeState = currentModeState
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(it)) }
        return enabled
    }

    suspend fun setGarageZonePriorityExempt(zoneId: String, exempt: Boolean): Set<String> {
        val cleanZoneId = zoneId.trim()
        var updatedExemptIds: Set<String> = emptySet()
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val existing = (prefs[Keys.GARAGE_PRIORITY_EXEMPT_ZONE_IDS] ?: emptySet())
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toMutableSet()
            if (cleanZoneId.isNotEmpty()) {
                if (exempt) {
                    existing.add(cleanZoneId)
                } else {
                    existing.remove(cleanZoneId)
                }
            }
            updatedExemptIds = existing.toSet()
            if (updatedExemptIds.isEmpty()) {
                prefs.remove(Keys.GARAGE_PRIORITY_EXEMPT_ZONE_IDS)
            } else {
                prefs[Keys.GARAGE_PRIORITY_EXEMPT_ZONE_IDS] = updatedExemptIds
            }
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            updatedSettings = currentModeState.unifiedSettings
            updatedModeState = currentModeState
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(it)) }
        return updatedExemptIds
    }

    suspend fun setTwistyRouteEnabled(enabled: Boolean): Boolean {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            prefs[Keys.TWISTY_ROUTE_ENABLED] = enabled
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val unified = currentModeState.unifiedSettings.copy(twistyRouteEnabled = enabled)
            if (!wasMigrated) {
                writeSettingsToPreferences(prefs, unified)
                writeEnthusiastTurnTolerancesToPreferences(prefs, unified)
                val encoded = DriverModeSilo.encodeProfileSnapshot(unified)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encoded
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encoded
            }
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            updatedSettings = unified
            updatedModeState = currentModeState.copy(enthusiastProfile = unified, standardProfile = unified)
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { itUnified ->
            RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(itUnified))
        }
        return enabled
    }

    suspend fun setTwistyWindingness(level: TwistyLevel): TwistyLevel {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            prefs[Keys.TWISTY_WINDINGNESS] = level.name
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val unified = currentModeState.unifiedSettings.copy(twistyWindingness = level)
            if (!wasMigrated) {
                writeSettingsToPreferences(prefs, unified)
                writeEnthusiastTurnTolerancesToPreferences(prefs, unified)
                val encoded = DriverModeSilo.encodeProfileSnapshot(unified)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encoded
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encoded
            }
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            updatedSettings = unified
            updatedModeState = currentModeState.copy(enthusiastProfile = unified, standardProfile = unified)
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { itUnified ->
            RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(itUnified))
        }
        return level
    }

    suspend fun setTwistyHilliness(level: TwistyLevel): TwistyLevel {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            prefs[Keys.TWISTY_HILLINESS] = level.name
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val unified = currentModeState.unifiedSettings.copy(twistyHilliness = level)
            if (!wasMigrated) {
                writeSettingsToPreferences(prefs, unified)
                writeEnthusiastTurnTolerancesToPreferences(prefs, unified)
                val encoded = DriverModeSilo.encodeProfileSnapshot(unified)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encoded
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encoded
            }
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            updatedSettings = unified
            updatedModeState = currentModeState.copy(enthusiastProfile = unified, standardProfile = unified)
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { itUnified ->
            RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(itUnified))
        }
        return level
    }

    suspend fun setTwistyMaxDetourCap(cap: TwistyDetourCap): TwistyDetourCap {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            prefs[Keys.TWISTY_MAX_DETOUR_CAP] = cap.name
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val unified = currentModeState.unifiedSettings.copy(twistyMaxDetourCap = cap)
            if (!wasMigrated) {
                writeSettingsToPreferences(prefs, unified)
                writeEnthusiastTurnTolerancesToPreferences(prefs, unified)
                val encoded = DriverModeSilo.encodeProfileSnapshot(unified)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encoded
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encoded
            }
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            updatedSettings = unified
            updatedModeState = currentModeState.copy(enthusiastProfile = unified, standardProfile = unified)
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { itUnified ->
            RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(itUnified))
        }
        return cap
    }

    suspend fun setMapTileCacheMaxMb(mb: Int): Int {
        val sanitized = sanitizeMapTileCacheMaxMb(mb)
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            prefs[Keys.MAP_TILE_CACHE_MAX_MB] = sanitized
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val unified = currentModeState.unifiedSettings.copy(mapTileCacheMaxMb = sanitized)
            if (!wasMigrated) {
                writeSettingsToPreferences(prefs, unified)
                writeEnthusiastTurnTolerancesToPreferences(prefs, unified)
                val encoded = DriverModeSilo.encodeProfileSnapshot(unified)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encoded
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encoded
            }
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            updatedSettings = unified
            updatedModeState = currentModeState.copy(enthusiastProfile = unified, standardProfile = unified)
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { itUnified ->
            RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(itUnified))
        }
        return sanitized
    }

    suspend fun setThinNavEnabled(enabled: Boolean): Boolean {
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            prefs[Keys.THIN_NAV_ENABLED] = enabled
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val unified = currentModeState.unifiedSettings.copy(thinNavEnabled = enabled)
            if (!wasMigrated) {
                writeSettingsToPreferences(prefs, unified)
                writeEnthusiastTurnTolerancesToPreferences(prefs, unified)
                val encoded = DriverModeSilo.encodeProfileSnapshot(unified)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encoded
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encoded
            }
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            updatedSettings = unified
            updatedModeState = currentModeState.copy(enthusiastProfile = unified, standardProfile = unified)
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { itUnified ->
            RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(itUnified))
        }
        return enabled
    }

    suspend fun setThinNavEtaDeadbandMinutes(minutes: Int): Int {
        val sanitized = RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(minutes)
        var updatedSettings: RadarHudSettings? = null
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            prefs[Keys.THIN_NAV_ETA_DEADBAND_MINUTES] = sanitized
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val unified = currentModeState.unifiedSettings.copy(thinNavEtaDeadbandMinutes = sanitized)
            if (!wasMigrated) {
                writeSettingsToPreferences(prefs, unified)
                writeEnthusiastTurnTolerancesToPreferences(prefs, unified)
                val encoded = DriverModeSilo.encodeProfileSnapshot(unified)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encoded
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encoded
            }
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            updatedSettings = unified
            updatedModeState = currentModeState.copy(enthusiastProfile = unified, standardProfile = unified)
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        updatedSettings?.let { itUnified ->
            RadarAppState.updateSettings(projectSettingsForInMemoryUpdate(itUnified))
        }
        return sanitized
    }

    val driverModeStateFlow: Flow<DriverModeProfilesState> = context.radarSettingsDataStore.data
        .onStart {
            runCatching { ensureHighwayZoomDefaultTightMigratedOnce() }
            runCatching { ensureUnifiedSettingsMigratedOnce() }
        }
        .map { prefs ->
            val liveSettings = parseSettingsFromPreferences(prefs)
            val state = parseDriverModeProfilesFromPreferences(prefs, liveSettings)
            RadarAppState.updateDriverModeState(state)
            state
        }
        .distinctUntilChanged()

    val settingsFlow: Flow<RadarHudSettings> = context.radarSettingsDataStore.data
        .onStart {
            runCatching { ensureHighwayZoomDefaultTightMigratedOnce() }
            runCatching { ensureUnifiedSettingsMigratedOnce() }
        }
        .map { prefs ->
            val liveSettings = parseSettingsFromPreferences(prefs)
            val modeState = parseDriverModeProfilesFromPreferences(prefs, liveSettings)
            RadarAppState.updateDriverModeState(modeState)
            if (!RadarAppState.isAiModelOverridesHydrated()) {
                RadarAppState.updateAiModelOverrides(parseAiModelOverridesFromPreferences(prefs))
            }
            if (!RadarAppState.isBanditModePreferencesHydrated()) {
                RadarAppState.updateBanditModePreferences(parseBanditModePreferencesFromPreferences(prefs))
            }
            if (!RadarAppState.isCockpitThemeStateHydrated()) {
                RadarAppState.updateCockpitThemeState(parseCockpitThemeStateFromPreferences(prefs))
            }
            if (!RadarAppState.isPitWallPreferencesHydrated()) {
                RadarAppState.updatePitWallPreferences(parsePitWallPreferencesFromPreferences(prefs))
            }
            if (!RadarAppState.isTopHudFontScaleHydrated()) {
                RadarAppState.updateTopHudFontScale(parseTopHudFontScaleFromPreferences(prefs))
            }
            if (!RadarAppState.isPlayCompliantAaLayoutEnabledHydrated()) {
                RadarAppState.updatePlayCompliantAaLayoutEnabled(
                    parsePlayCompliantAaLayoutEnabledFromPreferences(prefs)
                )
            }
            if (!RadarAppState.isParkedVehiclePinsHydrated()) {
                RadarAppState.hydrateParkedVehiclePins(
                    ParkedVehiclePinJsonCodec.decode(prefs[Keys.PARKED_VEHICLE_PINS_JSON])
                )
            }
            if (RadarAppState.aaViewportDiagnostics.value == null) {
                RadarAppState.hydrateLastSeenAaViewportDiagnosticsIfEmpty(
                    parseLastSeenAaViewportDiagnosticsFromPreferences(prefs)
                )
            }
            modeState.unifiedSettings
        }
        .distinctUntilChanged()

    /**
     * Cancels any stale pre-restore pending Android Auto viewport debounce, ensures one-time
     * preferences migrations have run on the restored store, and reads restored DataStore state
     * once to rehydrate vehicles, projected settings, driver mode, auxiliary preferences, and
     * restored `[LAST SEEN]` viewport diagnostics into [RadarAppState].
     */
    suspend fun flushPendingViewportAndRehydrateAfterRestore() {
        cancelPendingLastSeenAaViewportForRestore()
        viewportWriteMutex.withLock {
            cancelPendingLastSeenAaViewportForRestore()
        }
        ensureHighwayZoomDefaultTightMigratedOnce()
        ensureUnifiedSettingsMigratedOnce()
        val prefs = context.radarSettingsDataStore.data.first()
        decodeAndHydrateVehicleProfiles(extractGaragePrefsRawInput(prefs))
        val liveSettings = parseSettingsFromPreferences(prefs)
        val restoredDriverMode = parseDriverModeProfilesFromPreferences(prefs, liveSettings)
        val restoredSettings = restoredDriverMode.unifiedSettings
        RadarAppState.updateDriverModeState(restoredDriverMode)
        val projectedRestoredSettings = RadarAppState.resolveEffectiveProfileForSettingsProjection()?.let {
            RadarAppState.projectProfileAppearanceOntoSettings(restoredSettings, it)
        } ?: restoredSettings
        RadarAppState.updateSettings(projectedRestoredSettings)
        RadarAppState.updateAiModelOverrides(parseAiModelOverridesFromPreferences(prefs))
        RadarAppState.updateBanditModePreferences(parseBanditModePreferencesFromPreferences(prefs))
        RadarAppState.updateCockpitThemeState(parseCockpitThemeStateFromPreferences(prefs))
        RadarAppState.updatePitWallPreferences(parsePitWallPreferencesFromPreferences(prefs))
        RadarAppState.updateTopHudFontScale(parseTopHudFontScaleFromPreferences(prefs))
        RadarAppState.updatePlayCompliantAaLayoutEnabled(
            parsePlayCompliantAaLayoutEnabledFromPreferences(prefs)
        )
        RadarAppState.updateDiagnosticExportSanitized(
            prefs[Keys.DIAGNOSTIC_EXPORT_SANITIZED] ?: true
        )
        RadarAppState.hydrateParkedVehiclePins(
            ParkedVehiclePinJsonCodec.decode(prefs[Keys.PARKED_VEHICLE_PINS_JSON])
        )
        RadarAppState.updateTrafficCameraDbStatus(parseTrafficCameraDbStatus(prefs))
        RadarAppState.updateHasCompletedFirstInstallSetup(resolveFirstInstallSetupCompleted(prefs))
        val restoredViewport = parseLastSeenAaViewportDiagnosticsFromPreferences(prefs)
        synchronized(viewportPersistLock) {
            lastPersistedGeometryKey = restoredViewport?.geometryKey
        }
        RadarAppState.rehydrateRestoredLastSeenAaViewportDiagnostics(restoredViewport)
    }

    private fun writeSettingsToPreferences(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        settings: RadarHudSettings
    ) {
        prefs[Keys.APP_THEME_MODE] = settings.appThemeMode.name
        prefs[Keys.ALERT_THRESHOLD_MILES] = settings.alertThresholdMiles
        prefs[Keys.CORRIDOR_WIDTH_METERS] = settings.corridorWidthMeters
        prefs[Keys.LOOKAHEAD_MILES] = settings.lookaheadMiles
        prefs[Keys.SABRE_POLL_SEC] = settings.sabrePollingIntervalSec
        prefs[Keys.TTS_ENABLED] = settings.ttsEnabled
        prefs[Keys.AUDIO_DUCKING] = settings.audioDuckingEnabled
        prefs[Keys.PREFERRED_R8_ADDRESS] = settings.preferredR8Address
        prefs[Keys.MAP_STYLE_MODE] = settings.mapStyleMode.name
        prefs[Keys.MAP_VIEW_THEME] = settings.mapViewTheme.name
        prefs[Keys.MAP_HEADING_UP] = settings.mapHeadingUp
        prefs[Keys.AUTO_AI_R8_THREAT_SUMMARY] = settings.autoAiR8ThreatSummary
        prefs[Keys.AUTO_LOCKOUTS_ENABLED] = settings.autoLockoutsEnabled
        prefs[Keys.AUTO_LOCKOUT_PASS_COUNT] = settings.autoLockoutPassCount.coerceIn(2, 8)
        prefs[Keys.DEFAULT_LOCKOUT_RADIUS_METERS] = settings.defaultLockoutRadiusMeters.coerceIn(100, 300)
        prefs[Keys.DEFAULT_LOCKOUT_HEADING_CONE_DEG] = settings.defaultLockoutHeadingConeDeg.coerceIn(20, 60)
        prefs[Keys.IO_KA_GHOST_TAIL_DURATION_SEC] = settings.ioKaGhostTailDurationSec.coerceIn(0, 10)
        prefs[Keys.HAS_MARKED_SUPPORT_GIVEN] = settings.hasMarkedSupportGiven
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
        prefs[Keys.X_BAND_MIN_ALERT_BARS] = settings.clampedXBandMinAlertBars
        prefs[Keys.SILENT_K_BAND_ALERTS] = settings.silentKBandAlerts
        prefs[Keys.ENABLED_POI_CATEGORIES] = settings.enabledPoiCategories.joinToString(",") { it.name }
        prefs[Keys.AVOID_TOLLS] = settings.avoidTolls
        prefs[Keys.AVOID_HIGHWAYS] = settings.avoidHighways
        prefs[Keys.ALERT_TONES_ENABLED] = settings.alertTonesEnabled
        prefs[Keys.GEIGER_TICKS_ENABLED] = settings.geigerTicksEnabled
        prefs[Keys.BSM_FILTER_ENABLED] = settings.bsmFilterEnabled
        prefs[Keys.BSM_SUPPRESSION_THRESHOLD] = settings.bsmSuppressionThreshold.coerceIn(1, 8)
        prefs[Keys.ENABLED_BSM_MANUFACTURERS] = if (settings.enabledBsmManufacturers.isEmpty()) {
            EMPTY_SET_SENTINEL
        } else {
            settings.enabledBsmManufacturers.joinToString(",") { it.name }
        }
        prefs[Keys.AUTO_R8_MODE_ENABLED] = settings.autoR8ModeEnabled
        prefs[Keys.CITY_MAX_MPH] = settings.cityMaxMph
        prefs[Keys.HIGHWAY_MIN_MPH] = settings.highwayMinMph
        prefs[Keys.ADAPTIVE_POLLING_ENABLED] = settings.adaptivePollingEnabled
        prefs[Keys.RISK_SCORE_ENABLED] = settings.riskScoreEnabled
        prefs[Keys.AVERAGE_SPEED_ZONES_ENABLED] = settings.averageSpeedZonesEnabled
        prefs[Keys.SPEED_AUTO_ZOOM_ENABLED] = settings.speedAutoZoomEnabled
        prefs[Keys.HIGHWAY_FOLLOW_ZOOM_MODE] = settings.highwayFollowZoomMode.name
        prefs[Keys.SPEED_THRESHOLD_SUPPRESSION_ENABLED] = settings.speedThresholdSuppressionEnabled
        prefs[Keys.SPEED_THRESHOLD_MARGIN_PERCENT] = settings.speedThresholdMarginPercent.coerceIn(-15, 25)
        prefs[Keys.XK_AUTO_MUTE_DELAY_SEC] = settings.xKAutoMuteDelaySec.coerceIn(0, 20)
        prefs[Keys.KA_MRCD_OTHER_AUTO_MUTE_DELAY_SEC] = settings.kaMrcdOtherAutoMuteDelaySec.coerceIn(0, 20)
        prefs[Keys.HEATMAP_WEAK_SIGNAL_THRESHOLD_TEN] = settings.heatmapWeakSignalThresholdTen.coerceIn(1, 4)
        prefs[Keys.SHOW_BREADCRUMBS_7DAY] = settings.showBreadcrumbs7Day
        prefs[Keys.ARRIVAL_DEBRIEF_DURATION_SEC] = settings.arrivalDebriefDurationSec.coerceIn(0, 60)
        prefs[Keys.TBT_HIGHWAY_ADVANCE_MILES] = settings.tbtHighwayAdvanceMiles.coerceIn(0.5f, 3.0f)
        prefs[Keys.TBT_SURFACE_ADVANCE_FEET] = settings.tbtSurfaceAdvanceFeet.coerceIn(300, 1500)
        prefs[Keys.SHOW_ALTITUDE_IN_STATUS_PILL] = settings.showAltitudeInStatusPill
        prefs[Keys.SPEED_CAMERA_ALERTS_ENABLED] = settings.speedCameraAlertsEnabled
        prefs[Keys.RED_LIGHT_CAMERA_ALERTS_ENABLED] = settings.redLightCameraAlertsEnabled
        prefs[Keys.CAMERA_DOWNLOAD_RADIUS_MI] = settings.clampedCameraDownloadRadiusMi
        prefs[Keys.CAMERA_WEEKLY_WIFI_AUTO_REFRESH_ENABLED] = settings.cameraWeeklyWifiAutoRefreshEnabled
        val trimmedOverpassUrl = settings.overpassEndpointUrl.trim()
        if (trimmedOverpassUrl.isEmpty()) {
            prefs.remove(Keys.OVERPASS_ENDPOINT_URL)
        } else {
            prefs[Keys.OVERPASS_ENDPOINT_URL] = trimmedOverpassUrl
        }
        prefs[Keys.MUTE_ALL_ALERTS_UNDER_SPEED_LIMIT] = settings.muteAllAlertsUnderSpeedLimit
        prefs[Keys.MACH_E_HEADLIGHT_MODE] = settings.machEHeadlightMode.name
        prefs[Keys.HEADLIGHT_SOLAR_OFFSET_MIN] = settings.headlightSolarOffsetMinutes.coerceIn(0, 100)
        val lat = settings.lastValidGpsLat
        val lng = settings.lastValidGpsLng
        if (lat != null && lng != null && lat.isFinite() && lng.isFinite()) {
            prefs[Keys.LAST_VALID_GPS_LAT] = lat
            prefs[Keys.LAST_VALID_GPS_LNG] = lng
        }
        val normalizedStripe = VehicleStripeStyle.normalizeForModel(
            model = settings.vehicleAvatarModel,
            stripe = settings.vehicleStripeStyle
        )
        prefs[Keys.VEHICLE_AVATAR_MODEL] = settings.vehicleAvatarModel.name
        prefs[Keys.VEHICLE_PAINT_COLOR] = settings.vehiclePaintColor.name
        prefs[Keys.VEHICLE_STRIPE_STYLE] = normalizedStripe.name
        prefs[Keys.MUSTANG_BODY_STYLE] = settings.mustangBodyStyle.name
        prefs[Keys.CONVERTIBLE_SOFT_TOP_COLOR] = settings.convertibleSoftTopColor.name
        prefs[Keys.CONVERTIBLE_INTERIOR_COLOR] = settings.convertibleInteriorColor.name
        prefs[Keys.CONVERTIBLE_ROOF_MODE] = settings.convertibleRoofMode.name
        prefs[Keys.CONVERTIBLE_MIN_TEMP_F] = settings.convertibleMinTempF.coerceIn(
            VehicleAvatarAppearance.MIN_CONVERTIBLE_TEMP_F,
            VehicleAvatarAppearance.MAX_CONVERTIBLE_TEMP_F
        )
        prefs[Keys.FLEX_ROOF_FINISH] = settings.flexRoofFinish.name
        prefs[Keys.FLEX_ROOF_RAILS] = settings.flexRoofRails.name
        prefs[Keys.LUCID_ROOF_STYLE] = settings.lucidRoofStyle.name
        prefs[Keys.LUCID_ROOF_ARCH_TRIM] = settings.lucidRoofArchTrim.name
        prefs[Keys.MYSTERY_VEHICLE_VARIANT] = settings.mysteryVehicleVariant.name
        prefs[Keys.MYSTERY_TEST_ANIMATIONS_ENABLED] = settings.mysteryTestAnimationsEnabled
        prefs[Keys.GENERIC_ROOF_STYLE] = settings.genericRoofStyle.name
        prefs[Keys.SUNROOF_PANEL_TYPE] = settings.sunroofPanelType.name
        prefs[Keys.ROOF_CARGO_BOX_STYLE] = settings.roofCargoBoxStyle.name
        prefs[Keys.HEADLIGHT_TEMP] = settings.headlightTemp.name
        prefs[Keys.PICKUP_CAB_STYLE] = settings.pickupCabStyle.name
        prefs[Keys.PICKUP_BED_LENGTH] = settings.pickupBedLength.name
        prefs[Keys.SPECIAL_MOD_ENABLED] = settings.specialModEnabled
        prefs[Keys.RIDER_HELMET_COLOR] = settings.riderHelmetColor.name
        val normBodyHex = CustomColorHexUtils.normalizeHex(settings.customBodyColorHex)
        if (normBodyHex != null && settings.vehiclePaintColor == VehiclePaintColor.CUSTOM) {
            prefs[Keys.CUSTOM_BODY_COLOR_HEX] = normBodyHex
        } else {
            prefs.remove(Keys.CUSTOM_BODY_COLOR_HEX)
        }
        val normStripeHex = CustomColorHexUtils.normalizeHex(settings.customStripeColorHex)
        if (normStripeHex != null && normalizedStripe == VehicleStripeStyle.CUSTOM) {
            prefs[Keys.CUSTOM_STRIPE_COLOR_HEX] = normStripeHex
        } else {
            prefs.remove(Keys.CUSTOM_STRIPE_COLOR_HEX)
        }
        prefs[Keys.PAINT_FINISH] = settings.paintFinish.name
        prefs[Keys.REACTIVE_BRAKE_LIGHTS_ENABLED] = settings.reactiveBrakeLightsEnabled
        prefs[Keys.REACTIVE_ALERT_HALO_MODE] = settings.reactiveAlertHaloMode.name
        prefs[Keys.REACTIVE_SLIPSTREAM_ENABLED] = settings.reactiveSlipstreamEnabled
        prefs[Keys.REACTIVE_SLIPSTREAM_MIN_MPH] =
            VehicleAvatarAppearance.normalizeSlipstreamMinMph(settings.reactiveSlipstreamMinMph)
        prefs[Keys.USE_METRIC_UNITS] = settings.useMetricUnits
        prefs[Keys.TELEMETRY_SLOT_MODE] = settings.telemetrySlotMode.name
        prefs[Keys.ACTIVE_TELEMETRY_GAUGE] = settings.activeTelemetryGauge.name
        prefs[Keys.TELEMETRY_TRIP_MODE] = settings.telemetryTripMode.name
        prefs[Keys.SHOW_TELEMETRY_GAUGE_ON_AUTO] = settings.showTelemetryGaugeOnAuto
        prefs[Keys.G_FORCE_COMET_TAIL_SEC] = settings.gForceCometTailSeconds.coerceIn(
            TelemetryGaugeState.MIN_COMET_TAIL_SECONDS,
            TelemetryGaugeState.MAX_COMET_TAIL_SECONDS
        )
        prefs[Keys.G_FORCE_CAL_LAT_OFFSET] = settings.gForceCalibrationLatOffset
            .takeIf { it.isFinite() }?.coerceIn(-1.5, 1.5) ?: 0.0
        prefs[Keys.G_FORCE_CAL_LONG_OFFSET] = settings.gForceCalibrationLongOffset
            .takeIf { it.isFinite() }?.coerceIn(-1.5, 1.5) ?: 0.0
        prefs[Keys.MIN_TRIP_DISTANCE_MILES] = settings.minTripDistanceMiles.coerceIn(
            RadarHudSettings.MIN_TRIP_DISTANCE_MILES,
            RadarHudSettings.MAX_TRIP_DISTANCE_MILES
        )
        prefs[Keys.MIN_TRIP_DURATION_MINUTES] = settings.minTripDurationMinutes.coerceIn(
            RadarHudSettings.MIN_TRIP_DURATION_MINUTES,
            RadarHudSettings.MAX_TRIP_DURATION_MINUTES
        )
        prefs[Keys.DIAGNOSTICS_UNLOCKED] = settings.diagnosticsUnlocked
        runCatching {
            com.example.auto.CarHardwareSnoopLogger.syncDiagnosticsUnlocked(
                context = context,
                diagnosticsUnlocked = settings.diagnosticsUnlocked
            )
        }
        prefs[Keys.COCKPIT_UPCOMING_STEPS_COUNT] = settings.cockpitUpcomingStepsCount.coerceIn(
            RadarHudSettings.MIN_COCKPIT_UPCOMING_STEPS_COUNT,
            RadarHudSettings.MAX_COCKPIT_UPCOMING_STEPS_COUNT
        )
        prefs[Keys.ADAPTER_TYPE] = settings.adapterType.storageKey
        prefs[Keys.LAST_PAIRED_BLE_UUID] = settings.lastPairedBleUuid
        prefs[Keys.UNIDEN_DETECTOR_MODEL] = settings.unidenDetectorModel.name
        prefs[Keys.VOLUME_KEY_QUICK_MUTE_ENABLED] = settings.volumeKeyQuickMuteEnabled
        prefs[Keys.TOP_HUD_FONT_SCALE] = TopHudFontScale.snap(settings.topHudFontScale)
        prefs[Keys.PHONE_ALERT_CARD_SIZE] = settings.phoneAlertCardSize.storageKey
        if (!com.example.BuildConfig.IS_PLAY_STORE) {
            prefs[Keys.PLAY_COMPLIANT_AA_LAYOUT_ENABLED] = settings.playCompliantAaLayoutEnabled
        }
        prefs[Keys.WAZE_FILTER_POLICE] = settings.wazeAlertFilters.policeEnabled
        prefs[Keys.WAZE_FILTER_ACCIDENTS] = settings.wazeAlertFilters.accidentsEnabled
        prefs[Keys.WAZE_FILTER_ROAD_CLOSURES] = settings.wazeAlertFilters.roadClosuresEnabled
        prefs[Keys.WAZE_FILTER_ROAD_HAZARDS] = settings.wazeAlertFilters.roadHazardsEnabled
        prefs[Keys.WAZE_FILTER_SHOULDER_CAR] = settings.wazeAlertFilters.shoulderCarEnabled
        prefs[Keys.WAZE_FILTER_WEATHER_HAZARDS] = settings.wazeAlertFilters.weatherHazardsEnabled
        prefs[Keys.WAZE_FILTER_TRAFFIC_JAMS] = settings.wazeAlertFilters.trafficJamsEnabled
        prefs[Keys.SHOW_ROAD_CONTROLS_ENABLED] = settings.showRoadControlsEnabled
        prefs[Keys.ROAD_CONTROL_LEARNING_ENABLED] = settings.roadControlLearningEnabled
        prefs[Keys.ROAD_CONTROL_DOWNLOAD_RADIUS_MI] = settings.clampedRoadControlDownloadRadiusMi
        prefs[Keys.ROAD_CONTROL_WEEKLY_WIFI_AUTO_REFRESH] = settings.roadControlWeeklyWifiAutoRefreshEnabled
        prefs[Keys.SHOW_WAZE_HEATMAP_ENABLED] = settings.showWazeHeatmapEnabled
        prefs[Keys.USE_24_HOUR_TIME] = settings.use24HourTime
        prefs[Keys.GARAGE_MUTE_ALLOW_KA] = settings.garageMuteAllowKa
        prefs[Keys.GARAGE_MUTE_ALLOW_LASER] = settings.garageMuteAllowLaser
        prefs[Keys.GARAGE_MUTE_ALLOW_POP] = settings.garageMuteAllowPop
        val cleanedExemptZoneIds = settings.garagePriorityExemptZoneIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (cleanedExemptZoneIds.isEmpty()) {
            prefs.remove(Keys.GARAGE_PRIORITY_EXEMPT_ZONE_IDS)
        } else {
            prefs[Keys.GARAGE_PRIORITY_EXEMPT_ZONE_IDS] = cleanedExemptZoneIds
        }
        prefs[Keys.TWISTY_ROUTE_ENABLED] = settings.twistyRouteEnabled
        prefs[Keys.TWISTY_WINDINGNESS] = settings.twistyWindingness.name
        prefs[Keys.TWISTY_HILLINESS] = settings.twistyHilliness.name
        prefs[Keys.TWISTY_MAX_DETOUR_CAP] = settings.twistyMaxDetourCap.name
        prefs[Keys.MAP_TILE_CACHE_MAX_MB] = settings.clampedMapTileCacheMaxMb
        prefs[Keys.THIN_NAV_ENABLED] = settings.thinNavEnabled
        prefs[Keys.THIN_NAV_ETA_DEADBAND_MINUTES] = settings.clampedThinNavEtaDeadbandMinutes
    }

    private fun writeEnthusiastTurnTolerancesToPreferences(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        enthusiastSettings: RadarHudSettings
    ) {
        prefs[Keys.ENTHUSIAST_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES] =
            enthusiastSettings.clampedHighwayPreGateLookaheadMiles
        prefs[Keys.ENTHUSIAST_CITY_PRE_GATE_LOOKAHEAD_MILES] =
            enthusiastSettings.clampedCityPreGateLookaheadMiles
        prefs[Keys.ENTHUSIAST_HIGHWAY_COMPOUND_TURN_GAP_MILES] =
            enthusiastSettings.clampedHighwayCompoundTurnGapMiles
        prefs[Keys.ENTHUSIAST_CITY_COMPOUND_TURN_GAP_MILES] =
            enthusiastSettings.clampedCityCompoundTurnGapMiles
    }

    suspend fun saveSettings(settings: RadarHudSettings) {
        val normalizedSettings = settings.copy(
            vehicleStripeStyle = VehicleStripeStyle.normalizeForModel(
                model = settings.vehicleAvatarModel,
                stripe = settings.vehicleStripeStyle
            ),
            highwayPreGateLookaheadMiles = settings.clampedHighwayPreGateLookaheadMiles,
            cityPreGateLookaheadMiles = settings.clampedCityPreGateLookaheadMiles,
            highwayCompoundTurnGapMiles = settings.clampedHighwayCompoundTurnGapMiles,
            cityCompoundTurnGapMiles = settings.clampedCityCompoundTurnGapMiles,
            xBandMinAlertBars = settings.clampedXBandMinAlertBars,
            cameraDownloadRadiusMi = settings.clampedCameraDownloadRadiusMi,
            roadControlDownloadRadiusMi = settings.clampedRoadControlDownloadRadiusMi,
            defaultLockoutRadiusMeters = settings.defaultLockoutRadiusMeters.coerceIn(100, 300),
            defaultLockoutHeadingConeDeg = settings.defaultLockoutHeadingConeDeg.coerceIn(20, 60),
            ioKaGhostTailDurationSec = settings.ioKaGhostTailDurationSec.coerceIn(0, 10),
            mapTileCacheMaxMb = settings.clampedMapTileCacheMaxMb,
            thinNavEnabled = settings.thinNavEnabled,
            thinNavEtaDeadbandMinutes = settings.clampedThinNavEtaDeadbandMinutes
        )
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val activeMode = currentModeState.activeMode
            writeSettingsToPreferences(prefs, normalizedSettings)
            prefs[Keys.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98] = true
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            prefs[Keys.ACTIVE_DRIVER_MODE] = activeMode.name
            val nextModeState = DriverModeSilo.recordSettingsEdit(
                currentState = currentModeState,
                updatedSettings = normalizedSettings
            )
            writeEnthusiastTurnTolerancesToPreferences(prefs, nextModeState.enthusiastProfile)
            if (!wasMigrated) {
                val encodedUnified = DriverModeSilo.encodeProfileSnapshot(nextModeState.enthusiastProfile)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encodedUnified
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encodedUnified
            }
            updatedModeState = nextModeState
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        RadarAppState.updateSettings(normalizedSettings)
    }

    suspend fun getDriverModeState(): DriverModeProfilesState {
        return driverModeStateFlow.first()
    }

    /**
     * Atomically switches UI complexity level between [DriverMode.ENTHUSIAST] and
     * [DriverMode.STANDARD] under Option A unified shared settings, keeping all active
     * Enthusiast customizations intact in the single shared state.
     */
    suspend fun switchDriverMode(targetMode: DriverMode): RadarHudSettings {
        var appliedSettings = RadarAppState.settings.value
        var appliedModeState = RadarAppState.driverModeProfiles.value
        context.radarSettingsDataStore.edit { prefs ->
            val wasMigrated = prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] == true
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val activeUnified = currentModeState.unifiedSettings
            val (nextModeState, targetSettings) = DriverModeSilo.applyModeSwitch(
                currentState = currentModeState,
                currentLiveSettings = activeUnified,
                targetMode = targetMode
            )
            val normalizedTarget = targetSettings.copy(
                vehicleStripeStyle = VehicleStripeStyle.normalizeForModel(
                    model = targetSettings.vehicleAvatarModel,
                    stripe = targetSettings.vehicleStripeStyle
                ),
                garageMuteAllowKa = activeUnified.garageMuteAllowKa,
                garageMuteAllowLaser = activeUnified.garageMuteAllowLaser,
                garageMuteAllowPop = activeUnified.garageMuteAllowPop,
                garagePriorityExemptZoneIds = activeUnified.garagePriorityExemptZoneIds,
                mapTileCacheMaxMb = targetSettings.clampedMapTileCacheMaxMb,
                thinNavEnabled = targetSettings.thinNavEnabled,
                thinNavEtaDeadbandMinutes = targetSettings.clampedThinNavEtaDeadbandMinutes
            )
            writeSettingsToPreferences(prefs, normalizedTarget)
            writeEnthusiastTurnTolerancesToPreferences(prefs, normalizedTarget)
            prefs[Keys.ACTIVE_DRIVER_MODE] = targetMode.name
            prefs[Keys.UNIFIED_SETTINGS_MIGRATED_V105] = true
            if (!wasMigrated) {
                val encodedUnified = DriverModeSilo.encodeProfileSnapshot(normalizedTarget)
                prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] = encodedUnified
                prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] = encodedUnified
            }
            appliedSettings = normalizedTarget
            appliedModeState = nextModeState.copy(
                enthusiastProfile = normalizedTarget,
                standardProfile = normalizedTarget
            )
        }
        val projectedSettings = projectSettingsForInMemoryUpdate(appliedSettings)
        RadarAppState.updateDriverModeState(
            appliedModeState.copy(
                enthusiastProfile = projectedSettings,
                standardProfile = projectedSettings
            )
        )
        RadarAppState.updateSettings(projectedSettings)
        return projectedSettings
    }

    suspend fun getVehicleProfiles(): Map<String, VehicleProfile> {
        return vehicleProfilesFlow.first()
    }

    /**
     * One-time fresh-install Garage initializer:
     * - If the persisted Garage store already contains vehicle data, forgotten preset IDs,
     *   or `GARAGE_INITIALIZED == true`, existing user vehicles are preserved untouched
     *   (never wiped, overwritten, or backfilled) and `GARAGE_INITIALIZED = true` is ensured.
     * - Only on a genuinely uninitialized brand-new install, seeds the single default
     *   Mustang Mach-E (Vapor Blue) profile, persists it, and sets `GARAGE_INITIALIZED = true`
     *   so future edits or deletions never re-trigger multi-car seeding.
     */
    suspend fun ensureGarageInitializedOnce(): Map<String, VehicleProfile> {
        val currentPrefs = context.radarSettingsDataStore.data.first()
        val hadOtherUserData = if (
            currentPrefs[Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP] == null &&
            hasOnlyMigrationKeys(currentPrefs)
        ) {
            hasExistingPersistedUserData()
        } else {
            true
        }

        var resultProfiles: Map<String, VehicleProfile> = emptyMap()
        var forgottenIds: Set<String> = emptySet()
        var didSeedFreshInstall = false

        context.radarSettingsDataStore.edit { prefs ->
            val legacyModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL])
            val legacyColor = prefs[Keys.VEHICLE_PAINT_COLOR]?.let { VehiclePaintColor.fromStorageName(it) }
            val legacyStripe = VehicleStripeStyle.normalizeForModel(
                model = legacyModel,
                stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
            )
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            val decoded = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON])
            val alreadyInitialized = isGarageAlreadyInitialized(prefs)

            if (alreadyInitialized) {
                if (prefs[Keys.GARAGE_INITIALIZED] != true) {
                    prefs[Keys.GARAGE_INITIALIZED] = true
                }
                resultProfiles = VehicleProfileClassifier.ensureBaseProfiles(
                    stored = decoded,
                    legacyModel = legacyModel,
                    legacyColor = legacyColor,
                    legacyStripe = legacyStripe,
                    forgottenPresetIds = forgottenIds,
                    activeProfileId = RadarAppState.activeVehicleProfile.value.id,
                    isGarageInitialized = true
                )
            } else {
                // Preserve first-install wizard detection when seeding on a brand-new empty store
                if (prefs[Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP] == null &&
                    hasOnlyMigrationKeys(prefs) &&
                    !hadOtherUserData
                ) {
                    prefs[Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP] = false
                }
                resultProfiles = VehicleProfileClassifier.ensureBaseProfiles(
                    stored = emptyMap(),
                    legacyModel = legacyModel,
                    legacyColor = legacyColor,
                    legacyStripe = legacyStripe,
                    forgottenPresetIds = forgottenIds,
                    activeProfileId = VehicleProfile.PRESET_MACH_E_ID,
                    isGarageInitialized = false
                )
                prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(resultProfiles)
                prefs[Keys.GARAGE_INITIALIZED] = true
                didSeedFreshInstall = true
            }
        }

        RadarAppState.updateVehicleProfiles(
            profiles = resultProfiles,
            forgottenPresets = forgottenIds,
            isGarageInitialized = true
        )
        if (didSeedFreshInstall) {
            resultProfiles[VehicleProfile.PRESET_MACH_E_ID]?.let { seededMachE ->
                RadarAppState.applyActiveVehicleProfile(seededMachE)
            }
        }
        return resultProfiles
    }

    suspend fun saveVehicleProfile(profile: VehicleProfile): Map<String, VehicleProfile> {
        val normalized = profile
            .withAvatarAppearance(profile.toAvatarAppearance())
            .withAaDisplayConfig(profile.toAaDisplayConfig())
            .copy(
                mapIconScale = profile.effectiveMapIconScale(),
                hazardIconScale = profile.effectiveHazardIconScale()
            )
        var updatedMap: Map<String, VehicleProfile> = emptyMap()
        var forgottenIds: Set<String> = emptySet()
        context.radarSettingsDataStore.edit { prefs ->
            val legacyModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL])
            val legacyColor = prefs[Keys.VEHICLE_PAINT_COLOR]?.let { VehiclePaintColor.fromStorageName(it) }
            val legacyStripe = VehicleStripeStyle.normalizeForModel(
                model = legacyModel,
                stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
            )
            val alreadyInitialized = isGarageAlreadyInitialized(prefs)
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS]) - normalized.id
            val existing = VehicleProfileClassifier.ensureBaseProfiles(
                stored = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON]),
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id,
                isGarageInitialized = alreadyInitialized
            )
            val mutable = LinkedHashMap(existing)
            mutable[normalized.id] = normalized
            updatedMap = VehicleProfileClassifier.ensureBaseProfiles(
                stored = mutable,
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id,
                isGarageInitialized = true
            )
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(updatedMap)
            prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS] = encodeForgottenPresetIds(forgottenIds)
            prefs[Keys.GARAGE_INITIALIZED] = true
            if (RadarAppState.activeVehicleProfile.value.id == normalized.id) {
                prefs[Keys.VEHICLE_AVATAR_MODEL] = normalized.avatarModel.name
                prefs[Keys.VEHICLE_PAINT_COLOR] = normalized.effectivePaintColor.name
                prefs[Keys.VEHICLE_STRIPE_STYLE] = normalized.effectiveStripeStyle.name
                prefs[Keys.MUSTANG_BODY_STYLE] = normalized.mustangBodyStyle.name
                prefs[Keys.CONVERTIBLE_SOFT_TOP_COLOR] = normalized.convertibleSoftTopColor.name
                prefs[Keys.CONVERTIBLE_INTERIOR_COLOR] = normalized.convertibleInteriorColor.name
                prefs[Keys.CONVERTIBLE_ROOF_MODE] = normalized.convertibleRoofMode.name
                prefs[Keys.CONVERTIBLE_MIN_TEMP_F] = normalized.openRoofMinTempF
                prefs[Keys.FLEX_ROOF_FINISH] = normalized.flexRoofFinish.name
                prefs[Keys.FLEX_ROOF_RAILS] = normalized.flexRoofRails.name
                prefs[Keys.LUCID_ROOF_STYLE] = normalized.lucidRoofStyle.name
                prefs[Keys.LUCID_ROOF_ARCH_TRIM] = normalized.lucidRoofArchTrim.name
                prefs[Keys.MYSTERY_VEHICLE_VARIANT] = normalized.mysteryVehicleVariant.name
                prefs[Keys.MYSTERY_TEST_ANIMATIONS_ENABLED] = normalized.mysteryTestAnimationsEnabled
                prefs[Keys.GENERIC_ROOF_STYLE] = normalized.genericRoofStyle.name
                prefs[Keys.SUNROOF_PANEL_TYPE] = normalized.sunroofPanelType.name
                prefs[Keys.ROOF_CARGO_BOX_STYLE] = normalized.roofCargoBoxStyle.name
                prefs[Keys.HEADLIGHT_TEMP] = normalized.headlightTemp.name
                prefs[Keys.PICKUP_CAB_STYLE] = normalized.pickupCabStyle.name
                prefs[Keys.PICKUP_BED_LENGTH] = normalized.pickupBedLength.name
                prefs[Keys.SPECIAL_MOD_ENABLED] = normalized.specialModEnabled
                prefs[Keys.RIDER_HELMET_COLOR] = normalized.riderHelmetColor.name
                val normBodyHex = normalized.normalizedCustomBodyColorHex
                if (normBodyHex != null && normalized.effectivePaintColor == VehiclePaintColor.CUSTOM) {
                    prefs[Keys.CUSTOM_BODY_COLOR_HEX] = normBodyHex
                } else {
                    prefs.remove(Keys.CUSTOM_BODY_COLOR_HEX)
                }
                val normStripeHex = normalized.normalizedCustomStripeColorHex
                if (normStripeHex != null && normalized.effectiveStripeStyle == VehicleStripeStyle.CUSTOM) {
                    prefs[Keys.CUSTOM_STRIPE_COLOR_HEX] = normStripeHex
                } else {
                    prefs.remove(Keys.CUSTOM_STRIPE_COLOR_HEX)
                }
                prefs[Keys.PAINT_FINISH] = normalized.paintFinish.name
                prefs[Keys.REACTIVE_BRAKE_LIGHTS_ENABLED] = normalized.reactiveBrakeLightsEnabled
                prefs[Keys.REACTIVE_ALERT_HALO_MODE] = normalized.reactiveAlertHaloMode.name
                prefs[Keys.REACTIVE_SLIPSTREAM_ENABLED] = normalized.reactiveSlipstreamEnabled
                prefs[Keys.REACTIVE_SLIPSTREAM_MIN_MPH] =
                    VehicleAvatarAppearance.normalizeSlipstreamMinMph(normalized.reactiveSlipstreamMinMph)
            }
        }
        RadarAppState.updateVehicleProfiles(
            profiles = updatedMap,
            forgottenPresets = forgottenIds,
            isGarageInitialized = true
        )
        if (RadarAppState.activeVehicleProfile.value.id == normalized.id) {
            RadarAppState.applyActiveVehicleProfile(updatedMap[normalized.id] ?: normalized)
        }
        return updatedMap
    }

    /**
     * Persists per-EV-profile rolling efficiency (`evRollingMilesPerPercent`) and
     * `lastKnownEvBatteryPercent` inside stored vehicle profiles so phone trip suggestions
     * remain accurate even when disconnected from Android Auto. Strictly a no-op for non-EVs.
     */
    suspend fun updateVehicleEvLearningState(
        profileId: String,
        rollingMilesPerPercent: Double?,
        lastKnownBatteryPercent: Float?,
        updatedAtMs: Long = System.currentTimeMillis(),
        carHardwareIsElectric: Boolean? = RadarAppState.carHardwareIsElectric.value
    ): VehicleProfile? {
        if (profileId.isBlank()) return null
        val cleanRolling = rollingMilesPerPercent?.takeIf {
            it.isFinite() &&
                it in EvRangeEstimator.MIN_PLAUSIBLE_MILES_PER_PERCENT..EvRangeEstimator.MAX_PLAUSIBLE_MILES_PER_PERCENT
        }
        val cleanSoc = lastKnownBatteryPercent?.takeIf { it.isFinite() }?.coerceIn(0f, 100f)
        if (cleanRolling == null && cleanSoc == null) return null

        var persistedProfile: VehicleProfile? = null
        var updatedMap: Map<String, VehicleProfile>? = null
        var forgottenIds: Set<String> = emptySet()

        context.radarSettingsDataStore.edit { prefs ->
            val legacyModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL])
            val legacyColor = prefs[Keys.VEHICLE_PAINT_COLOR]?.let { VehiclePaintColor.fromStorageName(it) }
            val legacyStripe = VehicleStripeStyle.normalizeForModel(
                model = legacyModel,
                stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
            )
            val alreadyInitialized = isGarageAlreadyInitialized(prefs)
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            val existing = VehicleProfileClassifier.ensureBaseProfiles(
                stored = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON]),
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id,
                isGarageInitialized = alreadyInitialized
            )
            val target = existing[profileId] ?: return@edit
            if (!target.isResolvedElectricVehicle(carHardwareIsElectric)) return@edit

            val updated = target.copy(
                evRollingMilesPerPercent = cleanRolling ?: target.evRollingMilesPerPercent,
                lastKnownEvBatteryPercent = cleanSoc ?: target.lastKnownEvBatteryPercent,
                lastKnownEvBatteryUpdatedAtMs = if (cleanSoc != null) {
                    updatedAtMs.coerceAtLeast(target.lastKnownEvBatteryUpdatedAtMs)
                } else {
                    target.lastKnownEvBatteryUpdatedAtMs
                }
            )
            if (updated == target) {
                persistedProfile = target
                return@edit
            }
            val mutable = LinkedHashMap(existing)
            mutable[profileId] = updated
            updatedMap = mutable
            persistedProfile = updated
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(mutable)
        }

        val finalMap = updatedMap
        val finalProfile = persistedProfile
        if (finalMap != null && finalProfile != null) {
            RadarAppState.updateVehicleProfiles(
                profiles = finalMap,
                forgottenPresets = forgottenIds,
                isGarageInitialized = true
            )
            if (RadarAppState.activeVehicleProfile.value.id == finalProfile.id) {
                RadarAppState.applyActiveVehicleProfile(finalProfile)
            }
        }
        return finalProfile
    }

    /**
     * Persists the per-vehicle EV efficiency display unit override (`null` = follow Imperial/Metric default).
     */
    suspend fun saveVehicleEvEfficiencyUnit(
        profileId: String,
        unit: EvEfficiencyUnit?
    ): VehicleProfile? {
        val cleanId = profileId.trim()
        if (cleanId.isEmpty()) return null

        var persistedProfile: VehicleProfile? = null
        var updatedMap: Map<String, VehicleProfile>? = null
        var forgottenIds: Set<String> = emptySet()

        context.radarSettingsDataStore.edit { prefs ->
            val legacyModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL])
            val legacyColor = prefs[Keys.VEHICLE_PAINT_COLOR]?.let { VehiclePaintColor.fromStorageName(it) }
            val legacyStripe = VehicleStripeStyle.normalizeForModel(
                model = legacyModel,
                stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
            )
            val alreadyInitialized = isGarageAlreadyInitialized(prefs)
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            val existing = VehicleProfileClassifier.ensureBaseProfiles(
                stored = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON]),
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id,
                isGarageInitialized = alreadyInitialized
            )
            val target = existing[cleanId] ?: return@edit
            val updated = target.copy(evEfficiencyUnit = unit)
            if (updated == target) {
                persistedProfile = target
                return@edit
            }
            val mutable = LinkedHashMap(existing)
            mutable[cleanId] = updated
            updatedMap = mutable
            persistedProfile = updated
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(mutable)
            prefs[Keys.GARAGE_INITIALIZED] = true
        }

        val finalMap = updatedMap
        val finalProfile = persistedProfile
        if (finalMap != null && finalProfile != null) {
            RadarAppState.updateVehicleProfiles(
                profiles = finalMap,
                forgottenPresets = forgottenIds,
                isGarageInitialized = true
            )
            if (RadarAppState.activeVehicleProfile.value.id == finalProfile.id) {
                RadarAppState.applyActiveVehicleProfile(finalProfile)
            }
        }
        return finalProfile
    }

    /**
     * Persists a vehicle's Home garage parking orientation and marks the one-time prompt as handled.
     */
    suspend fun saveVehicleHomeGarageOrientation(
        profileId: String,
        orientation: HomeGarageParkingOrientation,
        markPrompted: Boolean = true
    ): VehicleProfile? {
        val cleanId = profileId.trim()
        if (cleanId.isEmpty()) return null

        var persistedProfile: VehicleProfile? = null
        var updatedMap: Map<String, VehicleProfile>? = null
        var forgottenIds: Set<String> = emptySet()

        context.radarSettingsDataStore.edit { prefs ->
            val legacyModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL])
            val legacyColor = prefs[Keys.VEHICLE_PAINT_COLOR]?.let { VehiclePaintColor.fromStorageName(it) }
            val legacyStripe = VehicleStripeStyle.normalizeForModel(
                model = legacyModel,
                stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
            )
            val alreadyInitialized = isGarageAlreadyInitialized(prefs)
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            val existing = VehicleProfileClassifier.ensureBaseProfiles(
                stored = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON]),
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id,
                isGarageInitialized = alreadyInitialized
            )
            val target = existing[cleanId] ?: return@edit
            val nextPrompted = markPrompted || target.homeGarageOrientationPrompted
            val updated = target.copy(
                homeGarageParkingOrientation = orientation,
                homeGarageOrientationPrompted = nextPrompted
            )
            if (updated == target) {
                persistedProfile = target
                return@edit
            }
            val mutable = LinkedHashMap(existing)
            mutable[cleanId] = updated
            updatedMap = mutable
            persistedProfile = updated
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(mutable)
            prefs[Keys.GARAGE_INITIALIZED] = true
        }

        val finalMap = updatedMap
        val finalProfile = persistedProfile
        if (finalMap != null && finalProfile != null) {
            RadarAppState.updateVehicleProfiles(
                profiles = finalMap,
                forgottenPresets = forgottenIds,
                isGarageInitialized = true
            )
            if (RadarAppState.activeVehicleProfile.value.id == finalProfile.id) {
                RadarAppState.applyActiveVehicleProfile(finalProfile)
            }
        }
        if (markPrompted && RadarAppState.homeGarageOrientationPromptVehicleId.value == cleanId) {
            RadarAppState.dismissHomeGarageOrientationPrompt()
        }
        return finalProfile
    }

    suspend fun replaceVehicleProfiles(profiles: Map<String, VehicleProfile>): Map<String, VehicleProfile> {
        var updatedMap: Map<String, VehicleProfile> = emptyMap()
        var forgottenIds: Set<String> = emptySet()
        context.radarSettingsDataStore.edit { prefs ->
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            updatedMap = VehicleProfileClassifier.ensureBaseProfiles(
                stored = profiles,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id,
                isGarageInitialized = true
            )
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(updatedMap)
            prefs[Keys.GARAGE_INITIALIZED] = true
        }
        RadarAppState.updateVehicleProfiles(
            profiles = updatedMap,
            forgottenPresets = forgottenIds,
            isGarageInitialized = true
        )
        return updatedMap
    }

    suspend fun pruneExpiredGuestProfiles(
        activeProfileId: String? = RadarAppState.activeVehicleProfile.value.id,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, VehicleProfile> =
        pruneExpiredGuestProfilesWithRemovedIds(activeProfileId = activeProfileId, nowMs = nowMs).first

    suspend fun pruneExpiredGuestProfilesWithRemovedIds(
        activeProfileId: String? = RadarAppState.activeVehicleProfile.value.id,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<Map<String, VehicleProfile>, Set<String>> {
        var updatedMap: Map<String, VehicleProfile> = emptyMap()
        var forgottenIds: Set<String> = emptySet()
        var removedGuestIds: Set<String> = emptySet()
        var initialized = false
        context.radarSettingsDataStore.edit { prefs ->
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            val decoded = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON])
            initialized = isGarageAlreadyInitialized(prefs)
            val pruned = VehicleProfileClassifier.pruneExpiredGuestProfiles(
                profiles = decoded,
                nowMs = nowMs,
                activeProfileId = activeProfileId
            )
            removedGuestIds = decoded.entries
                .filter { (id, profile) -> profile.isRentalGuest && !pruned.containsKey(id) }
                .map { it.key }
                .toSet()
            updatedMap = VehicleProfileClassifier.ensureBaseProfiles(
                stored = pruned,
                forgottenPresetIds = forgottenIds,
                nowMs = nowMs,
                activeProfileId = activeProfileId,
                isGarageInitialized = initialized
            )
            if (pruned.size != decoded.size) {
                prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(updatedMap)
                prefs[Keys.GARAGE_INITIALIZED] = true
                initialized = true
            }
            if (removedGuestIds.isNotEmpty()) {
                val existingPins = ParkedVehiclePinJsonCodec.decode(prefs[Keys.PARKED_VEHICLE_PINS_JSON])
                val prunedPins = pruneParkedPinsForRemovedIds(existingPins, removedGuestIds)
                if (prunedPins.size != existingPins.size) {
                    if (prunedPins.isEmpty()) {
                        prefs.remove(Keys.PARKED_VEHICLE_PINS_JSON)
                    } else {
                        prefs[Keys.PARKED_VEHICLE_PINS_JSON] = ParkedVehiclePinJsonCodec.encode(prunedPins)
                    }
                }
            }
        }
        if (removedGuestIds.isNotEmpty()) {
            removedGuestIds.forEach { removedId ->
                RadarAppState.clearParkedVehiclePin(removedId)
            }
        }
        RadarAppState.updateVehicleProfiles(
            profiles = updatedMap,
            forgottenPresets = forgottenIds,
            isGarageInitialized = initialized
        )
        return updatedMap to removedGuestIds
    }

    suspend fun deleteVehicleProfile(
        profileId: String,
        activeProfileId: String? = RadarAppState.activeVehicleProfile.value.id
    ): Map<String, VehicleProfile> {
        if (profileId == activeProfileId) {
            return getVehicleProfiles()
        }
        var updatedMap: Map<String, VehicleProfile> = emptyMap()
        var forgottenIds: Set<String> = emptySet()
        context.radarSettingsDataStore.edit { prefs ->
            val currentForgotten = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            forgottenIds = if (profileId in VehicleProfile.BUILT_IN_PRESET_IDS) {
                currentForgotten + profileId
            } else {
                currentForgotten
            }
            val alreadyInitialized = isGarageAlreadyInitialized(prefs)
            val existing = VehicleProfileClassifier.ensureBaseProfiles(
                stored = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON]),
                forgottenPresetIds = currentForgotten,
                activeProfileId = activeProfileId,
                isGarageInitialized = alreadyInitialized
            )
            val mutable = LinkedHashMap(existing)
            mutable.remove(profileId)
            updatedMap = VehicleProfileClassifier.ensureBaseProfiles(
                stored = mutable,
                forgottenPresetIds = forgottenIds,
                activeProfileId = activeProfileId,
                isGarageInitialized = true
            )
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(updatedMap)
            prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS] = encodeForgottenPresetIds(forgottenIds)
            prefs[Keys.GARAGE_INITIALIZED] = true
            val existingPins = ParkedVehiclePinJsonCodec.decode(prefs[Keys.PARKED_VEHICLE_PINS_JSON])
            if (existingPins.containsKey(profileId)) {
                val prunedPins = LinkedHashMap(existingPins)
                prunedPins.remove(profileId)
                if (prunedPins.isEmpty()) {
                    prefs.remove(Keys.PARKED_VEHICLE_PINS_JSON)
                } else {
                    prefs[Keys.PARKED_VEHICLE_PINS_JSON] = ParkedVehiclePinJsonCodec.encode(prunedPins)
                }
            }
        }
        RadarAppState.clearParkedVehiclePin(profileId)
        RadarAppState.updateVehicleProfiles(
            profiles = updatedMap,
            forgottenPresets = forgottenIds,
            isGarageInitialized = true
        )
        return updatedMap
    }

    suspend fun saveLastValidGpsFix(lat: Double, lng: Double) {
        if (!lat.isFinite() || !lng.isFinite()) return
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return
        if (kotlin.math.abs(lat) < 1e-5 && kotlin.math.abs(lng) < 1e-5) return
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.LAST_VALID_GPS_LAT] = lat
            prefs[Keys.LAST_VALID_GPS_LNG] = lng
        }
        RadarAppState.updateLastValidGpsFixInMemory(lat, lng)
    }

    suspend fun savePreferredR8Address(
        address: String,
        serviceOrCharUuid: String? = null,
        adapterType: AdapterType? = null
    ) {
        com.example.uniden.DetectorAdapterPrefs.saveLastPairedBleEndpoint(
            context = context,
            macAddress = address,
            serviceOrCharUuid = serviceOrCharUuid,
            adapterType = adapterType
        )
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.PREFERRED_R8_ADDRESS] = address
            if (!serviceOrCharUuid.isNullOrBlank()) {
                prefs[Keys.LAST_PAIRED_BLE_UUID] = serviceOrCharUuid.trim()
            }
            if (adapterType != null) {
                prefs[Keys.ADAPTER_TYPE] = adapterType.storageKey
            }
        }
        val cur = RadarAppState.settings.value
        val updated = cur.copy(
            preferredR8Address = address,
            lastPairedBleUuid = serviceOrCharUuid?.trim()?.takeIf { it.isNotEmpty() } ?: cur.lastPairedBleUuid,
            adapterType = adapterType ?: cur.adapterType
        )
        RadarAppState.updateSettings(updated)
    }

    suspend fun saveAdapterType(adapterType: AdapterType) {
        com.example.uniden.DetectorAdapterPrefs.setAdapterType(context, adapterType)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.ADAPTER_TYPE] = adapterType.storageKey
        }
        val updated = RadarAppState.settings.value.copy(adapterType = adapterType)
        RadarAppState.updateSettings(updated)
    }

    suspend fun saveUnidenDetectorModel(model: UnidenDetectorModel) {
        com.example.uniden.DetectorAdapterPrefs.setPersistedUnidenModel(context, model)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.UNIDEN_DETECTOR_MODEL] = model.name
        }
        val updated = RadarAppState.settings.value.copy(unidenDetectorModel = model)
        RadarAppState.updateSettings(updated)
    }

    suspend fun getLastPerformanceTripSessionId(): String? {
        val prefs = context.radarSettingsDataStore.data.first()
        return prefs[Keys.LAST_PERFORMANCE_TRIP_SESSION_ID]?.trim()?.ifBlank { null }
    }

    suspend fun saveLastPerformanceTripSessionId(sessionId: String?) {
        val clean = sessionId?.trim().orEmpty()
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.LAST_PERFORMANCE_TRIP_SESSION_ID] = clean
        }
    }

    suspend fun getPersistedTelemetryBuckets(): Pair<TelemetryGaugeBucket, TelemetryGaugeBucket> {
        val prefs = context.radarSettingsDataStore.data.first()
        val trip1 = TelemetryGaugeBucketCodec.decode(prefs[Keys.TELEMETRY_TRIP_1_BUCKET_JSON])
        val trip2 = TelemetryGaugeBucketCodec.decode(prefs[Keys.TELEMETRY_TRIP_2_BUCKET_JSON])
        return trip1 to trip2
    }

    suspend fun savePersistedTelemetryBuckets(
        trip1: TelemetryGaugeBucket,
        trip2: TelemetryGaugeBucket
    ) {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.TELEMETRY_TRIP_1_BUCKET_JSON] = TelemetryGaugeBucketCodec.encode(trip1)
            prefs[Keys.TELEMETRY_TRIP_2_BUCKET_JSON] = TelemetryGaugeBucketCodec.encode(trip2)
        }
    }

    suspend fun saveActiveTelemetryGauge(gauge: ActiveTelemetryGauge) {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_TELEMETRY_GAUGE] = gauge.name
        }
    }

    data class PersistedMapTileCacheCounters(
        val apiCallsSaved: Long = 0L,
        val networkFetches: Long = 0L,
        val estimatedBytesSaved: Long = 0L,
        val avgTileBytes: Long = com.example.service.MapTileCachePolicy.DEFAULT_AVG_TILE_BYTES
    )

    suspend fun getMapTileCacheCounters(): PersistedMapTileCacheCounters {
        val prefs = context.radarSettingsDataStore.data.first()
        return PersistedMapTileCacheCounters(
            apiCallsSaved = (prefs[Keys.MAP_CACHE_API_CALLS_SAVED] ?: 0L).coerceAtLeast(0L),
            networkFetches = (prefs[Keys.MAP_CACHE_NETWORK_FETCHES] ?: 0L).coerceAtLeast(0L),
            estimatedBytesSaved = (prefs[Keys.MAP_CACHE_ESTIMATED_BYTES_SAVED] ?: 0L).coerceAtLeast(0L),
            avgTileBytes = (prefs[Keys.MAP_CACHE_AVG_TILE_BYTES]
                ?: com.example.service.MapTileCachePolicy.DEFAULT_AVG_TILE_BYTES)
                .coerceIn(4_096L, 250_000L)
        )
    }

    suspend fun saveMapTileCacheCounters(counters: PersistedMapTileCacheCounters) {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.MAP_CACHE_API_CALLS_SAVED] = counters.apiCallsSaved.coerceAtLeast(0L)
            prefs[Keys.MAP_CACHE_NETWORK_FETCHES] = counters.networkFetches.coerceAtLeast(0L)
            prefs[Keys.MAP_CACHE_ESTIMATED_BYTES_SAVED] = counters.estimatedBytesSaved.coerceAtLeast(0L)
            prefs[Keys.MAP_CACHE_AVG_TILE_BYTES] = counters.avgTileBytes.coerceIn(4_096L, 250_000L)
        }
    }

    suspend fun getAiModelOverrides(): AiModelOverrides {
        val version = RadarAppState.currentAiModelMutationVersion()
        return aiModelOverridesFlow.first().also { overrides ->
            RadarAppState.hydrateAiModelOverridesIfUnchanged(version, overrides)
        }
    }

    suspend fun getAiCopilotModelId(): String {
        return getAiModelOverrides().normalizedCopilotModelId
    }

    suspend fun getAiTaggingModelId(): String {
        return getAiModelOverrides().normalizedTaggingModelId
    }

    suspend fun getAiKeyTier(): AiKeyTier {
        return getAiModelOverrides().aiKeyTier
    }

    suspend fun setAiKeyTier(tier: AiKeyTier): AiKeyTier {
        var updated = RadarAppState.aiModelOverrides.value.copy(aiKeyTier = tier).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.AI_KEY_TIER] = tier.storageKey
            updated = parseAiModelOverridesFromPreferences(prefs)
        }
        RadarAppState.updateAiModelOverrides(updated)
        return updated.aiKeyTier
    }

    suspend fun saveAiCopilotModelId(modelId: String): String {
        val currentTier = RadarAppState.aiModelOverrides.value.aiKeyTier
        val fallbackNormalized = AiModelOverrides.normalizeCopilotModelId(
            modelId,
            AiModelOverrides.defaultCopilotModelForTier(currentTier)
        )
        var updated = RadarAppState.aiModelOverrides.value.copy(
            aiCopilotModelId = fallbackNormalized
        ).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            val tier = AiKeyTier.fromStorageName(prefs[Keys.AI_KEY_TIER])
            val normalized = AiModelOverrides.normalizeCopilotModelId(
                modelId,
                AiModelOverrides.defaultCopilotModelForTier(tier)
            )
            prefs[Keys.AI_COPILOT_MODEL_ID] = normalized
            prefs[Keys.AI_KEY_TIER] = tier.storageKey
            updated = parseAiModelOverridesFromPreferences(prefs)
        }
        RadarAppState.updateAiModelOverrides(updated)
        return updated.normalizedCopilotModelId
    }

    suspend fun saveAiTaggingModelId(modelId: String): String {
        val currentTier = RadarAppState.aiModelOverrides.value.aiKeyTier
        val fallbackNormalized = AiModelOverrides.normalizeTaggingModelId(modelId, currentTier)
        var updated = RadarAppState.aiModelOverrides.value.copy(
            aiTaggingModelId = fallbackNormalized
        ).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            val tier = AiKeyTier.fromStorageName(prefs[Keys.AI_KEY_TIER])
            val normalized = AiModelOverrides.normalizeTaggingModelId(modelId, tier)
            prefs[Keys.AI_TAGGING_MODEL_ID] = normalized
            prefs[Keys.AI_KEY_TIER] = tier.storageKey
            updated = parseAiModelOverridesFromPreferences(prefs)
        }
        RadarAppState.updateAiModelOverrides(updated)
        return updated.normalizedTaggingModelId
    }

    suspend fun saveAiModelOverrides(
        aiCopilotModelId: String,
        aiTaggingModelId: String,
        aiKeyTier: AiKeyTier? = null
    ): AiModelOverrides {
        var normalized = AiModelOverrides(
            aiCopilotModelId = aiCopilotModelId,
            aiTaggingModelId = aiTaggingModelId,
            aiKeyTier = aiKeyTier ?: RadarAppState.aiModelOverrides.value.aiKeyTier
        ).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            val resolvedTier = aiKeyTier ?: AiKeyTier.fromStorageName(prefs[Keys.AI_KEY_TIER])
            normalized = AiModelOverrides(
                aiCopilotModelId = aiCopilotModelId,
                aiTaggingModelId = aiTaggingModelId,
                aiKeyTier = resolvedTier
            ).normalized()
            prefs[Keys.AI_COPILOT_MODEL_ID] = normalized.aiCopilotModelId
            prefs[Keys.AI_TAGGING_MODEL_ID] = normalized.aiTaggingModelId
            prefs[Keys.AI_KEY_TIER] = normalized.aiKeyTier.storageKey
        }
        RadarAppState.updateAiModelOverrides(normalized)
        return normalized
    }

    suspend fun resetAiModelOverridesToDefaults(): AiModelOverrides {
        val defaults = AiModelOverrides()
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.AI_COPILOT_MODEL_ID] = defaults.aiCopilotModelId
            prefs[Keys.AI_TAGGING_MODEL_ID] = defaults.aiTaggingModelId
            prefs[Keys.AI_KEY_TIER] = defaults.aiKeyTier.storageKey
        }
        RadarAppState.updateAiModelOverrides(defaults)
        return defaults
    }

    suspend fun getBanditModePreferences(): BanditModePreferences {
        val version = RadarAppState.currentBanditModeMutationVersion()
        return banditModePreferencesFlow.first().also { preferences ->
            RadarAppState.hydrateBanditModePreferencesIfUnchanged(version, preferences)
        }
    }

    suspend fun saveBanditModeEnabled(enabled: Boolean): Boolean {
        var updated = RadarAppState.banditModePreferences.value.copy(banditModeEnabled = enabled)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.BANDIT_MODE_ENABLED] = enabled
            updated = parseBanditModePreferencesFromPreferences(prefs)
        }
        RadarAppState.updateBanditModePreferences(updated)
        return enabled
    }

    suspend fun saveBanditCarAvatarEnabled(enabled: Boolean): Boolean {
        var updated = RadarAppState.banditModePreferences.value.copy(banditCarAvatarEnabled = enabled)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.BANDIT_CAR_AVATAR_ENABLED] = enabled
            updated = parseBanditModePreferencesFromPreferences(prefs)
        }
        RadarAppState.updateBanditModePreferences(updated)
        return enabled
    }

    suspend fun saveBanditAlertFlashesEnabled(enabled: Boolean): Boolean {
        var updated = RadarAppState.banditModePreferences.value.copy(banditAlertFlashesEnabled = enabled)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.BANDIT_ALERT_FLASHES_ENABLED] = enabled
            updated = parseBanditModePreferencesFromPreferences(prefs)
        }
        RadarAppState.updateBanditModePreferences(updated)
        return enabled
    }

    suspend fun saveBanditVoicePromptsEnabled(enabled: Boolean): Boolean {
        var updated = RadarAppState.banditModePreferences.value.copy(banditVoicePromptsEnabled = enabled)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.BANDIT_VOICE_PROMPTS_ENABLED] = enabled
            updated = parseBanditModePreferencesFromPreferences(prefs)
        }
        RadarAppState.updateBanditModePreferences(updated)
        return enabled
    }

    suspend fun saveBanditRogerBeepEnabled(enabled: Boolean): Boolean {
        var updated = RadarAppState.banditModePreferences.value.copy(banditRogerBeepEnabled = enabled)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.BANDIT_ROGER_BEEP_ENABLED] = enabled
            updated = parseBanditModePreferencesFromPreferences(prefs)
        }
        RadarAppState.updateBanditModePreferences(updated)
        return enabled
    }

    suspend fun saveBanditModePreferences(preferences: BanditModePreferences): BanditModePreferences {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.BANDIT_MODE_ENABLED] = preferences.banditModeEnabled
            prefs[Keys.BANDIT_CAR_AVATAR_ENABLED] = preferences.banditCarAvatarEnabled
            prefs[Keys.BANDIT_ALERT_FLASHES_ENABLED] = preferences.banditAlertFlashesEnabled
            prefs[Keys.BANDIT_VOICE_PROMPTS_ENABLED] = preferences.banditVoicePromptsEnabled
            prefs[Keys.BANDIT_ROGER_BEEP_ENABLED] = preferences.banditRogerBeepEnabled
        }
        RadarAppState.updateBanditModePreferences(preferences)
        return preferences
    }

    private fun writeCockpitThemeStateToPreferences(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        state: com.example.theme.CockpitThemeState
    ) {
        val normalized = state.normalized()
        prefs[Keys.ACTIVE_COCKPIT_THEME_ID] = normalized.activeThemeId
        prefs[Keys.INSTALLED_CUSTOM_THEMES_JSON] =
            com.example.theme.CockpitThemePersistenceCodec.encodeCustomThemes(normalized.customThemes)
        prefs[Keys.THEME_SELECTED_SWATCHES_JSON] =
            com.example.theme.CockpitThemePersistenceCodec.encodeSelectedSwatches(normalized.selectedSwatchIndices)
        prefs[Keys.THEME_AUDIO_CUES_ENABLED] = normalized.themeAudioCuesEnabled
        prefs[Keys.THEME_CAR_AVATAR_ENABLED] = normalized.themeCarAvatarEnabled
        prefs[Keys.THEME_VOICE_PROMPTS_ENABLED] = normalized.themeVoicePromptsEnabled
    }

    private fun applyCockpitThemeStateToAppState(
        updated: com.example.theme.CockpitThemeState,
        expectedMutationVersion: Long?
    ) {
        if (expectedMutationVersion != null) {
            RadarAppState.hydrateCockpitThemeStateIfUnchanged(expectedMutationVersion, updated)
        } else {
            RadarAppState.updateCockpitThemeState(updated)
        }
    }

    suspend fun getCockpitThemeState(): com.example.theme.CockpitThemeState {
        val version = RadarAppState.currentCockpitThemeMutationVersion()
        return cockpitThemeStateFlow.first().also { state ->
            RadarAppState.hydrateCockpitThemeStateIfUnchanged(version, state)
        }
    }

    suspend fun saveThemeAudioCuesEnabled(
        enabled: Boolean,
        expectedMutationVersion: Long? = null
    ): com.example.theme.CockpitThemeState {
        var updated = RadarAppState.cockpitThemeState.value
        context.radarSettingsDataStore.edit { prefs ->
            val current = parseCockpitThemeStateFromPreferences(prefs)
            val next = current.copy(themeAudioCuesEnabled = enabled).normalized()
            writeCockpitThemeStateToPreferences(prefs, next)
            updated = next
        }
        applyCockpitThemeStateToAppState(updated, expectedMutationVersion)
        return updated
    }

    suspend fun saveThemeCarAvatarEnabled(
        enabled: Boolean,
        expectedMutationVersion: Long? = null
    ): com.example.theme.CockpitThemeState {
        var updated = RadarAppState.cockpitThemeState.value
        context.radarSettingsDataStore.edit { prefs ->
            val current = parseCockpitThemeStateFromPreferences(prefs)
            val next = current.copy(themeCarAvatarEnabled = enabled).normalized()
            writeCockpitThemeStateToPreferences(prefs, next)
            updated = next
        }
        applyCockpitThemeStateToAppState(updated, expectedMutationVersion)
        return updated
    }

    suspend fun saveThemeVoicePromptsEnabled(
        enabled: Boolean,
        expectedMutationVersion: Long? = null
    ): com.example.theme.CockpitThemeState {
        var updated = RadarAppState.cockpitThemeState.value
        context.radarSettingsDataStore.edit { prefs ->
            val current = parseCockpitThemeStateFromPreferences(prefs)
            val next = current.copy(themeVoicePromptsEnabled = enabled).normalized()
            writeCockpitThemeStateToPreferences(prefs, next)
            updated = next
        }
        applyCockpitThemeStateToAppState(updated, expectedMutationVersion)
        return updated
    }

    suspend fun saveCockpitThemeState(
        state: com.example.theme.CockpitThemeState,
        expectedMutationVersion: Long? = null
    ): com.example.theme.CockpitThemeState {
        val normalized = state.normalized()
        context.radarSettingsDataStore.edit { prefs ->
            writeCockpitThemeStateToPreferences(prefs, normalized)
        }
        applyCockpitThemeStateToAppState(normalized, expectedMutationVersion)
        return normalized
    }

    suspend fun saveActiveCockpitThemeId(
        themeId: String,
        expectedMutationVersion: Long? = null
    ): com.example.theme.CockpitThemeState {
        var updated = RadarAppState.cockpitThemeState.value
        var shouldReconcileAppState = true
        context.radarSettingsDataStore.edit { prefs ->
            val current = parseCockpitThemeStateFromPreferences(prefs)
            val inMemoryHasTheme = RadarAppState.cockpitThemeState.value.themeById(themeId) != null
            if (expectedMutationVersion != null && current.themeById(themeId) == null && inMemoryHasTheme) {
                // Preserve in-memory custom catalog if it hasn't been written to DataStore yet.
                shouldReconcileAppState = false
                updated = RadarAppState.cockpitThemeState.value
            } else {
                val next = current.copy(activeThemeId = themeId).normalized()
                writeCockpitThemeStateToPreferences(prefs, next)
                updated = next
            }
        }
        if (shouldReconcileAppState) {
            applyCockpitThemeStateToAppState(updated, expectedMutationVersion)
        }
        return updated
    }

    suspend fun reconcileInstalledCustomThemes(
        validCustomThemeIds: Set<String>,
        expectedMutationVersion: Long? = null
    ): com.example.theme.CockpitThemeState {
        var updated = RadarAppState.cockpitThemeState.value
        context.radarSettingsDataStore.edit { prefs ->
            val current = parseCockpitThemeStateFromPreferences(prefs)
            val reconciledCustom = current.customThemes.filter { it.id in validCustomThemeIds }
            val next = current.copy(customThemes = reconciledCustom).normalized()
            writeCockpitThemeStateToPreferences(prefs, next)
            updated = next
        }
        applyCockpitThemeStateToAppState(updated, expectedMutationVersion)
        return updated
    }

    suspend fun saveThemeSelectedSwatchIndex(
        themeId: String,
        swatchIndex: Int,
        expectedMutationVersion: Long? = null
    ): com.example.theme.CockpitThemeState {
        var updated = RadarAppState.cockpitThemeState.value
        context.radarSettingsDataStore.edit { prefs ->
            val current = parseCockpitThemeStateFromPreferences(prefs)
            val theme = current.themeById(themeId)
            val next = if (theme == null || theme.vehicle.colorSwatches.isEmpty()) {
                current
            } else {
                val clamped = swatchIndex.coerceIn(0, theme.vehicle.colorSwatches.lastIndex)
                val nextSwatches = LinkedHashMap(current.selectedSwatchIndices)
                nextSwatches[themeId] = clamped
                current.copy(selectedSwatchIndices = nextSwatches).normalized()
            }
            writeCockpitThemeStateToPreferences(prefs, next)
            updated = next
        }
        applyCockpitThemeStateToAppState(updated, expectedMutationVersion)
        return updated
    }

    suspend fun upsertCustomThemeMetadata(
        theme: com.example.theme.CockpitThemeSpec
    ): com.example.theme.CockpitThemeState {
        val sanitized = theme.copy(isBuiltIn = false).sanitized()
        var updated = RadarAppState.cockpitThemeState.value
        context.radarSettingsDataStore.edit { prefs ->
            val current = parseCockpitThemeStateFromPreferences(prefs)
            val nextCustom = current.customThemes
                .filterNot { it.id == sanitized.id } + sanitized
            val nextSwatches = LinkedHashMap(current.selectedSwatchIndices)
            if (sanitized.vehicle.colorSwatches.isEmpty()) {
                nextSwatches.remove(sanitized.id)
            } else {
                val existingIdx = nextSwatches[sanitized.id] ?: 0
                nextSwatches[sanitized.id] = existingIdx.coerceIn(0, sanitized.vehicle.colorSwatches.lastIndex)
            }
            val next = current.copy(
                customThemes = nextCustom,
                selectedSwatchIndices = nextSwatches
            ).normalized()
            writeCockpitThemeStateToPreferences(prefs, next)
            updated = next
        }
        RadarAppState.updateCockpitThemeState(updated)
        return updated
    }

    suspend fun removeCustomThemeMetadata(themeId: String): com.example.theme.CockpitThemeState {
        var updated = RadarAppState.cockpitThemeState.value
        context.radarSettingsDataStore.edit { prefs ->
            val current = parseCockpitThemeStateFromPreferences(prefs)
            val nextCustom = current.customThemes.filterNot { it.id == themeId }
            val nextSwatches = LinkedHashMap(current.selectedSwatchIndices).apply {
                remove(themeId)
            }
            val nextActiveId = if (current.activeThemeId == themeId) {
                com.example.theme.CockpitThemeSpec.DEFAULT_THEME_ID
            } else {
                current.activeThemeId
            }
            val next = current.copy(
                activeThemeId = nextActiveId,
                customThemes = nextCustom,
                selectedSwatchIndices = nextSwatches
            ).normalized()
            writeCockpitThemeStateToPreferences(prefs, next)
            updated = next
        }
        RadarAppState.updateCockpitThemeState(updated)
        return updated
    }

    private fun writePitWallPreferencesToPreferences(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        preferences: com.example.theme.PitWallPreferences
    ) {
        val normalized = preferences.normalized()
        prefs[Keys.PIT_WALL_CAR_AVATAR_ENABLED] = normalized.pitWallCarAvatarEnabled
        prefs[Keys.PIT_WALL_RACE_CLASS] = normalized.pitWallRaceClass.storageKey
        prefs[Keys.PIT_WALL_LIVERY_INDEX] = normalized.clampedLiveryIndex
        prefs[Keys.PIT_WALL_CAR_NUMBER] = normalized.sanitizedCustomCarNumber
    }

    suspend fun getPitWallPreferences(): com.example.theme.PitWallPreferences {
        val version = RadarAppState.currentPitWallMutationVersion()
        return pitWallPreferencesFlow.first().also { preferences ->
            RadarAppState.hydratePitWallPreferencesIfUnchanged(version, preferences)
        }
    }

    suspend fun savePitWallCarAvatarEnabled(enabled: Boolean): Boolean {
        var updated = RadarAppState.pitWallPreferences.value.copy(pitWallCarAvatarEnabled = enabled).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.PIT_WALL_CAR_AVATAR_ENABLED] = enabled
            updated = parsePitWallPreferencesFromPreferences(prefs)
        }
        RadarAppState.updatePitWallPreferences(updated)
        return enabled
    }

    suspend fun savePitWallRaceClass(
        raceClass: com.example.theme.PitWallRaceClass
    ): com.example.theme.PitWallPreferences {
        var updated = RadarAppState.pitWallPreferences.value.copy(
            pitWallRaceClass = raceClass,
            pitWallLiveryIndex = raceClass.clampLiveryIndex(RadarAppState.pitWallPreferences.value.pitWallLiveryIndex)
        ).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            val current = parsePitWallPreferencesFromPreferences(prefs)
            val next = current.copy(
                pitWallRaceClass = raceClass,
                pitWallLiveryIndex = raceClass.clampLiveryIndex(current.pitWallLiveryIndex)
            ).normalized()
            writePitWallPreferencesToPreferences(prefs, next)
            updated = next
        }
        RadarAppState.updatePitWallPreferences(updated)
        return updated
    }

    suspend fun savePitWallLiveryIndex(
        liveryIndex: Int
    ): com.example.theme.PitWallPreferences {
        var updated = RadarAppState.pitWallPreferences.value
        context.radarSettingsDataStore.edit { prefs ->
            val current = parsePitWallPreferencesFromPreferences(prefs)
            val clamped = current.pitWallRaceClass.clampLiveryIndex(liveryIndex)
            val next = current.copy(pitWallLiveryIndex = clamped).normalized()
            writePitWallPreferencesToPreferences(prefs, next)
            updated = next
        }
        RadarAppState.updatePitWallPreferences(updated)
        return updated
    }

    suspend fun savePitWallCarNumber(
        carNumber: String
    ): com.example.theme.PitWallPreferences {
        val sanitized = com.example.theme.PitWallPreferences.sanitizeCarNumber(carNumber)
        var updated = RadarAppState.pitWallPreferences.value.copy(pitWallCarNumber = sanitized).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            val current = parsePitWallPreferencesFromPreferences(prefs)
            val next = current.copy(pitWallCarNumber = sanitized).normalized()
            writePitWallPreferencesToPreferences(prefs, next)
            updated = next
        }
        RadarAppState.updatePitWallPreferences(updated)
        return updated
    }

    suspend fun savePitWallPreferences(
        preferences: com.example.theme.PitWallPreferences
    ): com.example.theme.PitWallPreferences {
        val normalized = preferences.normalized()
        context.radarSettingsDataStore.edit { prefs ->
            writePitWallPreferencesToPreferences(prefs, normalized)
        }
        RadarAppState.updatePitWallPreferences(normalized)
        return normalized
    }

    suspend fun getTopHudFontScale(): Float {
        val version = RadarAppState.currentTopHudFontScaleMutationVersion()
        return topHudFontScaleFlow.first().also { scale ->
            RadarAppState.hydrateTopHudFontScaleIfUnchanged(version, scale)
        }
    }

    suspend fun saveTopHudFontScale(scale: Float): Float {
        val snapped = TopHudFontScale.snap(scale)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.TOP_HUD_FONT_SCALE] = snapped
        }
        RadarAppState.updateTopHudFontScale(snapped)
        return snapped
    }

    suspend fun getPlayCompliantAaLayoutEnabled(): Boolean {
        val version = RadarAppState.currentPlayCompliantAaLayoutMutationVersion()
        return playCompliantAaLayoutEnabledFlow.first().also { enabled ->
            RadarAppState.hydratePlayCompliantAaLayoutEnabledIfUnchanged(version, enabled)
        }
    }

    suspend fun savePlayCompliantAaLayoutEnabled(enabled: Boolean): Boolean {
        val effective = if (com.example.BuildConfig.IS_PLAY_STORE) true else enabled
        if (!com.example.BuildConfig.IS_PLAY_STORE) {
            context.radarSettingsDataStore.edit { prefs ->
                prefs[Keys.PLAY_COMPLIANT_AA_LAYOUT_ENABLED] = effective
            }
        }
        RadarAppState.updatePlayCompliantAaLayoutEnabled(effective)
        return effective
    }

    suspend fun getDiagnosticExportSanitized(): Boolean {
        val version = RadarAppState.currentDiagnosticExportSanitizedMutationVersion()
        return diagnosticExportSanitizedFlow.first().also { sanitized ->
            RadarAppState.hydrateDiagnosticExportSanitizedIfUnchanged(version, sanitized)
        }
    }

    suspend fun setDiagnosticExportSanitized(sanitized: Boolean): Boolean {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.DIAGNOSTIC_EXPORT_SANITIZED] = sanitized
        }
        RadarAppState.updateDiagnosticExportSanitized(sanitized)
        return sanitized
    }

    // -------------------------------------------------------------------------
    // Direct Regional OSM Overpass Camera Cache Metadata
    // -------------------------------------------------------------------------

    private fun parseTrafficCameraDbStatus(prefs: Preferences): TrafficCameraDbStatus {
        val persistedSpeed = (prefs[Keys.CAMERA_DB_SPEED_COUNT] ?: 0).coerceAtLeast(0)
        val persistedRedLight = (prefs[Keys.CAMERA_DB_RED_LIGHT_COUNT] ?: 0).coerceAtLeast(0)
        val persistedCombined = (prefs[Keys.CAMERA_DB_COMBINED_COUNT] ?: 0).coerceAtLeast(0)
        val persistedTotal = (prefs[Keys.CAMERA_DB_TOTAL_COUNT]
            ?: (persistedSpeed + persistedRedLight + persistedCombined)).coerceAtLeast(0)
        val lastUpdated = prefs[Keys.CAMERA_DB_LAST_UPDATED_MS]
            ?: prefs[Keys.LEGACY_LAST_OVERPASS_CAMERA_REFRESH_AT_MS]
            ?: 0L
        val radiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(
            prefs[Keys.CAMERA_DOWNLOAD_RADIUS_MI] ?: RadarHudSettings.DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI
        )
        val weeklyWifiAutoRefresh = prefs[Keys.CAMERA_WEEKLY_WIFI_AUTO_REFRESH_ENABLED] ?: true
        val lastMirrorLabel = prefs[Keys.CAMERA_DB_LAST_MIRROR_LABEL]?.takeIf { it.isNotBlank() }
        return TrafficCameraDbStatus(
            speedCameraCount = persistedSpeed,
            redLightCameraCount = persistedRedLight,
            combinedCameraCount = persistedCombined,
            totalCameraCount = persistedTotal,
            lastUpdatedMs = lastUpdated.coerceAtLeast(0L),
            cameraDownloadRadiusMi = radiusMi,
            cameraWeeklyWifiAutoRefreshEnabled = weeklyWifiAutoRefresh,
            lastMirrorLabel = lastMirrorLabel
        )
    }

    val trafficCameraDbStatusFlow: Flow<TrafficCameraDbStatus> =
        context.radarSettingsDataStore.data
            .map { prefs -> parseTrafficCameraDbStatus(prefs) }
            .distinctUntilChanged()

    suspend fun getTrafficCameraDbStatus(): TrafficCameraDbStatus {
        val status = trafficCameraDbStatusFlow.first()
        RadarAppState.updateTrafficCameraDbStatus(status)
        return status
    }

    suspend fun saveTrafficCameraDbMetadata(
        speedCameraCount: Int,
        redLightCameraCount: Int,
        combinedCameraCount: Int,
        totalCameraCount: Int,
        lastUpdatedMs: Long,
        lastMirrorLabel: String? = null
    ): TrafficCameraDbStatus {
        var updated = TrafficCameraDbStatus()
        context.radarSettingsDataStore.edit { prefs ->
            val safeSpeed = speedCameraCount.coerceAtLeast(0)
            val safeRedLight = redLightCameraCount.coerceAtLeast(0)
            val safeCombined = combinedCameraCount.coerceAtLeast(0)
            val safeTotal = totalCameraCount.coerceAtLeast(safeSpeed + safeRedLight + safeCombined)
            val safeUpdatedMs = lastUpdatedMs.coerceAtLeast(0L)
            prefs[Keys.CAMERA_DB_SPEED_COUNT] = safeSpeed
            prefs[Keys.CAMERA_DB_RED_LIGHT_COUNT] = safeRedLight
            prefs[Keys.CAMERA_DB_COMBINED_COUNT] = safeCombined
            prefs[Keys.CAMERA_DB_TOTAL_COUNT] = safeTotal
            prefs[Keys.CAMERA_DB_LAST_UPDATED_MS] = safeUpdatedMs
            when {
                safeUpdatedMs <= 0L -> prefs.remove(Keys.CAMERA_DB_LAST_MIRROR_LABEL)
                !lastMirrorLabel.isNullOrBlank() -> prefs[Keys.CAMERA_DB_LAST_MIRROR_LABEL] = lastMirrorLabel.trim()
            }
            updated = parseTrafficCameraDbStatus(prefs)
        }
        RadarAppState.updateTrafficCameraDbStatus(updated)
        return updated
    }

    suspend fun saveCameraDownloadRadiusMi(radiusMi: Int): Int {
        val normalized = RadarHudSettings.normalizeCameraDownloadRadiusMi(radiusMi)
        val current = RadarAppState.settings.value
        saveSettings(current.copy(cameraDownloadRadiusMi = normalized))
        RadarAppState.updateTrafficCameraDbStatus(
            RadarAppState.trafficCameraDbStatus.value.copy(cameraDownloadRadiusMi = normalized)
        )
        return normalized
    }

    suspend fun saveCameraWeeklyWifiAutoRefreshEnabled(enabled: Boolean): Boolean {
        val current = RadarAppState.settings.value
        saveSettings(current.copy(cameraWeeklyWifiAutoRefreshEnabled = enabled))
        RadarAppState.updateTrafficCameraDbStatus(
            RadarAppState.trafficCameraDbStatus.value.copy(cameraWeeklyWifiAutoRefreshEnabled = enabled)
        )
        return enabled
    }

    suspend fun saveOverpassEndpointUrl(rawUrl: String): String {
        val normalized = com.example.service.OverpassCameraClient.normalizeCustomEndpointUrl(rawUrl).orEmpty()
        val current = RadarAppState.settings.value
        saveSettings(current.copy(overpassEndpointUrl = normalized))
        return normalized
    }

    // -------------------------------------------------------------------------
    // Dedicated Regional Road-Control Cache Settings & Last Sync Persistence
    // -------------------------------------------------------------------------

    suspend fun setRoadControlDownloadRadiusMi(radiusMi: Int): Int {
        val normalized = com.example.service.sanitizeRoadControlRadiusMi(radiusMi)
        val current = RadarAppState.settings.value
        saveSettings(current.copy(roadControlDownloadRadiusMi = normalized))
        return normalized
    }

    suspend fun setRoadControlWeeklyWifiAutoRefreshEnabled(enabled: Boolean): Boolean {
        val current = RadarAppState.settings.value
        saveSettings(current.copy(roadControlWeeklyWifiAutoRefreshEnabled = enabled))
        return enabled
    }

    suspend fun setShowWazeHeatmapEnabled(enabled: Boolean): Boolean {
        val current = RadarAppState.settings.value
        saveSettings(current.copy(showWazeHeatmapEnabled = enabled))
        return enabled
    }

    suspend fun setRoadControlLastSyncEpochMs(epochMs: Long): Long {
        val safeEpochMs = epochMs.coerceAtLeast(0L)
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.ROAD_CONTROL_LAST_SYNC_MS] = safeEpochMs
        }
        updateRoadControlCacheSyncState { current ->
            current.copy(lastSyncEpochMs = safeEpochMs)
        }
        return safeEpochMs
    }

    suspend fun getRoadControlLastSyncEpochMs(): Long {
        val persisted = (context.radarSettingsDataStore.data.first()[Keys.ROAD_CONTROL_LAST_SYNC_MS] ?: 0L)
            .coerceAtLeast(0L)
        if (persisted > 0L) {
            updateRoadControlCacheSyncState { current ->
                if (current.lastSyncEpochMs == 0L) {
                    current.copy(lastSyncEpochMs = persisted)
                } else {
                    current
                }
            }
        }
        return persisted
    }

    // -------------------------------------------------------------------------
    // Fresh-Install-Only First-Install Setup Flag
    // -------------------------------------------------------------------------

    /**
     * Resolves whether first-install setup has completed.
     * Automatically resolves to `true` for existing/upgrading installs whenever ANY prior
     * persisted settings, Garage vehicle profiles, saved destinations, or lockouts already exist,
     * and `false` ONLY on a genuinely fresh install.
     */
    val hasCompletedFirstInstallSetupFlow: Flow<Boolean> =
        context.radarSettingsDataStore.data
            .map { prefs -> resolveFirstInstallSetupCompleted(prefs) }
            .distinctUntilChanged()

    suspend fun getHasCompletedFirstInstallSetup(): Boolean {
        val prefs = context.radarSettingsDataStore.data.first()
        return hydrateFirstInstallSetupFromPreferences(prefs)
    }

    private suspend fun hydrateFirstInstallSetupFromPreferences(prefs: Preferences): Boolean {
        val resolvedFromPrefs = resolveFirstInstallSetupCompleted(prefs)
        if (resolvedFromPrefs) {
            if (prefs[Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP] != true) {
                context.radarSettingsDataStore.edit { mutable ->
                    mutable[Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP] = true
                }
            }
            RadarAppState.updateHasCompletedFirstInstallSetup(true)
            return true
        }

        // Check secondary stores (saved destinations, lockouts, Room encounters/zones) to ensure
        // existing/upgrading installs never see the fresh-install wizard.
        val hasExistingUserState = hasExistingPersistedUserData()
        if (hasExistingUserState) {
            context.radarSettingsDataStore.edit { mutable ->
                mutable[Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP] = true
            }
            RadarAppState.updateHasCompletedFirstInstallSetup(true)
            return true
        }

        RadarAppState.updateHasCompletedFirstInstallSetup(false)
        return false
    }

    /**
     * Cold-start single-snapshot DataStore metadata hydrator (`C2-OPT-15`) reading
     * `radarSettingsDataStore.data.first()` once to hydrate [TrafficCameraDbStatus],
     * `roadControlLastSyncEpochMs`, and `firstInstallSetupCompleted`, returning the persisted
     * `lastPerformanceTripSessionId` (or `null` when unset/blank).
     */
    suspend fun hydrateServiceStartupMetadata(): String? {
        val prefs = context.radarSettingsDataStore.data.first()
        RadarAppState.updateTrafficCameraDbStatus(parseTrafficCameraDbStatus(prefs))
        val persistedRoadControlLastSync = (prefs[Keys.ROAD_CONTROL_LAST_SYNC_MS] ?: 0L)
            .coerceAtLeast(0L)
        if (persistedRoadControlLastSync > 0L) {
            updateRoadControlCacheSyncState { current ->
                if (current.lastSyncEpochMs == 0L) {
                    current.copy(lastSyncEpochMs = persistedRoadControlLastSync)
                } else {
                    current
                }
            }
        }
        hydrateFirstInstallSetupFromPreferences(prefs)
        return prefs[Keys.LAST_PERFORMANCE_TRIP_SESSION_ID]?.trim()?.ifBlank { null }
    }

    suspend fun markFirstInstallSetupCompleted() {
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP] = true
        }
        RadarAppState.updateHasCompletedFirstInstallSetup(true)
    }

    internal fun resolveFirstInstallSetupCompleted(prefs: Preferences): Boolean {
        prefs[Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP]?.let { explicit ->
            return explicit
        }
        // Any previously saved key in radar_hud_settings (including Garage vehicle profiles,
        // driver mode, preferences, or GPS fixes) indicates an existing/upgrading install.
        return prefs.asMap().keys.any { key ->
            key != Keys.HAS_COMPLETED_FIRST_INSTALL_SETUP &&
                key != Keys.GARAGE_INITIALIZED &&
                key != Keys.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98 &&
                key != Keys.UNIFIED_SETTINGS_MIGRATED_V105 &&
                key != Keys.LAST_SEEN_AA_VIEWPORT_JSON
        }
    }

    private suspend fun hasExistingPersistedUserData(): Boolean {
        val hasFavorites = runCatching {
            FavoriteDestinationsStore(context).favoriteDestinationsFlow.first().isNotEmpty()
        }.getOrDefault(false)
        if (hasFavorites) return true

        val hasRecents = runCatching {
            RecentDestinationsStore(context).recentDestinationsFlow.first().isNotEmpty()
        }.getOrDefault(false)
        if (hasRecents) return true

        val hasLegacyLockouts = runCatching {
            com.example.lockout.LockoutStore(context).lockoutsFlow.first().isNotEmpty()
        }.getOrDefault(false)
        if (hasLegacyLockouts) return true

        val hasRoomRecords = runCatching {
            val db = com.example.db.RadarAlertDatabase.getInstance(context)
            db.autoMuteZoneDao().getAllZones().isNotEmpty() ||
                db.alertHistoryDao().countAll() > 0 ||
                db.gpsLossMuteZoneDao().getAllZones().isNotEmpty()
        }.getOrDefault(false)
        return hasRoomRecords
    }

    // -------------------------------------------------------------------------
    // Per-Vehicle Parked Pin Persistence
    // -------------------------------------------------------------------------

    /**
     * Read-only flow of all persisted [ParkedVehiclePin] entries keyed by `vehicleId`.
     * Hydrates [RadarAppState] without mutating DataStore so standalone phone-only app opens
     * never overwrite or clear parked vehicle pins.
     */
    val parkedVehiclePinsFlow: Flow<Map<String, ParkedVehiclePin>> =
        context.radarSettingsDataStore.data
            .map { prefs -> prefs[Keys.PARKED_VEHICLE_PINS_JSON] }
            .distinctUntilChanged()
            .map { rawJson ->
                val decoded = ParkedVehiclePinJsonCodec.decode(rawJson)
                RadarAppState.hydrateParkedVehiclePins(decoded)
                decoded
            }
            .distinctUntilChanged()

    suspend fun getParkedVehiclePins(): Map<String, ParkedVehiclePin> =
        parkedVehiclePinsFlow.first()

    suspend fun getParkedVehiclePin(vehicleId: String): ParkedVehiclePin? {
        val cleanId = vehicleId.trim()
        if (cleanId.isEmpty()) return null
        return getParkedVehiclePins()[cleanId]
    }

    suspend fun saveParkedVehiclePin(pin: ParkedVehiclePin): Map<String, ParkedVehiclePin> {
        val normalized = pin.normalized()
        if (!normalized.isValid()) return getParkedVehiclePins()
        var updatedPins: Map<String, ParkedVehiclePin> = emptyMap()
        context.radarSettingsDataStore.edit { prefs ->
            val existing = ParkedVehiclePinJsonCodec.decode(prefs[Keys.PARKED_VEHICLE_PINS_JSON])
            val mutable = LinkedHashMap(existing)
            mutable[normalized.vehicleId] = normalized
            updatedPins = mutable
            prefs[Keys.PARKED_VEHICLE_PINS_JSON] = ParkedVehiclePinJsonCodec.encode(mutable)
        }
        RadarAppState.saveParkedVehiclePin(normalized)
        return updatedPins
    }

    suspend fun clearParkedVehiclePin(vehicleId: String): Map<String, ParkedVehiclePin> {
        val cleanId = vehicleId.trim()
        if (cleanId.isEmpty()) return getParkedVehiclePins()
        var updatedPins: Map<String, ParkedVehiclePin> = emptyMap()
        context.radarSettingsDataStore.edit { prefs ->
            val existing = ParkedVehiclePinJsonCodec.decode(prefs[Keys.PARKED_VEHICLE_PINS_JSON])
            val mutable = LinkedHashMap(existing)
            mutable.remove(cleanId)
            updatedPins = mutable
            if (mutable.isEmpty()) {
                prefs.remove(Keys.PARKED_VEHICLE_PINS_JSON)
            } else {
                prefs[Keys.PARKED_VEHICLE_PINS_JSON] = ParkedVehiclePinJsonCodec.encode(mutable)
            }
        }
        RadarAppState.clearParkedVehiclePin(cleanId)
        return updatedPins
    }

    data class HighwayZoomTightMigrationResult(
        val didMigrate: Boolean,
        val resolvedMode: HighwayFollowZoomMode,
        val markMigratedFlag: Boolean,
        val migratedEnthusiastProfileJson: String? = null,
        val migratedStandardProfileJson: String? = null
    )

    data class UnifiedSettingsMigrationResult(
        val didMigrate: Boolean,
        val migratedSettings: RadarHudSettings,
        val markMigratedFlag: Boolean
    )

    companion object {
        const val TURN_PREVIEW_ALWAYS: Float = RadarHudSettings.TURN_PREVIEW_ALWAYS
        const val HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98_KEY_NAME: String =
            "highway_zoom_default_tight_migrated_v98"
        const val UNIFIED_SETTINGS_MIGRATED_V105_KEY_NAME: String =
            "unified_settings_migrated_v105"
        const val LAST_SEEN_AA_VIEWPORT_JSON_KEY_NAME: String =
            "last_seen_aa_viewport_json"
        const val DEFAULT_VIEWPORT_PERSIST_DEBOUNCE_MS: Long = 750L
        private const val EMPTY_SET_SENTINEL = "__NONE__"
        private val HIGHWAY_ZOOM_JSON_FIELD_REGEX = Regex(
            """"highwayFollowZoomMode"\s*:\s*"[^"]*""""
        )

        // OPUS-02: Process-scoped debounced AA viewport persister (never cancelled by RadarNavScreen.screenScope).
        private val viewportPersistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val viewportPersistLock = Any()
        private val viewportWriteMutex = Mutex()
        private var pendingViewportSnapshot: AaViewportDiagnosticsSnapshot? = null
        private var lastPersistedGeometryKey: String? = null
        private var viewportDebounceJob: Job? = null

        private fun resolveAppContext(context: Context): Context =
            runCatching { context.applicationContext }.getOrNull() ?: context

        private fun syncPersistedViewportGeometryKeyFromDisk(diskGeometryKey: String?) {
            if (diskGeometryKey == null) return
            synchronized(viewportPersistLock) {
                if (lastPersistedGeometryKey == null &&
                    pendingViewportSnapshot == null &&
                    !viewportWriteMutex.isLocked
                ) {
                    lastPersistedGeometryKey = diskGeometryKey
                }
            }
        }

        /**
         * Process-scoped debounced background persister for last-seen Android Auto viewport
         * diagnostics. Ignores invalid `0x0` surfaces and duplicate [AaViewportDiagnosticsSnapshot.geometryKey]
         * values already persisted on disk; otherwise debounces [debounceMs] on `Dispatchers.IO`
         * and stores `snapshot.asDisconnectedLastSeen()`.
         */
        fun persistLastSeenAaViewportAsync(
            appContext: Context,
            snapshot: AaViewportDiagnosticsSnapshot,
            debounceMs: Long = DEFAULT_VIEWPORT_PERSIST_DEBOUNCE_MS
        ) {
            if (!snapshot.hasValidSurface) return
            val safeContext = resolveAppContext(appContext)
            RadarAppState.bindAppContext(safeContext)
            val normalized = snapshot.asDisconnectedLastSeen()
            val incomingKey = normalized.geometryKey
            val safeDelayMs = debounceMs.coerceAtLeast(0L)

            synchronized(viewportPersistLock) {
                if (incomingKey == lastPersistedGeometryKey) {
                    viewportDebounceJob?.cancel()
                    viewportDebounceJob = null
                    pendingViewportSnapshot = null
                    return
                }
                pendingViewportSnapshot = normalized
                viewportDebounceJob?.cancel()
                viewportDebounceJob = viewportPersistScope.launch {
                    if (safeDelayMs > 0L) {
                        delay(safeDelayMs)
                    }
                    drainAndPersistPendingViewport(safeContext)
                }
            }
        }

        /**
         * Cancels any active viewport debounce timer and asynchronously writes any pending
         * unpersisted snapshot immediately on the process-scoped `Dispatchers.IO` scope.
         */
        fun flushPendingLastSeenAaViewportAsync(appContext: Context) {
            val safeContext = resolveAppContext(appContext)
            RadarAppState.bindAppContext(safeContext)
            val shouldLaunch = synchronized(viewportPersistLock) {
                viewportDebounceJob?.cancel()
                viewportDebounceJob = null
                pendingViewportSnapshot != null
            }
            if (shouldLaunch) {
                viewportPersistScope.launch {
                    drainAndPersistPendingViewport(safeContext)
                }
            }
        }

        /**
         * Cancels any active viewport debounce timer and suspends until any pending unpersisted
         * snapshot has been written on `Dispatchers.IO`.
         */
        suspend fun flushPendingLastSeenAaViewport(appContext: Context) {
            val safeContext = resolveAppContext(appContext)
            RadarAppState.bindAppContext(safeContext)
            val hasPending = synchronized(viewportPersistLock) {
                viewportDebounceJob?.cancel()
                viewportDebounceJob = null
                pendingViewportSnapshot != null
            }
            if (!hasPending && !viewportWriteMutex.isLocked) return
            withContext(Dispatchers.IO) {
                drainAndPersistPendingViewport(safeContext)
            }
        }

        private suspend fun drainAndPersistPendingViewport(appContext: Context) {
            val safeContext = resolveAppContext(appContext)
            viewportWriteMutex.withLock {
                while (true) {
                    val toWrite: AaViewportDiagnosticsSnapshot = synchronized(viewportPersistLock) {
                        val candidate = pendingViewportSnapshot ?: return@withLock
                        if (candidate.geometryKey == lastPersistedGeometryKey) {
                            pendingViewportSnapshot = null
                            return@withLock
                        }
                        pendingViewportSnapshot = null
                        candidate
                    }
                    var failed = false
                    runCatching {
                        val encoded = AaViewportDiagnosticsSnapshot.JsonCodec.encode(toWrite)
                        safeContext.radarSettingsDataStore.edit { prefs ->
                            prefs[Keys.LAST_SEEN_AA_VIEWPORT_JSON] = encoded
                        }
                        synchronized(viewportPersistLock) {
                            lastPersistedGeometryKey = toWrite.geometryKey
                        }
                    }.onFailure {
                        failed = true
                        synchronized(viewportPersistLock) {
                            if (pendingViewportSnapshot == null &&
                                lastPersistedGeometryKey != toWrite.geometryKey
                            ) {
                                pendingViewportSnapshot = toWrite
                            }
                        }
                    }
                    if (failed) return@withLock
                }
            }
        }

        /**
         * Cancels any pending pre-restore debounced Android Auto viewport write and clears cached
         * geometry deduplication state so stale pre-restore state is never flushed over freshly
         * restored DataStore preferences.
         */
        fun cancelPendingLastSeenAaViewportForRestore() {
            synchronized(viewportPersistLock) {
                viewportDebounceJob?.cancel()
                viewportDebounceJob = null
                pendingViewportSnapshot = null
                lastPersistedGeometryKey = null
            }
        }

        fun resetLastSeenAaViewportPersisterForTest() {
            cancelPendingLastSeenAaViewportForRestore()
        }

        /**
         * Pure-JVM single-pass cursor decoder for comma-delimited forgotten vehicle preset IDs
         * without intermediate `split(',')` list allocations.
         */
        fun decodeForgottenPresetIdsPure(raw: String?): Set<String> {
            if (raw == null || raw.isEmpty()) return emptySet()
            val len = raw.length
            var result: LinkedHashSet<String>? = null
            var i = 0
            while (i < len) {
                var end = i
                while (end < len && raw[end] != ',') {
                    end++
                }
                var tokenStart = i
                while (tokenStart < end && raw[tokenStart].isWhitespace()) {
                    tokenStart++
                }
                var tokenEnd = end
                while (tokenEnd > tokenStart && raw[tokenEnd - 1].isWhitespace()) {
                    tokenEnd--
                }
                if (tokenStart < tokenEnd) {
                    val set = result ?: LinkedHashSet<String>(4).also { result = it }
                    set.add(raw.substring(tokenStart, tokenEnd))
                }
                i = end + 1
            }
            return result ?: emptySet()
        }

        internal fun pendingLastSeenAaViewportForTest(): AaViewportDiagnosticsSnapshot? =
            synchronized(viewportPersistLock) { pendingViewportSnapshot }

        internal fun lastPersistedAaViewportGeometryKeyForTest(): String? =
            synchronized(viewportPersistLock) { lastPersistedGeometryKey }

        private val _roadControlCacheSyncState = MutableStateFlow(RoadControlCacheSyncState())

        /**
         * Process-wide shared reactive sync state for regional road-control downloads,
         * observed by service, ViewModel, Heatmap, and Settings without modifying `RadarAppState`.
         */
        val roadControlCacheSyncState: StateFlow<RoadControlCacheSyncState> =
            _roadControlCacheSyncState.asStateFlow()

        fun updateRoadControlCacheSyncState(
            transform: (RoadControlCacheSyncState) -> RoadControlCacheSyncState
        ): RoadControlCacheSyncState = _roadControlCacheSyncState.updateAndGet(transform)

        fun resetRoadControlCacheSyncStateForTest() {
            _roadControlCacheSyncState.value = RoadControlCacheSyncState()
        }

        /**
         * Pure-JVM helper rewriting `"highwayFollowZoomMode"` inside a persisted DriverMode
         * profile JSON snapshot to `"TIGHT"` during the one-time v98 migration without requiring
         * Android framework JSON APIs.
         */
        fun rewriteProfileSnapshotHighwayZoomToTight(rawJson: String?): String? {
            if (rawJson.isNullOrBlank()) return rawJson
            return HIGHWAY_ZOOM_JSON_FIELD_REGEX.replace(
                rawJson,
                """"highwayFollowZoomMode":"${HighwayFollowZoomMode.TIGHT.name}""""
            )
        }

        /**
         * Pure-JVM decision logic for the one-time `highway_zoom_default_tight_migrated_v98`
         * DataStore migration:
         * - When [alreadyMigrated] is `false`, migrates the resolved mode and any stored profile
         *   snapshots to [HighwayFollowZoomMode.TIGHT] and signals `markMigratedFlag = true`.
         * - When [alreadyMigrated] is `true`, preserves the stored mode (including an explicit
         *   user switch back to [HighwayFollowZoomMode.WIDE]) without mutating profile snapshots.
         */
        fun resolveHighwayZoomDefaultTightMigration(
            alreadyMigrated: Boolean,
            storedModeRaw: String?,
            enthusiastProfileJson: String? = null,
            standardProfileJson: String? = null
        ): HighwayZoomTightMigrationResult {
            if (alreadyMigrated) {
                return HighwayZoomTightMigrationResult(
                    didMigrate = false,
                    resolvedMode = HighwayFollowZoomMode.fromStorageName(storedModeRaw),
                    markMigratedFlag = true,
                    migratedEnthusiastProfileJson = enthusiastProfileJson,
                    migratedStandardProfileJson = standardProfileJson
                )
            }
            return HighwayZoomTightMigrationResult(
                didMigrate = true,
                resolvedMode = HighwayFollowZoomMode.TIGHT,
                markMigratedFlag = true,
                migratedEnthusiastProfileJson = rewriteProfileSnapshotHighwayZoomToTight(enthusiastProfileJson),
                migratedStandardProfileJson = rewriteProfileSnapshotHighwayZoomToTight(standardProfileJson)
            )
        }

        /**
         * Pure-JVM helper removing parked-vehicle pin entries for any vehicle IDs in
         * [removedVehicleIds] while preserving insertion order for surviving pins.
         */
        fun pruneParkedPinsForRemovedIds(
            existingPins: Map<String, ParkedVehiclePin>,
            removedVehicleIds: Set<String>
        ): Map<String, ParkedVehiclePin> {
            if (existingPins.isEmpty() || removedVehicleIds.isEmpty()) return existingPins
            val pruned = LinkedHashMap<String, ParkedVehiclePin>(existingPins.size)
            existingPins.forEach { (vehicleId, pin) ->
                if (vehicleId !in removedVehicleIds) {
                    pruned[vehicleId] = pin
                }
            }
            return pruned
        }
    }
}
