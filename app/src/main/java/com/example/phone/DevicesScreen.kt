package com.example.phone

import android.content.Intent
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
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.SabreStatus
import com.example.state.UnidenConnectionState
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDim
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary

@Composable
fun DevicesScreen(
    viewModel: RadarHudViewModel,
    onOpenDiagnostics: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val pairedDevices by viewModel.pairedDevices.collectAsStateWithLifecycle()
    val isScanningBle by viewModel.isScanningBle.collectAsStateWithLifecycle()
    val scannedBleDevices by viewModel.scannedBleDevices.collectAsStateWithLifecycle()
    val telemetryStats by viewModel.telemetryStats.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val sabrePluginPkg by viewModel.sabrePluginPackage.collectAsStateWithLifecycle()
    val sabreDiagnostic by viewModel.sabreDiagnostic.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val bleHexPackets by viewModel.bleHexPackets.collectAsStateWithLifecycle()
    val bleHexPaused by viewModel.bleHexPaused.collectAsStateWithLifecycle()
    val bleTotalPacketsCaptured by viewModel.bleTotalPacketsCaptured.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var permissionsExpanded by rememberSaveable { mutableStateOf(!permissions.allCoreGranted) }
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

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "Hardware & Permissions",
                style = MaterialTheme.typography.headlineMedium
            )
        }

        // Runtime Permissions Card (collapses neatly once all permissions are granted)
        item {
            val allGranted = permissions.allCoreGranted
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (allGranted) SignalEmeraldDim.copy(alpha = 0.32f) else CockpitCard
                ),
                border = BorderStroke(
                    1.dp,
                    if (allGranted) SignalEmerald.copy(alpha = 0.5f) else RadarAmber.copy(alpha = 0.5f)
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
                                tint = if (allGranted) SignalEmerald else RadarAmber
                            )
                            Column {
                                Text(
                                    text = if (allGranted) "All Core Permissions Ready" else "Runtime Permissions Required",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                if (allGranted) {
                                    Text(
                                        text = "GPS, BLE Scan/Connect, Mic & Foreground active",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                        Icon(
                            imageVector = if (permissionsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle permissions details",
                            tint = TextSecondary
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
        item {
            val isConnected = unidenState is UnidenConnectionState.Connected
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitCard),
                border = BorderStroke(
                    1.dp,
                    if (isConnected) SignalEmerald.copy(alpha = 0.6f) else ElectricCyan.copy(alpha = 0.35f)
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
                                tint = ElectricCyan
                            )
                            Column {
                                Text("Uniden R8 BLE Scanner", style = MaterialTheme.typography.titleMedium)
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
                                    color = TextSecondary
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
                            color = if (isConnected) SignalEmerald else TextSecondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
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

        // Uniden R8 Raw BLE Hex Packet Console
        item {
            BleRawPacketConsoleCard(
                entries = bleHexPackets,
                totalCaptured = bleTotalPacketsCaptured,
                isPaused = bleHexPaused,
                onTogglePause = { viewModel.toggleBleHexPause() },
                onClear = { viewModel.clearBleHexPackets() },
                onExportText = { viewModel.exportBleHexReport() }
            )
        }

        if (scannedBleDevices.isNotEmpty()) {
            item {
                Text(
                    text = "Nearby BLE Devices (${scannedBleDevices.size})",
                    style = MaterialTheme.typography.titleMedium
                )
            }
            items(scannedBleDevices, key = { "scan_${it.address}" }) { device ->
                val isConnectedToThis = unidenState is UnidenConnectionState.Connected &&
                    (unidenState as UnidenConnectionState.Connected).deviceAddress == device.address

                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(
                        1.dp,
                        if (isConnectedToThis) SignalEmerald
                        else if (device.likelyUnidenR8) ElectricCyan.copy(alpha = 0.6f)
                        else CockpitOutline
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
                                Text(device.name, style = MaterialTheme.typography.titleMedium)
                                if (device.likelyUnidenR8) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = ElectricCyan.copy(alpha = 0.16f)
                                    ) {
                                        Text(
                                            text = "R8",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ElectricCyan,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                if (device.isBonded) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = SignalEmerald.copy(alpha = 0.16f)
                                    ) {
                                        Text(
                                            text = "Paired",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SignalEmerald,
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
                                    color = TextSecondary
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
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitCard),
                border = BorderStroke(
                    1.dp,
                    if (sabrePluginPkg != null) ElectricCyan.copy(alpha = 0.45f) else CockpitOutline
                ),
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
                        Icon(Icons.Default.Hub, contentDescription = null, tint = RadarAmber)
                        Text("SABRE Alert Bridge", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = when {
                            sabrePluginPkg != null -> "Plugin Detected: $sabrePluginPkg (Explicit MainBroadcastReceiver + SABRE v1.2)"
                            sabreStatus == SabreStatus.STANDALONE_ACTIVE -> "Standalone Direct Feed Active (No external WZSabre APK detected)"
                            else -> "SABRE Feed Idle"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                    if (!sabreDiagnostic.isNullOrBlank()) {
                        Text(
                            text = sabreDiagnostic.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = ElectricCyan
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { viewModel.launchSabrePlugin(context) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("launch_sabre_button")
                        ) {
                            Text("Launch WZSabre")
                        }
                        OutlinedButton(
                            onClick = { viewModel.pollSabreNow() },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("poll_sabre_button")
                        ) {
                            Text("Test Poll")
                        }
                    }
                }
            }
        }

        // Uniden R8 Paired Devices Section
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Paired Uniden R8 / BLE Devices", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "Pair R8 in Android Bluetooth first and disconnect Highway Radar / R/Tach (1 BLE slot).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
                IconButton(
                    onClick = { viewModel.refreshPairedDevices() },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh paired devices", tint = ElectricCyan)
                }
            }
        }

        if (pairedDevices.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(1.dp, CockpitOutline),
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
                            color = TextSecondary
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
            items(pairedDevices, key = { it.address }) { device ->
                val isConnectedToThis = unidenState is UnidenConnectionState.Connected &&
                    (unidenState as UnidenConnectionState.Connected).deviceAddress == device.address

                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(
                        1.dp,
                        if (isConnectedToThis) SignalEmerald else CockpitOutline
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
                                Text(device.name, style = MaterialTheme.typography.titleMedium)
                                if (device.likelyUnidenR8) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = ElectricCyan.copy(alpha = 0.16f)
                                    ) {
                                        Text(
                                            text = "R8",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ElectricCyan,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = device.address,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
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
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun RssiBarsIndicator(rssiDbm: Int) {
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
                        if (i <= activeBars) SignalEmerald else TextMuted.copy(alpha = 0.4f)
                    )
            )
        }
    }
}

@Composable
private fun PermissionCheckRow(label: String, granted: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
            contentDescription = if (granted) "Granted" else "Missing",
            tint = if (granted) SignalEmerald else RadarAmber
        )
    }
}
