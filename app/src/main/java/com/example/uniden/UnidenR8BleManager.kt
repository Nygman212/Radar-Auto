package com.example.uniden

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.state.PairedBtDevice
import com.example.state.RadarAppState
import com.example.state.ScannedBleDevice
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages Bluetooth Low Energy (BLE) scanning, GATT connection, and live B612 telemetry streaming
 * with a Uniden R8 / R8w radar detector, as well as B611 control commands (Mute & User Mark).
 */
class UnidenR8BleManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onAlertReceived: (UnidenAlert?) -> Unit,
    private val onMuteStateUpdated: (Boolean) -> Unit
) {

    companion object {
        private const val TAG = "UnidenR8BleManager"
        private const val DEFAULT_SCAN_DURATION_MS = 12_000L
        private const val RECONNECT_DELAY_MS = 4_000L

        fun hasBluetoothPermissions(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }

        private fun isLikelyUnidenName(name: String): Boolean {
            return name.contains("R8", ignoreCase = true) ||
                name.contains("Uniden", ignoreCase = true)
        }

        @SuppressLint("MissingPermission")
        fun refreshPairedDevices(context: Context): List<PairedBtDevice> {
            if (!hasBluetoothPermissions(context)) {
                RadarAppState.updatePairedDevices(emptyList())
                return emptyList()
            }
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
                ?: return emptyList()
            val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrElse { emptySet() }
            val mapped = bonded.map { device ->
                val name = device.name ?: "Bluetooth Device"
                PairedBtDevice(
                    name = name,
                    address = device.address,
                    likelyUnidenR8 = isLikelyUnidenName(name)
                )
            }.sortedByDescending { it.likelyUnidenR8 }
            RadarAppState.updatePairedDevices(mapped)
            return mapped
        }
    }

    private var gatt: BluetoothGatt? = null
    private var commandCharacteristic: BluetoothGattCharacteristic? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var targetDevice: BluetoothDevice? = null
    private var reconnectJob: Job? = null
    private var scanTimeoutJob: Job? = null
    private var manualDisconnect = false
    private var isScanning = false
    private var packetCounter = 0L

    private val discoveredDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val scannedEntries = ConcurrentHashMap<String, ScannedBleDevice>()

    private val bluetoothAdapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val bleScanner: BluetoothLeScanner?
        get() = bluetoothAdapter?.bluetoothLeScanner

    fun hasBluetoothPermissions(): Boolean = hasBluetoothPermissions(context)

    fun refreshPairedDevices(): List<PairedBtDevice> = refreshPairedDevices(context)

    @SuppressLint("MissingPermission")
    fun startBleScan(durationMs: Long = DEFAULT_SCAN_DURATION_MS) {
        if (!hasBluetoothPermissions()) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired("Grant Bluetooth Scan & Connect permissions first.")
            )
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Error("Enable Bluetooth to scan for your Uniden R8.")
            )
            return
        }
        val scanner = bleScanner
        if (scanner == null) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Error("BLE scanner unavailable on this device.")
            )
            return
        }
        if (isScanning) return

        scannedEntries.clear()
        RadarAppState.updateScannedBleDevices(emptyList())

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        runCatching {
            scanner.startScan(null, settings, leScanCallback)
            isScanning = true
            RadarAppState.updateScanningBle(true)
            if (RadarAppState.unidenConnectionState.value is UnidenConnectionState.Disconnected ||
                RadarAppState.unidenConnectionState.value is UnidenConnectionState.PairingRequired
            ) {
                RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Scanning)
            }
            RadarAppState.appendLog("R8 BLE", "Started BLE scan for Uniden R8 (${durationMs / 1000}s)")

            scanTimeoutJob?.cancel()
            scanTimeoutJob = scope.launch {
                delay(durationMs)
                stopBleScan()
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to start BLE scan", err)
            isScanning = false
            RadarAppState.updateScanningBle(false)
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Error("BLE scan failed: ${err.localizedMessage ?: "unknown error"}")
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun stopBleScan() {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        if (!isScanning) {
            RadarAppState.updateScanningBle(false)
            return
        }
        if (hasBluetoothPermissions()) {
            runCatching { bleScanner?.stopScan(leScanCallback) }
        }
        isScanning = false
        RadarAppState.updateScanningBle(false)
        if (RadarAppState.unidenConnectionState.value is UnidenConnectionState.Scanning) {
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        }
        RadarAppState.appendLog("R8 BLE", "Stopped BLE scan (${scannedEntries.size} devices found)")
    }

    private val leScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            processScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { processScanResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BLE scan failed with code=$errorCode")
            isScanning = false
            RadarAppState.updateScanningBle(false)
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Error("BLE scan failed (code $errorCode)")
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun processScanResult(result: ScanResult) {
        val device = result.device ?: return
        val address = device.address ?: return
        val recordName = result.scanRecord?.deviceName
        val deviceName = recordName?.takeIf { it.isNotBlank() }
            ?: runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: ""

        val serviceUuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
        val hasUnidenUuid = serviceUuids.any { uuid ->
            UnidenPacketParser.matchesShortUuid(uuid, "b610") ||
                UnidenPacketParser.matchesShortUuid(uuid, UnidenPacketParser.COMMAND_CHAR_SHORT_UUID) ||
                UnidenPacketParser.matchesShortUuid(uuid, UnidenPacketParser.NOTIFY_CHAR_SHORT_UUID)
        }
        val likelyR8 = isLikelyUnidenName(deviceName) || hasUnidenUuid

        // Filter out anonymous background beacons unless they advertise Uniden UUIDs
        if (deviceName.isBlank() && !likelyR8) return

        val displayName = deviceName.ifBlank { "Uniden R8 BLE" }
        val isBonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)

        discoveredDevices[address] = device
        scannedEntries[address] = ScannedBleDevice(
            name = displayName,
            address = address,
            rssi = result.rssi,
            likelyUnidenR8 = likelyR8,
            isBonded = isBonded
        )

        val sorted = scannedEntries.values.sortedWith(
            compareByDescending<ScannedBleDevice> { it.likelyUnidenR8 }
                .thenByDescending { it.isBonded }
                .thenByDescending { it.rssi }
        )
        RadarAppState.updateScannedBleDevices(sorted)
    }

    @SuppressLint("MissingPermission")
    fun autoConnectPreferredOrR8(preferredAddress: String) {
        if (!hasBluetoothPermissions()) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired("Grant Bluetooth permissions to connect to Uniden R8.")
            )
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Error("Bluetooth is disabled on this device.")
            )
            return
        }
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrElse { emptySet() }
        val match = bonded.firstOrNull {
            preferredAddress.isNotBlank() && it.address.equals(preferredAddress, ignoreCase = true)
        } ?: bonded.firstOrNull {
            isLikelyUnidenName(it.name.orEmpty())
        } ?: discoveredDevices.values.firstOrNull {
            val addr = it.address
            (preferredAddress.isNotBlank() && addr.equals(preferredAddress, ignoreCase = true)) ||
                scannedEntries[addr]?.likelyUnidenR8 == true
        }

        if (match == null) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired(
                    "Pair your Uniden R8/R8w in Android Bluetooth or tap Scan BLE in Devices."
                )
            )
            return
        }
        connectDevice(match)
    }

    @SuppressLint("MissingPermission")
    fun connectByAddress(address: String) {
        if (!hasBluetoothPermissions()) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired("Grant Bluetooth permissions to connect.")
            )
            return
        }
        val adapter = bluetoothAdapter ?: return
        val device = discoveredDevices[address]
            ?: runCatching { adapter.bondedDevices.firstOrNull { it.address.equals(address, ignoreCase = true) } }.getOrNull()
            ?: runCatching { adapter.getRemoteDevice(address) }.getOrNull()

        if (device != null) {
            connectDevice(device)
        } else {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired("Unable to resolve BLE device $address.")
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun connectPairedR8(device: BluetoothDevice) {
        connectDevice(device)
    }

    @SuppressLint("MissingPermission")
    fun connectDevice(device: BluetoothDevice) {
        if (!hasBluetoothPermissions()) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired("Bluetooth permissions required.")
            )
            return
        }

        stopBleScan()
        manualDisconnect = false
        reconnectJob?.cancel()
        closeGattOnly()
        packetCounter = 0L

        targetDevice = device
        val deviceName = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: scannedEntries[device.address]?.name
            ?: "Uniden R8"
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Connecting(deviceName))
        RadarAppState.appendLog("R8 BLE", "Connecting to $deviceName (${device.address})")

        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        manualDisconnect = true
        stopBleScan()
        reconnectJob?.cancel()
        targetDevice = null
        closeGattOnly()
        onAlertReceived(null)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.appendLog("R8 BLE", "Disconnected from Uniden R8")
    }

    @SuppressLint("MissingPermission")
    fun sendMuteCommand(): Boolean {
        val frame = UnidenPacketParser.buildMuteCommand()
        return writeCommandFrame(frame, "MUTE")
    }

    @SuppressLint("MissingPermission")
    fun sendUserMarkCommand(): Boolean {
        val frame = UnidenPacketParser.buildUserMarkCommand()
        return writeCommandFrame(frame, "USER_MARK")
    }

    @SuppressLint("MissingPermission")
    private fun writeCommandFrame(frame: ByteArray, label: String): Boolean {
        val currentGatt = gatt ?: return false
        val ch = commandCharacteristic ?: return false
        if (!hasBluetoothPermissions()) return false

        val sent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val status = currentGatt.writeCharacteristic(
                ch,
                frame,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            )
            status == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.value = frame
            @Suppress("DEPRECATION")
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            currentGatt.writeCharacteristic(ch)
        }
        RadarAppState.appendLog("R8 CMD", "Sent B611 $label frame (ok=$sent)")
        return sent
    }

    @SuppressLint("MissingPermission")
    private fun closeGattOnly() {
        runCatching {
            gatt?.disconnect()
            gatt?.close()
        }
        gatt = null
        commandCharacteristic = null
        notifyCharacteristic = null
    }

    private fun scheduleReconnect() {
        val device = targetDevice ?: return
        if (manualDisconnect) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MS)
            if (!manualDisconnect) {
                connectDevice(device)
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val name = g.device?.name ?: "Uniden R8"
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                RadarAppState.appendLog("R8 BLE", "GATT connected to $name, discovering services")
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                commandCharacteristic = null
                notifyCharacteristic = null
                onAlertReceived(null)
                if (manualDisconnect) {
                    RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
                } else {
                    val hint = if (status == 133 || status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION) {
                        "Pairing/GATT status $status. Pair R8 in Bluetooth settings or ensure no other app holds BLE."
                    } else {
                        "Connection dropped (status $status). Reconnecting..."
                    }
                    RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Error(hint))
                    scheduleReconnect()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Error("Service discovery failed (status $status)")
                )
                return
            }

            var foundCmd: BluetoothGattCharacteristic? = null
            var foundNotify: BluetoothGattCharacteristic? = null

            for (service in g.services) {
                for (ch in service.characteristics) {
                    when {
                        ch.uuid == UnidenPacketParser.COMMAND_CHAR_UUID ||
                            UnidenPacketParser.matchesShortUuid(ch.uuid, UnidenPacketParser.COMMAND_CHAR_SHORT_UUID) -> {
                            foundCmd = ch
                        }
                        ch.uuid == UnidenPacketParser.NOTIFY_CHAR_UUID ||
                            UnidenPacketParser.matchesShortUuid(ch.uuid, UnidenPacketParser.NOTIFY_CHAR_SHORT_UUID) -> {
                            foundNotify = ch
                        }
                    }
                }
            }

            commandCharacteristic = foundCmd
            notifyCharacteristic = foundNotify

            if (foundNotify == null) {
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Error(
                        "Uniden B612 telemetry characteristic not found. Ensure no other app owns R8 BLE."
                    )
                )
                return
            }

            enableNotify(g, foundNotify)
            runCatching { g.readRemoteRssi() }
            val deviceName = g.device?.name ?: "Uniden R8"
            val addr = g.device?.address ?: ""
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected(
                    deviceName = deviceName,
                    deviceAddress = addr,
                    isMuted = RadarAppState.r8Muted.value
                )
            )
            RadarAppState.appendLog("R8 BLE", "Subscribed to B612 telemetry on $deviceName")
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                RadarAppState.appendLog("R8 BLE", "B612 notifications enabled; streaming live telemetry")
            } else {
                RadarAppState.appendLog("R8 BLE", "CCCD notify write status=$status", isWarning = true)
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                RadarAppState.updateTelemetryRssi(rssi)
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotificationBytes(g, characteristic, value)
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                val value = characteristic.value ?: return
                handleNotificationBytes(g, characteristic, value)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleNotificationBytes(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ) {
        if (characteristic.uuid != notifyCharacteristic?.uuid &&
            !UnidenPacketParser.matchesShortUuid(characteristic.uuid, UnidenPacketParser.NOTIFY_CHAR_SHORT_UUID)
        ) {
            return
        }
        packetCounter++
        if (packetCounter % 15L == 0L) {
            runCatching { g.readRemoteRssi() }
        }
        when (val parsed = UnidenPacketParser.parseAlertPacket(value)) {
            is UnidenPacketParser.ParsedR8Packet.Alert -> {
                RadarAppState.recordTelemetryPacket(isAlert = true)
                onMuteStateUpdated(parsed.alert.isMuted)
                onAlertReceived(parsed.alert)
            }
            is UnidenPacketParser.ParsedR8Packet.Heartbeat -> {
                RadarAppState.recordTelemetryPacket(isAlert = false)
                onMuteStateUpdated(parsed.isMuted)
                onAlertReceived(null)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableNotify(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        g.setCharacteristicNotification(ch, true)
        val desc = ch.getDescriptor(UnidenPacketParser.CCCD_UUID) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(desc)
        }
    }
}
