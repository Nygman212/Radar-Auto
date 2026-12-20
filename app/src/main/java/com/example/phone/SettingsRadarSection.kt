package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.VoiceAlertPolicy
import com.example.state.AdapterType
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.GeoLockoutRule
import com.example.state.GpsLossZone
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.ui.theme.RadarTheme
import com.example.uniden.BsmFilterAndModeController
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Smart Protection & Adaptive Polling controls mounted at the top of the
 * **Radar & Quiet Ride** accordion.
 */
@Composable
internal fun SettingsSmartProtectionContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings
) {
    val colors = RadarTheme.colors
    val pollingMode by viewModel.pollingModeState.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_smart_protection"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Smart Protection & Power",
            style = MaterialTheme.typography.labelLarge,
            color = colors.accent
        )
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
    }
}

/**
 * Radar & Quiet Ride controls mounted inside Accordion 2 (**Radar & Quiet Ride**).
 *
 * Radar hardware family/model/V1 analyzer selectors are intentionally omitted here so
 * the **Devices** tab remains their sole home.
 */
@Composable
internal fun SettingsRadarQuietRideContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value)
) {
    val colors = RadarTheme.colors
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val speedLimitMph by viewModel.speedLimitMph.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_radar_quiet_ride"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Smart Protection at the top of Radar & Quiet Ride
        SettingsSmartProtectionContent(
            viewModel = viewModel,
            settings = settings
        )

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // 2. Compact Quiet Ride & Speed-Limit Suppression Group
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("section_quiet_ride_group")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Quiet Ride & Speed-Limit Suppression",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.accent
                )
                Text(
                    text = "Priority: Speed-Limit override wins over Low-Speed Quiet Ride.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.testTag("quiet_ride_priority_note")
                )

                ToggleSettingRow(
                    icon = Icons.Default.Speed,
                    title = stringResource(R.string.voice_speed_threshold_title),
                    subtitle = VoiceAlertPolicy.formatSpeedSuppressionReason(
                        speedLimitMph = speedLimitMph,
                        marginPercent = settings.speedThresholdMarginPercent
                    ),
                    checked = settings.speedThresholdSuppressionEnabled,
                    onCheckedChange = {
                        viewModel.saveSettings(settings.copy(speedThresholdSuppressionEnabled = it))
                    },
                    testTag = "toggle_speed_threshold_suppression"
                )
                if (settings.speedThresholdSuppressionEnabled && uiPolicy.showGranularAudioSlidersAndPreviews) {
                    SliderSettingRow(
                        title = stringResource(R.string.voice_speed_margin_title),
                        value = settings.speedThresholdMarginPercent.toFloat(),
                        valueRange = VoiceAlertPolicy.MIN_MARGIN_PERCENT.toFloat()..VoiceAlertPolicy.MAX_MARGIN_PERCENT.toFloat(),
                        steps = (VoiceAlertPolicy.MAX_MARGIN_PERCENT - VoiceAlertPolicy.MIN_MARGIN_PERCENT) - 1,
                        valueFormatter = { v ->
                            val pct = v.roundToInt()
                            val sign = if (pct >= 0) "+$pct%" else "$pct%"
                            val effective = VoiceAlertPolicy.effectiveVoiceThresholdMph(speedLimitMph, pct).roundToInt()
                            "$sign (<= $effective mph)"
                        },
                        onValueCommitted = { v ->
                            viewModel.saveSettings(
                                settings.copy(
                                    speedThresholdMarginPercent = v.roundToInt().coerceIn(
                                        VoiceAlertPolicy.MIN_MARGIN_PERCENT,
                                        VoiceAlertPolicy.MAX_MARGIN_PERCENT
                                    )
                                )
                            )
                        },
                        testTag = "slider_voice_speed_margin"
                    )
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

                HorizontalDivider(thickness = 1.dp, color = colors.divider)

                if (uiPolicy.showFullBsmManufacturerDrawerAndLockoutSliders) {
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
            }
        }

        // 3. City / Highway Hysteresis (Enthusiast sliders; hidden for V1 Gen2)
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

        // 4. BSM Filter Drawer (Enthusiast) / Standard BSM Toggle + Slider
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
        }

        // 5. X-Band Alert Controls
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

        // 6. Auto-Lockouts & Saved Lockout Rules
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
                color = colors.textSecondary,
                modifier = Modifier.fillMaxWidth()
            )

            val snappedRadiusMeters = (((settings.defaultLockoutRadiusMeters / 25f).roundToInt()) * 25)
                .coerceIn(100, 300)
            SliderSettingRow(
                title = stringResource(R.string.default_lockout_radius_title),
                value = snappedRadiusMeters.toFloat(),
                valueRange = 100f..300f,
                steps = 7,
                valueFormatter = { raw ->
                    val meters = (((raw / 25f).roundToInt()) * 25).coerceIn(100, 300)
                    if (settings.useMetricUnits) {
                        "$meters m"
                    } else {
                        val feet = (meters * 3.28084).roundToInt()
                        "~$feet ft"
                    }
                },
                onValueCommitted = { raw ->
                    val meters = (((raw / 25f).roundToInt()) * 25).coerceIn(100, 300)
                    viewModel.saveSettings(settings.copy(defaultLockoutRadiusMeters = meters))
                },
                testTag = "slider_default_lockout_radius"
            )
            Text(
                text = stringResource(R.string.default_lockout_radius_caption),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("caption_default_lockout_radius")
            )

            val snappedConeDeg = (((settings.defaultLockoutHeadingConeDeg / 5f).roundToInt()) * 5)
                .coerceIn(20, 60)
            SliderSettingRow(
                title = stringResource(R.string.default_lockout_heading_cone_title),
                value = snappedConeDeg.toFloat(),
                valueRange = 20f..60f,
                steps = 7,
                valueFormatter = { raw ->
                    val deg = (((raw / 5f).roundToInt()) * 5).coerceIn(20, 60)
                    "±${deg}°"
                },
                onValueCommitted = { raw ->
                    val deg = (((raw / 5f).roundToInt()) * 5).coerceIn(20, 60)
                    viewModel.saveSettings(settings.copy(defaultLockoutHeadingConeDeg = deg))
                },
                testTag = "slider_default_lockout_heading_cone"
            )
            Text(
                text = stringResource(R.string.default_lockout_heading_cone_caption),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("caption_default_lockout_heading_cone")
            )

            val ghostTailOffLabel = stringResource(R.string.io_ka_ghost_tail_off)
            val clampedGhostTailSec = settings.ioKaGhostTailDurationSec.coerceIn(0, 10)
            SliderSettingRow(
                title = stringResource(R.string.io_ka_ghost_tail_duration_title),
                value = clampedGhostTailSec.toFloat(),
                valueRange = 0f..10f,
                steps = 9,
                valueFormatter = { raw ->
                    val sec = raw.roundToInt().coerceIn(0, 10)
                    if (sec == 0) ghostTailOffLabel else "${sec}s"
                },
                onValueCommitted = { raw ->
                    val sec = raw.roundToInt().coerceIn(0, 10)
                    viewModel.saveSettings(settings.copy(ioKaGhostTailDurationSec = sec))
                },
                testTag = "slider_io_ka_ghost_tail_duration"
            )
            Text(
                text = stringResource(R.string.io_ka_ghost_tail_duration_caption),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("caption_io_ka_ghost_tail_duration")
            )
        }
    }
}

