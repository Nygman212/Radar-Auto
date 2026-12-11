package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.overlays.MachEVehicleDrawable
import com.example.state.AmbientWeatherSnapshot
import com.example.state.ClusterTelemetryMode
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.MysteryAnimationFrame
import com.example.state.RadarAppState
import com.example.state.UnidenConnectionState
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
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
    onOpenDiagnostics: () -> Unit = {},
    onOpenCopilot: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val driverMode by viewModel.driverMode.collectAsStateWithLifecycle()
    val uiPolicy = remember(driverMode) { DriverModeSilo.uiPolicyFor(driverMode) }
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    val vehicleProfilesMap by viewModel.vehicleProfiles.collectAsStateWithLifecycle()
    val activeVehicleProfile by viewModel.activeVehicleProfile.collectAsStateWithLifecycle()
    val connectedVehicleIdentity by viewModel.connectedVehicleIdentity.collectAsStateWithLifecycle()
    val unidenConnectionState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val ambientWeather by viewModel.ambientWeather.collectAsStateWithLifecycle()

    val isMovingAboveLockSpeed = currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH
    val isDriverModeMotionLocked = isMovingAboveLockSpeed && !passengerOverrideConfirmed
    var pendingDriverModeTarget by rememberSaveable { mutableStateOf<DriverMode?>(null) }
    var showPassengerConfirmDialog by rememberSaveable { mutableStateOf(false) }

    val pendingExpandApiKeys by viewModel.pendingExpandApiKeysSection.collectAsStateWithLifecycle()
    var apiKeysExpanded by rememberSaveable { mutableStateOf(false) }
    val compactListState = rememberLazyListState()
    val expandedRightListState = rememberLazyListState()

    LaunchedEffect(pendingExpandApiKeys, isExpandedWidth) {
        if (pendingExpandApiKeys) {
            apiKeysExpanded = true
            viewModel.consumeExpandApiKeysSection()
            val targetListState = if (isExpandedWidth) expandedRightListState else compactListState
            val apiKeysItemIndex = targetListState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.key == "section_api_keys" }?.index
            if (apiKeysItemIndex == null) {
                val fallbackIndex = if (isExpandedWidth) {
                    if (uiPolicy.showCorridorFiltersCard) 4 else 3
                } else {
                    if (uiPolicy.showCorridorFiltersCard) 10 else 9
                }
                runCatching { targetListState.animateScrollToItem(fallbackIndex) }
            }
        }
    }

    val handleRequestDriverModeChange: (DriverMode) -> Unit = { targetMode ->
        if (targetMode != driverMode) {
            if (isDriverModeMotionLocked) {
                pendingDriverModeTarget = targetMode
                showPassengerConfirmDialog = true
            } else {
                viewModel.setDriverMode(targetMode)
            }
        }
    }

    val vehicleContextSummary = remember(
        activeVehicleProfile,
        vehicleProfilesMap,
        connectedVehicleIdentity,
        unidenConnectionState
    ) {
        resolveSettingsVehicleContext(
            activeProfile = activeVehicleProfile,
            vehicleProfiles = vehicleProfilesMap,
            connectedIdentity = connectedVehicleIdentity,
            unidenConnectionState = unidenConnectionState
        )
    }

    val primaryAppearanceAndMapItems: LazyListScope.() -> Unit = {
        item(key = "settings_header", contentType = "header") {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textPrimary,
                modifier = Modifier.testTag("settings_screen_title")
            )
        }

        // 0. Compact, strictly non-tappable read-only Active-Vehicle Context Summary Card
        item(key = "active_vehicle_context_summary", contentType = "vehicle_context") {
            SettingsActiveVehicleSummaryCard(
                summary = vehicleContextSummary,
                ambientWeather = ambientWeather
            )
        }

        // 0b. Motion-gated Enthusiast / Standard Driver Mode Selector Card anchored directly below active-vehicle card
        item(key = "driver_mode_selector_card", contentType = "driver_mode") {
            SettingsDriverModeSelectorCard(
                activeMode = driverMode,
                isMotionLocked = isDriverModeMotionLocked,
                isMovingAboveLockSpeed = isMovingAboveLockSpeed,
                passengerOverrideConfirmed = passengerOverrideConfirmed,
                onSelectMode = handleRequestDriverModeChange,
                onRequestPassengerConfirm = {
                    pendingDriverModeTarget = null
                    showPassengerConfirmDialog = true
                },
                onRelockPassengerMode = { viewModel.clearPassengerOverride() }
            )
        }

        // 1. Always-visible Appearance & Cockpit Display card
        item(key = "appearance_card", contentType = "appearance") {
            SettingsAppearanceCard(
                viewModel = viewModel,
                settings = settings,
                uiPolicy = uiPolicy,
                onSaveSettings = { viewModel.saveSettings(it) }
            )
        }

        // 2. Map Style & Overlays (Collapsible)
        item(key = "section_map_style", contentType = "collapsible") {
            SettingsMapStyleSection(
                viewModel = viewModel,
                settings = settings,
                uiPolicy = uiPolicy
            )
        }

        // 2b. 21-Day Map Tile Cache Storage & API Savings
        item(key = "section_map_tile_cache", contentType = "map_cache") {
            SettingsMapTileCacheCard(viewModel = viewModel)
        }

        // 2c. Opt-In Traffic Lights & Stop Signs (0.5 mi) & Learned Intersections Manager
        item(key = "section_road_controls", contentType = "collapsible_road_controls") {
            SettingsRoadControlsSection(
                viewModel = viewModel,
                settings = settings,
                isMotionLocked = isDriverModeMotionLocked,
                onRequirePassengerConfirm = {
                    pendingDriverModeTarget = null
                    showPassengerConfirmDialog = true
                }
            )
        }
    }

    val radarAudioAndSystemItems: LazyListScope.() -> Unit = {
        // 3. Audio, Voice & Alerts (Collapsible; collects speedLimitMph locally)
        item(key = "section_audio_voice", contentType = "collapsible") {
            SettingsAudioVoiceSection(
                viewModel = viewModel,
                settings = settings,
                uiPolicy = uiPolicy
            )
        }

        // 3b. Granular Waze Alert Category Filters (Collapsible; visible in BOTH Standard and Enthusiast modes)
        item(key = "section_waze_alert_filters", contentType = "collapsible_waze_filters") {
            SettingsWazeAlertFiltersSection(
                viewModel = viewModel,
                settings = settings,
                isMotionLocked = isDriverModeMotionLocked,
                onRequirePassengerConfirm = {
                    pendingDriverModeTarget = null
                    showPassengerConfirmDialog = true
                }
            )
        }

        // 4. Driving & Corridor Filters (Collapsible; visible in ENTHUSIAST mode only)
        if (uiPolicy.showCorridorFiltersCard) {
            item(key = "section_corridor_filters", contentType = "collapsible") {
                SettingsCorridorFiltersSection(
                    viewModel = viewModel,
                    settings = settings,
                    uiPolicy = uiPolicy
                )
            }
        }

        // 5. Auto-Lockouts & Quiet Ride (Collapsible; collects lockoutRules locally)
        item(key = "section_lockouts", contentType = "collapsible") {
            SettingsAutoLockoutsSection(
                viewModel = viewModel,
                settings = settings,
                uiPolicy = uiPolicy
            )
        }

        // 5a. Speed & Red-Light Camera Database Import & OSM Overpass Refresh
        item(key = "section_traffic_camera_db", contentType = "collapsible_camera_db") {
            SettingsTrafficCameraDatabaseCard(
                viewModel = viewModel,
                isMotionLocked = isDriverModeMotionLocked,
                onRequirePassengerConfirm = {
                    pendingDriverModeTarget = null
                    showPassengerConfirmDialog = true
                }
            )
        }

        // 5b. Smart Protection & Power (Collapsible; collects pollingMode/avgZone locally)
        item(key = "section_smart_protection", contentType = "collapsible") {
            SettingsSmartProtectionSection(
                viewModel = viewModel,
                settings = settings,
                uiPolicy = uiPolicy
            )
        }

        // 5c. API Keys & Integrations (Collapsible; accessible in both STANDARD and ENTHUSIAST modes)
        item(key = "section_api_keys", contentType = "collapsible_api_keys") {
            SettingsApiKeysSection(
                viewModel = viewModel,
                expanded = apiKeysExpanded,
                onToggleExpanded = { apiKeysExpanded = !apiKeysExpanded },
                isMotionLocked = isDriverModeMotionLocked,
                onRequirePassengerConfirm = {
                    pendingDriverModeTarget = null
                    showPassengerConfirmDialog = true
                }
            )
        }

        // 6. Compact System & API Health Status Row (taps through to Diagnostics only when unlocked)
        item(key = "section_system_api_health", contentType = "system_health") {
            SettingsSystemApiHealthRow(
                viewModel = viewModel,
                settings = settings,
                onOpenDiagnostics = onOpenDiagnostics,
                diagnosticsUnlocked = settings.diagnosticsUnlocked
            )
        }

        // 7. Secondary Tools Shortcuts (AI Co-Pilot & gated Diagnostics)
        item(key = "secondary_shortcuts", contentType = "actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (settings.diagnosticsUnlocked) {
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
                state = expandedRightListState,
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
            state = compactListState,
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

    if (showPassengerConfirmDialog) {
        GaragePassengerConfirmDialog(
            onConfirmPassenger = {
                viewModel.confirmPassengerOverride()
                val deferredTarget = pendingDriverModeTarget
                pendingDriverModeTarget = null
                showPassengerConfirmDialog = false
                if (deferredTarget != null && deferredTarget != driverMode) {
                    viewModel.setDriverMode(deferredTarget)
                }
            },
            onDismiss = {
                pendingDriverModeTarget = null
                showPassengerConfirmDialog = false
            }
        )
    }
}

internal fun contrastSafeOnAccent(accent: Color): Color {
    val lum = 0.2126f * accent.red + 0.7152f * accent.green + 0.0722f * accent.blue
    return if (lum > 0.45f) Color(0xFF0A0E14) else Color.White
}

@Composable
internal fun settingsThemePrimaryButtonColors() = ButtonDefaults.filledTonalButtonColors(
    containerColor = RadarTheme.colors.accent,
    contentColor = contrastSafeOnAccent(RadarTheme.colors.accent),
    disabledContainerColor = RadarTheme.colors.cardElevated,
    disabledContentColor = RadarTheme.colors.textMuted
)

@Composable
internal fun settingsThemeFilterChipColors() = androidx.compose.material3.FilterChipDefaults.filterChipColors(
    containerColor = RadarTheme.colors.cardElevated,
    labelColor = RadarTheme.colors.textPrimary,
    iconColor = RadarTheme.colors.textSecondary,
    selectedContainerColor = RadarTheme.colors.accent,
    selectedLabelColor = contrastSafeOnAccent(RadarTheme.colors.accent),
    selectedLeadingIconColor = contrastSafeOnAccent(RadarTheme.colors.accent),
    selectedTrailingIconColor = contrastSafeOnAccent(RadarTheme.colors.accent),
    disabledContainerColor = RadarTheme.colors.card,
    disabledLabelColor = RadarTheme.colors.textMuted
)

@Composable
internal fun settingsThemeSliderColors() = androidx.compose.material3.SliderDefaults.colors(
    thumbColor = RadarTheme.colors.accent,
    activeTrackColor = RadarTheme.colors.accent,
    inactiveTrackColor = RadarTheme.colors.outline,
    activeTickColor = contrastSafeOnAccent(RadarTheme.colors.accent).copy(alpha = 0.7f),
    inactiveTickColor = RadarTheme.colors.textMuted.copy(alpha = 0.6f)
)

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
                maxLines = 2,
                softWrap = true,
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
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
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
            colors = settingsThemeSliderColors(),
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

internal data class SettingsVehicleContextSummary(
    val profile: VehicleProfile?,
    val isConnected: Boolean,
    val detectorLabel: String?,
    val isDetectorLive: Boolean,
    val effectiveClusterMode: EffectiveClusterEmissionMode
)

internal fun resolveSettingsVehicleContext(
    activeProfile: VehicleProfile,
    vehicleProfiles: Map<String, VehicleProfile>,
    connectedIdentity: VehicleIdentity?,
    unidenConnectionState: UnidenConnectionState
): SettingsVehicleContextSummary {
    val isConnected = connectedIdentity != null
    val resolvedProfile: VehicleProfile? = when {
        isConnected -> activeProfile
        !activeProfile.isStandaloneDefault -> activeProfile
        else -> vehicleProfiles.values
            .filter { !it.isStandaloneDefault && it.lastConnectedAtMs > 0L }
            .maxByOrNull { it.lastConnectedAtMs }
    }

    val liveDetector = (unidenConnectionState as? UnidenConnectionState.Connected)
        ?.deviceName
        ?.trim()
        ?.ifEmpty { RadarAppState.activeDetectorCapabilities.value.modelName.ifBlank { "Radar Detector" } }
    val recordedDetector = resolvedProfile?.lastDetectorUsed?.trim()?.takeIf { it.isNotEmpty() }
    val detectorLabel = liveDetector ?: recordedDetector
    val isDetectorLive = liveDetector != null

    val effectiveClusterMode = VehicleProfileClassifier.resolveEffectiveClusterMode(
        telemetryMode = resolvedProfile?.clusterTelemetryMode ?: ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
        profile = resolvedProfile,
        identity = if (isConnected) connectedIdentity else null
    )

    return SettingsVehicleContextSummary(
        profile = resolvedProfile,
        isConnected = isConnected,
        detectorLabel = detectorLabel,
        isDetectorLive = isDetectorLive,
        effectiveClusterMode = effectiveClusterMode
    )
}

/**
 * Compact, strictly non-tappable read-only summary card showing the active or last-selected
 * vehicle context at the top of Settings (avatar, vehicle name, attached/last detector,
 * Connected/Last Selected dot, and Continuous Full-Trip cluster pill).
 */
@Composable
internal fun SettingsActiveVehicleSummaryCard(
    summary: SettingsVehicleContextSummary,
    ambientWeather: AmbientWeatherSnapshot?,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val profile = summary.profile
    val appearance = remember(profile) { profile?.toAvatarAppearance() }
    val topDown = appearance?.isConvertibleTopDown(ambientWeather) ?: false
    val miniAvatarRaw = remember(appearance, topDown) {
        appearance?.let {
            MachEVehicleDrawable.createBitmap(
                sizePx = 96,
                headlightsOn = true,
                model = it.model,
                paintColor = it.effectivePaintColor,
                stripeStyle = it.effectiveStripeStyle,
                isDeadReckoning = false,
                appearance = it,
                convertibleTopDown = topDown,
                mysteryAnimationFrame = MysteryAnimationFrame.STATIC,
                compactMode = true
            )
        }
    }
    val miniAvatar = remember(miniAvatarRaw) {
        miniAvatarRaw?.takeIf { !it.isRecycled }?.asImageBitmap()
    }

    val clusterPillText = stringResource(R.string.settings_vehicle_summary_pill_full_trip)
    val statusText = when {
        summary.isConnected -> stringResource(R.string.settings_vehicle_summary_connected)
        profile != null -> stringResource(R.string.settings_vehicle_summary_last_selected)
        else -> stringResource(R.string.settings_vehicle_summary_no_vehicle_hint)
    }
    val detectorText = summary.detectorLabel ?: stringResource(R.string.settings_vehicle_summary_no_detector)

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            width = 1.dp,
            color = if (summary.isConnected) colors.successAccent.copy(alpha = 0.45f) else colors.outline
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_vehicle_context_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0F172A))
                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (miniAvatar != null && miniAvatarRaw?.isRecycled == false) {
                    Image(
                        bitmap = miniAvatar,
                        contentDescription = profile?.displayName,
                        modifier = Modifier
                            .size(42.dp)
                            .testTag("settings_vehicle_context_avatar")
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.DirectionsCar,
                        contentDescription = stringResource(R.string.settings_vehicle_summary_no_vehicle),
                        tint = colors.textMuted,
                        modifier = Modifier
                            .size(24.dp)
                            .testTag("settings_vehicle_context_avatar_fallback")
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = profile?.displayName ?: stringResource(R.string.settings_vehicle_summary_no_vehicle),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (profile != null) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("settings_vehicle_context_name")
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (summary.isConnected) colors.successAccent else colors.textMuted)
                            .testTag("settings_vehicle_context_status_dot")
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (summary.isConnected) colors.successAccent else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("settings_vehicle_context_status_text")
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Radar,
                        contentDescription = null,
                        tint = if (summary.isDetectorLive) colors.accent else colors.textMuted,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = detectorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (summary.isDetectorLive) colors.textPrimary else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("settings_vehicle_context_detector")
                    )
                }
            }

            SolidStatusBadge(
                text = clusterPillText,
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer,
                modifier = Modifier.testTag("settings_vehicle_context_cluster_pill")
            )
        }
    }
}

