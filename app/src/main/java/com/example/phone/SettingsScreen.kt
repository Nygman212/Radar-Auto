package com.example.phone

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.rotate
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
import com.example.service.ApiKeyVerificationState
import com.example.state.AmbientWeatherSnapshot
import com.example.state.ClusterTelemetryMode
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.MapViewTheme
import com.example.state.MysteryAnimationFrame
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SabreStatus
import com.example.state.TomTomHealthStatus
import com.example.state.TopHudFontScale
import com.example.state.UnidenConnectionState
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.state.WazeAlertFilterConfig
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

/**
 * Consolidated 10-Accordion Settings coordinator.
 *
 * - Keeps ONLY the top Active Vehicle Context + Driver Mode (`Standard` / `Enthusiast`) cards
 *   expanded by default (stacked vertically on `< 600dp`, side-by-side full-width row on `>= 600dp`).
 * - Groups all remaining settings into 10 collapsed-by-default expandable accordions with crisp
 *   1-line live summaries and `Modifier.animateContentSize()`.
 * - On unfolded screens (`>= 600dp`), arranges the 10 accordions in two balanced vertical columns
 *   (Left: 5, Right: 5) with `16.dp` spacing so expanding one column never leaves blank gaps
 *   in the opposite column.
 */
@OptIn(ExperimentalFoundationApi::class)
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
    val isProjectionMotionLocked by viewModel.isPassengerMotionLocked.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    val vehicleProfilesMap by viewModel.vehicleProfiles.collectAsStateWithLifecycle()
    val activeVehicleProfile by viewModel.activeVehicleProfile.collectAsStateWithLifecycle()
    val connectedVehicleIdentity by viewModel.connectedVehicleIdentity.collectAsStateWithLifecycle()
    val unidenConnectionState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val ambientWeather by viewModel.ambientWeather.collectAsStateWithLifecycle()
    val lockoutRules by viewModel.lockoutRules.collectAsStateWithLifecycle()
    val gpsLossZones by viewModel.gpsLossZones.collectAsStateWithLifecycle()

    val isMotionLocked = isProjectionMotionLocked && !passengerOverrideConfirmed
    var pendingDriverModeTarget by rememberSaveable { mutableStateOf<DriverMode?>(null) }
    var showPassengerConfirmDialog by rememberSaveable { mutableStateOf(false) }
    var showSetupWizardRerun by rememberSaveable { mutableStateOf(false) }

    // All 10 top-level accordions collapsed by default
    var generalExpanded by rememberSaveable { mutableStateOf(false) }
    var radarExpanded by rememberSaveable { mutableStateOf(false) }
    var lockoutsGarageExpanded by rememberSaveable { mutableStateOf(false) }
    var audioExpanded by rememberSaveable { mutableStateOf(false) }
    var navigationMapExpanded by rememberSaveable { mutableStateOf(false) }
    var hudGaugesTimingExpanded by rememberSaveable { mutableStateOf(false) }
    var camerasWzSabreExpanded by rememberSaveable { mutableStateOf(false) }
    var roadControlsExpanded by rememberSaveable { mutableStateOf(false) }
    var apiKeysExpanded by rememberSaveable { mutableStateOf(false) }
    var tripsStorageExpanded by rememberSaveable { mutableStateOf(false) }

    val pendingExpandApiKeys by viewModel.pendingExpandApiKeysSection.collectAsStateWithLifecycle()
    val pendingExpandMapCameras by viewModel.pendingExpandMapCamerasSection.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()
    val apiKeysBringIntoViewRequester = remember { BringIntoViewRequester() }
    val mapCamerasBringIntoViewRequester = remember { BringIntoViewRequester() }

    LaunchedEffect(pendingExpandApiKeys) {
        if (pendingExpandApiKeys) {
            apiKeysExpanded = true
            viewModel.consumeExpandApiKeysSection()
            runCatching { apiKeysBringIntoViewRequester.bringIntoView() }
        }
    }

    LaunchedEffect(pendingExpandMapCameras) {
        if (pendingExpandMapCameras) {
            camerasWzSabreExpanded = true
            viewModel.consumeExpandMapCamerasSection()
            runCatching { mapCamerasBringIntoViewRequester.bringIntoView() }
        }
    }

    val handleRequestDriverModeChange: (DriverMode) -> Unit = { targetMode ->
        if (targetMode != driverMode) {
            if (isMotionLocked) {
                pendingDriverModeTarget = targetMode
                showPassengerConfirmDialog = true
            } else {
                viewModel.setDriverMode(targetMode)
            }
        }
    }

    val onRequirePassengerConfirm: () -> Unit = {
        pendingDriverModeTarget = null
        showPassengerConfirmDialog = true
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

    val renderGeneralAccordion: @Composable () -> Unit = {
        val generalSummary = "${if (settings.useMetricUnits) "Metric" else "Imperial"} • ${settings.appThemeMode.shortLabel} Theme • Setup Wizard"
        SettingsAccordionCard(
            title = "General & Setup",
            summary = generalSummary,
            icon = Icons.Default.Tune,
            expanded = generalExpanded,
            onToggleExpanded = { generalExpanded = !generalExpanded },
            testTag = "settings_accordion_general"
        ) {
            SettingsGeneralAndSetupContent(
                viewModel = viewModel,
                settings = settings,
                isMotionLocked = isMotionLocked,
                onRequirePassengerConfirm = onRequirePassengerConfirm,
                onRerunSetupWizard = { showSetupWizardRerun = true }
            )
        }
    }

    val renderRadarAccordion: @Composable () -> Unit = {
        SettingsRadarAccordion(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            expanded = radarExpanded,
            onToggleExpanded = { radarExpanded = !radarExpanded },
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }

    val renderLockoutsGarageAccordion: @Composable () -> Unit = {
        val lockoutsGarageSummary = formatLockoutsAndGarageSummary(
            lockoutCount = lockoutRules.size,
            garageZoneCount = gpsLossZones.size,
            allowKa = settings.garageMuteAllowKa,
            allowLaser = settings.garageMuteAllowLaser,
            allowPop = settings.garageMuteAllowPop
        )
        SettingsAccordionCard(
            title = "Lockouts & Garage Zones",
            summary = lockoutsGarageSummary,
            icon = Icons.Default.GpsOff,
            expanded = lockoutsGarageExpanded,
            onToggleExpanded = { lockoutsGarageExpanded = !lockoutsGarageExpanded },
            testTag = "settings_accordion_lockouts_garage"
        ) {
            SettingsLockoutsAndGarageContent(
                settings = settings,
                lockoutRules = lockoutRules,
                gpsLossZones = gpsLossZones,
                isMovingAboveLockSpeed = isMotionLocked,
                onBlockedByMotionLock = onRequirePassengerConfirm,
                onSetGarageMuteAllowKa = viewModel::setGarageMuteAllowKa,
                onSetGarageMuteAllowLaser = viewModel::setGarageMuteAllowLaser,
                onSetGarageMuteAllowPop = viewModel::setGarageMuteAllowPop,
                onSetGarageZonePriorityExempt = viewModel::setGarageZonePriorityExempt,
                onToggleGpsLossZone = viewModel::toggleGpsLossZone,
                onDeleteGpsLossZone = viewModel::deleteGpsLossZone,
                onClearAllLockoutRules = viewModel::clearAllLockoutRules,
                onToggleLockoutRule = viewModel::toggleLockoutRule,
                onDeleteLockoutRule = viewModel::deleteLockoutRule
            )
        }
    }

    val renderAudioAccordion: @Composable () -> Unit = {
        SettingsAudioAccordion(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            expanded = audioExpanded,
            onToggleExpanded = { audioExpanded = !audioExpanded },
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }

    val renderNavigationMapAccordion: @Composable () -> Unit = {
        SettingsNavigationMapAccordion(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            expanded = navigationMapExpanded,
            onToggleExpanded = { navigationMapExpanded = !navigationMapExpanded },
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }

    val renderHudGaugesTimingAccordion: @Composable () -> Unit = {
        SettingsHudGaugesTimingAccordion(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            expanded = hudGaugesTimingExpanded,
            onToggleExpanded = { hudGaugesTimingExpanded = !hudGaugesTimingExpanded },
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }

    val renderCamerasWzSabreAccordion: @Composable () -> Unit = {
        SettingsCamerasWzSabreAccordion(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            expanded = camerasWzSabreExpanded,
            onToggleExpanded = { camerasWzSabreExpanded = !camerasWzSabreExpanded },
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm,
            modifier = Modifier.bringIntoViewRequester(mapCamerasBringIntoViewRequester)
        )
    }

    val renderRoadControlsAccordion: @Composable () -> Unit = {
        SettingsRoadControlsAccordion(
            viewModel = viewModel,
            settings = settings,
            expanded = roadControlsExpanded,
            onToggleExpanded = { roadControlsExpanded = !roadControlsExpanded },
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }

    val renderApiKeysAccordion: @Composable () -> Unit = {
        SettingsApiKeysAccordion(
            viewModel = viewModel,
            settings = settings,
            expanded = apiKeysExpanded,
            onToggleExpanded = { apiKeysExpanded = !apiKeysExpanded },
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm,
            onOpenDiagnostics = onOpenDiagnostics,
            modifier = Modifier.bringIntoViewRequester(apiKeysBringIntoViewRequester)
        )
    }

    val renderTripsStorageAccordion: @Composable () -> Unit = {
        SettingsTripsStorageAccordion(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            expanded = tripsStorageExpanded,
            onToggleExpanded = { tripsStorageExpanded = !tripsStorageExpanded },
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 28.dp)
            .testTag("settings_screen_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineMedium,
            color = colors.textPrimary,
            modifier = Modifier.testTag("settings_screen_title")
        )

        // Always-expanded top context header: side-by-side on >= 600dp, stacked on < 600dp
        if (isExpandedWidth) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_expanded_top_header_row"),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                SettingsActiveVehicleSummaryCard(
                    summary = vehicleContextSummary,
                    ambientWeather = ambientWeather,
                    modifier = Modifier.weight(1f)
                )
                SettingsDriverModeSelectorCard(
                    activeMode = driverMode,
                    isMotionLocked = isMotionLocked,
                    isMovingAboveLockSpeed = isProjectionMotionLocked,
                    passengerOverrideConfirmed = passengerOverrideConfirmed,
                    onSelectMode = handleRequestDriverModeChange,
                    onRequestPassengerConfirm = onRequirePassengerConfirm,
                    onRelockPassengerMode = { viewModel.clearPassengerOverride() },
                    modifier = Modifier.weight(1f)
                )
            }

            // Two balanced vertical accordion columns (Left: 5, Right: 5)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_expanded_left_pane"),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    renderGeneralAccordion()
                    renderRadarAccordion()
                    renderLockoutsGarageAccordion()
                    renderAudioAccordion()
                    renderNavigationMapAccordion()
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_expanded_right_pane"),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    renderHudGaugesTimingAccordion()
                    renderCamerasWzSabreAccordion()
                    renderRoadControlsAccordion()
                    renderApiKeysAccordion()
                    renderTripsStorageAccordion()
                }
            }
        } else {
            SettingsActiveVehicleSummaryCard(
                summary = vehicleContextSummary,
                ambientWeather = ambientWeather
            )
            SettingsDriverModeSelectorCard(
                activeMode = driverMode,
                isMotionLocked = isMotionLocked,
                isMovingAboveLockSpeed = isProjectionMotionLocked,
                passengerOverrideConfirmed = passengerOverrideConfirmed,
                onSelectMode = handleRequestDriverModeChange,
                onRequestPassengerConfirm = onRequirePassengerConfirm,
                onRelockPassengerMode = { viewModel.clearPassengerOverride() }
            )

            renderGeneralAccordion()
            renderRadarAccordion()
            renderLockoutsGarageAccordion()
            renderAudioAccordion()
            renderNavigationMapAccordion()
            renderHudGaugesTimingAccordion()
            renderCamerasWzSabreAccordion()
            renderRoadControlsAccordion()
            renderApiKeysAccordion()
            renderTripsStorageAccordion()
        }

        // Secondary Tools Shortcuts (AI Co-Pilot & gated Diagnostics)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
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
                    Text("Diagnostics", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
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
                Text("AI Co-Pilot", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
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

    if (showSetupWizardRerun) {
        FirstInstallSetupWizard(
            viewModel = viewModel,
            onOpenApiKeysSettings = {
                showSetupWizardRerun = false
                viewModel.requestExpandApiKeysSection()
            },
            onFinished = {
                showSetupWizardRerun = false
            }
        )
    }
}

/**
 * Top-level collapsed-by-default Settings accordion with smooth `animateContentSize()`,
 * rotating chevron indicator, 48dp+ tap header, and crisp 1-line live summary.
 */
@Composable
internal fun SettingsAccordionCard(
    title: String,
    summary: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    testTag: String,
    headerTestTag: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = RadarTheme.colors
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "settingsAccordionChevron"
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            width = colors.cardBorderWidth,
            color = if (expanded) colors.accent.copy(alpha = 0.55f) else colors.outline
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .testTag(testTag)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .clickable(role = Role.Button, onClick = onToggleExpanded)
                    .then(if (headerTestTag != null) Modifier.testTag(headerTestTag) else Modifier.testTag("${testTag}_header"))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.accentContainer,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = colors.onAccentContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.headerText,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("${testTag}_summary")
                    )
                }

                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = if (expanded) colors.accent else colors.textSecondary,
                    modifier = Modifier
                        .size(24.dp)
                        .rotate(chevronRotation)
                )
            }

            if (expanded) {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun SettingsRadarAccordion(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val quietText = if (settings.lowSpeedQuietMph > 0) "Quiet <${settings.lowSpeedQuietMph} mph" else "Quiet Off"
    val bsmText = if (settings.bsmFilterEnabled) "BSM Lvl ${settings.bsmSuppressionThreshold}" else "BSM Off"
    val autoLockoutText = if (settings.autoLockoutsEnabled) "Auto-Lockout On" else "Auto-Lockout Off"

    SettingsAccordionCard(
        title = "Radar & Quiet Ride",
        summary = "$quietText • $bsmText • $autoLockoutText",
        icon = Icons.Default.Radar,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        testTag = "settings_accordion_radar"
    ) {
        SettingsRadarQuietRideContent(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }
}

@Composable
private fun SettingsAudioAccordion(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val ttsText = if (settings.ttsEnabled) "TTS On" else "TTS Off"
    val duckingText = if (settings.audioDuckingEnabled) "Ducking On" else "Ducking Off"
    val tonesText = if (settings.alertTonesEnabled) "Tones On" else "Tones Off"

    SettingsAccordionCard(
        title = "Audio & Voice",
        summary = "$ttsText • $duckingText • $tonesText",
        icon = Icons.Default.RecordVoiceOver,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        testTag = "settings_accordion_audio"
    ) {
        SettingsAudioVoiceContent(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }
}

@Composable
private fun SettingsNavigationMapAccordion(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tomTomKeyRevision by RadarAppState.tomTomKeyRevision.collectAsStateWithLifecycle()
    val hasTomTomKey = remember(tomTomKeyRevision) {
        com.example.service.MapsConfig.hasConfiguredTomTomKey()
    }
    val normalizedTheme = settings.mapViewTheme.normalizedForTomTom()
    val mapLabel = if (!hasTomTomKey && normalizedTheme == MapViewTheme.SATELLITE) {
        "Street"
    } else {
        normalizedTheme.shortLabel
    }
    val zoomSummary = if (settings.speedAutoZoomEnabled) {
        "Zoom: ${settings.highwayFollowZoomMode.shortLabel}"
    } else {
        "Zoom: Manual"
    }
    val routingSummary = when {
        uiPolicy.isEnthusiastMode && settings.twistyRouteEnabled -> "Driver's Route"
        settings.showTrafficLayer -> "Traffic On"
        else -> "Traffic Off"
    }

    SettingsAccordionCard(
        title = "Navigation & Map",
        summary = "$mapLabel • $zoomSummary • $routingSummary",
        icon = Icons.Default.Map,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        testTag = "settings_accordion_navigation_map",
        modifier = modifier
    ) {
        SettingsNavigationAndMapContent(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }
}

@Composable
private fun SettingsHudGaugesTimingAccordion(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val topHudFontScale by viewModel.topHudFontScale.collectAsStateWithLifecycle()
    val summary = formatHudGaugesTimingAccordionSummary(
        topHudFontLabel = TopHudFontScale.fromScale(topHudFontScale).label,
        upcomingStepsCount = settings.clampedCockpitUpcomingStepsCount,
        showAltitudeInStatusPill = settings.showAltitudeInStatusPill,
        isStandardMode = uiPolicy.isStandardMode,
        telemetrySlotLabel = settings.telemetrySlotMode.shortLabel
    )

    SettingsAccordionCard(
        title = "HUD, Gauges & Timing",
        summary = summary,
        icon = Icons.Default.Speed,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        testTag = "settings_accordion_hud_gauges_timing",
        modifier = modifier
    ) {
        SettingsHudGaugesTimingContent(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }
}

@Composable
private fun SettingsCamerasWzSabreAccordion(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dbStatus by viewModel.trafficCameraDbStatus.collectAsStateWithLifecycle()
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val sabreIpc by viewModel.sabreIpcDiagnostics.collectAsStateWithLifecycle()
    val summary = formatCamerasWzSabreAccordionSummary(
        speedCameraCount = dbStatus.speedCameraCount,
        redLightCameraCount = dbStatus.redLightCameraCount,
        wazeEnabledCount = settings.wazeAlertFilters.enabledCategoryCount,
        wazeTotalCount = WazeAlertFilterConfig.TOTAL_CATEGORY_COUNT,
        sabreHandshakeConfirmed = sabreStatus == SabreStatus.PLUGIN_ACTIVE || sabreIpc.handshakeConfirmed,
        sabreHasError = sabreStatus == SabreStatus.ERROR ||
            !sabreIpc.lastErrorMessage.isNullOrBlank() ||
            sabreIpc.consecutiveFetchTimeouts > 0
    )

    SettingsAccordionCard(
        title = "Cameras & WzSabre",
        summary = summary,
        icon = Icons.Default.CameraAlt,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        testTag = "settings_accordion_cameras_wzsabre",
        modifier = modifier
    ) {
        SettingsCamerasAndWzSabreContent(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }
}

@Composable
private fun SettingsRoadControlsAccordion(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val syncState by viewModel.roadControlCacheSyncState.collectAsStateWithLifecycle()
    val summary = formatRoadControlsAccordionSummary(
        showRoadControlsEnabled = settings.showRoadControlsEnabled,
        syncState = syncState
    )

    SettingsAccordionCard(
        title = "Road Controls",
        summary = summary,
        icon = Icons.Default.Traffic,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        testTag = "settings_accordion_road_controls",
        modifier = modifier
    ) {
        SettingsRoadControlsContent(
            viewModel = viewModel,
            settings = settings,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
    }
}

@Composable
private fun SettingsApiKeysAccordion(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val vaultState by viewModel.apiKeyVaultState.collectAsStateWithLifecycle()
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val sabreIpc by viewModel.sabreIpcDiagnostics.collectAsStateWithLifecycle()
    val tomTomHealth by viewModel.tomTomApiHealth.collectAsStateWithLifecycle()

    val tomTomText = when {
        tomTomHealth.status == TomTomHealthStatus.KEY_ERROR -> "TomTom Err"
        vaultState.hasEffectiveTomTomKey -> "TomTom OK"
        else -> "TomTom Free"
    }
    val geminiText = when {
        vaultState.geminiVerification.state == ApiKeyVerificationState.VALID -> "Gemini OK"
        vaultState.hasEffectiveGeminiKey -> "Gemini Saved"
        else -> "Gemini None"
    }
    val sabreText = when {
        sabreStatus == SabreStatus.PLUGIN_ACTIVE || sabreIpc.handshakeConfirmed -> "WzSabre OK"
        sabreStatus == SabreStatus.ERROR || sabreIpc.consecutiveFetchTimeouts > 0 -> "WzSabre Err"
        else -> "WzSabre Off"
    }

    SettingsAccordionCard(
        title = "API Keys & Services",
        summary = "$tomTomText • $geminiText • $sabreText",
        icon = Icons.Default.Key,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        testTag = "section_api_keys",
        headerTestTag = "settings_api_keys_header",
        modifier = modifier
    ) {
        SettingsApiKeysContent(
            viewModel = viewModel,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        SettingsSystemApiHealthRow(
            viewModel = viewModel,
            settings = settings,
            onOpenDiagnostics = onOpenDiagnostics,
            diagnosticsUnlocked = settings.diagnosticsUnlocked,
            embeddedInAccordion = true
        )
    }
}

@Composable
private fun SettingsTripsStorageAccordion(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val cacheStats by viewModel.mapTileCacheStats.collectAsStateWithLifecycle()
    val breadcrumbsText = if (settings.showBreadcrumbs7Day) "Breadcrumbs On" else "Breadcrumbs Off"

    SettingsAccordionCard(
        title = "Trips & Storage",
        summary = "${cacheStats.formattedUsedMb()} Cache • $breadcrumbsText",
        icon = Icons.Default.Storage,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        testTag = "settings_accordion_trips_storage"
    ) {
        SettingsTripsAndStorageContent(
            viewModel = viewModel,
            settings = settings,
            uiPolicy = uiPolicy,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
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
 * Motion-gated Driver Mode selector card placed directly beside/below [SettingsActiveVehicleSummaryCard].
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
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            modifier = modifier.heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = mode.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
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
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            modifier = modifier.heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = if (isMotionLocked) Icons.Default.Lock else icon,
                contentDescription = null,
                tint = if (isMotionLocked) colors.warningAccent else colors.textSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = mode.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