/**
 * Pure-JVM live 1-line summary formatter for the collapsed **Lockouts & Garage Zones** accordion.
 */
internal fun formatLockoutsAndGarageSummary(
    lockoutCount: Int,
    garageZoneCount: Int,
    allowKa: Boolean,
    allowLaser: Boolean,
    allowPop: Boolean
): String {
    val safeLockouts = lockoutCount.coerceAtLeast(0)
    val safeGarages = garageZoneCount.coerceAtLeast(0)
    val lockoutLabel = if (safeLockouts == 1) "1 lockout" else "$safeLockouts lockouts"
    val garageLabel = if (safeGarages == 1) "1 garage" else "$safeGarages garages"
    val bandTokens = buildList(3) {
        if (allowKa) add("Ka")
        if (allowLaser) add("L")
        if (allowPop) add("P")
    }
    val bandSummary = if (bandTokens.isEmpty()) {
        "K/X only"
    } else {
        "${bandTokens.joinToString("/")} muted"
    }
    return "$lockoutLabel • $garageLabel • $bandSummary"
}

/**
 * Dedicated **Lockouts & Garage Zones** content with full controls in both Standard and Enthusiast
 * modes. All mutating controls are gated behind the `> 5 mph` passenger motion lock.
 */
@Composable
internal fun SettingsLockoutsAndGarageContent(
    settings: RadarHudSettings,
    lockoutRules: List<GeoLockoutRule>,
    gpsLossZones: List<GpsLossZone>,
    isMovingAboveLockSpeed: Boolean,
    onBlockedByMotionLock: () -> Unit,
    onSetGarageMuteAllowKa: (Boolean) -> Unit,
    onSetGarageMuteAllowLaser: (Boolean) -> Unit,
    onSetGarageMuteAllowPop: (Boolean) -> Unit,
    onSetGarageZonePriorityExempt: (zoneId: String, exempt: Boolean) -> Unit,
    onToggleGpsLossZone: (zoneId: String, enabled: Boolean) -> Unit,
    onDeleteGpsLossZone: (zoneId: String) -> Unit,
    onClearAllLockoutRules: () -> Unit,
    onToggleLockoutRule: (ruleId: String) -> Unit,
    onDeleteLockoutRule: (ruleId: String) -> Unit
) {
    val colors = RadarTheme.colors
    val runIfUnlocked: (() -> Unit) -> Unit = { action ->
        if (isMovingAboveLockSpeed) {
            onBlockedByMotionLock()
        } else {
            action()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_lockouts"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Saved Garage Priority Bands card
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("section_garage_priority_bands")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Saved Garage Priority Bands",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isMovingAboveLockSpeed) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Motion locked above 5 mph",
                            tint = colors.warningAccent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Text(
                    text = "Mute priority bands inside saved garages under 15–17 mph (2.5 s exit delay). Open roads & unplanned GPS loss always alert.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.testTag("garage_priority_bands_subtitle")
                )

                ToggleSettingRow(
                    icon = Icons.Default.Radar,
                    title = "Ka",
                    subtitle = if (settings.garageMuteAllowKa) {
                        "Muted inside saved garages"
                    } else {
                        "Always alerts inside saved garages"
                    },
                    checked = settings.garageMuteAllowKa,
                    onCheckedChange = { enabled ->
                        runIfUnlocked { onSetGarageMuteAllowKa(enabled) }
                    },
                    testTag = "toggle_garage_mute_ka"
                )
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                ToggleSettingRow(
                    icon = Icons.Default.Radar,
                    title = "Laser",
                    subtitle = if (settings.garageMuteAllowLaser) {
                        "Muted inside saved garages"
                    } else {
                        "Always alerts inside saved garages"
                    },
                    checked = settings.garageMuteAllowLaser,
                    onCheckedChange = { enabled ->
                        runIfUnlocked { onSetGarageMuteAllowLaser(enabled) }
                    },
                    testTag = "toggle_garage_mute_laser"
                )
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                ToggleSettingRow(
                    icon = Icons.Default.Radar,
                    title = "POP",
                    subtitle = if (settings.garageMuteAllowPop) {
                        "Muted inside saved garages"
                    } else {
                        "Always alerts inside saved garages"
                    },
                    checked = settings.garageMuteAllowPop,
                    onCheckedChange = { enabled ->
                        runIfUnlocked { onSetGarageMuteAllowPop(enabled) }
                    },
                    testTag = "toggle_garage_mute_pop"
                )
            }
        }

        // 2. Garage & GPS-Loss Mute Zones (N)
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
                val isExempt = zone.id in settings.garagePriorityExemptZoneIds
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        ) {
                            Text(
                                text = zone.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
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
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = zone.enabled,
                            onCheckedChange = { enabled ->
                                runIfUnlocked { onToggleGpsLossZone(zone.id, enabled) }
                            }
                        )
                        IconButton(
                            onClick = {
                                runIfUnlocked { onDeleteGpsLossZone(zone.id) }
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Delete garage mute zone",
                                tint = colors.textSecondary
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isExempt) {
                                "Priority bands override: Always alert"
                            } else {
                                "Priority bands follow garage switches"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isExempt) colors.warningAccent else colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        FilterChip(
                            selected = isExempt,
                            onClick = {
                                runIfUnlocked {
                                    onSetGarageZonePriorityExempt(zone.id, !isExempt)
                                }
                            },
                            label = {
                                Text(
                                    text = if (isExempt) "Ka/L/P: Alert" else "Ka/L/P: Muted",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = colors.cardElevated,
                                labelColor = colors.textSecondary,
                                selectedContainerColor = colors.warningBg,
                                selectedLabelColor = colors.onWarning
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = isExempt,
                                borderColor = colors.outline,
                                selectedBorderColor = colors.warningAccent
                            ),
                            modifier = Modifier.testTag("garage_zone_priority_optout_${zone.id}")
                        )
                    }
                }
            }
        }

        // 3. Saved GPS Lockouts (N) + Clear All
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
                    onClick = {
                        runIfUnlocked { onClearAllLockoutRules() }
                    },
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
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        val freq = rule.frequencyGhz?.let { String.format(Locale.US, "%.3f GHz", it) } ?: "Any"
                        Text(
                            text = "${rule.band.displayName} • $freq",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${rule.roadName.ifBlank { "Saved spot" }} • ${if (rule.isAutoLearned) "Auto (${rule.passCount}x)" else "Manual"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = rule.enabled,
                        onCheckedChange = {
                            runIfUnlocked { onToggleLockoutRule(rule.id) }
                        }
                    )
                    IconButton(
                        onClick = {
                            runIfUnlocked { onDeleteLockoutRule(rule.id) }
                        },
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
    }
}

/**
 * Enthusiast-only Micro-Trip Filter thresholds mounted inside Accordion 6 (**Trips & Storage**).
 */
@Composable
internal fun SettingsMicroTripFilterContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value)
) {
    if (!uiPolicy.showMicroTripSlidersAndSimulators) return
    val colors = RadarTheme.colors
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

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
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
