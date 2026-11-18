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
 * Manages Bluetooth Low Energy (BLE) scanning, GATT connection, and live telemetry streaming
 * with a Uniden R8 / R8w / R4 radar detector across Uniden B6xx, Nordic UART (NUS), and custom
 * vendor GATT profiles, supporting both WRITE_TYPE_DEFAULT and WRITE_TYPE_NO_RESPONSE commands.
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
                name.contains("R4", ignoreCase = true) ||
                name.contains("Uniden", ignoreCase = true)
        }

        @SuppressLint("MissingPermission")
        fun refreshPairedDevices(context: Context): List<PairedBtDevice> {
            if (!hasBluetoothPermissions(context)) {
                RadarAppState.updatePairedDevices(emptyList())
                return emptyList()
            }
            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = btManager?.adapter ?: return emptyList()
            val connectedGatt = runCatching {
                btManager.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
            }.getOrElse { emptyList() }
            val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrElse { emptySet() }
            val combined = (connectedGatt + bonded).distinctBy { it.address }
            val mapped = combined.map { device ->
                val name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Bluetooth Device"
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
    private var activeProfileLabel: String = "Uniden B6xx"
    private var targetDevice: BluetoothDevice? = null
    private var reconnectJob: Job? = null
    private var scanTimeoutJob: Job? = null
    private var manualDisconnect = false
    private var isScanning = false
    private var packetCounter = 0L

    private val discoveredDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val scannedEntries = ConcurrentHashMap<String, ScannedBleDevice>()
    private val pendingCccdQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private var descriptorWriteInFlight = false

    private val bluetoothManager: BluetoothManager?
        get() = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val bleScanner: BluetoothLeScanner?
        get() = bluetoothAdapter?.bluetoothLeScanner

    fun hasBluetoothPermissions(): Boolean = hasBluetoothPermissions(context)

    fun refreshPairedDevices(): List<PairedBtDevice> = refreshPairedDevices(context)

    fun isCommandChannelReady(): Boolean = gatt != null && commandCharacteristic != null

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
            UnidenPacketParser.isKnownUnidenServiceUuid(uuid)
        }
        val likelyR8 = isLikelyUnidenName(deviceName) || hasUnidenUuid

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

        // If user has no linked R8 yet and this scan discovered an explicit Uniden R8, auto-attach if idle/scanning
        val currentConn = RadarAppState.unidenConnectionState.value
        val preferred = RadarAppState.settings.value.preferredR8Address
        val matchesPreferred = preferred.isNotBlank() && address.equals(preferred, ignoreCase = true)
        if (!manualDisconnect &&
            (currentConn is UnidenConnectionState.Scanning || currentConn is UnidenConnectionState.PairingRequired) &&
            (matchesPreferred || likelyR8)
        ) {
            RadarAppState.appendLog("R8 BLE", "Auto-attaching discovered detector: $displayName ($address)")
            connectDevice(device)
        }
    }

    @SuppressLint("MissingPermission")
    fun autoConnectPreferredOrR8(preferredAddress: String, scanIfUnpaired: Boolean = true) {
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

        // 1. Check OS-level GATT-connected BLE peripherals first (many BLE devices don't classic bond)
        val connectedGattDevices = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrElse { emptyList() }
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrElse { emptySet() }
        val pool = (connectedGattDevices + bonded).distinctBy { it.address }

        val match = pool.firstOrNull {
            preferredAddress.isNotBlank() && it.address.equals(preferredAddress, ignoreCase = true)
        } ?: pool.firstOrNull {
            isLikelyUnidenName(runCatching { it.name }.getOrNull().orEmpty())
        } ?: discoveredDevices.values.firstOrNull {
            val addr = it.address
            (preferredAddress.isNotBlank() && addr.equals(preferredAddress, ignoreCase = true)) ||
                scannedEntries[addr]?.likelyUnidenR8 == true
        }

        if (match != null) {
            connectDevice(match)
            return
        }

        if (scanIfUnpaired) {
            RadarAppState.appendLog("R8 BLE", "No bonded R8 found — starting BLE discovery scan")
            startBleScan()
        } else {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired(
                    "Pair your Uniden R8/R8w in Android Bluetooth or tap Scan BLE in Devices."
                )
            )
        }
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
        val gattConnected = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrElse { emptyList() }
        val device = discoveredDevices[address]
            ?: gattConnected.firstOrNull { it.address.equals(address, ignoreCase = true) }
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
        RadarAppState.appendLog("R8 BLE", "Connecting GATT to $deviceName (${device.address})")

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
        if (!hasBluetoothPermissions()) {
            RadarAppState.appendLog("R8 CMD", "$label blocked: Bluetooth permission not granted", isWarning = true)
            return false
        }
        val currentGatt = gatt
        if (currentGatt == null) {
            RadarAppState.appendLog(
                "R8 CMD",
                "$label failed: BLE GATT session not open (tap Connect in Devices)",
                isWarning = true
            )
            autoConnectPreferredOrR8(RadarAppState.settings.value.preferredR8Address, scanIfUnpaired = true)
            return false
        }
        val ch = commandCharacteristic
        if (ch == null) {
            RadarAppState.appendLog(
                "R8 CMD",
                "$label failed: writable GATT command characteristic missing ($activeProfileLabel)",
                isWarning = true
            )
            return false
        }

        val primaryWriteType = UnidenPacketParser.preferredWriteType(ch.properties)
        val sent = performCharacteristicWrite(currentGatt, ch, frame, primaryWriteType)
        if (sent) {
            RadarAppState.appendLog(
                "R8 CMD",
                "Sent $label ($activeProfileLabel writeType=$primaryWriteType)"
            )
            return true
        }

        // Retry with alternate write type if initial type was rejected by peripheral/stack
        val fallbackType = if (primaryWriteType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val retried = performCharacteristicWrite(currentGatt, ch, frame, fallbackType)
        RadarAppState.appendLog(
            "R8 CMD",
            if (retried) "Sent $label via fallback writeType=$fallbackType"
            else "$label GATT write failed on ${ch.uuid}",
            isWarning = !retried
        )
        return retried
    }

    @SuppressLint("MissingPermission")
    private fun performCharacteristicWrite(
        currentGatt: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        frame: ByteArray,
        writeType: Int
    ): Boolean {
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val status = currentGatt.writeCharacteristic(ch, frame, writeType)
            if (status != android.bluetooth.BluetoothStatusCodes.SUCCESS) {
                Log.w(TAG, "writeCharacteristic status=$status writeType=$writeType uuid=${ch.uuid}")
            }
            status == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.value = frame
            @Suppress("DEPRECATION")
            ch.writeType = writeType
            @Suppress("DEPRECATION")
            currentGatt.writeCharacteristic(ch)
        }
        val writeTypeLabel = if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
            "DEFAULT"
        } else {
            "NO_RSP"
        }
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.TX_WRITE,
            characteristicUuid = ch.uuid,
            bytes = frame,
            parseSummary = "CMD writeType=$writeTypeLabel ${if (ok) "queued" else "FAILED"}",
            isParserMatch = ok
        )
        return ok
    }

    @SuppressLint("MissingPermission")
    private fun closeGattOnly() {
        synchronized(pendingCccdQueue) {
            pendingCccdQueue.clear()
            descriptorWriteInFlight = false
        }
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
            val name = runCatching { g.device?.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Uniden R8"
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                BlePacketLogger.logEvent(
                    summary = "GATT connected to $name — discovering services",
                    characteristicLabel = "CONN"
                )
                RadarAppState.appendLog("R8 BLE", "GATT connected to $name, discovering services")
                runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                synchronized(pendingCccdQueue) {
                    pendingCccdQueue.clear()
                    descriptorWriteInFlight = false
                }
                commandCharacteristic = null
                notifyCharacteristic = null
                onAlertReceived(null)
                BlePacketLogger.logEvent(
                    summary = "GATT disconnected (status=$status, manual=$manualDisconnect)",
                    characteristicLabel = "DISC"
                )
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
                BlePacketLogger.logEvent(
                    summary = "Service discovery failed (status=$status)",
                    characteristicLabel = "SVC"
                )
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Error("Service discovery failed (status $status)")
                )
                return
            }

            val descriptors = g.services.flatMap { service ->
                service.characteristics.map { ch ->
                    UnidenPacketParser.GattCharacteristicDescriptor(
                        serviceUuid = service.uuid,
                        characteristicUuid = ch.uuid,
                        properties = ch.properties
                    )
                }
            }

            val resolved = UnidenPacketParser.selectGattPair(descriptors)
            val charLookup = g.services.flatMap { it.characteristics }.associateBy { it.uuid }
            val foundCmd = resolved.command?.characteristicUuid?.let { charLookup[it] }
            val foundNotify = resolved.notify?.characteristicUuid?.let { charLookup[it] }

            commandCharacteristic = foundCmd
            notifyCharacteristic = foundNotify
            activeProfileLabel = resolved.profileLabel

            val discoveredSummary = g.services
                .filterNot { UnidenPacketParser.isStandardSystemService(it.uuid) }
                .joinToString("; ") { svc ->
                    val svcShort = svc.uuid.toString().substring(0, 8)
                    val chList = svc.characteristics.joinToString(",") { c ->
                        "${c.uuid.toString().substring(0, 8)}(0x${c.properties.toString(16)})"
                    }
                    "$svcShort[$chList]"
                }
            BlePacketLogger.logEvent(
                summary = "${resolved.profileLabel} | cmd=${BlePacketLogger.shortUuid(foundCmd?.uuid)} notify=${BlePacketLogger.shortUuid(foundNotify?.uuid)}",
                detailHex = discoveredSummary.ifBlank { "No non-system GATT services found" },
                characteristicLabel = "SVC"
            )
            if (discoveredSummary.isNotBlank()) {
                RadarAppState.appendLog("R8 GATT", "${resolved.profileLabel}: $discoveredSummary")
            }

            if (foundNotify == null && foundCmd == null) {
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Error(
                        "No Uniden R8 telemetry/command GATT characteristics found. Ensure Highway Radar / R/Tach isn't holding the BLE slot."
                    )
                )
                return
            }

            // Enqueue primary notify characteristic + any extra vendor notify/indicate characteristics
            // sequentially so missed characteristics still surface in the Hex console.
            val extraVendorNotifies = g.services
                .filterNot { UnidenPacketParser.isStandardSystemService(it.uuid) }
                .flatMap { it.characteristics }
                .filter { ch ->
                    ch.uuid != foundNotify?.uuid &&
                        UnidenPacketParser.isNotifiableProperty(ch.properties)
                }
            val toSubscribe = buildList {
                if (foundNotify != null) add(foundNotify)
                addAll(extraVendorNotifies)
            }
            if (toSubscribe.isNotEmpty()) {
                enqueueCccdSubscriptions(g, toSubscribe)
            }

            if (foundCmd == null) {
                RadarAppState.appendLog(
                    "R8 GATT",
                    "Notify channel open without writable command handle — remote commands unavailable",
                    isWarning = true
                )
            }

            runCatching { g.readRemoteRssi() }
            val deviceName = runCatching { g.device?.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Uniden R8"
            val addr = g.device?.address ?: ""
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected(
                    deviceName = deviceName,
                    deviceAddress = addr,
                    isMuted = RadarAppState.r8Muted.value
                )
            )
            RadarAppState.appendLog(
                "R8 BLE",
                "Linked $deviceName via ${resolved.profileLabel} (cmd=${foundCmd != null}, notify=${foundNotify != null})"
            )
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            val charLabel = BlePacketLogger.shortUuid(descriptor.characteristic.uuid)
            BlePacketLogger.logEvent(
                summary = if (status == BluetoothGatt.GATT_SUCCESS) {
                    "CCCD enabled on $charLabel"
                } else {
                    "CCCD write error status=$status on $charLabel"
                },
                characteristicLabel = charLabel
            )
            if (status == BluetoothGatt.GATT_SUCCESS) {
                RadarAppState.appendLog("R8 BLE", "$activeProfileLabel ($charLabel) notifications enabled")
            } else {
                RadarAppState.appendLog("R8 BLE", "CCCD notify write status=$status on $charLabel", isWarning = true)
            }
            synchronized(pendingCccdQueue) {
                descriptorWriteInFlight = false
            }
            drainNextCccdSubscription(g)
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val short = BlePacketLogger.shortUuid(characteristic.uuid)
            BlePacketLogger.logEvent(
                summary = if (status == BluetoothGatt.GATT_SUCCESS) {
                    "TX write ACK OK"
                } else {
                    "TX write REJECTED (status=$status)"
                },
                characteristicLabel = short
            )
            if (status != BluetoothGatt.GATT_SUCCESS) {
                RadarAppState.appendLog(
                    "R8 CMD",
                    "Peripheral rejected GATT write (status=$status, uuid=$short)",
                    isWarning = true
                )
            }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_READ,
                characteristicUuid = characteristic.uuid,
                bytes = value,
                parseSummary = "Characteristic read status=$status",
                isParserMatch = status == BluetoothGatt.GATT_SUCCESS
            )
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                val value = characteristic.value ?: ByteArray(0)
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_READ,
                    characteristicUuid = characteristic.uuid,
                    bytes = value,
                    parseSummary = "Characteristic read status=$status",
                    isParserMatch = status == BluetoothGatt.GATT_SUCCESS
                )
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
        val matchesActive = notifyCharacteristic?.uuid == characteristic.uuid
        val matchesKnown = UnidenPacketParser.matchesShortUuid(characteristic.uuid, UnidenPacketParser.NOTIFY_CHAR_SHORT_UUID) ||
            characteristic.uuid == UnidenPacketParser.NUS_TX_NOTIFY_UUID

        // Log EVERY incoming notification packet BEFORE filtering so unmapped UUIDs or unparsed
        // byte frames are immediately visible in the raw Hex diagnostic view.
        if (!matchesActive && !matchesKnown) {
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = characteristic.uuid,
                bytes = value,
                parseSummary = "Unmapped UUID (missed by active filter)",
                isParserMatch = false
            )
            return
        }

        packetCounter++
        if (packetCounter % 15L == 0L) {
            runCatching { g.readRemoteRssi() }
        }

        when (val parsed = UnidenPacketParser.parseAlertPacket(value)) {
            is UnidenPacketParser.ParsedR8Packet.Alert -> {
                val unknownBand = parsed.alert.band == com.example.state.RadarBand.UNKNOWN
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristic.uuid,
                    bytes = value,
                    parseSummary = if (unknownBand) {
                        "Unknown band byte | S${parsed.alert.signalBars} (${value.size}B)"
                    } else {
                        "Parsed Alert: ${parsed.alert.band.displayName} ${parsed.alert.formattedFrequency()} S${parsed.alert.signalBars}"
                    },
                    isParserMatch = !unknownBand
                )
                RadarAppState.recordTelemetryPacket(isAlert = true)
                onMuteStateUpdated(parsed.alert.isMuted)
                onAlertReceived(parsed.alert)
            }
            is UnidenPacketParser.ParsedR8Packet.Heartbeat -> {
                val hasAa55 = value.size >= 2 &&
                    value[0] == 0xAA.toByte() &&
                    value[1] == 0x55.toByte()
                val recognized = value.isNotEmpty() && (hasAa55 || value.size <= 5)
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristic.uuid,
                    bytes = value,
                    parseSummary = when {
                        value.isEmpty() -> "Empty frame (0B)"
                        hasAa55 -> "Heartbeat 0xAA55 (muted=${parsed.isMuted})"
                        recognized -> "Status Heartbeat (muted=${parsed.isMuted})"
                        else -> "Unrecognized frame format (${value.size}B — missed by 0xAA55 parser)"
                    },
                    isParserMatch = recognized
                )
                RadarAppState.recordTelemetryPacket(isAlert = false)
                onMuteStateUpdated(parsed.isMuted)
                onAlertReceived(null)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun enqueueCccdSubscriptions(
        g: BluetoothGatt,
        characteristics: List<BluetoothGattCharacteristic>
    ) {
        synchronized(pendingCccdQueue) {
            pendingCccdQueue.clear()
            characteristics.forEach { pendingCccdQueue.addLast(it) }
            descriptorWriteInFlight = false
        }
        drainNextCccdSubscription(g)
    }

    @SuppressLint("MissingPermission")
    private fun drainNextCccdSubscription(g: BluetoothGatt) {
        while (true) {
            val next = synchronized(pendingCccdQueue) {
                if (descriptorWriteInFlight) return
                val ch = pendingCccdQueue.removeFirstOrNull() ?: return
                descriptorWriteInFlight = true
                ch
            }
            val initiated = enableNotify(g, next)
            if (initiated) {
                return
            }
            synchronized(pendingCccdQueue) {
                descriptorWriteInFlight = false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableNotify(g: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean {
        g.setCharacteristicNotification(ch, true)
        val desc = ch.getDescriptor(UnidenPacketParser.CCCD_UUID) ?: return false
        val enableValue = if (
            (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0 &&
            (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
        ) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(desc, enableValue) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            desc.value = enableValue
            @Suppress("DEPRECATION")
            g.writeDescriptor(desc)
        }
    }
}
