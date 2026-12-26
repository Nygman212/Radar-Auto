package com.example.phone

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.CarHardwareChannel
import com.example.auto.CarHardwareChannelSnapshot
import com.example.auto.CarHardwareChannelStatus
import com.example.auto.CarHardwareSnoopLogger
import com.example.service.ClusterPacketMirrorBus
import com.example.service.ClusterPacketMirrorSnapshot
import com.example.service.CrashRingBuffer
import com.example.service.CrashRingEntry
import com.example.service.DiagnosticBundleExporter
import com.example.service.DiagnosticExportMode
import com.example.service.LoopDetectorProfile
import com.example.service.LoopParseOutcome
import com.example.service.MapTileCacheManager
import com.example.service.ReplayBogeyPreset
import com.example.service.SelfModeDriveReplayEngine
import com.example.service.SelfModeReplayState
import com.example.service.SessionGeospatialExporter.SessionExportStorageStats
import com.example.service.TelemetryLogStorageStats
import com.example.uniden.BinderSafeClipboard
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.AiModelOverrides
import com.example.state.AircraftTarget
import com.example.state.BanditModePreferences
import com.example.state.EnforcementRiskState
import com.example.state.PollingModeState
import com.example.state.RadarAppState
import com.example.state.TelemetryStats
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.LaserCrimsonDim
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarAmberDim
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.uniden.BleHexPacketEntry
import com.example.uniden.BlePacketDirection
import com.example.uniden.BlePacketLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DiagnosticsPacketFilter(val label: String) {
    ALL("All"),
    RX("RX Only"),
    TX("TX Cmds"),
    UNMAPPED("Unmapped / Missed"),
    GATT("GATT Events")
}

