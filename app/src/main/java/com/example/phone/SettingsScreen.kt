package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.example.R
import com.example.state.VehicleProfile
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

/**
 * Slim Settings coordinator that delegates section rendering and high-frequency StateFlow
 * collection (activity logs, speed limits, polling stats, lockouts) to focused section composables
 * in [SettingsNavigationSection.kt], [SettingsAudioVoiceSection.kt], and [SettingsRadarSection.kt].
 *
 * Uses an even 50/50 2-column grid on Expanded screens (>= 600dp) and reflows cleanly
 * into a single-column vertical stack on Compact screens (< 600dp).
 */
@Composable
fun SettingsScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    onOpenGarage: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
    onOpenCopilot: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val vehicleProfilesMap by viewModel.vehicleProfiles.collectAsStateWithLifecycle()
    val activeVehicleProfile by viewModel.activeVehicleProfile.collectAsStateWithLifecycle()
    val connectedVehicleIdentity by viewModel.connectedVehicleIdentity.collectAsStateWithLifecycle()
    val ambientWeather by viewModel.ambientWeather.collectAsStateWithLifecycle()

    val garageCount = remember(vehicleProfilesMap) {
        vehicleProfilesMap.values.count { !it.isRentalGuest }
    }
    val guestCount = remember(vehicleProfilesMap) {
        vehicleProfilesMap.values.count { it.isRentalGuest }
    }
    val editingProfile = activeVehicleProfile

    val primaryAppearanceAndMapItems: LazyListScope.() -> Unit = {
        item(key = "settings_header", contentType = "header") {
            val isCarConnected = connectedVehicleIdentity != null
            val badgeLabel = if (isCarConnected) {
                stringResource(R.string.vehicle_profile_connected_badge, activeVehicleProfile.displayName)
            } else {
                stringResource(R.string.vehicle_profile_standalone_badge)
            }
            val vehicleBadge: @Composable () -> Unit = {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isCarConnected) colors.successBg.copy(alpha = 0.22f) else colors.cardElevated,
                    border = BorderStroke(
                        1.dp,
                        if (isCarConnected) colors.successAccent.copy(alpha = 0.6f) else colors.outline
                    ),
                    modifier = Modifier.testTag("settings_connected_vehicle_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (isCarConnected) colors.successAccent else colors.textMuted)
                        )
                        Icon(
                            imageVector = Icons.Default.DirectionsCar,
                            contentDescription = null,
                            tint = if (isCarConnected) colors.successAccent else colors.textSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isCarConnected) colors.textPrimary else colors.textSecondary,
                            maxLines = 2,
                            softWrap = true,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stackHeader = maxWidth < 360.dp || (isCarConnected && badgeLabel.length > 22 && maxWidth < 420.dp)
                if (stackHeader) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Settings",
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.textPrimary
                        )
                        vehicleBadge()
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Settings",
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                        vehicleBadge()
                    }
                }
            }
        }

        // 1. Always-visible Appearance & Cockpit Display card
        item(key = "appearance_card", contentType = "appearance") {
            SettingsAppearanceCard(
                viewModel = viewModel,
                settings = settings,
                onSaveSettings = { viewModel.saveSettings(it) },
                editingProfile = editingProfile,
                connectedIdentity = connectedVehicleIdentity,
                onSaveVehicleProfile = { viewModel.saveVehicleProfile(it) }
            )
        }

        // 1b. Dedicated Garage & Vehicles launcher (phone-only; hidden from Android Auto)
        item(key = "garage_vehicles_entry", contentType = "garage_entry") {
            SettingsGarageEntryCard(
                activeProfile = activeVehicleProfile,
                garageCount = garageCount,
                guestCount = guestCount,
                ambientWeather = ambientWeather,
                onOpenGarage = onOpenGarage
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
    }

    val radarAudioAndSystemItems: LazyListScope.() -> Unit = {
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

        // 6b. Compact System & API Health Status Row (taps through to Diagnostics)
        item(key = "section_system_api_health", contentType = "system_health") {
            SettingsSystemApiHealthRow(
                viewModel = viewModel,
                settings = settings,
                onOpenDiagnostics = onOpenDiagnostics
            )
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

    if (isExpandedWidth) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("settings_screen_list"),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("settings_expanded_left_pane"),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = primaryAppearanceAndMapItems
            )
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("settings_expanded_right_pane"),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = radarAudioAndSystemItems
            )
        }
    } else {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .testTag("settings_screen_list"),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            primaryAppearanceAndMapItems()
            radarAudioAndSystemItems()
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
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            Text(
                text = valueFormatter(localValue),
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum"
                ),
                color = colors.accent,
                maxLines = 1,
                softWrap = false,
                modifier = if (testTag != null) Modifier.testTag("${testTag}_value") else Modifier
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
