package com.example.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.auto.AutoViewportMetrics
import com.example.auto.CarHardwareSnoopLogger
import com.example.service.ClusterPacketMirrorGateState
import com.example.service.ClusterPacketMirrorSnapshot
import com.example.service.CrashRingBuffer
import com.example.service.CrashRingEntry
import com.example.service.DEFAULT_ROAD_CONTROL_RADIUS_MI
import com.example.service.DiagnosticBundleExporter
import com.example.service.LinearAccelHealthSnapshot
import com.example.service.LinearAccelHealthState
import com.example.service.LoopBeatAction
import com.example.service.LoopDetectorProfile
import com.example.service.LoopParseOutcome
import com.example.service.LoopScriptSchema
import com.example.service.MapTileCacheStats
import com.example.service.ReplayBogeyPreset
import com.example.service.ReplayFaultMode
import com.example.service.RoadControlLearningEngine
import com.example.service.SelfModeDriveReplayEngine
import com.example.service.SelfModeReplayState
import com.example.service.TelemetryGaugeTracker
import com.example.service.TelemetryLogStorageStats
import com.example.service.sanitizeRoadControlRadiusMi
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.ActiveTripTelemetry
import com.example.state.AiKeyTier
import com.example.state.AiModelOverrides
import com.example.state.AiTriageHealthState
import com.example.state.CachedOsmRoadControl
import com.example.state.DriverMode
import com.example.state.LearnedRoadControl
import com.example.state.NavStepPreview
import com.example.state.PollingModeState
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RoadControlCacheSyncState
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.SettingsStore
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryStats
import com.example.state.TomTomApiHealthState
import com.example.state.TomTomHealthStatus
import com.example.state.TrafficCameraDbStatus
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.LaserCrimsonDim
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarAmberDim
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val WZSABRE_PACKAGE_NAME = "app.sabre.wzsabre"

data class DiagnosticsHealthItem(
    val label: String,
    val value: String,
    val isOk: Boolean,
    val badgeText: String = if (isOk) "[OK]" else "[WARN]"
)

/**
 * Pure-JVM presentation model mapping [LinearAccelHealthSnapshot] to its Diagnostics status label,
 * calm informational badge, and [DiagnosticsRollupSeverity].
 * - `ACTIVE_STREAMING` -> `[OK]` / `OK`
 * - `ACCELEROMETER_FALLBACK` -> `[FALLBACK]` / `OK`
 * - `IDLE_PAUSED` -> `[IDLE]` / `OK`
 * - `HARDWARE_UNAVAILABLE` -> `[WARN]` / `WARN`
 */
data class LinearAccelDiagnosticsDisplay(
    val statusLabel: String,
    val badgeText: String,
    val severity: DiagnosticsRollupSeverity
) {
    val isOk: Boolean
        get() = severity == DiagnosticsRollupSeverity.OK
}

fun resolveLinearAccelDiagnosticsDisplay(
    snapshot: LinearAccelHealthSnapshot,
    slotMode: TelemetrySlotMode = TelemetrySlotMode.BOTH
): LinearAccelDiagnosticsDisplay = when (snapshot.state) {
    LinearAccelHealthState.ACTIVE_STREAMING -> LinearAccelDiagnosticsDisplay(
        statusLabel = "50 Hz Streaming",
        badgeText = "[OK]",
        severity = DiagnosticsRollupSeverity.OK
    )
    LinearAccelHealthState.ACCELEROMETER_FALLBACK -> LinearAccelDiagnosticsDisplay(
        statusLabel = "Active (Accelerometer Fallback)",
        badgeText = "[FALLBACK]",
        severity = DiagnosticsRollupSeverity.OK
    )
    LinearAccelHealthState.IDLE_PAUSED -> LinearAccelDiagnosticsDisplay(
        statusLabel = when {
            !slotMode.isEnabled -> "Paused (Gauge Off)"
            snapshot.reason.contains("replay", ignoreCase = true) -> "Paused (Synthetic Replay)"
            else -> "Ready (Idle while parked)"
        },
        badgeText = "[IDLE]",
        severity = DiagnosticsRollupSeverity.OK
    )
    LinearAccelHealthState.HARDWARE_UNAVAILABLE -> LinearAccelDiagnosticsDisplay(
        statusLabel = "Hardware Unavailable (No IMU)",
        badgeText = "[WARN]",
        severity = DiagnosticsRollupSeverity.WARN
    )
}

/**
 * Immutable, zero-polling diagnostic snapshot assembled from existing in-memory/persisted
 * flows plus one-shot system service checks on screen entry or manual refresh.
 */
data class DiagnosticsSystemSnapshot(
    val capturedAtMs: Long = System.currentTimeMillis(),
    val versionName: String = BuildConfig.VERSION_NAME,
    val versionCode: Int = BuildConfig.VERSION_CODE,
    val applicationId: String = BuildConfig.APPLICATION_ID,
    val driverMode: DriverMode = DriverMode.DEFAULT_UPGRADE_MODE,
    // 1. Permissions & Power
    val locationModeItem: DiagnosticsHealthItem,
    val bluetoothPermItem: DiagnosticsHealthItem,
    val notificationsPermItem: DiagnosticsHealthItem,
    val microphonePermItem: DiagnosticsHealthItem,
    val androidAutoCarDataItem: DiagnosticsHealthItem = buildAndroidAutoCarDataHealthItem(
        carFuelGranted = true,
        carMileageGranted = true
    ),
    val radarHudBatteryItem: DiagnosticsHealthItem,
    val wzSabreBatteryItem: DiagnosticsHealthItem,
    // 2. Android Auto & Cluster Snapshot
    val aaSessionItem: DiagnosticsHealthItem,
    val aaSurfaceSync3GateItem: DiagnosticsHealthItem,
    val aaViewportBezelTrimsItem: DiagnosticsHealthItem = DiagnosticsHealthItem(
        label = "AA Viewport & Bezel Trims",
        value = "No AA Viewport Captured Yet • Trims: ${AaVehicleDisplayConfig.DEFAULT.formatCompactSummary()}",
        isOk = true
    ),
    val activeVehicleItem: DiagnosticsHealthItem,
    val clusterTbtModeItem: DiagnosticsHealthItem,
    val lastTripUpdateItem: DiagnosticsHealthItem,
    // 3. Phase 5 Sensors & 25 MB FIFO Buffer
    val gpsAccuracyFixItem: DiagnosticsHealthItem,
    val coldStartAltGateItem: DiagnosticsHealthItem,
    val barometerSensorItem: DiagnosticsHealthItem,
    val linearAccelCalibItem: DiagnosticsHealthItem,
    val fifoBufferUsageItem: DiagnosticsHealthItem,
    // 4. API & 21-Day Tile Cache Health
    val tomTomApiItem: DiagnosticsHealthItem,
    val firebaseAppCheckItem: DiagnosticsHealthItem,
    val tileCacheSummaryItem: DiagnosticsHealthItem,
    val tileCacheTtlSavingsItem: DiagnosticsHealthItem,
    val trafficCameraCacheItem: DiagnosticsHealthItem,
    // 5. BLE & SABRE IPC Summary lines for Full System Snapshot clipboard export
    val detectorSummaryLine: String = "None [STANDALONE_GPS]",
    val bleSummaryLine: String,
    val sabreSummaryLine: String,
    val aiCopilotModelId: String = RadarAppState.aiCopilotModelId.value,
    val aiTaggingModelId: String = RadarAppState.aiTaggingModelId.value,
    val roadControlCacheItem: DiagnosticsHealthItem = DiagnosticsHealthItem(
        label = "OSM Road Control Cache",
        value = "TL 0 • STOP 0 • Total 0 • Ignored 0",
        isOk = true,
        badgeText = "[IDLE]"
    )
) {
    val permissionsAndPowerItems: List<DiagnosticsHealthItem>
        get() = listOf(
            locationModeItem,
            bluetoothPermItem,
            notificationsPermItem,
            microphonePermItem,
            androidAutoCarDataItem,
            radarHudBatteryItem,
            wzSabreBatteryItem
        )

    val aaAndClusterItems: List<DiagnosticsHealthItem>
        get() = listOf(
            aaSessionItem,
            aaSurfaceSync3GateItem,
            aaViewportBezelTrimsItem,
            activeVehicleItem,
            clusterTbtModeItem,
            lastTripUpdateItem
        )

    val phase5SensorItems: List<DiagnosticsHealthItem>
        get() = listOf(
            gpsAccuracyFixItem,
            coldStartAltGateItem,
            barometerSensorItem,
            linearAccelCalibItem,
            fifoBufferUsageItem
        )

    val apiAndTileCacheItems: List<DiagnosticsHealthItem>
        get() = listOf(
            tomTomApiItem,
            firebaseAppCheckItem,
            tileCacheSummaryItem,
            tileCacheTtlSavingsItem,
            trafficCameraCacheItem,
            roadControlCacheItem
        )

    fun formatFullSystemSnapshotReport(): String {
        val tsFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return buildString {
            appendLine("=== RadarHUD Full System Snapshot ===")
            appendLine("Generated: ${tsFormatter.format(Date(capturedAtMs))}")
            appendLine("Build / Version: v$versionName (Build $versionCode)")
            appendLine("Package: $applicationId")
            appendLine("Driver Mode: ${driverMode.name}")
            appendLine("Detector: $detectorSummaryLine")
            appendLine()
            appendLine("[Permissions & Power Health]")
            permissionsAndPowerItems.forEach { item ->
                appendLine("- ${item.label}: ${item.badgeText} ${item.value}")
            }
            appendLine()
            appendLine("[Android Auto & Cluster Snapshot]")
            aaAndClusterItems.forEach { item ->
                appendLine("- ${item.label}: ${item.badgeText} ${item.value}")
            }
            appendLine()
            appendLine("[BLE & SABRE IPC Summary]")
            appendLine("- Detector: $detectorSummaryLine")
            appendLine("- Radar BLE: $bleSummaryLine")
            appendLine("- WzSabre IPC: $sabreSummaryLine")
            appendLine()
            appendLine("[Phase 5 Sensors & 25 MB FIFO Buffer]")
            phase5SensorItems.forEach { item ->
                appendLine("- ${item.label}: ${item.badgeText} ${item.value}")
            }
            appendLine()
            appendLine("[API & 21-Day Tile Cache Status]")
            apiAndTileCacheItems.forEach { item ->
                appendLine("- ${item.label}: ${item.badgeText} ${item.value}")
            }
            appendLine("AI Models: Co-Pilot=$aiCopilotModelId | Tagging=$aiTaggingModelId")
        }.trimEnd().let { com.example.service.ApiKeyVault.redactSecrets(it) }
    }
}

/**
 * Pure-JVM helper building the Android Auto CarHardware energy/mileage permission health row
 * without requiring an Android [Context].
 */
internal fun buildAndroidAutoCarDataHealthItem(
    carFuelGranted: Boolean,
    carMileageGranted: Boolean
): DiagnosticsHealthItem = when {
    carFuelGranted && carMileageGranted -> DiagnosticsHealthItem(
        label = "Android Auto Car Data",
        value = "Granted (EV / Fuel & Mileage)",
        isOk = true
    )
    carFuelGranted && !carMileageGranted -> DiagnosticsHealthItem(
        label = "Android Auto Car Data",
        value = "CAR_FUEL Granted (Mileage Denied)",
        isOk = true
    )
    else -> DiagnosticsHealthItem(
        label = "Android Auto Car Data",
        value = "Denied (Enable Car Info Permission for EV / Fuel)",
        isOk = false
    )
}

/**
 * Pure-JVM helper building the `OSM Road Control Cache` health row (`[AUD-120-04]`) for Phone
 * Diagnostics and `system_snapshot.txt` export without requiring an Android [Context].
 */
