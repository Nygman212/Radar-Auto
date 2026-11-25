package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

/**
 * Slim Settings coordinator that delegates section rendering and high-frequency StateFlow
 * collection (activity logs, speed limits, polling stats, lockouts) to focused section composables
 * in [SettingsNavigationSection.kt], [SettingsAudioVoiceSection.kt], and [SettingsRadarSection.kt].
 */
@Composable
fun SettingsScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    onOpenDiagnostics: () -> Unit = {},
    onOpenCopilot: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isExpandedWidth) Modifier.widthIn(max = 760.dp) else Modifier)
                .testTag("settings_screen_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "settings_header", contentType = "header") {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.textPrimary
                )
            }

            // 1. Always-visible Appearance (Day / Night / System) card
            item(key = "appearance_card", contentType = "appearance") {
                SettingsAppearanceCard(
                    settings = settings,
                    onSaveSettings = { viewModel.saveSettings(it) }
                )
            }

            // 1b. Phone-only Vehicle & Color/Stripe Map Avatar Gallery (hidden from Android Auto)
            item(key = "vehicle_avatar_gallery", contentType = "vehicle_avatar") {
                VehicleAvatarGalleryCard(
                    settings = settings,
                    onSaveSettings = { viewModel.saveSettings(it) }
                )
            }

            // 2. Map Style & Overlays (Collapsible)
            item(key = "section_map_style", contentType = "collapsible") {
                SettingsMapStyleSection(viewModel = viewModel, settings = settings)
            }

            // 2b. 21-Day Map Tile Cache Storage & API Savings
            item(key = "section_map_tile_cache", contentType = "map_cache") {
                SettingsMapTileCacheCard(viewModel = viewModel)
            }

            // 3. Audio, Voice & Alerts (Collapsible; collects speedLimitMph locally)
            item(key = "section_audio_voice", contentType = "collapsible") {
                SettingsAudioVoiceSection(viewModel = viewModel, settings = settings)
            }

            // 4. Driving & Corridor Filters (Collapsible)
            item(key = "section_corridor_filters", contentType = "collapsible") {
                SettingsCorridorFiltersSection(viewModel = viewModel, settings = settings)
            }

            // 5. Auto-Lockouts & Quiet Ride (Collapsible; collects lockoutRules locally)
            item(key = "section_lockouts", contentType = "collapsible") {
                SettingsAutoLockoutsSection(viewModel = viewModel, settings = settings)
            }

            // 5b. Smart Protection & Power (Collapsible; collects pollingMode/avgZone locally)
            item(key = "section_smart_protection", contentType = "collapsible") {
                SettingsSmartProtectionSection(viewModel = viewModel, settings = settings)
            }

            // 6. Trip History & Telemetry Log (Collapsible; collects trips/activityLog locally)
            item(key = "section_history_logs", contentType = "collapsible") {
                SettingsHistoryAndLogsSection(viewModel = viewModel)
            }

            // 7. Secondary Tools Shortcuts (Diagnostics & AI Co-Pilot)
            item(key = "secondary_shortcuts", contentType = "actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("settings_open_diagnostics_button"),
                        border = BorderStroke(1.dp, colors.outline)
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Diagnostics", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onOpenCopilot,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("settings_open_copilot_button"),
                        border = BorderStroke(1.dp, colors.outline)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("AI Co-Pilot", maxLines = 1, softWrap = false)
                    }
                }
            }

            item(key = "settings_bottom_spacer", contentType = "spacer") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
internal fun SliderSettingRow(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueFormatter: (Float) -> String,
    onValueCommitted: (Float) -> Unit,
    steps: Int = 0,
    testTag: String? = null
) {
    val colors = RadarTheme.colors
    var localValue by remember(value) { mutableFloatStateOf(value) }
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
            Text(
                text = valueFormatter(localValue),
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = colors.accent
            )
        }
        Slider(
            value = localValue,
            onValueChange = { localValue = it },
            onValueChangeFinished = { onValueCommitted(localValue) },
            valueRange = valueRange,
            steps = steps,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

@Composable
internal fun ToggleSettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String? = null
) {
    val colors = RadarTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .let { base -> if (testTag != null) base.testTag(testTag) else base }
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
            tint = if (checked) colors.accent else colors.textMuted,
            modifier = Modifier
                .padding(end = 12.dp)
                .size(20.dp)
        )
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
