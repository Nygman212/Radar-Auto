package com.example.phone

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.service.VehicleProfileMonitor
import com.example.state.PairedBtDevice
import com.example.state.UnidenConnectionState
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt

/**
 * Modal bottom sheet launched from Garage & Vehicles to pick an existing non-wearable Bluetooth
 * connection or open system Bluetooth settings to pair a new car head unit. Selecting a device
 * whitelists its MAC address and associates any currently connected radar detector.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GarageBluetoothLinkSheet(
    pairedDevices: List<PairedBtDevice>,
    savedProfiles: Map<String, VehicleProfile>,
    connectedIdentity: VehicleIdentity?,
    unidenConnectionState: UnidenConnectionState,
    hasBluetoothPermission: Boolean,
    onRefreshDevices: () -> Unit,
    onSelectBluetoothCar: (address: String, name: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val connectedDetectorName = (unidenConnectionState as? UnidenConnectionState.Connected)
        ?.deviceName
        ?.trim()
        ?.ifEmpty { "Uniden R8" }

    val carCandidates = remember(pairedDevices, connectedIdentity) {
        val out = mutableListOf<Pair<String, String>>()
        val seen = HashSet<String>()

        val connMac = connectedIdentity?.bluetoothAddress?.trim()?.takeIf { it.isNotEmpty() }
        val connName = connectedIdentity?.bluetoothName?.trim()?.takeIf {
            it.isNotEmpty() &&
                !VehicleProfileMonitor.isIgnoredDetectorName(it) &&
                !VehicleProfileClassifier.isWearableOrWatchName(it)
        }
        if (connMac != null && connName != null && seen.add(connMac.uppercase())) {
            out.add(connMac to connName)
        }

        pairedDevices
            .filterNot { dev ->
                dev.likelyUnidenR8 ||
                    dev.isWearable ||
                    VehicleProfileMonitor.isIgnoredDetectorName(dev.name) ||
                    VehicleProfileClassifier.isWearableDevice(dev.majorDeviceClass, dev.name)
            }
            .forEach { dev ->
                val cleanAddr = dev.address.trim()
                if (cleanAddr.isNotEmpty() && seen.add(cleanAddr.uppercase())) {
                    out.add(cleanAddr to dev.name.ifBlank { cleanAddr })
                }
            }
        out
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        modifier = Modifier.testTag("garage_bt_link_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                        imageVector = Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = stringResource(R.string.garage_bt_sheet_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 2
                    )
                }
                IconButton(
                    onClick = onRefreshDevices,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("garage_bt_sheet_refresh")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.garage_bt_refresh_cd),
                        tint = colors.accent
                    )
                }
            }

            Text(
                text = stringResource(R.string.garage_bt_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )

            // Active connected detector association banner
            if (connectedDetectorName != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.successBg.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, colors.successAccent.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("garage_bt_sheet_detector_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Radar,
                            contentDescription = null,
                            tint = colors.successAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.garage_bt_sheet_detector_banner, connectedDetectorName),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                    }
                }
            }

            // Pair a new Bluetooth car device via Android system Bluetooth settings
            FilledTonalButton(
                onClick = {
                    runCatching {
                        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("garage_bt_pair_new_button")
            ) {
                Icon(
                    imageVector = Icons.Default.BluetoothSearching,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.garage_bt_sheet_pair_new),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Text(
                text = stringResource(R.string.garage_bt_sheet_existing_header),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )

            if (!hasBluetoothPermission && carCandidates.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.garage_bt_permission_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else if (carCandidates.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.garage_bt_sheet_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        items = carCandidates,
                        key = { _, pair -> pair.first }
                    ) { index, (mac, name) ->
                        val isConnectedNow = connectedIdentity?.bluetoothAddress
                            ?.equals(mac, ignoreCase = true) == true
                        val existingLinked = savedProfiles.values.firstOrNull {
                            it.bluetoothAddress?.equals(mac, ignoreCase = true) == true
                        }
                        Surface(
                            onClick = { onSelectBluetoothCar(mac, name) },
                            shape = RoundedCornerShape(14.dp),
                            color = colors.cardElevated,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isConnectedNow) colors.successAccent else colors.outline
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .testTag("garage_bt_candidate_$index")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bluetooth,
                                    contentDescription = null,
                                    tint = if (isConnectedNow) colors.successAccent else colors.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val subLine = buildString {
                                        append(mac)
                                        if (isConnectedNow) {
                                            append(" • ")
                                            append(stringResource(R.string.garage_bt_sheet_connected_tag))
                                        }
                                        if (existingLinked != null) {
                                            append(" • ")
                                            append(stringResource(R.string.garage_bt_sheet_linked_tag, existingLinked.displayName))
                                        }
                                    }
                                    Text(
                                        text = subLine,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = null,
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

/**
 * Motion safety banner displayed inside Garage & Vehicles above 5 mph (or while passenger edit
 * mode is unlocked until app restart / manual re-lock).
 */
@Composable
internal fun GaragePassengerMotionBanner(
    currentSpeedMph: Double,
    areSetupEditsLocked: Boolean,
    passengerOverrideConfirmed: Boolean,
    onConfirmPassenger: () -> Unit,
    onRelockPassenger: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    if (areSetupEditsLocked) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.warningAccent.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.7f)),
            modifier = modifier
                .fillMaxWidth()
                .testTag("garage_passenger_lock_banner")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = colors.warningAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(
                            R.string.garage_passenger_lock_title,
                            currentSpeedMph.roundToInt().coerceAtLeast(6)
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                }
                Text(
                    text = stringResource(R.string.garage_passenger_lock_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                Button(
                    onClick = onConfirmPassenger,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.warningAccent,
                        contentColor = androidx.compose.ui.graphics.Color(0xFF0F172A)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("garage_confirm_passenger_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.garage_passenger_confirm_button),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    } else if (passengerOverrideConfirmed) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.accentContainer.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f)),
            modifier = modifier
                .fillMaxWidth()
                .testTag("garage_passenger_unlocked_banner")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.LockOpen,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.garage_passenger_unlocked_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = stringResource(R.string.garage_passenger_unlocked_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                OutlinedButton(
                    onClick = onRelockPassenger,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("garage_relock_passenger_button")
                ) {
                    Text(
                        text = stringResource(R.string.garage_passenger_relock_button),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
internal fun GaragePassengerConfirmDialog(
    onConfirmPassenger: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.card,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        icon = {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = colors.warningAccent
            )
        },
        title = {
            Text(
                text = stringResource(R.string.garage_passenger_prompt_dialog_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(
                text = stringResource(R.string.garage_passenger_prompt_dialog_body),
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirmPassenger,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("garage_dialog_confirm_passenger_button")
            ) {
                Text(stringResource(R.string.garage_passenger_confirm_button))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.garage_passenger_prompt_cancel))
            }
        }
    )
}
