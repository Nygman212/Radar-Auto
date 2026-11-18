package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    viewModel: RadarHudViewModel,
    onOpenDiagnostics: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val logs by viewModel.activityLog.collectAsStateWithLifecycle()
    val trips by viewModel.tripHistory.collectAsStateWithLifecycle()
    val lockoutRules by viewModel.lockoutRules.collectAsStateWithLifecycle()
    val dateFmt = remember { SimpleDateFormat("MMM d • h:mm a", Locale.getDefault()) }

    val isHighwayPreset = abs(settings.corridorWidthMeters - 45f) < 3f &&
        abs(settings.lookaheadMiles - 6.0f) < 0.3f &&
        abs(settings.alertThresholdMiles - 1.5f) < 0.2f
    val isCityPreset = abs(settings.corridorWidthMeters - 30f) < 3f &&
        abs(settings.lookaheadMiles - 2.5f) < 0.3f &&
        abs(settings.alertThresholdMiles - 0.8f) < 0.2f

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "HUD & Spatial Filter Tuning",
                style = MaterialTheme.typography.headlineMedium
            )
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitCard),
                border = BorderStroke(1.dp, CockpitOutline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Corridor Driving Presets", style = MaterialTheme.typography.titleMedium)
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
                            label = { Text("City / Tight (2.5 mi)") }
                        )
                        FilterChip(
                            selected = !isHighwayPreset && !isCityPreset,
                            onClick = {},
                            label = { Text("Custom") }
                        )
                    }

                    HorizontalDivider(thickness = 1.dp, color = CockpitDivider)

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
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitCard),
                border = BorderStroke(1.dp, CockpitOutline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ToggleSettingRow(
                        icon = Icons.Default.Hub,
                        title = "Standalone Direct Feed Fallback",
                        subtitle = "Fetch crowdsourced alerts directly when no SABRE plugin APK is installed",
                        checked = settings.useStandaloneSabreFallback,
                        onCheckedChange = {
                            viewModel.saveSettings(settings.copy(useStandaloneSabreFallback = it))
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
                    ToggleSettingRow(
                        icon = Icons.Default.RecordVoiceOver,
                        title = "Spoken TTS Threat Alerts",
                        subtitle = "Announce Uniden R8 hits and imminent police ahead",
                        checked = settings.ttsEnabled,
                        onCheckedChange = {
                            viewModel.saveSettings(settings.copy(ttsEnabled = it))
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
                    ToggleSettingRow(
                        icon = Icons.Default.AutoAwesome,
                        title = "Auto AI R8 Threat Summary",
                        subtitle = "Send significant Uniden R8 telemetry bursts to Gemini for spoken TTS threat triage",
                        checked = settings.autoAiR8ThreatSummary,
                        onCheckedChange = {
                            viewModel.saveSettings(settings.copy(autoAiR8ThreatSummary = it))
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
                    ToggleSettingRow(
                        icon = Icons.Default.GraphicEq,
                        title = "Navigation Audio Focus Ducking",
                        subtitle = "Lower music cleanly via USAGE_ASSISTANCE_NAVIGATION_GUIDANCE",
                        checked = settings.audioDuckingEnabled,
                        onCheckedChange = {
                            viewModel.saveSettings(settings.copy(audioDuckingEnabled = it))
                        }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    FilledTonalButton(
                        onClick = { viewModel.testAudioDucking() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("test_audio_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null)
                        Text("  " + stringResource(R.string.test_voice_alert))
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitCard),
                border = BorderStroke(1.dp, CockpitOutline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.GpsFixed, contentDescription = null, tint = SignalEmerald)
                        Text("Auto-Lockouts & Quiet Ride", style = MaterialTheme.typography.titleMedium)
                    }
                    ToggleSettingRow(
                        icon = Icons.Default.GpsFixed,
                        title = "GPS + Frequency Auto-Lockouts",
                        subtitle = "Auto-mute stationary K/X false alerts after 3 consistent passes (never locks out Ka/Laser)",
                        checked = settings.autoLockoutsEnabled,
                        onCheckedChange = {
                            viewModel.saveSettings(settings.copy(autoLockoutsEnabled = it))
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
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
                    HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
                    ToggleSettingRow(
                        icon = Icons.Default.Speed,
                        title = "Quiet Below Speed Limit (K/X)",
                        subtitle = "Suppress K/X spoken chimes when driving at or below the posted speed limit",
                        checked = settings.quietBelowSpeedLimit,
                        onCheckedChange = {
                            viewModel.saveSettings(settings.copy(quietBelowSpeedLimit = it))
                        }
                    )

                    HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
                    if (lockoutRules.isEmpty()) {
                        Text(
                            text = "No saved GPS lockouts yet. Tap Lock Out on a stationary K/X alert or pass the same false source 3 times.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Saved GPS Lockouts (${lockoutRules.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan
                            )
                            TextButton(
                                onClick = { viewModel.clearAllLockoutRules() },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("clear_lockouts_button")
                            ) {
                                Text("Clear All", style = MaterialTheme.typography.labelSmall)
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
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = "${rule.roadName.ifBlank { "Saved spot" }} • ${if (rule.isAutoLearned) "Auto (${rule.passCount}x)" else "Manual"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary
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
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete lockout", tint = TextSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitCard),
                border = BorderStroke(1.dp, CockpitOutline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.BrightnessAuto, contentDescription = null, tint = ElectricCyan)
                        Text("Map View & Day / Night Theme", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "Pick your preferred map style (Stealth Dark, Daylight Crisp, Street, Satellite, Topo Terrain, Highway) and Auto headlight timing.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                    Text(
                        text = "Map Style Theme",
                        style = MaterialTheme.typography.labelMedium,
                        color = ElectricCyan
                    )
                    FlowWrapRow(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 6.dp
                    ) {
                        MapViewTheme.entries.forEach { theme ->
                            FilterChip(
                                selected = settings.mapViewTheme == theme,
                                onClick = { viewModel.saveSettings(settings.copy(mapViewTheme = theme)) },
                                label = { Text(theme.shortLabel) },
                                modifier = Modifier.testTag("settings_map_view_chip_${theme.name.lowercase()}")
                            )
                        }
                    }
                    Text(
                        text = "Auto Day / Night Schedule",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary
                    )
                    FlowWrapRow(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 6.dp
                    ) {
                        MapStyleMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.mapStyleMode == mode,
                                onClick = { viewModel.saveSettings(settings.copy(mapStyleMode = mode)) },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("map_style_chip_${mode.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Route, contentDescription = null, tint = SignalEmerald)
                    Text("Saved Trip Summaries", style = MaterialTheme.typography.titleLarge)
                }
                if (trips.isNotEmpty()) {
                    IconButton(
                        onClick = { viewModel.clearTripHistory() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("clear_trips_button")
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Clear trip history", tint = TextSecondary)
                    }
                }
            }
        }

        if (trips.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(1.dp, CockpitOutline),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(
                        text = "No completed driving trips stored yet. Start the HUD service and tap Save on the Cockpit to record a session.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(trips, key = { it.id }) { trip ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(1.dp, CockpitOutline),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = trip.destinationName ?: "Cruise Session",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = dateFmt.format(Date(trip.endedAtMs)),
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.1f mi • Avg %d mph (Max %d) • %d alerts (%d R8, %d road)",
                                trip.distanceMiles,
                                trip.averageSpeedMph.toInt(),
                                trip.maxSpeedMph.toInt(),
                                trip.totalAlerts,
                                trip.radarAlertsCount,
                                trip.hazardAlertsCount
                            ),
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.bodyMedium,
                            color = ElectricCyan
                        )
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Terminal, contentDescription = null, tint = ElectricCyan)
                    Text(
                        text = "Telemetry Event Log",
                        style = MaterialTheme.typography.titleLarge
                    )
                }
                OutlinedButton(
                    onClick = onOpenDiagnostics,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("settings_open_diagnostics_button")
                ) {
                    Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Diagnostics")
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitCard),
                border = BorderStroke(1.dp, CockpitOutline),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (logs.isEmpty()) {
                        Text(
                            text = "No telemetry events recorded yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    } else {
                        logs.take(20).forEachIndexed { index, entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = (if (entry.isWarning) RadarAmber else ElectricCyan).copy(alpha = 0.16f)
                                ) {
                                    Text(
                                        text = entry.tag,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (entry.isWarning) RadarAmber else ElectricCyan,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Text(
                                    text = entry.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextMuted,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (index < logs.take(20).lastIndex) {
                                HorizontalDivider(thickness = 1.dp, color = CockpitDivider.copy(alpha = 0.6f))
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun SliderSettingRow(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueFormatter: (Float) -> String,
    onValueCommitted: (Float) -> Unit
) {
    var localValue by remember(value) { mutableFloatStateOf(value) }
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = valueFormatter(localValue),
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = ElectricCyan
            )
        }
        Slider(
            value = localValue,
            onValueChange = { localValue = it },
            onValueChangeFinished = { onValueCommitted(localValue) },
            valueRange = valueRange
        )
    }
}

@Composable
private fun ToggleSettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) ElectricCyan else TextMuted,
            modifier = Modifier
                .padding(end = 12.dp)
                .size(20.dp)
        )
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