/**
 * Motion-gated Driver Mode selector card placed directly below [SettingsActiveVehicleSummaryCard].
 *
 * Allows switching between [DriverMode.ENTHUSIAST] and [DriverMode.STANDARD] while preserving
 * separate profile snapshots (`enthusiastProfile` and `standardProfile`), gated behind the
 * existing `> 5 mph` `"I'm a Passenger"` confirmation safeguard when the vehicle is in motion.
 */
@Composable
internal fun SettingsDriverModeSelectorCard(
    activeMode: DriverMode,
    isMotionLocked: Boolean,
    isMovingAboveLockSpeed: Boolean,
    passengerOverrideConfirmed: Boolean,
    onSelectMode: (DriverMode) -> Unit,
    onRequestPassengerConfirm: () -> Unit,
    onRelockPassengerMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val activeSubtitle = when (activeMode) {
        DriverMode.ENTHUSIAST -> stringResource(R.string.settings_driver_mode_enthusiast_subtitle)
        DriverMode.STANDARD -> stringResource(R.string.settings_driver_mode_standard_subtitle)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_driver_mode_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.settings_driver_mode_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                }

                SolidStatusBadge(
                    text = activeMode.label,
                    containerColor = if (activeMode == DriverMode.ENTHUSIAST) {
                        colors.accentContainer
                    } else {
                        colors.successBg
                    },
                    contentColor = if (activeMode == DriverMode.ENTHUSIAST) {
                        colors.onAccentContainer
                    } else {
                        colors.onSuccess
                    },
                    modifier = Modifier.testTag("settings_driver_mode_active_badge")
                )
            }

            Text(
                text = activeSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.testTag("settings_driver_mode_active_subtitle")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DriverModeOptionButton(
                    mode = DriverMode.ENTHUSIAST,
                    selected = activeMode == DriverMode.ENTHUSIAST,
                    isMotionLocked = isMotionLocked,
                    icon = Icons.Default.Speed,
                    onClick = { onSelectMode(DriverMode.ENTHUSIAST) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_driver_mode_enthusiast")
                )

                DriverModeOptionButton(
                    mode = DriverMode.STANDARD,
                    selected = activeMode == DriverMode.STANDARD,
                    isMotionLocked = isMotionLocked,
                    icon = Icons.Default.DirectionsCar,
                    onClick = { onSelectMode(DriverMode.STANDARD) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_driver_mode_standard")
                )
            }

            if (isMovingAboveLockSpeed) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isMotionLocked) {
                        colors.warningAccent.copy(alpha = 0.14f)
                    } else {
                        colors.successAccent.copy(alpha = 0.14f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isMotionLocked) colors.warningAccent else colors.successAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_driver_mode_motion_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = if (isMotionLocked) colors.warningAccent else colors.successAccent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isMotionLocked) {
                                    stringResource(R.string.settings_driver_mode_motion_locked)
                                } else {
                                    stringResource(R.string.settings_driver_mode_passenger_override_active)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                        }

                        if (isMotionLocked) {
                            TextButton(
                                onClick = onRequestPassengerConfirm,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_driver_mode_passenger_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.garage_passenger_confirm_button),
                                    fontWeight = FontWeight.Bold,
                                    color = colors.warningAccent
                                )
                            }
                        } else if (passengerOverrideConfirmed) {
                            TextButton(
                                onClick = onRelockPassengerMode,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_driver_mode_relock_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.garage_passenger_relock_button),
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.successAccent
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DriverModeOptionButton(
    mode: DriverMode,
    selected: Boolean,
    isMotionLocked: Boolean,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    if (selected) {
        FilledTonalButton(
            onClick = onClick,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            modifier = modifier.heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = mode.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.outline),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = colors.textPrimary
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            modifier = modifier.heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = if (isMotionLocked) Icons.Default.Lock else icon,
                contentDescription = null,
                tint = if (isMotionLocked) colors.warningAccent else colors.textSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = mode.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
