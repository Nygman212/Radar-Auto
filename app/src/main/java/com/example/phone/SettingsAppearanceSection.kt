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
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.AppThemeMode
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.PhoneAlertCardSize
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.TopHudFontScale
import com.example.ui.theme.RadarTheme
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Accordion 1 (**General & Setup**) content:
 * - App Theme (`Auto / Day / Night` — does not duplicate Garage's Cockpit Theme Engine)
 * - Phone Alert Card Size (`Standard / Large / XL`, global across driver modes & vehicles)
 * - Global Units (`Imperial` / `Metric`)
 * - Global Time Format (`12h` / `24h`, passenger-gated above 5 mph)
 * - Re-run Setup Wizard (passenger-gated above 5 mph)
 */
@Composable
internal fun SettingsGeneralAndSetupContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    onRerunSetupWizard: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("appearance_theme_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. App Theme Mode (Auto / Day / Night)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        imageVector = when (settings.appThemeMode) {
                            AppThemeMode.DAY -> Icons.Default.LightMode
                            AppThemeMode.NIGHT -> Icons.Default.DarkMode
                            AppThemeMode.SYSTEM -> Icons.Default.BrightnessAuto
                        },
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "App Theme",
                            style = MaterialTheme.typography.titleSmall,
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
                            onClick = { viewModel.saveSettings(settings.copy(appThemeMode = mode)) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("app_theme_${mode.name.lowercase()}"),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = contrastSafeOnAccent(colors.accent)
                            )
                        ) {
                            Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = mode.shortLabel,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.saveSettings(settings.copy(appThemeMode = mode)) },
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
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // 2. Global Phone Alert Card Size (Standard / Large / XL)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_phone_alert_card_size_section"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        text = "Phone Alert Card Size",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Enlarges active radar and laser alerts on the phone Cockpit without changing Android Auto.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                SolidStatusBadge(
                    text = settings.phoneAlertCardSize.displayLabel,
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer,
                    modifier = Modifier.testTag("phone_alert_card_size_status_badge")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("phone_alert_card_size_selector_row"),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PhoneAlertCardSize.entries.forEach { size ->
                    val selected = settings.phoneAlertCardSize == size
                    val optionTag = "phone_alert_card_size_${size.storageKey}"
                    if (selected) {
                        Button(
                            onClick = { viewModel.saveSettings(settings.copy(phoneAlertCardSize = size)) },
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(optionTag),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = contrastSafeOnAccent(colors.accent)
                            )
                        ) {
                            Text(
                                text = size.displayLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.saveSettings(settings.copy(phoneAlertCardSize = size)) },
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(optionTag),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            border = BorderStroke(1.dp, colors.outline)
                        ) {
                            Text(
                                text = size.displayLabel,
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

        // 3. Global Units (Imperial mi/mph vs Metric km/km/h)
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
                                contentColor = contrastSafeOnAccent(colors.accent)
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

        // 4. Global Time Format (12h vs 24h — global across driver modes, passenger-gated > 5 mph)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_time_format_section"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        text = "Time Format",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = if (isMotionLocked) {
                            "Clock & ETA display across Phone & Android Auto (locked > 5 mph)"
                        } else {
                            "Clock & ETA display across Phone & Android Auto (6:54p vs. 18:54)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                SolidStatusBadge(
                    text = if (settings.use24HourTime) "24h" else "12h",
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer,
                    modifier = Modifier.testTag("settings_time_format_badge")
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_time_format_row"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val timeFormatOptions = listOf(
                    false to "12h (6:54p)",
                    true to "24h (18:54)"
                )
                timeFormatOptions.forEach { (is24Hour, label) ->
                    val selected = settings.use24HourTime == is24Hour
                    val tag = if (is24Hour) "settings_time_format_24h" else "settings_time_format_12h"
                    val onSelect: () -> Unit = {
                        if (isMotionLocked) {
                            onRequirePassengerConfirm()
                        } else {
                            viewModel.saveSettings(settings.copy(use24HourTime = is24Hour))
                        }
                    }
                    if (selected) {
                        Button(
                            onClick = onSelect,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(tag),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = contrastSafeOnAccent(colors.accent)
                            )
                        ) {
                            if (isMotionLocked) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                            }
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
                            onClick = onSelect,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(tag),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            border = BorderStroke(1.dp, colors.outline)
                        ) {
                            if (isMotionLocked) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = colors.warningAccent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                            }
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

        // 5. Re-run Setup Wizard (passenger-gated above 5 mph)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Initial Setup Wizard",
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary
            )
            Text(
                text = "Revisit Driving Mode, Zero-Key vs. BYOK API keys, and radar hardware setup without wiping saved preferences.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            OutlinedButton(
                onClick = {
                    if (isMotionLocked) {
                        onRequirePassengerConfirm()
                    } else {
                        onRerunSetupWizard()
                    }
                },
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.65f)),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings_rerun_setup_wizard_button")
            ) {
                Icon(
                    imageVector = if (isMotionLocked) Icons.Default.Lock else Icons.Default.AutoFixHigh,
                    contentDescription = null,
                    tint = if (isMotionLocked) colors.warningAccent else colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isMotionLocked) "Re-run Setup Wizard (Locked > 5 mph)" else "Re-run Setup Wizard",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

internal fun formatMicroTripFilterSubSummary(
    minTripDistanceMiles: Float,
    minTripDurationMinutes: Int,
    useMetricUnits: Boolean
): String {
    val clampedDistMiles = ((minTripDistanceMiles * 20f).roundToInt() / 20f).coerceIn(
        RadarHudSettings.MIN_TRIP_DISTANCE_MILES,
        RadarHudSettings.MAX_TRIP_DISTANCE_MILES
    )
    val clampedDurMin = minTripDurationMinutes.coerceIn(
        RadarHudSettings.MIN_TRIP_DURATION_MINUTES,
        RadarHudSettings.MAX_TRIP_DURATION_MINUTES
    )
    val distText = if (useMetricUnits) {
        String.format(Locale.US, "<= %.2f km", clampedDistMiles * 1.609344)
    } else {
        String.format(Locale.US, "<= %.2f mi", clampedDistMiles)
    }
    val durText = if (clampedDurMin <= 0) "0 min" else "< $clampedDurMin min"
    return "Skip $distText or $durText"
}

/**
 * Accordion 10 (**Trips & Storage**) content:
 * - 21-Day Map Tile Cache card (with 250–750 MB cap slider)
 * - 7-Day Breadcrumbs toggle + Clear Trail action
 * - Micro-Trip filter thresholds inside collapsed sub-accordion (Enthusiast)
 * - North-Up Arrival Debrief duration (Enthusiast)
 */
@Composable
internal fun SettingsTripsAndStorageContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    isMotionLocked: Boolean = false,
    onRequirePassengerConfirm: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val breadcrumbSegmentCount by viewModel.breadcrumbSegmentCount.collectAsStateWithLifecycle()
    var microTripExpanded by rememberSaveable { mutableStateOf(false) }
    var lockedSliderBounceKey by remember { mutableIntStateOf(0) }

    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    fun guardPassengerSliderEdit(action: () -> Unit) {
        if (isMotionLocked) {
            lockedSliderBounceKey++
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("section_trips_and_storage"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SettingsMasterBackupCard(
            viewModel = viewModel,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        SettingsMapTileCacheCard(
            viewModel = viewModel,
            embeddedInAccordion = true,
            mapTileCacheMaxMb = settings.mapTileCacheMaxMb,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        ToggleSettingRow(
            icon = Icons.Default.Route,
            title = stringResource(R.string.breadcrumbs_7day_title),
            subtitle = "${stringResource(R.string.breadcrumbs_7day_subtitle)} ($breadcrumbSegmentCount segments)",
            checked = settings.showBreadcrumbs7Day,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setShowBreadcrumbs7Day(enabled) }
            },
            testTag = "settings_toggle_breadcrumbs_7day"
        )

        OutlinedButton(
            onClick = {
                guardPassengerEdit { viewModel.clearBreadcrumbs7Day() }
            },
            border = BorderStroke(1.dp, colors.outline),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("clear_breadcrumbs_button")
        ) {
            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "${stringResource(R.string.breadcrumbs_7day_clear)} ($breadcrumbSegmentCount)",
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (uiPolicy.showMicroTripSlidersAndSimulators) {
            SettingsSubAccordionCard(
                title = "Micro-Trip Auto-Save Filter",
                subtitle = formatMicroTripFilterSubSummary(
                    minTripDistanceMiles = settings.minTripDistanceMiles,
                    minTripDurationMinutes = settings.minTripDurationMinutes,
                    useMetricUnits = settings.useMetricUnits
                ),
                icon = Icons.Default.Tune,
                expanded = microTripExpanded,
                onToggleExpanded = { microTripExpanded = !microTripExpanded },
                testTag = "settings_sub_accordion_micro_trip_filter"
            ) {
                SettingsMicroTripFilterContent(
                    viewModel = viewModel,
                    settings = settings,
                    uiPolicy = uiPolicy,
                    isMotionLocked = isMotionLocked,
                    onRequirePassengerConfirm = onRequirePassengerConfirm
                )
            }
        }

        if (uiPolicy.showGranularNavigationSliders) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            key(lockedSliderBounceKey) {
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
                        guardPassengerSliderEdit {
                            val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 60)
                            viewModel.saveSettings(settings.copy(arrivalDebriefDurationSec = snapped))
                        }
                    },
                    testTag = "slider_arrival_debrief_duration"
                )
            }
            Text(
                text = stringResource(R.string.arrival_debrief_duration_caption),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
    }
}

/**
 * 3-chip selector ("Top HUD Text Size": Standard 1.0x, Large 1.15x, XL 1.30x) rendered inside
 * Accordion 4 (**Map, Cameras & Navigation**) across both Standard and Enthusiast driver modes.
 */
@Composable
internal fun SettingsTopHudFontScaleSection(
    viewModel: RadarHudViewModel,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val currentScale by viewModel.topHudFontScale.collectAsStateWithLifecycle()
    val activePreset = TopHudFontScale.fromScale(currentScale)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("appearance_top_hud_font_scale_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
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
                    text = "Top HUD Text Size",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = "Enlarges top-left and top-right Android Auto boxes while keeping a safe center gap",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            SolidStatusBadge(
                text = activePreset.badge,
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer,
                modifier = Modifier.testTag("top_hud_font_scale_status_badge")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TopHudFontScale.entries.forEach { preset ->
                val selected = activePreset == preset
                val chipTag = "top_hud_font_scale_${preset.name.lowercase()}"
                val chipLabel = "${preset.label} (${preset.badge})"
                if (selected) {
                    Button(
                        onClick = { viewModel.setTopHudFontScale(preset.scale) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(chipTag),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = contrastSafeOnAccent(colors.accent)
                        )
                    ) {
                        Text(
                            text = chipLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = { viewModel.setTopHudFontScale(preset.scale) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(chipTag),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        border = BorderStroke(1.dp, colors.outline)
                    ) {
                        Text(
                            text = chipLabel,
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
}
