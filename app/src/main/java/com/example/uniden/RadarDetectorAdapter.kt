package com.example.uniden

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

typealias Bogey = com.example.state.Bogey
typealias DetectorCapabilities = com.example.state.DetectorCapabilities
typealias DetectorCommand = com.example.state.DetectorCommand
typealias AdapterType = com.example.state.AdapterType
typealias DetectorAdapterState = com.example.state.DetectorAdapterState
typealias UnidenDetectorModel = com.example.state.UnidenDetectorModel

/**
 * SharedPreferences persistence helper for [AdapterType] (`AUTO`, `UNIDEN`, `V1_GEN2`),
 * last-paired BLE MAC address, GATT service/characteristic UUID, and Uniden model selection.
 *
 * Strictly preserves legacy `preferred_r8_address` key compatibility so existing settings and
 * Phase 9 Valentine One Gen2 ESP adapters require zero preference migration.
 */
object DetectorAdapterPrefs {
    const val PREFS_FILE_NAME: String = "radar_hud_detector_adapter_prefs"
    const val KEY_ADAPTER_TYPE: String = "adapter_type"
    const val KEY_PREFERRED_R8_ADDRESS: String = "preferred_r8_address"
    const val KEY_LAST_PAIRED_BLE_MAC: String = "last_paired_ble_mac"
    const val KEY_LAST_PAIRED_BLE_UUID: String = "last_paired_ble_uuid"
    const val KEY_UNIDEN_MODEL: String = "uniden_detector_model"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE)

    fun getAdapterType(context: Context): AdapterType {
        val raw = prefs(context).getString(KEY_ADAPTER_TYPE, AdapterType.AUTO.storageKey)
        return AdapterType.fromStorageName(raw)
    }

    fun setAdapterType(context: Context, type: AdapterType) {
        prefs(context).edit()
            .putString(KEY_ADAPTER_TYPE, type.storageKey)
            .apply()
    }

    fun getLastPairedBleMac(context: Context): String {
        val p = prefs(context)
        return p.getString(KEY_LAST_PAIRED_BLE_MAC, null)?.takeIf { it.isNotBlank() }
            ?: p.getString(KEY_PREFERRED_R8_ADDRESS, "").orEmpty()
    }

    fun getLastPairedBleUuid(context: Context): String {
        return prefs(context).getString(KEY_LAST_PAIRED_BLE_UUID, "").orEmpty()
    }

    fun saveLastPairedBleEndpoint(
        context: Context,
        macAddress: String,
        serviceOrCharUuid: String? = null,
        adapterType: AdapterType? = null
    ) {
        val cleanMac = macAddress.trim()
        val editor = prefs(context).edit()
            .putString(KEY_LAST_PAIRED_BLE_MAC, cleanMac)
            .putString(KEY_PREFERRED_R8_ADDRESS, cleanMac)
        if (!serviceOrCharUuid.isNullOrBlank()) {
            editor.putString(KEY_LAST_PAIRED_BLE_UUID, serviceOrCharUuid.trim())
        }
        if (adapterType != null) {
            editor.putString(KEY_ADAPTER_TYPE, adapterType.storageKey)
        }
        editor.apply()
    }

    fun getPersistedUnidenModel(context: Context): UnidenDetectorModel {
        val raw = prefs(context).getString(KEY_UNIDEN_MODEL, UnidenDetectorModel.R8.name)
        return UnidenDetectorModel.fromStorageName(raw)
    }

    fun setPersistedUnidenModel(context: Context, model: UnidenDetectorModel) {
        prefs(context).edit()
            .putString(KEY_UNIDEN_MODEL, model.name)
            .apply()
    }
}

