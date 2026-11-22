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
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LightMode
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.MapThemeResolver
import com.example.state.AppThemeMode
import com.example.state.RadarHudSettings
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.ui.theme.RadarTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun SettingsAppearanceCard(
    settings: RadarHudSettings,
    onSaveSettings: (RadarHudSettings) -> Unit
) {
    val colors = RadarTheme.colors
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                    Column {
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
                    text = if (colors.isDark) "Night" else "Day",
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = if (colors.isDark) colors.canvas else colors.onDanger
                            )
                        ) {
                            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(mode.shortLabel, maxLines = 1, softWrap = false)
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onSaveSettings(settings.copy(appThemeMode = mode)) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("app_theme_${mode.name.lowercase()}"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            border = BorderStroke(1.dp, colors.outline)
                        ) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                mode.shortLabel,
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
}

@Composable
internal fun SettingsMapStyleSection(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings
) {
    val colors = RadarTheme.colors
    val carDarkMode by RadarAppState.carDarkMode.collectAsStateWithLifecycle()
    val resolvedMap = MapThemeResolver.resolve(
        mode = settings.mapStyleMode,
        carHeadlightsDarkMode = carDarkMode,
        viewTheme = settings.mapViewTheme,
        appThemeMode = settings.appThemeMode
    )
    val normalizedMapTheme = settings.mapViewTheme.normalizedForTomTom()

    CollapsibleSectionCard(
        title = "TomTom Map Style & Overlays",
        subtitle = "Active: ${normalizedMapTheme.shortLabel} (${if (resolvedMap.isDark) "Night" else "Day"})",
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
        ToggleSettingRow(
            icon = Icons.Default.Layers,
            title = "Overhead Aircraft Layer",
            subtitle = "Show nearby ADS-B enforcement aircraft",
            checked = settings.showAircraftLayer,
            onCheckedChange = { viewModel.saveSettings(settings.copy(showAircraftLayer = it)) }
        )
    }
}

@Composable
internal fun SettingsCorridorFiltersSection(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings
) {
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
                label = { Text("Highway (6 mi)") }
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
                label = { Text("City (2.5 mi)") }
            )
            FilterChip(
                selected = !isHighwayPreset && !isCityPreset,
                onClick = {},
                label = { Text("Custom") }
            )
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        SliderSettingRow(
            title = "Heads-Up Alert Proximity",
            value = settings.alertThresholdMiles,
            valueRange = 0.5f..3.0f,
            valueFormatter = { String.format(Locale.US, "%.1f mi", it) },
            onValueCommitted = { viewModel.saveSettings(settings.copy(alertThresholdMiles = it)) }
        )
        SliderSettingRow(
            title = "Route Corridor Half-Width",
            value = settings.corridorWidthMeters,
            valueRange = 25f..80f,
            valueFormatter = { "${it.roundToInt()} m" },
            onValueCommitted = { viewModel.saveSettings(settings.copy(corridorWidthMeters = it)) }
        )
        SliderSettingRow(
            title = "Forward Lookahead Horizon",
            value = settings.lookaheadMiles,
            valueRange = 2.0f..10.0f,
            valueFormatter = { String.format(Locale.US, "%.1f mi", it) },
            onValueCommitted = { viewModel.saveSettings(settings.copy(lookaheadMiles = it)) }
        )
        SliderSettingRow(
            title = "SABRE Polling Interval",
            value = settings.sabrePollingIntervalSec.toFloat(),
            valueRange = 10f..60f,
            valueFormatter = { "${it.roundToInt()} s" },
            onValueCommitted = {
                viewModel.saveSettings(settings.copy(sabrePollingIntervalSec = it.roundToInt()))
            }
        )
    }
}
