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
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.state.AdapterType
import com.example.state.Bogey
import com.example.state.DetectorAdapterState
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.RadarAppState
import com.example.state.UnidenConnectionState
import com.example.state.V1AnalyzerModeOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Hardware adapter for Valentine One Gen2 (native BLE) and V1connection LE using Valentine
 * Research's Extended Serial Protocol (ESP).
 *
 * Responsibilities:
 * 1. Connects to the Valentine ESP BLE GATT service (`92A0AFF4-9E05-11E2-AA59-F23C91AEC05E`)
 *    supporting both short and long Client-to-V1 write (`92A0B6D4` / `92A0B8D2`) and V1-to-Client
 *    notify (`92A0B2CE` / `92A0B4E0`) characteristics.
 * 2. Gates all outbound ESP frames behind a post-MTU / post-CCCD serialized FIFO TX queue,
 *    automatically enqueuing `reqVersion` (`0x01`) and `reqStartAlertData` (`0x41`) upon
 *    handshake completion.
 * 3. Decodes live multi-bogey radar tables (`infAlertData` `0x43`) and display state
 *    (`infDisplayData` `0x31`) via [V1EspPacketCodec], merging active native Laser alerts as
 *    priority alongside radar bogeys, preserving K-Verifier `isJunked` retractions, and
 *    applying live hardware mute state to emitted bogeys.
 * 4. Logs raw RX/TX frames and GATT/watchdog transitions to disk-backed [BlePacketLogger]
 *    (`filesDir/ble_logs/radarhud_ble_rolling.log`) and resets the 5,000ms stale watchdog on
 *    every valid ESP notification (`infDisplayData` or `infAlertData`).
 * 5. Supports full offline headless verification via [feedRawPacketForTest] routed directly
 *    through the real [V1EspPacketCodec] and bogey/state emitters without Android BLE GATT.
 */
