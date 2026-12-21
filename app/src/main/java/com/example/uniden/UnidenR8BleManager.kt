package com.example.uniden

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.state.DetectorSessionMode
import com.example.state.LaserJammerState
import com.example.state.PairedBtDevice
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.ScannedBleDevice
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.VehicleProfileClassifier
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

fun interface BleDetectorServiceMatcher {
    fun matchesScanRecord(deviceName: String?, serviceUuids: List<UUID>): Boolean
}

/**
 * Pluggable BLE service-UUID and advertisement matcher registry so Phase 10 Valentine One Gen2 /
 * V1connection LE detectors register without modifying [UnidenR8BleManager] scan filtering.
 */
object DetectorBleUuidRegistry {
    private val matchers = CopyOnWriteArrayList<Pair<AdapterType, BleDetectorServiceMatcher>>().apply {
        add(
            AdapterType.UNIDEN to BleDetectorServiceMatcher { deviceName, serviceUuids ->
                val nameMatch = UnidenR8BleManager.isLikelyUnidenName(deviceName)
                val uuidMatch = serviceUuids.any { UnidenPacketParser.isKnownUnidenServiceUuid(it) }
                nameMatch || uuidMatch
            }
        )
        add(AdapterType.V1_GEN2 to V1Gen2Adapter.V1_SCAN_MATCHER)
    }

    fun registerMatcher(adapterType: AdapterType, matcher: BleDetectorServiceMatcher) {
        matchers.removeAll { it.first == adapterType && it.second === matcher }
        matchers.add(adapterType to matcher)
    }

    fun unregisterMatchers(adapterType: AdapterType) {
        if (adapterType == AdapterType.UNIDEN) return
        matchers.removeAll { it.first == adapterType }
    }

    fun matchesAnyRegisteredDetector(deviceName: String?, serviceUuids: List<UUID>): Boolean {
        return matchers.any { (_, matcher) -> matcher.matchesScanRecord(deviceName, serviceUuids) }
    }

    fun matchesAdapterType(
        adapterType: AdapterType,
        deviceName: String?,
        serviceUuids: List<UUID>
    ): Boolean {
        return matchers.any { (type, matcher) ->
            type == adapterType && matcher.matchesScanRecord(deviceName, serviceUuids)
        }
    }
}

/**
 * Manages Bluetooth Low Energy (BLE) scanning, GATT connection, and live telemetry streaming
 * with a Uniden R4 / R4w / R8 / R8w / R9 / R9w radar detector across Uniden B6xx, Nordic UART (NUS),
 * and custom vendor GATT profiles, supporting both WRITE_TYPE_DEFAULT and WRITE_TYPE_NO_RESPONSE commands.
 */
