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
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val AUDIO_DUCKING = booleanPreferencesKey("audio_ducking")
        val PREFERRED_R8_ADDRESS = stringPreferencesKey("preferred_r8_address")
        val MAP_STYLE_MODE = stringPreferencesKey("map_style_mode")
        val MAP_VIEW_THEME = stringPreferencesKey("map_view_theme")
        val MAP_HEADING_UP = booleanPreferencesKey("map_heading_up")
        val AUTO_AI_R8_THREAT_SUMMARY = booleanPreferencesKey("auto_ai_r8_threat_summary")
        val AUTO_LOCKOUTS_ENABLED = booleanPreferencesKey("auto_lockouts_enabled")
        val AUTO_LOCKOUT_PASS_COUNT = intPreferencesKey("auto_lockout_pass_count")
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
        val BSM_SUPPRESSION_THRESHOLD = intPreferencesKey("bsm_suppression_threshold")
        val ENABLED_BSM_MANUFACTURERS = stringPreferencesKey("enabled_bsm_manufacturers")
        val AUTO_R8_MODE_ENABLED = booleanPreferencesKey("auto_r8_mode_enabled")
        val CITY_MAX_MPH = intPreferencesKey("city_max_mph")
        val HIGHWAY_MIN_MPH = intPreferencesKey("highway_min_mph")
        val ADAPTIVE_POLLING_ENABLED = booleanPreferencesKey("adaptive_polling_enabled")
        val RISK_SCORE_ENABLED = booleanPreferencesKey("risk_score_enabled")
        val AVERAGE_SPEED_ZONES_ENABLED = booleanPreferencesKey("average_speed_zones_enabled")
        val SPEED_AUTO_ZOOM_ENABLED = booleanPreferencesKey("speed_auto_zoom_enabled")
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
        val VEHICLE_PROFILES_JSON = stringPreferencesKey("vehicle_profiles_json")
        val FORGOTTEN_VEHICLE_PRESET_IDS = stringPreferencesKey("forgotten_vehicle_preset_ids")
        val USE_METRIC_UNITS = booleanPreferencesKey("use_metric_units")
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
    }

    private fun decodeForgottenPresetIds(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun encodeForgottenPresetIds(ids: Set<String>): String =
        ids.filter { it.isNotBlank() }.sorted().joinToString(",")

    val vehicleProfilesFlow: Flow<Map<String, VehicleProfile>> = context.radarSettingsDataStore.data.map { prefs ->
        val legacyModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL])
        val legacyColor = VehiclePaintColor.fromStorageName(prefs[Keys.VEHICLE_PAINT_COLOR])
        val legacyStripe = VehicleStripeStyle.normalizeForModel(
            model = legacyModel,
            stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
        )
        val decoded = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON])
        val forgotten = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
        val ensured = VehicleProfileClassifier.ensureBaseProfiles(
            stored = decoded,
            legacyModel = legacyModel,
            legacyColor = legacyColor,
            legacyStripe = legacyStripe,
            forgottenPresetIds = forgotten,
            activeProfileId = RadarAppState.activeVehicleProfile.value.id
        )
        RadarAppState.updateVehicleProfiles(ensured, forgotten)
        ensured
    }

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
            bsmSuppressionThreshold = (prefs[Keys.BSM_SUPPRESSION_THRESHOLD] ?: 3).coerceIn(1, 8),
            enabledBsmManufacturers = enabledBsmMfrs,
            autoR8ModeEnabled = prefs[Keys.AUTO_R8_MODE_ENABLED] ?: false,
            cityMaxMph = cityMax,
            highwayMinMph = highwayMin,
            adaptivePollingEnabled = prefs[Keys.ADAPTIVE_POLLING_ENABLED] ?: true,
            riskScoreEnabled = prefs[Keys.RISK_SCORE_ENABLED] ?: true,
            averageSpeedZonesEnabled = prefs[Keys.AVERAGE_SPEED_ZONES_ENABLED] ?: true,
            speedAutoZoomEnabled = prefs[Keys.SPEED_AUTO_ZOOM_ENABLED] ?: true,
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
            muteAllAlertsUnderSpeedLimit = prefs[Keys.MUTE_ALL_ALERTS_UNDER_SPEED_LIMIT] ?: false,
            machEHeadlightMode = MachEHeadlightMode.entries.firstOrNull {
                it.name == prefs[Keys.MACH_E_HEADLIGHT_MODE]
            } ?: MachEHeadlightMode.SUNRISE_SUNSET,
            headlightSolarOffsetMinutes = (prefs[Keys.HEADLIGHT_SOLAR_OFFSET_MIN] ?: 60).coerceIn(0, 100),
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            lastValidGpsLat = prefs[Keys.LAST_VALID_GPS_LAT],
            lastValidGpsLng = prefs[Keys.LAST_VALID_GPS_LNG],
            vehicleAvatarModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL]),
            vehiclePaintColor = VehiclePaintColor.fromStorageName(prefs[Keys.VEHICLE_PAINT_COLOR]),
            vehicleStripeStyle = VehicleStripeStyle.normalizeForModel(
                model = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL]),
                stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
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
            minTripDistanceMiles = (prefs[Keys.MIN_TRIP_DISTANCE_MILES]
                ?: RadarHudSettings.DEFAULT_MIN_TRIP_DISTANCE_MILES)
                .coerceIn(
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
            highwayPreGateLookaheadMiles = if (DriverMode.fromStorageName(prefs[Keys.ACTIVE_DRIVER_MODE]) == DriverMode.STANDARD) {
                DriverModeSilo.STANDARD_LOCKED_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES
            } else {
                RadarHudSettings.snapHighwayPreGateLookaheadMiles(
                    prefs[Keys.ENTHUSIAST_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES]
                        ?: RadarHudSettings.DEFAULT_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES
                )
            },
            cityPreGateLookaheadMiles = if (DriverMode.fromStorageName(prefs[Keys.ACTIVE_DRIVER_MODE]) == DriverMode.STANDARD) {
                DriverModeSilo.STANDARD_LOCKED_CITY_PRE_GATE_LOOKAHEAD_MILES
            } else {
                RadarHudSettings.snapCityPreGateLookaheadMiles(
                    prefs[Keys.ENTHUSIAST_CITY_PRE_GATE_LOOKAHEAD_MILES]
                        ?: RadarHudSettings.DEFAULT_CITY_PRE_GATE_LOOKAHEAD_MILES
                )
            },
            highwayCompoundTurnGapMiles = if (DriverMode.fromStorageName(prefs[Keys.ACTIVE_DRIVER_MODE]) == DriverMode.STANDARD) {
                DriverModeSilo.STANDARD_LOCKED_HIGHWAY_COMPOUND_TURN_GAP_MILES
            } else {
                RadarHudSettings.snapHighwayCompoundTurnGapMiles(
                    prefs[Keys.ENTHUSIAST_HIGHWAY_COMPOUND_TURN_GAP_MILES]
                        ?: RadarHudSettings.DEFAULT_HIGHWAY_COMPOUND_TURN_GAP_MILES
                )
            },
            cityCompoundTurnGapMiles = if (DriverMode.fromStorageName(prefs[Keys.ACTIVE_DRIVER_MODE]) == DriverMode.STANDARD) {
                DriverModeSilo.STANDARD_LOCKED_CITY_COMPOUND_TURN_GAP_MILES
            } else {
                RadarHudSettings.snapCityCompoundTurnGapMiles(
                    prefs[Keys.ENTHUSIAST_CITY_COMPOUND_TURN_GAP_MILES]
                        ?: RadarHudSettings.DEFAULT_CITY_COMPOUND_TURN_GAP_MILES
                )
            },
            adapterType = AdapterType.fromStorageName(prefs[Keys.ADAPTER_TYPE]),
            lastPairedBleUuid = prefs[Keys.LAST_PAIRED_BLE_UUID] ?: "",
            unidenDetectorModel = UnidenDetectorModel.fromStorageName(prefs[Keys.UNIDEN_DETECTOR_MODEL])
        )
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
        val rawEnthusiastJson = prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON]
        val rawStandardJson = prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON]

        val enthusiastFallback = if (activeMode == DriverMode.ENTHUSIAST) {
            liveSettings
        } else {
            readIsolatedEnthusiastTurnTolerances(
                prefs = prefs,
                base = DriverModeSilo.mergeProfileOntoGlobalState(RadarHudSettings(), liveSettings)
            )
        }
        val standardFallback = if (activeMode == DriverMode.STANDARD && rawStandardJson != null) {
            liveSettings
        } else {
            DriverModeSilo.createDefaultStandardProfile(base = liveSettings)
        }

        val enthusiastDecoded = readIsolatedEnthusiastTurnTolerances(
            prefs = prefs,
            base = DriverModeSilo.mergeProfileOntoGlobalState(
                profileSnapshot = DriverModeSilo.decodeProfileSnapshot(rawEnthusiastJson, enthusiastFallback),
                currentGlobal = liveSettings
            )
        )
        val standardDecoded = DriverModeSilo.mergeProfileOntoGlobalState(
            profileSnapshot = DriverModeSilo.decodeProfileSnapshot(rawStandardJson, standardFallback),
            currentGlobal = liveSettings
        ).copy(
            highwayPreGateLookaheadMiles = DriverModeSilo.STANDARD_LOCKED_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
            cityPreGateLookaheadMiles = DriverModeSilo.STANDARD_LOCKED_CITY_PRE_GATE_LOOKAHEAD_MILES,
            highwayCompoundTurnGapMiles = DriverModeSilo.STANDARD_LOCKED_HIGHWAY_COMPOUND_TURN_GAP_MILES,
            cityCompoundTurnGapMiles = DriverModeSilo.STANDARD_LOCKED_CITY_COMPOUND_TURN_GAP_MILES
        )

        return when (activeMode) {
            DriverMode.ENTHUSIAST -> DriverModeProfilesState(
                activeMode = DriverMode.ENTHUSIAST,
                enthusiastProfile = liveSettings,
                standardProfile = standardDecoded
            )
            DriverMode.STANDARD -> DriverModeProfilesState(
                activeMode = DriverMode.STANDARD,
                enthusiastProfile = enthusiastDecoded,
                standardProfile = liveSettings
            )
        }
    }

    private fun parseAiModelOverridesFromPreferences(prefs: Preferences): AiModelOverrides {
        return AiModelOverrides(
            aiCopilotModelId = AiModelOverrides.normalizeModelId(
                prefs[Keys.AI_COPILOT_MODEL_ID],
                AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID
            ),
            aiTaggingModelId = AiModelOverrides.normalizeModelId(
                prefs[Keys.AI_TAGGING_MODEL_ID],
                AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID
            )
        )
    }

    val aiModelOverridesFlow: Flow<AiModelOverrides> = context.radarSettingsDataStore.data.map { prefs ->
        parseAiModelOverridesFromPreferences(prefs)
    }

    val aiCopilotModelIdFlow: Flow<String> = aiModelOverridesFlow.map { it.normalizedCopilotModelId }

    val aiTaggingModelIdFlow: Flow<String> = aiModelOverridesFlow.map { it.normalizedTaggingModelId }

    val driverModeStateFlow: Flow<DriverModeProfilesState> = context.radarSettingsDataStore.data.map { prefs ->
        val liveSettings = parseSettingsFromPreferences(prefs)
        val state = parseDriverModeProfilesFromPreferences(prefs, liveSettings)
        RadarAppState.updateDriverModeState(state)
        state
    }

    val settingsFlow: Flow<RadarHudSettings> = context.radarSettingsDataStore.data.map { prefs ->
        val liveSettings = parseSettingsFromPreferences(prefs)
        val modeState = parseDriverModeProfilesFromPreferences(prefs, liveSettings)
        RadarAppState.updateDriverModeState(modeState)
        if (!RadarAppState.isAiModelOverridesHydrated()) {
            RadarAppState.updateAiModelOverrides(parseAiModelOverridesFromPreferences(prefs))
        }
        liveSettings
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
        prefs[Keys.COCKPIT_UPCOMING_STEPS_COUNT] = settings.cockpitUpcomingStepsCount.coerceIn(
            RadarHudSettings.MIN_COCKPIT_UPCOMING_STEPS_COUNT,
            RadarHudSettings.MAX_COCKPIT_UPCOMING_STEPS_COUNT
        )
        prefs[Keys.ADAPTER_TYPE] = settings.adapterType.storageKey
        prefs[Keys.LAST_PAIRED_BLE_UUID] = settings.lastPairedBleUuid
        prefs[Keys.UNIDEN_DETECTOR_MODEL] = settings.unidenDetectorModel.name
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
        var normalizedSettings = settings.copy(
            vehicleStripeStyle = VehicleStripeStyle.normalizeForModel(
                model = settings.vehicleAvatarModel,
                stripe = settings.vehicleStripeStyle
            ),
            highwayPreGateLookaheadMiles = settings.clampedHighwayPreGateLookaheadMiles,
            cityPreGateLookaheadMiles = settings.clampedCityPreGateLookaheadMiles,
            highwayCompoundTurnGapMiles = settings.clampedHighwayCompoundTurnGapMiles,
            cityCompoundTurnGapMiles = settings.clampedCityCompoundTurnGapMiles
        )
        var updatedModeState: DriverModeProfilesState? = null
        context.radarSettingsDataStore.edit { prefs ->
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val activeMode = currentModeState.activeMode
            if (activeMode == DriverMode.STANDARD) {
                normalizedSettings = normalizedSettings.copy(
                    highwayPreGateLookaheadMiles = DriverModeSilo.STANDARD_LOCKED_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
                    cityPreGateLookaheadMiles = DriverModeSilo.STANDARD_LOCKED_CITY_PRE_GATE_LOOKAHEAD_MILES,
                    highwayCompoundTurnGapMiles = DriverModeSilo.STANDARD_LOCKED_HIGHWAY_COMPOUND_TURN_GAP_MILES,
                    cityCompoundTurnGapMiles = DriverModeSilo.STANDARD_LOCKED_CITY_COMPOUND_TURN_GAP_MILES
                )
            }
            writeSettingsToPreferences(prefs, normalizedSettings)
            prefs[Keys.ACTIVE_DRIVER_MODE] = activeMode.name
            val nextModeState = DriverModeSilo.recordSettingsEdit(
                currentState = currentModeState,
                updatedSettings = normalizedSettings
            )
            writeEnthusiastTurnTolerancesToPreferences(prefs, nextModeState.enthusiastProfile)
            prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] =
                DriverModeSilo.encodeProfileSnapshot(nextModeState.enthusiastProfile)
            prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] =
                DriverModeSilo.encodeProfileSnapshot(nextModeState.standardProfile)
            updatedModeState = nextModeState
        }
        updatedModeState?.let { RadarAppState.updateDriverModeState(it) }
        RadarAppState.updateSettings(normalizedSettings)
    }

    suspend fun getDriverModeState(): DriverModeProfilesState {
        return driverModeStateFlow.first()
    }

    /**
     * Atomically switches between [DriverMode.ENTHUSIAST] and [DriverMode.STANDARD],
     * snapshotting the outgoing mode's settings and restoring the incoming mode's profile
     * without wiping hidden Enthusiast settings.
     */
    suspend fun switchDriverMode(targetMode: DriverMode): RadarHudSettings {
        var appliedSettings = RadarAppState.settings.value
        var appliedModeState = RadarAppState.driverModeProfiles.value
        context.radarSettingsDataStore.edit { prefs ->
            val currentLive = parseSettingsFromPreferences(prefs)
            val currentModeState = parseDriverModeProfilesFromPreferences(prefs, currentLive)
            val (nextModeState, targetSettings) = DriverModeSilo.applyModeSwitch(
                currentState = currentModeState,
                currentLiveSettings = currentLive,
                targetMode = targetMode
            )
            val normalizedTarget = targetSettings.copy(
                vehicleStripeStyle = VehicleStripeStyle.normalizeForModel(
                    model = targetSettings.vehicleAvatarModel,
                    stripe = targetSettings.vehicleStripeStyle
                )
            )
            writeSettingsToPreferences(prefs, normalizedTarget)
            writeEnthusiastTurnTolerancesToPreferences(prefs, nextModeState.enthusiastProfile)
            prefs[Keys.ACTIVE_DRIVER_MODE] = targetMode.name
            prefs[Keys.ENTHUSIAST_PROFILE_SNAPSHOT_JSON] =
                DriverModeSilo.encodeProfileSnapshot(nextModeState.enthusiastProfile)
            prefs[Keys.STANDARD_PROFILE_SNAPSHOT_JSON] =
                DriverModeSilo.encodeProfileSnapshot(nextModeState.standardProfile)
            appliedSettings = normalizedTarget
            appliedModeState = nextModeState
        }
        RadarAppState.updateDriverModeState(appliedModeState)
        RadarAppState.updateSettings(appliedSettings)
        return appliedSettings
    }

    suspend fun getVehicleProfiles(): Map<String, VehicleProfile> {
        return vehicleProfilesFlow.first()
    }

    suspend fun saveVehicleProfile(profile: VehicleProfile): Map<String, VehicleProfile> {
        val normalized = profile.copy(
            stripeStyle = VehicleStripeStyle.normalizeForModel(profile.avatarModel, profile.stripeStyle),
            mapIconScale = profile.effectiveMapIconScale(),
            hazardIconScale = profile.effectiveHazardIconScale()
        )
        var updatedMap: Map<String, VehicleProfile> = emptyMap()
        var forgottenIds: Set<String> = emptySet()
        context.radarSettingsDataStore.edit { prefs ->
            val legacyModel = VehicleAvatarModel.fromStorageName(prefs[Keys.VEHICLE_AVATAR_MODEL])
            val legacyColor = VehiclePaintColor.fromStorageName(prefs[Keys.VEHICLE_PAINT_COLOR])
            val legacyStripe = VehicleStripeStyle.normalizeForModel(
                model = legacyModel,
                stripe = VehicleStripeStyle.fromStorageName(prefs[Keys.VEHICLE_STRIPE_STYLE])
            )
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS]) - normalized.id
            val existing = VehicleProfileClassifier.ensureBaseProfiles(
                stored = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON]),
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id
            )
            val mutable = LinkedHashMap(existing)
            mutable[normalized.id] = normalized
            updatedMap = VehicleProfileClassifier.ensureBaseProfiles(
                stored = mutable,
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id
            )
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(updatedMap)
            prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS] = encodeForgottenPresetIds(forgottenIds)
            if (RadarAppState.activeVehicleProfile.value.id == normalized.id) {
                prefs[Keys.VEHICLE_AVATAR_MODEL] = normalized.avatarModel.name
                prefs[Keys.VEHICLE_PAINT_COLOR] = normalized.paintColor.name
                prefs[Keys.VEHICLE_STRIPE_STYLE] = normalized.effectiveStripeStyle.name
            }
        }
        RadarAppState.updateVehicleProfiles(updatedMap, forgottenIds)
        if (RadarAppState.activeVehicleProfile.value.id == normalized.id) {
            RadarAppState.applyActiveVehicleProfile(updatedMap[normalized.id] ?: normalized)
        }
        return updatedMap
    }

    suspend fun replaceVehicleProfiles(profiles: Map<String, VehicleProfile>): Map<String, VehicleProfile> {
        var updatedMap: Map<String, VehicleProfile> = emptyMap()
        var forgottenIds: Set<String> = emptySet()
        context.radarSettingsDataStore.edit { prefs ->
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            updatedMap = VehicleProfileClassifier.ensureBaseProfiles(
                stored = profiles,
                forgottenPresetIds = forgottenIds,
                activeProfileId = RadarAppState.activeVehicleProfile.value.id
            )
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(updatedMap)
        }
        RadarAppState.updateVehicleProfiles(updatedMap, forgottenIds)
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
        context.radarSettingsDataStore.edit { prefs ->
            forgottenIds = decodeForgottenPresetIds(prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS])
            val decoded = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON])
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
                activeProfileId = activeProfileId
            )
            if (pruned.size != decoded.size) {
                prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(updatedMap)
            }
        }
        RadarAppState.updateVehicleProfiles(updatedMap, forgottenIds)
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
            val existing = VehicleProfileClassifier.ensureBaseProfiles(
                stored = VehicleProfileJsonCodec.decode(prefs[Keys.VEHICLE_PROFILES_JSON]),
                forgottenPresetIds = currentForgotten,
                activeProfileId = activeProfileId
            )
            val mutable = LinkedHashMap(existing)
            mutable.remove(profileId)
            updatedMap = VehicleProfileClassifier.ensureBaseProfiles(
                stored = mutable,
                forgottenPresetIds = forgottenIds,
                activeProfileId = activeProfileId
            )
            prefs[Keys.VEHICLE_PROFILES_JSON] = VehicleProfileJsonCodec.encode(updatedMap)
            prefs[Keys.FORGOTTEN_VEHICLE_PRESET_IDS] = encodeForgottenPresetIds(forgottenIds)
        }
        RadarAppState.updateVehicleProfiles(updatedMap, forgottenIds)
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
        val current = RadarAppState.settings.value
        if (current.lastValidGpsLat != lat || current.lastValidGpsLng != lng) {
            RadarAppState.updateSettings(current.copy(lastValidGpsLat = lat, lastValidGpsLng = lng))
        }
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

    suspend fun saveAiCopilotModelId(modelId: String): String {
        val normalized = AiModelOverrides.normalizeModelId(
            modelId,
            AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID
        )
        var updated = RadarAppState.aiModelOverrides.value.copy(aiCopilotModelId = normalized).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.AI_COPILOT_MODEL_ID] = normalized
            updated = parseAiModelOverridesFromPreferences(prefs)
        }
        RadarAppState.updateAiModelOverrides(updated)
        return normalized
    }

    suspend fun saveAiTaggingModelId(modelId: String): String {
        val normalized = AiModelOverrides.normalizeModelId(
            modelId,
            AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID
        )
        var updated = RadarAppState.aiModelOverrides.value.copy(aiTaggingModelId = normalized).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.AI_TAGGING_MODEL_ID] = normalized
            updated = parseAiModelOverridesFromPreferences(prefs)
        }
        RadarAppState.updateAiModelOverrides(updated)
        return normalized
    }

    suspend fun saveAiModelOverrides(
        aiCopilotModelId: String,
        aiTaggingModelId: String
    ): AiModelOverrides {
        val normalized = AiModelOverrides(
            aiCopilotModelId = aiCopilotModelId,
            aiTaggingModelId = aiTaggingModelId
        ).normalized()
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.AI_COPILOT_MODEL_ID] = normalized.aiCopilotModelId
            prefs[Keys.AI_TAGGING_MODEL_ID] = normalized.aiTaggingModelId
        }
        RadarAppState.updateAiModelOverrides(normalized)
        return normalized
    }

    suspend fun resetAiModelOverridesToDefaults(): AiModelOverrides {
        val defaults = AiModelOverrides()
        context.radarSettingsDataStore.edit { prefs ->
            prefs[Keys.AI_COPILOT_MODEL_ID] = defaults.aiCopilotModelId
            prefs[Keys.AI_TAGGING_MODEL_ID] = defaults.aiTaggingModelId
        }
        RadarAppState.updateAiModelOverrides(defaults)
        return defaults
    }

    private companion object {
        const val EMPTY_SET_SENTINEL = "__NONE__"
    }
}