@Suppress("UNUSED_PARAMETER")
internal fun buildRoadControlCacheHealthItem(
    syncState: RoadControlCacheSyncState,
    cachedOsmControls: List<CachedOsmRoadControl>,
    learnedControls: List<LearnedRoadControl>,
    ignoredConfirmedCount: Int = 0,
    ignoredPendingCount: Int = 0,
    rawCachedTrafficLightCount: Int? = null,
    rawCachedStopSignCount: Int? = null,
    radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
    weeklyWifiEnabled: Boolean = true,
    showRoadControlsEnabled: Boolean = true,
    nowMs: Long = System.currentTimeMillis()
): DiagnosticsHealthItem {
    val tlCount = (rawCachedTrafficLightCount?.takeIf { it > 0 || cachedOsmControls.isEmpty() }
        ?: cachedOsmControls.count { it.controlType == RoadControlType.TRAFFIC_LIGHT })
        .coerceAtLeast(0)
    val stopCount = (rawCachedStopSignCount?.takeIf { it > 0 || cachedOsmControls.isEmpty() }
        ?: cachedOsmControls.count { it.controlType == RoadControlType.STOP_SIGN })
        .coerceAtLeast(0)
    val total = tlCount + stopCount
    val safeIgnoredConfirmed = ignoredConfirmedCount.coerceAtLeast(0)
    val safeIgnoredPending = ignoredPendingCount.coerceAtLeast(0)
    val activeLearnedControls = learnedControls.filter {
        !it.userDeleted && it.status != RoadControlStatus.DISMISSED
    }
    val activeLearned = activeLearnedControls.size
    val lockedCount = activeLearnedControls.count { it.userLocked }
    val safeRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles)
    val weeklyLabel = if (weeklyWifiEnabled) "ON" else "OFF"
    val lastUpdatedLabel = if (syncState.lastSyncEpochMs > 0L) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(syncState.lastSyncEpochMs))
    } else {
        "Never"
    }
    val providerLabel = syncState.lastProviderName?.trim()?.takeIf { it.isNotEmpty() }
    val sourceSuffix = providerLabel?.let { " • Source: $it" }.orEmpty()
    val sanitizedError = syncState.lastError
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { com.example.service.ApiKeyVault.redactSecrets(it).trim() }
        ?.takeIf { it.isNotEmpty() }
    val errorSuffix = sanitizedError?.let { " • Last error: $it" }.orEmpty()
    val formattedValue =
        "TL $tlCount • STOP $stopCount • Total $total • " +
            "Ignored $safeIgnoredConfirmed (Pending $safeIgnoredPending) • " +
            "Learned $activeLearned (Locked $lockedCount) • " +
            "Radius $safeRadiusMi mi • " +
            "Weekly Wi-Fi $weeklyLabel • " +
            "Last Updated: $lastUpdatedLabel$sourceSuffix$errorSuffix"

    val hasCachedOrSyncedData = total > 0 || syncState.lastSyncEpochMs > 0L
    val isOk = when {
        !showRoadControlsEnabled -> true
        hasCachedOrSyncedData -> true
        sanitizedError != null -> false
        else -> true
    }
    val badgeText = when {
        !showRoadControlsEnabled -> "[OFF]"
        hasCachedOrSyncedData -> if (
            com.example.service.OverpassCameraClient.isFallbackLabel(providerLabel)
        ) {
            "[FALLBACK]"
        } else {
            "[OK]"
        }
        sanitizedError != null -> "[WARN]"
        else -> "[IDLE]"
    }
    return DiagnosticsHealthItem(
        label = "OSM Road Control Cache",
        value = formattedValue,
        isOk = isOk,
        badgeText = badgeText
    )
}

/**
 * Builds a deterministic [DiagnosticsSystemSnapshot] without starting any background polling loops.
 */
