package com.example.phone

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.RadarHudSettings
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Auto-Lockouts & Quiet Ride settings section.
 * Collects [RadarHudViewModel.lockoutRules] locally to keep recompositions scoped to this card.
 */
@Composable
internal fun SettingsAutoLockoutsSection(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings
) {
    val colors = RadarTheme.colors
    val lockoutRules by viewModel.lockoutRules.collectAsStateWithLifecycle()
    val gpsLossZones by viewModel.gpsLossZones.collectAsStateWithLifecycle()
    val trafficCameras by viewModel.trafficCameras.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val quietLabel = if (settings.lowSpeedQuietMph > 0) "<${settings.lowSpeedQuietMph} mph" else "Off"

    CollapsibleSectionCard(
        title = "Auto-Lockouts & Quiet Ride",
        subtitle = "Low-speed mute: $quietLabel • ${lockoutRules.size} saved lockouts",
        icon = Icons.Default.GpsFixed,
        badgeText = if (settings.autoLockoutsEnabled) "Auto On" else "Off",
        badgeColor = if (settings.autoLockoutsEnabled) colors.successBg else colors.warningBg,
        badgeContentColor = if (settings.autoLockoutsEnabled) colors.onSuccess else colors.onWarning,
        testTag = "section_lockouts"
    ) {
        ToggleSettingRow(
            icon = Icons.Default.GpsFixed,
            title = "GPS + Frequency Auto-Lockouts",
            subtitle = "Mute repeat stationary K/X false sources (never Ka/Laser)",
            checked = settings.autoLockoutsEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(autoLockoutsEnabled = it)) }
        )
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
            }
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Speed,
            title = "Quiet Below Speed Limit (K/X)",
            subtitle = "Suppress K/X at/under limit; exceeding limit overrides Low-Speed Quiet Ride",
            checked = settings.quietBelowSpeedLimit,
            onCheckedChange = { viewModel.saveSettings(settings.copy(quietBelowSpeedLimit = it)) }
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        SettingsBsmFilterDrawer(
            settings = settings,
            currentSpeedMph = currentSpeedMph,
            onSaveSettings = { viewModel.saveSettings(it) }
        )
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
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Tune,
            title = stringResource(R.string.auto_r8_mode_title),
            subtitle = "City <= ${settings.cityMaxMph} mph • Hold ${settings.cityMaxMph + 1}–${settings.highwayMinMph - 1} mph • Highway >= ${settings.highwayMinMph} mph",
            checked = settings.autoR8ModeEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(autoR8ModeEnabled = it)) },
            testTag = "toggle_auto_r8_mode"
        )
        if (settings.autoR8ModeEnabled) {
            SliderSettingRow(
                title = "City Mode Max Speed",
                value = settings.cityMaxMph.toFloat(),
                valueRange = 15f..50f,
                valueFormatter = { "${it.roundToInt()} mph" },
                onValueCommitted = { v ->
                    val cityMax = v.roundToInt()
                    val hwyMin = settings.highwayMinMph.coerceAtLeast(cityMax + 10)
                    viewModel.saveSettings(settings.copy(cityMaxMph = cityMax, highwayMinMph = hwyMin))
                }
            )
            SliderSettingRow(
                title = "Highway Mode Min Speed",
                value = settings.highwayMinMph.toFloat(),
                valueRange = 40f..80f,
                valueFormatter = { "${it.roundToInt()} mph" },
                onValueCommitted = { v ->
                    val hwyMin = v.roundToInt().coerceAtLeast(settings.cityMaxMph + 10)
                    viewModel.saveSettings(settings.copy(highwayMinMph = hwyMin))
                }
            )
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
    settings: RadarHudSettings
) {
    val pollingMode by viewModel.pollingModeState.collectAsStateWithLifecycle()
    val avgZone by viewModel.averageSpeedZone.collectAsStateWithLifecycle()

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
        Spacer(modifier = Modifier.height(4.dp))
        FilledTonalButton(
            onClick = { viewModel.toggleAverageSpeedZoneSimulator() },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("simulate_avg_speed_zone_button")
        ) {
            Icon(Icons.Default.Speed, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                stringResource(
                    if (avgZone.active && avgZone.isSimulated) R.string.stop_avg_speed_zone_sim
                    else R.string.simulate_avg_speed_zone
                )
            )
        }
    }
}

/**
 * Trip History & Activity Log settings section.
 * Collects [RadarHudViewModel.tripHistory] and [RadarHudViewModel.activityLog] locally so live
 * telemetry log writes never recompose the parent Settings screen.
 */
@Composable
internal fun SettingsHistoryAndLogsSection(viewModel: RadarHudViewModel) {
    val colors = RadarTheme.colors
    val trips by viewModel.tripHistory.collectAsStateWithLifecycle()
    val logs by viewModel.activityLog.collectAsStateWithLifecycle()
    val dateFmt = remember { SimpleDateFormat("MMM d • h:mm a", Locale.getDefault()) }

    CollapsibleSectionCard(
        title = "Trip History & Activity Log",
        subtitle = "${trips.size} saved trips • ${logs.size} recent events",
        icon = Icons.Default.History,
        testTag = "section_history_logs"
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Saved Trips (${trips.size})",
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            if (trips.isNotEmpty()) {
                TextButton(
                    onClick = { viewModel.clearTripHistory() },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clear_trips_button")
                ) {
                    Text(
                        text = "Clear Trips",
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        if (trips.isEmpty()) {
            Text(
                text = "No completed trips saved yet.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        } else {
            trips.take(5).forEach { trip ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = trip.destinationName ?: "Cruise Session",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary
                            )
                            Text(
                                text = dateFmt.format(Date(trip.endedAtMs)),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary
                            )
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.1f mi • Avg %d mph (Max %d) • %d alerts",
                                trip.distanceMiles,
                                trip.averageSpeedMph.toInt(),
                                trip.maxSpeedMph.toInt(),
                                trip.totalAlerts
                            ),
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.accent
                        )
                    }
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        Text(
            text = "Recent Telemetry Events",
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary
        )
        if (logs.isEmpty()) {
            Text(
                text = "No telemetry events recorded yet.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        } else {
            val recentLogs = logs.take(15)
            recentLogs.forEachIndexed { index, entry ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    SolidStatusBadge(
                        text = entry.tag,
                        containerColor = if (entry.isWarning) colors.warningBg else colors.accentContainer,
                        contentColor = if (entry.isWarning) colors.onWarning else colors.onAccentContainer
                    )
                    Text(
                        text = entry.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (index < recentLogs.lastIndex) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider.copy(alpha = 0.6f))
                }
            }
        }
    }
}
