package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.MapThemeResolver
import com.example.overlays.MachEHeadlightController
import com.example.state.ActiveTelemetryGauge
import com.example.state.AppThemeMode
import com.example.state.ClusterTbtMode
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.MachEHeadlightMode
import com.example.state.RadarHudSettings
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.TelemetrySlotMode
import com.example.ui.theme.RadarTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun SettingsAppearanceCard(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    onSaveSettings: (RadarHudSettings) -> Unit
) {
    val colors = RadarTheme.colors
    val breadcrumbSegmentCount by viewModel.breadcrumbSegmentCount.collectAsStateWithLifecycle()
    val telemetryGaugeState by viewModel.telemetryGaugeState.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("appearance_theme_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Icon(
                        imageVector = when (settings.appThemeMode) {
                            AppThemeMode.DAY -> Icons.Default.LightMode
                            AppThemeMode.NIGHT -> Icons.Default.DarkMode
                            AppThemeMode.SYSTEM -> Icons.Default.BrightnessAuto
                        },
                        contentDescription = null,
                        tint = colors.accent
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Appearance",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = settings.appThemeMode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }
                SolidStatusBadge(
                    text = when (settings.appThemeMode) {
                        AppThemeMode.SYSTEM -> "Auto"
                        AppThemeMode.DAY -> "Day"
                        AppThemeMode.NIGHT -> "Night"
                    },
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer,
                    modifier = Modifier.testTag("appearance_theme_status_pill")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AppThemeMode.entries.forEach { mode ->
                    val selected = settings.appThemeMode == mode
                    val icon = when (mode) {
                        AppThemeMode.SYSTEM -> Icons.Default.BrightnessAuto
                        AppThemeMode.DAY -> Icons.Default.LightMode
                        AppThemeMode.NIGHT -> Icons.Default.DarkMode
                    }
                    if (selected) {
                        Button(
                            onClick = { onSaveSettings(settings.copy(appThemeMode = mode)) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("app_theme_${mode.name.lowercase()}"),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = if (colors.isDark) colors.canvas else colors.onDanger
                            )
                        ) {
                            Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = mode.shortLabel,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onSaveSettings(settings.copy(appThemeMode = mode)) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("app_theme_${mode.name.lowercase()}"),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                            border = BorderStroke(1.dp, colors.outline)
                        ) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = mode.shortLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // Distance Units (Imperial mi default vs Metric km)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.units_distance_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.units_distance_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                    SolidStatusBadge(
                        text = if (settings.useMetricUnits) "Metric" else "Imperial",
                        containerColor = colors.accentContainer,
                        contentColor = colors.onAccentContainer,
                        modifier = Modifier.testTag("settings_distance_units_badge")
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_distance_units_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val unitOptions = listOf(
                        false to stringResource(R.string.units_imperial_label),
                        true to stringResource(R.string.units_metric_label)
                    )
                    unitOptions.forEach { (isMetric, label) ->
                        val selected = settings.useMetricUnits == isMetric
                        val tag = if (isMetric) "settings_units_metric" else "settings_units_imperial"
                        if (selected) {
                            Button(
                                onClick = { viewModel.setUseMetricUnits(isMetric) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(tag),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = if (colors.isDark) colors.canvas else colors.onDanger
                                )
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = { viewModel.setUseMetricUnits(isMetric) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(tag),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                border = BorderStroke(1.dp, colors.outline)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // Cockpit Upcoming Steps (3 default / 4) — visible in both Enthusiast and Standard Driver Modes
            val selectedUpcomingSteps = settings.clampedCockpitUpcomingStepsCount
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.testTag("settings_cockpit_upcoming_steps_section")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.cockpit_upcoming_steps_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.cockpit_upcoming_steps_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                    SolidStatusBadge(
                        text = "$selectedUpcomingSteps",
                        containerColor = colors.accentContainer,
                        contentColor = colors.onAccentContainer,
                        modifier = Modifier.testTag("settings_cockpit_upcoming_steps_badge")
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_cockpit_upcoming_steps_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val stepOptions = listOf(
                        RadarHudSettings.MIN_COCKPIT_UPCOMING_STEPS_COUNT to stringResource(R.string.cockpit_upcoming_steps_option_3),
                        RadarHudSettings.MAX_COCKPIT_UPCOMING_STEPS_COUNT to stringResource(R.string.cockpit_upcoming_steps_option_4)
                    )
                    stepOptions.forEach { (stepCount, label) ->
                        val selected = selectedUpcomingSteps == stepCount
                        val tag = "settings_cockpit_upcoming_steps_$stepCount"
                        if (selected) {
                            Button(
                                onClick = { viewModel.setCockpitUpcomingStepsCount(stepCount) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(tag),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = if (colors.isDark) colors.canvas else colors.onDanger
                                )
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = { viewModel.setCockpitUpcomingStepsCount(stepCount) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(tag),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                border = BorderStroke(1.dp, colors.outline)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // Speedometer Telemetry Slot (4-State: Altimeter only / G-force only / Both / None + Auto Toggle + L / 1 / 2)
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.testTag("settings_telemetry_slot_section")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Speed,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.telemetry_slot_settings_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary
                            )
                            Text(
                                text = stringResource(R.string.telemetry_slot_settings_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                    val slotBadgeText = when (settings.telemetrySlotMode) {
                        TelemetrySlotMode.BOTH -> {
                            val face = when (telemetryGaugeState.activeGauge) {
                                ActiveTelemetryGauge.G_FORCE -> "G-Force"
                                ActiveTelemetryGauge.ALTIMETER -> "Altimeter"
                            }
                            "Both • $face"
                        }
                        else -> settings.telemetrySlotMode.shortLabel
                    }
                    SolidStatusBadge(
                        text = slotBadgeText,
                        containerColor = colors.accentContainer,
                        contentColor = colors.onAccentContainer,
                        modifier = Modifier.testTag("settings_telemetry_slot_badge")
                    )
                }

                // Two balanced rows of 2 buttons so all 4 labels remain crisp & >=48dp on narrow phones
                val slotRows = listOf(
                    listOf(TelemetrySlotMode.ALTIMETER_ONLY, TelemetrySlotMode.G_FORCE_ONLY),
                    listOf(TelemetrySlotMode.BOTH, TelemetrySlotMode.NONE)
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    slotRows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pair.forEach { mode ->
                                val selected = settings.telemetrySlotMode == mode
                                val labelRes = when (mode) {
                                    TelemetrySlotMode.ALTIMETER_ONLY -> R.string.telemetry_slot_mode_altimeter_only
                                    TelemetrySlotMode.G_FORCE_ONLY -> R.string.telemetry_slot_mode_g_force_only
                                    TelemetrySlotMode.BOTH -> R.string.telemetry_slot_mode_both
                                    TelemetrySlotMode.NONE -> R.string.telemetry_slot_mode_none
                                }
                                val tag = "telemetry_slot_mode_${mode.name.lowercase()}"
                                if (selected) {
                                    Button(
                                        onClick = { viewModel.setTelemetrySlotMode(mode) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag(tag),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = colors.accent,
                                            contentColor = if (colors.isDark) colors.canvas else colors.onDanger
                                        )
                                    ) {
                                        Text(
                                            text = stringResource(labelRes),
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { viewModel.setTelemetrySlotMode(mode) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag(tag),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        border = BorderStroke(1.dp, colors.outline)
                                    ) {
                                        Text(
                                            text = stringResource(labelRes),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                ToggleSettingRow(
                    icon = Icons.Default.DirectionsCar,
                    title = stringResource(R.string.telemetry_slot_auto_toggle_title),
                    subtitle = stringResource(R.string.telemetry_slot_auto_toggle_subtitle),
                    checked = settings.showTelemetryGaugeOnAuto,
                    onCheckedChange = { viewModel.setShowTelemetryGaugeOnAuto(it) },
                    testTag = "settings_toggle_telemetry_on_auto"
                )

                if (uiPolicy.showAdvancedTelemetryControls) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.telemetry_trip_selector_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.accent
                        )
                        TelemetryTripModeSelectorRow(
                            selectedMode = telemetryGaugeState.tripMode,
                            liveAutoClearDeadlineMs = telemetryGaugeState.liveAutoClearDeadlineMs,
                            onSelect = { viewModel.setTelemetryTripMode(it) },
                            onHoldReset = { viewModel.resetTelemetryTripBucket(it) },
                            testTagPrefix = "settings_telemetry_trip",
                            compact = false
                        )
                        Text(
                            text = stringResource(R.string.telemetry_trip_selector_caption),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                        telemetryGaugeState.lastResetFeedback?.takeIf { it.isNotBlank() }?.let { feedback ->
                            Text(
                                text = feedback,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.successAccent,
                                modifier = Modifier.testTag("settings_telemetry_reset_feedback")
                            )
                        }
                    }

                    SliderSettingRow(
                        title = stringResource(R.string.telemetry_comet_tail_title),
                        value = settings.gForceCometTailSeconds.coerceIn(0f, 5f),
                        valueRange = 0f..5f,
                        steps = 9,
                        valueFormatter = { raw ->
                            val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0f, 5f)
                            if (snapped <= 0.01f) "Off" else String.format(Locale.US, "%.1fs", snapped)
                        },
                        onValueCommitted = { raw ->
                            val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0f, 5f)
                            viewModel.setGForceCometTailSeconds(snapped)
                        },
                        testTag = "slider_gforce_comet_tail"
                    )
                    Text(
                        text = stringResource(R.string.telemetry_comet_tail_caption),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )

                    val isParkedForCal = currentSpeedMph < com.example.service.TelemetryGaugeTracker.PARKED_CALIBRATION_MAX_MPH
                    OutlinedButton(
                        onClick = { viewModel.calibrateGForceZero() },
                        enabled = isParkedForCal,
                        border = BorderStroke(1.dp, if (isParkedForCal) colors.accent else colors.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("button_zero_calibrate_gforce")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = if (isParkedForCal) colors.accent else colors.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.telemetry_zero_calibrate_button),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isParkedForCal) colors.textPrimary else colors.textMuted
                        )
                    }
                    Text(
                        text = stringResource(
                            if (isParkedForCal) R.string.telemetry_zero_calibrate_parked_hint
                            else R.string.telemetry_zero_calibrate_moving_hint
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    telemetryGaugeState.calibrationFeedback?.takeIf { it.isNotBlank() }?.let { calFeedback ->
                        Text(
                            text = calFeedback,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.successAccent,
                            modifier = Modifier.testTag("settings_gforce_calibration_feedback")
                        )
                    }

                    HorizontalDivider(thickness = 1.dp, color = colors.divider)

                    TelemetryLogExportPanel(
                        viewModel = viewModel,
                        testTagPrefix = "settings_telemetry_log",
                        wrapInCard = false
                    )
                }
            }

            if (uiPolicy.showGranularNavigationSliders) {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)

                // North-Up Arrival Debrief Duration (0s [Off] – 60s, default 20s)
                SliderSettingRow(
                    title = stringResource(R.string.arrival_debrief_duration_title),
                    value = settings.arrivalDebriefDurationSec.coerceIn(0, 60).toFloat(),
                    valueRange = 0f..60f,
                    steps = 11,
                    valueFormatter = { raw ->
                        val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 60)
                        if (snapped == 0) "Off" else "${snapped}s"
                    },
                    onValueCommitted = { raw ->
                        val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 60)
                        onSaveSettings(settings.copy(arrivalDebriefDurationSec = snapped))
                    },
                    testTag = "slider_arrival_debrief_duration"
                )
                Text(
                    text = stringResource(R.string.arrival_debrief_duration_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // 7-Day Breadcrumb Trail toggle (moved from Map Style; Clear Trail stays in Map Style)
            ToggleSettingRow(
                icon = Icons.Default.Route,
                title = stringResource(R.string.breadcrumbs_7day_title),
                subtitle = "${stringResource(R.string.breadcrumbs_7day_subtitle)} ($breadcrumbSegmentCount segments)",
                checked = settings.showBreadcrumbs7Day,
                onCheckedChange = { viewModel.setShowBreadcrumbs7Day(it) },
                testTag = "settings_toggle_breadcrumbs_7day"
            )

            if (uiPolicy.showGranularNavigationSliders) {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)

                // Smart Hybrid Gated TBT Thresholds (Highway mi + Surface ft)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Navigation,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.smart_hybrid_tbt_thresholds_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.accent
                    )
                }
                SliderSettingRow(
                    title = stringResource(R.string.tbt_highway_advance_title),
                    value = settings.tbtHighwayAdvanceMiles.coerceIn(0.5f, 3.0f),
                    valueRange = 0.5f..3.0f,
                    steps = 9,
                    valueFormatter = { raw ->
                        val snapped = ((raw * 4f).roundToInt() / 4f).coerceIn(0.5f, 3.0f)
                        if (snapped % 0.5f == 0f) {
                            String.format(Locale.US, "%.1f mi", snapped)
                        } else {
                            String.format(Locale.US, "%.2f mi", snapped)
                        }
                    },
                    onValueCommitted = { raw ->
                        val snapped = ((raw * 4f).roundToInt() / 4f).coerceIn(0.5f, 3.0f)
                        onSaveSettings(settings.copy(tbtHighwayAdvanceMiles = snapped))
                    },
                    testTag = "slider_tbt_highway_advance"
                )
                SliderSettingRow(
                    title = stringResource(R.string.tbt_surface_advance_title),
                    value = settings.tbtSurfaceAdvanceFeet.coerceIn(300, 1500).toFloat(),
                    valueRange = 300f..1500f,
                    steps = 23,
                    valueFormatter = { raw ->
                        val snapped = ((raw / 50f).roundToInt() * 50).coerceIn(300, 1500)
                        "$snapped ft"
                    },
                    onValueCommitted = { raw ->
                        val snapped = ((raw / 50f).roundToInt() * 50).coerceIn(300, 1500)
                        onSaveSettings(settings.copy(tbtSurfaceAdvanceFeet = snapped))
                    },
                    testTag = "slider_tbt_surface_advance"
                )
            }
        }
    }
}

@Composable
internal fun SettingsMapStyleSection(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value)
) {
    val colors = RadarTheme.colors
    val carDarkMode by RadarAppState.carDarkMode.collectAsStateWithLifecycle()
    val currentLocation by RadarAppState.currentLocation.collectAsStateWithLifecycle()
    val breadcrumbSegmentCount by viewModel.breadcrumbSegmentCount.collectAsStateWithLifecycle()
    val resolvedMap = MapThemeResolver.resolve(
        mode = settings.mapStyleMode,
        carHeadlightsDarkMode = carDarkMode,
        viewTheme = settings.mapViewTheme,
        appThemeMode = settings.appThemeMode
    )
    val normalizedMapTheme = settings.mapViewTheme.normalizedForTomTom()
    val headlightsNowOn = MachEHeadlightController.shouldEnableHeadlights(
        mode = settings.machEHeadlightMode,
        offsetMinutes = settings.headlightSolarOffsetMinutes,
        location = currentLocation,
        carIsDarkMode = carDarkMode,
        persistedLatitude = settings.lastValidGpsLat,
        persistedLongitude = settings.lastValidGpsLng
    )
    val daytimeWindowSummary = MachEHeadlightController.formatDaytimeWindowSummary(
        latitude = currentLocation?.takeIf { MachEHeadlightController.isValidGpsFix(it) }?.latitude,
        longitude = currentLocation?.takeIf { MachEHeadlightController.isValidGpsFix(it) }?.longitude,
        offsetMinutes = settings.headlightSolarOffsetMinutes,
        persistedLatitude = settings.lastValidGpsLat,
        persistedLongitude = settings.lastValidGpsLng
    )

    CollapsibleSectionCard(
        title = "TomTom Map Style & Overlays",
        subtitle = "Active: ${normalizedMapTheme.shortLabel} (${if (resolvedMap.isDark) "Night" else "Day"}) • Cluster: ${settings.clusterTbtMode.shortLabel}",
        icon = Icons.Default.Layers,
        badgeText = normalizedMapTheme.shortLabel,
        testTag = "section_map_style"
    ) {
        Text(
            text = "TomTom Map Style",
            style = MaterialTheme.typography.labelMedium,
            color = colors.accent
        )
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            MapViewTheme.PRIMARY_THEMES.forEach { theme ->
                FilterChip(
                    selected = normalizedMapTheme == theme,
                    onClick = { viewModel.saveSettings(settings.copy(mapViewTheme = theme)) },
                    label = { Text(theme.shortLabel) },
                    modifier = Modifier.testTag("settings_map_view_chip_${theme.name.lowercase()}")
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        Text(
            text = "Auto Map Lighting Schedule",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary
        )
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            MapStyleMode.entries.forEach { mode ->
                FilterChip(
                    selected = settings.mapStyleMode == mode,
                    onClick = {
                        val syncedViewTheme = when {
                            mode == MapStyleMode.DARK && settings.mapViewTheme == MapViewTheme.DAYLIGHT_CRISP ->
                                MapViewTheme.AUTO_ADAPTIVE
                            mode == MapStyleMode.LIGHT && settings.mapViewTheme == MapViewTheme.STEALTH_DARK ->
                                MapViewTheme.AUTO_ADAPTIVE
                            else -> settings.mapViewTheme
                        }
                        viewModel.saveSettings(
                            settings.copy(
                                mapStyleMode = mode,
                                mapViewTheme = syncedViewTheme
                            )
                        )
                    },
                    label = { Text(mode.label) },
                    modifier = Modifier.testTag("map_style_chip_${mode.name.lowercase()}")
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // Blue Mach-E Map Icon Headlight Mode & Sunrise/Sunset Offset
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DirectionsCar,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.mache_headlight_section_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accent
                )
            }
            SolidStatusBadge(
                text = if (headlightsNowOn) "Headlights ON" else "Daytime DRL",
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer
            )
        }
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            MachEHeadlightMode.entries.forEach { mode ->
                FilterChip(
                    selected = settings.machEHeadlightMode == mode,
                    onClick = { viewModel.saveSettings(settings.copy(machEHeadlightMode = mode)) },
                    label = { Text(mode.label) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("mache_headlight_mode_${mode.name.lowercase()}")
                )
            }
        }
        Text(
            text = stringResource(R.string.mache_headlight_auto_dark_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
        if (uiPolicy.showGranularNavigationSliders && settings.machEHeadlightMode == MachEHeadlightMode.SUNRISE_SUNSET) {
            SliderSettingRow(
                title = stringResource(R.string.mache_headlight_offset_title),
                value = settings.headlightSolarOffsetMinutes.toFloat(),
                valueRange = 0f..100f,
                valueFormatter = { "${it.roundToInt()} min" },
                onValueCommitted = {
                    viewModel.saveSettings(
                        settings.copy(headlightSolarOffsetMinutes = it.roundToInt().coerceIn(0, 100))
                    )
                },
                testTag = "mache_headlight_offset_slider"
            )
            Text(
                text = "$daytimeWindowSummary • Auto-refreshes every 2 min",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // Instrument Cluster (Dashboard) Turn-by-Turn Mode
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Navigation,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.cluster_tbt_section_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accent
                )
            }
            SolidStatusBadge(
                text = settings.clusterTbtMode.shortLabel,
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer
            )
        }
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            ClusterTbtMode.entries.forEach { mode ->
                FilterChip(
                    selected = settings.clusterTbtMode == mode,
                    onClick = { viewModel.saveSettings(settings.copy(clusterTbtMode = mode)) },
                    label = { Text(mode.label) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cluster_tbt_mode_${mode.name.lowercase()}")
                )
            }
        }
        Text(
            text = stringResource(R.string.cluster_tbt_gated_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        ToggleSettingRow(
            icon = Icons.Default.Traffic,
            title = "TomTom Orbis Traffic & Incidents",
            subtitle = "Overlay live Orbis flow tiles and incident markers on map",
            checked = settings.showTrafficLayer,
            onCheckedChange = { viewModel.saveSettings(settings.copy(showTrafficLayer = it)) },
            testTag = "settings_toggle_traffic"
        )
        ToggleSettingRow(
            icon = Icons.Default.Speed,
            title = stringResource(R.string.speed_auto_zoom_title),
            subtitle = stringResource(R.string.speed_auto_zoom_subtitle),
            checked = settings.speedAutoZoomEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(speedAutoZoomEnabled = it)) },
            testTag = "settings_toggle_speed_auto_zoom"
        )
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.AltRoute,
            title = stringResource(R.string.avoid_tolls_label),
            subtitle = "Exclude toll roads from TomTom Extended Routing & Matrix ETAs",
            checked = settings.avoidTolls,
            onCheckedChange = { if (it != settings.avoidTolls) viewModel.toggleAvoidTolls() },
            testTag = "settings_toggle_avoid_tolls"
        )
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.AltRoute,
            title = stringResource(R.string.avoid_highways_label),
            subtitle = "Prefer surface roads over motorways when routing",
            checked = settings.avoidHighways,
            onCheckedChange = { if (it != settings.avoidHighways) viewModel.toggleAvoidHighways() },
            testTag = "settings_toggle_avoid_highways"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Layers,
            title = "SABRE Trap Heatmap Overlay",
            subtitle = "Highlight recurring speed trap zones on map",
            checked = settings.showSabreHeatmapLayer,
            onCheckedChange = { viewModel.saveSettings(settings.copy(showSabreHeatmapLayer = it)) }
        )
        ToggleSettingRow(
            icon = Icons.Default.Layers,
            title = "NEXRAD Weather Radar Layer",
            subtitle = "Overlay live precipitation tiles",
            checked = settings.showWeatherRadarLayer,
            onCheckedChange = { viewModel.saveSettings(settings.copy(showWeatherRadarLayer = it)) }
        )
        if (uiPolicy.showGranularNavigationSliders) {
            ToggleSettingRow(
                icon = Icons.Default.Layers,
                title = "Overhead Aircraft Layer",
                subtitle = "Show nearby ADS-B enforcement aircraft",
                checked = settings.showAircraftLayer,
                onCheckedChange = { viewModel.saveSettings(settings.copy(showAircraftLayer = it)) },
                testTag = "settings_toggle_aircraft_layer"
            )
        }
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        OutlinedButton(
            onClick = { viewModel.clearBreadcrumbs7Day() },
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("clear_breadcrumbs_button")
        ) {
            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("${stringResource(R.string.breadcrumbs_7day_clear)} ($breadcrumbSegmentCount)")
        }
        ToggleSettingRow(
            icon = Icons.Default.Landscape,
            title = stringResource(R.string.altitude_pill_title),
            subtitle = stringResource(R.string.altitude_pill_subtitle),
            checked = settings.showAltitudeInStatusPill,
            onCheckedChange = { viewModel.setShowAltitudeInStatusPill(it) },
            testTag = "settings_toggle_altitude_pill"
        )
    }
}

@Composable
internal fun SettingsCorridorFiltersSection(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value)
) {
    if (!uiPolicy.showCorridorFiltersCard) return
    val colors = RadarTheme.colors
    val isHighwayPreset = abs(settings.corridorWidthMeters - 45f) < 3f &&
        abs(settings.lookaheadMiles - 6.0f) < 0.3f &&
        abs(settings.alertThresholdMiles - 1.5f) < 0.2f
    val isCityPreset = abs(settings.corridorWidthMeters - 30f) < 3f &&
        abs(settings.lookaheadMiles - 2.5f) < 0.3f &&
        abs(settings.alertThresholdMiles - 0.8f) < 0.2f
    val activePresetBadge = when {
        isHighwayPreset -> "Highway"
        isCityPreset -> "City"
        else -> "Custom"
    }

    CollapsibleSectionCard(
        title = "Driving & Corridor Filters",
        subtitle = String.format(
            Locale.US,
            "Alert %.1f mi • Lookahead %.1f mi • Poll %ds",
            settings.alertThresholdMiles,
            settings.lookaheadMiles,
            settings.sabrePollingIntervalSec
        ),
        icon = Icons.Default.Tune,
        badgeText = activePresetBadge,
        testTag = "section_corridor_filters"
    ) {
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            FilterChip(
                selected = isHighwayPreset,
                onClick = {
                    viewModel.saveSettings(
                        settings.copy(
                            alertThresholdMiles = 1.5f,
                            corridorWidthMeters = 45f,
                            lookaheadMiles = 6.0f
                        )
                    )
                },
                label = { Text("Highway (6 mi)") },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("corridor_preset_highway")
            )
            FilterChip(
                selected = isCityPreset,
                onClick = {
                    viewModel.saveSettings(
                        settings.copy(
                            alertThresholdMiles = 0.8f,
                            corridorWidthMeters = 30f,
                            lookaheadMiles = 2.5f
                        )
                    )
                },
                label = { Text("City (2.5 mi)") },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("corridor_preset_city")
            )
        }

        if (uiPolicy.showGranularCorridorSliders) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            SliderSettingRow(
                title = "Heads-Up Alert Proximity",
                value = settings.alertThresholdMiles,
                valueRange = 0.5f..3.0f,
                valueFormatter = { String.format(Locale.US, "%.1f mi", it) },
                onValueCommitted = { viewModel.saveSettings(settings.copy(alertThresholdMiles = it)) },
                testTag = "slider_corridor_alert_proximity"
            )
            SliderSettingRow(
                title = "Route Corridor Half-Width",
                value = settings.corridorWidthMeters,
                valueRange = 25f..80f,
                valueFormatter = { "${it.roundToInt()} m" },
                onValueCommitted = { viewModel.saveSettings(settings.copy(corridorWidthMeters = it)) },
                testTag = "slider_corridor_half_width"
            )
            SliderSettingRow(
                title = "Forward Lookahead Horizon",
                value = settings.lookaheadMiles,
                valueRange = 2.0f..10.0f,
                valueFormatter = { String.format(Locale.US, "%.1f mi", it) },
                onValueCommitted = { viewModel.saveSettings(settings.copy(lookaheadMiles = it)) },
                testTag = "slider_corridor_lookahead"
            )
            SliderSettingRow(
                title = "SABRE Polling Interval",
                value = settings.sabrePollingIntervalSec.toFloat(),
                valueRange = 10f..60f,
                valueFormatter = { "${it.roundToInt()} s" },
                onValueCommitted = {
                    viewModel.saveSettings(settings.copy(sabrePollingIntervalSec = it.roundToInt()))
                },
                testTag = "slider_sabre_polling_interval"
            )

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // Highway Turn Pre-Gate Lookahead & Compound Turn Gap (THEN) Tolerances
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.testTag("corridor_highway_turn_tolerances_group")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Navigation,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Highway Turn Preview & Compound Gap",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent
                    )
                }
                Text(
                    text = "Pre-gate NEXT pill lookahead (> 1.5 mi gate) and max step gap for compound THEN turns on highways",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                SliderSettingRow(
                    title = "Highway Turn Pre-Gate Lookahead",
                    value = settings.clampedHighwayPreGateLookaheadMiles,
                    valueRange = RadarHudSettings.MIN_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES..RadarHudSettings.MAX_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
                    steps = 6,
                    valueFormatter = {
                        String.format(
                            Locale.US,
                            "%.1f mi",
                            RadarHudSettings.snapHighwayPreGateLookaheadMiles(it)
                        )
                    },
                    onValueCommitted = {
                        viewModel.saveSettings(
                            settings.copy(
                                highwayPreGateLookaheadMiles = RadarHudSettings.snapHighwayPreGateLookaheadMiles(it)
                            )
                        )
                    },
                    testTag = "slider_corridor_highway_pre_gate_lookahead"
                )
                SliderSettingRow(
                    title = "Highway Compound Turn Gap (THEN)",
                    value = settings.clampedHighwayCompoundTurnGapMiles,
                    valueRange = RadarHudSettings.MIN_HIGHWAY_COMPOUND_TURN_GAP_MILES..RadarHudSettings.MAX_HIGHWAY_COMPOUND_TURN_GAP_MILES,
                    steps = 12,
                    valueFormatter = {
                        String.format(
                            Locale.US,
                            "%.1f mi",
                            RadarHudSettings.snapHighwayCompoundTurnGapMiles(it)
                        )
                    },
                    onValueCommitted = {
                        viewModel.saveSettings(
                            settings.copy(
                                highwayCompoundTurnGapMiles = RadarHudSettings.snapHighwayCompoundTurnGapMiles(it)
                            )
                        )
                    },
                    testTag = "slider_corridor_highway_compound_turn_gap"
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // City Turn Pre-Gate Lookahead & Compound Turn Gap (THEN) Tolerances
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.testTag("corridor_city_turn_tolerances_group")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.AltRoute,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "City Turn Preview & Compound Gap",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent
                    )
                }
                Text(
                    text = "Pre-gate NEXT pill lookahead (> 750 ft gate) and max step gap for compound THEN turns on surface streets",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                SliderSettingRow(
                    title = "City Turn Pre-Gate Lookahead",
                    value = settings.clampedCityPreGateLookaheadMiles,
                    valueRange = RadarHudSettings.MIN_CITY_PRE_GATE_LOOKAHEAD_MILES..RadarHudSettings.MAX_CITY_PRE_GATE_LOOKAHEAD_MILES,
                    steps = 12,
                    valueFormatter = {
                        String.format(
                            Locale.US,
                            "%.1f mi",
                            RadarHudSettings.snapCityPreGateLookaheadMiles(it)
                        )
                    },
                    onValueCommitted = {
                        viewModel.saveSettings(
                            settings.copy(
                                cityPreGateLookaheadMiles = RadarHudSettings.snapCityPreGateLookaheadMiles(it)
                            )
                        )
                    },
                    testTag = "slider_corridor_city_pre_gate_lookahead"
                )
                SliderSettingRow(
                    title = "City Compound Turn Gap (THEN)",
                    value = settings.clampedCityCompoundTurnGapMiles,
                    valueRange = RadarHudSettings.MIN_CITY_COMPOUND_TURN_GAP_MILES..RadarHudSettings.MAX_CITY_COMPOUND_TURN_GAP_MILES,
                    steps = 8,
                    valueFormatter = {
                        val snapped = RadarHudSettings.snapCityCompoundTurnGapMiles(it)
                        val approxFeet = ((snapped * 5280f) / 50f).roundToInt() * 50
                        String.format(Locale.US, "%.2f mi (~%d ft)", snapped, approxFeet)
                    },
                    onValueCommitted = {
                        viewModel.saveSettings(
                            settings.copy(
                                cityCompoundTurnGapMiles = RadarHudSettings.snapCityCompoundTurnGapMiles(it)
                            )
                        )
                    },
                    testTag = "slider_corridor_city_compound_turn_gap"
                )
            }
        }
    }
}