/**
 * Abstract hardware-agnostic radar detector adapter contract.
 *
 * Provides:
 * - Lifecycle & command entry points: [connect], [disconnect], [sendCommand]
 * - Deduplicated listener registration: [onBogeyFrame], [onStateChange]
 * - Headless test injection hook: [feedRawPacketForTest]
 * - Shared `5,000ms` BLE heartbeat watchdog that transitions `CONNECTED -> STALE` and clears
 *   active bogeys when keepalives lapse, followed by `3,000ms` backoff recovery (`STALE -> RECONNECTING`)
 * - Frame checksum & structure validator ([validateFrameChecksum]) that drops malformed packets
 *   cleanly before parsing.
 */
abstract class RadarDetectorAdapter(
    protected val scope: CoroutineScope? = null,
    protected val watchdogTimeoutMs: Long = HEARTBEAT_WATCHDOG_TIMEOUT_MS,
    protected val reconnectBackoffMs: Long = RECONNECT_BACKOFF_DELAY_MS
) {
    companion object {
        const val HEARTBEAT_WATCHDOG_TIMEOUT_MS: Long = 5_000L
        const val RECONNECT_BACKOFF_DELAY_MS: Long = 3_000L

        /**
         * Computes an 8-bit additive checksum (`sum(bytes) & 0xFF`).
         */
        fun computeAdditiveChecksum(bytes: ByteArray, length: Int = bytes.size): Byte {
            var sum = 0
            val bound = length.coerceIn(0, bytes.size)
            for (i in 0 until bound) {
                sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFF
            }
            return sum.toByte()
        }

        /**
         * Computes an 8-bit XOR checksum (`xor(bytes) & 0xFF`).
         */
        fun computeXorChecksum(bytes: ByteArray, startOffset: Int = 0, endExclusive: Int = bytes.size): Byte {
            var xor = 0
            val start = startOffset.coerceIn(0, bytes.size)
            val end = endExclusive.coerceIn(start, bytes.size)
            for (i in start until end) {
                xor = (xor xor (bytes[i].toInt() and 0xFF)) and 0xFF
            }
            return xor.toByte()
        }
    }

    abstract val adapterType: AdapterType
    abstract val capabilities: DetectorCapabilities

    private val stateLock = Any()
    private val bogeyListeners = CopyOnWriteArrayList<(List<Bogey>) -> Unit>()
    private val stateListeners = CopyOnWriteArrayList<(DetectorAdapterState) -> Unit>()

    @Volatile
    private var _state: DetectorAdapterState = DetectorAdapterState.DISCONNECTED
    val state: DetectorAdapterState get() = _state
    val currentState: DetectorAdapterState get() = _state

    @Volatile
    private var _activeBogeys: List<Bogey> = emptyList()
    val activeBogeys: List<Bogey> get() = _activeBogeys

    @Volatile
    private var lastValidPacketAtMs: Long = 0L
    val lastValidPacketTimestampMs: Long get() = lastValidPacketAtMs

    @Volatile
    private var lastRawGattNotificationAtMs: Long = 0L
    val lastRawGattNotificationTimestampMs: Long get() = lastRawGattNotificationAtMs

    @Volatile
    private var lastParsedFrameAtMs: Long = 0L
    val lastParsedFrameTimestampMs: Long get() = lastParsedFrameAtMs

    @Volatile
    private var staleEnteredAtMs: Long = 0L

    @Volatile
    private var virtualClockMs: Long = 0L

    private val _validPacketCount = AtomicLong(0L)
    val validPacketCount: Long get() = _validPacketCount.get()

    private val _droppedPacketCount = AtomicLong(0L)
    val droppedPacketCount: Long get() = _droppedPacketCount.get()

    private var watchdogJob: Job? = null
    private var reconnectBackoffJob: Job? = null

    abstract fun connect()

    abstract fun disconnect()

    abstract fun sendCommand(cmd: DetectorCommand): Boolean

    /**
     * Subscribes to normalized [Bogey] frames with strict listener deduplication.
     */
    fun onBogeyFrame(cb: (List<Bogey>) -> Unit) {
        synchronized(bogeyListeners) {
            if (!bogeyListeners.contains(cb)) {
                bogeyListeners.add(cb)
            }
        }
    }

    fun removeBogeyFrameListener(cb: (List<Bogey>) -> Unit) {
        synchronized(bogeyListeners) {
            bogeyListeners.remove(cb)
        }
    }

    /**
     * Subscribes to [DetectorAdapterState] transitions with strict listener deduplication.
     */
    fun onStateChange(cb: (DetectorAdapterState) -> Unit) {
        synchronized(stateListeners) {
            if (!stateListeners.contains(cb)) {
                stateListeners.add(cb)
            }
        }
    }

    fun removeStateChangeListener(cb: (DetectorAdapterState) -> Unit) {
        synchronized(stateListeners) {
            stateListeners.remove(cb)
        }
    }

    fun clearListeners() {
        cancelWatchdogJobs()
        synchronized(bogeyListeners) { bogeyListeners.clear() }
        synchronized(stateListeners) { stateListeners.clear() }
    }

    fun bogeyListenerCount(): Int = bogeyListeners.size

    fun stateListenerCount(): Int = stateListeners.size

    /**
     * Headless packet replay entry point for offline unit tests.
     * Validates frame checksum/structure first; drops malformed frames cleanly and transitions
     * valid frames to [DetectorAdapterState.CONNECTED] while resetting the 5,000ms watchdog.
     */
    open fun feedRawPacketForTest(bytes: ByteArray) {
        val nowMs = currentClockMs()
        ingestRawPacket(bytes = bytes, characteristicUuid = null, nowMs = nowMs)
    }

    protected fun currentClockMs(): Long {
        return if (virtualClockMs > 0L) virtualClockMs else System.currentTimeMillis()
    }

    /**
     * Validates frame structure and checksum before parsing.
     * Subclasses override or extend this to enforce protocol-specific framing & checksum rules.
     */
    open fun validateFrameChecksum(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return true
    }

    /**
     * Subclass hook invoked only after [validateFrameChecksum] succeeds.
     * Returns the normalized list of active [Bogey]s represented by [bytes] (empty list for
     * idle heartbeats/clear packets), or `null` if the packet is a non-alert auxiliary frame
     * (e.g., GPS/POI telemetry) that keeps the heartbeat alive without changing bogey state.
     */
    protected abstract fun parseValidatedPacket(
        bytes: ByteArray,
        characteristicUuid: UUID? = null
    ): List<Bogey>?

    /**
     * Optional hook invoked when the `5,000ms` heartbeat watchdog transitions from
     * [DetectorAdapterState.CONNECTED] to [DetectorAdapterState.STALE], providing exact
     * elapsed times since the last raw GATT notification vs. last parsed protocol frame.
     */
    protected open fun onWatchdogStaleTriggered(
        msSinceLastRawNotify: Long,
        msSinceLastParsedFrame: Long
    ) {}

    /**
     * Optional hook invoked when the watchdog transitions from [DetectorAdapterState.STALE]
     * to [DetectorAdapterState.RECONNECTING] after the `3,000ms` backoff.
     */
    protected open fun onWatchdogReconnectTriggered() {}

    /**
     * Records live GATT link activity from ANY valid incoming BLE notification/heartbeat
     * (including unmapped or secondary status frames) so bursts of auxiliary frames never
     * starve the 5-second stale-packet watchdog into false reconnects.
     */
    protected fun recordRawGattActivity(nowMs: Long = currentClockMs()) {
        if (nowMs > lastRawGattNotificationAtMs) {
            lastRawGattNotificationAtMs = nowMs
        }
        val activeState = _state
        if (activeState == DetectorAdapterState.CONNECTED || activeState == DetectorAdapterState.STALE) {
            recordValidHeartbeat(nowMs)
        }
    }

    protected fun ingestRawPacket(
        bytes: ByteArray,
        characteristicUuid: UUID? = null,
        nowMs: Long = currentClockMs()
    ): Boolean {
        if (!validateFrameChecksum(bytes)) {
            _droppedPacketCount.incrementAndGet()
            onMalformedPacketDropped(bytes, characteristicUuid)
            return false
        }

        _validPacketCount.incrementAndGet()
        if (nowMs > lastRawGattNotificationAtMs) {
            lastRawGattNotificationAtMs = nowMs
        }
        lastParsedFrameAtMs = nowMs
        recordValidHeartbeat(nowMs)
        val parsedBogeys = parseValidatedPacket(bytes, characteristicUuid)
        if (parsedBogeys != null) {
            val normalizedBogeys = normalizeBogeysForCapabilities(parsedBogeys)
            publishBogeyFrame(normalizedBogeys)
        }
        return true
    }

    protected open fun onMalformedPacketDropped(
        bytes: ByteArray,
        characteristicUuid: UUID?
    ) {
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = characteristicUuid,
            bytes = bytes,
            parseSummary = "Dropped malformed packet (${bytes.size}B — failed checksum/framing validation)",
            isParserMatch = false
        )
    }

    /**
     * Enforces capability constraints on every emitted [Bogey] (e.g., forcing
     * `direction = RadarDirection.UNKNOWN` when `capabilities.supportsArrows == false`
     * and `frequencyMhz = null` when `capabilities.supportsFrequency == false`).
     */
    protected fun normalizeBogeysForCapabilities(bogeys: List<Bogey>): List<Bogey> {
        if (bogeys.isEmpty()) return emptyList()
        val caps = capabilities
        return bogeys.map { bogey ->
            val dir = if (caps.supportsArrows) bogey.direction else com.example.state.RadarDirection.UNKNOWN
            val freq = if (caps.supportsFrequency && bogey.band != com.example.state.RadarBand.LASER) {
                bogey.frequencyMhz
            } else {
                null
            }
            val strength = bogey.signalStrength.coerceIn(1, 8)
            if (dir == bogey.direction && freq == bogey.frequencyMhz && strength == bogey.signalStrength) {
                bogey
            } else {
                bogey.copy(
                    frequencyMhz = freq,
                    signalStrength = strength,
                    direction = dir
                )
            }
        }
    }

    protected fun publishBogeyFrame(bogeys: List<Bogey>) {
        _activeBogeys = bogeys
        for (listener in bogeyListeners) {
            listener(bogeys)
        }
    }

    protected fun transitionToState(newState: DetectorAdapterState) {
        val changed: Boolean
        synchronized(stateLock) {
            if (_state == newState) {
                changed = false
            } else {
                _state = newState
                changed = true
            }
        }
        if (newState == DetectorAdapterState.DISCONNECTED) {
            cancelWatchdogJobs()
            if (_activeBogeys.isNotEmpty()) {
                publishBogeyFrame(emptyList())
            }
        }
        if (changed) {
            for (listener in stateListeners) {
                listener(newState)
            }
        }
    }

    protected fun recordValidHeartbeat(nowMs: Long = currentClockMs()) {
        lastValidPacketAtMs = nowMs
        staleEnteredAtMs = 0L
        reconnectBackoffJob?.cancel()
        reconnectBackoffJob = null
        if (_state != DetectorAdapterState.CONNECTED) {
            transitionToState(DetectorAdapterState.CONNECTED)
        }
        armWatchdogCoroutine(nowMs)
    }

    private fun armWatchdogCoroutine(packetAtMs: Long) {
        val activeScope = scope ?: return
        watchdogJob?.cancel()
        watchdogJob = activeScope.launch {
            delay(watchdogTimeoutMs)
            val nowMs = currentClockMs().coerceAtLeast(packetAtMs + watchdogTimeoutMs)
            evaluateWatchdogAt(nowMs)
        }
    }

    private fun scheduleReconnectBackoffCoroutine(staleAtMs: Long) {
        val activeScope = scope ?: return
        reconnectBackoffJob?.cancel()
        reconnectBackoffJob = activeScope.launch {
            delay(reconnectBackoffMs)
            val nowMs = currentClockMs().coerceAtLeast(staleAtMs + reconnectBackoffMs)
            evaluateWatchdogAt(nowMs)
        }
    }

    protected fun cancelWatchdogJobs() {
        watchdogJob?.cancel()
        watchdogJob = null
        reconnectBackoffJob?.cancel()
        reconnectBackoffJob = null
    }

    /**
     * Evaluates the `5,000ms` stale heartbeat watchdog and `3,000ms` reconnect backoff at [nowMs].
     *
     * - When `state == CONNECTED` and `(nowMs - lastValidPacketAtMs) >= 5,000ms`:
     *   transitions to `STALE`, clears active bogeys (`emptyList()`), and arms `3,000ms` backoff.
     * - When `state == STALE` and `(nowMs - staleEnteredAtMs) >= 3,000ms`:
     *   transitions to `RECONNECTING` and triggers [onWatchdogReconnectTriggered].
     */
    fun evaluateWatchdogAt(nowMs: Long = currentClockMs()): DetectorAdapterState {
        if (virtualClockMs > 0L && nowMs > virtualClockMs) {
            virtualClockMs = nowMs
        }
        when (_state) {
            DetectorAdapterState.CONNECTED -> {
                if (lastValidPacketAtMs > 0L && (nowMs - lastValidPacketAtMs) >= watchdogTimeoutMs) {
                    val msSinceRaw = if (lastRawGattNotificationAtMs > 0L) {
                        (nowMs - lastRawGattNotificationAtMs).coerceAtLeast(0L)
                    } else {
                        (nowMs - lastValidPacketAtMs).coerceAtLeast(0L)
                    }
                    val msSinceParsed = if (lastParsedFrameAtMs > 0L) {
                        (nowMs - lastParsedFrameAtMs).coerceAtLeast(0L)
                    } else {
                        -1L
                    }
                    staleEnteredAtMs = lastValidPacketAtMs + watchdogTimeoutMs
                    publishBogeyFrame(emptyList())
                    transitionToState(DetectorAdapterState.STALE)
                    onWatchdogStaleTriggered(
                        msSinceLastRawNotify = msSinceRaw,
                        msSinceLastParsedFrame = msSinceParsed
                    )
                    // If nowMs already exceeds both watchdogTimeoutMs AND reconnectBackoffMs, stay
                    // at STALE first unless evaluateWatchdogAt is called again or explicitly advanced,
                    // OR schedule the backoff coroutine.
                    scheduleReconnectBackoffCoroutine(staleEnteredAtMs)
                }
            }
            DetectorAdapterState.STALE -> {
                val baseStaleMs = if (staleEnteredAtMs > 0L) staleEnteredAtMs else nowMs
                if ((nowMs - baseStaleMs) >= reconnectBackoffMs) {
                    transitionToState(DetectorAdapterState.RECONNECTING)
                    onWatchdogReconnectTriggered()
                }
            }
            DetectorAdapterState.DISCONNECTED,
            DetectorAdapterState.RECONNECTING -> Unit
        }
        return _state
    }

    /**
     * Advances the adapter's deterministic test clock by [deltaMs] and evaluates watchdog
     * transitions (`CONNECTED -> STALE` at `5,000ms`, `STALE -> RECONNECTING` after `3,000ms`).
     */
    fun advanceWatchdogForTest(deltaMs: Long): DetectorAdapterState {
        val base = if (virtualClockMs > 0L) {
            virtualClockMs
        } else if (lastValidPacketAtMs > 0L) {
            lastValidPacketAtMs
        } else {
            System.currentTimeMillis()
        }
        virtualClockMs = base + deltaMs.coerceAtLeast(0L)
        return evaluateWatchdogAt(virtualClockMs)
    }
}