class V1Gen2Adapter(
    private val context: Context? = null,
    scope: CoroutineScope? = null,
    private val targetDeviceAddressProvider: (() -> String?)? = null,
    private val bleTxTransport: ((frame: ByteArray, label: String, characteristicUuid: UUID) -> Boolean)? = null,
    private val onConnectRequested: (() -> Unit)? = null,
    private val onDisconnectRequested: (() -> Unit)? = null,
    private val onMuteStateUpdated: (Boolean) -> Unit = {},
    private val onAnalyzerModeUpdated: (V1AnalyzerModeOption) -> Unit = {},
    private val onVersionReceived: (String) -> Unit = {},
    private val onConnectionStateChanged: (UnidenConnectionState) -> Unit = {},
    private val onPairedEndpointDiscovered: ((macAddress: String, serviceUuid: String, deviceName: String) -> Unit)? = null,
    private val onWatchdogStale: ((msSinceLastRawNotify: Long, msSinceLastParsedFrame: Long) -> Unit)? = null,
    watchdogTimeoutMs: Long = HEARTBEAT_WATCHDOG_TIMEOUT_MS,
    reconnectBackoffMs: Long = RECONNECT_BACKOFF_DELAY_MS
) : RadarDetectorAdapter(
    scope = scope,
    watchdogTimeoutMs = watchdogTimeoutMs,
    reconnectBackoffMs = reconnectBackoffMs
) {

    companion object {
        val ESP_SERVICE_UUID: UUID = UUID.fromString("92A0AFF4-9E05-11E2-AA59-F23C91AEC05E")

        // V1-to-Client Notify Characteristics (native V1 Gen2 & V1connection LE)
        val V1_TO_CLIENT_SHORT_NOTIFY_UUID: UUID = UUID.fromString("92A0B2CE-9E05-11E2-AA59-F23C91AEC05E")
        val V1_TO_CLIENT_LONG_NOTIFY_UUID: UUID = UUID.fromString("92A0B4E0-9E05-11E2-AA59-F23C91AEC05E")

        // Client-to-V1 Write Characteristics (native V1 Gen2 & V1connection LE)
        val CLIENT_TO_V1_SHORT_WRITE_UUID: UUID = UUID.fromString("92A0B6D4-9E05-11E2-AA59-F23C91AEC05E")
        val CLIENT_TO_V1_LONG_WRITE_UUID: UUID = UUID.fromString("92A0B8D2-9E05-11E2-AA59-F23C91AEC05E")

        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val CCCD_ENABLE_NOTIFICATION_VALUE: ByteArray = byteArrayOf(0x01, 0x00)

        private val V1G2_ADVERT_NAME_REGEX = Regex("""^V1G2[A-Z0-9_\-\s]*$""", RegexOption.IGNORE_CASE)

        val V1_GEN2_CAPABILITIES: DetectorCapabilities = DetectorCapabilities(
            modelName = "Valentine One V1 Gen2",
            shortName = "V1",
            supportsFrequency = true,
            supportsArrows = true,
            supportsRemoteMute = true,
            supportsDetectorGps = false,
            supportsUserMark = false,
            adapterType = AdapterType.V1_GEN2
        )

        val V1_GEN1_CAPABILITIES: DetectorCapabilities = V1_GEN2_CAPABILITIES.copy(
            modelName = "Valentine One V1 Gen1",
            shortName = "V1"
        )

        /**
         * Detects Valentine One Gen1 (`V3`) vs. Gen2 (`V4`) display model name from a parsed
         * `respVersion` (`0x02`) firmware string, or returns `null` if unrecognized.
         */
        fun detectV1GenerationModelName(version: String?): String? {
            val clean = version?.trim()?.uppercase(Locale.US).orEmpty()
            return when {
                clean.startsWith("V3") || clean.startsWith("3.") -> V1_GEN1_CAPABILITIES.modelName
                clean.startsWith("V4") || clean.startsWith("4.") -> V1_GEN2_CAPABILITIES.modelName
                else -> null
            }
        }

        /**
         * Resolves [DetectorCapabilities] for a parsed `respVersion` (`0x02`) firmware string
         * (`V3` -> `"Valentine One V1 Gen1"`, `V4` -> `"Valentine One V1 Gen2"`), keeping
         * `shortName = "V1"` and preserving `0x31` display-data laser detection for Gen1.
         */
        fun resolveCapabilitiesForVersion(version: String?): DetectorCapabilities {
            return when (detectV1GenerationModelName(version)) {
                V1_GEN1_CAPABILITIES.modelName -> V1_GEN1_CAPABILITIES
                else -> V1_GEN2_CAPABILITIES
            }
        }

        /**
         * Reusable advertisement matcher for `DetectorBleUuidRegistry` registration.
         * Matches connectable V1 Gen2 adverts (`V1G2xxxx` / ESP service
         * `92a0aff4-9e05-11e2-aa59-f23c91aec05e`) without requiring OS Bluetooth bonding first.
         */
        val V1_SCAN_MATCHER: BleDetectorServiceMatcher = BleDetectorServiceMatcher { deviceName, serviceUuids ->
            val clean = deviceName?.trim().orEmpty()
            val nameMatch = V1G2_ADVERT_NAME_REGEX.matches(clean) ||
                clean.contains("V1G2", ignoreCase = true) ||
                clean.contains("V1connection", ignoreCase = true) ||
                clean.contains("V1C", ignoreCase = true) ||
                clean.contains("Valentine", ignoreCase = true) ||
                clean.startsWith("V1 ", ignoreCase = true) ||
                clean.equals("V1", ignoreCase = true) ||
                clean.contains("V1 Gen2", ignoreCase = true) ||
                clean.contains("V1Gen2", ignoreCase = true)
            val uuidMatch = serviceUuids.any { it == ESP_SERVICE_UUID }
            nameMatch || uuidMatch
        }

        /**
         * Returns true when a connectable BLE advertisement matches a V1 Gen2 peripheral
         * (`V1G2xxxx` or ESP service UUID `92a0aff4-9e05-11e2-aa59-f23c91aec05e`) without
         * requiring OS bonding.
         */
        fun matchesConnectableAdvertisement(
            deviceName: String?,
            serviceUuids: List<UUID>,
            isConnectable: Boolean = true
        ): Boolean {
            if (!isConnectable) return false
            return V1_SCAN_MATCHER.matchesScanRecord(deviceName, serviceUuids)
        }

        /**
         * Evaluates an Android BLE [ScanResult] for connectable V1 Gen2 discovery without
         * checking or requiring `BluetoothDevice.BOND_BONDED`.
         */
        @SuppressLint("MissingPermission")
        fun matchesConnectableScanResult(result: ScanResult): Boolean {
            val connectable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                result.isConnectable
            } else {
                true
            }
            if (!connectable) return false
            val recordName = result.scanRecord?.deviceName?.trim()?.takeIf { it.isNotBlank() }
            val resolvedName = recordName ?: runCatching { result.device?.name }.getOrNull()
            val serviceUuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
            return matchesConnectableAdvertisement(
                deviceName = resolvedName,
                serviceUuids = serviceUuids,
                isConnectable = true
            )
        }

        private const val PREFERRED_ATT_MTU: Int = 247
        private const val SHORT_CHARACTERISTIC_MAX_BYTES: Int = 20
        private const val MAX_TX_QUEUE_SIZE: Int = 32
        private const val MTU_SAFETY_TIMEOUT_MS: Long = 1_500L
        private const val CCCD_SAFETY_TIMEOUT_MS: Long = 1_500L
        private const val TX_WRITE_SAFETY_TIMEOUT_MS: Long = 400L
        private const val ALERT_DATA_START_RETRY_INTERVAL_MS: Long = 1_500L
        private const val ALERT_DATA_START_MAX_RETRY_ATTEMPTS: Int = 8
        private const val LIVE_DISPLAY_BAR_RECENCY_MS: Long = 2_000L
        internal const val MUTE_TX_SETTLE_WINDOW_MS: Long = 750L
    }

    private data class QueuedEspTx(
        val frame: ByteArray,
        val label: String,
        val retryCount: Int = 0
    )

    override val adapterType: AdapterType = AdapterType.V1_GEN2

    @Volatile
    private var currentCapabilities: DetectorCapabilities = V1_GEN2_CAPABILITIES

    override val capabilities: DetectorCapabilities
        get() = currentCapabilities

    private val streamReassembler = V1EspStreamReassembler()
    private val alertTableAssembler = V1AlertTableAssembler()
    private val txLock = Any()
    private val bogeyMergeLock = Any()

    private val txQueue = ArrayDeque<QueuedEspTx>()
    private val pendingCccdChars = ArrayDeque<BluetoothGattCharacteristic>()

    @Volatile
    private var bluetoothGatt: BluetoothGatt? = null

    @Volatile
    private var shortWriteChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var longWriteChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var shortNotifyChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var longNotifyChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var negotiatedMtu: Int = 23

    @Volatile
    private var handshakeComplete: Boolean = false

    @Volatile
    private var txInFlight: Boolean = false
    private var txSequenceId: Long = 0L
    private var activeTxSequenceId: Long = 0L
    private var activeTxCharUuid: UUID? = null

    private var cccdWriteInFlight: Boolean = false
    private var cccdSequenceId: Long = 0L
    private var activeCccdCharUuid: UUID? = null

    @Volatile
    private var servicesDiscoveryRequested: Boolean = false

    @Volatile
    private var activeDeviceAddress: String? = null

    @Volatile
    private var activeDeviceName: String? = null

    private var mtuSafetyJob: Job? = null
    private var cccdSafetyJob: Job? = null
    private var txSafetyJob: Job? = null
    private var alertDataStartRetryJob: Job? = null
    private var reconnectJob: Job? = null

    @Volatile
    private var manualDisconnect: Boolean = false

    @Volatile
    private var receivedFirstAlertDataFrame: Boolean = false

    @Volatile
    private var busyAlertDataRetryCount: Int = 0

    @Volatile
    private var lastDisplayDataAtMs: Long = 0L

    @Volatile
    private var currentPacketNowMs: Long = 0L

    @Volatile
    var isMuted: Boolean = false
        private set

    @Volatile
    var activeAnalyzerMode: V1AnalyzerModeOption = V1AnalyzerModeOption.ALL_BOGEYS
        private set

    @Volatile
    var firmwareVersion: String? = null
        private set

    @Volatile
    var lastDisplayData: V1DisplayData? = null
        private set

    private var activeLaserBogey: Bogey? = null
    private var activeRadarRows: List<V1AlertRow> = emptyList()
    private var pendingMuteTarget: Boolean? = null
    private var pendingMuteSettleUntilMs: Long = 0L

    private val _commandHistory = CopyOnWriteArrayList<DetectorCommand>()
    val commandHistory: List<DetectorCommand> get() = _commandHistory

    private val _transmittedFramesHistory = CopyOnWriteArrayList<ByteArray>()
    val transmittedFramesHistory: List<ByteArray> get() = _transmittedFramesHistory

    val isHandshakeComplete: Boolean get() = handshakeComplete
    val pendingTxQueueSize: Int get() = synchronized(txLock) { txQueue.size }
    fun isGattConnected(): Boolean = bluetoothGatt != null && state == DetectorAdapterState.CONNECTED
    fun getActiveDeviceAddress(): String? = activeDeviceAddress
    internal fun isManualDisconnectForTest(): Boolean = manualDisconnect
    internal fun isReconnectScheduledForTest(): Boolean = reconnectJob?.isActive == true
    internal fun hasReceivedFirstAlertDataForTest(): Boolean = receivedFirstAlertDataFrame
    internal fun isAlertDataStartRetryActiveForTest(): Boolean = alertDataStartRetryJob?.isActive == true

    internal fun completeInFlightTxIfMatching(expectedSeq: Long): Boolean {
        return synchronized(txLock) {
            if (txInFlight && expectedSeq > 0L && activeTxSequenceId == expectedSeq) {
                txInFlight = false
                activeTxSequenceId = 0L
                activeTxCharUuid = null
                txSequenceId++
                true
            } else {
                false
            }
        }
    }

    internal fun simulateStartInFlightTxForTest(): Long {
        return synchronized(txLock) {
            txSequenceId++
            val seq = txSequenceId
            txInFlight = true
            activeTxSequenceId = seq
            activeTxCharUuid = CLIENT_TO_V1_SHORT_WRITE_UUID
            seq
        }
    }

    internal fun isTxInFlightForTest(): Boolean = synchronized(txLock) { txInFlight }

    private fun completeInFlightTxForCharacteristic(charUuid: UUID): Boolean {
        return synchronized(txLock) {
            if (txInFlight && activeTxSequenceId > 0L && activeTxCharUuid == charUuid) {
                txInFlight = false
                activeTxSequenceId = 0L
                activeTxCharUuid = null
                txSequenceId++
                true
            } else {
                false
            }
        }
    }

    internal fun shouldTriggerUnexpectedDisconnectReconnect(
        currentState: DetectorAdapterState = state,
        isManualDisconnect: Boolean = manualDisconnect
    ): Boolean {
        val wasConnectedOrActive = currentState == DetectorAdapterState.CONNECTED ||
            currentState == DetectorAdapterState.STALE ||
            currentState == DetectorAdapterState.RECONNECTING
        return wasConnectedOrActive && !isManualDisconnect
    }

    init {
        context?.let { BlePacketLogger.init(it) }
    }

    override fun connect() {
        context?.let { BlePacketLogger.init(it) }
        manualDisconnect = false
        receivedFirstAlertDataFrame = false
        busyAlertDataRetryCount = 0
        alertDataStartRetryJob?.cancel()
        alertDataStartRetryJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        transitionToState(DetectorAdapterState.RECONNECTING)
        onConnectRequested?.invoke()

        val ctx = context ?: return
        val address = targetDeviceAddressProvider?.invoke()?.takeIf { it.isNotBlank() }
            ?: activeDeviceAddress?.takeIf { it.isNotBlank() }
            ?: DetectorAdapterPrefs.getLastPairedBleMac(ctx).takeIf { it.isNotBlank() }
        if (address.isNullOrBlank()) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_CONNECT_DEFERRED",
                detail = "No target V1 BLE address configured",
                characteristicLabel = "V1GATT"
            )
            return
        }
        connectByAddress(address)
    }

    /**
     * Initiates a direct BLE GATT connection to a Valentine One Gen2 or V1connection LE MAC address.
     */
    @SuppressLint("MissingPermission")
    fun connectByAddress(macAddress: String): Boolean {
        val ctx = context ?: return false
        BlePacketLogger.init(ctx)
        val cleanMac = macAddress.trim().uppercase(Locale.US)
        if (!BluetoothAdapter.checkBluetoothAddress(cleanMac)) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_INVALID_MAC",
                detail = "Rejected invalid V1 BLE address: $macAddress",
                characteristicLabel = "V1GATT"
            )
            return false
        }
        if (!hasBluetoothConnectPermission(ctx)) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_MISSING_PERMISSION",
                detail = "BLUETOOTH_CONNECT permission not granted for $cleanMac",
                characteristicLabel = "V1GATT"
            )
            return false
        }
        val btManager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return false
        val device = runCatching { adapter.getRemoteDevice(cleanMac) }.getOrNull() ?: return false
        return connectDevice(device)
    }

    /**
     * Initiates a direct BLE GATT connection to a discovered [BluetoothDevice].
     */
    @SuppressLint("MissingPermission")
    fun connectDevice(device: BluetoothDevice): Boolean {
        val ctx = context ?: return false
        BlePacketLogger.init(ctx)
        if (!hasBluetoothConnectPermission(ctx)) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_MISSING_PERMISSION",
                detail = "BLUETOOTH_CONNECT permission not granted for ${device.address}",
                characteristicLabel = "V1GATT"
            )
            return false
        }

        val resolvedName = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: capabilities.modelName
        if (UnidenR8BleManager.isLikelyUnidenName(resolvedName)) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_UNIDEN_NAME_REJECTED",
                detail = "Rejected Uniden peripheral $resolvedName (${device.address}) in V1Gen2Adapter",
                characteristicLabel = "V1GATT",
                flushImmediately = true
            )
            return false
        }

        manualDisconnect = false
        reconnectJob?.cancel()
        reconnectJob = null
        closeGattInternal(resetBuffers = true)
        if (!activeDeviceAddress.equals(device.address, ignoreCase = true)) {
            currentCapabilities = V1_GEN2_CAPABILITIES
            firmwareVersion = null
        }
        activeDeviceAddress = device.address
        activeDeviceName = resolvedName
        transitionToState(DetectorAdapterState.RECONNECTING)
        onConnectionStateChanged(UnidenConnectionState.Connecting(resolvedName))

        BlePacketLogger.logDiagnosticEvent(
            eventType = "V1_GATT_CONNECTING",
            detail = "Connecting to $resolvedName (${device.address})",
            characteristicLabel = "V1GATT"
        )

        val gatt = runCatching {
            device.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }.onFailure { err ->
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_GATT_CONNECT_ERROR",
                detail = "connectGatt failed for ${device.address}: ${err.message}",
                characteristicLabel = "V1GATT",
                flushImmediately = true
            )
        }.getOrNull()

        bluetoothGatt = gatt
        if (gatt == null) {
            transitionToState(DetectorAdapterState.DISCONNECTED)
            onConnectionStateChanged(UnidenConnectionState.Error("Unable to open BLE GATT for $resolvedName"))
        }
        return gatt != null
    }

    @SuppressLint("MissingPermission")
    override fun disconnect() {
        val disconnectedAddress = activeDeviceAddress
        val wasActiveOrConnected = bluetoothGatt != null ||
            disconnectedAddress != null ||
            reconnectJob?.isActive == true ||
            state != DetectorAdapterState.DISCONNECTED ||
            handshakeComplete
        manualDisconnect = true
        reconnectJob?.cancel()
        reconnectJob = null
        alertDataStartRetryJob?.cancel()
        alertDataStartRetryJob = null
        receivedFirstAlertDataFrame = false
        busyAlertDataRetryCount = 0
        cancelWatchdogJobs()
        if (wasActiveOrConnected) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_DISCONNECT",
                detail = "Disconnecting V1 Gen2 adapter (${disconnectedAddress ?: "headless"})",
                characteristicLabel = "V1GATT",
                flushImmediately = true
            )
        }
        closeGattInternal(resetBuffers = true)
        activeDeviceAddress = null
        activeDeviceName = null
        firmwareVersion = null
        currentCapabilities = V1_GEN2_CAPABILITIES
        clearAlertStateLocked()
        transitionToState(DetectorAdapterState.DISCONNECTED)
        onConnectionStateChanged(UnidenConnectionState.Disconnected)
        if (wasActiveOrConnected) {
            BlePacketLogger.flushToDiskNow()
        }
        onDisconnectRequested?.invoke()
    }

    /**
     * Maps supported [DetectorCommand]s into queued Valentine ESP writes and safely no-ops
     * commands unsupported by V1 Gen2 (`UserMark`, `SetSensitivityMode`).
     */
    override fun sendCommand(cmd: DetectorCommand): Boolean {
        return when (cmd) {
            DetectorCommand.Mute -> {
                if (!capabilities.supportsRemoteMute) return false
                _commandHistory.add(cmd)
                isMuted = true
                synchronized(bogeyMergeLock) {
                    pendingMuteTarget = true
                    pendingMuteSettleUntilMs = currentClockMs() + MUTE_TX_SETTLE_WINDOW_MS
                }
                onMuteStateUpdated(true)
                enqueueEspTx(V1EspPacketCodec.encodeReqMuteOn(), "REQ_MUTE_ON")
            }
            DetectorCommand.Unmute -> {
                if (!capabilities.supportsRemoteMute) return false
                _commandHistory.add(cmd)
                isMuted = false
                synchronized(bogeyMergeLock) {
                    pendingMuteTarget = false
                    pendingMuteSettleUntilMs = currentClockMs() + MUTE_TX_SETTLE_WINDOW_MS
                }
                onMuteStateUpdated(false)
                enqueueEspTx(V1EspPacketCodec.encodeReqMuteOff(), "REQ_MUTE_OFF")
            }
            is DetectorCommand.V1AnalyzerMode -> {
                _commandHistory.add(cmd)
                activeAnalyzerMode = cmd.mode
                onAnalyzerModeUpdated(cmd.mode)
                enqueueEspTx(
                    V1EspPacketCodec.encodeReqChangeMode(cmd.mode),
                    "REQ_CHANGE_MODE_${cmd.mode.name}"
                )
            }
            is DetectorCommand.AddMuteMemory,
            is DetectorCommand.RemoveMuteMemory,
            DetectorCommand.DisarmLaserJammer,
            DetectorCommand.UserMark,
            is DetectorCommand.SetSensitivityMode -> false
        }
    }

    /**
     * Enqueues an outbound ESP frame onto the post-CCCD/MTU FIFO TX queue.
     *
     * When a live BLE GATT connection is active, frames wait until MTU + CCCD handshake completes
     * and drain strictly one GATT write at a time. In headless/test mode (no `BluetoothGatt`
     * attached): if [handshakeComplete] is `true` (or no live GATT is active and headless transport
     * is ready), frames drain immediately; tests may also hold the queue pre-handshake via
     * [setHandshakeReadyForTest].
     */
    fun enqueueEspTx(frame: ByteArray, label: String): Boolean {
        if (RadarAppState.isSimulationLoopActive.value) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_TX_SIM_FIREWALL_SUPPRESSED",
                detail = "Suppressed outbound V1 ESP frame ($label) while simulation loop is active",
                characteristicLabel = "V1TX"
            )
            return false
        }
        if (!V1EspPacketCodec.validateChecksummedFrame(frame)) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_TX_INVALID_FRAME",
                detail = "Refused to enqueue malformed outbound ESP frame ($label, ${frame.size}B)",
                characteristicLabel = "V1TX"
            )
            return false
        }
        synchronized(txLock) {
            if (txQueue.size >= MAX_TX_QUEUE_SIZE) {
                val dropped = txQueue.removeFirstOrNull()
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_TX_QUEUE_OVERFLOW",
                    detail = "Dropped oldest queued TX ${dropped?.label ?: "?"} (cap=$MAX_TX_QUEUE_SIZE)",
                    characteristicLabel = "V1TX"
                )
            }
            txQueue.addLast(QueuedEspTx(frame = frame.copyOf(), label = label))
        }
        drainTxQueue()
        return true
    }

    /**
     * Deterministic headless hook allowing tests to simulate pre-handshake queueing vs.
     * post-MTU/CCCD handshake completion (which automatically enqueues `reqVersion` `0x01`
     * and `reqStartAlertData` `0x41` and drains the FIFO TX queue).
     */
    fun completeHandshakeForTest() {
        onGattHandshakeComplete()
    }

    fun setHandshakeReadyForTest(ready: Boolean) {
        if (!ready) {
            alertDataStartRetryJob?.cancel()
            alertDataStartRetryJob = null
            receivedFirstAlertDataFrame = false
            busyAlertDataRetryCount = 0
        }
        synchronized(txLock) {
            handshakeComplete = ready
            txInFlight = false
            activeTxSequenceId = 0L
            activeTxCharUuid = null
            txSequenceId++
        }
        if (ready) {
            drainTxQueue()
        }
    }

    /**
     * Routes raw BLE bytes directly through the real [V1EspStreamReassembler], [V1EspPacketCodec],
     * watchdog heartbeat reset, [BlePacketLogger], and normalized bogey/state emitters without
     * requiring Android BLE GATT.
     */
    override fun feedRawPacketForTest(bytes: ByteArray) {
        onEspBytesReceived(
            bytes = bytes,
            characteristicUuid = V1_TO_CLIENT_SHORT_NOTIFY_UUID,
            nowMs = currentClockMs()
        )
    }

    /**
     * Ingests a raw BLE notification chunk from either live Android GATT callbacks or offline
     * replay/unit tests, reassembling fragmented or coalesced ESP frames safely.
     */
    fun onEspBytesReceived(
        bytes: ByteArray,
        characteristicUuid: UUID? = V1_TO_CLIENT_SHORT_NOTIFY_UUID,
        nowMs: Long = currentClockMs()
    ): Int {
        currentPacketNowMs = nowMs
        return try {
            if (bytes.isEmpty()) {
                ingestRawPacket(bytes = bytes, characteristicUuid = characteristicUuid, nowMs = nowMs)
                0
            } else {
                val reassembled = streamReassembler.feed(bytes)
                for (malformed in reassembled.droppedMalformedBytes) {
                    ingestRawPacket(
                        bytes = malformed,
                        characteristicUuid = characteristicUuid,
                        nowMs = nowMs
                    )
                }

                var processedCount = 0
                for (frame in reassembled.frames) {
                    if (ingestRawPacket(
                            bytes = frame.rawBytes,
                            characteristicUuid = characteristicUuid,
                            nowMs = nowMs
                        )
                    ) {
                        processedCount++
                    }
                }
                processedCount
            }
        } finally {
            currentPacketNowMs = 0L
        }
    }

    override fun validateFrameChecksum(bytes: ByteArray): Boolean {
        return V1EspPacketCodec.validateChecksummedFrame(bytes)
    }

    override fun onMalformedPacketDropped(
        bytes: ByteArray,
        characteristicUuid: UUID?
    ) {
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = characteristicUuid,
            bytes = bytes,
            parseSummary = "V1 ESP dropped malformed/bad-checksum frame (${bytes.size}B)",
            isParserMatch = false
        )
    }

    override fun parseValidatedPacket(
        bytes: ByteArray,
        characteristicUuid: UUID?
    ): List<Bogey>? {
        val frame = V1EspPacketCodec.parseFrame(bytes) ?: return null
        return when (frame.packetId) {
            V1EspPacketCodec.PACKET_INF_DISPLAY_DATA -> handleInfDisplayData(frame, characteristicUuid)
            V1EspPacketCodec.PACKET_INF_ALERT_DATA -> handleInfAlertData(frame, characteristicUuid)
            V1EspPacketCodec.PACKET_RESP_VERSION -> handleRespVersion(frame, characteristicUuid)
            V1EspPacketCodec.PACKET_INF_V1_BUSY -> handleInfV1Busy(frame, characteristicUuid)
            else -> {
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristicUuid,
                    bytes = frame.rawBytes,
                    parseSummary = "V1 ESP ${V1EspPacketCodec.packetIdLabel(frame.packetId)} (${frame.payload.size}B payload)",
                    isParserMatch = true
                )
                RadarAppState.recordTelemetryPacket(isAlert = false)
                null
            }
        }
    }

    private fun handleInfDisplayData(
        frame: V1EspFrame,
        characteristicUuid: UUID?
    ): List<Bogey>? {
        val display = V1EspPacketCodec.parseInfDisplayData(frame.payload)
        if (display == null) {
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = characteristicUuid,
                bytes = frame.rawBytes,
                parseSummary = "V1 infDisplayData truncated (${frame.payload.size}B payload)",
                isParserMatch = false
            )
            return null
        }

        val nowMs = effectiveNowMs()
        val prevLiveLedBars = lastDisplayData
            ?.signalStrengthBarMask
            ?.let { mask ->
                val cleanMask = mask and 0xFF
                if (cleanMask != 0) Integer.bitCount(cleanMask).coerceIn(1, 8) else null
            }
        val newLiveLedBars = (display.signalStrengthBarMask and 0xFF).let { cleanMask ->
            if (cleanMask != 0) Integer.bitCount(cleanMask).coerceIn(1, 8) else null
        }

        lastDisplayData = display
        lastDisplayDataAtMs = nowMs
        val effectiveMuted: Boolean = synchronized(bogeyMergeLock) {
            val target = pendingMuteTarget
            val settleUntil = pendingMuteSettleUntilMs
            if (target != null && nowMs < settleUntil) {
                if (display.isMuted == target) {
                    pendingMuteTarget = null
                    pendingMuteSettleUntilMs = 0L
                    display.isMuted
                } else {
                    target
                }
            } else {
                if (target != null) {
                    pendingMuteTarget = null
                    pendingMuteSettleUntilMs = 0L
                }
                display.isMuted
            }
        }
        val prevMuted = isMuted
        if (effectiveMuted != prevMuted) {
            isMuted = effectiveMuted
            onMuteStateUpdated(effectiveMuted)
        }
        display.analyzerMode?.let { mode ->
            val modeChanged = mode != activeAnalyzerMode
            activeAnalyzerMode = mode
            if (modeChanged) {
                onAnalyzerModeUpdated(mode)
            }
        }

        val laserBogey = display.toLaserBogey(isMutedOverride = effectiveMuted)
        val mergedBogeys: List<Bogey>?
        synchronized(bogeyMergeLock) {
            val laserChanged = activeLaserBogey != laserBogey
            activeLaserBogey = laserBogey
            val ledBarsChangedWithAlerts = newLiveLedBars != prevLiveLedBars &&
                activeRadarRows.isNotEmpty() &&
                laserBogey == null
            mergedBogeys = if (
                laserChanged ||
                ledBarsChangedWithAlerts ||
                (effectiveMuted != prevMuted && (laserBogey != null || activeRadarRows.isNotEmpty()))
            ) {
                buildMergedBogeysLocked(muted = effectiveMuted, nowMs = nowMs)
            } else {
                null
            }
        }

        val modeLabel = display.analyzerMode?.name ?: activeAnalyzerMode.name
        val laserNote = if (display.isLaserActive) " • LASER(${display.laserDirection.shortLabel})" else ""
        val ledNote = if (newLiveLedBars != null) " • LED=$newLiveLedBars/8" else ""
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = characteristicUuid,
            bytes = frame.rawBytes,
            parseSummary = "V1 infDisplayData: muted=$effectiveMuted mode=$modeLabel$ledNote$laserNote",
            isParserMatch = true
        )
        RadarAppState.recordTelemetryPacket(isAlert = display.isLaserActive)
        return mergedBogeys
    }

    private fun handleInfAlertData(
        frame: V1EspFrame,
        characteristicUuid: UUID?
    ): List<Bogey>? {
        if (!receivedFirstAlertDataFrame) {
            receivedFirstAlertDataFrame = true
            busyAlertDataRetryCount = 0
            alertDataStartRetryJob?.cancel()
            alertDataStartRetryJob = null
        }
        val row = V1EspPacketCodec.parseInfAlertDataRow(frame.payload)
        if (row == null) {
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = characteristicUuid,
                bytes = frame.rawBytes,
                parseSummary = "V1 infAlertData truncated (${frame.payload.size}B payload)",
                isParserMatch = false
            )
            return null
        }

        val freqSummary = row.frequencyMhz?.let {
            String.format(Locale.US, "%.3f GHz", it / 1_000.0)
        } ?: "--"
        val flags = buildString {
            if (row.isPriority) append(" PRI")
            if (row.isJunked) append(" JUNK")
        }
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = characteristicUuid,
            bytes = frame.rawBytes,
            parseSummary = if (row.count == 0) {
                "V1 infAlertData: CLEAR (0/0)"
            } else {
                "V1 infAlertData ${row.index}/${row.count}: ${row.band.displayName} $freqSummary • ${row.direction.displayName} • S${row.signalStrength}/8 (F${row.frontBars}/R${row.rearBars})$flags"
            },
            isParserMatch = true
        )
        RadarAppState.recordTelemetryPacket(isAlert = row.count > 0)

        val snapshot = alertTableAssembler.onAlertRow(row) ?: return null
        val nowMs = effectiveNowMs()
        return synchronized(bogeyMergeLock) {
            activeRadarRows = snapshot.rows
            buildMergedBogeysLocked(muted = isMuted, nowMs = nowMs)
        }
    }

    private fun handleRespVersion(
        frame: V1EspFrame,
        characteristicUuid: UUID?
    ): List<Bogey>? {
        val version = V1EspPacketCodec.parseRespVersion(frame.payload)
        if (version != null) {
            firmwareVersion = version
            val detectedModelName = detectV1GenerationModelName(version)
            if (detectedModelName != null) {
                val updatedCaps = resolveCapabilitiesForVersion(version)
                currentCapabilities = updatedCaps
                if (RadarAppState.activeDetectorCapabilities.value.adapterType == AdapterType.V1_GEN2) {
                    RadarAppState.updateActiveDetectorCapabilities(updatedCaps)
                }
                val addr = activeDeviceAddress
                if (bluetoothGatt != null && !addr.isNullOrBlank()) {
                    val currentName = activeDeviceName?.trim().orEmpty()
                    val isGenericOrV1CName = currentName.isBlank() ||
                        currentName.equals(V1_GEN2_CAPABILITIES.modelName, ignoreCase = true) ||
                        currentName.equals(V1_GEN1_CAPABILITIES.modelName, ignoreCase = true) ||
                        currentName.contains("V1C", ignoreCase = true) ||
                        currentName.contains("V1connection", ignoreCase = true)
                    if (isGenericOrV1CName) {
                        activeDeviceName = updatedCaps.modelName
                        onConnectionStateChanged(
                            UnidenConnectionState.Connected(
                                deviceName = updatedCaps.modelName,
                                deviceAddress = addr,
                                isMuted = isMuted
                            )
                        )
                    }
                }
            }
            onVersionReceived(version)
        }
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = characteristicUuid,
            bytes = frame.rawBytes,
            parseSummary = "V1 respVersion: ${version ?: "<empty>"} (model=${currentCapabilities.modelName})",
            isParserMatch = version != null
        )
        RadarAppState.recordTelemetryPacket(isAlert = false)
        return null
    }

    private fun handleInfV1Busy(
        frame: V1EspFrame,
        characteristicUuid: UUID?
    ): List<Bogey>? {
        val mentionsStartAlertData = frame.payload.isEmpty() ||
            frame.payload.any { it == V1EspPacketCodec.PACKET_REQ_START_ALERT_DATA }
        var retryAttempt = 0
        if (mentionsStartAlertData &&
            handshakeComplete &&
            !receivedFirstAlertDataFrame &&
            !manualDisconnect &&
            busyAlertDataRetryCount < ALERT_DATA_START_MAX_RETRY_ATTEMPTS
        ) {
            busyAlertDataRetryCount += 1
            retryAttempt = busyAlertDataRetryCount
            enqueueEspTx(
                frame = V1EspPacketCodec.encodeReqStartAlertData(),
                label = "REQ_START_ALERT_DATA_BUSY_RETRY_$retryAttempt"
            )
        }
        val retryNote = if (retryAttempt > 0) {
            " • re-queued reqStartAlertData(0x41) ($retryAttempt/$ALERT_DATA_START_MAX_RETRY_ATTEMPTS)"
        } else {
            ""
        }
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = characteristicUuid,
            bytes = frame.rawBytes,
            parseSummary = "V1 ESP infV1Busy(0x68) (${frame.payload.size}B payload)$retryNote",
            isParserMatch = true
        )
        RadarAppState.recordTelemetryPacket(isAlert = false)
        return null
    }

    private fun effectiveNowMs(): Long = currentPacketNowMs.takeIf { it > 0L } ?: currentClockMs()

    private fun resolveLiveDisplayLedBars(nowMs: Long): Int? {
        val display = lastDisplayData ?: return null
        val updatedAt = lastDisplayDataAtMs
        if (updatedAt <= 0L) return null
        val ageMs = nowMs - updatedAt
        if (ageMs < 0L || ageMs > LIVE_DISPLAY_BAR_RECENCY_MS) return null
        val mask = display.signalStrengthBarMask and 0xFF
        if (mask == 0) return null
        return Integer.bitCount(mask).coerceIn(1, 8)
    }

    private fun buildMergedBogeysLocked(
        muted: Boolean,
        nowMs: Long = effectiveNowMs()
    ): List<Bogey> {
        val baseRadarBogeys = activeRadarRows.map { it.toBogey(isMuted = muted) }
        val display = lastDisplayData
        val liveLedBars = if (activeLaserBogey == null) {
            resolveLiveDisplayLedBars(nowMs)
        } else {
            null
        }
        val priorityNonLaserIdx = if (liveLedBars != null) {
            baseRadarBogeys.indexOfFirst {
                !it.isJunked && it.isPriority && it.band != com.example.state.RadarBand.LASER
            }.takeIf { it >= 0 }
                ?: baseRadarBogeys.indexOfFirst {
                    !it.isJunked && it.band != com.example.state.RadarBand.LASER
                }
        } else {
            -1
        }
        val displayBandMask = display?.let { (it.bandArrowImage1 or it.bandArrowImage2) and 0x1F } ?: 0
        val radarBogeys = if (liveLedBars != null && priorityNonLaserIdx >= 0) {
            baseRadarBogeys.mapIndexed { idx, bogey ->
                val bandMatchesDisplay = if (displayBandMask == 0) {
                    true
                } else if ((displayBandMask and V1EspPacketCodec.BIT_BAND_LASER) != 0) {
                    false
                } else {
                    val expectedBandBit = when (bogey.band) {
                        com.example.state.RadarBand.KA -> V1EspPacketCodec.BIT_BAND_KA
                        com.example.state.RadarBand.K -> V1EspPacketCodec.BIT_BAND_K
                        com.example.state.RadarBand.X -> V1EspPacketCodec.BIT_BAND_X
                        else -> 0
                    }
                    expectedBandBit != 0 && (displayBandMask and expectedBandBit) != 0
                }
                if (idx == priorityNonLaserIdx &&
                    !bogey.isJunked &&
                    bogey.band != com.example.state.RadarBand.LASER &&
                    bandMatchesDisplay
                ) {
                    bogey.copy(signalStrength = liveLedBars)
                } else {
                    bogey
                }
            }
        } else {
            baseRadarBogeys
        }
        val laser = activeLaserBogey?.copy(isMuted = muted, isPriority = true)
        if (laser == null) {
            return radarBogeys
        }
        // Merge active Laser from infDisplayData as priority alongside radar bogeys,
        // avoiding duplicate Laser rows if an alert table also reported Laser.
        val nonLaserRadar = radarBogeys.filter { it.band != com.example.state.RadarBand.LASER }
        return listOf(laser) + nonLaserRadar
    }

    private fun clearAlertStateLocked() {
        synchronized(bogeyMergeLock) {
            activeLaserBogey = null
            activeRadarRows = emptyList()
            pendingMuteTarget = null
            pendingMuteSettleUntilMs = 0L
        }
        lastDisplayData = null
        lastDisplayDataAtMs = 0L
        currentPacketNowMs = 0L
        alertTableAssembler.reset()
        streamReassembler.reset()
    }

    override fun onWatchdogStaleTriggered(
        msSinceLastRawNotify: Long,
        msSinceLastParsedFrame: Long
    ) {
        clearAlertStateLocked()
        if (onWatchdogStale != null) {
            onWatchdogStale.invoke(msSinceLastRawNotify, msSinceLastParsedFrame)
        } else {
            val parsedLabel = if (msSinceLastParsedFrame >= 0L) "${msSinceLastParsedFrame}ms" else "never"
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_WATCHDOG_STALE_TRIGGERED",
                detail = "sinceLastRawNotify=${msSinceLastRawNotify}ms, sinceLastParsedFrame=$parsedLabel, timeout=${watchdogTimeoutMs}ms",
                characteristicLabel = "V1WDOG",
                flushImmediately = true
            )
        }
    }

    override fun onWatchdogReconnectTriggered() {
        if (manualDisconnect) return
        BlePacketLogger.logDiagnosticEvent(
            eventType = "V1_WATCHDOG_RECONNECT_TRIGGERED",
            detail = "Stale watchdog backoff (${reconnectBackoffMs}ms) elapsed — reconnecting V1 Gen2",
            characteristicLabel = "V1WDOG",
            flushImmediately = true
        )
        val addr = activeDeviceAddress
        if (!addr.isNullOrBlank() && context != null) {
            connectByAddress(addr)
        } else {
            onConnectRequested?.invoke()
        }
    }

    // ── BLE GATT Lifecycle, Post-MTU/CCCD Handshake & FIFO TX Queue ─────────────────────────

    private fun onGattHandshakeComplete() {
        val newlyCompleted: Boolean
        synchronized(txLock) {
            newlyCompleted = !handshakeComplete
            handshakeComplete = true
            txInFlight = false
            activeTxSequenceId = 0L
            activeTxCharUuid = null
            txSequenceId++
        }
        cccdSafetyJob?.cancel()
        cccdSafetyJob = null

        if (newlyCompleted) {
            busyAlertDataRetryCount = 0
            BlePacketLogger.logDiagnosticEvent(
                eventType = "V1_HANDSHAKE_COMPLETE",
                detail = "MTU=$negotiatedMtu + CCCD ready — enqueuing reqVersion(0x01) & reqStartAlertData(0x41)",
                characteristicLabel = "V1GATT"
            )
            // Automatically enqueue reqVersion (0x01) and reqStartAlertData (0x41) ahead of or
            // into the post-handshake FIFO TX stream.
            synchronized(txLock) {
                val pendingUserCommands = ArrayList(txQueue)
                txQueue.clear()
                txQueue.addLast(
                    QueuedEspTx(
                        frame = V1EspPacketCodec.encodeReqVersion(),
                        label = "REQ_VERSION"
                    )
                )
                txQueue.addLast(
                    QueuedEspTx(
                        frame = V1EspPacketCodec.encodeReqStartAlertData(),
                        label = "REQ_START_ALERT_DATA"
                    )
                )
                pendingUserCommands.forEach { cmd ->
                    if (txQueue.size < MAX_TX_QUEUE_SIZE) {
                        txQueue.addLast(cmd)
                    }
                }
            }
            recordValidHeartbeat(currentClockMs())
            startAlertDataStartRetryJobIfNeeded()
        }
        drainTxQueue()
    }

    private fun startAlertDataStartRetryJobIfNeeded() {
        alertDataStartRetryJob?.cancel()
        alertDataStartRetryJob = null
        if (receivedFirstAlertDataFrame || manualDisconnect || !handshakeComplete) return
        alertDataStartRetryJob = scope?.launch {
            for (attempt in 1..ALERT_DATA_START_MAX_RETRY_ATTEMPTS) {
                delay(ALERT_DATA_START_RETRY_INTERVAL_MS)
                if (receivedFirstAlertDataFrame || manualDisconnect || !handshakeComplete) {
                    return@launch
                }
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_ALERT_DATA_START_RETRY",
                    detail = "No infAlertData(0x43) yet — re-enqueuing reqStartAlertData(0x41) (attempt $attempt/$ALERT_DATA_START_MAX_RETRY_ATTEMPTS)",
                    characteristicLabel = "V1TX"
                )
                enqueueEspTx(
                    frame = V1EspPacketCodec.encodeReqStartAlertData(),
                    label = "REQ_START_ALERT_DATA_RETRY_$attempt"
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun drainTxQueue() {
        while (true) {
            var mySeq = 0L
            val next: QueuedEspTx
            val gatt: BluetoothGatt?
            val writeChar: BluetoothGattCharacteristic?
            synchronized(txLock) {
                if (!handshakeComplete) return
                if (txInFlight) return
                if (RadarAppState.isSimulationLoopActive.value) return
                next = txQueue.removeFirstOrNull() ?: return
                gatt = bluetoothGatt
                if (gatt != null) {
                    writeChar = selectWriteCharacteristic(next.frame.size)
                    if (writeChar != null) {
                        txInFlight = true
                        txSequenceId++
                        mySeq = txSequenceId
                        activeTxSequenceId = mySeq
                        activeTxCharUuid = writeChar.uuid
                    }
                } else {
                    writeChar = null
                }
            }

            if (gatt == null) {
                // Headless / injected transport execution (no Android BluetoothGatt attached)
                val targetUuid = if (next.frame.size > SHORT_CHARACTERISTIC_MAX_BYTES) {
                    CLIENT_TO_V1_LONG_WRITE_UUID
                } else {
                    CLIENT_TO_V1_SHORT_WRITE_UUID
                }
                _transmittedFramesHistory.add(next.frame)
                val customTransport = bleTxTransport
                val sent = customTransport?.invoke(next.frame, next.label, targetUuid) ?: true
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.TX_WRITE,
                    characteristicUuid = targetUuid,
                    bytes = next.frame,
                    parseSummary = "V1 TX ${next.label} (${if (customTransport != null) "transport=$sent" else "headless"})",
                    isParserMatch = sent
                )
                continue
            }

            if (writeChar == null) {
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_TX_NO_WRITE_CHAR",
                    detail = "No V1 Client-to-V1 write characteristic available for ${next.label}",
                    characteristicLabel = "V1TX"
                )
                return
            }

            val initiated = writeCharacteristicCompat(gatt, writeChar, next.frame)
            if (initiated) {
                _transmittedFramesHistory.add(next.frame)
            }
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.TX_WRITE,
                characteristicUuid = writeChar.uuid,
                bytes = next.frame,
                parseSummary = "V1 TX ${next.label} (queued=${pendingTxQueueSize}, initiated=$initiated, retry=${next.retryCount})",
                isParserMatch = initiated
            )

            if (!initiated) {
                val stillOpen = bluetoothGatt === gatt && !manualDisconnect
                val requeued = synchronized(txLock) {
                    if (activeTxSequenceId == mySeq) {
                        txInFlight = false
                        activeTxSequenceId = 0L
                        activeTxCharUuid = null
                        txSequenceId++
                    }
                    if (stillOpen && next.retryCount < 1) {
                        txQueue.addFirst(next.copy(retryCount = next.retryCount + 1))
                        true
                    } else {
                        false
                    }
                }
                if (stillOpen) {
                    BlePacketLogger.logDiagnosticEvent(
                        eventType = if (requeued) "V1_TX_BUSY_RETRY" else "V1_TX_BUSY_DROPPED",
                        detail = if (requeued) {
                            "GATT busy for ${next.label} — re-queued at head (retry 1/1), backing off ${TX_WRITE_SAFETY_TIMEOUT_MS}ms"
                        } else {
                            "GATT busy for ${next.label} after retry — dropping frame and resuming queue after ${TX_WRITE_SAFETY_TIMEOUT_MS}ms"
                        },
                        characteristicLabel = "V1TX"
                    )
                    txSafetyJob?.cancel()
                    txSafetyJob = scope?.launch {
                        delay(TX_WRITE_SAFETY_TIMEOUT_MS)
                        if (bluetoothGatt === gatt && !manualDisconnect) {
                            drainTxQueue()
                        }
                    }
                }
                return
            }

            // Arm safety timeout so a dropped onCharacteristicWrite callback cannot stall the queue.
            val expectedSeq = mySeq
            txSafetyJob?.cancel()
            txSafetyJob = scope?.launch {
                delay(TX_WRITE_SAFETY_TIMEOUT_MS)
                if (completeInFlightTxIfMatching(expectedSeq)) {
                    BlePacketLogger.logDiagnosticEvent(
                        eventType = "V1_TX_TIMEOUT_RECOVERY",
                        detail = "Write callback timed out after ${TX_WRITE_SAFETY_TIMEOUT_MS}ms for ${next.label} (seq=$expectedSeq) — advancing FIFO queue",
                        characteristicLabel = "V1TX"
                    )
                    drainTxQueue()
                }
            }
            return
        }
    }

    private fun selectWriteCharacteristic(frameSize: Int): BluetoothGattCharacteristic? {
        return if (frameSize > SHORT_CHARACTERISTIC_MAX_BYTES) {
            longWriteChar ?: shortWriteChar
        } else {
            shortWriteChar ?: longWriteChar
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray
    ): Boolean {
        val props = characteristic.properties
        val writeType = if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(characteristic, payload, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = writeType
                @Suppress("DEPRECATION")
                characteristic.value = payload
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(characteristic)
            }
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    private fun enableNextNotifyCccd(gatt: BluetoothGatt) {
        while (true) {
            var queueDrained = false
            var mySeq = 0L
            val nextChar = synchronized(txLock) {
                if (handshakeComplete || bluetoothGatt !== gatt || cccdWriteInFlight) {
                    return
                }
                val ch = pendingCccdChars.removeFirstOrNull()
                if (ch == null) {
                    queueDrained = true
                    null
                } else {
                    cccdWriteInFlight = true
                    cccdSequenceId++
                    mySeq = cccdSequenceId
                    activeCccdCharUuid = ch.uuid
                    ch
                }
            }
            if (queueDrained || nextChar == null) {
                onGattHandshakeComplete()
                return
            }

            val notifEnabled = runCatching { gatt.setCharacteristicNotification(nextChar, true) }.getOrDefault(false)
            val cccd = nextChar.getDescriptor(CCCD_UUID)
            if (!notifEnabled || cccd == null) {
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_CCCD_SKIPPED",
                    detail = "Notify char ${BlePacketLogger.shortUuid(nextChar.uuid)} enabled=$notifEnabled cccdPresent=${cccd != null}",
                    characteristicLabel = "V1GATT"
                )
                synchronized(txLock) {
                    if (cccdSequenceId == mySeq) {
                        cccdWriteInFlight = false
                        activeCccdCharUuid = null
                    }
                }
                continue
            }

            val cccdEnablePayload = CCCD_ENABLE_NOTIFICATION_VALUE.copyOf()
            val writeStarted = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, cccdEnablePayload) ==
                        BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = cccdEnablePayload
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(cccd)
                }
            }.getOrDefault(false)

            BlePacketLogger.logEvent(
                summary = "V1 CCCD enable (0x01,0x00) ${BlePacketLogger.shortUuid(nextChar.uuid)} started=$writeStarted",
                characteristicLabel = "V1GATT"
            )

            if (!writeStarted) {
                synchronized(txLock) {
                    if (cccdSequenceId == mySeq) {
                        cccdWriteInFlight = false
                        activeCccdCharUuid = null
                    }
                }
                continue
            }

            val targetCharUuid = nextChar.uuid
            cccdSafetyJob?.cancel()
            cccdSafetyJob = scope?.launch {
                delay(CCCD_SAFETY_TIMEOUT_MS)
                val stalled = synchronized(txLock) {
                    if (!handshakeComplete &&
                        bluetoothGatt === gatt &&
                        cccdWriteInFlight &&
                        cccdSequenceId == mySeq &&
                        activeCccdCharUuid == targetCharUuid
                    ) {
                        cccdWriteInFlight = false
                        activeCccdCharUuid = null
                        cccdSequenceId++
                        true
                    } else {
                        false
                    }
                }
                if (stalled) {
                    BlePacketLogger.logDiagnosticEvent(
                        eventType = "V1_CCCD_SAFETY_FALLBACK",
                        detail = "CCCD write callback delayed >${CCCD_SAFETY_TIMEOUT_MS}ms for ${BlePacketLogger.shortUuid(targetCharUuid)} (seq=$mySeq) — advancing V1 handshake",
                        characteristicLabel = "V1GATT"
                    )
                    enableNextNotifyCccd(gatt)
                }
            }
            return
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeGattInternal(resetBuffers: Boolean) {
        mtuSafetyJob?.cancel()
        mtuSafetyJob = null
        cccdSafetyJob?.cancel()
        cccdSafetyJob = null
        txSafetyJob?.cancel()
        txSafetyJob = null
        alertDataStartRetryJob?.cancel()
        alertDataStartRetryJob = null
        receivedFirstAlertDataFrame = false
        busyAlertDataRetryCount = 0

        val gatt = bluetoothGatt
        bluetoothGatt = null
        shortWriteChar = null
        longWriteChar = null
        shortNotifyChar = null
        longNotifyChar = null
        servicesDiscoveryRequested = false
        negotiatedMtu = 23

        synchronized(txLock) {
            handshakeComplete = false
            txInFlight = false
            activeTxSequenceId = 0L
            activeTxCharUuid = null
            txSequenceId++
            cccdWriteInFlight = false
            activeCccdCharUuid = null
            cccdSequenceId++
            pendingCccdChars.clear()
            if (resetBuffers) {
                txQueue.clear()
            }
        }

        if (gatt != null) {
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }

    private fun hasBluetoothConnectPermission(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (manualDisconnect || (bluetoothGatt != null && bluetoothGatt !== gatt)) {
                runCatching { gatt.disconnect() }
                runCatching { gatt.close() }
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (bluetoothGatt == null || manualDisconnect) {
                        runCatching { gatt.disconnect() }
                        runCatching { gatt.close() }
                        return
                    }
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        val shouldReconnect = shouldTriggerUnexpectedDisconnectReconnect(
                            currentState = state,
                            isManualDisconnect = manualDisconnect
                        )
                        BlePacketLogger.logDiagnosticEvent(
                            eventType = "V1_GATT_CONNECT_BAD_STATUS",
                            detail = "Connected callback returned status=$status (state=$state, shouldReconnect=$shouldReconnect) — closing GATT",
                            characteristicLabel = "V1GATT",
                            flushImmediately = true
                        )
                        closeGattInternal(resetBuffers = false)
                        val targetAddr = activeDeviceAddress
                        if (shouldReconnect && !manualDisconnect && !targetAddr.isNullOrBlank() && context != null) {
                            val targetName = activeDeviceName ?: capabilities.modelName
                            transitionToState(DetectorAdapterState.RECONNECTING)
                            onConnectionStateChanged(UnidenConnectionState.Connecting(targetName))
                            reconnectJob?.cancel()
                            reconnectJob = scope?.launch {
                                delay(reconnectBackoffMs)
                                if (!manualDisconnect &&
                                    bluetoothGatt == null &&
                                    activeDeviceAddress.equals(targetAddr, ignoreCase = true)
                                ) {
                                    connectByAddress(targetAddr)
                                }
                            }
                        } else {
                            reconnectJob?.cancel()
                            reconnectJob = null
                            cancelWatchdogJobs()
                            transitionToState(DetectorAdapterState.DISCONNECTED)
                            onConnectionStateChanged(UnidenConnectionState.Disconnected)
                        }
                        return
                    }
                    BlePacketLogger.logDiagnosticEvent(
                        eventType = "V1_GATT_CONNECTED",
                        detail = "GATT link up (${gatt.device.address}) — requesting MTU=$PREFERRED_ATT_MTU",
                        characteristicLabel = "V1GATT"
                    )
                    servicesDiscoveryRequested = false
                    val mtuRequested = runCatching { gatt.requestMtu(PREFERRED_ATT_MTU) }.getOrDefault(false)
                    if (!mtuRequested) {
                        servicesDiscoveryRequested = true
                        runCatching { gatt.discoverServices() }
                    } else {
                        mtuSafetyJob?.cancel()
                        mtuSafetyJob = scope?.launch {
                            delay(MTU_SAFETY_TIMEOUT_MS)
                            if (!manualDisconnect && !servicesDiscoveryRequested && bluetoothGatt === gatt) {
                                servicesDiscoveryRequested = true
                                BlePacketLogger.logDiagnosticEvent(
                                    eventType = "V1_MTU_SAFETY_FALLBACK",
                                    detail = "MTU callback delayed >${MTU_SAFETY_TIMEOUT_MS}ms — proceeding to discoverServices()",
                                    characteristicLabel = "V1GATT"
                                )
                                runCatching { gatt.discoverServices() }
                            }
                        }
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (bluetoothGatt == null) {
                        runCatching { gatt.close() }
                        return
                    }
                    val wasConnectedOrActive = state == DetectorAdapterState.CONNECTED ||
                        state == DetectorAdapterState.STALE ||
                        state == DetectorAdapterState.RECONNECTING
                    val unexpectedDrop = shouldTriggerUnexpectedDisconnectReconnect(
                        currentState = state,
                        isManualDisconnect = manualDisconnect
                    )
                    BlePacketLogger.logDiagnosticEvent(
                        eventType = "V1_GATT_DISCONNECTED",
                        detail = "GATT disconnected (status=$status, state=$state, wasConnectedOrActive=$wasConnectedOrActive, manual=$manualDisconnect)",
                        characteristicLabel = "V1GATT",
                        flushImmediately = true
                    )
                    closeGattInternal(resetBuffers = true)
                    clearAlertStateLocked()
                    publishBogeyFrame(emptyList())
                    if (unexpectedDrop && !manualDisconnect) {
                        val targetName = activeDeviceName ?: capabilities.modelName
                        val targetAddr = activeDeviceAddress
                        transitionToState(DetectorAdapterState.RECONNECTING)
                        onConnectionStateChanged(UnidenConnectionState.Connecting(targetName))
                        if (!targetAddr.isNullOrBlank() && context != null) {
                            reconnectJob?.cancel()
                            reconnectJob = scope?.launch {
                                delay(reconnectBackoffMs)
                                if (!manualDisconnect &&
                                    bluetoothGatt == null &&
                                    activeDeviceAddress.equals(targetAddr, ignoreCase = true)
                                ) {
                                    connectByAddress(targetAddr)
                                }
                            }
                        }
                    } else {
                        reconnectJob?.cancel()
                        reconnectJob = null
                        cancelWatchdogJobs()
                        transitionToState(DetectorAdapterState.DISCONNECTED)
                        onConnectionStateChanged(UnidenConnectionState.Disconnected)
                    }
                    BlePacketLogger.flushToDiskNow()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (manualDisconnect || bluetoothGatt !== gatt) return
            mtuSafetyJob?.cancel()
            mtuSafetyJob = null
            negotiatedMtu = if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) mtu else 23
            BlePacketLogger.logEvent(
                summary = "V1 MTU negotiated=$negotiatedMtu (status=$status)",
                characteristicLabel = "V1GATT"
            )
            if (!servicesDiscoveryRequested) {
                servicesDiscoveryRequested = true
                runCatching { gatt.discoverServices() }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (manualDisconnect || bluetoothGatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_DISCOVER_FAILED",
                    detail = "discoverServices failed (status=$status)",
                    characteristicLabel = "V1GATT",
                    flushImmediately = true
                )
                closeGattInternal(resetBuffers = true)
                transitionToState(DetectorAdapterState.DISCONNECTED)
                onConnectionStateChanged(UnidenConnectionState.Error("V1 service discovery failed (status $status)"))
                return
            }

            val espService = gatt.getService(ESP_SERVICE_UUID)
            if (espService == null) {
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_ESP_SERVICE_MISSING",
                    detail = "ESP service ${BlePacketLogger.shortUuid(ESP_SERVICE_UUID)} not found on ${gatt.device.address}",
                    characteristicLabel = "V1GATT",
                    flushImmediately = true
                )
                closeGattInternal(resetBuffers = true)
                transitionToState(DetectorAdapterState.DISCONNECTED)
                onConnectionStateChanged(UnidenConnectionState.Error("Valentine ESP GATT service not found on ${gatt.device.address}"))
                return
            }

            shortWriteChar = espService.getCharacteristic(CLIENT_TO_V1_SHORT_WRITE_UUID)
            longWriteChar = espService.getCharacteristic(CLIENT_TO_V1_LONG_WRITE_UUID)
            shortNotifyChar = espService.getCharacteristic(V1_TO_CLIENT_SHORT_NOTIFY_UUID)
            longNotifyChar = espService.getCharacteristic(V1_TO_CLIENT_LONG_NOTIFY_UUID)

            BlePacketLogger.logEvent(
                summary = "V1 ESP Service resolved | writeShort=${shortWriteChar != null} writeLong=${longWriteChar != null} notifyShort=${shortNotifyChar != null} notifyLong=${longNotifyChar != null}",
                characteristicLabel = "V1GATT"
            )

            val resolvedName = runCatching { gatt.device?.name }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: activeDeviceName
                ?: capabilities.modelName
            activeDeviceName = resolvedName
            val deviceAddress = gatt.device.address
            activeDeviceAddress = deviceAddress

            // Preserve persisted AdapterType (e.g., AdapterType.AUTO stays AUTO during auto-discovery).
            context?.let { ctx ->
                DetectorAdapterPrefs.saveLastPairedBleEndpoint(
                    context = ctx,
                    macAddress = deviceAddress,
                    serviceOrCharUuid = ESP_SERVICE_UUID.toString(),
                    adapterType = null
                )
            }
            onPairedEndpointDiscovered?.invoke(deviceAddress, ESP_SERVICE_UUID.toString(), resolvedName)
            onConnectionStateChanged(
                UnidenConnectionState.Connected(
                    deviceName = resolvedName,
                    deviceAddress = deviceAddress,
                    isMuted = isMuted
                )
            )

            synchronized(txLock) {
                pendingCccdChars.clear()
                cccdWriteInFlight = false
                activeCccdCharUuid = null
                cccdSequenceId++
                shortNotifyChar?.let { pendingCccdChars.addLast(it) }
                longNotifyChar?.let { pendingCccdChars.addLast(it) }
            }
            enableNextNotifyCccd(gatt)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (manualDisconnect || bluetoothGatt !== gatt) return
            val charUuid = descriptor.characteristic?.uuid
            var activeSnapshot: UUID? = null
            var inFlightSnapshot = false
            val matchedInFlight = synchronized(txLock) {
                activeSnapshot = activeCccdCharUuid
                inFlightSnapshot = cccdWriteInFlight
                if (cccdWriteInFlight &&
                    descriptor.uuid == CCCD_UUID &&
                    charUuid != null &&
                    activeCccdCharUuid == charUuid
                ) {
                    cccdWriteInFlight = false
                    activeCccdCharUuid = null
                    cccdSequenceId++
                    true
                } else {
                    false
                }
            }
            val charLabel = charUuid?.let { BlePacketLogger.shortUuid(it) } ?: "unknown"
            if (!matchedInFlight) {
                val activeLabel = activeSnapshot?.let { BlePacketLogger.shortUuid(it) } ?: "none"
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_CCCD_STALE_CALLBACK",
                    detail = "Ignored late/unexpected CCCD callback for $charLabel (status=$status, active=$activeLabel, inFlight=$inFlightSnapshot)",
                    characteristicLabel = "V1GATT"
                )
                return
            }
            cccdSafetyJob?.cancel()
            cccdSafetyJob = null
            BlePacketLogger.logEvent(
                summary = "V1 CCCD write complete for $charLabel (status=$status)",
                characteristicLabel = "V1GATT"
            )
            enableNextNotifyCccd(gatt)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (manualDisconnect || bluetoothGatt !== gatt) return
            if (!completeInFlightTxForCharacteristic(characteristic.uuid)) {
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_TX_STALE_CALLBACK",
                    detail = "Ignored late/unexpected onCharacteristicWrite for ${BlePacketLogger.shortUuid(characteristic.uuid)} (status=$status)",
                    characteristicLabel = "V1TX"
                )
                return
            }
            txSafetyJob?.cancel()
            txSafetyJob = null
            if (status != BluetoothGatt.GATT_SUCCESS) {
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "V1_TX_WRITE_STATUS_ERR",
                    detail = "onCharacteristicWrite ${BlePacketLogger.shortUuid(characteristic.uuid)} status=$status",
                    characteristicLabel = "V1TX"
                )
            }
            drainTxQueue()
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (manualDisconnect || bluetoothGatt !== gatt) return
            onEspBytesReceived(
                bytes = value,
                characteristicUuid = characteristic.uuid,
                nowMs = currentClockMs()
            )
        }

        @Deprecated("Deprecated in Android 13; kept for API 26-32 compatibility")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            if (manualDisconnect || bluetoothGatt !== gatt) return
            val value = characteristic.value ?: return
            onEspBytesReceived(
                bytes = value,
                characteristicUuid = characteristic.uuid,
                nowMs = currentClockMs()
            )
        }
    }
}