class UnidenR8BleManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onAlertReceived: (UnidenAlert?) -> Unit,
    private val onMuteStateUpdated: (Boolean) -> Unit,
    private val onR8SpeedTelemetry: (Double?, Int?) -> Unit = { _, _ -> },
    private val onR8AltitudeTelemetry: (Double) -> Unit = {},
    private val onBogeyFrameReceived: ((List<Bogey>) -> Unit)? = null
) {

    companion object {
        private const val TAG = "UnidenR8BleManager"
        const val SESSION_DISCOVERY_SCAN_MS = 6_000L
        private const val DEFAULT_SCAN_DURATION_MS = 12_000L
        private const val RECONNECT_BASE_DELAY_MS = 4_000L
        private const val RECONNECT_MAX_DELAY_MS = 30_000L
        private const val TX_SAFETY_TIMEOUT_MS = 220L
        internal const val R8W_FALLBACK_TX_STAGGER_MS = 120L
        private const val CCCD_SAFETY_TIMEOUT_MS = 1_500L
        private const val MTU_SAFETY_TIMEOUT_MS = 1_500L
        private const val MAX_PENDING_TX_COMMANDS = 16
        private const val RSSI_POLL_INTERVAL_MS = 20_000L
        private const val RSSI_LOG_INTERVAL_MS = 30_000L
        private const val RSSI_DROP_LOG_DELTA_DBM = 8
        private const val RSSI_WEAK_THRESHOLD_DBM = -85
        internal const val MAX_COLD_START_DISCOVERY_RETRIES = 3
        private val COLD_START_RETRY_DELAYS_MS = longArrayOf(8_000L, 12_000L, 15_000L)
        private const val SCAN_CODE1_RECOVERY_DELAY_MS = 350L

        private val UNIDEN_MODEL_R4_REGEX = Regex("""\bR4W?\b|^R4W?[@_\-\s]|UNIDEN[\s_\-]*R4W?""")
        private val UNIDEN_MODEL_R8_REGEX = Regex("""\bR8W?\b|^R8W?[@_\-\s]|UNIDEN[\s_\-]*R8W?""")
        private val UNIDEN_MODEL_R9_REGEX = Regex("""\bR9W?\b|^R9W?[@_\-\s]|UNIDEN[\s_\-]*R9W?""")

        private val SUPPORTED_DETECTOR_ADVERTISED_NAMES = listOf(
            "R8",
            "R8w",
            "R4",
            "R4w",
            "R9",
            "R9w",
            "Uniden R8",
            "Uniden R8w",
            "Uniden R4",
            "Uniden R4w",
            "Uniden R9",
            "Uniden R9w"
        )

        internal data class HardwareScanFilterSpec(
            val serviceUuids: List<UUID>,
            val deviceNames: List<String>,
            val deviceAddresses: Set<String>
        ) {
            val totalFilterCount: Int
                get() = serviceUuids.size + deviceNames.size + deviceAddresses.size
            val isEmpty: Boolean
                get() = totalFilterCount == 0
        }

        private val PURE_JVM_MAC_REGEX = Regex("""^([0-9A-F]{2}:){5}[0-9A-F]{2}$""")

        private fun isValidBluetoothMacAddress(address: String): Boolean {
            if (address.isEmpty()) return false
            return runCatching { BluetoothAdapter.checkBluetoothAddress(address) }
                .getOrElse { PURE_JVM_MAC_REGEX.matches(address) }
        }

        internal fun resolveScanFilterSpecsForMode(
            isPassive: Boolean,
            isScreenInteractive: Boolean,
            preferredAddress: String = "",
            bondedDetectorAddresses: Set<String> = emptySet(),
            adapterType: AdapterType = AdapterType.AUTO
        ): HardwareScanFilterSpec {
            if (isScreenInteractive) {
                return HardwareScanFilterSpec(
                    serviceUuids = emptyList(),
                    deviceNames = emptyList(),
                    deviceAddresses = emptySet()
                )
            }
            val serviceUuids = when (adapterType) {
                AdapterType.UNIDEN -> listOf(
                    UnidenPacketParser.R8W_SERVICE_UUID,
                    UnidenPacketParser.UNIDEN_SERVICE_UUID,
                    UnidenPacketParser.NUS_SERVICE_UUID
                )
                AdapterType.V1_GEN2 -> listOf(
                    V1Gen2Adapter.ESP_SERVICE_UUID
                )
                AdapterType.AUTO -> listOf(
                    UnidenPacketParser.R8W_SERVICE_UUID,
                    UnidenPacketParser.UNIDEN_SERVICE_UUID,
                    UnidenPacketParser.NUS_SERVICE_UUID,
                    V1Gen2Adapter.ESP_SERVICE_UUID
                )
            }
            val deviceNames = if (adapterType != AdapterType.V1_GEN2) {
                SUPPORTED_DETECTOR_ADVERTISED_NAMES
            } else {
                emptyList()
            }
            val candidateMacs = buildSet {
                val cleanedPref = preferredAddress.trim().uppercase()
                if (isValidBluetoothMacAddress(cleanedPref)) {
                    add(cleanedPref)
                }
                if (adapterType != AdapterType.V1_GEN2) {
                    bondedDetectorAddresses.forEach { rawAddr ->
                        val cleaned = rawAddr.trim().uppercase()
                        if (isValidBluetoothMacAddress(cleaned)) {
                            add(cleaned)
                        }
                    }
                }
            }
            return HardwareScanFilterSpec(
                serviceUuids = serviceUuids,
                deviceNames = deviceNames,
                deviceAddresses = candidateMacs
            )
        }

        internal fun buildHardwareScanFilters(
            preferredAddress: String = "",
            bondedDetectorAddresses: Set<String> = emptySet(),
            adapterType: AdapterType = AdapterType.AUTO
        ): List<ScanFilter> {
            val spec = resolveScanFilterSpecsForMode(
                isPassive = false,
                isScreenInteractive = false,
                preferredAddress = preferredAddress,
                bondedDetectorAddresses = bondedDetectorAddresses,
                adapterType = adapterType
            )
            val filters = mutableListOf<ScanFilter>()

            // Known Uniden & Valentine One Gen2 ESP BLE service UUIDs (screen-off hardware offload on Android 8.1+ / targetSdk 36)
            spec.serviceUuids.forEach { uuid ->
                runCatching {
                    filters.add(
                        ScanFilter.Builder()
                            .setServiceUuid(ParcelUuid(uuid))
                            .build()
                    )
                }
            }

            // Known Uniden advertised device names (omitted when strictly in V1_GEN2 mode)
            spec.deviceNames.forEach { advertisedName ->
                runCatching {
                    filters.add(
                        ScanFilter.Builder()
                            .setDeviceName(advertisedName)
                            .build()
                    )
                }
            }

            // Saved preferred MAC address and bonded detector MAC addresses for direct hardware matching
            spec.deviceAddresses.forEach { mac ->
                runCatching {
                    filters.add(
                        ScanFilter.Builder()
                            .setDeviceAddress(mac)
                            .build()
                    )
                }
            }

            return filters
        }

        /**
         * Selects BLE scan filters based on discovery mode and screen interactivity.
         *
         * Screen-on scans (both manual and passive discovery) run unfiltered (empty list -> `null`
         * passed to `startScan`) with software matching so unbonded Uniden pairing-mode adverts with
         * suffixed names (e.g. `R8W@71`, `R8@38`, `R4@58`, `R9@*`, with or without `Uniden `
         * prefix) are discovered even when advertising packets omit the Uniden service UUID.
         * Whenever the screen is OFF (`!isScreenInteractive`), ALWAYS returns [buildHardwareScanFilters]
         * regardless of [isPassive], because Android 8.1+ / `targetSdk 36` silently blocks unfiltered
         * BLE scans while the screen is off.
         */
        internal fun resolveScanFiltersForMode(
            isPassive: Boolean,
            isScreenInteractive: Boolean,
            preferredAddress: String = "",
            bondedDetectorAddresses: Set<String> = emptySet(),
            adapterType: AdapterType = AdapterType.AUTO
        ): List<ScanFilter> {
            if (isScreenInteractive) {
                return emptyList()
            }
            return buildHardwareScanFilters(
                preferredAddress = preferredAddress,
                bondedDetectorAddresses = bondedDetectorAddresses,
                adapterType = adapterType
            )
        }

        /**
         * Pure-JVM screen-off scan recovery gate (Phase 11.20.4f-1):
         * Returns `true` when an unfiltered BLE scan is actively running and must restart with
         * hardware scan filters on `ACTION_SCREEN_OFF`.
         */
        internal fun shouldRestartScanOnScreenOff(
            isScanning: Boolean,
            isActiveScanUnfiltered: Boolean,
            isManualDisconnect: Boolean
        ): Boolean = isScanning && isActiveScanUnfiltered && !isManualDisconnect

        internal fun computeReconnectDelayMs(attempt: Int): Long {
            val clamped = attempt.coerceIn(0, 4)
            return (RECONNECT_BASE_DELAY_MS shl clamped).coerceAtMost(RECONNECT_MAX_DELAY_MS)
        }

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

        private val UNIDEN_BRAND_REGEX = Regex("""\bUNIDEN""")
        private val UNIDEN_MODEL_NAME_REGEX = Regex("""^(?:UNIDEN[\s_\-]*)?R[489]W?(?:@.*|[\s_\-].*)?$""")

        internal fun isLikelyUnidenName(name: String?): Boolean {
            val clean = name?.trim().orEmpty()
            if (clean.isEmpty()) return false
            val upper = clean.uppercase(Locale.US)
            return UNIDEN_BRAND_REGEX.containsMatchIn(upper) ||
                UNIDEN_MODEL_NAME_REGEX.matches(upper)
        }

        internal fun isLikelyDetectorName(name: String): Boolean {
            return isLikelyUnidenName(name) ||
                DetectorBleUuidRegistry.matchesAnyRegisteredDetector(name, emptyList())
        }

        internal fun matchesUnidenModelForBondedFallback(
            deviceName: String?,
            selectedModel: UnidenDetectorModel
        ): Boolean {
            val clean = deviceName?.trim().orEmpty()
            if (clean.isEmpty() || !isLikelyUnidenName(clean)) return false
            val upper = clean.uppercase(Locale.US)
            val detectedModel: UnidenDetectorModel? = when {
                UNIDEN_MODEL_R4_REGEX.containsMatchIn(upper) -> UnidenDetectorModel.R4
                UNIDEN_MODEL_R9_REGEX.containsMatchIn(upper) -> UnidenDetectorModel.R9
                UNIDEN_MODEL_R8_REGEX.containsMatchIn(upper) -> UnidenDetectorModel.R8
                else -> null
            }
            return detectedModel == null || detectedModel == selectedModel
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
                val majorClass = runCatching { device.bluetoothClass?.majorDeviceClass ?: 0 }
                    .getOrElse { 0 }
                val wearable = majorClass == BluetoothClass.Device.Major.WEARABLE ||
                    VehicleProfileClassifier.isWearableDevice(majorClass, name)
                PairedBtDevice(
                    name = name,
                    address = device.address,
                    likelyUnidenR8 = isLikelyDetectorName(name),
                    majorDeviceClass = majorClass,
                    isWearable = wearable
                )
            }.sortedByDescending { it.likelyUnidenR8 }
            RadarAppState.updatePairedDevices(mapped)
            return mapped
        }

        internal fun describeGattStatus(status: Int): String = when (status) {
            BluetoothGatt.GATT_SUCCESS -> "GATT_SUCCESS"
            8 -> "GATT_CONN_TIMEOUT"
            19 -> "GATT_CONN_TERMINATE_PEER_USER"
            22 -> "GATT_CONN_TERMINATE_LOCAL_HOST"
            34 -> "GATT_CONN_LMP_TIMEOUT"
            62 -> "GATT_CONN_FAIL_ESTABLISH"
            133 -> "GATT_ERROR_133"
            257 -> "GATT_FAILURE"
            else -> "GATT_STATUS_$status"
        }

        internal fun describeProfileState(newState: Int): String = when (newState) {
            BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
            BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
            BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
            BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"
            else -> "STATE_$newState"
        }

        enum class ManualScanEntryAction {
            START_FRESH_MANUAL_SCAN,
            RESTART_AS_MANUAL_WITH_TIMEOUT,
            KEEP_RUNNING_MANUAL_SCAN
        }

        fun resolveManualScanEntryAction(
            isCurrentlyScanning: Boolean,
            isPassiveSessionDiscovery: Boolean
        ): ManualScanEntryAction = when {
            !isCurrentlyScanning -> ManualScanEntryAction.START_FRESH_MANUAL_SCAN
            isPassiveSessionDiscovery -> ManualScanEntryAction.RESTART_AS_MANUAL_WITH_TIMEOUT
            else -> ManualScanEntryAction.KEEP_RUNNING_MANUAL_SCAN
        }

        fun hasActiveOrExternalInFlightConnect(
            hasUnidenInFlightGatt: Boolean,
            isExternalAdapterConnecting: Boolean
        ): Boolean = hasUnidenInFlightGatt || isExternalAdapterConnecting
    }

    private data class PendingTxCommand(
        val characteristic: BluetoothGattCharacteristic?,
        val frame: ByteArray,
        val label: String
    )

    private val gattLifecycleLock = Any()
    @Volatile
    private var gatt: BluetoothGatt? = null
    @Volatile
    private var isConnectingGatt: Boolean = false
    @Volatile
    private var isGattHandshakeActive: Boolean = false
    @Volatile
    private var connectingDeviceAddress: String? = null
    private var commandCharacteristic: BluetoothGattCharacteristic? = null
    private var allWritableVendorCharacteristics: List<BluetoothGattCharacteristic> = emptyList()
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var activeProfileLabel: String = "Uniden B6xx"
    private var targetDevice: BluetoothDevice? = null
    private var reconnectJob: Job? = null
    private var scanTimeoutJob: Job? = null
    private var txTimeoutJob: Job? = null
    private var txStaggerJob: Job? = null
    @Volatile
    private var lastR8wTxWriteAtMs: Long = 0L
    private var cccdTimeoutJob: Job? = null
    private var mtuTimeoutJob: Job? = null
    private var reconnectAttempt: Int = 0
    private var manualDisconnect = false
    private var isScanning = false
    private var isPassiveSessionDiscovery = false
    private var scanCode1RecoveryJob: Job? = null
    @Volatile
    private var scanAlreadyStartedRecoveryAttempted: Boolean = false
    private var lastManualScanDurationMs: Long = DEFAULT_SCAN_DURATION_MS
    private var lastManualScanPreferredAddress: String = ""
    private var sessionDiscoveryDeadlineJob: Job? = null
    private var sessionDiscoveryRetryJob: Job? = null
    private var passiveDiscoveryRetryCount: Int = 0
    private var lastPassivePreferredAddress: String = ""
    private var lastPassiveDurationMs: Long = SESSION_DISCOVERY_SCAN_MS
    private var passiveFastPathAttemptedThisWindow: Boolean = false
    private var passiveScanAttemptedThisWindow: Boolean = false
    @Volatile
    private var wasDetectorConnectedThisSession = false
    private var packetCounter = 0L
    @Volatile
    private var lastRssiDbm: Int? = null
    @Volatile
    private var lastRssiPollAtMs: Long = 0L
    @Volatile
    private var lastRssiLoggedAtMs: Long = 0L
    @Volatile
    private var lastDisconnectReason: String = "none"
    @Volatile
    private var disconnectEventLoggedForSession: Boolean = false
    private val r8wGpsColdLockFilter = UnidenPacketParser.R8wGpsColdLockFilter()
    private val screenOffReceiverLock = Any()
    @Volatile
    private var screenOffReceiverRegistered: Boolean = false
    @Volatile
    private var activeScanIsUnfiltered: Boolean = false

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_OFF) return
            handleScreenOffDuringScan()
        }
    }

    init {
        BlePacketLogger.init(context)
    }

    private fun isScreenInteractive(): Boolean {
        return runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        }.getOrDefault(true)
    }

    private fun ensureScreenOffReceiverRegistered() {
        synchronized(screenOffReceiverLock) {
            if (screenOffReceiverRegistered) return
            val appCtx = context.applicationContext ?: context
            runCatching {
                ContextCompat.registerReceiver(
                    appCtx,
                    screenOffReceiver,
                    IntentFilter(Intent.ACTION_SCREEN_OFF),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                screenOffReceiverRegistered = true
            }
        }
    }

    private fun unregisterScreenOffReceiver() {
        synchronized(screenOffReceiverLock) {
            if (!screenOffReceiverRegistered) return
            val appCtx = context.applicationContext ?: context
            runCatching { appCtx.unregisterReceiver(screenOffReceiver) }
            screenOffReceiverRegistered = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScreenOffDuringScan() {
        if (!shouldRestartScanOnScreenOff(
                isScanning = isScanning,
                isActiveScanUnfiltered = activeScanIsUnfiltered,
                isManualDisconnect = manualDisconnect
            )
        ) {
            return
        }
        if (!hasBluetoothPermissions() || bluetoothAdapter?.isEnabled != true) {
            activeScanIsUnfiltered = false
            unregisterScreenOffReceiver()
            return
        }
        val currentState = RadarAppState.unidenConnectionState.value
        if (currentState is UnidenConnectionState.Connected &&
            (gatt != null || isExternalAdapterConnected?.invoke() == true)
        ) {
            activeScanIsUnfiltered = false
            unregisterScreenOffReceiver()
            return
        }
        val wasPassive = isPassiveSessionDiscovery
        RadarAppState.appendLog(
            "R8 BLE",
            "Screen turned OFF during unfiltered BLE scan — restarting scan with hardware filters"
        )
        activeScanIsUnfiltered = false
        unregisterScreenOffReceiver()
        if (wasPassive) {
            val bonded = if (currentSelectedAdapterType() == AdapterType.V1_GEN2) {
                emptySet()
            } else {
                runCatching { bluetoothAdapter?.bondedDevices.orEmpty() }
                    .getOrElse { emptySet() }
            }
            startFilteredPassiveBleScan(
                effectivePreferred = lastPassivePreferredAddress,
                bondedDevices = bonded,
                durationMs = lastPassiveDurationMs,
                isCode1Recovery = false,
                forceHardwareFilters = true
            )
        } else {
            startBleScanInternal(
                durationMs = lastManualScanDurationMs,
                isCode1Recovery = false,
                preferredAddressOverride = lastManualScanPreferredAddress,
                forceHardwareFilters = true
            )
        }
    }

    private val discoveredDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val discoveredServiceUuids = ConcurrentHashMap<String, List<UUID>>()
    private val scannedEntries = ConcurrentHashMap<String, ScannedBleDevice>()

    /**
     * Pre-GATT routing interceptor invoked before opening Uniden GATT characteristics.
     * Returns `true` when [RadarAdapterCoordinator] routes the target peripheral to a non-Uniden
     * adapter (e.g. [V1Gen2Adapter]) so Uniden GATT is never opened on a V1 device.
     */
    var onExternalAdapterDeviceSelected: ((device: BluetoothDevice, deviceName: String, serviceUuids: List<UUID>, passiveDiscovery: Boolean) -> Boolean)? = null

    /**
     * Returns `true` when a non-Uniden adapter (e.g. [V1Gen2Adapter]) currently holds an active
     * detector connection, preventing passive discovery scans from interrupting it.
     */
    var isExternalAdapterConnected: (() -> Boolean)? = null

    /**
     * Returns `true` when a non-Uniden adapter (e.g. [V1Gen2Adapter]) currently has an in-flight
     * GATT connect/handshake, preventing passive discovery scans from interrupting it.
     */
    @Volatile
    var isExternalAdapterConnecting: (() -> Boolean)? = null

    /**
     * Supplies the user's selected [AdapterType] (`AUTO`, `UNIDEN`, `V1_GEN2`) from
     * [RadarAdapterCoordinator], falling back to [DetectorAdapterPrefs.getAdapterType] when unbound.
     */
    var selectedAdapterTypeProvider: (() -> AdapterType)? = null

    /**
     * Optional hook invoked specifically when `5987B4EF` reports a laser jammer mode transition:
     * `4=1` -> `(LaserJammerState.RECEIVE_ONLY, false)` or RX-only physical button `3=1` -> `(null, true)`.
     */
    var onLaserJammerModeReport: ((jammerMode: LaserJammerState?, isHardwareRearmed: Boolean) -> Unit)? = null

    internal fun currentSelectedAdapterType(): AdapterType =
        selectedAdapterTypeProvider?.invoke() ?: DetectorAdapterPrefs.getAdapterType(context)

    private fun isV1Peripheral(deviceName: String?, serviceUuids: List<UUID>): Boolean {
        return DetectorBleUuidRegistry.matchesAdapterType(
            adapterType = AdapterType.V1_GEN2,
            deviceName = deviceName,
            serviceUuids = serviceUuids
        )
    }

    private fun isUnidenPeripheral(deviceName: String?, serviceUuids: List<UUID>): Boolean {
        return isLikelyUnidenName(deviceName) ||
            DetectorBleUuidRegistry.matchesAdapterType(
                adapterType = AdapterType.UNIDEN,
                deviceName = deviceName,
                serviceUuids = serviceUuids
            )
    }

    private fun resolveEffectivePreferredAddress(
        preferredAddress: String,
        selectedAdapterType: AdapterType
    ): String {
        val settings = RadarAppState.settings.value
        val savedMac = settings.preferredR8Address.trim()
        val candidate = preferredAddress.trim().ifBlank { savedMac }
        if (candidate.isBlank()) return ""
        val savedUuid = settings.lastPairedBleUuid
            .ifBlank { DetectorAdapterPrefs.getLastPairedBleUuid(context) }
        val savedIsV1Uuid = savedUuid.equals(V1Gen2Adapter.ESP_SERVICE_UUID.toString(), ignoreCase = true)
        val candidateIsSavedMac = savedMac.isNotBlank() && candidate.equals(savedMac, ignoreCase = true)
        return when (selectedAdapterType) {
            AdapterType.UNIDEN -> if (candidateIsSavedMac && savedIsV1Uuid) "" else candidate
            AdapterType.V1_GEN2 -> if (candidateIsSavedMac && !savedIsV1Uuid) "" else candidate
            AdapterType.AUTO -> candidate
        }
    }

    @SuppressLint("MissingPermission")
    private fun isDeviceAllowedForSelectedAdapter(
        device: BluetoothDevice,
        deviceName: String? = null,
        serviceUuids: List<UUID> = emptyList(),
        selectedAdapterType: AdapterType = currentSelectedAdapterType()
    ): Boolean {
        val resolvedName = deviceName?.takeIf { it.isNotBlank() }
            ?: runCatching { device.name }.getOrNull().orEmpty()
        val combinedUuids = if (serviceUuids.isNotEmpty()) {
            (discoveredServiceUuids[device.address].orEmpty() + serviceUuids).distinct()
        } else {
            discoveredServiceUuids[device.address].orEmpty()
        }
        val matchesV1 = isV1Peripheral(resolvedName, combinedUuids)
        val matchesUniden = isUnidenPeripheral(resolvedName, combinedUuids)
        return when (selectedAdapterType) {
            AdapterType.UNIDEN -> !matchesV1
            AdapterType.V1_GEN2 -> !matchesUniden
            AdapterType.AUTO -> true
        }
    }

    @SuppressLint("MissingPermission")
    private fun matchesBondedOrConnectedFallback(
        device: BluetoothDevice,
        selectedAdapterType: AdapterType
    ): Boolean {
        val name = runCatching { device.name }.getOrNull().orEmpty()
        val uuids = discoveredServiceUuids[device.address].orEmpty()
        val matchesV1 = isV1Peripheral(name, uuids)
        val matchesUniden = isUnidenPeripheral(name, uuids)
        return when (selectedAdapterType) {
            AdapterType.UNIDEN -> {
                if (matchesV1 || !matchesUniden) return false
                if (name.isBlank()) true
                else matchesUnidenModelForBondedFallback(
                    deviceName = name,
                    selectedModel = RadarAppState.settings.value.unidenDetectorModel
                )
            }
            AdapterType.V1_GEN2 -> matchesV1 && !matchesUniden
            AdapterType.AUTO -> matchesUniden || matchesV1
        }
    }

    fun getDiscoveredServiceUuids(address: String): List<UUID> =
        discoveredServiceUuids[address].orEmpty()

    fun getScannedDeviceName(address: String): String? =
        scannedEntries[address]?.name
    private val pendingCccdQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private val pendingTxQueue = ArrayDeque<PendingTxCommand>()
    private var descriptorWriteInFlight = false
    private var cccdSequenceId: Long = 0L
    private var txWriteInFlight = false
    private var txSequenceId: Long = 0L
    private var mtuRequested = false
    @Volatile
    private var cccdCompleted = false
    @Volatile
    private var mtuCompleted = false
    @Volatile
    private var isGattReady = false

    private val bluetoothManager: BluetoothManager?
        get() = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val bleScanner: BluetoothLeScanner?
        get() = bluetoothAdapter?.bluetoothLeScanner

    private val bogeyFrameListener: (List<Bogey>) -> Unit = { bogeys ->
        if (onBogeyFrameReceived == null) {
            RadarAppState.updateActiveNormalizedBogeys(bogeys)
        } else {
            onBogeyFrameReceived.invoke(bogeys)
        }
    }

    private var externalAdapterStateListener: ((DetectorAdapterState) -> Unit)? = null

    private val internalAdapterStateListener: (DetectorAdapterState) -> Unit = { adapterState ->
        RadarAppState.updateDetectorAdapterState(adapterState)
        externalAdapterStateListener?.invoke(adapterState)
    }

    val unidenAdapter: UnidenAdapter = UnidenAdapter(
        context = context,
        scope = scope,
        bleCommandTransport = { frames, label ->
            enqueueCommandFrames(frames, label)
        },
        onConnectRequested = {
            val selectedAdapterType = currentSelectedAdapterType()
            if (selectedAdapterType != AdapterType.V1_GEN2) {
                val preferred = resolveEffectivePreferredAddress(
                    preferredAddress = RadarAppState.settings.value.preferredR8Address,
                    selectedAdapterType = selectedAdapterType
                )
                val rssiStr = lastRssiDbm?.let { "${it}dBm" } ?: "N/A"
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "RECONNECT_ATTEMPT",
                    detail = "source=watchdog_adapter, attempt=$reconnectAttempt, backoffDelayMs=0, isInteractive=${isScreenInteractive()}, rssi=$rssiStr, target=${preferred.ifBlank { targetDevice?.address ?: "scan" }}",
                    characteristicLabel = "RECON",
                    flushImmediately = true
                )
                autoConnectPreferredOrR8(preferred, scanIfUnpaired = true)
            }
        },
        onDisconnectRequested = {
            closeGattOnly()
        },
        onLegacyAlertReceived = { alert ->
            if (onBogeyFrameReceived == null) {
                onAlertReceived(alert)
            }
        },
        onMuteStateUpdated = { muted ->
            onMuteStateUpdated(muted)
        },
        onR8SpeedTelemetry = { speedMph, limitMph ->
            onR8SpeedTelemetry(speedMph, limitMph)
        },
        onR8AltitudeTelemetry = { altMeters ->
            onR8AltitudeTelemetry(altMeters)
        },
        onWatchdogStale = { msSinceRaw, msSinceParsed ->
            val parsedLabel = if (msSinceParsed >= 0L) "${msSinceParsed}ms" else "never"
            val rssiStr = lastRssiDbm?.let { "${it}dBm" } ?: "N/A"
            lastDisconnectReason = "watchdog_stale"
            BlePacketLogger.logDiagnosticEvent(
                eventType = "WATCHDOG_STALE_TRIGGERED",
                detail = "sinceLastRawNotify=${msSinceRaw}ms, sinceLastParsedFrame=$parsedLabel, rssi=$rssiStr, isInteractive=${isScreenInteractive()}, packetCounter=$packetCounter",
                characteristicLabel = "WDOG",
                flushImmediately = true
            )
            runCatching { gatt?.readRemoteRssi() }
            BlePacketLogger.flushToDiskNow()
        }
    ).also { adapter ->
        adapter.onBogeyFrame(bogeyFrameListener)
        adapter.onStateChange(internalAdapterStateListener)
    }

    fun bindAdapterStateListener(listener: ((DetectorAdapterState) -> Unit)?) {
        externalAdapterStateListener = listener
        rebindCanonicalAdapterListeners()
    }

    fun rebindCanonicalAdapterListeners() {
        unidenAdapter.clearListeners()
        unidenAdapter.onBogeyFrame(bogeyFrameListener)
        unidenAdapter.onStateChange(internalAdapterStateListener)
    }

    fun hasBluetoothPermissions(): Boolean = hasBluetoothPermissions(context)

    fun refreshPairedDevices(): List<PairedBtDevice> = refreshPairedDevices(context)

    fun isCommandChannelReady(): Boolean = gatt != null && commandCharacteristic != null && isGattReady

    fun isGattHandshakeReady(): Boolean = isGattReady

    fun wasDetectorConnectedThisSession(): Boolean = resolveEffectiveWasConnected()

    private fun resolveEffectiveWasConnected(): Boolean {
        val connected = wasDetectorConnectedThisSession ||
            packetCounter > 0L ||
            unidenAdapter.validPacketCount > 0L ||
            isGattReady
        if (connected && !wasDetectorConnectedThisSession) {
            wasDetectorConnectedThisSession = true
            RadarAppState.setWasDetectorConnectedThisSession(true)
        }
        return connected
    }

    /**
     * Runs a bounded 6-second passive BLE discovery window at drive/session startup or when the
     * user taps the manual "Scan for Detector" chip.
     *
     * - If an Uniden R8 connects via BLE GATT, transitions cleanly to [DetectorSessionMode.R8_ACTIVE].
     * - If no detector is found within [durationMs] (or if Bluetooth is off / unpermitted), stops
     *   scanning and transitions silently to [DetectorSessionMode.STANDALONE_GPS] ("NO DETECTOR /
     *   GPS ONLY") with zero error states, zero warning banners, and zero background reconnect loops.
     */
    @SuppressLint("MissingPermission")
    fun startSessionDiscoveryScan(
        preferredAddress: String = "",
        durationMs: Long = SESSION_DISCOVERY_SCAN_MS,
        resetSessionConnectedFlag: Boolean = false
    ) {
        startSessionDiscoveryScanInternal(
            preferredAddress = preferredAddress,
            durationMs = durationMs,
            resetSessionConnectedFlag = resetSessionConnectedFlag,
            isRetry = false
        )
    }

    @SuppressLint("MissingPermission")
    private fun startSessionDiscoveryScanInternal(
        preferredAddress: String,
        durationMs: Long,
        resetSessionConnectedFlag: Boolean,
        isRetry: Boolean
    ) {
        val currentState = RadarAppState.unidenConnectionState.value
        val externalConnected = isExternalAdapterConnected?.invoke() == true
        val hasActiveConnectedGatt = synchronized(gattLifecycleLock) {
            (currentState is UnidenConnectionState.Connected && gatt != null) || externalConnected
        }
        if (hasActiveConnectedGatt) {
            sessionDiscoveryRetryJob?.cancel()
            sessionDiscoveryRetryJob = null
            passiveDiscoveryRetryCount = 0
            if (gatt != null) {
                wasDetectorConnectedThisSession = true
                RadarAppState.setWasDetectorConnectedThisSession(true)
            }
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
            return
        }

        // Startup GATT deduplication: never tear down or overlap an in-flight connectGatt()
        // handshake (covering connectGatt -> discoverServices -> CCCD -> MTU -> ready) or
        // an already-running passive scan when ForegroundService.onStartCommand and Android Auto
        // bind fire back-to-back.
        val hasUnidenInFlightGatt = synchronized(gattLifecycleLock) {
            gatt != null && (
                isConnectingGatt ||
                    isGattHandshakeActive ||
                    isGattReady ||
                    currentState is UnidenConnectionState.Connecting
                )
        }
        val externalConnecting = isExternalAdapterConnecting?.invoke() == true
        if (hasActiveOrExternalInFlightConnect(hasUnidenInFlightGatt, externalConnecting)) {
            val detail = if (externalConnecting && !hasUnidenInFlightGatt) {
                "external adapter handshake already active"
            } else {
                "GATT handshake already active (${connectingDeviceAddress ?: targetDevice?.address ?: "--"})"
            }
            RadarAppState.appendLog(
                "R8 BLE",
                "Startup discovery deduplicated — $detail"
            )
            return
        }
        if (isPassiveSessionDiscovery && isScanning && !isRetry) {
            RadarAppState.appendLog(
                "R8 BLE",
                "Startup discovery deduplicated — passive BLE scan already running"
            )
            return
        }

        if (resetSessionConnectedFlag && !resolveEffectiveWasConnected()) {
            wasDetectorConnectedThisSession = false
            RadarAppState.setWasDetectorConnectedThisSession(false)
        }

        reconnectJob?.cancel()
        reconnectJob = null
        sessionDiscoveryDeadlineJob?.cancel()
        sessionDiscoveryDeadlineJob = null
        sessionDiscoveryRetryJob?.cancel()
        sessionDiscoveryRetryJob = null
        manualDisconnect = false
        if (!isRetry) {
            passiveDiscoveryRetryCount = 0
        }

        val selectedAdapterType = currentSelectedAdapterType()
        val effectivePreferred = resolveEffectivePreferredAddress(preferredAddress, selectedAdapterType)
        lastPassivePreferredAddress = effectivePreferred
        lastPassiveDurationMs = durationMs
        passiveFastPathAttemptedThisWindow = false
        passiveScanAttemptedThisWindow = false

        if (!hasBluetoothPermissions()) {
            transitionToStandaloneGps(logReason = "Bluetooth permission not granted; running Standalone GPS mode")
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            transitionToStandaloneGps(logReason = "Bluetooth off; running Standalone GPS mode")
            return
        }

        isPassiveSessionDiscovery = true
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.SCANNING)

        // V1 Gen2 / V1C LE never bonds at OS Bluetooth level — bypass bonded-Uniden /
        // preferred-R8 pre-scan lookups and launch a clean BLE scan immediately.
        if (selectedAdapterType == AdapterType.V1_GEN2) {
            RadarAppState.appendLog(
                "R8 BLE",
                "V1_GEN2 selected — bypassing bonded pre-scan lookups for immediate unbonded V1 BLE scan"
            )
            startFilteredPassiveBleScan(
                effectivePreferred = effectivePreferred,
                bondedDevices = emptySet(),
                durationMs = durationMs
            )
            return
        }

        // 1. Check OS-level already-GATT-connected peripheral first (instant attach without waiting)
        val connectedGattDevices = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrElse { emptyList() }
        val activeGattMatch = if (effectivePreferred.isNotBlank()) {
            connectedGattDevices.firstOrNull { device ->
                device.address.equals(effectivePreferred, ignoreCase = true) &&
                    isDeviceAllowedForSelectedAdapter(device, selectedAdapterType = selectedAdapterType)
            }
        } else {
            connectedGattDevices.firstOrNull { device ->
                matchesBondedOrConnectedFallback(device, selectedAdapterType)
            }
        }
        if (activeGattMatch != null) {
            passiveFastPathAttemptedThisWindow = true
            armSessionDiscoveryDeadline(durationMs)
            RadarAppState.appendLog(
                "R8 BLE",
                "Fast-path attaching active GATT detector (${activeGattMatch.address})"
            )
            connectDevice(activeGattMatch, passiveDiscovery = true)
            return
        }

        // 2. Bonded fast path:
        // - If effectivePreferred is non-blank, strictly prioritize that exact MAC only.
        //   Do NOT silently fall back to a different bonded Uniden (e.g., an R4 when R8 MAC is selected);
        //   fall through to the bounded passive BLE scan instead.
        // - Only fall back to a bonded detector by name when effectivePreferred is blank, filtered by
        //   selectedAdapterType and unidenDetectorModel (R4/R8/R9) when AdapterType.UNIDEN is selected.
        val bondedDevices = runCatching { adapter.bondedDevices.orEmpty() }.getOrElse { emptySet() }
        val fastPathCandidate = if (effectivePreferred.isNotBlank()) {
            bondedDevices.firstOrNull { device ->
                device.address.equals(effectivePreferred, ignoreCase = true) &&
                    isDeviceAllowedForSelectedAdapter(device, selectedAdapterType = selectedAdapterType)
            }
        } else {
            bondedDevices.firstOrNull { device ->
                matchesBondedOrConnectedFallback(device, selectedAdapterType)
            }
        }

        if (fastPathCandidate != null) {
            passiveFastPathAttemptedThisWindow = true
            armSessionDiscoveryDeadline(durationMs)
            val candidateName = runCatching { fastPathCandidate.name }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: "Saved Detector"
            RadarAppState.appendLog(
                "R8 BLE",
                "Fast-path direct GATT connect to $candidateName (${fastPathCandidate.address})"
            )
            connectDevice(fastPathCandidate, passiveDiscovery = true)
            return
        }

        // 3. Hardware-filtered BLE discovery scan (works while screen is off/locked on Android 8.1+ / targetSdk 36)
        startFilteredPassiveBleScan(
            effectivePreferred = effectivePreferred,
            bondedDevices = bondedDevices,
            durationMs = durationMs
        )
    }

    @SuppressLint("MissingPermission")
    private fun startFilteredPassiveBleScan(
        effectivePreferred: String,
        bondedDevices: Set<BluetoothDevice>,
        durationMs: Long,
        isCode1Recovery: Boolean = false,
        forceHardwareFilters: Boolean = false
    ) {
        val scanner = bleScanner
        if (scanner == null) {
            transitionToStandaloneGps(logReason = "BLE scanner unavailable; running Standalone GPS mode")
            return
        }

        if (!isCode1Recovery) {
            scanAlreadyStartedRecoveryAttempted = false
            scanCode1RecoveryJob?.cancel()
            scanCode1RecoveryJob = null
        }

        if (isScanning) {
            stopBleScanInternal(
                updateStandaloneIfIdle = false,
                cancelRecoveryRetry = !isCode1Recovery
            )
        }

        passiveScanAttemptedThisWindow = true
        scannedEntries.clear()
        RadarAppState.updateScannedBleDevices(emptyList())

        val selectedAdapterType = currentSelectedAdapterType()
        val bondedCandidateAddresses = if (effectivePreferred.isNotBlank()) {
            bondedDevices
                .filter { device ->
                    device.address.equals(effectivePreferred, ignoreCase = true) &&
                        isDeviceAllowedForSelectedAdapter(device, selectedAdapterType = selectedAdapterType)
                }
                .mapNotNull { it.address }
                .toSet()
        } else {
            bondedDevices
                .filter { device -> matchesBondedOrConnectedFallback(device, selectedAdapterType) }
                .mapNotNull { it.address }
                .toSet()
        }
        val filters = resolveScanFiltersForMode(
            isPassive = true,
            isScreenInteractive = if (forceHardwareFilters) false else isScreenInteractive(),
            preferredAddress = effectivePreferred,
            bondedDetectorAddresses = bondedCandidateAddresses,
            adapterType = selectedAdapterType
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        runCatching {
            val activeFilters: List<ScanFilter>? = filters.ifEmpty { null }
            runCatching { bleScanner?.stopScan(leScanCallback) }
            scanner.startScan(activeFilters, settings, leScanCallback)
            isScanning = true
            activeScanIsUnfiltered = activeFilters == null
            if (activeScanIsUnfiltered) {
                ensureScreenOffReceiverRegistered()
            } else {
                unregisterScreenOffReceiver()
            }
            RadarAppState.updateScanningBle(true)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Scanning)
            val filterSummary = if (filters.isEmpty()) {
                "unfiltered pairing-mode"
            } else {
                "${filters.size} HW filters"
            }
            RadarAppState.appendLog(
                "R8 BLE",
                "Passive detector discovery started (${durationMs / 1000}s window, $filterSummary)"
            )
            armSessionDiscoveryDeadline(durationMs)
        }.onFailure { err ->
            activeScanIsUnfiltered = false
            unregisterScreenOffReceiver()
            Log.w(TAG, "Passive session BLE scan unavailable: ${err.message}")
            transitionToStandaloneGps(logReason = "Passive BLE scan unavailable; running Standalone GPS mode")
            scheduleColdStartRetryIfConfigured()
        }
    }

    @SuppressLint("MissingPermission")
    private fun hasConfiguredOrBondedDetector(preferredAddress: String): Boolean {
        val selectedAdapterType = currentSelectedAdapterType()
        val effectivePreferred = resolveEffectivePreferredAddress(preferredAddress, selectedAdapterType)
        if (effectivePreferred.isNotBlank()) return true
        if (selectedAdapterType == AdapterType.V1_GEN2) return false
        if (!hasBluetoothPermissions()) return false
        val bonded = runCatching { bluetoothAdapter?.bondedDevices.orEmpty() }.getOrElse { emptySet() }
        return bonded.any { matchesBondedOrConnectedFallback(it, selectedAdapterType) }
    }

    private fun scheduleColdStartRetryIfConfigured() {
        if (manualDisconnect || wasDetectorConnectedThisSession) return
        if (!hasBluetoothPermissions() || bluetoothAdapter?.isEnabled != true) return
        if (!hasConfiguredOrBondedDetector(lastPassivePreferredAddress)) return
        if (passiveDiscoveryRetryCount >= MAX_COLD_START_DISCOVERY_RETRIES) {
            RadarAppState.appendLog(
                "R8 BLE",
                "Configured detector not found after $MAX_COLD_START_DISCOVERY_RETRIES cold-start retries — staying in Standalone GPS"
            )
            return
        }
        val attemptIndex = passiveDiscoveryRetryCount
        val delayMs = COLD_START_RETRY_DELAYS_MS[attemptIndex.coerceIn(0, COLD_START_RETRY_DELAYS_MS.lastIndex)]
        passiveDiscoveryRetryCount += 1
        sessionDiscoveryRetryJob?.cancel()
        RadarAppState.appendLog(
            "R8 BLE",
            "Configured detector missed ${lastPassiveDurationMs / 1000}s window — scheduling retry #$passiveDiscoveryRetryCount in ${delayMs / 1000}s"
        )
        sessionDiscoveryRetryJob = scope.launch {
            delay(delayMs)
            if (manualDisconnect || wasDetectorConnectedThisSession) return@launch
            if (RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected &&
                (gatt != null || isExternalAdapterConnected?.invoke() == true)
            ) {
                return@launch
            }
            if (!hasBluetoothPermissions() || bluetoothAdapter?.isEnabled != true) return@launch
            startSessionDiscoveryScanInternal(
                preferredAddress = lastPassivePreferredAddress,
                durationMs = lastPassiveDurationMs,
                resetSessionConnectedFlag = false,
                isRetry = true
            )
        }
    }

    private fun armSessionDiscoveryDeadline(durationMs: Long) {
        sessionDiscoveryDeadlineJob?.cancel()
        sessionDiscoveryDeadlineJob = scope.launch {
            delay(durationMs)
            completeSessionDiscoveryTimeout()
        }
    }

    internal fun completeSessionDiscoveryTimeout() {
        sessionDiscoveryDeadlineJob?.cancel()
        sessionDiscoveryDeadlineJob = null
        if (!isPassiveSessionDiscovery) return
        if (RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected &&
            (gatt != null || isExternalAdapterConnected?.invoke() == true)
        ) {
            isPassiveSessionDiscovery = false
            sessionDiscoveryRetryJob?.cancel()
            sessionDiscoveryRetryJob = null
            passiveDiscoveryRetryCount = 0
            return
        }
        stopBleScanInternal(updateStandaloneIfIdle = false)
        // Cleanly tear down any unfinished passive GATT handshake without firing disconnect errors
        if (gatt != null && RadarAppState.unidenConnectionState.value !is UnidenConnectionState.Connected) {
            closeGattOnly()
        }
        targetDevice = null
        transitionToStandaloneGps(logReason = "No radar detector found within 6s — Standalone GPS mode active")
        scheduleColdStartRetryIfConfigured()
    }

    private fun transitionToStandaloneGps(logReason: String) {
        isPassiveSessionDiscovery = false
        sessionDiscoveryDeadlineJob?.cancel()
        sessionDiscoveryDeadlineJob = null
        scanCode1RecoveryJob?.cancel()
        scanCode1RecoveryJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        isScanning = false
        activeScanIsUnfiltered = false
        unregisterScreenOffReceiver()
        RadarAppState.updateScanningBle(false)
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        r8wGpsColdLockFilter.reset()
        RadarAppState.updateDetectorGpsPois(emptyList())
        RadarAppState.updateDetectorGpsLocked(null)
        RadarAppState.updateDetectorHardwareMuteReason(null)
        RadarAppState.appendLog("R8 BLE", logReason)
    }

    @SuppressLint("MissingPermission")
    fun startBleScan(durationMs: Long = DEFAULT_SCAN_DURATION_MS) {
        startBleScanInternal(
            durationMs = durationMs,
            isCode1Recovery = false,
            preferredAddressOverride = "",
            forceHardwareFilters = false
        )
    }

    @SuppressLint("MissingPermission")
    private fun startBleScanInternal(
        durationMs: Long,
        isCode1Recovery: Boolean,
        preferredAddressOverride: String = "",
        forceHardwareFilters: Boolean = false
    ) {
        val entryAction = resolveManualScanEntryAction(isScanning, isPassiveSessionDiscovery)
        if (entryAction == ManualScanEntryAction.KEEP_RUNNING_MANUAL_SCAN && !forceHardwareFilters) {
            return
        }
        isPassiveSessionDiscovery = false
        sessionDiscoveryDeadlineJob?.cancel()
        sessionDiscoveryDeadlineJob = null
        sessionDiscoveryRetryJob?.cancel()
        sessionDiscoveryRetryJob = null
        passiveDiscoveryRetryCount = 0
        if (!isCode1Recovery) {
            scanAlreadyStartedRecoveryAttempted = false
            scanCode1RecoveryJob?.cancel()
            scanCode1RecoveryJob = null
            lastManualScanDurationMs = durationMs
            lastManualScanPreferredAddress = preferredAddressOverride
        }
        if (entryAction == ManualScanEntryAction.RESTART_AS_MANUAL_WITH_TIMEOUT ||
            (forceHardwareFilters && isScanning)
        ) {
            stopBleScanInternal(
                updateStandaloneIfIdle = false,
                cancelRecoveryRetry = !isCode1Recovery
            )
        }
        if (!hasBluetoothPermissions()) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired("Grant Bluetooth Scan & Connect permissions first.")
            )
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Error("Enable Bluetooth to scan for your radar detector.")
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

        scannedEntries.clear()
        RadarAppState.updateScannedBleDevices(emptyList())

        val selectedAdapterType = currentSelectedAdapterType()
        val preferred = resolveEffectivePreferredAddress(preferredAddressOverride, selectedAdapterType)
        val bondedCandidateAddresses = if (selectedAdapterType == AdapterType.V1_GEN2) {
            emptySet()
        } else {
            runCatching { adapter.bondedDevices.orEmpty() }
                .getOrElse { emptySet() }
                .filter { device ->
                    if (preferred.isNotBlank()) {
                        device.address.equals(preferred, ignoreCase = true) &&
                            isDeviceAllowedForSelectedAdapter(device, selectedAdapterType = selectedAdapterType)
                    } else {
                        matchesBondedOrConnectedFallback(device, selectedAdapterType)
                    }
                }
                .mapNotNull { it.address }
                .toSet()
        }
        val filters = resolveScanFiltersForMode(
            isPassive = false,
            isScreenInteractive = if (forceHardwareFilters) false else isScreenInteractive(),
            preferredAddress = preferred,
            bondedDetectorAddresses = bondedCandidateAddresses,
            adapterType = selectedAdapterType
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        runCatching {
            val activeFilters: List<ScanFilter>? = filters.ifEmpty { null }
            runCatching { bleScanner?.stopScan(leScanCallback) }
            scanner.startScan(activeFilters, settings, leScanCallback)
            isScanning = true
            activeScanIsUnfiltered = activeFilters == null
            if (activeScanIsUnfiltered) {
                ensureScreenOffReceiverRegistered()
            } else {
                unregisterScreenOffReceiver()
            }
            RadarAppState.updateScanningBle(true)
            if (RadarAppState.unidenConnectionState.value is UnidenConnectionState.Disconnected ||
                RadarAppState.unidenConnectionState.value is UnidenConnectionState.PairingRequired
            ) {
                RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Scanning)
            }
            val filterSummary = if (filters.isEmpty()) {
                "unfiltered pairing-mode"
            } else {
                "${filters.size} HW filters"
            }
            RadarAppState.appendLog(
                "R8 BLE",
                "Started BLE scan for radar detector (${durationMs / 1000}s, $filterSummary)"
            )

            scanTimeoutJob?.cancel()
            scanTimeoutJob = scope.launch {
                delay(durationMs)
                stopBleScan()
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to start BLE scan", err)
            isScanning = false
            activeScanIsUnfiltered = false
            unregisterScreenOffReceiver()
            RadarAppState.updateScanningBle(false)
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Error("BLE scan failed: ${err.localizedMessage ?: "unknown error"}")
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun stopBleScan() {
        stopBleScanInternal(updateStandaloneIfIdle = true)
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScanInternal(
        updateStandaloneIfIdle: Boolean,
        cancelRecoveryRetry: Boolean = true
    ) {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        if (cancelRecoveryRetry) {
            scanCode1RecoveryJob?.cancel()
            scanCode1RecoveryJob = null
        }
        // Always invoke stopScan even if local isScanning == false so stale Android BLE
        // scanner registrations (which cause SCAN_FAILED_ALREADY_STARTED / code 1) are cleared.
        runCatching { bleScanner?.stopScan(leScanCallback) }
        val wasScanning = isScanning
        isScanning = false
        activeScanIsUnfiltered = false
        unregisterScreenOffReceiver()
        RadarAppState.updateScanningBle(false)
        if (updateStandaloneIfIdle && RadarAppState.unidenConnectionState.value is UnidenConnectionState.Scanning) {
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        }
        if (wasScanning) {
            RadarAppState.appendLog("R8 BLE", "Stopped BLE scan (${scannedEntries.size} devices found)")
        }
    }

    private val leScanCallback: ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            processScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { processScanResult(it) }
        }

        @SuppressLint("MissingPermission")
        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BLE scan failed with code=$errorCode")
            scanTimeoutJob?.cancel()
            scanTimeoutJob = null
            runCatching { bleScanner?.stopScan(leScanCallback) }
            isScanning = false
            activeScanIsUnfiltered = false
            unregisterScreenOffReceiver()
            RadarAppState.updateScanningBle(false)
            if (errorCode == ScanCallback.SCAN_FAILED_ALREADY_STARTED &&
                !scanAlreadyStartedRecoveryAttempted &&
                !manualDisconnect
            ) {
                scanAlreadyStartedRecoveryAttempted = true
                val retryPassive = isPassiveSessionDiscovery
                val retryDurationMs = if (retryPassive) lastPassiveDurationMs else lastManualScanDurationMs
                RadarAppState.appendLog(
                    "R8 BLE",
                    "BLE scan failed (code 1: ALREADY_STARTED) — stopping stale scanner and retrying once in ${SCAN_CODE1_RECOVERY_DELAY_MS}ms"
                )
                scanCode1RecoveryJob?.cancel()
                scanCode1RecoveryJob = scope.launch {
                    delay(SCAN_CODE1_RECOVERY_DELAY_MS)
                    if (manualDisconnect) return@launch
                    if (!hasBluetoothPermissions() || bluetoothAdapter?.isEnabled != true) return@launch
                    val currentState = RadarAppState.unidenConnectionState.value
                    if (currentState is UnidenConnectionState.Connected &&
                        (gatt != null || isExternalAdapterConnected?.invoke() == true)
                    ) {
                        return@launch
                    }
                    if (retryPassive) {
                        val bonded = if (currentSelectedAdapterType() == AdapterType.V1_GEN2) {
                            emptySet()
                        } else {
                            runCatching { bluetoothAdapter?.bondedDevices.orEmpty() }
                                .getOrElse { emptySet() }
                        }
                        isPassiveSessionDiscovery = true
                        startFilteredPassiveBleScan(
                            effectivePreferred = lastPassivePreferredAddress,
                            bondedDevices = bonded,
                            durationMs = retryDurationMs,
                            isCode1Recovery = true
                        )
                    } else {
                        startBleScanInternal(
                            durationMs = retryDurationMs,
                            isCode1Recovery = true,
                            preferredAddressOverride = lastManualScanPreferredAddress
                        )
                    }
                }
                return
            }
            if (isPassiveSessionDiscovery && !wasDetectorConnectedThisSession) {
                transitionToStandaloneGps(logReason = "Passive BLE scan failed (code $errorCode) — Standalone GPS mode")
                scheduleColdStartRetryIfConfigured()
            } else {
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Error("BLE scan failed (code $errorCode)")
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun processScanResult(result: ScanResult) {
        val device = result.device ?: return
        val address = device.address ?: return
        val recordName = result.scanRecord?.deviceName?.trim()?.takeIf { it.isNotBlank() }
        val cachedDeviceName = runCatching { device.name }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
        val previousEntryName = scannedEntries[address]?.name?.trim()?.takeIf {
            it.isNotBlank() && it != "Radar Detector" && it != "Valentine One V1 Gen2"
        }
        val deviceName = recordName ?: cachedDeviceName ?: previousEntryName ?: ""

        val packetUuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
        val candidateServiceUuids = if (packetUuids.isNotEmpty()) {
            (discoveredServiceUuids[address].orEmpty() + packetUuids).distinct()
        } else {
            discoveredServiceUuids[address].orEmpty()
        }
        val isConnectable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            result.isConnectable
        } else {
            true
        }
        val selectedAdapterType = currentSelectedAdapterType()
        val matchesUniden = isLikelyUnidenName(deviceName) ||
            (cachedDeviceName != null && cachedDeviceName != deviceName && isLikelyUnidenName(cachedDeviceName)) ||
            DetectorBleUuidRegistry.matchesAdapterType(AdapterType.UNIDEN, deviceName, candidateServiceUuids)
        val looksLikeV1Advert = DetectorBleUuidRegistry.matchesAdapterType(
            AdapterType.V1_GEN2,
            deviceName,
            candidateServiceUuids
        ) || (
            cachedDeviceName != null && cachedDeviceName != deviceName &&
                DetectorBleUuidRegistry.matchesAdapterType(AdapterType.V1_GEN2, cachedDeviceName, candidateServiceUuids)
            )
        val matchesConnectableV1 = V1Gen2Adapter.matchesConnectableScanResult(result) ||
            (
                looksLikeV1Advert && V1Gen2Adapter.matchesConnectableAdvertisement(
                    deviceName = deviceName,
                    serviceUuids = candidateServiceUuids,
                    isConnectable = isConnectable
                )
                )

        // Strict adapter-family isolation during BLE scan handling:
        // - AdapterType.UNIDEN: completely block V1 / ESP-UUID adverts (V1 Gen2 & V1 Gen1 + V1C LE).
        // - AdapterType.V1_GEN2: ignore Uniden-only adverts while preserving bond-free V1G2 / V1C LE discovery.
        if (selectedAdapterType == AdapterType.UNIDEN && looksLikeV1Advert) {
            return
        }
        if (selectedAdapterType == AdapterType.V1_GEN2 && matchesUniden && !matchesConnectableV1) {
            return
        }

        // Filter out non-connectable V1G2/ESP adverts before caching UUIDs, displaying, or auto-attaching.
        if (!matchesUniden && looksLikeV1Advert && !matchesConnectableV1) {
            return
        }

        if (packetUuids.isNotEmpty()) {
            discoveredServiceUuids[address] = candidateServiceUuids
        }
        val likelyKnownDetector = when (selectedAdapterType) {
            AdapterType.UNIDEN -> matchesUniden && !looksLikeV1Advert
            AdapterType.V1_GEN2 -> matchesConnectableV1
            AdapterType.AUTO -> matchesUniden || matchesConnectableV1
        }

        val preferred = resolveEffectivePreferredAddress(
            preferredAddress = if (isPassiveSessionDiscovery) lastPassivePreferredAddress else "",
            selectedAdapterType = selectedAdapterType
        )
        val matchesPreferred = preferred.isNotBlank() &&
            address.equals(preferred, ignoreCase = true) &&
            isDeviceAllowedForSelectedAdapter(
                device = device,
                deviceName = deviceName,
                serviceUuids = candidateServiceUuids,
                selectedAdapterType = selectedAdapterType
            )

        if (isPassiveSessionDiscovery && !likelyKnownDetector && !matchesPreferred) return
        if (deviceName.isBlank() && !likelyKnownDetector && !matchesPreferred) return

        val displayName = deviceName.ifBlank {
            if (matchesConnectableV1) {
                "Valentine One V1 Gen2"
            } else {
                "Radar Detector"
            }
        }
        val isBonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)

        discoveredDevices[address] = device
        scannedEntries[address] = ScannedBleDevice(
            name = displayName,
            address = address,
            rssi = result.rssi,
            likelyUnidenR8 = likelyKnownDetector,
            isBonded = isBonded
        )

        val sorted = scannedEntries.values.sortedWith(
            compareByDescending<ScannedBleDevice> { it.likelyUnidenR8 }
                .thenByDescending { it.isBonded }
                .thenByDescending { it.rssi }
        )
        RadarAppState.updateScannedBleDevices(sorted)

        // Auto-attach only when matching the selected adapter family and honoring explicit preferred MAC
        val currentConn = RadarAppState.unidenConnectionState.value
        val canAutoAttach = if (preferred.isNotBlank()) {
            matchesPreferred
        } else {
            likelyKnownDetector && (
                selectedAdapterType != AdapterType.UNIDEN ||
                    deviceName.isBlank() ||
                    matchesUnidenModelForBondedFallback(
                        deviceName = deviceName,
                        selectedModel = RadarAppState.settings.value.unidenDetectorModel
                    )
                )
        }
        if (!manualDisconnect &&
            (currentConn is UnidenConnectionState.Scanning || currentConn is UnidenConnectionState.PairingRequired) &&
            canAutoAttach
        ) {
            RadarAppState.appendLog("R8 BLE", "Auto-attaching discovered detector: $displayName ($address)")
            connectDevice(device, passiveDiscovery = isPassiveSessionDiscovery)
        }
    }

    @SuppressLint("MissingPermission")
    fun autoConnectPreferredOrR8(preferredAddress: String, scanIfUnpaired: Boolean = true) {
        if (!hasBluetoothPermissions()) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired("Grant Bluetooth permissions to connect to your radar detector.")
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

        val selectedAdapterType = currentSelectedAdapterType()
        val effectivePreferred = resolveEffectivePreferredAddress(preferredAddress, selectedAdapterType)

        // V1 Gen2 / V1C LE never bonds at OS Bluetooth level — bypass bonded-Uniden /
        // preferred-R8 pre-scan lookups and go straight into a clean BLE scan.
        if (selectedAdapterType == AdapterType.V1_GEN2) {
            if (scanIfUnpaired) {
                RadarAppState.appendLog(
                    "R8 BLE",
                    "V1_GEN2 selected — bypassing bonded/preferred pre-scan lookups and starting immediate V1 BLE scan"
                )
                startBleScan()
            } else {
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.PairingRequired(
                        "Tap Scan BLE in Devices to connect your Valentine One."
                    )
                )
            }
            return
        }

        // 1. Check OS-level GATT-connected BLE peripherals and bonded devices.
        // - If effectivePreferred is non-blank, strictly prioritize that exact MAC only;
        //   do NOT silently fall back to a different bonded detector (e.g., R4 when R8 MAC is set).
        // - Only fall back by name when effectivePreferred is blank, model-filtered for AdapterType.UNIDEN.
        val connectedGattDevices = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrElse { emptyList() }
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrElse { emptySet() }
        val pool = (connectedGattDevices + bonded).distinctBy { it.address }

        val match = if (effectivePreferred.isNotBlank()) {
            pool.firstOrNull { device ->
                device.address.equals(effectivePreferred, ignoreCase = true) &&
                    isDeviceAllowedForSelectedAdapter(device, selectedAdapterType = selectedAdapterType)
            } ?: discoveredDevices.values.firstOrNull { device ->
                device.address.equals(effectivePreferred, ignoreCase = true) &&
                    isDeviceAllowedForSelectedAdapter(device, selectedAdapterType = selectedAdapterType)
            }
        } else {
            pool.firstOrNull { device ->
                matchesBondedOrConnectedFallback(device, selectedAdapterType)
            } ?: discoveredDevices.values.firstOrNull { device ->
                val addr = device.address
                scannedEntries[addr]?.likelyUnidenR8 == true &&
                    matchesBondedOrConnectedFallback(device, selectedAdapterType)
            }
        }

        if (match != null) {
            connectDevice(match)
            return
        }

        if (scanIfUnpaired) {
            if (effectivePreferred.isNotBlank()) {
                RadarAppState.appendLog(
                    "R8 BLE",
                    "Preferred detector $effectivePreferred not bonded/connected — starting BLE discovery scan"
                )
            } else {
                RadarAppState.appendLog("R8 BLE", "No matching bonded detector found — starting BLE discovery scan")
            }
            startBleScanInternal(
                durationMs = DEFAULT_SCAN_DURATION_MS,
                isCode1Recovery = false,
                preferredAddressOverride = effectivePreferred,
                forceHardwareFilters = false
            )
        } else {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired(
                    "Pair your radar detector in Android Bluetooth or tap Scan BLE in Devices."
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

    /**
     * Cleanly cancels any passive discovery retry loop, pending scan recovery, and active or
     * pending Uniden GATT handshake aimed at a different detector before connecting to an
     * explicitly selected target address.
     */
    @SuppressLint("MissingPermission")
    fun prepareForExplicitTargetConnect(targetAddress: String) {
        val cleanedTarget = targetAddress.trim()
        isPassiveSessionDiscovery = false
        sessionDiscoveryDeadlineJob?.cancel()
        sessionDiscoveryDeadlineJob = null
        sessionDiscoveryRetryJob?.cancel()
        sessionDiscoveryRetryJob = null
        scanCode1RecoveryJob?.cancel()
        scanCode1RecoveryJob = null
        passiveDiscoveryRetryCount = 0
        if (cleanedTarget.isNotBlank()) {
            lastPassivePreferredAddress = cleanedTarget
        }
        reconnectJob?.cancel()
        reconnectJob = null
        stopBleScanInternal(updateStandaloneIfIdle = false)

        val tornDownDifferentTarget = synchronized(gattLifecycleLock) {
            val currentAddr = connectingDeviceAddress
                ?: targetDevice?.address
                ?: gatt?.device?.address
            val isDifferentTarget = currentAddr != null &&
                (cleanedTarget.isBlank() || !currentAddr.equals(cleanedTarget, ignoreCase = true))
            if (isDifferentTarget || (gatt != null && cleanedTarget.isBlank())) {
                targetDevice = null
                closeGattOnly()
                true
            } else {
                false
            }
        }
        if (tornDownDifferentTarget) {
            unidenAdapter.onGattDisconnected(unexpected = false)
        }
    }

    @SuppressLint("MissingPermission")
    fun connectDevice(device: BluetoothDevice, passiveDiscovery: Boolean = false) {
        if (!hasBluetoothPermissions()) {
            if (passiveDiscovery) {
                transitionToStandaloneGps("Bluetooth permission not granted; Standalone GPS mode")
            } else {
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.PairingRequired("Bluetooth permissions required.")
                )
            }
            return
        }

        val selectedAdapterType = currentSelectedAdapterType()
        val deviceName = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: scannedEntries[device.address]?.name
            ?: "Radar Detector"
        val serviceUuids = discoveredServiceUuids[device.address].orEmpty()
        val matchesV1 = isV1Peripheral(deviceName, serviceUuids)
        val matchesUniden = isUnidenPeripheral(deviceName, serviceUuids)

        if (selectedAdapterType == AdapterType.UNIDEN && matchesV1) {
            RadarAppState.appendLog(
                "R8 BLE",
                "Blocked V1/ESP peripheral $deviceName (${device.address}) — AdapterType.UNIDEN selected"
            )
            return
        }
        if (selectedAdapterType == AdapterType.V1_GEN2 && matchesUniden && !matchesV1) {
            RadarAppState.appendLog(
                "R8 BLE",
                "Blocked Uniden peripheral $deviceName (${device.address}) — AdapterType.V1_GEN2 selected"
            )
            return
        }

        if (!passiveDiscovery) {
            prepareForExplicitTargetConnect(device.address)
        }

        if (onExternalAdapterDeviceSelected?.invoke(device, deviceName, serviceUuids, passiveDiscovery) == true) {
            // Routed to external adapter (e.g. V1Gen2Adapter) or blocked by adapter isolation;
            // never open Uniden GATT on this peripheral.
            cancelDiscoveryAndCloseUnidenGatt()
            return
        }

        synchronized(gattLifecycleLock) {
            val existingGatt = gatt
            val sameTarget = targetDevice?.address.equals(device.address, ignoreCase = true) ||
                connectingDeviceAddress.equals(device.address, ignoreCase = true)
            if (existingGatt != null && sameTarget && (isConnectingGatt || isGattHandshakeActive || isGattReady)) {
                RadarAppState.appendLog(
                    "R8 BLE",
                    "Skipped duplicate connectGatt to $deviceName (${device.address}) — handshake/session already active"
                )
                return
            }

            val switchingFromDifferentDetector = existingGatt != null && !sameTarget
            isPassiveSessionDiscovery = passiveDiscovery
            if (!passiveDiscovery) {
                sessionDiscoveryDeadlineJob?.cancel()
                sessionDiscoveryDeadlineJob = null
                sessionDiscoveryRetryJob?.cancel()
                sessionDiscoveryRetryJob = null
                scanCode1RecoveryJob?.cancel()
                scanCode1RecoveryJob = null
                passiveDiscoveryRetryCount = 0
                lastPassivePreferredAddress = device.address
            }
            stopBleScanInternal(updateStandaloneIfIdle = false)
            manualDisconnect = false
            reconnectJob?.cancel()
            reconnectJob = null
            reconnectAttempt = 0
            closeGattOnly()
            if (switchingFromDifferentDetector) {
                unidenAdapter.onGattDisconnected(unexpected = false)
            }
            rebindCanonicalAdapterListeners()
            packetCounter = 0L

            targetDevice = device
            disconnectEventLoggedForSession = false
            isConnectingGatt = true
            isGattHandshakeActive = true
            connectingDeviceAddress = device.address
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Connecting(deviceName))
            RadarAppState.appendLog("R8 BLE", "Connecting GATT to $deviceName (${device.address})")

            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                isConnectingGatt = false
                isGattHandshakeActive = false
                connectingDeviceAddress = null
            }
        }
    }

    /**
     * Stops BLE scanning, cancels Uniden discovery/reconnect timers, and closes any active Uniden
     * GATT client without overwriting `RadarAppState.unidenConnectionState` (used when handing off
     * a session to another adapter such as [V1Gen2Adapter]).
     */
    @SuppressLint("MissingPermission")
    fun cancelDiscoveryAndCloseUnidenGatt() {
        isPassiveSessionDiscovery = false
        sessionDiscoveryDeadlineJob?.cancel()
        sessionDiscoveryDeadlineJob = null
        sessionDiscoveryRetryJob?.cancel()
        sessionDiscoveryRetryJob = null
        scanCode1RecoveryJob?.cancel()
        scanCode1RecoveryJob = null
        passiveDiscoveryRetryCount = 0
        reconnectJob?.cancel()
        reconnectJob = null
        stopBleScanInternal(updateStandaloneIfIdle = false)
        targetDevice = null
        closeGattOnly()
    }

    @SuppressLint("MissingPermission")
    fun disconnect(clearAdapterListenersOnTeardown: Boolean = false) {
        val reason = if (clearAdapterListenersOnTeardown) "service_teardown" else "manual_disconnect"
        lastDisconnectReason = reason
        val rssiStr = lastRssiDbm?.let { "${it}dBm" } ?: "N/A"
        val effectiveWasConnected = resolveEffectiveWasConnected()
        val shouldEmitDisconnectLog: Boolean
        val targetAddrForLog: String
        synchronized(gattLifecycleLock) {
            val hasActiveLinkOrTarget = gatt != null || targetDevice != null || isConnectingGatt || isGattReady
            shouldEmitDisconnectLog = !disconnectEventLoggedForSession &&
                (hasActiveLinkOrTarget || (effectiveWasConnected && targetDevice != null))
            targetAddrForLog = targetDevice?.address ?: connectingDeviceAddress ?: "--"
            if (shouldEmitDisconnectLog) {
                disconnectEventLoggedForSession = true
            }
        }
        if (shouldEmitDisconnectLog) {
            BlePacketLogger.logDiagnosticEvent(
                eventType = "BLE_DISCONNECT",
                detail = "reason=$reason, wasConnected=$effectiveWasConnected, rssi=$rssiStr, isInteractive=${isScreenInteractive()}, target=$targetAddrForLog",
                characteristicLabel = "DISC",
                flushImmediately = true
            )
        }
        manualDisconnect = true
        isPassiveSessionDiscovery = false
        sessionDiscoveryDeadlineJob?.cancel()
        sessionDiscoveryDeadlineJob = null
        sessionDiscoveryRetryJob?.cancel()
        sessionDiscoveryRetryJob = null
        scanCode1RecoveryJob?.cancel()
        scanCode1RecoveryJob = null
        passiveDiscoveryRetryCount = 0
        stopBleScanInternal(updateStandaloneIfIdle = false)
        unregisterScreenOffReceiver()
        reconnectJob?.cancel()
        reconnectJob = null
        targetDevice = null
        closeGattOnly()
        unidenAdapter.onGattDisconnected(unexpected = false)
        if (clearAdapterListenersOnTeardown) {
            externalAdapterStateListener = null
            unidenAdapter.clearListeners()
        } else {
            rebindCanonicalAdapterListeners()
        }
        onAlertReceived(null)
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.appendLog("R8 BLE", "Disconnected from radar detector")
        BlePacketLogger.flushToDiskNow()
    }

    @SuppressLint("MissingPermission")
    fun sendDetectorCommand(command: com.example.state.DetectorCommand): Boolean {
        unidenAdapter.setGattProfileLabel(activeProfileLabel)
        return when (command) {
            is com.example.state.DetectorCommand.AddMuteMemory ->
                sendAddMuteMemoryCommand(command.frequencyGhz, command.band)
            is com.example.state.DetectorCommand.RemoveMuteMemory ->
                sendRemoveMuteMemoryCommand(command.frequencyGhz, command.band)
            com.example.state.DetectorCommand.DisarmLaserJammer ->
                sendLaserJammerDisarmCommand()
            else -> unidenAdapter.sendCommand(command)
        }
    }

    @SuppressLint("MissingPermission")
    fun sendMuteCommand(): Boolean {
        unidenAdapter.setGattProfileLabel(activeProfileLabel)
        return unidenAdapter.sendCommand(com.example.state.DetectorCommand.Mute)
    }

    @SuppressLint("MissingPermission")
    fun sendUnmuteCommand(): Boolean {
        unidenAdapter.setGattProfileLabel(activeProfileLabel)
        return unidenAdapter.sendCommand(com.example.state.DetectorCommand.Unmute)
    }

    @SuppressLint("MissingPermission")
    fun sendAddMuteMemoryCommand(
        frequencyGhz: Double,
        band: RadarBand = RadarBand.K
    ): Boolean {
        unidenAdapter.setGattProfileLabel(activeProfileLabel)
        if (band == RadarBand.KA || band == RadarBand.LASER || band == RadarBand.POP) {
            return false
        }
        if (band == RadarBand.MRCD) {
            if (!unidenAdapter.capabilities.supportsRemoteMute) return false
            val frames = UnidenPacketParser.buildAddMuteMemoryCommandsForProfile(
                activeProfileLabel,
                frequencyGhz,
                band
            )
            if (frames.isEmpty()) return false
            val encodedLabel = if (frequencyGhz.isFinite() && frequencyGhz > 0.0) {
                ((frequencyGhz * 1_000.0).roundToInt() + UnidenPacketParser.R8W_MRCD_MMEM_OFFSET_MHZ).toString()
            } else {
                "INVALID"
            }
            return enqueueCommandFrames(frames, "MMEM_MRCD_$encodedLabel")
        }
        return unidenAdapter.sendCommand(com.example.state.DetectorCommand.AddMuteMemory(frequencyGhz, band))
    }

    @SuppressLint("MissingPermission")
    fun sendRemoveMuteMemoryCommand(
        frequencyGhz: Double,
        band: RadarBand = RadarBand.K
    ): Boolean {
        unidenAdapter.setGattProfileLabel(activeProfileLabel)
        if (!UnidenPacketParser.isBandEligibleForMuteMemory(band)) {
            return false
        }
        if (!unidenAdapter.capabilities.supportsRemoteMute) return false
        val frames = UnidenPacketParser.buildRemoveMuteMemoryCommandsForProfile(
            activeProfileLabel,
            frequencyGhz,
            band
        )
        if (frames.isEmpty()) return false
        val baseMhz = if (frequencyGhz.isFinite() && frequencyGhz > 0.0) {
            val rounded = (frequencyGhz * 1_000.0).roundToInt()
            if (band == RadarBand.MRCD) rounded + UnidenPacketParser.R8W_MRCD_MMEM_OFFSET_MHZ else rounded
        } else {
            null
        }
        val freqLabel = baseMhz?.toString() ?: "INVALID"
        return enqueueCommandFrames(frames, "MMEM_UNLOCK_$freqLabel")
    }

    /**
     * One-way Laser Jammer Disarm (`BTreqMUTE:4`, `WRITE_TYPE_NO_RESPONSE`, no `\r\n`).
     * Safety invariant: no outbound Re-Arm write method exists; re-arming stays physical-detector-only.
     */
    @SuppressLint("MissingPermission")
    fun sendLaserJammerDisarmCommand(): Boolean {
        unidenAdapter.setGattProfileLabel(activeProfileLabel)
        if (!unidenAdapter.capabilities.supportsRemoteMute) return false
        val frames = UnidenPacketParser.buildJammerDisarmCommandsForProfile(activeProfileLabel)
        if (frames.isEmpty()) return false
        return enqueueCommandFrames(frames, "JAMMER_DISARM")
    }

    @SuppressLint("MissingPermission")
    fun sendUserMarkCommand(): Boolean {
        unidenAdapter.setGattProfileLabel(activeProfileLabel)
        return unidenAdapter.sendCommand(com.example.state.DetectorCommand.UserMark)
    }

    @SuppressLint("MissingPermission")
    fun sendSensitivityModeCommand(mode: com.example.state.UnidenSensitivityMode): Boolean {
        unidenAdapter.setGattProfileLabel(activeProfileLabel)
        return unidenAdapter.sendCommand(com.example.state.DetectorCommand.SetSensitivityMode(mode))
    }

    @SuppressLint("MissingPermission")
    private fun enqueueCommandFrames(frames: List<ByteArray>, label: String): Boolean {
        if (frames.isEmpty()) return true
        if (RadarAppState.isSimulationLoopActive.value) return true
        if (!hasBluetoothPermissions()) {
            RadarAppState.appendLog("R8 CMD", "$label blocked: Bluetooth permission not granted", isWarning = true)
            return false
        }
        val currentGatt = gatt
        if (currentGatt == null) {
            if (RadarAppState.detectorSessionMode.value == DetectorSessionMode.STANDALONE_GPS) {
                RadarAppState.appendLog("R8 CMD", "$label skipped: Standalone GPS mode (no detector connected)")
            } else {
                RadarAppState.appendLog(
                    "R8 CMD",
                    "$label skipped: BLE GATT session not open",
                    isWarning = false
                )
            }
            return false
        }
        val targets = allWritableVendorCharacteristics.ifEmpty {
            listOfNotNull(commandCharacteristic)
        }
        val primaryChar = targets.firstOrNull()
        if (!UnidenPacketParser.UNIDEN_R8W_EXPERIMENTAL_TX_ENABLED &&
            (UnidenPacketParser.isR8wNativeProfile(activeProfileLabel) ||
                UnidenPacketParser.isR8wCommandWriteCharacteristic(primaryChar?.uuid))
        ) {
            RadarAppState.appendLog(
                "R8 CMD",
                "$label TX suppressed on 2C86686A (UNIDEN_R8W_EXPERIMENTAL_TX_ENABLED=false)"
            )
            return true
        }
        if (primaryChar == null && isGattReady) {
            RadarAppState.appendLog(
                "R8 CMD",
                "$label failed: writable GATT command characteristic missing ($activeProfileLabel)",
                isWarning = true
            )
            return false
        }

        val queued = frames.mapIndexed { idx, frame ->
            val tag = if (frames.size > 1) "$label#${idx + 1}" else label
            PendingTxCommand(primaryChar, frame, tag)
        }
        val readyToSendNow = synchronized(pendingTxQueue) {
            queued.forEach { cmd ->
                while (pendingTxQueue.size >= MAX_PENDING_TX_COMMANDS) {
                    pendingTxQueue.removeFirstOrNull()
                }
                pendingTxQueue.addLast(cmd)
            }
            isGattReady && !txWriteInFlight
        }
        if (!isGattReady) {
            RadarAppState.appendLog(
                "R8 CMD",
                "Queued $label (${queued.size} frame(s)) until GATT CCCD + MTU handshake completes"
            )
            return true
        }
        if (!readyToSendNow) {
            return true
        }
        return scheduleOrDrainNextTxCommand(currentGatt)
    }

    private fun isR8wFallbackTxChannel(ch: BluetoothGattCharacteristic?): Boolean =
        UnidenPacketParser.isR8wCommandWriteCharacteristic(ch?.uuid) ||
            UnidenPacketParser.isR8wNativeProfile(activeProfileLabel)

    @SuppressLint("MissingPermission")
    private fun scheduleOrDrainNextTxCommand(currentGatt: BluetoothGatt): Boolean {
        if (!isGattReady) return false
        val nextChar = synchronized(pendingTxQueue) {
            if (txWriteInFlight) return true
            val peek = pendingTxQueue.firstOrNull() ?: return false
            peek.characteristic ?: commandCharacteristic
        }
        if (isR8wFallbackTxChannel(nextChar) && lastR8wTxWriteAtMs > 0L) {
            val elapsedMs = System.currentTimeMillis() - lastR8wTxWriteAtMs
            val remainingMs = R8W_FALLBACK_TX_STAGGER_MS - elapsedMs
            if (remainingMs > 0L) {
                txStaggerJob?.cancel()
                txStaggerJob = scope.launch {
                    delay(remainingMs)
                    val activeGatt = gatt
                    if (activeGatt === currentGatt && isGattReady) {
                        drainNextTxCommand(activeGatt)
                    }
                }
                return true
            }
        }
        return drainNextTxCommand(currentGatt)
    }

    @SuppressLint("MissingPermission")
    private fun drainNextTxCommand(currentGatt: BluetoothGatt): Boolean {
        if (!isGattReady) return false
        val (next, mySeq) = synchronized(pendingTxQueue) {
            if (txWriteInFlight) return true
            val item = pendingTxQueue.removeFirstOrNull() ?: return false
            txWriteInFlight = true
            txSequenceId++
            item to txSequenceId
        }
        val targetChar = next.characteristic ?: commandCharacteristic
        if (targetChar == null) {
            val hasMore = synchronized(pendingTxQueue) {
                if (txSequenceId == mySeq) {
                    txWriteInFlight = false
                }
                pendingTxQueue.isNotEmpty()
            }
            RadarAppState.appendLog(
                "R8 CMD",
                "${next.label} dropped: writable GATT command characteristic missing ($activeProfileLabel)",
                isWarning = true
            )
            return if (hasMore) scheduleOrDrainNextTxCommand(currentGatt) else false
        }
        if (isR8wFallbackTxChannel(targetChar)) {
            lastR8wTxWriteAtMs = System.currentTimeMillis()
        }
        val sent = writeSingleCommand(currentGatt, targetChar, next.frame, next.label)
        if (!sent) {
            val hasMore = synchronized(pendingTxQueue) {
                if (txSequenceId == mySeq) {
                    txWriteInFlight = false
                }
                pendingTxQueue.isNotEmpty()
            }
            if (hasMore) {
                return scheduleOrDrainNextTxCommand(currentGatt)
            }
            return false
        }
        // Generation-tokened safety release: ensures txWriteInFlight is ALWAYS cleared after
        // WRITE_TYPE_NO_RESPONSE (even when queue is now empty), without clobbering a newer TX.
        txTimeoutJob?.cancel()
        txTimeoutJob = scope.launch {
            delay(TX_SAFETY_TIMEOUT_MS)
            val shouldDrainMore = completeInFlightTxIfMatching(mySeq)
            if (shouldDrainMore) {
                gatt?.let { scheduleOrDrainNextTxCommand(it) }
            }
        }
        return true
    }

    internal fun completeInFlightTxIfMatching(expectedSeq: Long): Boolean {
        return synchronized(pendingTxQueue) {
            if (txWriteInFlight && txSequenceId == expectedSeq) {
                txWriteInFlight = false
                pendingTxQueue.isNotEmpty()
            } else {
                false
            }
        }
    }

    internal fun isTxWriteInFlightForTest(): Boolean = synchronized(pendingTxQueue) { txWriteInFlight }

    internal fun simulateStartInFlightTxForTest(): Long = synchronized(pendingTxQueue) {
        txWriteInFlight = true
        txSequenceId++
        txSequenceId
    }

    @SuppressLint("MissingPermission")
    private fun writeSingleCommand(
        currentGatt: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        frame: ByteArray,
        label: String
    ): Boolean {
        if (!UnidenPacketParser.UNIDEN_R8W_EXPERIMENTAL_TX_ENABLED &&
            UnidenPacketParser.isR8wCommandWriteCharacteristic(ch.uuid)
        ) {
            RadarAppState.appendLog(
                "R8 CMD",
                "$label GATT write blocked on 2C86686A (UNIDEN_R8W_EXPERIMENTAL_TX_ENABLED=false)"
            )
            return false
        }
        val primaryWriteType = UnidenPacketParser.preferredWriteType(ch.properties, ch.uuid)
        val sent = performCharacteristicWrite(currentGatt, ch, frame, primaryWriteType)
        if (sent) {
            RadarAppState.appendLog(
                "R8 CMD",
                "Sent $label on ${BlePacketLogger.shortUuid(ch.uuid)} ($activeProfileLabel writeType=$primaryWriteType)"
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
        if (retried) {
            RadarAppState.appendLog(
                "R8 CMD",
                "Sent $label via fallback writeType=$fallbackType on ${BlePacketLogger.shortUuid(ch.uuid)}"
            )
            return true
        }

        // Only try alternate writable characteristics when NOT bound to the dedicated R8w 2C86686A command channel
        if (!UnidenPacketParser.isR8wCommandWriteCharacteristic(ch.uuid)) {
            val altChar = allWritableVendorCharacteristics.firstOrNull { it.uuid != ch.uuid }
            if (altChar != null) {
                val altType = UnidenPacketParser.preferredWriteType(altChar.properties, altChar.uuid)
                val altOk = performCharacteristicWrite(currentGatt, altChar, frame, altType)
                if (altOk) {
                    commandCharacteristic = altChar
                    RadarAppState.appendLog(
                        "R8 CMD",
                        "Sent $label on alternate handle ${BlePacketLogger.shortUuid(altChar.uuid)}"
                    )
                    return true
                }
            }
        }

        RadarAppState.appendLog(
            "R8 CMD",
            "$label GATT write failed on ${BlePacketLogger.shortUuid(ch.uuid)}",
            isWarning = true
        )
        return false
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
        txTimeoutJob?.cancel()
        txTimeoutJob = null
        txStaggerJob?.cancel()
        txStaggerJob = null
        lastR8wTxWriteAtMs = 0L
        cccdTimeoutJob?.cancel()
        cccdTimeoutJob = null
        mtuTimeoutJob?.cancel()
        mtuTimeoutJob = null
        synchronized(pendingCccdQueue) {
            pendingCccdQueue.clear()
            descriptorWriteInFlight = false
            cccdSequenceId++
        }
        synchronized(pendingTxQueue) {
            pendingTxQueue.clear()
            txWriteInFlight = false
            txSequenceId++
        }
        mtuRequested = false
        cccdCompleted = false
        mtuCompleted = false
        isGattReady = false
        synchronized(gattLifecycleLock) {
            isConnectingGatt = false
            isGattHandshakeActive = false
            connectingDeviceAddress = null
            runCatching {
                gatt?.disconnect()
                gatt?.close()
            }
            gatt = null
        }
        commandCharacteristic = null
        allWritableVendorCharacteristics = emptyList()
        notifyCharacteristic = null
        r8wGpsColdLockFilter.reset()
        RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
        RadarAppState.updateDetectorGpsPois(emptyList())
        RadarAppState.updateDetectorGpsLocked(null)
        RadarAppState.updateDetectorHardwareMuteReason(null)
    }

    internal fun markSessionConnectedForTest(connected: Boolean) {
        wasDetectorConnectedThisSession = connected
        RadarAppState.setWasDetectorConnectedThisSession(connected)
        if (connected) {
            isPassiveSessionDiscovery = false
        }
    }

    internal fun handleUnexpectedDisconnectPolicy(status: Int): Boolean {
        if (manualDisconnect) {
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
            return false
        }
        // Mid-Drive Disconnect Guard: ONLY emit warnings and reconnect loops if a detector
        // actually established a GATT connection earlier in this driving session.
        if (!wasDetectorConnectedThisSession) {
            if (isPassiveSessionDiscovery &&
                passiveFastPathAttemptedThisWindow &&
                !passiveScanAttemptedThisWindow &&
                hasBluetoothPermissions() &&
                bluetoothAdapter?.isEnabled == true
            ) {
                val bonded = runCatching { bluetoothAdapter?.bondedDevices.orEmpty() }.getOrElse { emptySet() }
                RadarAppState.appendLog(
                    "R8 BLE",
                    "Fast-path GATT attempt ended (status=$status) — falling back to HW-filtered BLE scan"
                )
                startFilteredPassiveBleScan(
                    effectivePreferred = lastPassivePreferredAddress,
                    bondedDevices = bonded,
                    durationMs = lastPassiveDurationMs
                )
                return false
            }
            val wasPassive = isPassiveSessionDiscovery
            transitionToStandaloneGps(
                logReason = "No detector connected this session (status=$status) — Standalone GPS mode"
            )
            if (wasPassive) {
                scheduleColdStartRetryIfConfigured()
            }
            return false
        }
        val hint = if (status == 133 || status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION) {
            "Detector Disconnected (status $status). Check detector power or BLE link."
        } else {
            "Detector Disconnected (status $status). Reconnecting..."
        }
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Error(hint))
        scheduleReconnect()
        return true
    }

    internal fun isReconnectScheduledForTest(): Boolean = reconnectJob?.isActive == true

    private fun scheduleReconnect() {
        val device = targetDevice ?: return
        if (manualDisconnect || !wasDetectorConnectedThisSession) return
        if (currentSelectedAdapterType() == AdapterType.V1_GEN2) return
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Error("Detector Disconnected — enable Bluetooth to reconnect detector.")
            )
            return
        }
        val delayMs = computeReconnectDelayMs(reconnectAttempt)
        val attemptNumber = reconnectAttempt + 1
        reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(4)
        val rssiStr = lastRssiDbm?.let { "${it}dBm" } ?: "N/A"
        BlePacketLogger.logDiagnosticEvent(
            eventType = "RECONNECT_SCHEDULED",
            detail = "attempt=$attemptNumber, backoffDelayMs=$delayMs, isInteractive=${isScreenInteractive()}, rssi=$rssiStr, target=${device.address}",
            characteristicLabel = "RECON",
            flushImmediately = true
        )
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!manualDisconnect &&
                wasDetectorConnectedThisSession &&
                currentSelectedAdapterType() != AdapterType.V1_GEN2 &&
                bluetoothAdapter?.isEnabled == true
            ) {
                BlePacketLogger.logDiagnosticEvent(
                    eventType = "RECONNECT_ATTEMPT",
                    detail = "attempt=$attemptNumber, backoffDelayMs=$delayMs, isInteractive=${isScreenInteractive()}, target=${device.address}",
                    characteristicLabel = "RECON",
                    flushImmediately = true
                )
                connectDeviceInternal(device, resetBackoff = false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectDeviceInternal(device: BluetoothDevice, resetBackoff: Boolean) {
        if (resetBackoff) reconnectAttempt = 0
        if (!hasBluetoothPermissions()) {
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.PairingRequired("Bluetooth permissions required.")
            )
            return
        }
        val selectedAdapterType = currentSelectedAdapterType()
        val deviceName = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: scannedEntries[device.address]?.name
            ?: "Radar Detector"
        val serviceUuids = discoveredServiceUuids[device.address].orEmpty()
        val matchesV1 = isV1Peripheral(deviceName, serviceUuids)
        val matchesUniden = isUnidenPeripheral(deviceName, serviceUuids)
        if (selectedAdapterType == AdapterType.UNIDEN && matchesV1) {
            return
        }
        if (selectedAdapterType == AdapterType.V1_GEN2 && matchesUniden && !matchesV1) {
            return
        }
        if (onExternalAdapterDeviceSelected?.invoke(device, deviceName, serviceUuids, false) == true) {
            cancelDiscoveryAndCloseUnidenGatt()
            return
        }

        synchronized(gattLifecycleLock) {
            if (gatt != null &&
                (isConnectingGatt || isGattHandshakeActive || isGattReady) &&
                targetDevice?.address.equals(device.address, ignoreCase = true)
            ) {
                return
            }
            stopBleScan()
            manualDisconnect = false
            reconnectJob?.cancel()
            closeGattOnly()
            packetCounter = 0L

            targetDevice = device
            disconnectEventLoggedForSession = false
            isConnectingGatt = true
            isGattHandshakeActive = true
            connectingDeviceAddress = device.address
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Connecting(deviceName))
            RadarAppState.appendLog("R8 BLE", "Reconnecting GATT to $deviceName (${device.address})")
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                isConnectingGatt = false
                isGattHandshakeActive = false
                connectingDeviceAddress = null
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            // Ignore stale callbacks from superseded/closed BluetoothGatt instances
            if (gatt !== g) {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    runCatching { g.close() }
                }
                return
            }
            val name = runCatching { g.device?.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Radar Detector"
            val address = g.device?.address ?: "--"
            val statusName = describeGattStatus(status)
            val stateName = describeProfileState(newState)
            val rssiStr = lastRssiDbm?.let { "${it}dBm" } ?: "N/A"
            val interactive = isScreenInteractive()
            val effectiveWasConnected = resolveEffectiveWasConnected()
            val disconnectReason = when {
                newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS -> "connected"
                manualDisconnect -> "manual_disconnect"
                status == 8 -> "link_supervision_timeout"
                status == 19 -> "remote_peer_terminated"
                status == 22 -> "local_host_terminated"
                status == 133 -> "android_gatt_error_133"
                lastDisconnectReason == "watchdog_stale" -> "watchdog_stale"
                !effectiveWasConnected -> "connect_attempt_failed"
                else -> "unexpected_gatt_drop"
            }
            BlePacketLogger.logDiagnosticEvent(
                eventType = "GATT_CONN_STATE",
                detail = "onConnectionStateChange(status=$status[$statusName], newState=$newState[$stateName]) device=$name($address), reason=$disconnectReason, rssi=$rssiStr, isInteractive=$interactive, manual=$manualDisconnect, wasConnected=$effectiveWasConnected",
                characteristicLabel = if (newState == BluetoothProfile.STATE_CONNECTED) "CONN" else "DISC",
                flushImmediately = newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS
            )
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                reconnectAttempt = 0
                lastDisconnectReason = "none"
                disconnectEventLoggedForSession = false
                if (isGattReady) {
                    RadarAppState.appendLog("R8 BLE", "Ignored duplicate CONNECTED callback on already-ready GATT ($name)")
                    return
                }
                isGattHandshakeActive = true
                RadarAppState.appendLog("R8 BLE", "GATT connected to $name, discovering services")
                runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isConnectingGatt = false
                isGattHandshakeActive = false
                connectingDeviceAddress = null
                txTimeoutJob?.cancel()
                txTimeoutJob = null
                txStaggerJob?.cancel()
                txStaggerJob = null
                lastR8wTxWriteAtMs = 0L
                cccdTimeoutJob?.cancel()
                cccdTimeoutJob = null
                mtuTimeoutJob?.cancel()
                mtuTimeoutJob = null
                synchronized(pendingCccdQueue) {
                    pendingCccdQueue.clear()
                    descriptorWriteInFlight = false
                }
                synchronized(pendingTxQueue) {
                    pendingTxQueue.clear()
                    txWriteInFlight = false
                }
                mtuRequested = false
                cccdCompleted = false
                mtuCompleted = false
                isGattReady = false
                synchronized(gattLifecycleLock) {
                    if (gatt === g) {
                        gatt = null
                    }
                }
                runCatching { g.close() }
                commandCharacteristic = null
                allWritableVendorCharacteristics = emptyList()
                notifyCharacteristic = null
                r8wGpsColdLockFilter.reset()
                RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
                RadarAppState.updateDetectorGpsPois(emptyList())
                RadarAppState.updateDetectorGpsLocked(null)
                RadarAppState.updateDetectorHardwareMuteReason(null)
                unidenAdapter.onGattDisconnected(
                    unexpected = effectiveWasConnected && !manualDisconnect
                )
                onAlertReceived(null)
                handleUnexpectedDisconnectPolicy(status)
                BlePacketLogger.flushToDiskNow()
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (gatt !== g) return
            isConnectingGatt = false
            connectingDeviceAddress = null
            if (status != BluetoothGatt.GATT_SUCCESS) {
                isGattHandshakeActive = false
                BlePacketLogger.logEvent(
                    summary = "Service discovery failed (status=$status)",
                    characteristicLabel = "SVC"
                )
                if (resolveEffectiveWasConnected()) {
                    RadarAppState.updateUnidenConnectionState(
                        UnidenConnectionState.Error("Service discovery failed (status $status)")
                    )
                } else {
                    closeGattOnly()
                    transitionToStandaloneGps("Passive service discovery failed (status $status) — Standalone GPS mode")
                }
                return
            }

            if (g.getService(V1Gen2Adapter.ESP_SERVICE_UUID) != null) {
                val device = g.device
                val addr = device?.address.orEmpty()
                val deviceName = runCatching { device?.name }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: scannedEntries[addr]?.name?.takeIf { it.isNotBlank() }
                    ?: "Valentine One V1 Gen2"
                val discoveredUuids = (
                    discoveredServiceUuids[addr].orEmpty() +
                        g.services.map { it.uuid } +
                        V1Gen2Adapter.ESP_SERVICE_UUID
                    ).distinct()
                if (addr.isNotBlank()) {
                    discoveredServiceUuids[addr] = discoveredUuids
                }
                val selectedAdapterType = currentSelectedAdapterType()
                val wasPassive = isPassiveSessionDiscovery
                isGattHandshakeActive = false
                if (selectedAdapterType == AdapterType.UNIDEN) {
                    closeGattOnly()
                    targetDevice = null
                    RadarAppState.appendLog(
                        "R8 BLE",
                        "Blocked post-discovery V1/ESP peripheral $deviceName ($addr) — AdapterType.UNIDEN active"
                    )
                    if (!wasDetectorConnectedThisSession) {
                        transitionToStandaloneGps("Blocked V1/ESP peripheral in Uniden-only mode — Standalone GPS mode")
                    } else {
                        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
                    }
                    return
                }
                cancelDiscoveryAndCloseUnidenGatt()
                if (selectedAdapterType == AdapterType.AUTO && device != null) {
                    val handedOff = onExternalAdapterDeviceSelected?.invoke(
                        device,
                        deviceName,
                        discoveredUuids,
                        wasPassive
                    ) == true
                    RadarAppState.appendLog(
                        "R8 BLE",
                        if (handedOff) {
                            "Post-discovery V1/ESP service detected on $deviceName ($addr) — handed off to V1 adapter"
                        } else {
                            "Post-discovery V1/ESP service detected on $deviceName ($addr) — closed Uniden GATT"
                        }
                    )
                } else {
                    if (selectedAdapterType == AdapterType.V1_GEN2 && device != null) {
                        onExternalAdapterDeviceSelected?.invoke(device, deviceName, discoveredUuids, wasPassive)
                    }
                    RadarAppState.appendLog(
                        "R8 BLE",
                        "Post-discovery V1/ESP service detected on $deviceName ($addr) — closed Uniden GATT"
                    )
                }
                return
            }

            cccdCompleted = false
            mtuCompleted = false
            isGattReady = false
            RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()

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
            val otherWritable = if (foundCmd != null && UnidenPacketParser.isR8wCommandWriteCharacteristic(foundCmd.uuid)) {
                emptyList()
            } else {
                g.services
                    .filterNot { UnidenPacketParser.isStandardSystemService(it.uuid) }
                    .flatMap { it.characteristics }
                    .filter { ch ->
                        ch.uuid != foundCmd?.uuid &&
                            UnidenPacketParser.isWritableProperty(ch.properties)
                    }
            }

            commandCharacteristic = foundCmd
            allWritableVendorCharacteristics = buildList {
                if (foundCmd != null) add(foundCmd)
                addAll(otherWritable)
            }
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
                if (wasDetectorConnectedThisSession) {
                    RadarAppState.updateUnidenConnectionState(
                        UnidenConnectionState.Error(
                            "No radar detector telemetry/command GATT characteristics found. Ensure another companion app isn't holding the BLE slot."
                        )
                    )
                } else {
                    closeGattOnly()
                    transitionToStandaloneGps("No radar detector GATT characteristics found — Standalone GPS mode")
                }
                return
            }

            // Explicitly locate the Uniden 5987B4EF command-response notify characteristic
            // (PROPERTY_READ | PROPERTY_NOTIFY) across all discovered services so it is ALWAYS
            // queued immediately after the primary alert channel on every Uniden connect
            // (R4, R4W, R8, R8W, R9, R9W) and never skipped due to PROPERTY_READ or service ordering.
            val cmdRespChar = g.services
                .flatMap { it.characteristics }
                .firstOrNull { UnidenPacketParser.isR8wCommandRespCharacteristic(it.uuid) }

            // Enqueue primary notify characteristic + guaranteed 5987B4EF command-response channel +
            // any remaining vendor notify/indicate characteristics sequentially (deduplicated by UUID).
            val extraVendorNotifies = g.services
                .filterNot { UnidenPacketParser.isStandardSystemService(it.uuid) }
                .flatMap { it.characteristics }
                .filter { ch ->
                    ch.uuid != foundNotify?.uuid &&
                        ch.uuid != cmdRespChar?.uuid &&
                        UnidenPacketParser.isNotifiableProperty(ch.properties)
                }
            val toSubscribe = buildList {
                val queuedUuids = HashSet<UUID>()
                if (foundNotify != null && queuedUuids.add(foundNotify.uuid)) {
                    add(foundNotify)
                }
                if (cmdRespChar != null && queuedUuids.add(cmdRespChar.uuid)) {
                    add(cmdRespChar)
                }
                extraVendorNotifies.forEach { ch ->
                    if (queuedUuids.add(ch.uuid)) {
                        add(ch)
                    }
                }
            }
            if (toSubscribe.isNotEmpty()) {
                enqueueCccdSubscriptions(g, toSubscribe)
            } else {
                cccdCompleted = true
                requestMtuWithSafetyFallback(g)
            }

            if (foundCmd == null) {
                RadarAppState.appendLog(
                    "R8 GATT",
                    "Notify channel open without writable command handle — remote commands unavailable",
                    isWarning = true
                )
            }

            runCatching { g.readRemoteRssi() }
            val addr = g.device?.address ?: ""
            val deviceName = runCatching { g.device?.name }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: scannedEntries[addr]?.name?.takeIf { it.isNotBlank() }
                ?: "Radar Detector"
            isPassiveSessionDiscovery = false
            sessionDiscoveryDeadlineJob?.cancel()
            sessionDiscoveryDeadlineJob = null
            sessionDiscoveryRetryJob?.cancel()
            sessionDiscoveryRetryJob = null
            passiveDiscoveryRetryCount = 0
            wasDetectorConnectedThisSession = true
            RadarAppState.setWasDetectorConnectedThisSession(true)
            unidenAdapter.setGattProfileLabel(resolved.profileLabel)
            unidenAdapter.onGattConnected(
                deviceName = deviceName,
                deviceAddress = addr,
                characteristicUuid = foundNotify?.uuid?.toString()
            )
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected(
                    deviceName = deviceName,
                    deviceAddress = addr,
                    isMuted = RadarAppState.r8Muted.value
                )
            )
            RadarAppState.appendLog(
                "R8 BLE",
                "Linked $deviceName (${unidenAdapter.capabilities.modelName}) via ${resolved.profileLabel} (cmd=${foundCmd != null}, notify=${foundNotify != null})"
            )
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (gatt !== g) return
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
            cccdTimeoutJob?.cancel()
            cccdTimeoutJob = null
            synchronized(pendingCccdQueue) {
                descriptorWriteInFlight = false
                cccdSequenceId++
            }
            drainNextCccdSubscription(g)
        }

        @SuppressLint("MissingPermission")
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
            txTimeoutJob?.cancel()
            txTimeoutJob = null
            val hasMore = synchronized(pendingTxQueue) {
                txWriteInFlight = false
                txSequenceId++
                pendingTxQueue.isNotEmpty()
            }
            if (hasMore) {
                scheduleOrDrainNextTxCommand(g)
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
                val nowMs = System.currentTimeMillis()
                val prevRssi = lastRssiDbm
                lastRssiDbm = rssi
                lastRssiPollAtMs = nowMs
                RadarAppState.updateTelemetryRssi(rssi)
                val suddenDrop = prevRssi != null && (prevRssi - rssi) >= RSSI_DROP_LOG_DELTA_DBM
                val weakSignal = rssi <= RSSI_WEAK_THRESHOLD_DBM && (nowMs - lastRssiLoggedAtMs) >= 5_000L
                val periodicDue = lastRssiLoggedAtMs == 0L || (nowMs - lastRssiLoggedAtMs) >= RSSI_LOG_INTERVAL_MS
                if (suddenDrop || weakSignal || periodicDue) {
                    lastRssiLoggedAtMs = nowMs
                    val prevLabel = prevRssi?.let { "${it}dBm" } ?: "N/A"
                    val tag = when {
                        suddenDrop -> "drop"
                        weakSignal -> "weak"
                        else -> "periodic"
                    }
                    BlePacketLogger.logDiagnosticEvent(
                        eventType = "RSSI_SNAPSHOT",
                        detail = "rssi=${rssi}dBm, prev=$prevLabel, kind=$tag, isInteractive=${isScreenInteractive()}",
                        characteristicLabel = "RSSI",
                        flushImmediately = suddenDrop || weakSignal
                    )
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (gatt !== g) return
            mtuTimeoutJob?.cancel()
            mtuTimeoutJob = null
            val ok = status == BluetoothGatt.GATT_SUCCESS
            BlePacketLogger.logEvent(
                summary = if (ok) "ATT MTU negotiated: $mtu bytes" else "ATT MTU request status=$status (mtu=$mtu)",
                characteristicLabel = "MTU"
            )
            RadarAppState.appendLog(
                "R8 BLE",
                if (ok) "BLE ATT MTU set to $mtu bytes" else "BLE ATT MTU fallback ($mtu bytes, status=$status)",
                isWarning = !ok
            )
            mtuCompleted = true
            maybeMarkGattReady(g)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (gatt !== g) return
            handleNotificationBytes(g, characteristic, value)
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (gatt !== g) return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                val value = characteristic.value ?: return
                handleNotificationBytes(g, characteristic, value)
            }
        }
    }

    @SuppressLint("MissingPermission")
    internal fun handleNotificationBytes(
        g: BluetoothGatt?,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ) {
        // Watchdog False-Drop Guard: reset the 5-second stale-packet watchdog on ANY valid
        // non-empty incoming GATT notification (including POI/status, secondary 24B/79B keepalives,
        // and unmapped vendor characteristics) before any filtering or early returns.
        if (value.isNotEmpty()) {
            unidenAdapter.onRawGattNotificationReceived()
            if (!wasDetectorConnectedThisSession) {
                wasDetectorConnectedThisSession = true
                RadarAppState.setWasDetectorConnectedThisSession(true)
            }
        }
        val nowMs = System.currentTimeMillis()
        if (g != null && (nowMs - lastRssiPollAtMs) >= RSSI_POLL_INTERVAL_MS) {
            lastRssiPollAtMs = nowMs
            runCatching { g.readRemoteRssi() }
        }

        // 1. R8w / R4w / R9w Command Response notify channel (5987B4EF):
        // RDrespACK / RDrespNAK / RDrptMUTE / RDrptMMEM / RDrptSETC / BTdnGDEND / BTdnSDEND -> structured CMD_RESP
        if (UnidenPacketParser.isR8wCommandRespCharacteristic(characteristic.uuid)) {
            packetCounter++
            unidenAdapter.onExternalValidHeartbeat(nowMs)
            val resp = UnidenPacketParser.parseCommandResponse(value)
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = characteristic.uuid,
                bytes = value,
                parseSummary = "CMD_RESP [${resp.statusLabel}]: ${resp.rawText}",
                isParserMatch = resp.isRecognized
            )
            RadarAppState.appendLog(
                "R8 CMD_RESP",
                "${resp.rawText} (${resp.statusLabel})",
                isWarning = resp.isNak
            )
            if (resp.isNak) {
                RadarAdapterCoordinator.recordAutomatedBleMuteNakBackoff(nowMs)
            }
            if (!resp.isSettingsReport &&
                resp.isMuteReport &&
                !resp.isMuteRefused &&
                resp.jammerModeReport == null &&
                !resp.isHardwareJammerRearmed &&
                resp.reportedMuted != null
            ) {
                unidenAdapter.onHardwareMuteReport(resp.reportedMuted)
            }
            if (!resp.isSettingsReport && (resp.jammerModeReport != null || resp.isHardwareJammerRearmed)) {
                onLaserJammerModeReport?.invoke(resp.jammerModeReport, resp.isHardwareJammerRearmed)
            }
            RadarAppState.recordTelemetryPacket(isAlert = false)
            return
        }

        // 2. R8w ASCII Telemetry Heartbeat channel (6C290D2E): battery, compass, speed, altitude, GPS lock (C/D)
        if (UnidenPacketParser.isR8wTelemetryCharacteristic(characteristic.uuid)) {
            packetCounter++
            unidenAdapter.onExternalValidHeartbeat(nowMs)
            val rawTelem = UnidenPacketParser.parseR8wTelemetryHeartbeat(value)
            if (rawTelem != null) {
                val filtered = r8wGpsColdLockFilter.filter(rawTelem, nowMs)
                val telem = filtered.heartbeat
                RadarAppState.updateDetectorGpsLocked(telem.isGpsLocked)
                if (telem.speedMph != null) {
                    onR8SpeedTelemetry(telem.speedMph, null)
                }
                if (telem.altitudeMeters != null) {
                    onR8AltitudeTelemetry(telem.altitudeMeters)
                }
                val reportedMode = telem.sensitivityMode
                if (reportedMode != null && RadarAppState.unidenAutomation.value.activeMode != reportedMode) {
                    RadarAppState.updateUnidenAutomation(
                        RadarAppState.unidenAutomation.value.copy(activeMode = reportedMode)
                    )
                }
                val clampNote = buildList {
                    if (filtered.speedClamped) add("spd-clamped")
                    if (filtered.altitudeClamped) add("alt-clamped")
                }.joinToString(",").takeIf { it.isNotEmpty() }?.let { " [$it]" }.orEmpty()
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristic.uuid,
                    bytes = value,
                    parseSummary = "R8w Telemetry: ${telem.summary}$clampNote",
                    isParserMatch = true
                )
            } else {
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristic.uuid,
                    bytes = value,
                    parseSummary = "R8w Telemetry (${value.size}B)",
                    isParserMatch = true
                )
            }
            RadarAppState.recordTelemetryPacket(isAlert = false)
            return
        }

        // Companion R8w POI / status notification (15005991) — decode binary TLV POI records (0x01/0x02/0x03)
        // and emit directly into RadarAppState (0x03 User Marks are strictly plot-only).
        if (UnidenPacketParser.isR8wPoiStatusCharacteristic(characteristic.uuid)) {
            packetCounter++
            unidenAdapter.onExternalValidHeartbeat(nowMs)
            val decodedPois = UnidenPacketParser.parseDetectorGpsPois(value)
            RadarAppState.updateDetectorGpsPois(decodedPois)
            val speedTelemetry = if (decodedPois.isEmpty()) {
                UnidenPacketParser.parseSpeedAndLimitTelemetry(value)
            } else {
                null
            }
            if (speedTelemetry != null) {
                onR8SpeedTelemetry(speedTelemetry.speedMph, speedTelemetry.speedLimitMph)
                speedTelemetry.altitudeMeters?.let { onR8AltitudeTelemetry(it) }
            }
            val poiNote = when {
                decodedPois.isNotEmpty() -> " • ${decodedPois.size} POI(${decodedPois.joinToString(",") { it.type.name }})"
                value.size <= 2 || (value[0] == 0x00.toByte() && value[1] == 0x00.toByte()) -> " • POI Clear"
                else -> ""
            }
            val telemNote = speedTelemetry?.let {
                val sp = it.speedMph?.let { s -> "${s.toInt()}mph" } ?: "--"
                val lim = it.speedLimitMph?.let { l -> "lim $l" } ?: "lim --"
                " • $sp / $lim"
            }.orEmpty()
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = characteristic.uuid,
                bytes = value,
                parseSummary = "R8w POI/Status (${value.size}B$poiNote$telemNote)",
                isParserMatch = true
            )
            RadarAppState.recordTelemetryPacket(isAlert = false)
            return
        }

        // Known non-alert R8w secondary frames: 24B keepalive/meta on 4d3f832c and 79B raw status dumps on c05217f8.
        // Suppress malformed/unmapped log spam unless verbose raw BLE debug logging is explicitly enabled.
        if (UnidenPacketParser.isKnownR8wSecondaryNonAlertFrame(characteristic.uuid, value.size)) {
            if (BlePacketLogger.isVerboseRawBleDebugEnabled()) {
                val summary = if (UnidenPacketParser.isR8wRawStatusDumpCharacteristic(characteristic.uuid)) {
                    "R8w Raw Status Dump (${value.size}B)"
                } else {
                    "R8w Secondary Frame (${value.size}B — non-alert)"
                }
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristic.uuid,
                    bytes = value,
                    parseSummary = summary,
                    isParserMatch = true
                )
            }
            return
        }

        val isKnownSecondaryChar = UnidenPacketParser.isKnownR8wSecondaryCharacteristic(characteristic.uuid)
        val matchesActive = notifyCharacteristic?.uuid == characteristic.uuid
        val matchesKnown = UnidenPacketParser.isR8wAlertsCharacteristic(characteristic.uuid) ||
            UnidenPacketParser.matchesShortUuid(characteristic.uuid, UnidenPacketParser.NOTIFY_CHAR_SHORT_UUID) ||
            characteristic.uuid == UnidenPacketParser.NUS_TX_NOTIFY_UUID
        val hasUnidenFrameHeader = !isKnownSecondaryChar &&
            value.size >= 4 &&
            value[0] == 0xAA.toByte() &&
            value[1] == 0x55.toByte()
        val isAsciiCsv = !isKnownSecondaryChar && UnidenPacketParser.looksLikeAsciiCsvFrame(value)
        val isAlertClear = !isKnownSecondaryChar && UnidenPacketParser.isR8wAlertClearFrame(value)

        // Log EVERY incoming notification packet BEFORE filtering so unmapped UUIDs or unparsed
        // byte frames are immediately visible in the raw Hex diagnostic view.
        if (!matchesActive && !matchesKnown && !hasUnidenFrameHeader && !isAsciiCsv && !isAlertClear) {
            if (!isKnownSecondaryChar || BlePacketLogger.isVerboseRawBleDebugEnabled()) {
                BlePacketLogger.logPacket(
                    direction = BlePacketDirection.RX_NOTIFY,
                    characteristicUuid = characteristic.uuid,
                    bytes = value,
                    parseSummary = "Unmapped UUID (missed by active filter)",
                    isParserMatch = false
                )
            }
            return
        }
        if (!matchesActive && !isKnownSecondaryChar && (matchesKnown || hasUnidenFrameHeader || isAsciiCsv || isAlertClear)) {
            notifyCharacteristic = characteristic
            val reason = when {
                UnidenPacketParser.isR8wAlertsCharacteristic(characteristic.uuid) -> "R8w 6EB675AB"
                isAlertClear -> "R8w Alert Clear"
                isAsciiCsv -> "ASCII CSV frame"
                else -> "0xAA55 frame"
            }
            RadarAppState.appendLog(
                "R8 BLE",
                "Promoted alert characteristic ${BlePacketLogger.shortUuid(characteristic.uuid)} on $reason"
            )
        }

        packetCounter++

        // Delegate frame checksum validation, model capability normalization (R4/R8/R9),
        // detector internal GPS speed/altitude extraction, raw hex logging, and bogey emission to UnidenAdapter.
        unidenAdapter.onBleNotification(characteristic.uuid, value)
    }

    @SuppressLint("MissingPermission")
    private fun requestMtuWithSafetyFallback(g: BluetoothGatt) {
        if (mtuRequested) {
            maybeMarkGattReady(g)
            return
        }
        mtuRequested = true
        val requested = runCatching { g.requestMtu(247) }.getOrDefault(false)
        if (!requested) {
            mtuCompleted = true
            maybeMarkGattReady(g)
            return
        }
        mtuTimeoutJob?.cancel()
        mtuTimeoutJob = scope.launch {
            delay(MTU_SAFETY_TIMEOUT_MS)
            if (gatt === g && !mtuCompleted) {
                mtuCompleted = true
                RadarAppState.appendLog("R8 BLE", "ATT MTU callback timed out — marking GATT ready")
                maybeMarkGattReady(g)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun maybeMarkGattReady(g: BluetoothGatt) {
        if (gatt !== g) return
        if (!cccdCompleted || !mtuCompleted || isGattReady) return
        isGattHandshakeActive = false
        isGattReady = true
        val pendingCount = synchronized(pendingTxQueue) { pendingTxQueue.size }
        RadarAppState.appendLog(
            "R8 BLE",
            "GATT handshake ready (CCCD + MTU complete; flushing $pendingCount queued TX)"
        )
        if (pendingCount > 0) {
            scheduleOrDrainNextTxCommand(g)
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
            var queueDrained = false
            var mySeq = 0L
            val next = synchronized(pendingCccdQueue) {
                if (descriptorWriteInFlight) return
                val ch = pendingCccdQueue.removeFirstOrNull()
                if (ch == null) {
                    queueDrained = true
                    null
                } else {
                    descriptorWriteInFlight = true
                    cccdSequenceId++
                    mySeq = cccdSequenceId
                    ch
                }
            }
            if (queueDrained || next == null) {
                cccdCompleted = true
                requestMtuWithSafetyFallback(g)
                return
            }
            val initiated = enableNotify(g, next)
            if (initiated) {
                cccdTimeoutJob?.cancel()
                cccdTimeoutJob = scope.launch {
                    delay(CCCD_SAFETY_TIMEOUT_MS)
                    val stalled = synchronized(pendingCccdQueue) {
                        if (descriptorWriteInFlight && cccdSequenceId == mySeq) {
                            descriptorWriteInFlight = false
                            true
                        } else {
                            false
                        }
                    }
                    if (stalled && gatt === g) {
                        drainNextCccdSubscription(g)
                    }
                }
                return
            }
            synchronized(pendingCccdQueue) {
                if (cccdSequenceId == mySeq) {
                    descriptorWriteInFlight = false
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableNotify(g: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean {
        g.setCharacteristicNotification(ch, true)
        val desc = ch.getDescriptor(UnidenPacketParser.CCCD_UUID)
        if (desc == null) {
            if (UnidenPacketParser.isR8wCommandRespCharacteristic(ch.uuid)) {
                val short = BlePacketLogger.shortUuid(ch.uuid)
                BlePacketLogger.logEvent(
                    summary = "CCCD 0x2902 missing on $short",
                    characteristicLabel = short
                )
                RadarAppState.appendLog("R8 BLE", "CCCD 0x2902 missing on $short", isWarning = true)
            }
            return false
        }
        val enableValue = when {
            UnidenPacketParser.isR8wCommandRespCharacteristic(ch.uuid) ->
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0 &&
                (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 ->
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            else ->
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
