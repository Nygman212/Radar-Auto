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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.example.state.RadarAppState
import com.example.state.SabreStatus
import com.example.state.UnidenConnectionState
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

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
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val sabrePluginPkg by viewModel.sabrePluginPackage.collectAsStateWithLifecycle()
    val sabreDiagnostic by viewModel.sabreDiagnostic.collectAsStateWithLifecycle()
    val sabreIpc by viewModel.sabreIpcDiagnostics.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    var permissionsExpanded by rememberSaveable { mutableStateOf(!permissions.allCoreGranted) }
    var sabreIpcLogExpanded by rememberSaveable { mutableStateOf(false) }
    var sabreCopiedFeedback by rememberSaveable { mutableStateOf(false) }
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
                    color = colors.textPrimary
                )
            }

            // Runtime Permissions Card (collapses neatly once all permissions are granted)
            item(key = "permissions_card", contentType = "permissions") {
                val allGranted = permissions.allCoreGranted
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.card),
                    border = BorderStroke(
                        1.dp,
                        if (allGranted) colors.successAccent.copy(alpha = 0.5f) else colors.warningAccent.copy(alpha = 0.5f)
                    ),
                    shape = RoundedCornerShape(18.dp)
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
                                        color = colors.textPrimary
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
                                PermissionCheckRow("Bluetooth Scan (Uniden R8 BLE)", permissions.bluetoothScanGranted)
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

            // Live BLE Scanner & Telemetry Stream Status Card
            item(key = "r8_scanner_card", contentType = "scanner") {
                val isConnected = unidenState is UnidenConnectionState.Connected
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.card),
                    border = BorderStroke(
                        1.dp,
                        if (isConnected) colors.successAccent.copy(alpha = 0.6f) else colors.accent.copy(alpha = 0.35f)
                    ),
                    shape = RoundedCornerShape(18.dp)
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
                                        text = "Uniden R8 BLE Scanner",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary
                                    )
                                    val stateLabel = when (val s = unidenState) {
                                        is UnidenConnectionState.Connected -> "Streaming from ${s.deviceName}"
                                        is UnidenConnectionState.Connecting -> "Connecting to ${s.deviceName}..."
                                        is UnidenConnectionState.Scanning -> "Scanning nearby BLE peripherals..."
                                        is UnidenConnectionState.PairingRequired -> s.message
                                        is UnidenConnectionState.Error -> s.message
                                        UnidenConnectionState.Disconnected -> "Idle • Tap Scan BLE to discover R8"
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

                        R8TelemetryStatsTextSlot(
                            viewModel = viewModel,
                            isConnected = isConnected
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.toggleMuteR8() },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("r8_devices_mute_button")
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
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (r8Muted) "Unmute R8" else "Mute R8")
                            }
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

            // Uniden R8 Raw BLE Hex Packet Console (isolated in its own recomposition scope)
            item(key = "ble_hex_console", contentType = "console") {
                BleRawPacketConsoleSlot(viewModel = viewModel)
            }

            if (scannedBleDevices.isNotEmpty()) {
                item(key = "scanned_ble_header", contentType = "subheader") {
                    Text(
                        text = "Nearby BLE Devices (${scannedBleDevices.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                }
                items(
                    items = scannedBleDevices,
                    key = { "scan_${it.address}" },
                    contentType = { "ble_device" }
                ) { device ->
                    val isConnectedToThis = unidenState is UnidenConnectionState.Connected &&
                        (unidenState as UnidenConnectionState.Connected).deviceAddress == device.address

                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(
                            1.dp,
                            if (isConnectedToThis) colors.successAccent
                            else if (device.likelyUnidenR8) colors.accent.copy(alpha = 0.6f)
                            else colors.outline
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = device.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary
                                    )
                                    if (device.likelyUnidenR8) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = colors.accentContainer
                                        ) {
                                            Text(
                                                text = "R8",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.onAccentContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    if (device.isBonded) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = colors.successAccent.copy(alpha = 0.16f)
                                        ) {
                                            Text(
                                                text = "Paired",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.successAccent,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    RssiBarsIndicator(rssiDbm = device.rssi)
                                    Text(
                                        text = "${device.address} • ${device.rssi} dBm",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                            if (isConnectedToThis) {
                                OutlinedButton(
                                    onClick = { viewModel.disconnectR8() },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Disconnect")
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { viewModel.connectR8ByAddress(device.address) },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("connect_scanned_${device.address}")
                                ) {
                                    Text("Connect")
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
                        1.dp,
                        when {
                            sabreIpc.handshakeConfirmed -> colors.successAccent.copy(alpha = 0.5f)
                            sabrePluginPkg != null -> colors.accent.copy(alpha = 0.45f)
                            else -> colors.outline
                        }
                    ),
                    shape = RoundedCornerShape(18.dp)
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

                        // Expandable Live IPC Log Console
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

            // Uniden R8 Paired Devices Section
            item(key = "paired_header", contentType = "subheader") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Paired Uniden R8 / BLE Devices",
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Pair R8 in Android Bluetooth first and disconnect Highway Radar / R/Tach (1 BLE slot).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary
                        )
                    }
                    IconButton(
                        onClick = { viewModel.refreshPairedDevices() },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Refresh paired devices",
                            tint = colors.accent
                        )
                    }
                }
            }

            if (pairedDevices.isEmpty()) {
                item(key = "paired_empty", contentType = "empty") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "No paired Bluetooth devices found (or Bluetooth permission not yet granted).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary
                            )
                            OutlinedButton(
                                onClick = {
                                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Bluetooth, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open Bluetooth Settings")
                            }
                        }
                    }
                }
            } else {
                items(
                    items = pairedDevices,
                    key = { it.address },
                    contentType = { "paired_device" }
                ) { device ->
                    val isConnectedToThis = unidenState is UnidenConnectionState.Connected &&
                        (unidenState as UnidenConnectionState.Connected).deviceAddress == device.address

                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(
                            1.dp,
                            if (isConnectedToThis) colors.successAccent else colors.outline
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = device.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary
                                    )
                                    if (device.likelyUnidenR8) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = colors.accentContainer
                                        ) {
                                            Text(
                                                text = "R8",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.onAccentContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = device.address,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary
                                )
                            }
                            if (isConnectedToThis) {
                                OutlinedButton(
                                    onClick = { viewModel.disconnectR8() },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Disconnect")
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { viewModel.connectR8ByAddress(device.address) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Connect")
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
    val bleHexPackets by viewModel.bleHexPackets.collectAsStateWithLifecycle()
    val bleHexPaused by viewModel.bleHexPaused.collectAsStateWithLifecycle()
    val bleTotalPacketsCaptured by viewModel.bleTotalPacketsCaptured.collectAsStateWithLifecycle()

    BleRawPacketConsoleCard(
        entries = bleHexPackets,
        totalCaptured = bleTotalPacketsCaptured,
        isPaused = bleHexPaused,
        onTogglePause = { viewModel.toggleBleHexPause() },
        onClear = { viewModel.clearBleHexPackets() },
        onExportText = { viewModel.exportBleHexReport() }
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
