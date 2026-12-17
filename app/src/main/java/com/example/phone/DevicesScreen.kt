package com.example.phone

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.AdapterType
import com.example.state.RadarAppState
import com.example.state.SabreStatus
import com.example.state.SpeedLimitEvaluator
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.V1AnalyzerModeOption
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.uniden.RadarAdapterCoordinator

@Composable
fun DevicesScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    onOpenDiagnostics: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val pairedDevices by viewModel.pairedDevices.collectAsStateWithLifecycle()
    val isScanningBle by viewModel.isScanningBle.collectAsStateWithLifecycle()
    val scannedBleDevices by viewModel.scannedBleDevices.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val v1AnalyzerMode by viewModel.v1AnalyzerMode.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val sabrePluginPkg by viewModel.sabrePluginPackage.collectAsStateWithLifecycle()
    val sabreDiagnostic by viewModel.sabreDiagnostic.collectAsStateWithLifecycle()
    val sabreIpc by viewModel.sabreIpcDiagnostics.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val activeRadarAlert by viewModel.activeRadarAlert.collectAsStateWithLifecycle()
    val instantMuteUntilMs by viewModel.instantMuteUntilMs.collectAsStateWithLifecycle()
    val instantMuteRemainingSec by viewModel.instantMuteRemainingSec.collectAsStateWithLifecycle()
    val manualMuteUntilMs by RadarAppState.manualMuteUntilMs.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val diagnosticsUnlocked = settings.diagnosticsUnlocked
    val isMotionLocked = currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH && !passengerOverrideConfirmed
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    var permissionsExpanded by rememberSaveable { mutableStateOf(!permissions.allCoreGranted) }
    var sabreIpcLogExpanded by rememberSaveable { mutableStateOf(false) }
    var sabreCopiedFeedback by rememberSaveable { mutableStateOf(false) }
    var btDropdownExpanded by rememberSaveable { mutableStateOf(false) }
    var selectedBtAddress by rememberSaveable { mutableStateOf<String?>(null) }

    val connectedBtAddress = (unidenState as? UnidenConnectionState.Connected)?.deviceAddress
    val allBluetoothDevices = remember(pairedDevices, scannedBleDevices, connectedBtAddress) {
        val byAddress = LinkedHashMap<String, SelectableBluetoothDevice>()
        pairedDevices.forEach { paired ->
            val key = paired.address.uppercase()
            byAddress[key] = SelectableBluetoothDevice(
                name = paired.name,
                address = paired.address,
                likelyUnidenR8 = paired.likelyUnidenR8,
                isPaired = true,
                rssiDbm = null,
                isConnected = connectedBtAddress.equals(paired.address, ignoreCase = true)
            )
        }
        scannedBleDevices.forEach { scanned ->
            val key = scanned.address.uppercase()
            val existing = byAddress[key]
            byAddress[key] = SelectableBluetoothDevice(
                name = scanned.name.ifBlank { existing?.name ?: scanned.address },
                address = scanned.address,
                likelyUnidenR8 = scanned.likelyUnidenR8 || (existing?.likelyUnidenR8 == true),
                isPaired = scanned.isBonded || (existing?.isPaired == true),
                rssiDbm = scanned.rssi,
                isConnected = connectedBtAddress.equals(scanned.address, ignoreCase = true)
            )
        }
        byAddress.values.sortedWith(
            compareByDescending<SelectableBluetoothDevice> { it.isConnected }
                .thenByDescending { it.likelyUnidenR8 }
                .thenByDescending { it.isPaired }
                .thenByDescending { it.rssiDbm ?: Int.MIN_VALUE }
                .thenBy { it.name.lowercase() }
        )
    }

    LaunchedEffect(connectedBtAddress, allBluetoothDevices, settings.preferredR8Address) {
        when {
            connectedBtAddress != null -> selectedBtAddress = connectedBtAddress
            selectedBtAddress == null || allBluetoothDevices.none { it.address.equals(selectedBtAddress, ignoreCase = true) } -> {
                val preferredMatch = settings.preferredR8Address
                    .takeIf { it.isNotBlank() }
                    ?.let { pref ->
                        allBluetoothDevices.firstOrNull { it.address.equals(pref, ignoreCase = true) }?.address
                    }
                selectedBtAddress = preferredMatch ?: allBluetoothDevices.firstOrNull()?.address
            }
        }
    }

    LaunchedEffect(sabreCopiedFeedback) {
        if (sabreCopiedFeedback) {
            kotlinx.coroutines.delay(2_000L)
            sabreCopiedFeedback = false
        }
    }
    LaunchedEffect(permissions.allCoreGranted) {
        if (permissions.allCoreGranted) {
            permissionsExpanded = false
        }
    }
    LaunchedEffect(Unit) {
        viewModel.refreshSabrePluginState()
    }
    var muteTimerTransitionTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(manualMuteUntilMs, instantMuteUntilMs) {
        val now = System.currentTimeMillis()
        val nextDeadline = listOfNotNull(manualMuteUntilMs, instantMuteUntilMs)
            .filter { it > now }
            .minOrNull()
        if (nextDeadline != null) {
            kotlinx.coroutines.delay((nextDeadline - now + 25L).coerceAtLeast(25L))
            RadarAppState.enforceMuteExpirations()
            muteTimerTransitionTick++
        } else if (manualMuteUntilMs != null || instantMuteUntilMs != null) {
            RadarAppState.enforceMuteExpirations()
            muteTimerTransitionTick++
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isExpandedWidth) Modifier.widthIn(max = 760.dp) else Modifier)
                .testTag("devices_screen_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "devices_header", contentType = "header") {
                Text(
                    text = "Hardware & Permissions",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.headerText
                )
            }

            // Runtime Permissions Card (collapses neatly once all permissions are granted)
            item(key = "permissions_card", contentType = "permissions") {
                val allGranted = permissions.allCoreGranted
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.card),
                    border = BorderStroke(
                        colors.cardBorderWidth,
                        when {
                            colors.isBanditMode -> colors.outline
                            allGranted -> colors.successAccent.copy(alpha = 0.5f)
                            else -> colors.warningAccent.copy(alpha = 0.5f)
                        }
                    ),
                    shape = RoundedCornerShape(colors.cardCornerRadius)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { permissionsExpanded = !permissionsExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (allGranted) Icons.Default.CheckCircle else Icons.Default.Security,
                                    contentDescription = null,
                                    tint = if (allGranted) colors.successAccent else colors.warningAccent
                                )
                                Column {
                                    Text(
                                        text = if (allGranted) "All Core Permissions Ready" else "Runtime Permissions Required",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.headerText
                                    )
                                    if (allGranted) {
                                        Text(
                                            text = "GPS, BLE Scan/Connect, Mic & Foreground active",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary
                                        )
                                    }
                                }
                            }
                            Icon(
                                imageVector = if (permissionsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "Toggle permissions details",
                                tint = colors.textSecondary
                            )
                        }

                        AnimatedVisibility(visible = permissionsExpanded || !allGranted) {
                            Column(
                                modifier = Modifier.padding(top = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PermissionCheckRow("Fine Location (GPS & Corridor Filter)", permissions.fineLocationGranted)
                                PermissionCheckRow("Bluetooth Scan (Radar Detector BLE)", permissions.bluetoothScanGranted)
                                PermissionCheckRow("Bluetooth Connect (GATT Telemetry)", permissions.bluetoothConnectGranted)
                                PermissionCheckRow("Post Notifications (Foreground HUD)", permissions.postNotificationsGranted)
                                PermissionCheckRow("Microphone (Voice Commands)", permissions.recordAudioGranted)

                                if (!allGranted) {
                                    Button(
                                        onClick = { permissionLauncher.launch(viewModel.requiredRuntimePermissions()) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .padding(top = 4.dp)
                                            .testTag("grant_permissions_button")
                                    ) {
                                        Text(stringResource(R.string.grant_permissions))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Live BLE Scanner, Uniden Model Selector & Telemetry Stream Status Card
            item(key = "r8_scanner_card", contentType = "scanner") {
                val isConnected = unidenState is UnidenConnectionState.Connected
                val connectedDeviceName = (unidenState as? UnidenConnectionState.Connected)?.deviceName
                val rawModelName = detectorCapabilities.modelName.ifBlank { "Radar Detector" }
                val activeModelName = UnidenDetectorModel.displayModelName(rawModelName, connectedDeviceName)
                val activeShortName = if (detectorCapabilities.adapterType == AdapterType.V1_GEN2) {
                    "V1 Gen2"
                } else {
                    UnidenDetectorModel.displayShortCode(
                        detectorCapabilities.shortName.ifBlank { "DET" },
                        connectedDeviceName
                    )
                }
                val disconnectedStatusLabel = SpeedLimitEvaluator.formatDisconnectedDetectorStatus(
                    adapterType = settings.adapterType,
                    capabilities = detectorCapabilities,
                    preferredAddress = settings.preferredR8Address,
                    selectedUnidenModel = settings.unidenDetectorModel
                )
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.card),
                    border = BorderStroke(
                        colors.cardBorderWidth,
                        when {
                            colors.isBanditMode -> colors.outline
                            isConnected -> colors.successAccent.copy(alpha = 0.6f)
                            else -> colors.outline
                        }
                    ),
                    shape = RoundedCornerShape(colors.cardCornerRadius)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                    imageVector = Icons.AutoMirrored.Filled.BluetoothSearching,
                                    contentDescription = null,
                                    tint = colors.accent
                                )
                                Column {
                                    Text(
                                        text = if (isConnected) "$activeModelName BLE Scanner" else "Radar BLE Scanner",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.headerText
                                    )
                                    val stateLabel = when (val s = unidenState) {
                                        is UnidenConnectionState.Connected ->
                                            "Streaming from ${s.deviceName} ($activeModelName)"
                                        is UnidenConnectionState.Connecting -> "Connecting to ${s.deviceName}..."
                                        is UnidenConnectionState.Scanning -> "Scanning nearby BLE peripherals..."
                                        is UnidenConnectionState.PairingRequired -> s.message
                                        is UnidenConnectionState.Error -> s.message
                                        UnidenConnectionState.Disconnected ->
                                            "$disconnectedStatusLabel • Tap Scan BLE to discover detector"
                                    }
                                    Text(
                                        text = stateLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            FilledTonalButton(
                                onClick = {
                                    if (isScanningBle) viewModel.stopBleScan() else viewModel.startBleScan()
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("scan_ble_button")
                            ) {
                                if (isScanningBle) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Stop")
                                } else {
                                    Text("Scan BLE")
                                }
                            }
                        }

                        // Hardware Family Selector (Auto-Detect, Uniden, V1 Gen2) + R4/R8/R9 sub-row + V1 Analyzer Mode
                        UnidenModelSelectorSection(
                            isConnected = isConnected,
                            connectedDisplayModelName = activeModelName,
                            selectedAdapterType = settings.adapterType,
                            selectedModel = settings.unidenDetectorModel,
                            activeCapabilities = detectorCapabilities,
                            v1AnalyzerMode = v1AnalyzerMode,
                            isMotionLocked = isMotionLocked,
                            onConfirmPassenger = { viewModel.confirmPassengerOverride() },
                            onSelectAdapterType = { viewModel.selectAdapterType(it) },
                            onSelectModel = { model ->
                                viewModel.selectUnidenDetectorModel(model = model, autoDetect = false)
                            },
                            onSelectV1AnalyzerMode = { viewModel.setV1AnalyzerMode(it) }
                        )

                        R8TelemetryStatsTextSlot(
                            viewModel = viewModel,
                            isConnected = isConnected
                        )

                        val isDevicesMuteActive = remember(
                            r8Muted,
                            activeRadarAlert,
                            instantMuteUntilMs,
                            instantMuteRemainingSec,
                            manualMuteUntilMs,
                            muteTimerTransitionTick
                        ) {
                            val nowMs = System.currentTimeMillis()
                            val explicitSessionMute = RadarAdapterCoordinator.isManualMuteLatched() ||
                                RadarAppState.isManualMuteActive(nowMs) ||
                                RadarAppState.isInstantMuteActive(nowMs)
                            if (explicitSessionMute) {
                                true
                            } else {
                                val liveAlert = activeRadarAlert?.takeIf { !it.isGhostTail }
                                liveAlert?.isMuted ?: r8Muted
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (isDevicesMuteActive) {
                                        RadarAdapterCoordinator.unmuteAllAndSyncHardware()
                                    } else {
                                        if (r8Muted) {
                                            RadarAppState.setR8Muted(muted = false, dispatchHardwareCommand = false)
                                        }
                                        viewModel.toggleMuteR8()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("r8_devices_mute_button")
                            ) {
                                Icon(
                                    imageVector = if (isDevicesMuteActive) {
                                        Icons.AutoMirrored.Filled.VolumeOff
                                    } else {
                                        Icons.AutoMirrored.Filled.VolumeUp
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                val muteBtnTarget = if (isConnected) activeShortName else "Radar"
                                Text(if (isDevicesMuteActive) "Unmute $muteBtnTarget" else "Mute $muteBtnTarget")
                            }
                            if (detectorCapabilities.supportsUserMark) {
                                OutlinedButton(
                                    onClick = { viewModel.sendUserMarkR8() },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("r8_user_mark_button")
                                ) {
                                    Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("User Mark")
                                }
                            }
                        }
                        if (diagnosticsUnlocked) {
                            FilledTonalButton(
                                onClick = onOpenDiagnostics,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("open_diagnostics_button")
                            ) {
                                Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Open Full Diagnostics Screen")
                            }
                        }
                    }
                }
            }

            // Raw BLE Hex Packet Console (visible only when Diagnostics is unlocked)
            if (diagnosticsUnlocked) {
                item(key = "ble_hex_console", contentType = "console") {
                    BleRawPacketConsoleSlot(viewModel = viewModel)
                }
            }

            // Collapsible Unified Bluetooth / Radar Detector Device Dropdown Selector
            item(key = "bluetooth_device_selector_card", contentType = "bt_selector") {
                val selectedDevice = allBluetoothDevices.firstOrNull {
                    it.address.equals(selectedBtAddress, ignoreCase = true)
                } ?: allBluetoothDevices.firstOrNull()
                val isSelectedConnected = selectedDevice?.isConnected == true

                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.card),
                    border = BorderStroke(
                        colors.cardBorderWidth,
                        if (isSelectedConnected && !colors.isBanditMode) colors.successAccent.copy(alpha = 0.65f) else colors.outline
                    ),
                    shape = RoundedCornerShape(colors.cardCornerRadius),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bluetooth_device_selector_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bluetooth,
                                    contentDescription = null,
                                    tint = colors.accent
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.devices_bt_selector_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = if (allBluetoothDevices.isEmpty()) {
                                            if (settings.adapterType == AdapterType.V1_GEN2) {
                                                "Tap Scan BLE to discover V1 Gen2 (no OS pairing needed)"
                                            } else {
                                                "Tap Scan BLE for V1 Gen2 or pair Uniden in Bluetooth"
                                            }
                                        } else {
                                            "${allBluetoothDevices.size} paired / discovered device${if (allBluetoothDevices.size == 1) "" else "s"}"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                            IconButton(
                                onClick = { viewModel.refreshPairedDevices() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("refresh_bt_devices_button")
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Refresh paired devices",
                                    tint = colors.accent
                                )
                            }
                        }

                        if (allBluetoothDevices.isEmpty()) {
                            Text(
                                text = "No paired or nearby Bluetooth devices found yet. Tap Scan BLE above or open Android Bluetooth Settings.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary
                            )
                            OutlinedButton(
                                onClick = {
                                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("open_bt_settings_button")
                            ) {
                                Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open Bluetooth Settings")
                            }
                        } else {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.cardElevated,
                                    border = BorderStroke(
                                        1.dp,
                                        if (btDropdownExpanded) colors.accent else colors.outline
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { btDropdownExpanded = !btDropdownExpanded }
                                        .testTag("bluetooth_device_dropdown_trigger")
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
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = selectedDevice?.name ?: stringResource(R.string.devices_bt_selector_placeholder),
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (selectedDevice?.likelyUnidenR8 == true) {
                                                    val isV1Badge = selectedDevice.name.contains("V1", ignoreCase = true) ||
                                                        selectedDevice.name.contains("Valentine", ignoreCase = true)
                                                    val detectedBadge = if (isV1Badge) {
                                                        "V1 Gen2"
                                                    } else {
                                                        val detectedModel = UnidenDetectorModel.detectFromAdvertisedName(
                                                            selectedDevice.name,
                                                            settings.unidenDetectorModel
                                                        )
                                                        UnidenDetectorModel.displayShortCode(
                                                            detectedModel.shortCode,
                                                            selectedDevice.name
                                                        )
                                                    }
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = colors.accentContainer
                                                    ) {
                                                        Text(
                                                            text = detectedBadge,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.Bold,
                                                            color = colors.onAccentContainer,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                                if (selectedDevice?.isConnected == true) {
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = colors.successAccent.copy(alpha = 0.18f)
                                                    ) {
                                                        Text(
                                                            text = "Connected",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.Bold,
                                                            color = colors.successAccent,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                } else if (selectedDevice?.isPaired == true) {
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = colors.card
                                                    ) {
                                                        Text(
                                                            text = "Paired",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = colors.textSecondary,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            if (selectedDevice != null) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    selectedDevice.rssiDbm?.let { rssi ->
                                                        RssiBarsIndicator(rssiDbm = rssi)
                                                    }
                                                    Text(
                                                        text = buildString {
                                                            append(selectedDevice.address)
                                                            selectedDevice.rssiDbm?.let { append(" • $it dBm") }
                                                        },
                                                        fontFamily = MonoFontFamily,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.textSecondary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                        Icon(
                                            imageVector = if (btDropdownExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = stringResource(R.string.devices_bt_dropdown_cd),
                                            tint = colors.textSecondary
                                        )
                                    }
                                }

                                DropdownMenu(
                                    expanded = btDropdownExpanded,
                                    onDismissRequest = { btDropdownExpanded = false },
                                    modifier = Modifier
                                        .fillMaxWidth(0.86f)
                                        .testTag("bluetooth_device_dropdown_menu")
                                ) {
                                    allBluetoothDevices.forEachIndexed { index, device ->
                                        val isChosen = device.address.equals(selectedDevice?.address, ignoreCase = true)
                                        DropdownMenuItem(
                                            text = {
                                                Column(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Text(
                                                            text = device.name,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            fontWeight = if (isChosen || device.isConnected) FontWeight.Bold else FontWeight.Medium,
                                                            color = if (device.isConnected) colors.successAccent else colors.textPrimary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f, fill = false)
                                                        )
                                                        if (device.likelyUnidenR8) {
                                                            val isV1Badge = device.name.contains("V1", ignoreCase = true) ||
                                                                device.name.contains("Valentine", ignoreCase = true)
                                                            val detectedBadge = if (isV1Badge) {
                                                                "V1 Gen2"
                                                            } else {
                                                                val detectedModel = UnidenDetectorModel.detectFromAdvertisedName(
                                                                    device.name,
                                                                    settings.unidenDetectorModel
                                                                )
                                                                UnidenDetectorModel.displayShortCode(
                                                                    detectedModel.shortCode,
                                                                    device.name
                                                                )
                                                            }
                                                            Surface(
                                                                shape = RoundedCornerShape(5.dp),
                                                                color = colors.accentContainer
                                                            ) {
                                                                Text(
                                                                    text = detectedBadge,
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = colors.onAccentContainer,
                                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                                )
                                                            }
                                                        }
                                                        if (device.isPaired) {
                                                            Text(
                                                                text = "Paired",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = colors.textSecondary
                                                            )
                                                        }
                                                    }
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        device.rssiDbm?.let { rssi ->
                                                            RssiBarsIndicator(rssiDbm = rssi)
                                                        }
                                                        Text(
                                                            text = buildString {
                                                                append(device.address)
                                                                device.rssiDbm?.let { append(" • $it dBm") }
                                                                if (device.isConnected) append(" • Active")
                                                            },
                                                            fontFamily = MonoFontFamily,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = colors.textSecondary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            },
                                            trailingIcon = if (isChosen) {
                                                {
                                                    Icon(
                                                        imageVector = Icons.Default.CheckCircle,
                                                        contentDescription = "Selected",
                                                        tint = if (device.isConnected) colors.successAccent else colors.accent,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                            onClick = {
                                                selectedBtAddress = device.address
                                                btDropdownExpanded = false
                                            },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("bluetooth_device_option_${device.address}")
                                        )
                                        if (index < allBluetoothDevices.lastIndex) {
                                            HorizontalDivider(color = colors.divider.copy(alpha = 0.6f))
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (selectedDevice != null) {
                                    if (isSelectedConnected) {
                                        OutlinedButton(
                                            onClick = { viewModel.disconnectR8() },
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("bluetooth_device_disconnect_button")
                                        ) {
                                            Text("Disconnect", maxLines = 1, softWrap = false)
                                        }
                                    } else {
                                        FilledTonalButton(
                                            onClick = {
                                                viewModel.connectR8ByAddress(
                                                    address = selectedDevice.address,
                                                    deviceName = selectedDevice.name
                                                )
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("bluetooth_device_connect_button")
                                        ) {
                                            Text("Connect Selected", maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("open_bt_settings_button")
                                ) {
                                    Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("BT Settings", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }

            // SABRE Bridge Status Card
            item(key = "sabre_bridge_card", contentType = "sabre") {
                val ipcBadgeText = when {
                    !sabreIpc.lastErrorMessage.isNullOrBlank() -> "PLUGIN ERROR"
                    sabreIpc.handshakeConfirmed -> "HANDSHAKE OK"
                    else -> "AWAITING ACK"
                }
                val ipcBadgeColor = when {
                    !sabreIpc.lastErrorMessage.isNullOrBlank() -> colors.dangerAccent
                    sabreIpc.handshakeConfirmed -> colors.successAccent
                    else -> colors.warningAccent
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.card),
                    border = BorderStroke(
                        colors.cardBorderWidth,
                        when {
                            sabreIpc.handshakeConfirmed -> colors.successAccent.copy(alpha = 0.5f)
                            sabrePluginPkg != null -> colors.accent.copy(alpha = 0.45f)
                            else -> colors.outline
                        }
                    ),
                    shape = RoundedCornerShape(colors.cardCornerRadius)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Hub, contentDescription = null, tint = colors.warningAccent)
                                Text(
                                    text = "SABRE Alert Bridge",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary
                                )
                            }
                            if (sabreIpc.isTesting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accent
                                )
                            }
                        }
                        Text(
                            text = when {
                                sabrePluginPkg != null -> {
                                    val identity = listOfNotNull(
                                        sabreIpc.pluginName,
                                        sabreIpc.pluginVersion?.let { "v$it" }
                                    ).joinToString(" ")
                                    if (identity.isNotBlank()) {
                                        "Plugin Detected: $identity ($sabrePluginPkg • SABRE v1.2)"
                                    } else {
                                        "Plugin Detected: $sabrePluginPkg (Explicit MainBroadcastReceiver + SABRE v1.2)"
                                    }
                                }
                                else -> "No WZSabre plugin detected (install WZSabre for live Waze alerts)"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary
                        )
                        if (!sabreDiagnostic.isNullOrBlank()) {
                            Text(
                                text = sabreDiagnostic.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.accent
                            )
                        }
                        Surface(
                            color = colors.cardElevated,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "IPC: $ipcBadgeText • Alerts: ${sabreIpc.lastAlertCount}",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ipcBadgeColor
                                )
                                sabreIpc.resolvedReceiver?.let { rx ->
                                    Text(
                                        text = "Receiver: $rx",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary
                                    )
                                }
                                sabreIpc.receiverResolutionStatus?.let { resolution ->
                                    Text(
                                        text = "Query: $resolution",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (resolution.startsWith("NO ")) colors.warningAccent else colors.textSecondary
                                    )
                                }
                                sabreIpc.advertisedRequestAction?.let { reqAction ->
                                    Text(
                                        text = "Fetch Action: $reqAction",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.successAccent
                                    )
                                }
                                sabreIpc.supportedSourcesSummary?.let { sources ->
                                    Text(
                                        text = "Sources: $sources",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.accent
                                    )
                                }
                                if (sabreIpc.consecutiveFetchTimeouts > 0) {
                                    Text(
                                        text = "Consecutive FETCH Timeouts: ${sabreIpc.consecutiveFetchTimeouts}",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.warningAccent
                                    )
                                }
                                sabreIpc.lastErrorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                                    Text(
                                        text = "Error: $err",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.dangerAccent
                                    )
                                }
                                Text(
                                    text = sabreIpc.lastSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary
                                )
                            }
                        }
                        if (sabreIpc.consecutiveFetchTimeouts > 0) {
                            Surface(
                                color = colors.warningAccent.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("sabre_fetch_timeout_banner")
                            ) {
                                Text(
                                    text = if (sabreIpc.handshakeConfirmed) {
                                        stringResource(
                                            R.string.sabre_handshake_ok_fetch_timeout_note,
                                            sabreIpc.consecutiveFetchTimeouts
                                        )
                                    } else {
                                        stringResource(
                                            R.string.sabre_fetch_timeout_note,
                                            sabreIpc.consecutiveFetchTimeouts
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.warningAccent,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        } else if (sabrePluginPkg != null && !sabreIpc.handshakeConfirmed) {
                            Surface(
                                color = colors.warningAccent.copy(alpha = 0.10f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.sabre_battery_tip),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.warningAccent,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                        val highlightWakeAltStartup = sabreIpc.consecutiveFetchTimeouts > 0
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { viewModel.launchSabrePlugin(context) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("launch_sabre_button")
                            ) {
                                Text(
                                    text = "Launch WZSabre",
                                    textAlign = TextAlign.Center
                                )
                            }
                            if (highlightWakeAltStartup) {
                                Button(
                                    onClick = { viewModel.wakeSabreAltStartup(context) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.warningBg,
                                        contentColor = colors.onWarning
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("wake_sabre_alt_startup_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.sabre_wake_alt_startup_button),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { viewModel.wakeSabreAltStartup(context) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("wake_sabre_alt_startup_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.sabre_wake_alt_startup_button),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { viewModel.testSabreConnection() },
                            enabled = !sabreIpc.isTesting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("poll_sabre_button")
                        ) {
                            Text(
                                if (sabreIpc.isTesting) stringResource(R.string.sabre_testing_label)
                                else "Test WZSabre"
                            )
                        }
                        if (sabrePluginPkg != null) {
                            OutlinedButton(
                                onClick = {
                                    val pkg = sabrePluginPkg ?: return@OutlinedButton
                                    runCatching {
                                        val settingsIntent = Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", pkg, null)
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(settingsIntent)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("sabre_app_settings_button")
                            ) {
                                Icon(
                                    Icons.Default.Tune,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.sabre_app_settings_button))
                            }
                        }

                        // Expandable Live IPC Log Console (visible only when Diagnostics is unlocked)
                        if (diagnosticsUnlocked) {
                            Surface(
                                color = colors.cardElevated,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, colors.outline),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .clickable { sabreIpcLogExpanded = !sabreIpcLogExpanded }
                                            .padding(horizontal = 12.dp, vertical = 10.dp)
                                            .testTag("sabre_ipc_log_toggle"),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Terminal,
                                                contentDescription = null,
                                                tint = colors.accent,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = "${stringResource(R.string.sabre_ipc_log_title)} (${sabreIpc.traceLog.size})",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = colors.textPrimary
                                            )
                                        }
                                        Icon(
                                            imageVector = if (sabreIpcLogExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = if (sabreIpcLogExpanded) "Collapse IPC log" else "Expand IPC log",
                                            tint = colors.textSecondary
                                        )
                                    }
                                    AnimatedVisibility(visible = sabreIpcLogExpanded) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                FilledTonalButton(
                                                    onClick = {
                                                        clipboardManager.setText(
                                                            AnnotatedString(viewModel.formatSabreDiagnosticsReport())
                                                        )
                                                        sabreCopiedFeedback = true
                                                    },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .heightIn(min = 48.dp)
                                                        .testTag("sabre_copy_diagnostics_button")
                                                ) {
                                                    Icon(
                                                        imageVector = if (sabreCopiedFeedback) Icons.Default.CheckCircle else Icons.Default.ContentCopy,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(
                                                        if (sabreCopiedFeedback) stringResource(R.string.sabre_copied_label)
                                                        else stringResource(R.string.sabre_copy_log_button)
                                                    )
                                                }
                                                OutlinedButton(
                                                    onClick = { viewModel.clearSabreIpcLog() },
                                                    enabled = sabreIpc.traceLog.isNotEmpty(),
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("sabre_clear_diagnostics_button")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.DeleteSweep,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(stringResource(R.string.sabre_clear_log_button))
                                                }
                                            }
                                            if (sabreIpc.discoveredReceivers.isNotEmpty()) {
                                                Text(
                                                    text = "Manifest Receivers: ${sabreIpc.discoveredReceivers.joinToString(", ")}",
                                                    fontFamily = MonoFontFamily,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.textMuted
                                                )
                                            }
                                            Surface(
                                                color = colors.card,
                                                shape = RoundedCornerShape(8.dp),
                                                border = BorderStroke(1.dp, colors.outline),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                if (sabreIpc.traceLog.isEmpty()) {
                                                    Text(
                                                        text = stringResource(R.string.sabre_ipc_log_empty),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = colors.textMuted,
                                                        modifier = Modifier.padding(10.dp)
                                                    )
                                                } else {
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(10.dp),
                                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        sabreIpc.traceLog.take(18).forEach { entry ->
                                                            val lineColor = when (entry.direction) {
                                                                RadarAppState.SabreIpcDirection.TX -> colors.accent
                                                                RadarAppState.SabreIpcDirection.RX -> colors.successAccent
                                                                RadarAppState.SabreIpcDirection.FALLBACK -> colors.warningAccent
                                                                RadarAppState.SabreIpcDirection.WARN -> colors.dangerAccent
                                                            }
                                                            Text(
                                                                text = entry.formattedLine(),
                                                                fontFamily = MonoFontFamily,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = lineColor
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "devices_bottom_spacer", contentType = "spacer") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

private data class SelectableBluetoothDevice(
    val name: String,
    val address: String,
    val likelyUnidenR8: Boolean,
    val isPaired: Boolean,
    val rssiDbm: Int?,
    val isConnected: Boolean
)

@Composable
private fun R8TelemetryStatsTextSlot(
    viewModel: RadarHudViewModel,
    isConnected: Boolean
) {
    val colors = RadarTheme.colors
    val telemetryStats by viewModel.telemetryStats.collectAsStateWithLifecycle()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Packets: ${telemetryStats.packetsReceived}  •  Alerts: ${telemetryStats.alertsParsed}" +
                (telemetryStats.rssiDbm?.let { "  •  RSSI: $it dBm" } ?: ""),
            fontFamily = MonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            color = if (isConnected) colors.successAccent else colors.textSecondary,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun BleRawPacketConsoleSlot(viewModel: RadarHudViewModel) {
    val context = LocalContext.current
    val bleHexPackets by viewModel.bleHexPackets.collectAsStateWithLifecycle()
    val bleBufferUsedBytes by viewModel.bleBufferUsedBytes.collectAsStateWithLifecycle()
    val bleHexPaused by viewModel.bleHexPaused.collectAsStateWithLifecycle()
    val bleTotalPacketsCaptured by viewModel.bleTotalPacketsCaptured.collectAsStateWithLifecycle()
    val bleVerboseRawDebug by viewModel.bleVerboseRawDebug.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val connectedModelName = (unidenState as? UnidenConnectionState.Connected)?.let { connected ->
        detectorCapabilities.modelName.takeIf { it.isNotBlank() }?.let { baseName ->
            UnidenDetectorModel.displayModelName(baseName, connected.deviceName)
        }
    }

    BleRawPacketConsoleCard(
        entries = bleHexPackets,
        totalCaptured = bleTotalPacketsCaptured,
        isPaused = bleHexPaused,
        connectedModelName = connectedModelName,
        verboseRawBleEnabled = bleVerboseRawDebug,
        onToggleVerboseRawBle = { viewModel.toggleBleVerboseRawDebug() },
        onTogglePause = { viewModel.toggleBleHexPause() },
        onClear = { viewModel.clearBleHexPackets() },
        onExportText = { viewModel.exportBleHexReport() },
        bufferUsedBytes = bleBufferUsedBytes,
        onExportLogFile = { viewModel.shareBleHexLog(context) }
    )
}

@Composable
private fun RssiBarsIndicator(rssiDbm: Int) {
    val colors = RadarTheme.colors
    val activeBars = when {
        rssiDbm >= -60 -> 4
        rssiDbm >= -72 -> 3
        rssiDbm >= -85 -> 2
        else -> 1
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        for (i in 1..4) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height((4 + i * 3).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        if (i <= activeBars) colors.successAccent else colors.textMuted.copy(alpha = 0.4f)
                    )
            )
        }
    }
}

@Composable
private fun UnidenModelSelectorSection(
    isConnected: Boolean,
    connectedDisplayModelName: String,
    selectedAdapterType: AdapterType,
    selectedModel: UnidenDetectorModel,
    activeCapabilities: com.example.state.DetectorCapabilities,
    v1AnalyzerMode: V1AnalyzerModeOption,
    isMotionLocked: Boolean,
    onConfirmPassenger: () -> Unit,
    onSelectAdapterType: (AdapterType) -> Unit,
    onSelectModel: (UnidenDetectorModel) -> Unit,
    onSelectV1AnalyzerMode: (V1AnalyzerModeOption) -> Unit
) {
    val colors = RadarTheme.colors
    val profileDisplayName = when {
        isConnected -> connectedDisplayModelName.ifBlank { activeCapabilities.modelName.ifBlank { "Radar" } }
        selectedAdapterType == AdapterType.AUTO -> "Auto-Detect"
        selectedAdapterType == AdapterType.V1_GEN2 -> "Valentine One V1 Gen2"
        else -> selectedModel.displayName
    }
    val capabilityCaption = buildString {
        append(profileDisplayName)
        append(" • ")
        append(if (activeCapabilities.supportsArrows) "3-Way Arrows" else "Omni 360° Lockouts")
        if (activeCapabilities.supportsDetectorGps) {
            append(" • Det GPS")
        }
    }

    Surface(
        color = colors.cardElevated,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("devices_uniden_model_selector_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Radar Model Profile",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                Text(
                    text = capabilityCaption,
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isMotionLocked) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.card)
                        .clickable(onClick = onConfirmPassenger)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("devices_hardware_passenger_unlock_row"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Locked > 5 mph",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warningAccent
                    )
                    Text(
                        text = stringResource(R.string.garage_passenger_confirm_button),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.accent
                    )
                }
            }

            // Top row: 3 family pills (Auto-Detect, Uniden, V1 Gen2)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                UnidenModelOptionChip(
                    label = "Auto-Detect",
                    selected = selectedAdapterType == AdapterType.AUTO,
                    onClick = {
                        if (isMotionLocked) onConfirmPassenger() else onSelectAdapterType(AdapterType.AUTO)
                    },
                    testTag = "uniden_model_chip_auto",
                    modifier = Modifier.weight(1f)
                )
                UnidenModelOptionChip(
                    label = "Uniden",
                    selected = selectedAdapterType == AdapterType.UNIDEN,
                    onClick = {
                        if (isMotionLocked) onConfirmPassenger() else onSelectAdapterType(AdapterType.UNIDEN)
                    },
                    testTag = "hardware_family_chip_uniden",
                    modifier = Modifier.weight(1f)
                )
                UnidenModelOptionChip(
                    label = "V1 Gen2",
                    selected = selectedAdapterType == AdapterType.V1_GEN2,
                    onClick = {
                        if (isMotionLocked) onConfirmPassenger() else onSelectAdapterType(AdapterType.V1_GEN2)
                    },
                    testTag = "hardware_family_chip_v1_gen2",
                    modifier = Modifier.weight(1f)
                )
            }

            // Conditional R4 / R8 / R9 sub-row shown underneath only when Uniden is selected
            if (selectedAdapterType == AdapterType.UNIDEN) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("devices_uniden_model_sub_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    UnidenModelOptionChip(
                        label = "R4",
                        selected = selectedModel == UnidenDetectorModel.R4,
                        onClick = {
                            if (isMotionLocked) onConfirmPassenger() else onSelectModel(UnidenDetectorModel.R4)
                        },
                        testTag = "uniden_model_chip_r4",
                        modifier = Modifier.weight(1f)
                    )
                    UnidenModelOptionChip(
                        label = "R8",
                        selected = selectedModel == UnidenDetectorModel.R8,
                        onClick = {
                            if (isMotionLocked) onConfirmPassenger() else onSelectModel(UnidenDetectorModel.R8)
                        },
                        testTag = "uniden_model_chip_r8",
                        modifier = Modifier.weight(1f)
                    )
                    UnidenModelOptionChip(
                        label = "R9",
                        selected = selectedModel == UnidenDetectorModel.R9,
                        onClick = {
                            if (isMotionLocked) onConfirmPassenger() else onSelectModel(UnidenDetectorModel.R9)
                        },
                        testTag = "uniden_model_chip_r9",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Compact V1 Analyzer Mode selector shown strictly when active capabilities belong to V1
            if (activeCapabilities.adapterType == AdapterType.V1_GEN2) {
                HorizontalDivider(color = colors.divider.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "V1 Analyzer Mode",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = v1AnalyzerMode.label,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("devices_v1_analyzer_mode_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    V1AnalyzerModeOption.entries.forEach { mode ->
                        UnidenModelOptionChip(
                            label = mode.label,
                            selected = v1AnalyzerMode == mode,
                            onClick = {
                                if (isMotionLocked) onConfirmPassenger() else onSelectV1AnalyzerMode(mode)
                            },
                            testTag = "devices_v1_mode_chip_${mode.name.lowercase()}",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UnidenModelOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) colors.accentContainer else colors.card,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) colors.accent else colors.outline
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.onAccentContainer else colors.textSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PermissionCheckRow(label: String, granted: Boolean) {
    val colors = RadarTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
            contentDescription = if (granted) "Granted" else "Missing",
            tint = if (granted) colors.successAccent else colors.warningAccent
        )
    }
}