fun buildDiagnosticsSystemSnapshot(
    context: Context?,
    permissions: PermissionStatusSnapshot? = null,
    carSessionActive: Boolean = false,
    carWasConnectedInSession: Boolean = false,
    autoSurfaceWidthPx: Int = 0,
    autoSurfaceHeightPx: Int = 0,
    autoSurfaceDpi: Int = 0,
    activeVehicleProfile: VehicleProfile = VehicleProfile.defaultStandalone(),
    connectedVehicleIdentity: VehicleIdentity? = null,
    settings: RadarHudSettings = RadarHudSettings(),
    driverMode: DriverMode = RadarAppState.driverMode.value,
    activeDestination: RouteDestination? = null,
    navStepPreview: NavStepPreview? = null,
    activeTrip: ActiveTripTelemetry = ActiveTripTelemetry(),
    currentLocation: Location? = null,
    telemetryGaugeState: TelemetryGaugeState = TelemetryGaugeState(),
    telemetryLogStorageStats: TelemetryLogStorageStats = TelemetryLogStorageStats(),
    tomTomApiHealth: TomTomApiHealthState = TomTomApiHealthState(),
    aiTriageHealth: AiTriageHealthState = AiTriageHealthState(),
    mapTileCacheStats: MapTileCacheStats = MapTileCacheStats(),
    trafficCameraDbStatus: TrafficCameraDbStatus = RadarAppState.trafficCameraDbStatus.value,
    unidenState: UnidenConnectionState = UnidenConnectionState.Disconnected,
    detectorCapabilities: com.example.state.DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
    telemetryStats: TelemetryStats = TelemetryStats(),
    totalBlePacketsCaptured: Long = 0L,
    unmappedBlePacketsCount: Int = 0,
    unidenAutomation: UnidenAutomationState = UnidenAutomationState(),
    pollingMode: PollingModeState = PollingModeState(),
    sabreIpc: RadarAppState.SabreIpcDiagnostics = RadarAppState.SabreIpcDiagnostics(),
    aiCopilotModelId: String = RadarAppState.aiCopilotModelId.value,
    aiTaggingModelId: String = RadarAppState.aiTaggingModelId.value,
    nowMs: Long = System.currentTimeMillis(),
    linearAccelHealth: LinearAccelHealthSnapshot? = telemetryGaugeState.linearAccelHealth,
    aaViewportSnapshot: AaViewportDiagnosticsSnapshot? = RadarAppState.aaViewportDiagnostics.value,
    carFuelGrantedOverride: Boolean? = null,
    carMileageGrantedOverride: Boolean? = null
): DiagnosticsSystemSnapshot {
    val timeOnlyFormatter = SimpleDateFormat("HH:mm:ss", Locale.US)

    // 1. Permissions & Power checks
    val fineGranted = permissions?.fineLocationGranted ?: (context?.let {
        ContextCompat.checkSelfPermission(it, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    } ?: true)
    val coarseGranted = fineGranted || (context?.let {
        ContextCompat.checkSelfPermission(it, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    } ?: false)
    val bgLocationGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && context != null) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        fineGranted
    }

    val locationModeItem = when {
        fineGranted && bgLocationGranted -> DiagnosticsHealthItem(
            label = "Location Mode",
            value = "Fine + All-the-Time (Background)",
            isOk = true
        )
        fineGranted -> DiagnosticsHealthItem(
            label = "Location Mode",
            value = "Fine (While Using App / Foreground Service)",
            isOk = true
        )
        coarseGranted -> DiagnosticsHealthItem(
            label = "Location Mode",
            value = "Coarse Only (Enable Precise Location)",
            isOk = false
        )
        else -> DiagnosticsHealthItem(
            label = "Location Mode",
            value = "Missing Location Permission",
            isOk = false
        )
    }

    val btScanGranted = permissions?.bluetoothScanGranted ?: true
    val btConnGranted = permissions?.bluetoothConnectGranted ?: true
    val btOk = btScanGranted && btConnGranted
    val bluetoothPermItem = DiagnosticsHealthItem(
        label = "Bluetooth (BLE & HFP)",
        value = if (btOk) "Granted (Scan + Connect)" else "Missing Scan/Connect Permission",
        isOk = btOk
    )

    val notifOk = permissions?.postNotificationsGranted ?: true
    val notificationsPermItem = DiagnosticsHealthItem(
        label = "Notifications",
        value = if (notifOk) "Granted (Foreground HUD & Alerts)" else "Muted / Permission Missing",
        isOk = notifOk
    )

    val micOk = permissions?.recordAudioGranted ?: true
    val microphonePermItem = DiagnosticsHealthItem(
        label = "Microphone",
        value = if (micOk) "Granted (Hands-Free Voice)" else "Missing (Voice Commands Disabled)",
        isOk = micOk
    )

    val carFuelGranted = carFuelGrantedOverride ?: if (context != null) {
        runCatching {
            ContextCompat.checkSelfPermission(
                context,
                CarHardwareSnoopLogger.PERMISSION_CAR_FUEL
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    } else {
        true
    }
    val carMileageGranted = carMileageGrantedOverride ?: if (context != null) {
        runCatching {
            ContextCompat.checkSelfPermission(
                context,
                CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    } else {
        true
    }
    val androidAutoCarDataItem = buildAndroidAutoCarDataHealthItem(
        carFuelGranted = carFuelGranted,
        carMileageGranted = carMileageGranted
    )

    val powerManager = context?.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val radarHudUnrestricted = runCatching {
        if (powerManager != null && context != null) {
            powerManager.isIgnoringBatteryOptimizations(context.packageName)
        } else {
            false
        }
    }.getOrDefault(false)

    val radarHudBatteryItem = DiagnosticsHealthItem(
        label = "RadarHUD Battery",
        value = if (radarHudUnrestricted) "Unrestricted" else "Optimized (Recommend Unrestricted)",
        isOk = radarHudUnrestricted
    )

    val sabreInstalled = runCatching {
        if (context != null) {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(WZSABRE_PACKAGE_NAME, 0) != null
        } else {
            !sabreIpc.pluginPackage.isNullOrBlank() || sabreIpc.handshakeConfirmed
        }
    }.getOrElse {
        !sabreIpc.pluginPackage.isNullOrBlank() || sabreIpc.handshakeConfirmed
    }
    val sabreUnrestricted = runCatching {
        if (powerManager != null && sabreInstalled) {
            powerManager.isIgnoringBatteryOptimizations(WZSABRE_PACKAGE_NAME)
        } else {
            false
        }
    }.getOrDefault(false)

    val wzSabreBatteryItem = when {
        sabreInstalled && sabreUnrestricted -> DiagnosticsHealthItem(
            label = "WzSabre ($WZSABRE_PACKAGE_NAME)",
            value = "Installed • Battery Unrestricted",
            isOk = true
        )
        sabreInstalled -> DiagnosticsHealthItem(
            label = "WzSabre ($WZSABRE_PACKAGE_NAME)",
            value = "Installed • Battery Optimized (Set Unrestricted)",
            isOk = false
        )
        else -> DiagnosticsHealthItem(
            label = "WzSabre ($WZSABRE_PACKAGE_NAME)",
            value = "Not Installed / Optional Companion",
            isOk = false
        )
    }

    // 2. Android Auto & Cluster Snapshot
    val aaSessionItem = when {
        carSessionActive -> DiagnosticsHealthItem(
            label = "Head-Unit Session",
            value = "Connected (Active Android Auto Session)",
            isOk = true
        )
        carWasConnectedInSession -> DiagnosticsHealthItem(
            label = "Head-Unit Session",
            value = "Disconnected (Previous Session Recorded)",
            isOk = true
        )
        else -> DiagnosticsHealthItem(
            label = "Head-Unit Session",
            value = "Standby (Phone Companion Active)",
            isOk = true
        )
    }

    val resolvedSurfaceW = autoSurfaceWidthPx.takeIf { it > 0 } ?: aaViewportSnapshot?.surfaceWidthPx ?: 0
    val resolvedSurfaceH = autoSurfaceHeightPx.takeIf { it > 0 } ?: aaViewportSnapshot?.surfaceHeightPx ?: 0
    val resolvedSurfaceDpi = autoSurfaceDpi.takeIf { it > 0 } ?: aaViewportSnapshot?.surfaceDpi ?: 0
    val hasSurfaceDims = resolvedSurfaceW > 0 && resolvedSurfaceH > 0
    val shortEdgePx = if (hasSurfaceDims) minOf(resolvedSurfaceW, resolvedSurfaceH) else 0
    val effectiveDpi = if (resolvedSurfaceDpi > 0) resolvedSurfaceDpi else 160
    val sync3GateApplies = if (hasSurfaceDims) {
        shortEdgePx <= AutoViewportMetrics.COMPACT_LOW_DPI_SHORT_EDGE_PX ||
            effectiveDpi <= AutoViewportMetrics.COMPACT_LOW_DPI_MAX_DPI
    } else {
        activeVehicleProfile.id == VehicleProfile.PRESET_FORD_FLEX_ID
    }
    val aaSurfaceText = if (hasSurfaceDims) {
        "${resolvedSurfaceW}×${resolvedSurfaceH}px @ ${effectiveDpi}dpi • " +
            "SYNC 3 Gate (<=520px || <=160dpi): ${if (sync3GateApplies) "APPLIES" else "Standard"}"
    } else {
        "No Active Surface • SYNC 3 Gate (<=520px || <=160dpi): ${if (sync3GateApplies) "APPLIES (Profile)" else "Standby"}" +
            " • AA Gauge: ${if (settings.showTelemetryGaugeOnAuto) "ON" else "OFF"}"
    }
    val aaSurfaceSync3GateItem = DiagnosticsHealthItem(
        label = "AA Surface & SYNC 3 Gate",
        value = aaSurfaceText,
        isOk = true
    )

    val activeAaDisplayConfigSummary = activeVehicleProfile.toAaDisplayConfig().formatCompactSummary()
    val validAaViewport = aaViewportSnapshot?.takeIf { it.hasValidSurface }
    val aaViewportBezelTrimsValue = if (validAaViewport != null) {
        val viewportDpi = if (validAaViewport.surfaceDpi > 0) validAaViewport.surfaceDpi else effectiveDpi
        val safeVehicleKey = DiagnosticBundleExporter.sanitizeAaVehicleKey(
            rawKey = validAaViewport.activeVehicleKey,
            fallbackProfile = activeVehicleProfile
        )
        "${validAaViewport.sourceBadge} • " +
            "${validAaViewport.surfaceWidthPx}×${validAaViewport.surfaceHeightPx}px @ ${viewportDpi}dpi • " +
            "vis=${validAaViewport.visibleBounds.formatCompact()} • " +
            "stable=${validAaViewport.stableBounds.formatCompact()} • " +
            "${validAaViewport.formatSanitizeSafeSummaryLine()} • " +
            "shape=${validAaViewport.detectedShape.name}->${validAaViewport.effectiveShape.name} • " +
            "wing=${validAaViewport.useRightWingOverhang} • " +
            "key=$safeVehicleKey • " +
            activeAaDisplayConfigSummary
    } else {
        "No AA Viewport Captured Yet • Trims: $activeAaDisplayConfigSummary"
    }
    val aaViewportBezelTrimsItem = DiagnosticsHealthItem(
        label = "AA Viewport & Bezel Trims",
        value = aaViewportBezelTrimsValue,
        isOk = true
    )

    val vehicleSlotLabel = when {
        activeVehicleProfile.isStandaloneDefault -> "Standalone"
        activeVehicleProfile.isRentalGuest -> "Guest (45-Day)"
        else -> "Garage (Pinned)"
    }
    val scaleText = String.format(Locale.US, "%.2fx", activeVehicleProfile.effectiveMapIconScale())
        .replace(".00x", ".0x")
        .replace(".50x", ".5x")
    val rawVehicleDisplayName = activeVehicleProfile.displayName.trim()
    val safeVehicleDisplayName = if (
        rawVehicleDisplayName.startsWith("bt:", ignoreCase = true) ||
        rawVehicleDisplayName.startsWith("btname:", ignoreCase = true)
    ) {
        DiagnosticBundleExporter.sanitizeAaVehicleKey("", fallbackProfile = activeVehicleProfile)
    } else {
        activeVehicleProfile.displayName
    }
    val activeVehicleItem = DiagnosticsHealthItem(
        label = "Active Vehicle Profile",
        value = "$safeVehicleDisplayName • $vehicleSlotLabel • Scale $scaleText",
        isOk = true
    )

    val clusterTbtModeItem = DiagnosticsHealthItem(
        label = "Cluster TBT Mode",
        value = "Continuous Full-Trip (1 Hz Continuous Stream)",
        isOk = true
    )

    val lastTripValue = when {
        navStepPreview != null -> {
            val distLabel = formatDiagnosticsDistance(navStepPreview.distanceMeters, settings.useMetricUnits)
            val remLabel = formatDiagnosticsDistance(navStepPreview.remainingMeters, settings.useMetricUnits)
            val road = navStepPreview.roadName.ifBlank { activeDestination?.name ?: "Active Route" }
            val tsLabel = if (activeTrip.startedAtMs > 0L) {
                timeOnlyFormatter.format(Date(nowMs))
            } else {
                "Live"
            }
            "Next turn $distLabel ($remLabel rem) on $road • Updated $tsLabel"
        }
        activeDestination != null -> {
            "Routing to ${activeDestination.name} • Awaiting step preview"
        }
        activeTrip.distanceMiles > 0.0 -> {
            val drivenLabel = if (settings.useMetricUnits) {
                String.format(Locale.US, "%.1f km", activeTrip.distanceMiles * 1.609344)
            } else {
                String.format(Locale.US, "%.1f mi", activeTrip.distanceMiles)
            }
            "Free-Drive Session ($drivenLabel driven)"
        }
        else -> "No Active Route (Free-Drive Standby)"
    }
    val lastTripUpdateItem = DiagnosticsHealthItem(
        label = "Last Trip Update",
        value = lastTripValue,
        isOk = true
    )

    // 3. Phase 5 Sensors & 25 MB FIFO Buffer
    val hasGpsFix = currentLocation != null
    val gpsAccuracyMeters = currentLocation?.takeIf { it.hasAccuracy() }?.accuracy
    val gpsFixAgeSec = currentLocation?.time?.takeIf { it > 0L }?.let { locTime ->
        ((nowMs - locTime).coerceAtLeast(0L) / 1000L)
    }
    val gpsAccuracyOk = hasGpsFix && (gpsAccuracyMeters == null || gpsAccuracyMeters < 15f)
    val gpsValue = if (hasGpsFix) {
        val accPart = gpsAccuracyMeters?.let { String.format(Locale.US, "±%.1f m", it) } ?: "Fix Acquired"
        val agePart = gpsFixAgeSec?.let { "${it}s ago" } ?: "Live"
        "$accPart • Age $agePart"
    } else {
        "No Active Fix (Awaiting GPS Lock)"
    }
    val gpsAccuracyFixItem = DiagnosticsHealthItem(
        label = "GPS Accuracy & Fix Age",
        value = gpsValue,
        isOk = gpsAccuracyOk
    )

    val isAltLocked = telemetryGaugeState.isAltitudeLocked
    val formattedAlt = telemetryGaugeState.currentAltitudeMeters?.takeIf { isAltLocked && it.isFinite() }?.let { altM ->
        if (settings.useMetricUnits) {
            String.format(Locale.US, "%d m", altM.roundToInt())
        } else {
            String.format(Locale.US, "%d ft", (altM * TelemetryGaugeState.METERS_TO_FEET).roundToInt())
        }
    } ?: "ALT --"
    val coldStartAltGateItem = DiagnosticsHealthItem(
        label = "< 15m Cold-Start ALT Gate",
        value = if (isAltLocked) {
            "LOCKED (< 15m met • Displaying $formattedAlt)"
        } else {
            "GATE ACTIVE (Holding ALT -- until GPS accuracy < 15m)"
        },
        isOk = isAltLocked
    )

    val hasBarometerHw = telemetryGaugeState.hasBarometerHardware || runCatching {
        val sm = context?.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        sm?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null
    }.getOrDefault(false)
    val baroFusionLabel = when {
        telemetryGaugeState.isBarometricAltitude -> "Baro + GPS Complementary Filter ($formattedAlt)"
        hasBarometerHw -> "Sensor.TYPE_PRESSURE Present • Standing By ($formattedAlt)"
        else -> "No TYPE_PRESSURE Sensor • GPS-Only Mode ($formattedAlt)"
    }
    val barometerSensorItem = DiagnosticsHealthItem(
        label = "Barometer (TYPE_PRESSURE)",
        value = baroFusionLabel,
        isOk = hasBarometerHw || isAltLocked
    )

    val calibTimePart = if (telemetryGaugeState.lastCalibratedAtMs > 0L) {
        "Calibrated ${timeOnlyFormatter.format(Date(telemetryGaugeState.lastCalibratedAtMs))}"
    } else {
        "Default Zero"
    }
    val resolvedLinearAccelHealth = linearAccelHealth ?: telemetryGaugeState.linearAccelHealth ?: run {
        val sm = context?.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val hasLinHw = runCatching {
            sm?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) != null
        }.getOrDefault(false)
        val hasAccHw = runCatching {
            sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
        }.getOrDefault(false)
        val isActiveSession = carSessionActive || telemetryGaugeState.sensorsActive
        TelemetryGaugeTracker.evaluateLinearAccelHealth(
            hardwareProbed = sm != null && (hasLinHw || hasAccHw || isActiveSession),
            hasLinearAccelHardware = hasLinHw,
            hasFallbackAccelHardware = hasAccHw,
            isLinearAccelRegistered = telemetryGaugeState.sensorsActive && hasLinHw,
            isFallbackAccelRegistered = telemetryGaugeState.sensorsActive && !hasLinHw && hasAccHw,
            slotMode = telemetryGaugeState.slotMode,
            isSessionIdle = telemetryGaugeState.isSessionIdle,
            isSyntheticReplayActive = RadarAppState.isSimulationLoopActive.value ||
                SelfModeDriveReplayEngine.isSyntheticReplayActive(),
            nowMs = nowMs
        )
    }
    val linearAccelDisplay = resolveLinearAccelDiagnosticsDisplay(
        snapshot = resolvedLinearAccelHealth,
        slotMode = telemetryGaugeState.slotMode
    )
    val linearAccelCalibItem = DiagnosticsHealthItem(
        label = "Linear Accel & Zero Offset",
        value = String.format(
            Locale.US,
            "%s • Zero Lat %+.3fg / Long %+.3fg (%s)",
            linearAccelDisplay.statusLabel,
            telemetryGaugeState.calibrationLatOffsetG,
            telemetryGaugeState.calibrationLongOffsetG,
            calibTimePart
        ),
        isOk = linearAccelDisplay.isOk,
        badgeText = linearAccelDisplay.badgeText
    )

    val fifoPct = String.format(Locale.US, "%.1f%%", telemetryLogStorageStats.usageFraction * 100f)
    val fifoBufferUsageItem = DiagnosticsHealthItem(
        label = "25 MB FIFO Log Buffer",
        value = "${telemetryLogStorageStats.formatUsedSpace()} / ${telemetryLogStorageStats.formatMaxSpace()} ($fifoPct) • " +
            "${telemetryLogStorageStats.sampleCount} samples • ${telemetryLogStorageStats.segmentCount} seg(s) • " +
            "Pruned ${telemetryLogStorageStats.prunedSegmentCount}",
        isOk = telemetryLogStorageStats.usedBytes <= telemetryLogStorageStats.maxBytes
    )

    // 4. API & 21-Day Tile Cache Health
    val vaultState = com.example.service.ApiKeyVault.state.value
    val tomTomKeyPresent = com.example.service.MapsConfig.hasConfiguredTomTomKey()
    val tomTomOk = tomTomKeyPresent &&
        tomTomApiHealth.status != TomTomHealthStatus.KEY_ERROR &&
        tomTomApiHealth.status != TomTomHealthStatus.RATE_LIMIT &&
        tomTomApiHealth.status != TomTomHealthStatus.NETWORK_ERROR &&
        vaultState.tomTomVerification.state != com.example.service.ApiKeyVerificationState.INVALID
    val tomTomHttpPart = tomTomApiHealth.lastHttpCode?.let { " • HTTP $it" } ?: ""
    val tomTomLatPart = tomTomApiHealth.lastLatencyMs?.let { " • ${it}ms" } ?: ""
    val tomTomKeyStateLabel = when {
        vaultState.tomTomVerification.state == com.example.service.ApiKeyVerificationState.INVALID -> "Invalid Key"
        vaultState.tomTomVerification.state == com.example.service.ApiKeyVerificationState.VALID && tomTomKeyPresent -> "Verified"
        vaultState.tomTomSource == com.example.service.ApiKeySource.IN_APP_VAULT -> "Saved"
        vaultState.tomTomSource == com.example.service.ApiKeySource.BUILD_CONFIG -> "Using Build Key"
        else -> "Not Configured"
    }
    val tomTomStatusLabel = when {
        !tomTomKeyPresent -> "Not Configured (Settings → API Keys & Integrations)"
        tomTomApiHealth.status == TomTomHealthStatus.OK -> "$tomTomKeyStateLabel • OK$tomTomHttpPart$tomTomLatPart"
        tomTomApiHealth.status == TomTomHealthStatus.UNCHECKED -> "$tomTomKeyStateLabel • Ready$tomTomHttpPart"
        else -> "$tomTomKeyStateLabel • ${tomTomApiHealth.status.name}$tomTomHttpPart$tomTomLatPart"
    }
    val tomTomApiItem = DiagnosticsHealthItem(
        label = "TomTom Routing & Traffic",
        value = tomTomStatusLabel,
        isOk = tomTomOk
    )

    val geminiReady = vaultState.hasEffectiveGeminiKey
    val geminiKeyStateLabel = when {
        vaultState.geminiVerification.state == com.example.service.ApiKeyVerificationState.INVALID -> "Invalid Key"
        vaultState.geminiVerification.state == com.example.service.ApiKeyVerificationState.VALID && geminiReady -> "Verified"
        vaultState.geminiSource == com.example.service.ApiKeySource.IN_APP_VAULT -> "Saved"
        vaultState.geminiSource == com.example.service.ApiKeySource.BUILD_CONFIG -> "Using Build Key"
        else -> "Not Configured"
    }
    val aiStatusPart = when {
        !geminiReady -> null
        !aiTriageHealth.lastError.isNullOrBlank() ->
            "Warn: ${com.example.service.ApiKeyVault.redactSecrets(aiTriageHealth.lastError)}"
        aiTriageHealth.isAnalyzing -> "Analyzing…"
        aiTriageHealth.lastLatencyMs != null -> "OK (${aiTriageHealth.lastLatencyMs}ms)"
        else -> null
    }
    val geminiModelSummary = "Co-Pilot: $aiCopilotModelId • Tag: $aiTaggingModelId"
    val geminiOk = geminiReady &&
        vaultState.geminiVerification.state != com.example.service.ApiKeyVerificationState.INVALID &&
        aiTriageHealth.lastError.isNullOrBlank()
    val firebaseAppCheckItem = DiagnosticsHealthItem(
        label = "Gemini API (Direct REST)",
        value = listOfNotNull(geminiKeyStateLabel, geminiModelSummary, aiStatusPart).joinToString(" • "),
        isOk = geminiOk
    )

    val tileCacheSummaryItem = DiagnosticsHealthItem(
        label = "MapTileCacheManager",
        value = "${mapTileCacheStats.cachedTileCount} tiles • ${mapTileCacheStats.formattedUsedMb()} / ${mapTileCacheStats.formattedMaxMb()}",
        isOk = !mapTileCacheStats.isClearing
    )

    val tileCacheTtlSavingsItem = DiagnosticsHealthItem(
        label = "21-Day TTL & Saved Quota",
        value = "${mapTileCacheStats.retentionDays}-Day Static TTL Active • " +
            "${mapTileCacheStats.apiCallsSaved} calls saved (${mapTileCacheStats.formattedDataSaved()} • ${mapTileCacheStats.hitRatePercent}% hit)",
        isOk = mapTileCacheStats.retentionDays == 21
    )

    val cameraRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(settings.cameraDownloadRadiusMi)
    val cameraLastUpdatedMs = trafficCameraDbStatus.lastUpdatedMs
    val cameraLastUpdatedLabel = if (cameraLastUpdatedMs > 0L) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(cameraLastUpdatedMs))
    } else {
        "Never"
    }
    val cameraCacheStale = cameraLastUpdatedMs > 0L &&
        (nowMs - cameraLastUpdatedMs) >= com.example.service.TrafficCameraRepository.WEEKLY_REFRESH_INTERVAL_MS
    val cameraCountsSummary = buildString {
        append("SC ${trafficCameraDbStatus.speedCameraCount}")
        append(" • RLC ${trafficCameraDbStatus.redLightCameraCount}")
        if (trafficCameraDbStatus.combinedCameraCount > 0) {
            append(" • Combo ${trafficCameraDbStatus.combinedCameraCount}")
        }
        append(" • Total ${trafficCameraDbStatus.totalCameraCount}")
    }
    val cameraWeeklyLabel = if (settings.cameraWeeklyWifiAutoRefreshEnabled) "Weekly Wi-Fi ON" else "Weekly Wi-Fi OFF"
    val cameraSourceSuffix = trafficCameraDbStatus.lastMirrorLabel
        ?.takeIf { it.isNotBlank() }
        ?.let { " • Source: $it" }
        .orEmpty()
    val cameraFailureSummary = trafficCameraDbStatus.lastFailureSummary
        ?.trim()
        ?.takeIf { it.isNotBlank() }
    val cameraSyncStateSuffix = when {
        trafficCameraDbStatus.isRefreshing ->
            trafficCameraDbStatus.lastRefreshMessage
                ?.takeIf { it.isNotBlank() }
                ?.let { " • $it" }
                .orEmpty()
        trafficCameraDbStatus.lastRefreshWasError ->
            if (cameraFailureSummary != null) {
                " • Last sync failed ($cameraFailureSummary; cache kept)"
            } else {
                " • Last sync failed (cache kept)"
            }
        else -> ""
    }
    val customOverpassUrl = com.example.service.OverpassCameraClient.normalizeCustomEndpointUrl(
        settings.overpassEndpointUrl
    )
    val customOverpassHost = com.example.service.OverpassCameraClient.extractEndpointHost(customOverpassUrl)
    val defaultOverpassHost = com.example.service.OverpassCameraClient.extractEndpointHost(
        com.example.service.OverpassCameraClient.PRIMARY_OVERPASS_URL
    ) ?: "overpass-api.de"
    val overpassEndpointSummary = if (customOverpassHost != null) {
        "Endpoint: Custom ($customOverpassHost)"
    } else {
        "Endpoint: Default ($defaultOverpassHost + 2 fallbacks)"
    }
    val overpassApiKeyStatus = if (vaultState.hasInAppOverpassKey) {
        "API Key: [SET]"
    } else {
        "API Key: [NONE]"
    }
    val osmSyncLogStats = com.example.service.OsmCameraSyncLogger.stats.value
    val osmSyncLogSummary = "Sync Log: ${osmSyncLogStats.formatCompactStatus()}"
    val trafficCameraCacheItem = DiagnosticsHealthItem(
        label = "OSM Traffic Camera Cache",
        value = "$cameraCountsSummary • Radius ${cameraRadiusMi} mi • $cameraWeeklyLabel • Last Updated: $cameraLastUpdatedLabel$cameraSourceSuffix • $overpassEndpointSummary • $overpassApiKeyStatus • $osmSyncLogSummary$cameraSyncStateSuffix",
        isOk = !cameraCacheStale && !trafficCameraDbStatus.lastRefreshWasError,
        badgeText = when {
            trafficCameraDbStatus.isRefreshing -> "[SYNC]"
            trafficCameraDbStatus.lastRefreshWasError -> "[WARN]"
            cameraLastUpdatedMs <= 0L -> "[IDLE]"
            cameraCacheStale -> "[STALE]"
            com.example.service.OverpassCameraClient.isFallbackLabel(
                trafficCameraDbStatus.lastMirrorLabel
            ) -> "[FALLBACK]"
            else -> "[OK]"
        }
    )

    val roadControlSyncState = SettingsStore.roadControlCacheSyncState.value
    val roadControlDiagSnapshot = RoadControlLearningEngine.latestCacheDiagnosticsSnapshot
    val cachedOsmRoadControls = RadarAppState.cachedOsmRoadControls.value
    val learnedRoadControls = RadarAppState.learnedRoadControls.value
    val hasEngineRoadControlCounts =
        roadControlDiagSnapshot.trafficLightCount > 0 || roadControlDiagSnapshot.stopSignCount > 0
    val rawRoadControlTlCount = when {
        hasEngineRoadControlCounts -> roadControlDiagSnapshot.trafficLightCount
        cachedOsmRoadControls.isEmpty() && roadControlSyncState.cachedTrafficLightCount > 0 ->
            roadControlSyncState.cachedTrafficLightCount
        else -> null
    }
    val rawRoadControlStopCount = when {
        hasEngineRoadControlCounts -> roadControlDiagSnapshot.stopSignCount
        cachedOsmRoadControls.isEmpty() && roadControlSyncState.cachedStopSignCount > 0 ->
            roadControlSyncState.cachedStopSignCount
        else -> null
    }
    val roadControlCacheItem = buildRoadControlCacheHealthItem(
        syncState = roadControlSyncState,
        cachedOsmControls = cachedOsmRoadControls,
        learnedControls = learnedRoadControls,
        ignoredConfirmedCount = roadControlDiagSnapshot.ignoredConfirmedCount,
        ignoredPendingCount = roadControlDiagSnapshot.ignoredPendingCount,
        rawCachedTrafficLightCount = rawRoadControlTlCount,
        rawCachedStopSignCount = rawRoadControlStopCount,
        radiusMiles = settings.roadControlDownloadRadiusMi,
        weeklyWifiEnabled = settings.roadControlWeeklyWifiAutoRefreshEnabled,
        showRoadControlsEnabled = settings.showRoadControlsEnabled,
        nowMs = nowMs
    )

    // 5. BLE & SABRE IPC summaries
    val detectorSummaryLine = if (unidenState is UnidenConnectionState.Connected) {
        "${detectorCapabilities.modelName.ifBlank { "Radar Detector" }} [BLE]"
    } else {
        "None [STANDALONE_GPS]"
    }
    val bleConnLabel = when (unidenState) {
        is UnidenConnectionState.Connected -> "Connected (${unidenState.deviceName} ${unidenState.deviceAddress})"
        is UnidenConnectionState.Connecting -> "Connecting (${unidenState.deviceName})"
        is UnidenConnectionState.Scanning -> "Scanning"
        is UnidenConnectionState.PairingRequired -> "Pairing Required"
        is UnidenConnectionState.Error -> "Error (${unidenState.message})"
        UnidenConnectionState.Disconnected -> "Disconnected"
    }
    val rssiText = telemetryStats.rssiDbm?.let { " • RSSI $it dBm" } ?: ""
    val bleSummaryLine = "$bleConnLabel • Log $totalBlePacketsCaptured lines • Session Parsed ${telemetryStats.effectiveSessionAlertsParsed} • " +
        "Unmapped $unmappedBlePacketsCount$rssiText • Mode ${unidenAutomation.activeMode.shortCode} • " +
        "BSM Filtered ${unidenAutomation.bsmFilteredCount}"

    val sabreHandshakeText = when {
        !sabreIpc.lastErrorMessage.isNullOrBlank() -> "ERROR (${sabreIpc.lastErrorMessage})"
        sabreIpc.handshakeConfirmed -> "IPC OK"
        else -> "STANDBY"
    }
    val sabreSummaryLine = "${sabreIpc.pluginName ?: sabreIpc.pluginPackage ?: "No Plugin"} " +
        "${sabreIpc.pluginVersion?.let { "v$it " }.orEmpty()}• $sabreHandshakeText • " +
        "Alerts ${sabreIpc.lastAlertCount} • Timeouts ${sabreIpc.consecutiveFetchTimeouts} • " +
        "Cadence ${if (pollingMode.isSabrePaused) "PAUSED" else "${pollingMode.sabreIntervalSec}s"}"

    return DiagnosticsSystemSnapshot(
        capturedAtMs = nowMs,
        driverMode = driverMode,
        locationModeItem = locationModeItem,
        bluetoothPermItem = bluetoothPermItem,
        notificationsPermItem = notificationsPermItem,
        microphonePermItem = microphonePermItem,
        androidAutoCarDataItem = androidAutoCarDataItem,
        radarHudBatteryItem = radarHudBatteryItem,
        wzSabreBatteryItem = wzSabreBatteryItem,
        aaSessionItem = aaSessionItem,
        aaSurfaceSync3GateItem = aaSurfaceSync3GateItem,
        aaViewportBezelTrimsItem = aaViewportBezelTrimsItem,
        activeVehicleItem = activeVehicleItem,
        clusterTbtModeItem = clusterTbtModeItem,
        lastTripUpdateItem = lastTripUpdateItem,
        gpsAccuracyFixItem = gpsAccuracyFixItem,
        coldStartAltGateItem = coldStartAltGateItem,
        barometerSensorItem = barometerSensorItem,
        linearAccelCalibItem = linearAccelCalibItem,
        fifoBufferUsageItem = fifoBufferUsageItem,
        tomTomApiItem = tomTomApiItem,
        firebaseAppCheckItem = firebaseAppCheckItem,
        tileCacheSummaryItem = tileCacheSummaryItem,
        tileCacheTtlSavingsItem = tileCacheTtlSavingsItem,
        trafficCameraCacheItem = trafficCameraCacheItem,
        detectorSummaryLine = detectorSummaryLine,
        bleSummaryLine = bleSummaryLine,
        sabreSummaryLine = sabreSummaryLine,
        aiCopilotModelId = aiCopilotModelId,
        aiTaggingModelId = aiTaggingModelId,
        roadControlCacheItem = roadControlCacheItem
    )
}

private fun formatDiagnosticsDistance(meters: Int, useMetricUnits: Boolean): String {
    val safeMeters = meters.coerceAtLeast(0)
    return if (useMetricUnits) {
        if (safeMeters < 1000) {
            "$safeMeters m"
        } else {
            String.format(Locale.US, "%.1f km", safeMeters / 1000.0)
        }
    } else {
        val miles = safeMeters / 1609.344
        if (miles < 0.2) {
            "${(safeMeters * 3.2808399).roundToInt()} ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
    }
}

@Composable
fun DiagnosticsSnapshotActionRow(
    snapshotCopiedNotice: Boolean,
    onCopyFullSnapshot: () -> Unit,
    onRefreshSnapshot: () -> Unit,
    modifier: Modifier = Modifier,
    banditModeEnabled: Boolean = false,
    showRefreshButton: Boolean = true
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = onCopyFullSnapshot,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("diagnostics_copy_full_snapshot_button")
            ) {
                Icon(
                    imageVector = if (snapshotCopiedNotice) Icons.Default.CheckCircle else Icons.Default.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        if (banditModeEnabled) {
                            R.string.diagnostics_cb_copy_full_snapshot_button
                        } else {
                            R.string.diagnostics_copy_full_snapshot_button
                        }
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge
                )
            }
            if (showRefreshButton) {
                OutlinedButton(
                    onClick = onRefreshSnapshot,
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
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
        if (snapshotCopiedNotice) {
            Text(
                text = stringResource(R.string.diagnostics_copy_full_snapshot_copied),
                style = MaterialTheme.typography.labelSmall,
                color = SignalEmerald,
                modifier = Modifier.testTag("diagnostics_full_snapshot_copied_notice")
            )
        }
    }
}

/**
 * Narrow-screen-safe (`< 400 dp` friendly) One-Button Diagnostic `.zip` Export card pinned
 * alongside [DiagnosticsSnapshotActionRow]. Persists the Sanitized vs. Full / Raw privacy mode
 * globally without coupling to Driver Mode silos or Bandit CH 19 UI copy.
 */
@Composable
fun DiagnosticsBundleExportCard(
    exportSanitized: Boolean,
    exportState: DiagnosticBundleExportUiState,
    onSelectExportSanitized: (Boolean) -> Unit,
    onExportZipClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            colors.cardBorderWidth,
            colors.accent.copy(alpha = 0.45f)
        ),
        shape = RoundedCornerShape(colors.cardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .testTag("diag_export_zip_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = if (exportSanitized) SignalEmerald else RadarAmber,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Diagnostic Bundle Export",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = exportSanitized,
                    onClick = { onSelectExportSanitized(true) },
                    enabled = !exportState.isExporting,
                    label = {
                        Text(
                            text = "Sanitized (Default)",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SignalEmerald.copy(alpha = 0.18f),
                        selectedLabelColor = SignalEmerald
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diag_export_mode_sanitized")
                )
                FilterChip(
                    selected = !exportSanitized,
                    onClick = { onSelectExportSanitized(false) },
                    enabled = !exportState.isExporting,
                    label = {
                        Text(
                            text = "Full / Raw",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RadarAmber.copy(alpha = 0.2f),
                        selectedLabelColor = RadarAmber
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diag_export_mode_raw")
                )
            }

            Text(
                text = if (exportSanitized) {
                    "Sanitized scrubs GPS coords, saved places, MACs, VINs & streets. Both modes always redact API keys."
                } else {
                    "Full / Raw keeps GPS coords, MACs, VINs & streets for private debugging. API keys are still redacted."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )

            FilledTonalButton(
                onClick = onExportZipClick,
                enabled = !exportState.isExporting,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("diag_export_zip_button")
            ) {
                if (exportState.isExporting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Exporting Diagnostics (.zip)...",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Export Diagnostics (.zip)",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            val statusText = exportState.statusMessage
            if (!statusText.isNullOrBlank()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        exportState.isError -> LaserCrimson
                        exportState.isExporting -> colors.textSecondary
                        else -> SignalEmerald
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diag_export_zip_status")
                )
            }
        }
    }
}

/**
 * Semantic roll-up health status used by [DiagnosticsAccordionCard] when rendered in
 * Semantic Roll-Up mode (`severity != null`).
 */
enum class DiagnosticsRollupSeverity(val defaultBadgeText: String) {
    OK("[OK]"),
    WARN("[WARN]"),
    ERROR("[ERR]")
}

/**
 * Shared animated accordion card for Diagnostics sections supporting two visual modes:
 * - **Semantic Roll-Up Variant (`severity != null`)**: Renders a live emerald/amber/crimson status
 *   dot and pill on the header with subtle semantic border/container tinting.
 * - **Theme-Skinned Utility Variant (`severity == null`)**: Uses active `RadarTheme.colors` card
 *   surface/border tokens with a crisp 1-line live summary and optional isolated trailing action slot.
 */
@Composable
fun DiagnosticsAccordionCard(
    title: String,
    summaryOneLine: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    severity: DiagnosticsRollupSeverity? = null,
    statusBadgeText: String? = null,
    trailingHeaderContent: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = RadarTheme.colors
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "diagnostics_accordion_chevron_$testTag"
    )

    val semanticAccent = when (severity) {
        DiagnosticsRollupSeverity.OK -> colors.successAccent
        DiagnosticsRollupSeverity.WARN -> colors.warningAccent
        DiagnosticsRollupSeverity.ERROR -> colors.dangerAccent
        null -> colors.headerText
    }
    val containerColor = when (severity) {
        DiagnosticsRollupSeverity.OK -> lerp(colors.card, colors.successAccent, 0.04f)
        DiagnosticsRollupSeverity.WARN -> lerp(colors.card, colors.warningAccent, 0.06f)
        DiagnosticsRollupSeverity.ERROR -> lerp(colors.card, colors.dangerAccent, 0.07f)
        null -> colors.card
    }
    val borderColor = when (severity) {
        DiagnosticsRollupSeverity.OK -> colors.successAccent.copy(alpha = 0.55f)
        DiagnosticsRollupSeverity.WARN -> colors.warningAccent.copy(alpha = 0.75f)
        DiagnosticsRollupSeverity.ERROR -> colors.dangerAccent.copy(alpha = 0.80f)
        null -> colors.outline
    }
    val badgeBg = when (severity) {
        DiagnosticsRollupSeverity.OK -> colors.successBg
        DiagnosticsRollupSeverity.WARN -> colors.warningBg
        DiagnosticsRollupSeverity.ERROR -> colors.dangerBg
        null -> colors.accentContainer
    }
    val badgeFg = when (severity) {
        DiagnosticsRollupSeverity.OK -> colors.onSuccess
        DiagnosticsRollupSeverity.WARN -> colors.onWarning
        DiagnosticsRollupSeverity.ERROR -> colors.onDanger
        null -> colors.onAccentContainer
    }
    val resolvedBadgeText = statusBadgeText ?: severity?.defaultBadgeText
    val toggleLabel = if (expanded) "Collapse $title" else "Expand $title"

    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(width = colors.cardBorderWidth, color = borderColor),
        shape = RoundedCornerShape(colors.cardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = tween(durationMillis = 200))
        ) {
            if (trailingHeaderContent == null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(onClick = onToggle, onClickLabel = toggleLabel)
                        .testTag("${testTag}_header")
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DiagnosticsAccordionHeaderLead(
                        title = title,
                        summaryOneLine = summaryOneLine,
                        icon = icon,
                        severity = severity,
                        accentColor = semanticAccent,
                        modifier = Modifier.weight(1f)
                    )
                    if (!resolvedBadgeText.isNullOrBlank()) {
                        DiagnosticsAccordionBadge(
                            text = resolvedBadgeText,
                            backgroundColor = badgeBg,
                            contentColor = badgeFg,
                            modifier = Modifier.testTag("${testTag}_badge")
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = toggleLabel,
                        tint = semanticAccent,
                        modifier = Modifier
                            .size(22.dp)
                            .rotate(chevronRotation)
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp)
                            .clickable(onClick = onToggle, onClickLabel = toggleLabel)
                            .testTag("${testTag}_header")
                            .padding(start = 14.dp, top = 11.dp, bottom = 11.dp, end = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DiagnosticsAccordionHeaderLead(
                            title = title,
                            summaryOneLine = summaryOneLine,
                            icon = icon,
                            severity = severity,
                            accentColor = semanticAccent,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Box(
                        modifier = Modifier.padding(end = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        trailingHeaderContent()
                    }
                    Row(
                        modifier = Modifier
                            .heightIn(min = 56.dp)
                            .clickable(onClick = onToggle, onClickLabel = toggleLabel)
                            .padding(start = 4.dp, end = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!resolvedBadgeText.isNullOrBlank()) {
                            DiagnosticsAccordionBadge(
                                text = resolvedBadgeText,
                                backgroundColor = badgeBg,
                                contentColor = badgeFg,
                                modifier = Modifier.testTag("${testTag}_badge")
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ExpandMore,
                            contentDescription = toggleLabel,
                            tint = semanticAccent,
                            modifier = Modifier
                                .size(22.dp)
                                .rotate(chevronRotation)
                        )
                    }
                }
            }

            if (expanded) {
                HorizontalDivider(color = colors.divider.copy(alpha = 0.55f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsAccordionHeaderLead(
    title: String,
    summaryOneLine: String,
    icon: ImageVector?,
    severity: DiagnosticsRollupSeverity?,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (severity != null) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
        }
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = accentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = summaryOneLine,
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = colors.textSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DiagnosticsAccordionBadge(
    text: String,
    backgroundColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = backgroundColor,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            fontFamily = MonoFontFamily,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun DiagnosticsPermissionsPowerCard(
    snapshot: DiagnosticsSystemSnapshot,
    modifier: Modifier = Modifier,
    banditModeEnabled: Boolean = false,
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit = {}
) {
    val items = snapshot.permissionsAndPowerItems
    val warnItems = items.filter { !it.isOk }
    val summaryOneLine = if (warnItems.isEmpty()) {
        "${items.size}/${items.size} OK • ${snapshot.locationModeItem.value}"
    } else {
        "${warnItems.size} warn • ${warnItems.joinToString(", ") { it.label }}"
    }
    DiagnosticsReadOnlyHealthCard(
        title = stringResource(
            if (banditModeEnabled) {
                R.string.diagnostics_cb_permissions_power_title
            } else {
                R.string.diagnostics_permissions_power_title
            }
        ),
        summaryOneLine = summaryOneLine,
        icon = Icons.Default.Security,
        items = items,
        testTag = "diagnostics_permissions_power_card",
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        modifier = modifier
    )
}

@Composable
fun DiagnosticsAutoClusterCard(
    snapshot: DiagnosticsSystemSnapshot,
    modifier: Modifier = Modifier,
    banditModeEnabled: Boolean = false,
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit = {}
) {
    val items = snapshot.aaAndClusterItems
    val warnItems = items.filter { !it.isOk }
    val sessionShort = snapshot.aaSessionItem.value.substringBefore(" (")
    val vehicleShort = snapshot.activeVehicleItem.value.substringBefore(" •")
    val summaryOneLine = if (warnItems.isEmpty()) {
        "$sessionShort • $vehicleShort • ${items.size}/${items.size} OK"
    } else {
        "${warnItems.size} warn • $sessionShort • ${warnItems.first().label}"
    }
    DiagnosticsReadOnlyHealthCard(
        title = stringResource(
            if (banditModeEnabled) {
                R.string.diagnostics_cb_aa_cluster_title
            } else {
                R.string.diagnostics_aa_cluster_title
            }
        ),
        summaryOneLine = summaryOneLine,
        icon = Icons.Default.DirectionsCar,
        items = items,
        testTag = "diagnostics_aa_cluster_card",
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        modifier = modifier
    )
}

@Composable
fun DiagnosticsPhase5SensorsCard(
    snapshot: DiagnosticsSystemSnapshot,
    modifier: Modifier = Modifier,
    banditModeEnabled: Boolean = false,
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit = {}
) {
    val items = snapshot.phase5SensorItems
    val warnItems = items.filter { !it.isOk }
    val fifoShort = snapshot.fifoBufferUsageItem.value.substringBefore(" •")
    val summaryOneLine = if (warnItems.isEmpty()) {
        "${items.size}/${items.size} OK • FIFO $fifoShort"
    } else {
        "${warnItems.size} warn (${warnItems.first().label}) • FIFO $fifoShort"
    }
    DiagnosticsReadOnlyHealthCard(
        title = stringResource(
            if (banditModeEnabled) {
                R.string.diagnostics_cb_phase5_sensors_title
            } else {
                R.string.diagnostics_phase5_sensors_title
            }
        ),
        summaryOneLine = summaryOneLine,
        icon = Icons.Default.Sensors,
        items = items,
        testTag = "diagnostics_phase5_sensors_card",
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        modifier = modifier
    )
}

@Composable
fun DiagnosticsApiTileCacheCard(
    snapshot: DiagnosticsSystemSnapshot,
    modifier: Modifier = Modifier,
    banditModeEnabled: Boolean = false,
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit = {}
) {
    val items = snapshot.apiAndTileCacheItems.filterNot { it.label == "OSM Traffic Camera Cache" }
    val warnItems = items.filter { !it.isOk }
    val summaryOneLine = if (warnItems.isEmpty()) {
        "${items.size}/${items.size} OK • ${snapshot.tileCacheSummaryItem.value}"
    } else {
        "${warnItems.size} warn • ${warnItems.joinToString(", ") { it.label }}"
    }
    DiagnosticsReadOnlyHealthCard(
        title = stringResource(
            if (banditModeEnabled) {
                R.string.diagnostics_cb_api_tile_cache_title
            } else {
                R.string.diagnostics_api_tile_cache_title
            }
        ),
        summaryOneLine = summaryOneLine,
        icon = Icons.Default.Map,
        items = items,
        testTag = "diagnostics_api_tile_cache_card",
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        modifier = modifier
    )
}

@Composable
private fun DiagnosticsReadOnlyHealthCard(
    title: String,
    summaryOneLine: String,
    icon: ImageVector,
    items: List<DiagnosticsHealthItem>,
    testTag: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val allOk = items.all { it.isOk }
    val warnCount = items.count { !it.isOk }
    val severity = if (allOk) DiagnosticsRollupSeverity.OK else DiagnosticsRollupSeverity.WARN

    DiagnosticsAccordionCard(
        title = title,
        summaryOneLine = summaryOneLine,
        expanded = expanded,
        onToggle = onToggleExpanded,
        testTag = testTag,
        icon = icon,
        severity = severity,
        statusBadgeText = if (allOk) "[OK]" else "[WARN $warnCount]",
        modifier = modifier
    ) {
        items.forEachIndexed { index, item ->
            if (index > 0) {
                HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = item.value,
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = colors.textSecondary
                    )
                }
                DiagnosticsStatusChip(
                    text = item.badgeText,
                    isOk = item.isOk
                )
            }
        }
    }
}

@Composable
fun DiagnosticsStatusChip(
    text: String,
    isOk: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        color = if (isOk) colors.successBg else colors.warningBg,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            fontFamily = MonoFontFamily,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (isOk) colors.onSuccess else colors.onWarning,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

/**
 * 1-line collapsible header bar for raw SABRE v1.2 IPC trace and raw Uniden R8 BLE hex console.
 */
@Composable
fun DiagnosticsCollapsibleTraceHeader(
    title: String,
    summaryOneLine: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    isWarning: Boolean = false
) {
    val colors = RadarTheme.colors
    val headerAccent = if (isWarning) RadarAmber else colors.headerText
    Surface(
        color = colors.cardElevated,
        border = BorderStroke(
            width = colors.cardBorderWidth,
            color = if (isWarning) RadarAmber.copy(alpha = 0.65f) else colors.outline
        ),
        shape = RoundedCornerShape(colors.cardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onToggleExpanded)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = headerAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = summaryOneLine,
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Collapse raw trace" else "Expand raw trace",
                tint = headerAccent,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

private data class SafScriptReadResult(
    val text: String? = null,
    val errorMessage: String? = null
)

/**
 * Zero-permission Storage Access Framework (SAF) UTF-8 reader capped at
 * [LoopScriptSchema.MAX_SCRIPT_BYTES] (256 KB) to guard against oversized selections.
 */
private fun readBoundedLoopScriptUri(
    context: Context,
    uri: Uri,
    maxBytes: Int = LoopScriptSchema.MAX_SCRIPT_BYTES
): SafScriptReadResult {
    return runCatching {
        val stream = context.contentResolver.openInputStream(uri)
            ?: return SafScriptReadResult(errorMessage = "Unable to open selected document.")
        stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var totalBytes = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                totalBytes += read
                if (totalBytes > maxBytes) {
                    return SafScriptReadResult(
                        errorMessage = "Script file exceeds 256 KB ($maxBytes bytes) limit."
                    )
                }
                output.write(buffer, 0, read)
            }
            SafScriptReadResult(text = String(output.toByteArray(), StandardCharsets.UTF_8))
        }
    }.getOrElse { err ->
        SafScriptReadResult(
            errorMessage = "Failed to read script: ${err.localizedMessage ?: err.javaClass.simpleName}"
        )
    }
}

@Composable
fun DiagnosticsSelfModeReplayCard(
    replayState: SelfModeReplayState,
    onStartReplay: () -> Unit,
    onStopReplay: () -> Unit,
    onToggleFreeDrive: () -> Unit,
    onTriggerRapidTurns: () -> Unit,
    onTriggerBriefReroute: () -> Unit,
    onTriggerGpsDropout: () -> Unit,
    onSelectBogeyPreset: (ReplayBogeyPreset) -> Unit,
    onToggleOpenHeadunitLoop: () -> Unit = { SelfModeDriveReplayEngine.toggleOpenHeadunitLoop() },
    onSelectDetectorProfile: (LoopDetectorProfile) -> Unit = { SelfModeDriveReplayEngine.setLoopDetectorProfile(it) },
    onImportLoopScriptJson: (String) -> LoopParseOutcome = { SelfModeDriveReplayEngine.importLoopScriptJson(it) },
    onResetLoopScriptToDefault: () -> Unit = { SelfModeDriveReplayEngine.resetLoopScriptToDefault() },
    onSetLoopActionEnabled: (String, Boolean) -> Unit = { id, enabled ->
        SelfModeDriveReplayEngine.setLoopActionEnabled(id, enabled)
    },
    onSkipToNextBeat: () -> Unit = { SelfModeDriveReplayEngine.skipToNextBeat() },
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit = {},
    playCompliantAaLayoutEnabled: Boolean = false,
    onTogglePlayCompliantAaLayout: (Boolean) -> Unit = {},
    clusterPacketMirror: ClusterPacketMirrorSnapshot = ClusterPacketMirrorSnapshot(),
    playCompliantSubExpanded: Boolean = false,
    onTogglePlayCompliantSubExpanded: () -> Unit = {},
    clusterMirrorSubExpanded: Boolean = false,
    onToggleClusterMirrorSubExpanded: () -> Unit = {},
    manualOverridesSubExpanded: Boolean = false,
    onToggleManualOverridesSubExpanded: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (BuildConfig.IS_PLAY_STORE) return
    val context = LocalContext.current
    val colors = RadarTheme.colors
    val primaryTextColor = colors.textPrimary
    val secondaryTextColor = colors.textSecondary
    var localSafImportError by rememberSaveable { mutableStateOf<String?>(null) }

    val openScriptLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val readResult = readBoundedLoopScriptUri(context = context, uri = uri)
        if (readResult.errorMessage != null) {
            localSafImportError = readResult.errorMessage
        } else {
            localSafImportError = null
            onImportLoopScriptJson(readResult.text.orEmpty())
        }
    }

    val totalBeats = replayState.activeScript.actions.size
    val enabledBeats = replayState.activeScript.enabledActions.size
    val scriptSourceLabel = if (replayState.isCustomScriptImported) "Custom JSON" else "Default"
    val beatCountSummary = if (enabledBeats == totalBeats) {
        "$totalBeats beats"
    } else {
        "$enabledBeats/$totalBeats beats"
    }
    val headerSummary = when {
        replayState.isSimulationLoopActive -> {
            val activeLabel = replayState.activeBeatLabel?.takeIf { it.isNotBlank() }
                ?: replayState.loopPhaseLabel
            "LIVE • ${replayState.detectorProfile.label} • $activeLabel"
        }
        replayState.isRunning -> {
            "REPLAY • ${replayState.detectorProfile.label} • ${replayState.corridorSegmentLabel}"
        }
        else -> {
            "Idle • ${replayState.detectorProfile.label} • $scriptSourceLabel ($beatCountSummary)"
        }
    }
    val effectiveImportError = localSafImportError ?: replayState.lastImportError
    val canResetScript = replayState.isCustomScriptImported ||
        effectiveImportError != null ||
        replayState.scriptParseWarnings.isNotEmpty() ||
        enabledBeats != totalBeats

    DiagnosticsAccordionCard(
        title = "AA TEST LOOP",
        summaryOneLine = headerSummary,
        expanded = expanded,
        onToggle = onToggleExpanded,
        testTag = "diagnostics_self_mode_replay_card",
        icon = Icons.Default.DirectionsCar,
        severity = null,
        statusBadgeText = when {
            replayState.isSimulationLoopActive -> "LIVE"
            replayState.isRunning -> "REPLAY"
            effectiveImportError != null -> "ERR"
            else -> "IDLE"
        },
        modifier = modifier
    ) {
        // 1. Primary Transport Row: Start/Stop Loop + Next Beat stepper
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = onToggleOpenHeadunitLoop,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("diagnostics_open_headunit_loop_button")
            ) {
                Icon(
                    imageVector = if (replayState.isSimulationLoopActive) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (replayState.isSimulationLoopActive) "Stop Loop" else "Start Loop",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
            OutlinedButton(
                onClick = onSkipToNextBeat,
                enabled = replayState.isSimulationLoopActive,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("diagnostics_loop_next_beat_button")
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = "Skip to next beat",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Next Beat",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }

        // Active beat & read-only loopback badge (one-way disarm safety invariant: zero Re-Arm UI)
        val statusSummaryText = buildString {
            if (replayState.isSimulationLoopActive) {
                append(replayState.loopPhaseLabel)
                replayState.activeBeatLabel?.takeIf { it.isNotBlank() }?.let {
                    append(" • Beat: ")
                    append(it)
                }
            } else {
                append("Standby • ${replayState.detectorProfile.label} • ${replayState.activeScript.loopDurationSec}s cycle")
            }
        }
        Text(
            text = statusSummaryText,
            fontFamily = MonoFontFamily,
            fontSize = 11.sp,
            fontWeight = if (replayState.isSimulationLoopActive) FontWeight.Bold else FontWeight.Normal,
            color = if (replayState.isSimulationLoopActive) SignalEmerald else secondaryTextColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("diagnostics_open_headunit_loop_status")
        )

        replayState.lastLoopbackEvent?.takeIf { it.isNotBlank() }?.let { loopback ->
            Surface(
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("diagnostics_loop_last_loopback_badge")
            ) {
                Text(
                    text = "Loopback: $loopback",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.5.sp,
                    color = colors.accent,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        val killSwitchBanner = replayState.killSwitchNotice
        Text(
            text = killSwitchBanner ?: "Real-Drive Kill-Switch armed: auto-stops if live GNSS > 5 mph or on restart",
            fontFamily = MonoFontFamily,
            fontSize = 10.sp,
            color = if (killSwitchBanner != null) LaserCrimson else secondaryTextColor,
            modifier = Modifier.testTag("diagnostics_replay_killswitch_notice")
        )

        // 2. Detector Profile Selector (R8W, R4W, R9W, V1 Gen2, Standalone GPS)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Detector Profile",
                style = MaterialTheme.typography.labelSmall,
                color = secondaryTextColor
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LoopDetectorProfile.entries.forEach { profile ->
                    val selected = replayState.detectorProfile == profile
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectDetectorProfile(profile) },
                        label = {
                            Text(
                                text = profile.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = if (profile == LoopDetectorProfile.STANDALONE_GPS) RadarAmberDim else colors.accentContainer,
                            selectedLabelColor = if (profile == LoopDetectorProfile.STANDALONE_GPS) RadarAmber else colors.onAccentContainer,
                            containerColor = colors.cardElevated,
                            labelColor = primaryTextColor
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = colors.outline,
                            selectedBorderColor = if (profile == LoopDetectorProfile.STANDALONE_GPS) RadarAmber else colors.accent
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_loop_detector_${profile.name.lowercase(Locale.US)}")
                    )
                }
            }
        }

        HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))

        // 3. Script Importer (Zero-Permission SAF) & Reset Row
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = replayState.activeScript.title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                        .testTag("diagnostics_loop_script_title")
                )
                DiagnosticsAccordionBadge(
                    text = scriptSourceLabel,
                    backgroundColor = if (replayState.isCustomScriptImported) colors.warningBg else colors.accentContainer,
                    contentColor = if (replayState.isCustomScriptImported) colors.onWarning else colors.onAccentContainer,
                    modifier = Modifier.testTag("diagnostics_loop_script_source_badge")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        openScriptLauncher.launch(
                            arrayOf("application/json", "text/plain", "*/*")
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_loop_import_script_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.FileOpen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Import Script",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                OutlinedButton(
                    onClick = {
                        localSafImportError = null
                        onResetLoopScriptToDefault()
                    },
                    enabled = canResetScript,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_loop_reset_script_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Reset to Default",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            if (!effectiveImportError.isNullOrBlank()) {
                Surface(
                    color = LaserCrimsonDim.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, LaserCrimson.copy(alpha = 0.65f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_loop_import_error_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = LaserCrimson,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = effectiveImportError,
                            fontFamily = MonoFontFamily,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            color = LaserCrimson,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (replayState.scriptParseWarnings.isNotEmpty()) {
                Surface(
                    color = RadarAmberDim.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, RadarAmber.copy(alpha = 0.65f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_loop_import_warnings_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Script Warnings (${replayState.scriptParseWarnings.size})",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = RadarAmber
                        )
                        val visibleWarnings = replayState.scriptParseWarnings.take(3)
                        visibleWarnings.forEach { warning ->
                            Text(
                                text = "• $warning",
                                fontFamily = MonoFontFamily,
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                color = RadarAmber,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (replayState.scriptParseWarnings.size > visibleWarnings.size) {
                            Text(
                                text = "+${replayState.scriptParseWarnings.size - visibleWarnings.size} more warning(s)",
                                fontFamily = MonoFontFamily,
                                fontSize = 10.sp,
                                color = RadarAmber
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))

        // 4. Live Sequential Per-Action Checklist
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Live Beat Checklist",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.headerText
                )
                Text(
                    text = "${replayState.completedBeatIds.size}/$enabledBeats done",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.5.sp,
                    color = secondaryTextColor
                )
            }

            Surface(
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("diagnostics_loop_beat_checklist")
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    replayState.activeScript.actions.forEachIndexed { index, action ->
                        if (index > 0) {
                            HorizontalDivider(color = colors.divider.copy(alpha = 0.35f))
                        }
                        DiagnosticsLoopBeatRow(
                            index = index,
                            action = action,
                            isActive = replayState.activeBeatId == action.id,
                            isCompleted = action.id in replayState.completedBeatIds,
                            onToggleEnabled = { checked -> onSetLoopActionEnabled(action.id, checked) }
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))

        // 5. Folded AA Testing Sub-Tools (Play-Compliant Preview, Cluster TBT Mirror, Manual Overrides)
        DiagnosticsNestedSubSection(
            title = "Play-Compliant AA Layout (Preview)",
            summaryOneLine = if (playCompliantAaLayoutEnabled) {
                "PREVIEW ON • Play-compliant AA HUD active"
            } else {
                "CUSTOM HUD • Enthusiast AA HUD active"
            },
            icon = Icons.Default.DirectionsCar,
            expanded = playCompliantSubExpanded,
            onToggle = onTogglePlayCompliantSubExpanded,
            testTag = "diagnostics_aa_layout_preview_subsection"
        ) {
            DiagnosticsPlayCompliantAaLayoutCard(
                playCompliantAaLayoutEnabled = playCompliantAaLayoutEnabled,
                onTogglePlayCompliantAaLayout = onTogglePlayCompliantAaLayout
            )
        }

        DiagnosticsNestedSubSection(
            title = "Cluster TBT Packet Mirror",
            summaryOneLine = "${clusterPacketMirror.gateState.label} • ${clusterPacketMirror.maneuverLabel} • ${clusterPacketMirror.normalizedStreetName} (#${clusterPacketMirror.updateCount})",
            icon = Icons.Default.Speed,
            expanded = clusterMirrorSubExpanded,
            onToggle = onToggleClusterMirrorSubExpanded,
            testTag = "diagnostics_cluster_mirror_subsection"
        ) {
            DiagnosticsClusterPacketMirrorCard(snapshot = clusterPacketMirror)
        }

        DiagnosticsNestedSubSection(
            title = "Manual Overrides & Bench Presets",
            summaryOneLine = "${if (replayState.isRunning) "Replay ON" else "Standby"} • Fault: ${replayState.activeFault.label} • RF: ${replayState.bogeyPreset.label}",
            icon = Icons.Default.Tune,
            expanded = manualOverridesSubExpanded,
            onToggle = onToggleManualOverridesSubExpanded,
            testTag = "diagnostics_manual_overrides_subsection"
        ) {
            Text(
                text = "${replayState.corridorSegmentLabel} • ${replayState.simulatedSpeedMph.roundToInt()} mph • " +
                    "Step ${replayState.stepDistanceLabel} • Alt ${replayState.simulatedAltitudeFeet} ft",
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = primaryTextColor,
                modifier = Modifier.testTag("diagnostics_replay_telemetry_line")
            )

            val faultLine = if (replayState.activeFault != ReplayFaultMode.NONE) {
                "Fault: ${replayState.activeFault.label} (${replayState.faultRemainingSec}s) • RF: ${replayState.bogeyPreset.label}"
            } else {
                "NY-9A N -> W 79th -> Columbus -> E 84th • RF: ${replayState.bogeyPreset.label}"
            }
            Text(
                text = faultLine,
                fontFamily = MonoFontFamily,
                fontSize = 10.5.sp,
                color = if (replayState.activeFault != ReplayFaultMode.NONE) RadarAmber else secondaryTextColor
            )

            // Row 1: Start / Stop Replay + Free-Drive Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = if (replayState.isRunning) onStopReplay else onStartReplay,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_start_stop_button")
                ) {
                    Icon(
                        imageVector = if (replayState.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (replayState.isRunning) "Stop Replay" else "Start Replay",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                OutlinedButton(
                    onClick = onToggleFreeDrive,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_free_drive_button")
                ) {
                    Text(
                        text = if (replayState.isFreeDrive) "Free-Drive: ON" else "Free-Drive: OFF",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            // Row 2: One-Tap Fault & Maneuver Triggers
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onTriggerRapidTurns,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_rapid_turns_button")
                ) {
                    Text(
                        text = "Rapid Turns",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                OutlinedButton(
                    onClick = onTriggerBriefReroute,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_reroute_button")
                ) {
                    Text(
                        text = "Reroute 2.5s",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                OutlinedButton(
                    onClick = onTriggerGpsDropout,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_gps_dropout_button")
                ) {
                    Text(
                        text = "GPS Drop 12s",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            // Row 3: Multi-Bogey + Waze + Hotspot Burst
            FilledTonalButton(
                onClick = { onSelectBogeyPreset(ReplayBogeyPreset.MULTI_3_R8) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("diagnostics_replay_multibogey_burst_button")
            ) {
                Text(
                    text = "3-Bogey R8 + Waze Police/Traffic + 850ft Hotspot",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall
                )
            }

            // Row 4: Bogey / Detector State Toggles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { onSelectBogeyPreset(ReplayBogeyPreset.SINGLE_R8) },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_single_bogey_button")
                ) {
                    Text(
                        text = "1 Bogey",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                OutlinedButton(
                    onClick = { onSelectBogeyPreset(ReplayBogeyPreset.R4_OMNI) },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_r4_omni_button")
                ) {
                    Text(
                        text = "R4 Omni",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                OutlinedButton(
                    onClick = { onSelectBogeyPreset(ReplayBogeyPreset.CLEAR_0) },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_clear_bogeys_button")
                ) {
                    Text(
                        text = "Clear (0)",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                OutlinedButton(
                    onClick = { onSelectBogeyPreset(ReplayBogeyPreset.DISCONNECTED_NO_R8) },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_replay_no_r8_button")
                ) {
                    Text(
                        text = "NO R8",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsLoopBeatRow(
    index: Int,
    action: LoopBeatAction,
    isActive: Boolean,
    isCompleted: Boolean,
    onToggleEnabled: (Boolean) -> Unit
) {
    val colors = RadarTheme.colors
    val rowBg = if (isActive) {
        colors.accentContainer.copy(alpha = 0.55f)
    } else {
        Color.Transparent
    }
    val triggerText = buildString {
        action.trigger.elapsedSec?.let { append("t=${it.roundToInt()}s") }
            ?: action.trigger.segmentSec?.let { append("seg=${it.roundToInt()}s") }
            ?: append("WP")
        append(" • ")
        append(action.category)
        action.band?.let {
            append(" • ")
            append(it)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .heightIn(min = 48.dp)
            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
            .testTag("diagnostics_loop_beat_row_${action.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier.size(22.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                isActive -> {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(SignalEmerald)
                    )
                }
                isCompleted -> {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Beat completed",
                        tint = SignalEmerald,
                        modifier = Modifier.size(16.dp)
                    )
                }
                else -> {
                    Text(
                        text = "${index + 1}",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textMuted
                    )
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = action.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    isActive -> colors.onAccentContainer
                    action.enabled -> colors.textPrimary
                    else -> colors.textMuted
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (isActive) "ACTIVE • $triggerText" else triggerText,
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                color = if (isActive) SignalEmerald else colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Checkbox(
            checked = action.enabled,
            onCheckedChange = onToggleEnabled,
            colors = CheckboxDefaults.colors(
                checkedColor = colors.accent,
                uncheckedColor = colors.textSecondary
            ),
            modifier = Modifier.testTag("diagnostics_loop_beat_toggle_${action.id}")
        )
    }
}

@Composable
private fun DiagnosticsNestedSubSection(
    title: String,
    summaryOneLine: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    testTag: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = RadarTheme.colors
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "diagnostics_nested_chevron_$testTag"
    )
    val toggleLabel = if (expanded) "Collapse $title" else "Expand $title"

    Surface(
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.75f)),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = tween(durationMillis = 180))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onToggle, onClickLabel = toggleLabel)
                    .testTag("${testTag}_header")
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.headerText,
                    modifier = Modifier.size(16.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = summaryOneLine,
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.textSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = toggleLabel,
                    tint = colors.headerText,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(chevronRotation)
                )
            }
            if (expanded) {
                HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
fun DiagnosticsClusterPacketMirrorCard(
    snapshot: ClusterPacketMirrorSnapshot,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val primaryTextColor = colors.textPrimary
    val secondaryTextColor = colors.textSecondary
    val tsFormatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    val heartbeatText = if (snapshot.heartbeatTimestampMs > 0L) {
        tsFormatter.format(Date(snapshot.heartbeatTimestampMs))
    } else {
        "--:--:--"
    }
    val gateActive = snapshot.gateState == ClusterPacketMirrorGateState.FULL_TRIP

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            colors.cardBorderWidth,
            if (gateActive) SignalEmerald.copy(alpha = 0.65f) else colors.outline
        ),
        shape = RoundedCornerShape(colors.cardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .testTag("diagnostics_cluster_packet_mirror_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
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
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = null,
                        tint = if (gateActive) SignalEmerald else colors.headerText,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "CLUSTER TBT PACKET MIRROR",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (gateActive) SignalEmerald else colors.headerText
                    )
                }
                DiagnosticsStatusChip(
                    text = snapshot.gateState.label,
                    isOk = gateActive
                )
            }

            Text(
                text = "Step: ${snapshot.maneuverLabel} • ${snapshot.normalizedStreetName} (${snapshot.remainingStepDistance})",
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = primaryTextColor,
                modifier = Modifier.testTag("diagnostics_cluster_mirror_step")
            )
            Text(
                text = "Cue: ${snapshot.stepCue}",
                fontFamily = MonoFontFamily,
                fontSize = 10.5.sp,
                color = secondaryTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Dest Est: ${snapshot.destinationEstimate} • Road: ${snapshot.currentRoad}",
                fontFamily = MonoFontFamily,
                fontSize = 10.5.sp,
                color = primaryTextColor
            )
            Text(
                text = "Loading: ${snapshot.isLoading} • 1Hz Beat: $heartbeatText (#${snapshot.updateCount}) • ${snapshot.sourceLabel}",
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                color = if (snapshot.isLoading) RadarAmber else secondaryTextColor,
                modifier = Modifier.testTag("diagnostics_cluster_mirror_heartbeat")
            )
        }
    }
}

@Composable
fun DiagnosticsCrashRingBufferCard(
    entries: List<CrashRingEntry>,
    copiedNotice: Boolean,
    onCopyCrashLog: () -> Unit,
    onClearCrashLog: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit = {}
) {
    val colors = RadarTheme.colors
    val primaryTextColor = colors.textPrimary
    val secondaryTextColor = colors.textSecondary
    val tsFormatter = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.US) }
    val hasCrashes = entries.isNotEmpty()
    val latest = entries.firstOrNull()
    val severity = if (hasCrashes) DiagnosticsRollupSeverity.WARN else DiagnosticsRollupSeverity.OK
    val badgeText = "${entries.size}/${CrashRingBuffer.MAX_SLOTS}"
    val summaryOneLine = if (latest == null) {
        "Clean • Uncaught & HUD boundary guard active"
    } else {
        "[${latest.source}] ${tsFormatter.format(Date(latest.timestampMs))} • ${latest.exceptionSummary}"
    }

    DiagnosticsAccordionCard(
        title = "CRASH & EXCEPTION RING BUFFER",
        summaryOneLine = summaryOneLine,
        expanded = expanded,
        onToggle = onToggleExpanded,
        testTag = "diagnostics_crash_ring_buffer_card",
        icon = Icons.Default.BugReport,
        severity = severity,
        statusBadgeText = badgeText,
        modifier = modifier
    ) {
        if (latest == null) {
            Text(
                text = "0/${CrashRingBuffer.MAX_SLOTS} slots used • Persisted uncaught & HUD boundary guard active.",
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = secondaryTextColor
            )
        } else {
            val stepText = if (latest.activeRouteStepCount > 0) {
                "Step ${latest.activeRouteStepIndex + 1}/${latest.activeRouteStepCount}"
            } else {
                "Free-Drive"
            }
            Text(
                text = "[${latest.source}] ${tsFormatter.format(Date(latest.timestampMs))} • $stepText",
                fontFamily = MonoFontFamily,
                fontSize = 10.5.sp,
                color = RadarAmber
            )
            Text(
                text = latest.exceptionSummary,
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = primaryTextColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "HUD: ${latest.lastHudState}",
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                color = secondaryTextColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onCopyCrashLog,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("diagnostics_copy_crash_log_button")
            ) {
                Icon(
                    imageVector = if (copiedNotice) Icons.Default.CheckCircle else Icons.Default.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (copiedNotice) "Crash Log Copied" else "Copy Crash Log",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium
                )
            }
            if (hasCrashes) {
                OutlinedButton(
                    onClick = onClearCrashLog,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("diagnostics_clear_crash_log_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = "Clear crash buffer",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

data class DiagnosticsAiModelOption(
    val modelId: String,
    val shortLabel: String
)

val DIAGNOSTICS_AI_COPILOT_MODEL_OPTIONS: List<DiagnosticsAiModelOption> = listOf(
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_4_HELIUM,
        shortLabel = "4 Helium"
    ),
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_4_HYDROGEN,
        shortLabel = "4 Hydrogen"
    ),
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_3_8_FLASH,
        shortLabel = "3.8 Flash"
    ),
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_3_5_FLASH_LITE,
        shortLabel = "3.5 Flash-Lite"
    ),
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_4_NEON,
        shortLabel = "4 Neon"
    ),
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_4_CARBON,
        shortLabel = "4 Carbon"
    )
)

val DIAGNOSTICS_AI_TAGGING_MODEL_OPTIONS: List<DiagnosticsAiModelOption> = listOf(
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_4_HYDROGEN,
        shortLabel = "4 Hydrogen"
    ),
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_4_HELIUM,
        shortLabel = "4 Helium"
    ),
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_3_8_FLASH,
        shortLabel = "3.8 Flash"
    ),
    DiagnosticsAiModelOption(
        modelId = AiModelOverrides.MODEL_GEMINI_3_5_FLASH_LITE,
        shortLabel = "3.5 Flash-Lite"
    )
)

val DIAGNOSTICS_AI_MODEL_OPTIONS: List<DiagnosticsAiModelOption> =
    DIAGNOSTICS_AI_COPILOT_MODEL_OPTIONS

internal fun diagnosticsAiKeyTierTestTag(tier: AiKeyTier): String = when (tier) {
    AiKeyTier.AUTO -> "diagnostics_ai_key_tier_auto"
    AiKeyTier.PAID -> "diagnostics_ai_key_tier_paid"
    AiKeyTier.FREE -> "diagnostics_ai_key_tier_free"
}

@Composable
fun DiagnosticsAiRuntimeModelsCard(
    aiCopilotModelId: String,
    aiTaggingModelId: String,
    onSelectCopilotModel: (String) -> Unit,
    onSelectTaggingModel: (String) -> Unit,
    onResetToDefaults: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit = {},
    aiKeyTier: AiKeyTier = RadarAppState.aiModelOverrides.collectAsStateWithLifecycle().value.aiKeyTier,
    onSelectAiKeyTier: ((AiKeyTier) -> Unit)? = null
) {
    val colors = RadarTheme.colors
    val secondaryTextColor = colors.textSecondary
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val defaultCopilotForTier = AiModelOverrides.defaultCopilotModelForTier(aiKeyTier)
    val defaultTaggingForTier = AiModelOverrides.defaultTaggingModelForTier(aiKeyTier)
    val normalizedCopilotId = AiModelOverrides.normalizeCopilotModelId(
        aiCopilotModelId,
        defaultCopilotForTier
    )
    val normalizedTaggingId = AiModelOverrides.normalizeTaggingModelId(
        aiTaggingModelId,
        aiKeyTier
    )
    val effectiveSelectAiKeyTier: (AiKeyTier) -> Unit = onSelectAiKeyTier ?: { tier ->
        scope.launch {
            SettingsStore(context).setAiKeyTier(tier)
        }
    }
    val isCustomOverride =
        normalizedCopilotId != AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID ||
            normalizedTaggingId != AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID ||
            aiKeyTier != AiKeyTier.AUTO
    val severity = if (isCustomOverride) {
        DiagnosticsRollupSeverity.WARN
    } else {
        DiagnosticsRollupSeverity.OK
    }
    val badgeText = stringResource(
        if (isCustomOverride) {
            R.string.diagnostics_ai_models_custom_badge
        } else {
            R.string.diagnostics_ai_models_default_badge
        }
    )

    DiagnosticsAccordionCard(
        title = stringResource(R.string.diagnostics_ai_models_title),
        summaryOneLine = "Tier: ${aiKeyTier.displayLabel} • Co-Pilot: $normalizedCopilotId • Tag: $normalizedTaggingId",
        expanded = expanded,
        onToggle = onToggleExpanded,
        testTag = "diagnostics_ai_models_card",
        icon = Icons.Default.AutoAwesome,
        severity = severity,
        statusBadgeText = badgeText,
        modifier = modifier
    ) {
        Text(
            text = stringResource(R.string.diagnostics_ai_models_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = secondaryTextColor
        )

        DiagnosticsAiKeyTierSelectorBlock(
            activeTier = aiKeyTier,
            accentColor = colors.onAccentContainer,
            selectedContainerColor = colors.accentContainer,
            onSelectTier = effectiveSelectAiKeyTier
        )

        HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWideLayout = maxWidth >= 600.dp
            if (isWideLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    DiagnosticsAiRoleSelectorBlock(
                        roleTitle = stringResource(R.string.diagnostics_ai_models_copilot_role),
                        activeModelId = normalizedCopilotId,
                        defaultModelId = defaultCopilotForTier,
                        options = DIAGNOSTICS_AI_COPILOT_MODEL_OPTIONS,
                        useGridLayout = true,
                        accentColor = colors.onAccentContainer,
                        selectedContainerColor = colors.accentContainer,
                        roleTestTagPrefix = "diagnostics_ai_copilot",
                        onSelectModel = onSelectCopilotModel,
                        modifier = Modifier.weight(1f)
                    )
                    DiagnosticsAiRoleSelectorBlock(
                        roleTitle = stringResource(R.string.diagnostics_ai_models_tagging_role),
                        activeModelId = normalizedTaggingId,
                        defaultModelId = defaultTaggingForTier,
                        options = DIAGNOSTICS_AI_TAGGING_MODEL_OPTIONS,
                        useGridLayout = true,
                        accentColor = colors.onAccentContainer,
                        selectedContainerColor = colors.accentContainer,
                        roleTestTagPrefix = "diagnostics_ai_tagging",
                        onSelectModel = onSelectTaggingModel,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DiagnosticsAiRoleSelectorBlock(
                        roleTitle = stringResource(R.string.diagnostics_ai_models_copilot_role),
                        activeModelId = normalizedCopilotId,
                        defaultModelId = defaultCopilotForTier,
                        options = DIAGNOSTICS_AI_COPILOT_MODEL_OPTIONS,
                        useGridLayout = false,
                        accentColor = colors.onAccentContainer,
                        selectedContainerColor = colors.accentContainer,
                        roleTestTagPrefix = "diagnostics_ai_copilot",
                        onSelectModel = onSelectCopilotModel,
                        modifier = Modifier.fillMaxWidth()
                    )
                    HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))
                    DiagnosticsAiRoleSelectorBlock(
                        roleTitle = stringResource(R.string.diagnostics_ai_models_tagging_role),
                        activeModelId = normalizedTaggingId,
                        defaultModelId = defaultTaggingForTier,
                        options = DIAGNOSTICS_AI_TAGGING_MODEL_OPTIONS,
                        useGridLayout = false,
                        accentColor = colors.onAccentContainer,
                        selectedContainerColor = colors.accentContainer,
                        roleTestTagPrefix = "diagnostics_ai_tagging",
                        onSelectModel = onSelectTaggingModel,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        OutlinedButton(
            onClick = onResetToDefaults,
            enabled = isCustomOverride,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("diagnostics_ai_models_reset_button")
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.diagnostics_ai_models_reset_defaults),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

@Composable
private fun DiagnosticsAiKeyTierSelectorBlock(
    activeTier: AiKeyTier,
    accentColor: Color,
    selectedContainerColor: Color,
    onSelectTier: (AiKeyTier) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val isDefaultTier = activeTier == AiKeyTier.AUTO
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Gemini Key Tier",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            Surface(
                color = if (isDefaultTier) colors.accentContainer else colors.warningBg,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("diagnostics_ai_key_tier_active_badge")
            ) {
                Text(
                    text = activeTier.displayLabel,
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isDefaultTier) colors.onAccentContainer else colors.onWarning,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AiKeyTier.entries.forEach { tier ->
                val isSelected = activeTier == tier
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectTier(tier) },
                    label = {
                        Text(
                            text = tier.displayLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = selectedContainerColor,
                        selectedLabelColor = accentColor,
                        containerColor = colors.cardElevated,
                        labelColor = colors.textPrimary
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = isSelected,
                        borderColor = colors.outline,
                        selectedBorderColor = colors.accent.copy(alpha = 0.8f),
                        borderWidth = 1.dp,
                        selectedBorderWidth = 1.5.dp
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(diagnosticsAiKeyTierTestTag(tier))
                )
            }
        }
        Text(
            text = "Auto: 4 Helium/Hydrogen with automatic Free fallback • Paid: unlocks 4 Neon/Carbon • Free: 3.8 Flash / 3.5 Flash-Lite queue-safe mode",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
    }
}

@Composable
private fun DiagnosticsAiRoleSelectorBlock(
    roleTitle: String,
    activeModelId: String,
    defaultModelId: String,
    options: List<DiagnosticsAiModelOption>,
    useGridLayout: Boolean,
    accentColor: Color,
    selectedContainerColor: Color,
    roleTestTagPrefix: String,
    onSelectModel: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val primaryTextColor = colors.textPrimary
    val isDefaultActive = activeModelId == defaultModelId
    val isKnownOption = remember(activeModelId, options) {
        options.any { it.modelId == activeModelId }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = roleTitle,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = primaryTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            Surface(
                color = if (isDefaultActive) colors.accentContainer else colors.warningBg,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("${roleTestTagPrefix}_active_badge")
            ) {
                Text(
                    text = activeModelId,
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isDefaultActive) colors.onAccentContainer else colors.onWarning,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
        }

        if (useGridLayout) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                options.chunked(2).forEach { rowOptions ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowOptions.forEach { option ->
                            DiagnosticsAiModelOptionChip(
                                option = option,
                                isSelected = activeModelId == option.modelId,
                                accentColor = accentColor,
                                selectedContainerColor = selectedContainerColor,
                                testTag = "${roleTestTagPrefix}_option_${option.modelId}",
                                onClick = { onSelectModel(option.modelId) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (rowOptions.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                options.forEach { option ->
                    DiagnosticsAiModelOptionChip(
                        option = option,
                        isSelected = activeModelId == option.modelId,
                        accentColor = accentColor,
                        selectedContainerColor = selectedContainerColor,
                        testTag = "${roleTestTagPrefix}_option_${option.modelId}",
                        onClick = { onSelectModel(option.modelId) }
                    )
                }
            }
        }

        if (!isKnownOption) {
            Text(
                text = stringResource(R.string.diagnostics_ai_models_custom_note, activeModelId),
                fontFamily = MonoFontFamily,
                fontSize = 10.5.sp,
                color = RadarAmber
            )
        }
    }
}

@Composable
private fun DiagnosticsAiModelOptionChip(
    option: DiagnosticsAiModelOption,
    isSelected: Boolean,
    accentColor: Color,
    selectedContainerColor: Color,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val unselectedTextColor = colors.textPrimary
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        label = {
            Text(
                text = option.shortLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = selectedContainerColor,
            selectedLabelColor = accentColor,
            containerColor = colors.cardElevated,
            labelColor = unselectedTextColor
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = isSelected,
            borderColor = colors.outline,
            selectedBorderColor = colors.accent.copy(alpha = 0.8f),
            borderWidth = 1.dp,
            selectedBorderWidth = 1.5.dp
        ),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
    )
}

@Composable
fun DiagnosticsPlayCompliantAaLayoutCard(
    playCompliantAaLayoutEnabled: Boolean,
    onTogglePlayCompliantAaLayout: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    if (com.example.BuildConfig.IS_PLAY_STORE) return
    val colors = RadarTheme.colors
    val primaryTextColor = colors.textPrimary
    val secondaryTextColor = colors.textSecondary
    val accentColor = if (playCompliantAaLayoutEnabled) SignalEmerald else colors.headerText

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            width = colors.cardBorderWidth,
            color = if (playCompliantAaLayoutEnabled) {
                SignalEmerald.copy(alpha = 0.65f)
            } else {
                colors.outline
            }
        ),
        shape = RoundedCornerShape(colors.cardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(colors.cardCornerRadius))
            .toggleable(
                value = playCompliantAaLayoutEnabled,
                role = Role.Switch,
                onValueChange = onTogglePlayCompliantAaLayout
            )
            .testTag("diagnostics_play_compliant_aa_card")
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
                    imageVector = Icons.Default.DirectionsCar,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_play_compliant_aa_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryTextColor
                        )
                        DiagnosticsStatusChip(
                            text = if (playCompliantAaLayoutEnabled) "PREVIEW ON" else "CUSTOM HUD",
                            isOk = !playCompliantAaLayoutEnabled
                        )
                    }
                    Text(
                        text = stringResource(R.string.diagnostics_play_compliant_aa_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryTextColor
                    )
                }
            }
            Switch(
                checked = playCompliantAaLayoutEnabled,
                onCheckedChange = null,
                modifier = Modifier.testTag("diagnostics_play_compliant_aa_switch")
            )
        }
    }
}