@Composable
fun DiagnosticsScreen(
    viewModel: RadarHudViewModel,
    onNavigateBack: () -> Unit,
    onOpenMapCamerasSettings: () -> Unit = onNavigateBack,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onNavigateBack)

    val entries by viewModel.bleHexPackets.collectAsStateWithLifecycle()
    val isPaused by viewModel.bleHexPaused.collectAsStateWithLifecycle()
    val totalCaptured by viewModel.bleTotalPacketsCaptured.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val telemetryStats by viewModel.telemetryStats.collectAsStateWithLifecycle()
    val isScanningBle by viewModel.isScanningBle.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val pollingMode by viewModel.pollingModeState.collectAsStateWithLifecycle()
    val unidenAutomation by viewModel.unidenAutomation.collectAsStateWithLifecycle()
    val enforcementRisk by viewModel.enforcementRisk.collectAsStateWithLifecycle()
    val aircraftTargets by viewModel.aircraftTargets.collectAsStateWithLifecycle()
    val sabreIpc by viewModel.sabreIpcDiagnostics.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val driverMode by viewModel.driverMode.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val carSessionActive by viewModel.carSessionActive.collectAsStateWithLifecycle()
    val carWasConnectedInSession by viewModel.carWasConnectedInSession.collectAsStateWithLifecycle()
    val aaViewportDiagnostics by viewModel.aaViewportDiagnostics.collectAsStateWithLifecycle()
    val activeVehicleProfile by viewModel.activeVehicleProfile.collectAsStateWithLifecycle()
    val connectedVehicleIdentity by viewModel.connectedVehicleIdentity.collectAsStateWithLifecycle()
    val activeDestination by viewModel.activeDestination.collectAsStateWithLifecycle()
    val navStepPreview by viewModel.navStepPreview.collectAsStateWithLifecycle()
    val activeTrip by viewModel.activeTrip.collectAsStateWithLifecycle()
    val currentLocation by viewModel.currentLocation.collectAsStateWithLifecycle()
    val telemetryGaugeState by viewModel.telemetryGaugeState.collectAsStateWithLifecycle()
    val telemetryLogStorageStats by viewModel.telemetryLogStorageStats.collectAsStateWithLifecycle()
    val tomTomApiHealth by viewModel.tomTomApiHealth.collectAsStateWithLifecycle()
    val aiTriageHealth by viewModel.aiTriageHealth.collectAsStateWithLifecycle()
    val aiCopilotModelId by viewModel.aiCopilotModelId.collectAsStateWithLifecycle()
    val aiTaggingModelId by viewModel.aiTaggingModelId.collectAsStateWithLifecycle()
    val banditPreferences by viewModel.banditModePreferences.collectAsStateWithLifecycle()
    val playCompliantAaLayoutEnabled by viewModel.playCompliantAaLayoutEnabled.collectAsStateWithLifecycle()
    val mapTileCacheStats by MapTileCacheManager.stats.collectAsStateWithLifecycle()
    val replayState by SelfModeDriveReplayEngine.state.collectAsStateWithLifecycle()
    val clusterPacketMirror by ClusterPacketMirrorBus.latestPacket.collectAsStateWithLifecycle()
    val crashRingEntries by CrashRingBuffer.entries.collectAsStateWithLifecycle()
    val bleVerboseRawDebug by viewModel.bleVerboseRawDebug.collectAsStateWithLifecycle()
    val bleBufferUsedBytes by viewModel.bleBufferUsedBytes.collectAsStateWithLifecycle()
    val sessionExportStorageStats by viewModel.sessionExportStorageStats.collectAsStateWithLifecycle()
    val apiKeyVaultState by viewModel.apiKeyVaultState.collectAsStateWithLifecycle()
    val trafficCameraDbStatus by viewModel.trafficCameraDbStatus.collectAsStateWithLifecycle()
    val trafficCameras by viewModel.trafficCameras.collectAsStateWithLifecycle()
    val osmSyncLogStats by viewModel.osmCameraSyncLogStats.collectAsStateWithLifecycle()
    val carHardwareSnoopEnabled by viewModel.carHardwareSnoopEnabled.collectAsStateWithLifecycle()
    val carHardwareSnoopBufferUsedBytes by viewModel.carHardwareSnoopBufferUsedBytes.collectAsStateWithLifecycle()
    val carHardwareSnoopChannelStates by viewModel.carHardwareSnoopChannelStates.collectAsStateWithLifecycle()
    val diagnosticExportSanitized by viewModel.diagnosticExportSanitized.collectAsStateWithLifecycle()
    val diagnosticBundleExportState by viewModel.diagnosticBundleExportState.collectAsStateWithLifecycle()

    val context = LocalContext.current
    var exportStatusMessage by remember { mutableStateOf<String?>(null) }
    var bleExportStatusMessage by remember { mutableStateOf<String?>(null) }
    var osmSyncLogFeedback by remember { mutableStateOf<String?>(null) }
    var osmSyncLogFeedbackIsError by remember { mutableStateOf(false) }
    var carHardwareSnoopFeedback by remember { mutableStateOf<String?>(null) }
    var carHardwareSnoopFeedbackIsError by remember { mutableStateOf(false) }
    var isSharingCarHardwareSnoop by remember { mutableStateOf(false) }
    var manualRefreshTick by remember { mutableIntStateOf(0) }
    var pendingDiagnosticExportMode by remember {
        mutableStateOf(DiagnosticExportMode.fromSanitizedFlag(diagnosticExportSanitized))
    }

    // One-shot refresh on screen entry (zero background polling loops)
    LaunchedEffect(Unit) {
        viewModel.refreshDiagnosticsSnapshot()
    }

    val unmappedCount = remember(entries) { entries.count { !it.isParserMatch } }
    val systemSnapshot = remember(
        manualRefreshTick,
        permissions,
        carSessionActive,
        carWasConnectedInSession,
        aaViewportDiagnostics,
        activeVehicleProfile,
        connectedVehicleIdentity,
        settings,
        driverMode,
        activeDestination,
        navStepPreview,
        activeTrip,
        currentLocation,
        telemetryGaugeState,
        telemetryLogStorageStats,
        tomTomApiHealth,
        aiTriageHealth,
        mapTileCacheStats,
        unidenState,
        telemetryStats,
        totalCaptured,
        unmappedCount,
        unidenAutomation,
        pollingMode,
        sabreIpc,
        aiCopilotModelId,
        aiTaggingModelId,
        apiKeyVaultState,
        trafficCameraDbStatus,
        osmSyncLogStats
    ) {
        buildDiagnosticsSystemSnapshot(
            context = context,
            permissions = permissions,
            carSessionActive = carSessionActive,
            carWasConnectedInSession = carWasConnectedInSession,
            autoSurfaceWidthPx = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceWidthPx ?: 0,
            autoSurfaceHeightPx = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceHeightPx ?: 0,
            autoSurfaceDpi = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceDpi ?: 0,
            activeVehicleProfile = activeVehicleProfile,
            connectedVehicleIdentity = connectedVehicleIdentity,
            settings = settings,
            driverMode = driverMode,
            activeDestination = activeDestination,
            navStepPreview = navStepPreview,
            activeTrip = activeTrip,
            currentLocation = currentLocation,
            telemetryGaugeState = telemetryGaugeState,
            telemetryLogStorageStats = telemetryLogStorageStats,
            tomTomApiHealth = tomTomApiHealth,
            aiTriageHealth = aiTriageHealth,
            mapTileCacheStats = mapTileCacheStats,
            trafficCameraDbStatus = trafficCameraDbStatus,
            unidenState = unidenState,
            detectorCapabilities = detectorCapabilities,
            telemetryStats = telemetryStats,
            totalBlePacketsCaptured = totalCaptured,
            unmappedBlePacketsCount = unmappedCount,
            unidenAutomation = unidenAutomation,
            pollingMode = pollingMode,
            sabreIpc = sabreIpc,
            aiCopilotModelId = aiCopilotModelId,
            aiTaggingModelId = aiTaggingModelId,
            aaViewportSnapshot = aaViewportDiagnostics
        )
    }

    val diagnosticZipExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val freshSnapshot = buildDiagnosticsSystemSnapshot(
            context = context,
            permissions = permissions,
            carSessionActive = carSessionActive,
            carWasConnectedInSession = carWasConnectedInSession,
            autoSurfaceWidthPx = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceWidthPx ?: 0,
            autoSurfaceHeightPx = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceHeightPx ?: 0,
            autoSurfaceDpi = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceDpi ?: 0,
            activeVehicleProfile = activeVehicleProfile,
            connectedVehicleIdentity = connectedVehicleIdentity,
            settings = settings,
            driverMode = driverMode,
            activeDestination = activeDestination,
            navStepPreview = navStepPreview,
            activeTrip = activeTrip,
            currentLocation = currentLocation,
            telemetryGaugeState = telemetryGaugeState,
            telemetryLogStorageStats = telemetryLogStorageStats,
            tomTomApiHealth = tomTomApiHealth,
            aiTriageHealth = aiTriageHealth,
            mapTileCacheStats = mapTileCacheStats,
            trafficCameraDbStatus = trafficCameraDbStatus,
            unidenState = unidenState,
            detectorCapabilities = detectorCapabilities,
            telemetryStats = telemetryStats,
            totalBlePacketsCaptured = totalCaptured,
            unmappedBlePacketsCount = unmappedCount,
            unidenAutomation = unidenAutomation,
            pollingMode = pollingMode,
            sabreIpc = sabreIpc,
            aiCopilotModelId = aiCopilotModelId,
            aiTaggingModelId = aiTaggingModelId,
            aaViewportSnapshot = aaViewportDiagnostics
        )
        viewModel.exportDiagnosticZipToSafUri(
            uri = uri,
            mode = pendingDiagnosticExportMode,
            systemSnapshotText = freshSnapshot.formatFullSystemSnapshotReport()
        )
    }

    DiagnosticsContent(
        entries = entries,
        totalCaptured = totalCaptured,
        isPaused = isPaused,
        unidenState = unidenState,
        connectedModelName = (unidenState as? UnidenConnectionState.Connected)?.let { connected ->
            detectorCapabilities.modelName.takeIf { it.isNotBlank() }?.let { base ->
                UnidenDetectorModel.displayModelName(base, connected.deviceName)
            }
        },
        connectedShortName = (unidenState as? UnidenConnectionState.Connected)?.let { connected ->
            detectorCapabilities.shortName.takeIf { it.isNotBlank() }?.let { base ->
                UnidenDetectorModel.displayShortCode(base, connected.deviceName)
            }
        },
        telemetryStats = telemetryStats,
        isScanningBle = isScanningBle,
        r8Muted = r8Muted,
        onNavigateBack = onNavigateBack,
        onTogglePause = { viewModel.toggleBleHexPause() },
        verboseRawBleEnabled = bleVerboseRawDebug,
        onToggleVerboseRawBle = { viewModel.toggleBleVerboseRawDebug() },
        onClear = { viewModel.clearBleHexPackets() },
        onExportText = { viewModel.exportBleHexReport() },
        onSendMuteTx = { viewModel.toggleMuteR8() },
        onSendMarkTx = { viewModel.sendUserMarkR8() },
        onToggleScanBle = {
            if (isScanningBle) viewModel.stopBleScan() else viewModel.startBleScan()
        },
        modifier = modifier,
        diagnosticsMenuActive = settings.diagnosticsUnlocked,
        onToggleDiagnosticsMenuActive = { active ->
            viewModel.setDiagnosticsUnlocked(active)
        },
        systemSnapshot = systemSnapshot,
        onRefreshSnapshot = {
            viewModel.refreshDiagnosticsSnapshot()
            manualRefreshTick++
        },
        initialBleConsoleExpanded = false,
        initialSabreTraceExpanded = false,
        pollingMode = pollingMode,
        unidenAutomation = unidenAutomation,
        enforcementRisk = enforcementRisk,
        aircraftTargets = aircraftTargets,
        sabreIpc = sabreIpc,
        sabreCustomOverridesActive = settings.sabrePollingIntervalSec != 20 || !settings.adaptivePollingEnabled,
        onTestSabreIpc = { viewModel.testSabreConnection() },
        onLaunchSabrePlugin = { viewModel.launchSabrePlugin(context) },
        onWakeSabreAltStartup = { viewModel.wakeSabreAltStartup(context) },
        onClearSabreIpc = { viewModel.clearSabreIpcLog() },
        onExportSabreIpcText = { viewModel.formatSabreDiagnosticsReport() },
        exportStatusMessage = exportStatusMessage,
        sessionExportStorageStats = sessionExportStorageStats,
        onExportSessionGpx = {
            exportStatusMessage = "Building 24h GPX 1.1 export..."
            viewModel.exportSessionGpx(context) { result ->
                viewModel.refreshSessionExportStorageStats()
                exportStatusMessage = result.fold(
                    onSuccess = { it },
                    onFailure = { "GPX export failed: ${it.localizedMessage ?: "unknown error"}" }
                )
            }
        },
        onExportSessionGeoJson = {
            exportStatusMessage = "Building 24h GeoJSON export..."
            viewModel.exportSessionGeoJson(context) { result ->
                viewModel.refreshSessionExportStorageStats()
                exportStatusMessage = result.fold(
                    onSuccess = { it },
                    onFailure = { "GeoJSON export failed: ${it.localizedMessage ?: "unknown error"}" }
                )
            }
        },
        onClearSessionExportsAndBreadcrumbs = {
            exportStatusMessage = "Clearing session exports & breadcrumbs..."
            viewModel.clearSessionExportsAndBreadcrumbs { result ->
                exportStatusMessage = result.fold(
                    onSuccess = { it },
                    onFailure = { "Clear failed: ${it.localizedMessage ?: "unknown error"}" }
                )
            }
        },
        bleBufferUsedBytes = bleBufferUsedBytes,
        bleExportStatusMessage = bleExportStatusMessage,
        onShareBleHexLog = {
            viewModel.shareBleHexLog(context) { result ->
                bleExportStatusMessage = result.fold(
                    onSuccess = { it },
                    onFailure = { err ->
                        "BLE export failed: ${err.localizedMessage ?: "unknown error"}"
                    }
                )
            }
        },
        telemetryLogStorageStats = telemetryLogStorageStats,
        telemetryLogExportCard = {
            TelemetryLogExportPanel(
                viewModel = viewModel,
                testTagPrefix = "diagnostics_telemetry_log",
                wrapInCard = false
            )
        },
        onOpenMapCamerasSettings = onOpenMapCamerasSettings,
        replayState = replayState,
        clusterPacketMirror = clusterPacketMirror,
        crashRingEntries = crashRingEntries,
        onStartReplay = { SelfModeDriveReplayEngine.startReplay() },
        onStopReplay = { SelfModeDriveReplayEngine.stopReplay() },
        onToggleFreeDriveReplay = { SelfModeDriveReplayEngine.toggleFreeDrive() },
        onTriggerRapidTurnsReplay = { SelfModeDriveReplayEngine.triggerRapidCompoundTurns() },
        onTriggerBriefRerouteReplay = { SelfModeDriveReplayEngine.triggerBriefReroute() },
        onTriggerGpsDropoutReplay = { SelfModeDriveReplayEngine.triggerTransverseGpsDropout() },
        onSelectBogeyPresetReplay = { preset -> SelfModeDriveReplayEngine.applyBogeyPreset(preset) },
        onToggleOpenHeadunitLoop = { SelfModeDriveReplayEngine.toggleOpenHeadunitLoop() },
        onSelectLoopDetectorProfile = { profile -> SelfModeDriveReplayEngine.setLoopDetectorProfile(profile) },
        onImportLoopScriptJson = { rawJson -> SelfModeDriveReplayEngine.importLoopScriptJson(rawJson) },
        onResetLoopScriptToDefault = { SelfModeDriveReplayEngine.resetLoopScriptToDefault() },
        onSetLoopActionEnabled = { actionId, enabled -> SelfModeDriveReplayEngine.setLoopActionEnabled(actionId, enabled) },
        onSkipToNextBeat = { SelfModeDriveReplayEngine.skipToNextBeat() },
        supportsUserMark = detectorCapabilities.supportsUserMark,
        onExportCrashLogText = {
            com.example.service.ApiKeyVault.redactSecrets(
                CrashRingBuffer.formatCrashLogReport(crashRingEntries)
            )
        },
        onClearCrashLog = { CrashRingBuffer.clear() },
        aiCopilotModelId = aiCopilotModelId,
        aiTaggingModelId = aiTaggingModelId,
        onSelectAiCopilotModel = { viewModel.setAiCopilotModelId(it) },
        onSelectAiTaggingModel = { viewModel.setAiTaggingModelId(it) },
        onResetAiModels = { viewModel.resetAiModelOverridesToDefaults() },
        banditPreferences = banditPreferences,
        onToggleBanditMode = { viewModel.setBanditModeEnabled(it) },
        onToggleBanditCarAvatar = { viewModel.setBanditCarAvatarEnabled(it) },
        onToggleBanditAlertFlashes = { viewModel.setBanditAlertFlashesEnabled(it) },
        onToggleBanditVoicePrompts = { viewModel.setBanditVoicePromptsEnabled(it) },
        onToggleBanditRogerBeep = { viewModel.setBanditRogerBeepEnabled(it) },
        onTestCbAudio = { viewModel.testCbAudio() },
        isTestCbAudioEnabled = banditPreferences.banditModeEnabled &&
            banditPreferences.banditVoicePromptsEnabled &&
            settings.ttsEnabled,
        playCompliantAaLayoutEnabled = playCompliantAaLayoutEnabled,
        onTogglePlayCompliantAaLayout = { viewModel.setPlayCompliantAaLayoutEnabled(it) },
        trafficCameraDbStatus = trafficCameraDbStatus,
        cachedCameraCount = trafficCameras.size,
        cameraDownloadRadiusMi = settings.clampedCameraDownloadRadiusMi,
        cameraWeeklyWifiAutoRefreshEnabled = settings.cameraWeeklyWifiAutoRefreshEnabled,
        overpassEndpointUrl = settings.overpassEndpointUrl,
        hasOverpassApiKey = apiKeyVaultState.hasInAppOverpassKey,
        overpassApiKeyMasked = apiKeyVaultState.overpassKeyMasked,
        onSelectCameraRadiusMi = { viewModel.setCameraDownloadRadiusMi(it) },
        onToggleCameraWeeklyWifi = { viewModel.setCameraWeeklyWifiAutoRefreshEnabled(it) },
        onSyncCamerasNow = { viewModel.refreshRegionalCamerasNow() },
        onClearCachedCameras = { viewModel.clearCachedTrafficCameras() },
        onSaveOverpassEndpointUrl = { viewModel.setOverpassEndpointUrl(it) },
        onResetOverpassEndpointUrl = { viewModel.resetOverpassEndpointUrl() },
        onSaveOverpassApiKey = { viewModel.setOverpassApiKey(it) },
        onClearOverpassApiKey = { viewModel.clearOverpassApiKey() },
        osmSyncLogStats = osmSyncLogStats,
        osmSyncLogFeedback = osmSyncLogFeedback,
        osmSyncLogFeedbackIsError = osmSyncLogFeedbackIsError,
        onExportOsmSyncLog = {
            viewModel.shareOsmCameraSyncLog(context) { result ->
                result.fold(
                    onSuccess = { msg ->
                        osmSyncLogFeedbackIsError = false
                        osmSyncLogFeedback = msg
                    },
                    onFailure = { err ->
                        osmSyncLogFeedbackIsError = true
                        osmSyncLogFeedback = "Sync log export failed: ${err.localizedMessage ?: "unknown error"}"
                    }
                )
            }
        },
        onDeleteOsmSyncLog = {
            viewModel.clearOsmCameraSyncLog { result ->
                result.fold(
                    onSuccess = { msg ->
                        osmSyncLogFeedbackIsError = false
                        osmSyncLogFeedback = msg
                    },
                    onFailure = { err ->
                        osmSyncLogFeedbackIsError = true
                        osmSyncLogFeedback = "Delete log failed: ${err.localizedMessage ?: "unknown error"}"
                    }
                )
            }
        },
        carHardwareSnoopEnabled = carHardwareSnoopEnabled,
        carHardwareSnoopBufferUsedBytes = carHardwareSnoopBufferUsedBytes,
        carHardwareSnoopChannelStates = carHardwareSnoopChannelStates,
        carHardwareSnoopFeedback = carHardwareSnoopFeedback,
        carHardwareSnoopFeedbackIsError = carHardwareSnoopFeedbackIsError,
        isSharingCarHardwareSnoop = isSharingCarHardwareSnoop,
        onToggleCarHardwareSnoop = { enabled ->
            carHardwareSnoopFeedback = null
            carHardwareSnoopFeedbackIsError = false
            viewModel.setCarHardwareSnoopEnabled(enabled)
        },
        onShareCarHardwareSnoopLog = {
            if (!isSharingCarHardwareSnoop) {
                isSharingCarHardwareSnoop = true
                carHardwareSnoopFeedbackIsError = false
                carHardwareSnoopFeedback = "Streaming CarHardware snoop log..."
                viewModel.shareCarHardwareSnoopLog(context) { result ->
                    isSharingCarHardwareSnoop = false
                    result.fold(
                        onSuccess = { msg ->
                            carHardwareSnoopFeedbackIsError = false
                            carHardwareSnoopFeedback = msg
                        },
                        onFailure = { err ->
                            carHardwareSnoopFeedbackIsError = true
                            carHardwareSnoopFeedback =
                                "Snoop export failed: ${err.localizedMessage ?: "unknown error"}"
                        }
                    )
                }
            }
        },
        onClearCarHardwareSnoopLog = {
            viewModel.clearCarHardwareSnoopLog { result ->
                result.fold(
                    onSuccess = { msg ->
                        carHardwareSnoopFeedbackIsError = false
                        carHardwareSnoopFeedback = msg
                    },
                    onFailure = { err ->
                        carHardwareSnoopFeedbackIsError = true
                        carHardwareSnoopFeedback =
                            "Clear snoop log failed: ${err.localizedMessage ?: "unknown error"}"
                    }
                )
            }
        },
        diagnosticExportSanitized = diagnosticExportSanitized,
        diagnosticBundleExportState = diagnosticBundleExportState,
        onSelectDiagnosticExportSanitized = { sanitized ->
            viewModel.setDiagnosticExportSanitized(sanitized)
        },
        onExportDiagnosticZip = {
            if (!diagnosticBundleExportState.isExporting) {
                val mode = DiagnosticExportMode.fromSanitizedFlag(diagnosticExportSanitized)
                pendingDiagnosticExportMode = mode
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_TITLE, DiagnosticBundleExporter.buildExportFilename(mode))
                }
                diagnosticZipExportLauncher.launch(intent)
            }
        },
        aaViewportDiagnostics = aaViewportDiagnostics
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsContent(
    entries: List<BleHexPacketEntry>,
    totalCaptured: Long,
    isPaused: Boolean,
    unidenState: UnidenConnectionState,
    telemetryStats: TelemetryStats,
    isScanningBle: Boolean,
    r8Muted: Boolean,
    onNavigateBack: () -> Unit,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
    onExportText: () -> String,
    onSendMuteTx: () -> Unit,
    onSendMarkTx: () -> Unit,
    onToggleScanBle: () -> Unit,
    modifier: Modifier = Modifier,
    diagnosticsMenuActive: Boolean = true,
    onToggleDiagnosticsMenuActive: (Boolean) -> Unit = {},
    systemSnapshot: DiagnosticsSystemSnapshot? = null,
    onRefreshSnapshot: () -> Unit = {},
    initialBleConsoleExpanded: Boolean = false,
    initialSabreTraceExpanded: Boolean = false,
    pollingMode: PollingModeState = PollingModeState(),
    unidenAutomation: UnidenAutomationState = UnidenAutomationState(),
    connectedModelName: String? = null,
    connectedShortName: String? = null,
    enforcementRisk: EnforcementRiskState = EnforcementRiskState(),
    aircraftTargets: List<AircraftTarget> = emptyList(),
    sabreIpc: RadarAppState.SabreIpcDiagnostics = RadarAppState.SabreIpcDiagnostics(),
    sabreCustomOverridesActive: Boolean = false,
    onTestSabreIpc: () -> Unit = {},
    onLaunchSabrePlugin: () -> Unit = {},
    onWakeSabreAltStartup: () -> Unit = {},
    onClearSabreIpc: () -> Unit = {},
    onExportSabreIpcText: () -> String = { sabreIpc.formatDiagnosticsReport(com.example.BuildConfig.APPLICATION_ID) },
    exportStatusMessage: String? = null,
    onExportSessionGpx: () -> Unit = {},
    onExportSessionGeoJson: () -> Unit = {},
    telemetryLogStorageStats: TelemetryLogStorageStats = TelemetryLogStorageStats(),
    telemetryLogExportCard: @Composable () -> Unit = {},
    replayState: SelfModeReplayState = SelfModeReplayState(),
    clusterPacketMirror: ClusterPacketMirrorSnapshot = ClusterPacketMirrorSnapshot(),
    crashRingEntries: List<CrashRingEntry> = emptyList(),
    onStartReplay: () -> Unit = { SelfModeDriveReplayEngine.startReplay() },
    onStopReplay: () -> Unit = { SelfModeDriveReplayEngine.stopReplay() },
    onToggleFreeDriveReplay: () -> Unit = { SelfModeDriveReplayEngine.toggleFreeDrive() },
    onTriggerRapidTurnsReplay: () -> Unit = { SelfModeDriveReplayEngine.triggerRapidCompoundTurns() },
    onTriggerBriefRerouteReplay: () -> Unit = { SelfModeDriveReplayEngine.triggerBriefReroute() },
    onTriggerGpsDropoutReplay: () -> Unit = { SelfModeDriveReplayEngine.triggerTransverseGpsDropout() },
    onSelectBogeyPresetReplay: (ReplayBogeyPreset) -> Unit = { SelfModeDriveReplayEngine.applyBogeyPreset(it) },
    onToggleOpenHeadunitLoop: () -> Unit = { SelfModeDriveReplayEngine.toggleOpenHeadunitLoop() },
    onSelectLoopDetectorProfile: (LoopDetectorProfile) -> Unit = { SelfModeDriveReplayEngine.setLoopDetectorProfile(it) },
    onImportLoopScriptJson: (String) -> LoopParseOutcome = { SelfModeDriveReplayEngine.importLoopScriptJson(it) },
    onResetLoopScriptToDefault: () -> Unit = { SelfModeDriveReplayEngine.resetLoopScriptToDefault() },
    onSetLoopActionEnabled: (String, Boolean) -> Unit = { id, enabled ->
        SelfModeDriveReplayEngine.setLoopActionEnabled(id, enabled)
    },
    onSkipToNextBeat: () -> Unit = { SelfModeDriveReplayEngine.skipToNextBeat() },
    supportsUserMark: Boolean = true,
    onExportCrashLogText: () -> String = { CrashRingBuffer.formatCrashLogReport(crashRingEntries) },
    onClearCrashLog: () -> Unit = { CrashRingBuffer.clear() },
    aiCopilotModelId: String = AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID,
    aiTaggingModelId: String = AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID,
    onSelectAiCopilotModel: (String) -> Unit = {},
    onSelectAiTaggingModel: (String) -> Unit = {},
    onResetAiModels: () -> Unit = {},
    banditPreferences: BanditModePreferences = BanditModePreferences(),
    onToggleBanditMode: (Boolean) -> Unit = {},
    onToggleBanditCarAvatar: (Boolean) -> Unit = {},
    onToggleBanditAlertFlashes: (Boolean) -> Unit = {},
    onToggleBanditVoicePrompts: (Boolean) -> Unit = {},
    onToggleBanditRogerBeep: (Boolean) -> Unit = {},
    onTestCbAudio: (() -> Unit)? = {},
    isTestCbAudioEnabled: Boolean = banditPreferences.banditModeEnabled &&
        banditPreferences.banditVoicePromptsEnabled,
    playCompliantAaLayoutEnabled: Boolean = false,
    onTogglePlayCompliantAaLayout: (Boolean) -> Unit = {},
    verboseRawBleEnabled: Boolean = false,
    onToggleVerboseRawBle: () -> Unit = {},
    sessionExportStorageStats: SessionExportStorageStats = SessionExportStorageStats(),
    onClearSessionExportsAndBreadcrumbs: () -> Unit = {},
    bleBufferUsedBytes: Long = 0L,
    bleExportStatusMessage: String? = null,
    onShareBleHexLog: () -> Unit = {},
    trafficCameraDbStatus: com.example.state.TrafficCameraDbStatus = RadarAppState.trafficCameraDbStatus.value,
    cachedCameraCount: Int = trafficCameraDbStatus.totalCameraCount,
    cameraDownloadRadiusMi: Int = trafficCameraDbStatus.cameraDownloadRadiusMi,
    cameraWeeklyWifiAutoRefreshEnabled: Boolean = trafficCameraDbStatus.cameraWeeklyWifiAutoRefreshEnabled,
    overpassEndpointUrl: String = RadarAppState.settings.value.overpassEndpointUrl,
    hasOverpassApiKey: Boolean = com.example.service.ApiKeyVault.state.value.hasInAppOverpassKey,
    overpassApiKeyMasked: String = com.example.service.ApiKeyVault.state.value.overpassKeyMasked,
    onSelectCameraRadiusMi: (Int) -> Unit = {},
    onToggleCameraWeeklyWifi: (Boolean) -> Unit = {},
    onSyncCamerasNow: () -> Unit = {},
    onClearCachedCameras: () -> Unit = {},
    onSaveOverpassEndpointUrl: (String) -> Result<String> = { Result.success(it.trim()) },
    onResetOverpassEndpointUrl: () -> Unit = {},
    onSaveOverpassApiKey: (String) -> Boolean = { false },
    onClearOverpassApiKey: () -> Boolean = { false },
    osmSyncLogStats: com.example.service.OsmCameraSyncLogStats = com.example.service.OsmCameraSyncLogger.stats.value,
    osmSyncLogFeedback: String? = null,
    osmSyncLogFeedbackIsError: Boolean = false,
    onExportOsmSyncLog: () -> Unit = {},
    onDeleteOsmSyncLog: () -> Unit = {},
    onOpenMapCamerasSettings: (() -> Unit)? = null,
    carHardwareSnoopEnabled: Boolean = false,
    carHardwareSnoopBufferUsedBytes: Long = 0L,
    carHardwareSnoopChannelStates: Map<CarHardwareChannel, CarHardwareChannelSnapshot> = emptyMap(),
    carHardwareSnoopFeedback: String? = null,
    carHardwareSnoopFeedbackIsError: Boolean = false,
    isSharingCarHardwareSnoop: Boolean = false,
    onToggleCarHardwareSnoop: (Boolean) -> Unit = {},
    onShareCarHardwareSnoopLog: () -> Unit = {},
    onClearCarHardwareSnoopLog: () -> Unit = {},
    diagnosticExportSanitized: Boolean = true,
    diagnosticBundleExportState: DiagnosticBundleExportUiState = DiagnosticBundleExportUiState(),
    onSelectDiagnosticExportSanitized: (Boolean) -> Unit = {},
    onExportDiagnosticZip: () -> Unit = {},
    aaViewportDiagnostics: AaViewportDiagnosticsSnapshot? = RadarAppState.aaViewportDiagnostics.value
) {
    val context = LocalContext.current
    var selectedFilter by rememberSaveable { mutableStateOf(DiagnosticsPacketFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var copiedNotice by remember { mutableStateOf(false) }
    var sabreCopiedNotice by remember { mutableStateOf(false) }
    var fullSnapshotCopiedNotice by remember { mutableStateOf(false) }
    var crashLogCopiedNotice by remember { mutableStateOf(false) }
    var showClearExportsConfirmDialog by remember { mutableStateOf(false) }
    var aaTestLoopExpanded by rememberSaveable { mutableStateOf(false) }
    var aaLayoutPreviewSubExpanded by rememberSaveable { mutableStateOf(false) }
    var clusterMirrorSubExpanded by rememberSaveable { mutableStateOf(false) }
    var manualOverridesSubExpanded by rememberSaveable { mutableStateOf(false) }
    var crashRingExpanded by rememberSaveable { mutableStateOf(false) }
    var permissionsPowerExpanded by rememberSaveable { mutableStateOf(false) }
    var aaClusterExpanded by rememberSaveable { mutableStateOf(false) }
    var carHardwareSnoopExpanded by rememberSaveable { mutableStateOf(false) }
    var phase5SensorsExpanded by rememberSaveable { mutableStateOf(false) }
    var apiTileCacheExpanded by rememberSaveable { mutableStateOf(false) }
    var osmCameraCacheExpanded by rememberSaveable { mutableStateOf(false) }
    var aiRuntimeModelsExpanded by rememberSaveable { mutableStateOf(false) }
    var bleConsoleExpanded by rememberSaveable { mutableStateOf(initialBleConsoleExpanded) }
    var intelligenceQuotaExpanded by rememberSaveable { mutableStateOf(false) }
    var sessionExportExpanded by rememberSaveable { mutableStateOf(false) }
    var telemetryLogExpanded by rememberSaveable { mutableStateOf(false) }
    var sabreIpcExpanded by rememberSaveable { mutableStateOf(initialSabreTraceExpanded) }
    var sabreTraceExpanded by rememberSaveable { mutableStateOf(initialSabreTraceExpanded) }
    var ch19QuipIndex by rememberSaveable { mutableIntStateOf(0) }
    val isPlayStoreBuild = com.example.BuildConfig.IS_PLAY_STORE
    val commonAccordionsExpanded = crashRingExpanded &&
        permissionsPowerExpanded &&
        aaClusterExpanded &&
        carHardwareSnoopExpanded &&
        phase5SensorsExpanded &&
        apiTileCacheExpanded &&
        osmCameraCacheExpanded &&
        bleConsoleExpanded &&
        intelligenceQuotaExpanded &&
        sessionExportExpanded &&
        telemetryLogExpanded &&
        sabreIpcExpanded &&
        sabreTraceExpanded
    val allAccordionsExpanded = if (isPlayStoreBuild) {
        commonAccordionsExpanded
    } else {
        commonAccordionsExpanded &&
            aaTestLoopExpanded &&
            aaLayoutPreviewSubExpanded &&
            clusterMirrorSubExpanded &&
            manualOverridesSubExpanded &&
            aiRuntimeModelsExpanded
    }
    val setAllAccordionsExpanded: (Boolean) -> Unit = { expand ->
        if (!isPlayStoreBuild) {
            aaTestLoopExpanded = expand
            aaLayoutPreviewSubExpanded = expand
            clusterMirrorSubExpanded = expand
            manualOverridesSubExpanded = expand
            aiRuntimeModelsExpanded = expand
        }
        crashRingExpanded = expand
        permissionsPowerExpanded = expand
        aaClusterExpanded = expand
        carHardwareSnoopExpanded = expand
        phase5SensorsExpanded = expand
        apiTileCacheExpanded = expand
        osmCameraCacheExpanded = expand
        bleConsoleExpanded = expand
        intelligenceQuotaExpanded = expand
        sessionExportExpanded = expand
        telemetryLogExpanded = expand
        sabreIpcExpanded = expand
        sabreTraceExpanded = expand
    }
    val clipboard = LocalClipboardManager.current
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    val unmappedCount = remember(entries) { entries.count { !it.isParserMatch } }
    val effectiveSnapshot = systemSnapshot ?: remember(
        aaViewportDiagnostics,
        unidenState,
        telemetryStats,
        totalCaptured,
        unmappedCount,
        unidenAutomation,
        pollingMode,
        sabreIpc,
        aiCopilotModelId,
        aiTaggingModelId
    ) {
        buildDiagnosticsSystemSnapshot(
            context = context,
            autoSurfaceWidthPx = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceWidthPx ?: 0,
            autoSurfaceHeightPx = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceHeightPx ?: 0,
            autoSurfaceDpi = aaViewportDiagnostics?.takeIf { it.isLiveSession }?.surfaceDpi ?: 0,
            unidenState = unidenState,
            telemetryStats = telemetryStats,
            totalBlePacketsCaptured = totalCaptured,
            unmappedBlePacketsCount = unmappedCount,
            unidenAutomation = unidenAutomation,
            pollingMode = pollingMode,
            sabreIpc = sabreIpc,
            aiCopilotModelId = aiCopilotModelId,
            aiTaggingModelId = aiTaggingModelId,
            aaViewportSnapshot = aaViewportDiagnostics
        )
    }

    val filteredEntries = remember(entries, selectedFilter, searchQuery) {
        val byDir = when (selectedFilter) {
            DiagnosticsPacketFilter.ALL -> entries
            DiagnosticsPacketFilter.RX -> entries.filter {
                it.direction == BlePacketDirection.RX_NOTIFY || it.direction == BlePacketDirection.RX_READ
            }
            DiagnosticsPacketFilter.TX -> entries.filter { it.direction == BlePacketDirection.TX_WRITE }
            DiagnosticsPacketFilter.UNMAPPED -> entries.filter { !it.isParserMatch }
            DiagnosticsPacketFilter.GATT -> entries.filter { it.direction == BlePacketDirection.GATT_EVENT }
        }
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) {
            byDir
        } else {
            val needle = trimmed.lowercase(Locale.US)
            byDir.filter { entry ->
                entry.hexBytes.lowercase(Locale.US).contains(needle) ||
                    entry.characteristicUuid.lowercase(Locale.US).contains(needle) ||
                    entry.parseSummary.lowercase(Locale.US).contains(needle) ||
                    entry.asciiPreview.lowercase(Locale.US).contains(needle)
            }
        }
    }

    val isConnected = unidenState is UnidenConnectionState.Connected

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("diagnostics_hex_stream_list"),
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Header bar (Title + BLE stream icons + compact Expand All / Collapse All & Refresh row)
        item(key = "diag_header") {
            val diagColors = RadarTheme.colors
            val headerTitleColor = diagColors.headerText
            val headerSubtitleColor = diagColors.textSecondary
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("diagnostics_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = diagColors.accent
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "Diagnostics",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = headerTitleColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Text(
                                text = if (isConnected && !connectedModelName.isNullOrBlank()) {
                                    "$connectedModelName BLE Hex & SABRE v1.2 IPC Trace"
                                } else {
                                    "Radar BLE Hex & SABRE v1.2 IPC Trace"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = headerSubtitleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onTogglePause,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("diagnostics_pause_button")
                        ) {
                            Icon(
                                imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (isPaused) "Resume stream" else "Pause stream",
                                tint = if (isPaused) SignalEmerald else diagColors.accent
                            )
                        }
                        IconButton(
                            onClick = {
                                val result = BinderSafeClipboard.copyTextSafely(
                                    context = context,
                                    rawText = com.example.service.ApiKeyVault.redactSecrets(
                                        BlePacketLogger.buildClipboardSafeLogText(context = context)
                                    ),
                                    clipboard = clipboard,
                                    label = "RadarHUD BLE Hex Log"
                                )
                                copiedNotice = result.copied
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("diagnostics_copy_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy raw hex stream",
                                tint = if (copiedNotice) SignalEmerald else headerSubtitleColor
                            )
                        }
                        IconButton(
                            onClick = {
                                copiedNotice = false
                                onClear()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("diagnostics_clear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = "Clear hex stream",
                                tint = headerSubtitleColor
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { setAllAccordionsExpanded(!allAccordionsExpanded) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_expand_collapse_all_button")
                    ) {
                        Icon(
                            imageVector = if (allAccordionsExpanded) {
                                Icons.Default.UnfoldLess
                            } else {
                                Icons.Default.UnfoldMore
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (allAccordionsExpanded) "Collapse All" else "Expand All",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            fullSnapshotCopiedNotice = false
                            onRefreshSnapshot()
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_refresh_snapshot_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.diagnostics_refresh_snapshot_cd),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.map_tile_cache_refresh),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }

        if (copiedNotice) {
            item(key = "diag_copied_notice") {
                Text(
                    text = "Copied ${entries.size} BLE frame(s) to clipboard.",
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalEmerald
                )
            }
        }

        // 2. Pinned Deferred-Hide "Diagnostics Menu Active" Toggle Card
        item(key = "diag_menu_active_card") {
            val colors = RadarTheme.colors
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                border = BorderStroke(
                    colors.cardBorderWidth,
                    if (diagnosticsMenuActive) SignalEmerald.copy(alpha = 0.6f) else RadarAmber.copy(alpha = 0.6f)
                ),
                shape = RoundedCornerShape(colors.cardCornerRadius),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(colors.cardCornerRadius))
                    .toggleable(
                        value = diagnosticsMenuActive,
                        role = Role.Switch,
                        onValueChange = onToggleDiagnosticsMenuActive
                    )
                    .testTag("diagnostics_menu_active_toggle")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Terminal,
                            contentDescription = null,
                            tint = if (diagnosticsMenuActive) SignalEmerald else RadarAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.diagnostics_menu_active_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = stringResource(
                                    if (diagnosticsMenuActive) {
                                        R.string.diagnostics_menu_active_subtitle_on
                                    } else {
                                        R.string.diagnostics_menu_active_subtitle_off
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (diagnosticsMenuActive) colors.textSecondary else RadarAmber
                            )
                        }
                    }
                    Switch(
                        checked = diagnosticsMenuActive,
                        onCheckedChange = null,
                        modifier = Modifier.testTag("diagnostics_menu_active_switch")
                    )
                }
            }
        }

        // 3. Pinned "Copy Full System Snapshot" Primary Action
        item(key = "diag_full_snapshot_action") {
            DiagnosticsSnapshotActionRow(
                snapshotCopiedNotice = fullSnapshotCopiedNotice,
                onCopyFullSnapshot = {
                    val result = BinderSafeClipboard.copyTextSafely(
                        context = context,
                        rawText = com.example.service.ApiKeyVault.redactSecrets(
                            effectiveSnapshot.formatFullSystemSnapshotReport()
                        ),
                        clipboard = clipboard,
                        label = "RadarHUD System Snapshot"
                    )
                    fullSnapshotCopiedNotice = result.copied
                },
                onRefreshSnapshot = {
                    fullSnapshotCopiedNotice = false
                    onRefreshSnapshot()
                },
                banditModeEnabled = !isPlayStoreBuild && banditPreferences.banditModeEnabled,
                showRefreshButton = false
            )
        }

        // 3b. Pinned One-Button Diagnostic Bundle (.zip) SAF Export Card
        item(key = "diag_bundle_export_card") {
            DiagnosticsBundleExportCard(
                exportSanitized = diagnosticExportSanitized,
                exportState = diagnosticBundleExportState,
                onSelectExportSanitized = onSelectDiagnosticExportSanitized,
                onExportZipClick = onExportDiagnosticZip
            )
        }

        // 4. Pinned Channel 19 / Bandit Mode Banner & Control Card (enthusiast builds only)
        if (!isPlayStoreBuild) {
            if (banditPreferences.banditModeEnabled) {
                item(key = "diag_ch19_status_banner") {
                    DiagnosticsCh19StatusBanner(
                        quipIndex = ch19QuipIndex,
                        onAdvanceQuip = {
                            ch19QuipIndex = (ch19QuipIndex + 1) % DIAGNOSTICS_CH19_QUIPS.size
                        }
                    )
                }
            }

            item(key = "diag_bandit_mode_card") {
                DiagnosticsChannel19BanditCard(
                    banditPreferences = banditPreferences,
                    onToggleBanditMode = onToggleBanditMode,
                    onToggleBanditCarAvatar = onToggleBanditCarAvatar,
                    onToggleBanditAlertFlashes = onToggleBanditAlertFlashes,
                    onToggleBanditVoicePrompts = onToggleBanditVoicePrompts,
                    onToggleBanditRogerBeep = onToggleBanditRogerBeep,
                    onTestCbAudio = onTestCbAudio,
                    isTestCbAudioEnabled = isTestCbAudioEnabled
                )
            }

            // 5. Compact AA Test Loop Accordion Card (with SAF Script Importer & folded AA sub-tools)
            item(key = "diag_self_mode_replay_card") {
                DiagnosticsSelfModeReplayCard(
                    replayState = replayState,
                    onStartReplay = onStartReplay,
                    onStopReplay = onStopReplay,
                    onToggleFreeDrive = onToggleFreeDriveReplay,
                    onTriggerRapidTurns = onTriggerRapidTurnsReplay,
                    onTriggerBriefReroute = onTriggerBriefRerouteReplay,
                    onTriggerGpsDropout = onTriggerGpsDropoutReplay,
                    onSelectBogeyPreset = onSelectBogeyPresetReplay,
                    onToggleOpenHeadunitLoop = onToggleOpenHeadunitLoop,
                    onSelectDetectorProfile = onSelectLoopDetectorProfile,
                    onImportLoopScriptJson = onImportLoopScriptJson,
                    onResetLoopScriptToDefault = onResetLoopScriptToDefault,
                    onSetLoopActionEnabled = onSetLoopActionEnabled,
                    onSkipToNextBeat = onSkipToNextBeat,
                    expanded = aaTestLoopExpanded,
                    onToggleExpanded = { aaTestLoopExpanded = !aaTestLoopExpanded },
                    playCompliantAaLayoutEnabled = playCompliantAaLayoutEnabled,
                    onTogglePlayCompliantAaLayout = onTogglePlayCompliantAaLayout,
                    clusterPacketMirror = clusterPacketMirror,
                    playCompliantSubExpanded = aaLayoutPreviewSubExpanded,
                    onTogglePlayCompliantSubExpanded = {
                        aaLayoutPreviewSubExpanded = !aaLayoutPreviewSubExpanded
                    },
                    clusterMirrorSubExpanded = clusterMirrorSubExpanded,
                    onToggleClusterMirrorSubExpanded = {
                        clusterMirrorSubExpanded = !clusterMirrorSubExpanded
                    },
                    manualOverridesSubExpanded = manualOverridesSubExpanded,
                    onToggleManualOverridesSubExpanded = {
                        manualOverridesSubExpanded = !manualOverridesSubExpanded
                    }
                )
            }
        }

        // Phase 7.9 Step 7.9.0: 3-Slot Crash & Boundary Exception Ring Buffer Accordion
        item(key = "diag_crash_ring_buffer_card") {
            DiagnosticsCrashRingBufferCard(
                entries = crashRingEntries,
                copiedNotice = crashLogCopiedNotice,
                onCopyCrashLog = {
                    val result = BinderSafeClipboard.copyTextSafely(
                        context = context,
                        rawText = com.example.service.ApiKeyVault.redactSecrets(onExportCrashLogText()),
                        clipboard = clipboard,
                        label = "RadarHUD Crash Log"
                    )
                    crashLogCopiedNotice = result.copied
                },
                onClearCrashLog = {
                    crashLogCopiedNotice = false
                    onClearCrashLog()
                },
                expanded = crashRingExpanded,
                onToggleExpanded = { crashRingExpanded = !crashRingExpanded }
            )
        }

        // Read-Only System Health Accordion 1: Permissions & Power Health
        item(key = "diag_permissions_power_card") {
            DiagnosticsPermissionsPowerCard(
                snapshot = effectiveSnapshot,
                banditModeEnabled = !isPlayStoreBuild && banditPreferences.banditModeEnabled,
                expanded = permissionsPowerExpanded,
                onToggleExpanded = { permissionsPowerExpanded = !permissionsPowerExpanded }
            )
        }

        // Read-Only System Health Accordion 2: Android Auto & Cluster Snapshot
        item(key = "diag_aa_cluster_card") {
            DiagnosticsAutoClusterCard(
                snapshot = effectiveSnapshot,
                banditModeEnabled = !isPlayStoreBuild && banditPreferences.banditModeEnabled,
                expanded = aaClusterExpanded,
                onToggleExpanded = { aaClusterExpanded = !aaClusterExpanded }
            )
        }

        // Phase 11 Step 11.12c: Android Auto CarHardware Snoop Log Accordion (Switch in trailing header)
        item(key = "diag_car_hardware_snoop_card") {
            DiagnosticsCarHardwareSnoopCard(
                snoopEnabled = carHardwareSnoopEnabled,
                bufferUsedBytes = carHardwareSnoopBufferUsedBytes,
                channelStates = carHardwareSnoopChannelStates,
                statusFeedback = carHardwareSnoopFeedback,
                statusFeedbackIsError = carHardwareSnoopFeedbackIsError,
                isSharing = isSharingCarHardwareSnoop,
                onToggleEnabled = onToggleCarHardwareSnoop,
                onShareLog = onShareCarHardwareSnoopLog,
                onClearLog = onClearCarHardwareSnoopLog,
                expanded = carHardwareSnoopExpanded,
                onToggleExpanded = { carHardwareSnoopExpanded = !carHardwareSnoopExpanded }
            )
        }

        // Read-Only System Health Accordion 3: Phase 5 Sensors & 25 MB FIFO Buffer Health
        item(key = "diag_phase5_sensors_card") {
            DiagnosticsPhase5SensorsCard(
                snapshot = effectiveSnapshot,
                banditModeEnabled = !isPlayStoreBuild && banditPreferences.banditModeEnabled,
                expanded = phase5SensorsExpanded,
                onToggleExpanded = { phase5SensorsExpanded = !phase5SensorsExpanded }
            )
        }

        // Read-Only System Health Accordion 4: API & 21-Day Tile Cache Health
        item(key = "diag_api_tile_cache_card") {
            DiagnosticsApiTileCacheCard(
                snapshot = effectiveSnapshot,
                banditModeEnabled = !isPlayStoreBuild && banditPreferences.banditModeEnabled,
                expanded = apiTileCacheExpanded,
                onToggleExpanded = { apiTileCacheExpanded = !apiTileCacheExpanded }
            )
        }

        // Consolidated OSM Traffic Camera Cache & Overpass Override Accordion (with Settings ↗ chip)
        item(key = "diag_osm_camera_cache_card") {
            DiagnosticsOsmCameraCacheCard(
                trafficCameraDbStatus = trafficCameraDbStatus,
                cachedCameraCount = cachedCameraCount,
                cameraDownloadRadiusMi = cameraDownloadRadiusMi,
                cameraWeeklyWifiAutoRefreshEnabled = cameraWeeklyWifiAutoRefreshEnabled,
                overpassEndpointUrl = overpassEndpointUrl,
                hasOverpassApiKey = hasOverpassApiKey,
                overpassApiKeyMasked = overpassApiKeyMasked,
                statusBadgeText = effectiveSnapshot.trafficCameraCacheItem.badgeText,
                statusIsOk = effectiveSnapshot.trafficCameraCacheItem.isOk,
                onSelectRadiusMi = onSelectCameraRadiusMi,
                onToggleWeeklyWifi = onToggleCameraWeeklyWifi,
                onSyncNow = onSyncCamerasNow,
                onClearCache = onClearCachedCameras,
                onSaveOverpassEndpointUrl = onSaveOverpassEndpointUrl,
                onResetOverpassEndpointUrl = onResetOverpassEndpointUrl,
                onSaveOverpassApiKey = onSaveOverpassApiKey,
                onClearOverpassApiKey = onClearOverpassApiKey,
                osmSyncLogStats = osmSyncLogStats,
                osmSyncLogFeedback = osmSyncLogFeedback,
                osmSyncLogFeedbackIsError = osmSyncLogFeedbackIsError,
                onExportSyncLog = onExportOsmSyncLog,
                onDeleteSyncLog = onDeleteOsmSyncLog,
                expanded = osmCameraCacheExpanded,
                onToggleExpanded = { osmCameraCacheExpanded = !osmCameraCacheExpanded },
                onOpenMapCamerasSettings = onOpenMapCamerasSettings
            )
        }

        // Hidden Diagnostics AI Runtime Models Picker Accordion (enthusiast override only)
        if (!com.example.BuildConfig.IS_PLAY_STORE) {
            item(key = "diag_ai_runtime_models_card") {
                DiagnosticsAiRuntimeModelsCard(
                    aiCopilotModelId = aiCopilotModelId,
                    aiTaggingModelId = aiTaggingModelId,
                    onSelectCopilotModel = onSelectAiCopilotModel,
                    onSelectTaggingModel = onSelectAiTaggingModel,
                    onResetToDefaults = onResetAiModels,
                    expanded = aiRuntimeModelsExpanded,
                    onToggleExpanded = { aiRuntimeModelsExpanded = !aiRuntimeModelsExpanded }
                )
            }
        }

        // Intelligence, Polling & Quota Health Semantic Roll-Up Accordion
        item(key = "diag_intelligence_quota") {
            val colors = RadarTheme.colors
            val leCount = aircraftTargets.count { it.isLikelyLawEnforcementOrbit }
            val orbitCount = aircraftTargets.count { it.orbitDetected }
            val feedName = aircraftTargets.firstOrNull()?.feedSource ?: "Standby"
            val sabreCadenceLabel = if (pollingMode.isSabrePaused || pollingMode.sabreIntervalSec <= 0) {
                "PAUSED"
            } else {
                "${pollingMode.sabreIntervalSec}s"
            }
            val intelligenceWarn = pollingMode.isSabrePaused ||
                pollingMode.sabreIntervalSec <= 0 ||
                enforcementRisk.score >= 50
            val intelligenceSeverity = if (intelligenceWarn) {
                DiagnosticsRollupSeverity.WARN
            } else {
                DiagnosticsRollupSeverity.OK
            }
            val intelligenceSummary = "${pollingMode.tier.label} • SABRE $sabreCadenceLabel • Risk ${enforcementRisk.score}/100 • ${aircraftTargets.size} Air"

            DiagnosticsAccordionCard(
                title = "INTELLIGENCE, POLLING & QUOTA HEALTH",
                summaryOneLine = intelligenceSummary,
                expanded = intelligenceQuotaExpanded,
                onToggle = { intelligenceQuotaExpanded = !intelligenceQuotaExpanded },
                testTag = "diagnostics_intelligence_card",
                icon = Icons.Default.Speed,
                severity = intelligenceSeverity,
                statusBadgeText = if (intelligenceWarn) "[WARN]" else "[OK]"
            ) {
                Text(
                    text = "Polling: ${pollingMode.tier.label} (SABRE $sabreCadenceLabel • Air ${pollingMode.aircraftIntervalSec}s • Saved ${pollingMode.estimatedCallsSaved} calls)",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = colors.textPrimary
                )
                if (pollingMode.lastTransitionReason.isNotBlank()) {
                    Text(
                        text = "Cadence Log: ${pollingMode.lastTransitionReason}",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.5.sp,
                        color = colors.textSecondary
                    )
                }
                val modePrefix = if (isConnected && !connectedShortName.isNullOrBlank()) {
                    "$connectedShortName Mode"
                } else {
                    "Radar Mode"
                }
                Text(
                    text = "$modePrefix: ${unidenAutomation.activeMode.displayName} (${if (unidenAutomation.autoModeEnabled) "Auto" else "Manual"}) • BSM Filtered: ${unidenAutomation.bsmFilteredCount}" +
                        (unidenAutomation.lastBsmReason?.let { " [$it]" } ?: ""),
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = colors.textPrimary
                )
                Text(
                    text = "Risk Score: ${enforcementRisk.score}/100 (${enforcementRisk.tier.label})" +
                        (if (enforcementRisk.correlatedThreatBoost > 0) " [+${enforcementRisk.correlatedThreatBoost} CONFIRMED]" else "") +
                        " • Aircraft: ${aircraftTargets.size} ($leCount LE / $orbitCount Orbit via $feedName)",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = colors.textSecondary
                )
            }
        }

        // WzSabre IPC Semantic Roll-Up Accordion (DEFAULTS green vs. CUSTOM amber)
        item(key = "diag_sabre_ipc_card") {
            val colors = RadarTheme.colors
            val sabreSeverity = if (sabreCustomOverridesActive) {
                DiagnosticsRollupSeverity.WARN
            } else {
                DiagnosticsRollupSeverity.OK
            }
            val sabreBadgeText = if (sabreCustomOverridesActive) "CUSTOM" else "DEFAULTS"
            val sabreConnPart = when {
                !sabreIpc.lastErrorMessage.isNullOrBlank() -> "ERR"
                sabreIpc.handshakeConfirmed -> "IPC OK"
                else -> "STANDBY"
            }
            val sabreTimeoutPart = if (sabreIpc.consecutiveFetchTimeouts > 0) {
                " • ${sabreIpc.consecutiveFetchTimeouts} timeout(s)"
            } else {
                ""
            }
            val sabreSummaryOneLine = "$sabreConnPart • ${sabreIpc.lastAlertCount} alert(s)$sabreTimeoutPart • ${sabreIpc.pluginName ?: sabreIpc.pluginPackage ?: "No plugin"}"

            DiagnosticsAccordionCard(
                title = "WZSABRE IPC (SABRE v1.2)",
                summaryOneLine = sabreSummaryOneLine,
                expanded = sabreIpcExpanded,
                onToggle = { sabreIpcExpanded = !sabreIpcExpanded },
                testTag = "diagnostics_sabre_ipc_card",
                icon = Icons.Default.SyncAlt,
                severity = sabreSeverity,
                statusBadgeText = sabreBadgeText
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val pluginHeader = buildString {
                        append(sabreIpc.pluginName ?: sabreIpc.pluginPackage ?: "No SABRE plugin")
                        sabreIpc.pluginVersion?.let { append(" v$it") }
                        append(" • ${sabreIpc.lastAlertCount} alert(s)")
                    }
                    Text(
                        text = pluginHeader,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    SolidStatusBadge(
                        text = when {
                            !sabreIpc.lastErrorMessage.isNullOrBlank() -> "ERROR"
                            sabreIpc.handshakeConfirmed -> "IPC OK"
                            else -> "STANDBY"
                        },
                        containerColor = when {
                            !sabreIpc.lastErrorMessage.isNullOrBlank() -> colors.dangerBg
                            sabreIpc.handshakeConfirmed -> colors.successBg
                            else -> colors.infoBg
                        },
                        contentColor = when {
                            !sabreIpc.lastErrorMessage.isNullOrBlank() -> colors.onDanger
                            sabreIpc.handshakeConfirmed -> colors.onSuccess
                            else -> colors.onInfo
                        }
                    )
                }

                Text(
                    text = buildString {
                        append("Mode: ${if (sabreCustomOverridesActive) "Custom Override Active" else "Pure SABRE v1.2 Defaults"}")
                        append("\nReceiver: ${sabreIpc.resolvedReceiver ?: "not resolved"}")
                        sabreIpc.receiverResolutionStatus?.let { append("\nQuery: $it") }
                        append("\nAction: ${sabreIpc.advertisedRequestAction ?: "default"}")
                        sabreIpc.supportedSourcesSummary?.let { append(" • Sources: $it") }
                        append("\nConsecutive FETCH Timeouts: ${sabreIpc.consecutiveFetchTimeouts}")
                        append("\nStatus: ${sabreIpc.lastSummary}")
                    },
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.textSecondary
                )

                sabreIpc.lastErrorMessage?.takeIf { it.isNotBlank() }?.let { errMsg ->
                    Surface(
                        color = LaserCrimsonDim.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, LaserCrimson.copy(alpha = 0.65f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("diagnostics_sabre_error_banner")
                    ) {
                        Text(
                            text = "WZSabre Error: $errMsg",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = LaserCrimson,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                if (sabreIpc.consecutiveFetchTimeouts > 0) {
                    Surface(
                        color = RadarAmberDim.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, RadarAmber.copy(alpha = 0.65f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("diagnostics_sabre_timeout_note")
                    ) {
                        Text(
                            text = if (sabreIpc.handshakeConfirmed) {
                                "HANDSHAKE OK, but FETCH timed out (${sabreIpc.consecutiveFetchTimeouts} consecutive) with 0 replies. Tap Wake WzSabre (Alt Startup) below."
                            } else {
                                "FETCH timed out (${sabreIpc.consecutiveFetchTimeouts} consecutive) with 0 replies. Tap Wake WzSabre (Alt Startup) below or check Battery settings."
                            },
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = RadarAmber,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                // Launch & Wake (AltStartupActivity) actions
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onLaunchSabrePlugin,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_sabre_launch_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Launch WzSabre",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    OutlinedButton(
                        onClick = onWakeSabreAltStartup,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_sabre_wake_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Wake (Alt Startup)",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                // Test FETCH, Copy IPC & Clear actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onTestSabreIpc,
                        enabled = !sabreIpc.isTesting,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_sabre_test_button")
                    ) {
                        if (sabreIpc.isTesting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Probing",
                                maxLines = 1,
                                softWrap = false,
                                style = MaterialTheme.typography.labelMedium
                            )
                        } else {
                            Text(
                                text = "Test FETCH",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val result = BinderSafeClipboard.copyTextSafely(
                                context = context,
                                rawText = com.example.service.ApiKeyVault.redactSecrets(onExportSabreIpcText()),
                                clipboard = clipboard,
                                label = "RadarHUD SABRE IPC Trace"
                            )
                            sabreCopiedNotice = result.copied
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_sabre_copy_button")
                    ) {
                        Icon(
                            imageVector = if (sabreCopiedNotice) Icons.Default.CheckCircle else Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (sabreCopiedNotice) "Copied" else "Copy IPC",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            sabreCopiedNotice = false
                            onClearSabreIpc()
                        },
                        enabled = sabreIpc.traceLog.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_sabre_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear SABRE IPC trace",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_sabre_trace_log"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DiagnosticsCollapsibleTraceHeader(
                        title = stringResource(R.string.diagnostics_raw_sabre_trace_header),
                        summaryOneLine = "${sabreIpc.traceLog.size} event(s) • ${sabreIpc.lastSummary}",
                        expanded = sabreTraceExpanded,
                        onToggleExpanded = { sabreTraceExpanded = !sabreTraceExpanded },
                        testTag = "diagnostics_sabre_trace_toggle",
                        isWarning = !sabreIpc.lastErrorMessage.isNullOrBlank() || sabreIpc.consecutiveFetchTimeouts > 0
                    )

                    if (sabreTraceExpanded) {
                        Surface(
                            color = colors.canvas,
                            border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.8f)),
                            shape = RoundedCornerShape(colors.cardCornerRadius),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (sabreIpc.traceLog.isEmpty()) {
                                Text(
                                    text = "No SABRE v1.2 TX/RX IPC events yet. Tap Test FETCH above or drive with GPS to inspect raw outgoing and incoming JSON payloads.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textMuted,
                                    modifier = Modifier.padding(10.dp)
                                )
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    sabreIpc.traceLog.take(20).forEachIndexed { idx, trace ->
                                        val traceColor = when (trace.direction) {
                                            RadarAppState.SabreIpcDirection.TX -> colors.accent
                                            RadarAppState.SabreIpcDirection.RX -> SignalEmerald
                                            RadarAppState.SabreIpcDirection.FALLBACK -> RadarAmber
                                            RadarAppState.SabreIpcDirection.WARN -> LaserCrimson
                                        }
                                        if (idx > 0) {
                                            HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))
                                        }
                                        Text(
                                            text = trace.formattedLine(),
                                            fontFamily = MonoFontFamily,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            color = traceColor,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // BLE / TX Probe & Quick Actions Theme-Skinned Utility Accordion
        item(key = "diag_status_card") {
            val diagColors = RadarTheme.colors
            val shortConnLabel = when (unidenState) {
                is UnidenConnectionState.Connected -> unidenState.deviceName.ifBlank { "Connected" }
                is UnidenConnectionState.Connecting -> "Connecting…"
                is UnidenConnectionState.Scanning -> "Scanning…"
                is UnidenConnectionState.PairingRequired -> "Pair Req"
                is UnidenConnectionState.Error -> "BLE Error"
                UnidenConnectionState.Disconnected -> "Disconnected"
            }
            val bleHeaderSummary = buildString {
                append(shortConnLabel)
                append(" • Cap $totalCaptured / Parsed ${telemetryStats.alertsParsed}")
                append(" • ${BlePacketLogger.formatUsedSpace(bleBufferUsedBytes)}/${BlePacketLogger.formatMaxSpace()}")
                if (isPaused) append(" • PAUSED")
            }

            DiagnosticsAccordionCard(
                title = "BLE / TX PROBE & QUICK ACTIONS",
                summaryOneLine = bleHeaderSummary,
                expanded = bleConsoleExpanded,
                onToggle = { bleConsoleExpanded = !bleConsoleExpanded },
                testTag = "diagnostics_ble_console_toggle",
                icon = Icons.Default.Terminal,
                severity = null,
                statusBadgeText = if (unmappedCount > 0) "$unmappedCount MISSED" else null
            ) {
                val statusText = when (unidenState) {
                    is UnidenConnectionState.Connected ->
                        "Connected: ${unidenState.deviceName} (${unidenState.deviceAddress})"
                    is UnidenConnectionState.Connecting ->
                        "Connecting to ${unidenState.deviceName}..."
                    is UnidenConnectionState.Scanning ->
                        "Scanning for Radar Detector..."
                    is UnidenConnectionState.PairingRequired -> unidenState.message
                    is UnidenConnectionState.Error -> unidenState.message
                    UnidenConnectionState.Disconnected ->
                        if (com.example.BuildConfig.IS_PLAY_STORE) {
                            "Disconnected • Connect detector to inspect telemetry"
                        } else {
                            "Disconnected • Connect detector or tap a TX probe"
                        }
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = diagColors.textPrimary
                )
                val rssiPart = telemetryStats.rssiDbm?.let { " • RSSI $it dBm" } ?: ""
                Text(
                    text = "Captured $totalCaptured • Parsed ${telemetryStats.alertsParsed} • Buffered ${entries.size}/${BlePacketLogger.MAX_ENTRIES} (${BlePacketLogger.formatUsedSpace(bleBufferUsedBytes)} / ${BlePacketLogger.formatMaxSpace()} FIFO)$rssiPart" +
                        if (isPaused) " • PAUSED" else "",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isPaused) RadarAmber else diagColors.textSecondary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!com.example.BuildConfig.IS_PLAY_STORE) {
                        OutlinedButton(
                            onClick = onSendMuteTx,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("diagnostics_tx_mute_button")
                        ) {
                            Icon(
                                imageVector = if (r8Muted) {
                                    Icons.AutoMirrored.Filled.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Filled.VolumeUp
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (r8Muted) "Unmute" else "Mute",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        if (supportsUserMark) {
                            OutlinedButton(
                                onClick = onSendMarkTx,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("diagnostics_tx_mark_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.BookmarkAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Mark",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                    FilledTonalButton(
                        onClick = onToggleScanBle,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_scan_ble_button")
                    ) {
                        if (isScanningBle) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Stop",
                                maxLines = 1,
                                softWrap = false,
                                style = MaterialTheme.typography.labelMedium
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.BluetoothSearching,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Scan",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }

                // Uniden R8 Protocol Framing Reference
                Surface(
                    color = diagColors.cardElevated,
                    border = BorderStroke(1.dp, diagColors.outline.copy(alpha = 0.7f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "R8 / R8w DUAL PROTOCOL SUPPORT • 5 MB / 3,000-FRAME FIFO",
                            style = MaterialTheme.typography.labelSmall,
                            color = diagColors.headerText
                        )
                        Text(
                            text = "R8w CSV (6EB675AB): <Active>,<Mute>,<Band:KA/K/X/LA>,<Dir>,<Sig>,[Freq] • POI: 15005991",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = diagColors.textPrimary
                        )
                        Text(
                            text = "Legacy Bin (B612/B611): AA 55 <Type> <Band: 01=X 02=K 03=Ka 04=Laser> <Sig> <Dir> <Flags>",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = diagColors.textSecondary
                        )
                    }
                }

                // Export / Clear BLE Hex Log
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onShareBleHexLog,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_ble_export_log_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Export BLE Hex Log",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Export Log (.txt)",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    OutlinedButton(
                        onClick = onClear,
                        enabled = entries.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_ble_clear_log_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear BLE Hex Log",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Clear Log",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                if (!bleExportStatusMessage.isNullOrBlank()) {
                    Text(
                        text = bleExportStatusMessage,
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = if (bleExportStatusMessage.startsWith("Exported")) SignalEmerald else RadarAmber,
                        modifier = Modifier.testTag("diagnostics_ble_export_status")
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DiagnosticsPacketFilter.entries.forEach { filter ->
                        val count = when (filter) {
                            DiagnosticsPacketFilter.ALL -> entries.size
                            DiagnosticsPacketFilter.RX -> entries.count {
                                it.direction == BlePacketDirection.RX_NOTIFY || it.direction == BlePacketDirection.RX_READ
                            }
                            DiagnosticsPacketFilter.TX -> entries.count { it.direction == BlePacketDirection.TX_WRITE }
                            DiagnosticsPacketFilter.UNMAPPED -> unmappedCount
                            DiagnosticsPacketFilter.GATT -> entries.count { it.direction == BlePacketDirection.GATT_EVENT }
                        }
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = {
                                Text(
                                    text = "${filter.label} ($count)",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = diagColors.cardElevated,
                                labelColor = diagColors.textSecondary,
                                selectedContainerColor = if (filter == DiagnosticsPacketFilter.UNMAPPED && count > 0) {
                                    RadarAmberDim
                                } else {
                                    diagColors.accentContainer
                                },
                                selectedLabelColor = if (filter == DiagnosticsPacketFilter.UNMAPPED && count > 0) {
                                    RadarAmber
                                } else {
                                    diagColors.onAccentContainer
                                }
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selectedFilter == filter,
                                borderColor = diagColors.outline,
                                selectedBorderColor = if (filter == DiagnosticsPacketFilter.UNMAPPED && count > 0) {
                                    RadarAmber
                                } else {
                                    diagColors.accent
                                }
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("diagnostics_filter_${filter.name.lowercase(Locale.US)}")
                        )
                    }
                    FilterChip(
                        selected = verboseRawBleEnabled,
                        onClick = onToggleVerboseRawBle,
                        label = {
                            Text(
                                text = if (verboseRawBleEnabled) "Verbose Raw: ON" else "Verbose Raw: OFF",
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = diagColors.cardElevated,
                            labelColor = diagColors.textSecondary,
                            selectedContainerColor = RadarAmberDim,
                            selectedLabelColor = RadarAmber
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = verboseRawBleEnabled,
                            borderColor = diagColors.outline,
                            selectedBorderColor = RadarAmber
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_verbose_raw_ble_toggle")
                    )
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_search_input"),
                    label = { Text("Filter hex bytes, UUID, or parser summary") },
                    placeholder = { Text("e.g. AA 55, B612, Unmapped") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Clear filter")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
            }
        }

        // Raw BLE Hex Packet Stream (shown immediately under expanded BLE / TX Probe accordion)
        if (bleConsoleExpanded) {
            if (filteredEntries.isEmpty()) {
                item(key = "diag_empty_state") {
                    val colors = RadarTheme.colors
                    Surface(
                        color = colors.canvas,
                        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
                        shape = RoundedCornerShape(colors.cardCornerRadius),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Terminal,
                                    contentDescription = null,
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(28.dp)
                                )
                                Text(
                                    text = if (entries.isEmpty()) {
                                        "No raw BLE hex packets captured yet.\nConnect your radar detector or press Mute TX / Mark TX above to inspect live frames."
                                    } else {
                                        "No frames match filter '${selectedFilter.label}'" +
                                            if (searchQuery.isNotBlank()) " and \"$searchQuery\"." else "."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textMuted,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            } else {
                items(filteredEntries, key = { it.id }) { entry ->
                    DiagnosticsHexPacketRow(
                        entry = entry,
                        timeText = timeFormatter.format(Date(entry.timestampMs))
                    )
                }
            }
        }

        // One-Tap GPX 1.1 / GeoJSON Geospatial Session Export Accordion (Last 24h)
        item(key = "diag_session_export_card") {
            if (showClearExportsConfirmDialog) {
                AlertDialog(
                    onDismissRequest = { showClearExportsConfirmDialog = false },
                    title = {
                        Text(
                            text = "Clear Session Exports & Breadcrumbs?",
                            style = MaterialTheme.typography.titleMedium
                        )
                    },
                    text = {
                        Text(
                            text = "This permanently deletes cached GPX (.txt) and .geojson export files and clears stored route breadcrumb history (${sessionExportStorageStats.formatCompactSummary()}). Radar alerts and vehicle profiles are preserved.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showClearExportsConfirmDialog = false
                                onClearSessionExportsAndBreadcrumbs()
                            },
                            modifier = Modifier.testTag("diagnostics_confirm_clear_exports_button")
                        ) {
                            Text("Clear All", color = LaserCrimson)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { showClearExportsConfirmDialog = false },
                            modifier = Modifier.testTag("diagnostics_cancel_clear_exports_button")
                        ) {
                            Text("Cancel")
                        }
                    },
                    modifier = Modifier.testTag("diagnostics_clear_exports_confirm_dialog")
                )
            }

            val exportColors = RadarTheme.colors
            val fifoSummary = sessionExportStorageStats.formatCompactSummary()
            DiagnosticsAccordionCard(
                title = stringResource(R.string.diagnostics_session_export_title),
                summaryOneLine = fifoSummary,
                expanded = sessionExportExpanded,
                onToggle = { sessionExportExpanded = !sessionExportExpanded },
                testTag = "diagnostics_session_export_card",
                icon = Icons.Default.Share,
                severity = null
            ) {
                Text(
                    text = fifoSummary,
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = exportColors.textSecondary,
                    modifier = Modifier.testTag("diagnostics_session_export_fifo_readout")
                )
                Text(
                    text = stringResource(R.string.diagnostics_session_export_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = exportColors.textSecondary
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onExportSessionGpx,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_export_gpx_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.diagnostics_export_gpx),
                            maxLines = 1,
                            softWrap = false,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    OutlinedButton(
                        onClick = onExportSessionGeoJson,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_export_geojson_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.diagnostics_export_geojson),
                            maxLines = 1,
                            softWrap = false,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    OutlinedButton(
                        onClick = { showClearExportsConfirmDialog = true },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_clear_exports_breadcrumbs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear session exports and breadcrumbs",
                            tint = LaserCrimson,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Clear Exports & Breadcrumbs",
                            color = LaserCrimson,
                            maxLines = 1,
                            softWrap = false,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                if (!exportStatusMessage.isNullOrBlank()) {
                    Text(
                        text = exportStatusMessage,
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = if (exportStatusMessage.startsWith("Exported") || exportStatusMessage.startsWith("Cleared")) {
                            SignalEmerald
                        } else {
                            RadarAmber
                        },
                        modifier = Modifier.testTag("diagnostics_export_status")
                    )
                }
            }
        }

        // Downsampled Telemetry Log (25 MB FIFO) Theme-Skinned Utility Accordion
        item(key = "diag_telemetry_log_export_card") {
            val telemetryFifoSummary = "${telemetryLogStorageStats.formatUsedSpace()} / ${telemetryLogStorageStats.formatMaxSpace()} FIFO • ${telemetryLogStorageStats.sampleCount} samples • ${telemetryLogStorageStats.segmentCount} seg(s)"
            DiagnosticsAccordionCard(
                title = "TELEMETRY LOG (25 MB FIFO)",
                summaryOneLine = telemetryFifoSummary,
                expanded = telemetryLogExpanded,
                onToggle = { telemetryLogExpanded = !telemetryLogExpanded },
                testTag = "diagnostics_telemetry_log_accordion",
                icon = Icons.Default.Storage,
                severity = null
            ) {
                telemetryLogExportCard()
            }
        }
    }
}

@Composable
private fun DiagnosticsHexPacketRow(
    entry: BleHexPacketEntry,
    timeText: String
) {
    val colors = RadarTheme.colors
    val dirBg = when {
        !entry.isParserMatch -> colors.dangerBg
        entry.direction == BlePacketDirection.TX_WRITE -> colors.warningBg
        entry.direction == BlePacketDirection.RX_NOTIFY -> colors.successBg
        entry.direction == BlePacketDirection.RX_READ -> colors.infoBg
        else -> colors.cardElevated
    }
    val dirFg = when {
        !entry.isParserMatch -> colors.onDanger
        entry.direction == BlePacketDirection.TX_WRITE -> colors.onWarning
        entry.direction == BlePacketDirection.RX_NOTIFY -> colors.onSuccess
        entry.direction == BlePacketDirection.RX_READ -> colors.onInfo
        else -> colors.textPrimary
    }

    Surface(
        color = colors.card,
        border = BorderStroke(
            width = if (!entry.isParserMatch) 1.5.dp else 1.dp,
            color = if (!entry.isParserMatch) colors.dangerBg else colors.outline
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("diagnostics_packet_row_${entry.id}")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = timeText,
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = colors.textMuted
                )
                Surface(
                    color = dirBg,
                    shape = RoundedCornerShape(5.dp)
                ) {
                    Text(
                        text = entry.direction.badge,
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = dirFg,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = entry.characteristicUuid,
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp,
                    color = colors.accent,
                    fontWeight = FontWeight.SemiBold
                )
                if (entry.byteCount > 0) {
                    Text(
                        text = "${entry.byteCount}B",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = colors.textSecondary
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (entry.direction == BlePacketDirection.RX_NOTIFY ||
                    entry.direction == BlePacketDirection.RX_READ
                ) {
                    Surface(
                        color = if (entry.isParserMatch) colors.successBg else colors.dangerBg,
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Text(
                            text = if (entry.isParserMatch) "MATCH" else "MISSED",
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (entry.isParserMatch) colors.onSuccess else colors.onDanger,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Text(
                text = entry.hexBytes,
                fontFamily = MonoFontFamily,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                modifier = Modifier.fillMaxWidth()
            )

            if (entry.asciiPreview.isNotBlank()) {
                Surface(
                    color = colors.cardElevated,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "ASCII: ${entry.asciiPreview}",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = colors.accent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            HorizontalDivider(color = colors.divider.copy(alpha = 0.5f))

            Text(
                text = entry.parseSummary,
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = if (!entry.isParserMatch) colors.warningAccent else colors.textSecondary
            )
        }
    }
}

private val CAR_HARDWARE_SNOOP_BADGE_SPECS: List<Pair<CarHardwareChannel, String>> = listOf(
    CarHardwareChannel.MODEL to "Model",
    CarHardwareChannel.ENERGY_PROFILE to "EnergyProfile",
    CarHardwareChannel.ENERGY_LEVEL to "EnergyLevel",
    CarHardwareChannel.SPEED to "Speed",
    CarHardwareChannel.MILEAGE to "Mileage",
    CarHardwareChannel.TOLL_CARD to "TollCard",
    CarHardwareChannel.CAR_HARDWARE_LOCATION to "Location",
    CarHardwareChannel.ACCELEROMETER to "Accel",
    CarHardwareChannel.GYROSCOPE to "Gyro",
    CarHardwareChannel.COMPASS to "Compass"
)

@Composable
private fun DiagnosticsCarHardwareSnoopCard(
    snoopEnabled: Boolean,
    bufferUsedBytes: Long,
    channelStates: Map<CarHardwareChannel, CarHardwareChannelSnapshot>,
    statusFeedback: String?,
    statusFeedbackIsError: Boolean,
    isSharing: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onShareLog: () -> Unit,
    onClearLog: () -> Unit,
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val maxBytes = CarHardwareSnoopLogger.MAX_TOTAL_BYTES.coerceAtLeast(1L)
    val clampedBytes = bufferUsedBytes.coerceIn(0L, maxBytes)
    val usedMb = clampedBytes / 1_048_576.0
    val maxMb = maxBytes / 1_048_576.0
    val usageFraction = (clampedBytes.toDouble() / maxBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    val usageReadout = remember(clampedBytes) {
        String.format(Locale.US, "%.1f MB / %.1f MB", usedMb, maxMb)
    }
    val liveChannelCount = remember(channelStates) {
        CAR_HARDWARE_SNOOP_BADGE_SPECS.count { (channel, _) ->
            channelStates[channel]?.status == CarHardwareChannelStatus.SUCCESS
        }
    }
    val hasErrorOrDeniedChannel = remember(channelStates) {
        channelStates.values.any {
            it.status == CarHardwareChannelStatus.ERROR || it.status == CarHardwareChannelStatus.DENIED
        }
    }
    val hasAnyChannelActivity = remember(channelStates) {
        channelStates.values.any {
            it.status != CarHardwareChannelStatus.UNKNOWN || it.sampleCount > 0L
        }
    }
    val severity = when {
        hasErrorOrDeniedChannel || usageFraction >= 0.95f -> DiagnosticsRollupSeverity.ERROR
        usageFraction >= 0.75f || statusFeedbackIsError -> DiagnosticsRollupSeverity.WARN
        else -> DiagnosticsRollupSeverity.OK
    }
    val barColor = when {
        usageFraction >= 0.95f -> LaserCrimson
        usageFraction >= 0.75f -> RadarAmber
        snoopEnabled -> SignalEmerald
        else -> colors.accent
    }
    val headerSummary = if (snoopEnabled) {
        "ON • $usageReadout • $liveChannelCount/10 live"
    } else {
        "OFF • $usageReadout"
    }

    DiagnosticsAccordionCard(
        title = "AA CARHARDWARE SNOOP LOG",
        summaryOneLine = headerSummary,
        expanded = expanded,
        onToggle = onToggleExpanded,
        testTag = "diagnostics_car_hw_snoop_card",
        icon = Icons.Default.DirectionsCar,
        severity = severity,
        statusBadgeText = "",
        trailingHeaderContent = {
            Switch(
                checked = snoopEnabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("diagnostics_car_hw_snoop_switch")
            )
        },
        modifier = modifier
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isUnfolded = maxWidth >= 600.dp
            val badgeColumns = if (isUnfolded) 5 else 2

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // FIFO usage bar + readout
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (snoopEnabled) {
                                "Recording CarInfo & CarSensors • $liveChannelCount/10 live"
                            } else {
                                "FIFO RING BUFFER • Standby ($liveChannelCount/10 live)"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (snoopEnabled) SignalEmerald else colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        Text(
                            text = usageReadout,
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.testTag("diagnostics_car_hw_snoop_usage")
                        )
                    }
                    LinearProgressIndicator(
                        progress = { usageFraction },
                        color = barColor,
                        trackColor = colors.cardElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }

                // Live 10-channel sensor availability badge grid (2 cols folded, 5 cols unfolded)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_car_hw_snoop_badges_grid"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CAR_HARDWARE_SNOOP_BADGE_SPECS.chunked(badgeColumns).forEach { rowSpecs ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowSpecs.forEach { (channel, badgeLabel) ->
                                val snap = channelStates[channel]
                                CarHardwareChannelBadge(
                                    channel = channel,
                                    label = badgeLabel,
                                    status = snap?.status ?: CarHardwareChannelStatus.UNKNOWN,
                                    sampleCount = snap?.sampleCount ?: 0L,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat(badgeColumns - rowSpecs.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                // Share Log (.txt) + Clear Log action buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onShareLog,
                        enabled = !isSharing,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_car_hw_snoop_share_button")
                    ) {
                        if (isSharing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Streaming...",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Share CarHardware snoop log",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Share Log (.txt)",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onClearLog,
                        enabled = !isSharing && (clampedBytes > 0L || hasAnyChannelActivity),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_car_hw_snoop_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear CarHardware snoop log",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Clear Log",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                if (!statusFeedback.isNullOrBlank()) {
                    Text(
                        text = statusFeedback,
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = when {
                            statusFeedbackIsError -> LaserCrimson
                            statusFeedback.startsWith("Exported") || statusFeedback.startsWith("Cleared") -> SignalEmerald
                            else -> RadarAmber
                        },
                        modifier = Modifier.testTag("diagnostics_car_hw_snoop_status")
                    )
                }
            }
        }
    }
}

@Composable
private fun CarHardwareChannelBadge(
    channel: CarHardwareChannel,
    label: String,
    status: CarHardwareChannelStatus,
    sampleCount: Long,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val dotColor: Color
    val bgColor: Color
    val borderColor: Color
    val statusTextColor: Color
    val statusCode: String

    when (status) {
        CarHardwareChannelStatus.SUCCESS -> {
            dotColor = SignalEmerald
            bgColor = SignalEmerald.copy(alpha = 0.14f)
            borderColor = SignalEmerald.copy(alpha = 0.55f)
            statusTextColor = SignalEmerald
            statusCode = if (sampleCount > 0L) "LIVE" else "OK"
        }
        CarHardwareChannelStatus.UNAVAILABLE -> {
            dotColor = RadarAmber
            bgColor = RadarAmberDim.copy(alpha = 0.2f)
            borderColor = RadarAmber.copy(alpha = 0.55f)
            statusTextColor = RadarAmber
            statusCode = "UNAV"
        }
        CarHardwareChannelStatus.DENIED -> {
            dotColor = LaserCrimson
            bgColor = LaserCrimsonDim.copy(alpha = 0.22f)
            borderColor = LaserCrimson.copy(alpha = 0.6f)
            statusTextColor = LaserCrimson
            statusCode = "DENY"
        }
        CarHardwareChannelStatus.ERROR -> {
            dotColor = LaserCrimson
            bgColor = LaserCrimsonDim.copy(alpha = 0.22f)
            borderColor = LaserCrimson.copy(alpha = 0.6f)
            statusTextColor = LaserCrimson
            statusCode = "ERR"
        }
        CarHardwareChannelStatus.UNIMPLEMENTED -> {
            dotColor = colors.textMuted
            bgColor = colors.cardElevated
            borderColor = colors.outline.copy(alpha = 0.7f)
            statusTextColor = colors.textMuted
            statusCode = "N/A"
        }
        CarHardwareChannelStatus.UNKNOWN -> {
            dotColor = colors.textMuted.copy(alpha = 0.6f)
            bgColor = colors.cardElevated.copy(alpha = 0.75f)
            borderColor = colors.outline.copy(alpha = 0.55f)
            statusTextColor = colors.textSecondary
            statusCode = "--"
        }
    }

    Surface(
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.testTag("diagnostics_car_hw_badge_${channel.name.lowercase(Locale.US)}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = statusCode,
                fontFamily = MonoFontFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = statusTextColor,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}
