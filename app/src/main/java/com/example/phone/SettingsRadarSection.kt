package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.AdapterType
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.V1AnalyzerModeOption
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.uniden.BsmFilterAndModeController
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Auto-Lockouts & Quiet Ride settings section.
 * Collects [RadarHudViewModel.lockoutRules] locally to keep recompositions scoped to this card.
 */
@Composable
internal fun SettingsAutoLockoutsSection(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value)
) {
    val colors = RadarTheme.colors
    val lockoutRules by viewModel.lockoutRules.collectAsStateWithLifecycle()
    val gpsLossZones by viewModel.gpsLossZones.collectAsStateWithLifecycle()
    val trafficCameras by viewModel.trafficCameras.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val v1AnalyzerMode by viewModel.v1AnalyzerMode.collectAsStateWithLifecycle()
    val quietLabel = if (settings.lowSpeedQuietMph > 0) "<${settings.lowSpeedQuietMph} mph" else "Off"
    val isConnected = unidenState is UnidenConnectionState.Connected
    val isMotionLocked = currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH && !passengerOverrideConfirmed

    CollapsibleSectionCard(
        title = "Auto-Lockouts & Quiet Ride",
        subtitle = "Low-speed mute: $quietLabel • ${lockoutRules.size} saved lockouts",
        icon = Icons.Default.GpsFixed,
        badgeText = if (settings.autoLockoutsEnabled) "Auto On" else "Off",
        badgeColor = if (settings.autoLockoutsEnabled) colors.successBg else colors.warningBg,
        badgeContentColor = if (settings.autoLockoutsEnabled) colors.onSuccess else colors.onWarning,
        testTag = "section_lockouts"
    ) {
        val profileModeText = if (settings.adapterType == AdapterType.AUTO) "Auto-Detect" else "Manual"
        val lockoutGeometryText = if (detectorCapabilities.supportsArrows) {
            "Directional Cone"
        } else {
            "Omni 360° Radius"
        }
        val configuredLabel = if (settings.adapterType == AdapterType.AUTO) {
            "Auto-Detect"
        } else {
            "${detectorCapabilities.modelName} ($profileModeText)"
        }
        val detectorStatusSummary = if (uiPolicy.mode == DriverMode.STANDARD) {
            if (isConnected) {
                "${detectorCapabilities.modelName} • Connected"
            } else {
                "No Detector • Standalone GPS"
            }
        } else {
            if (isConnected) {
                "${detectorCapabilities.modelName} ($profileModeText) • $lockoutGeometryText"
            } else {
                "Standalone GPS • Configured: $configuredLabel • $lockoutGeometryText"
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_detector_capability_summary_row"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Detector Profile",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary
            )
            Text(
                text = detectorStatusSummary,
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = if (isConnected) colors.successAccent else colors.accent,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        SettingsRadarHardwareSelectorBlock(
            selectedAdapterType = settings.adapterType,
            selectedUnidenModel = settings.unidenDetectorModel,
            activeCapabilities = detectorCapabilities,
            v1AnalyzerMode = v1AnalyzerMode,
            isMotionLocked = isMotionLocked,
            onConfirmPassenger = { viewModel.confirmPassengerOverride() },
            onSelectAdapterType = { viewModel.selectAdapterType(it) },
            onSelectUnidenModel = { model ->
                viewModel.selectUnidenDetectorModel(model = model, autoDetect = false)
            },
            onSelectV1AnalyzerMode = { viewModel.setV1AnalyzerMode(it) }
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.GpsFixed,
            title = "GPS + Frequency Auto-Lockouts",
            subtitle = "Mute repeat stationary K/X false sources (never Ka/Laser)",
            checked = settings.autoLockoutsEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(autoLockoutsEnabled = it)) },
            testTag = "toggle_auto_lockouts"
        )
        if (uiPolicy.showFullBsmManufacturerDrawerAndLockoutSliders) {
            SliderSettingRow(
                title = stringResource(R.string.auto_lockout_pass_count_title),
                value = settings.autoLockoutPassCount.coerceIn(2, 8).toFloat(),
                valueRange = 2f..8f,
                steps = 5,
                valueFormatter = { "${it.roundToInt()} passes" },
                onValueCommitted = {
                    viewModel.saveSettings(
                        settings.copy(autoLockoutPassCount = it.roundToInt().coerceIn(2, 8))
                    )
                },
                testTag = "slider_auto_lockout_pass_count"
            )
            Text(
                text = stringResource(R.string.auto_lockout_pass_count_caption),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            SliderSettingRow(
                title = "Low-Speed Quiet Ride (K/X)",
                value = settings.lowSpeedQuietMph.toFloat(),
                valueRange = 0f..45f,
                valueFormatter = { v ->
                    val mph = v.roundToInt()
                    if (mph == 0) "Off" else "< $mph mph"
                },
                onValueCommitted = {
                    viewModel.saveSettings(settings.copy(lowSpeedQuietMph = it.roundToInt()))
                },
                testTag = "slider_low_speed_quiet"
            )
        } else {
            val simplifiedLowSpeedQuietOn = DriverModeSilo.isSimplifiedLowSpeedQuietEnabled(settings)
            val activeQuietMph = if (settings.lowSpeedQuietMph > 0) {
                settings.lowSpeedQuietMph
            } else {
                DriverModeSilo.DEFAULT_STANDARD_LOW_SPEED_QUIET_MPH
            }
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            ToggleSettingRow(
                icon = Icons.Default.Speed,
                title = stringResource(R.string.settings_standard_low_speed_quiet_title),
                subtitle = stringResource(
                    R.string.settings_standard_low_speed_quiet_subtitle,
                    activeQuietMph
                ),
                checked = simplifiedLowSpeedQuietOn,
                onCheckedChange = { enabled ->
                    viewModel.saveSettings(DriverModeSilo.applySimplifiedLowSpeedQuietToggle(settings, enabled))
                },
                testTag = "toggle_simplified_low_speed_quiet"
            )
            if (simplifiedLowSpeedQuietOn) {
                SliderSettingRow(
                    title = stringResource(R.string.settings_standard_low_speed_quiet_title),
                    value = activeQuietMph.coerceIn(5, 45).toFloat(),
                    valueRange = 5f..45f,
                    valueFormatter = { v -> "< ${v.roundToInt().coerceIn(5, 45)} mph" },
                    onValueCommitted = { v ->
                        viewModel.saveSettings(
                            settings.copy(lowSpeedQuietMph = v.roundToInt().coerceIn(5, 45))
                        )
                    },
                    testTag = "slider_low_speed_quiet"
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Speed,
            title = "Quiet Below Speed Limit (K/X)",
            subtitle = "Suppress K/X at/under limit; exceeding limit overrides Low-Speed Quiet Ride",
            checked = settings.quietBelowSpeedLimit,
            onCheckedChange = { viewModel.saveSettings(settings.copy(quietBelowSpeedLimit = it)) },
            testTag = "toggle_quiet_below_speed_limit"
        )
        if (!settings.silentXBandAlerts) {
            val xThresholdReadoutRange = stringResource(
                R.string.x_band_threshold_readout_range,
                settings.clampedXBandMinAlertBars,
                (settings.clampedXBandMinAlertBars - 1).coerceAtLeast(1)
            )
            val xThresholdReadoutSingle = stringResource(
                R.string.x_band_threshold_readout_single,
                settings.clampedXBandMinAlertBars
            )
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            SliderSettingRow(
                title = stringResource(R.string.x_band_threshold_title),
                value = settings.clampedXBandMinAlertBars.toFloat(),
                valueRange = RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS.toFloat()..RadarHudSettings.MAX_X_BAND_MIN_ALERT_BARS.toFloat(),
                steps = RadarHudSettings.MAX_X_BAND_MIN_ALERT_BARS - RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS - 1,
                valueFormatter = { v ->
                    val bars = v.roundToInt().coerceIn(
                        RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS,
                        RadarHudSettings.MAX_X_BAND_MIN_ALERT_BARS
                    )
                    if (bars <= 2) {
                        "Alert ≥ $bars/8 bars (Mutes 1)"
                    } else {
                        "Alert ≥ $bars/8 bars (Mutes 1–${bars - 1})"
                    }
                },
                onValueCommitted = { v ->
                    val clamped = v.roundToInt().coerceIn(
                        RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS,
                        RadarHudSettings.MAX_X_BAND_MIN_ALERT_BARS
                    )
                    viewModel.saveSettings(settings.copy(xBandMinAlertBars = clamped))
                },
                testTag = "slider_x_band_min_alert_bars"
            )
            Text(
                text = if (settings.clampedXBandMinAlertBars <= 2) {
                    "$xThresholdReadoutSingle • ${stringResource(R.string.x_band_threshold_caption)}"
                } else {
                    "$xThresholdReadoutRange • ${stringResource(R.string.x_band_threshold_caption)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        if (uiPolicy.showFullBsmManufacturerDrawerAndLockoutSliders) {
            SettingsBsmFilterDrawer(
                settings = settings,
                currentSpeedMph = currentSpeedMph,
                onSaveSettings = { viewModel.saveSettings(it) }
            )
        } else {
            val bsmLevel = settings.bsmSuppressionThreshold.coerceIn(
                BsmFilterAndModeController.MIN_BSM_THRESHOLD,
                BsmFilterAndModeController.MAX_BSM_THRESHOLD
            )
            val bsmOemCount = settings.enabledBsmManufacturers.size
            ToggleSettingRow(
                icon = Icons.Default.Shield,
                title = stringResource(R.string.settings_standard_bsm_title),
                subtitle = stringResource(
                    R.string.settings_standard_bsm_subtitle,
                    bsmLevel,
                    bsmOemCount
                ),
                checked = settings.bsmFilterEnabled,
                onCheckedChange = { enabled ->
                    viewModel.saveSettings(settings.copy(bsmFilterEnabled = enabled))
                },
                testTag = "toggle_bsm_filter"
            )
            if (settings.bsmFilterEnabled) {
                SliderSettingRow(
                    title = stringResource(R.string.bsm_threshold_slider_title),
                    value = bsmLevel.toFloat(),
                    valueRange = BsmFilterAndModeController.MIN_BSM_THRESHOLD.toFloat()..BsmFilterAndModeController.MAX_BSM_THRESHOLD.toFloat(),
                    steps = BsmFilterAndModeController.MAX_BSM_THRESHOLD - BsmFilterAndModeController.MIN_BSM_THRESHOLD - 1,
                    valueFormatter = { v ->
                        val lvl = v.roundToInt().coerceIn(
                            BsmFilterAndModeController.MIN_BSM_THRESHOLD,
                            BsmFilterAndModeController.MAX_BSM_THRESHOLD
                        )
                        "Lvl $lvl / 8"
                    },
                    onValueCommitted = { v ->
                        val next = v.roundToInt().coerceIn(
                            BsmFilterAndModeController.MIN_BSM_THRESHOLD,
                            BsmFilterAndModeController.MAX_BSM_THRESHOLD
                        )
                        viewModel.saveSettings(settings.copy(bsmSuppressionThreshold = next))
                    },
                    testTag = "slider_bsm_threshold"
                )
            }
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
        }
        ToggleSettingRow(
            icon = Icons.Default.CameraAlt,
            title = stringResource(R.string.speed_camera_alerts_title),
            subtitle = "${stringResource(R.string.speed_camera_alerts_subtitle)} (${trafficCameras.size} cached)",
            checked = settings.speedCameraAlertsEnabled,
            onCheckedChange = { viewModel.setSpeedCameraAlertsEnabled(it) },
            testTag = "toggle_speed_camera_alerts"
        )
        ToggleSettingRow(
            icon = Icons.Default.Traffic,
            title = stringResource(R.string.red_light_camera_alerts_title),
            subtitle = stringResource(R.string.red_light_camera_alerts_subtitle),
            checked = settings.redLightCameraAlertsEnabled,
            onCheckedChange = { viewModel.setRedLightCameraAlertsEnabled(it) },
            testTag = "toggle_red_light_camera_alerts"
        )
        if (detectorCapabilities.adapterType != AdapterType.V1_GEN2) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            val effectiveCityMax = DriverModeSilo.effectiveCityMaxMph(uiPolicy.mode, settings)
            val effectiveHighwayMin = DriverModeSilo.effectiveHighwayMinMph(uiPolicy.mode, settings)
            ToggleSettingRow(
                icon = Icons.Default.Tune,
                title = stringResource(R.string.auto_r8_mode_title),
                subtitle = "City <= $effectiveCityMax mph • Hold ${effectiveCityMax + 1}–${effectiveHighwayMin - 1} mph • Highway >= $effectiveHighwayMin mph",
                checked = settings.autoR8ModeEnabled,
                onCheckedChange = { viewModel.saveSettings(settings.copy(autoR8ModeEnabled = it)) },
                testTag = "toggle_auto_r8_mode"
            )
            if (uiPolicy.showCityHighwaySpeedTriggerSliders && settings.autoR8ModeEnabled) {
                SliderSettingRow(
                    title = "City Mode Max Speed",
                    value = settings.cityMaxMph.toFloat(),
                    valueRange = 15f..50f,
                    valueFormatter = { "${it.roundToInt()} mph" },
                    onValueCommitted = { v ->
                        val cityMax = v.roundToInt()
                        val hwyMin = settings.highwayMinMph.coerceAtLeast(cityMax + 10)
                        viewModel.saveSettings(settings.copy(cityMaxMph = cityMax, highwayMinMph = hwyMin))
                    },
                    testTag = "slider_r8_city_max_speed"
                )
                SliderSettingRow(
                    title = "Highway Mode Min Speed",
                    value = settings.highwayMinMph.toFloat(),
                    valueRange = 40f..80f,
                    valueFormatter = { "${it.roundToInt()} mph" },
                    onValueCommitted = { v ->
                        val hwyMin = v.roundToInt().coerceAtLeast(settings.cityMaxMph + 10)
                        viewModel.saveSettings(settings.copy(highwayMinMph = hwyMin))
                    },
                    testTag = "slider_r8_highway_min_speed"
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        if (lockoutRules.isEmpty()) {
            Text(
                text = "No saved GPS lockouts yet.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Saved GPS Lockouts (${lockoutRules.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accent,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                TextButton(
                    onClick = { viewModel.clearAllLockoutRules() },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clear_lockouts_button")
                ) {
                    Text(
                        text = "Clear All",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            lockoutRules.take(8).forEach { rule ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val freq = rule.frequencyGhz?.let { String.format(Locale.US, "%.3f GHz", it) } ?: "Any"
                        Text(
                            text = "${rule.band.displayName} • $freq",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "${rule.roadName.ifBlank { "Saved spot" }} • ${if (rule.isAutoLearned) "Auto (${rule.passCount}x)" else "Manual"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                    }
                    Switch(
                        checked = rule.enabled,
                        onCheckedChange = { viewModel.toggleLockoutRule(rule.id) }
                    )
                    IconButton(
                        onClick = { viewModel.deleteLockoutRule(rule.id) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "Delete lockout",
                            tint = colors.textSecondary
                        )
                    }
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.GpsOff,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = "${stringResource(R.string.gps_loss_zones_title)} (${gpsLossZones.size})",
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent
            )
        }
        if (gpsLossZones.isEmpty()) {
            Text(
                text = stringResource(R.string.gps_loss_zones_empty),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        } else {
            gpsLossZones.take(8).forEach { zone ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = zone.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.4f, %.4f • %dm radius • %dx muted",
                                zone.entryLat,
                                zone.entryLng,
                                zone.radiusMeters.roundToInt(),
                                zone.hitCount
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                    }
                    Switch(
                        checked = zone.enabled,
                        onCheckedChange = { viewModel.toggleGpsLossZone(zone.id, it) }
                    )
                    IconButton(
                        onClick = { viewModel.deleteGpsLossZone(zone.id) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "Delete garage mute zone",
                            tint = colors.textSecondary
                        )
                    }
                }
            }
        }
    }
}

/**
 * Smart Protection & Power settings section.
 * Collects [RadarHudViewModel.pollingModeState] and [RadarHudViewModel.averageSpeedZone] locally.
 */
@Composable
internal fun SettingsSmartProtectionSection(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value)
) {
    val colors = RadarTheme.colors
    val pollingMode by viewModel.pollingModeState.collectAsStateWithLifecycle()
    val minDistMiles = ((settings.minTripDistanceMiles * 20f).roundToInt() / 20f).coerceIn(
        RadarHudSettings.MIN_TRIP_DISTANCE_MILES,
        RadarHudSettings.MAX_TRIP_DISTANCE_MILES
    )
    val minDurMinutes = settings.minTripDurationMinutes.coerceIn(
        RadarHudSettings.MIN_TRIP_DURATION_MINUTES,
        RadarHudSettings.MAX_TRIP_DURATION_MINUTES
    )
    val distanceThresholdText = if (settings.useMetricUnits) {
        String.format(Locale.US, "<= %.2f km", minDistMiles * 1.609344)
    } else {
        String.format(Locale.US, "<= %.2f mi", minDistMiles)
    }
    val durationThresholdText = if (minDurMinutes <= 0) "0 min" else "< $minDurMinutes min"
    val speedThresholdText = if (settings.useMetricUnits) "< 4.8 km/h" else "< 3 mph"

    CollapsibleSectionCard(
        title = "Smart Protection & Power",
        subtitle = "${pollingMode.tier.label} polling • ${pollingMode.estimatedCallsSaved} calls saved",
        icon = Icons.Default.AutoAwesome,
        badgeText = pollingMode.tier.label,
        testTag = "section_smart_protection"
    ) {
        ToggleSettingRow(
            icon = Icons.Default.Tune,
            title = stringResource(R.string.risk_score_toggle_title),
            subtitle = "Show 0–100 enforcement score card & threat-colored route segments",
            checked = settings.riskScoreEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(riskScoreEnabled = it)) },
            testTag = "toggle_risk_score"
        )
        ToggleSettingRow(
            icon = Icons.Default.Speed,
            title = stringResource(R.string.avg_speed_toggle_title),
            subtitle = "Live section average speed, remaining miles, and recommended exit cruise",
            checked = settings.averageSpeedZonesEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(averageSpeedZonesEnabled = it)) },
            testTag = "toggle_avg_speed_zones"
        )
        ToggleSettingRow(
            icon = Icons.Default.History,
            title = stringResource(R.string.adaptive_polling_title),
            subtitle = "${pollingMode.tier.label} • ${pollingMode.estimatedCallsSaved} API calls saved",
            checked = settings.adaptivePollingEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(adaptivePollingEnabled = it)) },
            testTag = "toggle_adaptive_polling"
        )

        if (uiPolicy.showMicroTripSlidersAndSimulators) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            Text(
                text = stringResource(R.string.settings_micro_trip_title),
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary,
                modifier = Modifier.testTag("settings_micro_trip_header")
            )
            Text(
                text = "Auto-saved trips $distanceThresholdText, $durationThresholdText, or $speedThresholdText avg speed are skipped. Manual Save & Reset always saves.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.testTag("settings_micro_trip_caption")
            )
            SliderSettingRow(
                title = stringResource(R.string.settings_min_trip_distance_title),
                value = minDistMiles,
                valueRange = RadarHudSettings.MIN_TRIP_DISTANCE_MILES..RadarHudSettings.MAX_TRIP_DISTANCE_MILES,
                steps = 38,
                valueFormatter = { miles ->
                    val snapped = (miles * 20f).roundToInt() / 20f
                    if (settings.useMetricUnits) {
                        String.format(Locale.US, "%.2f km", snapped * 1.609344)
                    } else {
                        String.format(Locale.US, "%.2f mi", snapped)
                    }
                },
                onValueCommitted = { raw ->
                    val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(
                        RadarHudSettings.MIN_TRIP_DISTANCE_MILES,
                        RadarHudSettings.MAX_TRIP_DISTANCE_MILES
                    )
                    viewModel.saveSettings(settings.copy(minTripDistanceMiles = snapped))
                },
                testTag = "slider_min_trip_distance"
            )
            SliderSettingRow(
                title = stringResource(R.string.settings_min_trip_duration_title),
                value = minDurMinutes.toFloat(),
                valueRange = RadarHudSettings.MIN_TRIP_DURATION_MINUTES.toFloat()..RadarHudSettings.MAX_TRIP_DURATION_MINUTES.toFloat(),
                steps = RadarHudSettings.MAX_TRIP_DURATION_MINUTES - RadarHudSettings.MIN_TRIP_DURATION_MINUTES - 1,
                valueFormatter = { v ->
                    val mins = v.roundToInt()
                    if (mins <= 0) "Off" else "$mins min"
                },
                onValueCommitted = { raw ->
                    val mins = raw.roundToInt().coerceIn(
                        RadarHudSettings.MIN_TRIP_DURATION_MINUTES,
                        RadarHudSettings.MAX_TRIP_DURATION_MINUTES
                    )
                    viewModel.saveSettings(settings.copy(minTripDurationMinutes = mins))
                },
                testTag = "slider_min_trip_duration"
            )
        }
    }
}

@Composable
private fun SettingsRadarHardwareSelectorBlock(
    selectedAdapterType: AdapterType,
    selectedUnidenModel: UnidenDetectorModel,
    activeCapabilities: com.example.state.DetectorCapabilities,
    v1AnalyzerMode: V1AnalyzerModeOption,
    isMotionLocked: Boolean,
    onConfirmPassenger: () -> Unit,
    onSelectAdapterType: (AdapterType) -> Unit,
    onSelectUnidenModel: (UnidenDetectorModel) -> Unit,
    onSelectV1AnalyzerMode: (V1AnalyzerModeOption) -> Unit
) {
    val colors = RadarTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_radar_hardware_selector_block"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (isMotionLocked) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onConfirmPassenger)
                    .testTag("settings_radar_hardware_passenger_unlock")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = colors.warningAccent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Locked > 5 mph",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.warningAccent
                        )
                    }
                    Text(
                        text = stringResource(R.string.garage_passenger_confirm_button),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.accent
                    )
                }
            }
        }

        // Top row: 3 family pills (Auto-Detect, Uniden, V1 Gen2)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_hardware_family_row"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SettingsHardwareSelectorPill(
                label = "Auto-Detect",
                selected = selectedAdapterType == AdapterType.AUTO,
                onClick = {
                    if (isMotionLocked) onConfirmPassenger() else onSelectAdapterType(AdapterType.AUTO)
                },
                testTag = "settings_hardware_family_auto",
                modifier = Modifier.weight(1f)
            )
            SettingsHardwareSelectorPill(
                label = "Uniden",
                selected = selectedAdapterType == AdapterType.UNIDEN,
                onClick = {
                    if (isMotionLocked) onConfirmPassenger() else onSelectAdapterType(AdapterType.UNIDEN)
                },
                testTag = "settings_hardware_family_uniden",
                modifier = Modifier.weight(1f)
            )
            SettingsHardwareSelectorPill(
                label = "V1 Gen2",
                selected = selectedAdapterType == AdapterType.V1_GEN2,
                onClick = {
                    if (isMotionLocked) onConfirmPassenger() else onSelectAdapterType(AdapterType.V1_GEN2)
                },
                testTag = "settings_hardware_family_v1_gen2",
                modifier = Modifier.weight(1f)
            )
        }

        // Conditional R4 / R8 / R9 sub-row shown underneath only when Uniden is selected
        if (selectedAdapterType == AdapterType.UNIDEN) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_uniden_model_sub_row"),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SettingsHardwareSelectorPill(
                    label = "R4",
                    selected = selectedUnidenModel == UnidenDetectorModel.R4,
                    onClick = {
                        if (isMotionLocked) onConfirmPassenger() else onSelectUnidenModel(UnidenDetectorModel.R4)
                    },
                    testTag = "settings_uniden_model_r4",
                    modifier = Modifier.weight(1f)
                )
                SettingsHardwareSelectorPill(
                    label = "R8",
                    selected = selectedUnidenModel == UnidenDetectorModel.R8,
                    onClick = {
                        if (isMotionLocked) onConfirmPassenger() else onSelectUnidenModel(UnidenDetectorModel.R8)
                    },
                    testTag = "settings_uniden_model_r8",
                    modifier = Modifier.weight(1f)
                )
                SettingsHardwareSelectorPill(
                    label = "R9",
                    selected = selectedUnidenModel == UnidenDetectorModel.R9,
                    onClick = {
                        if (isMotionLocked) onConfirmPassenger() else onSelectUnidenModel(UnidenDetectorModel.R9)
                    },
                    testTag = "settings_uniden_model_r9",
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Compact V1 Analyzer Mode selector shown strictly when active capabilities belong to V1
        if (activeCapabilities.adapterType == AdapterType.V1_GEN2) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "V1 Analyzer Mode",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary
                )
                Text(
                    text = v1AnalyzerMode.label,
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_v1_analyzer_mode_row"),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                V1AnalyzerModeOption.entries.forEach { mode ->
                    SettingsHardwareSelectorPill(
                        label = mode.label,
                        selected = v1AnalyzerMode == mode,
                        onClick = {
                            if (isMotionLocked) onConfirmPassenger() else onSelectV1AnalyzerMode(mode)
                        },
                        testTag = "settings_v1_mode_chip_${mode.name.lowercase()}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsHardwareSelectorPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) colors.accentContainer else colors.cardElevated,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) colors.accent else colors.outline
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.onAccentContainer else colors.textSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Passenger-gated (`> 5 mph`) Speed & Red-Light Camera Database card showing
 * `importedCameraCount`, `lastCameraImportSourceName`, `lastCameraImportAtMs`, and
 * `lastOverpassCameraRefreshAtMs`, with **Import Database (.geojson / .csv)** via
 * `ActivityResultContracts.OpenDocument`, **Refresh OSM Cameras**, and 1.5s hold-to-clear
 * **Clear Imported DB** wired to [RadarHudViewModel] / `TrafficCameraEngine`.
 */
@Composable
internal fun SettingsTrafficCameraDatabaseCard(
    viewModel: RadarHudViewModel,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val colors = RadarTheme.colors
    val dbStatus by viewModel.trafficCameraDbStatus.collectAsStateWithLifecycle()
    val trafficCameras by viewModel.trafficCameras.collectAsStateWithLifecycle()
    val isImporting by viewModel.isImportingCameras.collectAsStateWithLifecycle()
    val lastImportResult by viewModel.lastCameraImportResult.collectAsStateWithLifecycle()

    val openCameraDbLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importTrafficCameraFile(uri)
        }
    }

    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    val importedCount = dbStatus.importedCameraCount
    val sourceLabel = dbStatus.lastCameraImportSourceName.ifBlank { "None imported" }
    val importedAtText = remember(dbStatus.lastCameraImportAtMs) {
        if (dbStatus.lastCameraImportAtMs <= 0L) {
            "Never"
        } else {
            java.text.SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US)
                .format(java.util.Date(dbStatus.lastCameraImportAtMs))
        }
    }
    val overpassRefreshText = remember(dbStatus.lastOverpassCameraRefreshAtMs) {
        if (dbStatus.lastOverpassCameraRefreshAtMs <= 0L) {
            "Not yet synced"
        } else {
            java.text.SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US)
                .format(java.util.Date(dbStatus.lastOverpassCameraRefreshAtMs))
        }
    }

    CollapsibleSectionCard(
        title = "Speed & Red-Light Camera Database",
        subtitle = "${trafficCameras.size} active cameras • $importedCount imported ($sourceLabel)",
        icon = Icons.Default.CameraAlt,
        badgeText = "${trafficCameras.size} Cameras",
        badgeColor = if (trafficCameras.isNotEmpty()) colors.accentContainer else colors.cardElevated,
        badgeContentColor = if (trafficCameras.isNotEmpty()) colors.onAccentContainer else colors.textSecondary,
        initiallyExpanded = false,
        testTag = "section_traffic_camera_db"
    ) {
        if (isMotionLocked) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("camera_db_motion_lock_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Motion locked",
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Locked above 5 mph — tap any button to confirm passenger access.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("camera_db_status_summary_box")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Imported Local Cameras",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary
                    )
                    Text(
                        text = "$importedCount ($sourceLabel)",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        modifier = Modifier.testTag("camera_db_imported_count_value")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Last Local Import",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary
                    )
                    Text(
                        text = importedAtText,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        modifier = Modifier.testTag("camera_db_last_import_time")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Last OSM Overpass Refresh",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary
                    )
                    Text(
                        text = overpassRefreshText,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        modifier = Modifier.testTag("camera_db_last_overpass_refresh_time")
                    )
                }
            }
        }

        if (lastImportResult != null) {
            val res = lastImportResult!!
            Text(
                text = res.message.ifBlank {
                    if (res.success) "Imported ${res.importedCount} camera(s)." else "Camera import failed."
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (res.success) colors.successAccent else colors.dangerAccent,
                modifier = Modifier.testTag("camera_db_import_feedback")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = {
                    guardPassengerEdit {
                        openCameraDbLauncher.launch(
                            arrayOf(
                                "application/geo+json",
                                "application/json",
                                "text/csv",
                                "text/comma-separated-values",
                                "text/plain",
                                "*/*"
                            )
                        )
                    }
                },
                enabled = !isImporting,
                colors = settingsThemePrimaryButtonColors(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1.25f)
                    .heightIn(min = 48.dp)
                    .testTag("camera_db_import_button")
            ) {
                Text(
                    text = if (isImporting) "Importing…" else "Import Database (.geojson / .csv)",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            androidx.compose.material3.OutlinedButton(
                onClick = {
                    guardPassengerEdit { viewModel.refreshRegionalCamerasNow() }
                },
                border = BorderStroke(1.dp, colors.outline),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("camera_db_refresh_osm_button")
            ) {
                Text(
                    text = "Refresh OSM Cameras",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (importedCount > 0) {
            HoldToResetSurface(
                enabled = !isImporting,
                onHoldComplete = {
                    guardPassengerEdit { viewModel.clearImportedTrafficCameras() }
                },
                shape = RoundedCornerShape(10.dp),
                containerColor = colors.cardElevated,
                borderColor = colors.dangerAccent.copy(alpha = 0.6f),
                testTag = "camera_db_clear_imported_button",
                modifier = Modifier.fillMaxWidth()
            ) { isHolding ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = null,
                        tint = if (isHolding) colors.dangerAccent else colors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isHolding) "Hold 1.5s to Clear Imported DB…" else "Hold 1.5s to Clear Imported DB ($importedCount)",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isHolding) colors.dangerAccent else colors.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}


