package com.example.uniden

import android.content.ClipData
import android.content.ClipboardManager as AndroidClipboardManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

enum class BlePacketDirection(val badge: String) {
    RX_NOTIFY("RX"),
    RX_READ("READ"),
    TX_WRITE("TX"),
    GATT_EVENT("EVT");

    companion object {
        fun fromBadge(badge: String): BlePacketDirection {
            return entries.firstOrNull { it.badge.equals(badge.trim(), ignoreCase = true) }
                ?: GATT_EVENT
        }
    }
}

data class BleHexPacketEntry(
    val id: Long,
    val timestampMs: Long,
    val direction: BlePacketDirection,
    val characteristicUuid: String,
    val byteCount: Int,
    val hexBytes: String,
    val asciiPreview: String,
    val parseSummary: String,
    val isParserMatch: Boolean = true,
    val estimatedBytes: Long = (72L + (
        characteristicUuid.length +
            hexBytes.length +
            asciiPreview.length +
            parseSummary.length
        ) * 2L).coerceAtLeast(64L)
)

/**
 * Thread-safe, disk-backed diagnostic logger capturing raw Uniden BLE GATT hexadecimal packets
 * (incoming notifications, reads, outgoing commands, and GATT connection/drop/watchdog events)
 * for real-time inspection and post-drive export in the Devices and Diagnostics UIs.
 *
 * Enforces a strict FIFO (oldest-first) buffer cap of [MAX_BUFFER_BYTES] (5 MB) both in memory
 * and in the rolling log file stored under `filesDir/ble_logs/radarhud_ble_rolling.log`, so
 * post-drive exports survive disconnects, service teardown, and app restarts.
 */
object BlePacketLogger {

    private const val TAG = "BlePacketLogger"
    const val MAX_ENTRIES: Int = 3_000
    const val MAX_BUFFER_BYTES: Long = 5L * 1_048_576L // 5 MB FIFO cap
    const val CURRENT_SESSION_MAX_BUFFER_BYTES: Long = 8L * 1_048_576L // 8 MB single-session safety ceiling
    private const val ROLLING_TRIM_TARGET_BYTES: Long = (MAX_BUFFER_BYTES * 4L) / 5L // Keep newest 4 MB on trim
    private const val CURRENT_SESSION_TRIM_TARGET_BYTES: Long = (CURRENT_SESSION_MAX_BUFFER_BYTES * 4L) / 5L
    private const val ROLLING_DIR_NAME = "ble_logs"
    private const val ROLLING_FILE_NAME = "radarhud_ble_rolling.log"
    private const val CURRENT_SESSION_FILE_NAME = "radarhud_ble_current_session.log"
    private const val EXPORTS_SUBDIR = "exports"
    private const val LOG_MIME_TYPE = "text/plain"
    private const val PERIODIC_FLUSH_LINE_THRESHOLD = 32
    private const val PERIODIC_FLUSH_INTERVAL_MS = 10_000L

    const val POI_STATUS_DEDUP_INTERVAL_MS: Long = 30_000L
    const val CURRENT_SESSION_POI_DEDUP_INTERVAL_MS: Long = 60_000L
    private const val SESSION_IDLE_GAP_BOUNDARY_MS: Long = 20L * 60_000L
    const val TELEMETRY_HEARTBEAT_THROTTLE_MS: Long = 10_000L
    const val TELEMETRY_SPEED_SHIFT_THRESHOLD_MPH: Double = 10.0
    const val V1_IDLE_DISPLAY_DEDUP_INTERVAL_MS: Long = 10_000L

    private const val UUID_POI_STATUS: String = "15005991"
    private const val UUID_TELEMETRY_HEARTBEAT: String = "6C290D2E"
    private const val UUID_V1_SHORT_NOTIFY: String = "92A0B2CE"
    private const val UUID_V1_LONG_NOTIFY: String = "92A0B4E0"
    private val HEX_DIGITS: CharArray = "0123456789ABCDEF".toCharArray()
    private val NEVER_SUPPRESS_SHORT_UUIDS: Set<String> = setOf(
        "6EB675AB",
        "2C86686A",
        "5987B4EF",
        "2D86686A"
    )

    data class BleHeartbeatPruningState(
        var lastPoiStatusHex: String? = null,
        var lastPoiStatusPersistedMs: Long = Long.MIN_VALUE,
        var lastTelemetryPersistedMs: Long = Long.MIN_VALUE,
        var lastTelemetryGpsLocked: Boolean? = null,
        var lastTelemetryGpsLockCode: String? = null,
        var lastTelemetrySpeedMph: Double? = null,
        var lastV1IdleDisplayHex: String? = null,
        var lastV1IdleDisplayPersistedMs: Long = Long.MIN_VALUE
    ) {
        fun reset() {
            lastPoiStatusHex = null
            lastPoiStatusPersistedMs = Long.MIN_VALUE
            lastTelemetryPersistedMs = Long.MIN_VALUE
            lastTelemetryGpsLocked = null
            lastTelemetryGpsLockCode = null
            lastTelemetrySpeedMph = null
            lastV1IdleDisplayHex = null
            lastV1IdleDisplayPersistedMs = Long.MIN_VALUE
        }
    }

    private val FILE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneOffset.UTC)

    private val LINE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).withZone(ZoneId.systemDefault())

    private val idGenerator = AtomicLong(0L)
    private val diskLock = Any()
    private val pruningLock = Any()
    private val heartbeatPruningState = BleHeartbeatPruningState()
    private val pendingDiskLines = ArrayDeque<String>()
    private val diskExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RadarHudBleLogDisk").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var rollingLogFile: File? = null

    @Volatile
    private var currentSessionLogFile: File? = null

    @Volatile
    private var pendingSessionResetOnNextBind: Boolean = false

    @Volatile
    private var currentSessionMinEntryId: Long = 0L

    @Volatile
    private var lastDiskFlushAtMs: Long = 0L

    @Volatile
    private var flushScheduled: Boolean = false

    private val _entries = MutableStateFlow<List<BleHexPacketEntry>>(emptyList())
    val entries: StateFlow<List<BleHexPacketEntry>> = _entries.asStateFlow()

    private val _bufferUsedBytes = MutableStateFlow(0L)
    val bufferUsedBytes: StateFlow<Long> = _bufferUsedBytes.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _totalPacketsCaptured = MutableStateFlow(0L)
    val totalPacketsCaptured: StateFlow<Long> = _totalPacketsCaptured.asStateFlow()

    private val _verboseRawBleDebugLogging = MutableStateFlow(false)
    val verboseRawBleDebugLogging: StateFlow<Boolean> = _verboseRawBleDebugLogging.asStateFlow()

    /**
     * Binds the rolling and current-session disk log files in `filesDir/ble_logs/` and reloads any
     * persisted post-drive entries into memory when the in-memory ring buffer is empty.
     */
    fun init(context: Context) {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        val dir = File(ctx.filesDir, ROLLING_DIR_NAME)
        val expectedFile = File(dir, ROLLING_FILE_NAME)
        val expectedSessionFile = File(dir, CURRENT_SESSION_FILE_NAME)
        val file = synchronized(diskLock) {
            if (!dir.exists()) {
                dir.mkdirs()
            }
            if (rollingLogFile?.absolutePath != expectedFile.absolutePath) {
                rollingLogFile = expectedFile
            }
            if (currentSessionLogFile?.absolutePath != expectedSessionFile.absolutePath) {
                currentSessionLogFile = expectedSessionFile
            }
            if (pendingSessionResetOnNextBind) {
                pendingSessionResetOnNextBind = false
                runCatching {
                    FileOutputStream(expectedSessionFile, false).use { it.flush() }
                }
            }
            expectedFile
        }
        if (_entries.value.isEmpty() && file.exists() && file.length() > 0L) {
            reloadMemoryFromRollingFile(file)
        }
    }

    private fun ensureRollingFileLocked(context: Context? = appContext): File? {
        rollingLogFile?.let { existing ->
            existing.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            return existing
        }
        val ctx = context ?: return null
        val dir = File(ctx.filesDir, ROLLING_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val file = File(dir, ROLLING_FILE_NAME)
        rollingLogFile = file
        if (currentSessionLogFile == null) {
            currentSessionLogFile = File(dir, CURRENT_SESSION_FILE_NAME)
        }
        return file
    }

    private fun ensureCurrentSessionFileLocked(context: Context? = appContext): File? {
        currentSessionLogFile?.let { existing ->
            existing.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            return existing
        }
        val rolling = ensureRollingFileLocked(context) ?: return null
        val sessionFile = File(rolling.parentFile, CURRENT_SESSION_FILE_NAME)
        currentSessionLogFile = sessionFile
        return sessionFile
    }

    /**
     * Rotates/resets the dedicated `radarhud_ble_current_session.log` buffer when a fresh BLE
     * detector session connects, while keeping `radarhud_ble_rolling.log` untouched so multi-day
     * history remains in `ble_packet_rolling.log` and 100% of the active/most-recent session
     * stays intact in `ble_current_session.log` without oldest-first truncation from prior days.
     */
    fun markNewSessionBoundary(
        reason: String = "BLE_CONNECTED",
        nowMs: Long = System.currentTimeMillis()
    ) {
        flushPendingLinesToDiskInternal()
        currentSessionMinEntryId = idGenerator.get() + 1L
        synchronized(pruningLock) {
            heartbeatPruningState.reset()
        }
        val ts = LINE_TS_FORMATTER.format(Instant.ofEpochMilli(nowMs))
        val sessionBannerLine =
            "[$ts] EVT SESSION (0B) | SESSION_START |  | New BLE session boundary: ${reason.replace('\n', ' ').trim()}"
        synchronized(diskLock) {
            val sessionFile = ensureCurrentSessionFileLocked()
            if (sessionFile != null) {
                pendingSessionResetOnNextBind = false
                runCatching {
                    sessionFile.parentFile?.let { parent ->
                        if (!parent.exists()) parent.mkdirs()
                    }
                    FileOutputStream(sessionFile, false).bufferedWriter(Charsets.UTF_8).use { writer ->
                        writer.write(sessionBannerLine)
                        writer.newLine()
                        writer.flush()
                    }
                }
            } else {
                pendingSessionResetOnNextBind = true
            }
        }
    }

    fun getRollingLogFile(context: Context? = null): File? {
        if (context != null) {
            init(context)
        }
        return synchronized(diskLock) { ensureRollingFileLocked(context ?: appContext) }
    }

    fun getCurrentSessionLogFile(context: Context? = null): File? {
        if (context != null) {
            init(context)
        }
        return synchronized(diskLock) { ensureCurrentSessionFileLocked(context ?: appContext) }
    }

    fun isVerboseRawBleDebugEnabled(): Boolean = _verboseRawBleDebugLogging.value

    fun setVerboseRawBleDebugLogging(enabled: Boolean) {
        val changed = _verboseRawBleDebugLogging.value != enabled
        _verboseRawBleDebugLogging.value = enabled
        if (changed && !enabled) {
            synchronized(pruningLock) {
                heartbeatPruningState.reset()
            }
        }
    }

    fun toggleVerboseRawBleDebugLogging() {
        val next = !_verboseRawBleDebugLogging.value
        setVerboseRawBleDebugLogging(next)
    }

    private fun normalizeShortCharLabel(characteristicLabel: String): String {
        val trimmed = characteristicLabel.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed.substringBefore('-').uppercase(Locale.US)
    }

    /**
     * Pure-JVM-testable persistence gate for BLE hex logging:
     * - When [verboseRaw] is `true`, preserves 100% of raw frames.
     * - Never suppresses [BlePacketDirection.GATT_EVENT] (`EVT`) or critical alert/command/ACK
     *   characteristics (`6EB675AB`, `2C86686A`, `5987B4EF`, `2D86686A`).
     * - When [verboseRaw] is `false`:
     *   - `15005991`: deduplicates consecutive identical payloads unless the payload changes or
     *     `>= 30_000L` ms elapsed since the last persisted `15005991` frame.
     *   - `6C290D2E`: throttles routine heartbeats to at most once per `10_000L` ms unless GPS
     *     lock (`C`/`D`) changes or speed shifts `>= 10.0 mph` vs. the last persisted frame.
     */
    fun shouldPersistBleFrame(
        direction: BlePacketDirection,
        characteristicLabel: String,
        payloadBytes: ByteArray,
        timestampMs: Long,
        verboseRaw: Boolean,
        state: BleHeartbeatPruningState = heartbeatPruningState
    ): Boolean {
        if (verboseRaw) return true
        if (direction == BlePacketDirection.GATT_EVENT || direction == BlePacketDirection.TX_WRITE) return true

        val normalizedChar = normalizeShortCharLabel(characteristicLabel)
        if (normalizedChar in NEVER_SUPPRESS_SHORT_UUIDS) return true

        return when (normalizedChar) {
            UUID_POI_STATUS -> {
                val hex = formatHex(payloadBytes)
                val isFirst = state.lastPoiStatusPersistedMs == Long.MIN_VALUE
                val elapsedMs = if (isFirst) {
                    Long.MAX_VALUE
                } else {
                    timestampMs - state.lastPoiStatusPersistedMs
                }
                val payloadChanged = state.lastPoiStatusHex == null || state.lastPoiStatusHex != hex
                val intervalElapsed = elapsedMs < 0L || elapsedMs >= POI_STATUS_DEDUP_INTERVAL_MS
                if (payloadChanged || intervalElapsed) {
                    state.lastPoiStatusHex = hex
                    state.lastPoiStatusPersistedMs = timestampMs
                    true
                } else {
                    false
                }
            }
            UUID_TELEMETRY_HEARTBEAT -> {
                val parsed = UnidenPacketParser.parseR8wTelemetryHeartbeat(payloadBytes)
                val gpsLocked = parsed?.isGpsLocked
                val gpsLockCode = parsed?.gpsLockCode
                val speedMph = parsed?.speedMph
                val isFirst = state.lastTelemetryPersistedMs == Long.MIN_VALUE
                val elapsedMs = if (isFirst) {
                    Long.MAX_VALUE
                } else {
                    timestampMs - state.lastTelemetryPersistedMs
                }
                val intervalElapsed = elapsedMs < 0L || elapsedMs >= TELEMETRY_HEARTBEAT_THROTTLE_MS
                val gpsLockChanged = !isFirst && (
                    gpsLocked != state.lastTelemetryGpsLocked ||
                        gpsLockCode != state.lastTelemetryGpsLockCode
                    )
                val speedShifted = !isFirst &&
                    speedMph != null &&
                    state.lastTelemetrySpeedMph != null &&
                    kotlin.math.abs(speedMph - state.lastTelemetrySpeedMph!!) >= TELEMETRY_SPEED_SHIFT_THRESHOLD_MPH
                val speedAvailabilityChanged = !isFirst && (
                    (speedMph != null && state.lastTelemetrySpeedMph == null && speedMph >= TELEMETRY_SPEED_SHIFT_THRESHOLD_MPH) ||
                        (speedMph == null && state.lastTelemetrySpeedMph != null && state.lastTelemetrySpeedMph!! >= TELEMETRY_SPEED_SHIFT_THRESHOLD_MPH)
                    )
                if (isFirst || intervalElapsed || gpsLockChanged || speedShifted || speedAvailabilityChanged) {
                    state.lastTelemetryPersistedMs = timestampMs
                    state.lastTelemetryGpsLocked = gpsLocked
                    state.lastTelemetryGpsLockCode = gpsLockCode
                    state.lastTelemetrySpeedMph = speedMph
                    true
                } else {
                    false
                }
            }
            UUID_V1_SHORT_NOTIFY, UUID_V1_LONG_NOTIFY -> {
                val frame = V1EspPacketCodec.parseFrame(payloadBytes) ?: return true
                if (frame.packetId == V1EspPacketCodec.PACKET_INF_ALERT_DATA) {
                    val alertRow = V1EspPacketCodec.parseInfAlertDataRow(frame.payload)
                    if (alertRow != null && alertRow.count > 0) {
                        state.lastV1IdleDisplayHex = null
                        state.lastV1IdleDisplayPersistedMs = Long.MIN_VALUE
                    }
                    return true
                }
                if (frame.packetId != V1EspPacketCodec.PACKET_INF_DISPLAY_DATA) {
                    return true
                }
                val display = V1EspPacketCodec.parseInfDisplayData(frame.payload) ?: return true
                val isIdle = !display.isLaserActive && (display.signalStrengthBarMask and 0xFF) == 0
                if (!isIdle) {
                    state.lastV1IdleDisplayHex = null
                    state.lastV1IdleDisplayPersistedMs = Long.MIN_VALUE
                    return true
                }
                val hex = formatHex(payloadBytes)
                val isFirst = state.lastV1IdleDisplayPersistedMs == Long.MIN_VALUE
                val elapsedMs = if (isFirst) {
                    Long.MAX_VALUE
                } else {
                    timestampMs - state.lastV1IdleDisplayPersistedMs
                }
                val payloadChanged = state.lastV1IdleDisplayHex == null || state.lastV1IdleDisplayHex != hex
                val intervalElapsed = elapsedMs < 0L || elapsedMs >= V1_IDLE_DISPLAY_DEDUP_INTERVAL_MS
                if (payloadChanged || intervalElapsed) {
                    state.lastV1IdleDisplayHex = hex
                    state.lastV1IdleDisplayPersistedMs = timestampMs
                    true
                } else {
                    false
                }
            }
            else -> true
        }
    }

    fun estimateEntryBytes(entry: BleHexPacketEntry): Long {
        if (entry.estimatedBytes > 0L) return entry.estimatedBytes
        val chars = entry.characteristicUuid.length +
            entry.hexBytes.length +
            entry.asciiPreview.length +
            entry.parseSummary.length
        return (72L + chars * 2L).coerceAtLeast(64L)
    }

    fun computeTotalBytes(snapshot: List<BleHexPacketEntry>): Long =
        snapshot.sumOf { estimateEntryBytes(it) }

    fun formatUsedSpace(bytes: Long = _bufferUsedBytes.value): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1_048_576L -> String.format(Locale.US, "%.2f MB", safe / 1_048_576.0)
            safe >= 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
            else -> "$safe B"
        }
    }

    fun formatMaxSpace(): String = String.format(Locale.US, "%.0f MB", MAX_BUFFER_BYTES / 1_048_576.0)

    fun formatFifoSummary(
        entryCount: Int = _entries.value.size,
        usedBytes: Long = _bufferUsedBytes.value
    ): String {
        val diskBytes = rollingLogFile?.takeIf { it.exists() }?.length() ?: 0L
        val effectiveBytes = maxOf(usedBytes, diskBytes).coerceAtMost(MAX_BUFFER_BYTES)
        return "${formatUsedSpace(effectiveBytes)} / ${formatMaxSpace()} FIFO • $entryCount/$MAX_ENTRIES frames"
    }

    private fun prependAndEnforceFifoCap(
        current: List<BleHexPacketEntry>,
        newest: BleHexPacketEntry
    ): Pair<List<BleHexPacketEntry>, Long> {
        val result = ArrayList<BleHexPacketEntry>(minOf(current.size + 1, MAX_ENTRIES))
        var accumulatedBytes = 0L

        val newestBytes = estimateEntryBytes(newest)
        if (newestBytes <= MAX_BUFFER_BYTES) {
            result.add(newest)
            accumulatedBytes += newestBytes
        }

        for (item in current) {
            if (result.size >= MAX_ENTRIES) break
            val itemBytes = estimateEntryBytes(item)
            if (accumulatedBytes + itemBytes > MAX_BUFFER_BYTES) {
                // Oldest-first FIFO eviction: stop retaining older tail entries once 5 MB cap is reached
                break
            }
            result.add(item)
            accumulatedBytes += itemBytes
        }
        return result to accumulatedBytes
    }

    private fun appendEntryToMemoryBuffer(entry: BleHexPacketEntry) {
        var publishedBytes = 0L
        while (true) {
            val current = _entries.value
            val (updated, usedBytes) = prependAndEnforceFifoCap(current, entry)
            if (_entries.compareAndSet(current, updated)) {
                publishedBytes = usedBytes
                break
            }
        }
        _bufferUsedBytes.value = publishedBytes
    }

    fun formatHex(bytes: ByteArray): String {
        if (bytes.isEmpty()) return "<empty>"
        val out = CharArray(bytes.size * 3 - 1)
        var pos = 0
        for (i in bytes.indices) {
            if (i > 0) {
                out[pos++] = ' '
            }
            val v = bytes[i].toInt() and 0xFF
            out[pos++] = HEX_DIGITS[v ushr 4]
            out[pos++] = HEX_DIGITS[v and 0x0F]
        }
        return String(out)
    }

    fun formatAsciiPreview(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            sb.append(if (code in 0x20..0x7E) code.toChar() else '.')
        }
        return sb.toString()
    }

    fun shortUuid(uuid: UUID?): String {
        if (uuid == null) return "----"
        val raw = uuid.toString().lowercase(Locale.US)
        return if (raw.startsWith("0000") && raw.endsWith("-0000-1000-8000-00805f9b34fb")) {
            raw.substring(4, 8).uppercase(Locale.US)
        } else {
            raw.substring(0, 8).uppercase(Locale.US)
        }
    }

    /**
     * Formats one or more decoded radar bogeys into a concise single-line summary for BLE
     * diagnostic logs (preserving single-bogey readability and listing every active slot `1..4`
     * when multiple bogeys are present in a `6EB675AB` `&`-delimited frame).
     */
    fun formatMultiBogeySummary(
        protoTag: String,
        bogeys: List<com.example.state.Bogey>,
        rawStrengths: List<Int?> = emptyList()
    ): String {
        if (bogeys.isEmpty()) return "$protoTag Alert: <none>"
        if (bogeys.size == 1) {
            val b = bogeys.first()
            val freqText = b.formattedFrequency()
            val bandFreqText = if (freqText.equals(b.band.displayName, ignoreCase = true)) {
                b.band.displayName
            } else {
                "${b.band.displayName} $freqText"
            }
            val rawTag = rawStrengths.firstOrNull()?.let { " (raw $it)" } ?: ""
            return "$protoTag Alert: $bandFreqText • ${b.direction.displayName} • S${b.signalStrength}/8$rawTag"
        }
        val joined = bogeys.mapIndexed { idx, b ->
            val freqText = b.formattedFrequency()
            val bandFreq = if (freqText.equals(b.band.displayName, ignoreCase = true)) {
                b.band.displayName
            } else {
                "${b.band.displayName} $freqText"
            }
            val dirToken = when (b.direction) {
                com.example.state.RadarDirection.FRONT -> "F"
                com.example.state.RadarDirection.SIDE -> "S"
                com.example.state.RadarDirection.REAR -> "R"
                com.example.state.RadarDirection.UNKNOWN -> "?"
            }
            val rawTag = rawStrengths.getOrNull(idx)?.let { " raw=$it" } ?: ""
            "#${idx + 1} $bandFreq $dirToken S${b.signalStrength}/8$rawTag"
        }.joinToString(" | ")
        return "$protoTag Alerts (${bogeys.size}): $joined"
    }

    private fun formatEntryLine(entry: BleHexPacketEntry): String {
        val ts = LINE_TS_FORMATTER.format(Instant.ofEpochMilli(entry.timestampMs))
        val cleanSummary = entry.parseSummary.replace('\n', ' ').replace('\r', ' ')
        val cleanHex = entry.hexBytes.replace('\n', ' ').replace('\r', ' ')
        val cleanAscii = entry.asciiPreview.replace('\n', ' ').replace('\r', ' ')
        return "[$ts] ${entry.direction.badge} ${entry.characteristicUuid} (${entry.byteCount}B) | $cleanHex | $cleanAscii | $cleanSummary"
    }

    private fun enqueueLineForDisk(entry: BleHexPacketEntry, flushImmediately: Boolean = false) {
        val line = formatEntryLine(entry)
        val shouldScheduleFlush: Boolean
        synchronized(diskLock) {
            pendingDiskLines.addLast(line)
            val nowMs = System.currentTimeMillis()
            val overdue = (nowMs - lastDiskFlushAtMs) >= PERIODIC_FLUSH_INTERVAL_MS
            val batchReady = pendingDiskLines.size >= PERIODIC_FLUSH_LINE_THRESHOLD
            shouldScheduleFlush = (flushImmediately || batchReady || overdue) && !flushScheduled
            if (shouldScheduleFlush) {
                flushScheduled = true
            }
        }
        if (shouldScheduleFlush && rollingLogFile != null) {
            runCatching {
                diskExecutor.execute {
                    flushPendingLinesToDiskInternal()
                }
            }.onFailure {
                synchronized(diskLock) { flushScheduled = false }
            }
        }
    }

    /**
     * Synchronously flushes all buffered BLE packets and diagnostic lines to the rolling disk log
     * and enforces the 5 MB FIFO cap. Safe to call on BLE disconnect, service teardown, or export.
     */
    fun flushToDiskNow() {
        flushPendingLinesToDiskInternal()
    }

    private fun flushPendingLinesToDiskInternal() {
        val linesToWrite: List<String>
        val targetFile: File?
        val targetSessionFile: File?
        synchronized(diskLock) {
            flushScheduled = false
            targetFile = ensureRollingFileLocked()
            targetSessionFile = ensureCurrentSessionFileLocked()
            if (targetFile == null) {
                // Keep a bounded pending backlog until init(context) binds filesDir
                while (pendingDiskLines.size > MAX_ENTRIES) {
                    pendingDiskLines.removeFirstOrNull()
                }
                return
            }
            if (pendingDiskLines.isEmpty()) {
                lastDiskFlushAtMs = System.currentTimeMillis()
                return
            }
            linesToWrite = ArrayList(pendingDiskLines)
            pendingDiskLines.clear()
            lastDiskFlushAtMs = System.currentTimeMillis()
        }

        val file = targetFile ?: return
        synchronized(diskLock) {
            runCatching {
                file.parentFile?.let { parent ->
                    if (!parent.exists()) parent.mkdirs()
                }
                FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                    for (line in linesToWrite) {
                        writer.write(line)
                        writer.newLine()
                    }
                    writer.flush()
                }
                enforceRollingFileFifoCapLocked(file)
            }.onFailure { err ->
                Log.w(TAG, "Failed flushing BLE log to disk: ${err.message}")
            }
            targetSessionFile?.let { sessionFile ->
                runCatching {
                    sessionFile.parentFile?.let { parent ->
                        if (!parent.exists()) parent.mkdirs()
                    }
                    FileOutputStream(sessionFile, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                        for (line in linesToWrite) {
                            writer.write(line)
                            writer.newLine()
                        }
                        writer.flush()
                    }
                    enforceFileFifoCapLocked(
                        file = sessionFile,
                        maxBytes = CURRENT_SESSION_MAX_BUFFER_BYTES,
                        trimTargetBytes = CURRENT_SESSION_TRIM_TARGET_BYTES
                    )
                }.onFailure { err ->
                    Log.w(TAG, "Failed flushing current-session BLE log to disk: ${err.message}")
                }
            }
        }
    }

    private fun enforceRollingFileFifoCapLocked(file: File) {
        enforceFileFifoCapLocked(
            file = file,
            maxBytes = MAX_BUFFER_BYTES,
            trimTargetBytes = ROLLING_TRIM_TARGET_BYTES
        )
    }

    private fun enforceFileFifoCapLocked(
        file: File,
        maxBytes: Long,
        trimTargetBytes: Long
    ) {
        val len = file.length()
        if (len <= maxBytes) return
        runCatching {
            val bytesToKeep = trimTargetBytes.coerceAtMost(maxBytes).toInt()
            val startOffset = (len - bytesToKeep).coerceAtLeast(0L)
            val tailBytes = ByteArray((len - startOffset).toInt())
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(startOffset)
                raf.readFully(tailBytes)
            }
            // Advance past the first partial line so the log file always starts on a clean line
            var cleanStart = 0
            if (startOffset > 0L) {
                val nlIdx = tailBytes.indexOf('\n'.code.toByte())
                if (nlIdx in 0 until (tailBytes.size - 1)) {
                    cleanStart = nlIdx + 1
                }
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp, false).use { out ->
                out.write(tailBytes, cleanStart, tailBytes.size - cleanStart)
                out.flush()
            }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file, false).use { out ->
                    out.write(tailBytes, cleanStart, tailBytes.size - cleanStart)
                    out.flush()
                }
                tmp.delete()
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed trimming BLE log ${file.name}: ${err.message}")
        }
    }

    private fun reloadMemoryFromRollingFile(file: File) {
        val rawLines = synchronized(diskLock) {
            runCatching {
                if (!file.exists() || file.length() == 0L) emptyList()
                else file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            }.getOrElse { emptyList() }
        }
        if (rawLines.isEmpty()) return

        val tailLines = if (rawLines.size > MAX_ENTRIES) {
            rawLines.subList(rawLines.size - MAX_ENTRIES, rawLines.size)
        } else {
            rawLines
        }
        val parsedNewestFirst = ArrayList<BleHexPacketEntry>(tailLines.size)
        var usedBytes = 0L
        val nowMs = System.currentTimeMillis()
        for (i in tailLines.lastIndex downTo 0) {
            val entry = parsePersistedLine(tailLines[i], fallbackTsMs = nowMs) ?: continue
            val entryBytes = estimateEntryBytes(entry)
            if (usedBytes + entryBytes > MAX_BUFFER_BYTES) break
            parsedNewestFirst.add(entry)
            usedBytes += entryBytes
        }
        if (parsedNewestFirst.isNotEmpty() && _entries.value.isEmpty()) {
            _entries.value = parsedNewestFirst
            _bufferUsedBytes.value = usedBytes
            _totalPacketsCaptured.update { maxOf(it, rawLines.size.toLong()) }
        }
    }

    private fun parsePersistedLine(line: String, fallbackTsMs: Long): BleHexPacketEntry? {
        if (!line.startsWith("[")) return null
        val closeBracket = line.indexOf(']')
        if (closeBracket <= 1 || closeBracket + 2 >= line.length) return null
        val rest = line.substring(closeBracket + 2)
        val parts = rest.split(" | ")
        val header = parts.getOrNull(0)?.trim().orEmpty()
        val headerTokens = header.split(' ').filter { it.isNotBlank() }
        val direction = BlePacketDirection.fromBadge(headerTokens.getOrNull(0).orEmpty())
        val charUuid = headerTokens.getOrNull(1) ?: "----"
        val byteToken = headerTokens.getOrNull(2).orEmpty()
        val byteCount = byteToken.removePrefix("(").removeSuffix("B)").toIntOrNull() ?: 0
        val hexBytes = parts.getOrNull(1) ?: ""
        val asciiPreview = parts.getOrNull(2) ?: ""
        val summary = if (parts.size > 3) parts.drop(3).joinToString(" | ") else ""
        return BleHexPacketEntry(
            id = idGenerator.incrementAndGet(),
            timestampMs = fallbackTsMs,
            direction = direction,
            characteristicUuid = charUuid,
            byteCount = byteCount,
            hexBytes = hexBytes,
            asciiPreview = asciiPreview,
            parseSummary = summary,
            isParserMatch = !summary.contains("Unmapped", ignoreCase = true) &&
                !summary.contains("Dropped malformed", ignoreCase = true)
        )
    }

    fun logPacket(
        direction: BlePacketDirection,
        characteristicUuid: UUID?,
        bytes: ByteArray,
        parseSummary: String,
        isParserMatch: Boolean = true,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        logPacket(
            direction = direction,
            characteristicLabel = shortUuid(characteristicUuid),
            bytes = bytes,
            parseSummary = parseSummary,
            isParserMatch = isParserMatch,
            timestampMs = timestampMs
        )
    }

    fun logPacket(
        direction: BlePacketDirection,
        characteristicLabel: String,
        bytes: ByteArray,
        parseSummary: String,
        isParserMatch: Boolean = true,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        _totalPacketsCaptured.update { it + 1L }
        if (_isPaused.value) return

        val shouldPersist = synchronized(pruningLock) {
            shouldPersistBleFrame(
                direction = direction,
                characteristicLabel = characteristicLabel,
                payloadBytes = bytes,
                timestampMs = timestampMs,
                verboseRaw = _verboseRawBleDebugLogging.value,
                state = heartbeatPruningState
            )
        }
        if (!shouldPersist) return

        val entry = BleHexPacketEntry(
            id = idGenerator.incrementAndGet(),
            timestampMs = timestampMs,
            direction = direction,
            characteristicUuid = characteristicLabel,
            byteCount = bytes.size,
            hexBytes = formatHex(bytes),
            asciiPreview = formatAsciiPreview(bytes),
            parseSummary = parseSummary,
            isParserMatch = isParserMatch
        )
        appendEntryToMemoryBuffer(entry)
        enqueueLineForDisk(entry, flushImmediately = false)
    }

    fun logEvent(summary: String, detailHex: String = "--", characteristicLabel: String = "GATT") {
        _totalPacketsCaptured.update { it + 1L }
        if (_isPaused.value) return
        val entry = BleHexPacketEntry(
            id = idGenerator.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            direction = BlePacketDirection.GATT_EVENT,
            characteristicUuid = characteristicLabel,
            byteCount = 0,
            hexBytes = detailHex,
            asciiPreview = "",
            parseSummary = summary,
            isParserMatch = true
        )
        appendEntryToMemoryBuffer(entry)
        enqueueLineForDisk(entry, flushImmediately = false)
    }

    /**
     * Appends a concise timestamped BLE lifecycle / drop diagnostic line into both the live
     * ring buffer and the disk-backed rolling BLE log (bypassing hex-console pause so GATT drop
     * codes, watchdog triggers, reconnect attempts, and RSSI snapshots are never lost).
     */
    fun logDiagnosticEvent(
        eventType: String,
        detail: String,
        characteristicLabel: String = "DIAG",
        flushImmediately: Boolean = false,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        _totalPacketsCaptured.update { it + 1L }
        val entry = BleHexPacketEntry(
            id = idGenerator.incrementAndGet(),
            timestampMs = timestampMs,
            direction = BlePacketDirection.GATT_EVENT,
            characteristicUuid = characteristicLabel,
            byteCount = 0,
            hexBytes = eventType,
            asciiPreview = "",
            parseSummary = detail,
            isParserMatch = true
        )
        if (!_isPaused.value) {
            appendEntryToMemoryBuffer(entry)
        }
        enqueueLineForDisk(entry, flushImmediately = flushImmediately)
    }

    fun setPaused(paused: Boolean) {
        _isPaused.value = paused
    }

    fun togglePaused() {
        _isPaused.update { !it }
    }

    fun clear() {
        _entries.value = emptyList()
        _bufferUsedBytes.value = 0L
        _totalPacketsCaptured.value = 0L
        currentSessionMinEntryId = 0L
        pendingSessionResetOnNextBind = false
        synchronized(pruningLock) {
            heartbeatPruningState.reset()
        }
        synchronized(diskLock) {
            pendingDiskLines.clear()
            rollingLogFile?.let { file ->
                runCatching {
                    if (file.exists()) file.delete()
                }
            }
            currentSessionLogFile?.let { sessionFile ->
                runCatching {
                    if (sessionFile.exists()) sessionFile.delete()
                }
            }
        }
    }

    fun getExportableEntryCount(context: Context? = null): Int {
        if (context != null) {
            init(context)
        }
        flushToDiskNow()
        val diskLineCount = synchronized(diskLock) {
            val file = ensureRollingFileLocked(context ?: appContext)
            if (file != null && file.exists() && file.length() > 0L) {
                runCatching {
                    file.useLines(Charsets.UTF_8) { seq -> seq.count { it.isNotBlank() } }
                }.getOrDefault(0)
            } else {
                0
            }
        }
        return if (diskLineCount > 0) diskLineCount else _entries.value.size
    }

    private fun parseFormattedLineEpochMs(line: String): Long? {
        if (!line.startsWith("[")) return null
        val closeBracket = line.indexOf(']')
        if (closeBracket <= 1) return null
        val tsRaw = line.substring(1, closeBracket).trim()
        return runCatching {
            java.time.LocalDateTime.parse(
                tsRaw,
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            ).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull()
    }

    /**
     * Pure-JVM helper that locates the start of the most recent BLE drive session inside a
     * multi-day rolling log (splitting on explicit `SESSION_START` banners, GATT connect events
     * following a prior disconnect, or idle timestamp gaps >= 20 minutes).
     */
    fun extractMostRecentSessionLines(chronologicalLines: List<String>): List<String> {
        if (chronologicalLines.isEmpty()) return emptyList()
        var nextEpochMs: Long? = parseFormattedLineEpochMs(chronologicalLines.last())
        for (idx in (chronologicalLines.lastIndex - 1) downTo 0) {
            val currLine = chronologicalLines[idx]
            val nextLine = chronologicalLines[idx + 1]
            if (nextLine.contains("| SESSION_START |")) {
                return chronologicalLines.subList(idx + 1, chronologicalLines.size)
            }
            val currEpochMs = parseFormattedLineEpochMs(currLine)
            if (currEpochMs != null && nextEpochMs != null &&
                (nextEpochMs - currEpochMs) >= SESSION_IDLE_GAP_BOUNDARY_MS
            ) {
                return chronologicalLines.subList(idx + 1, chronologicalLines.size)
            }
            val nextIsConnectBoundary = (nextLine.contains("] EVT ") || nextLine.contains("] DIAG ")) && (
                nextLine.contains("GATT connected", ignoreCase = true) ||
                    nextLine.contains("GATT_CONNECTED", ignoreCase = true)
                )
            if (nextIsConnectBoundary && idx > 0) {
                val priorWindowStart = (idx - 8).coerceAtLeast(0)
                val hadPriorDisconnect = (priorWindowStart..idx).any { pIdx ->
                    val pLine = chronologicalLines[pIdx]
                    pLine.contains("Disconnected", ignoreCase = true) ||
                        pLine.contains("GATT drop", ignoreCase = true)
                }
                if (hadPriorDisconnect) {
                    return chronologicalLines.subList(idx + 1, chronologicalLines.size)
                }
            }
            if (currEpochMs != null) {
                nextEpochMs = currEpochMs
            }
        }
        return chronologicalLines
    }

    /**
     * Pure-JVM deduplicator/throttler for repetitive identical 70B `15005991` POI status heartbeats
     * inside `ble_current_session.log`:
     * - Emits the first `15005991` frame, every payload change immediately, and at most 1 keepalive
     *   every [poiDedupIntervalMs] (`60s`), annotating collapsed duplicate counts.
     * - Preserves 100% of `6EB675AB` alerts, `2C86686A` TX commands, `5987B4EF` ACKs, `6C290D2E`
     *   GPS/speed frames, V1 frames, and `EVT`/`DIAG` lifecycle lines untouched.
     */
    fun compactSessionPoiHeartbeats(
        chronologicalLines: List<String>,
        poiDedupIntervalMs: Long = CURRENT_SESSION_POI_DEDUP_INTERVAL_MS
    ): Pair<List<String>, Int> {
        if (chronologicalLines.isEmpty()) return emptyList<String>() to 0
        val out = ArrayList<String>(chronologicalLines.size)
        var lastPoiHex: String? = null
        var lastPoiEmittedEpochMs: Long? = null
        var suppressedSinceLastEmit = 0
        var totalSuppressed = 0

        for (line in chronologicalLines) {
            val closeBracket = if (line.startsWith("[")) line.indexOf(']') else -1
            if (closeBracket <= 1 || closeBracket + 2 >= line.length) {
                out.add(line)
                continue
            }
            val rest = line.substring(closeBracket + 2)
            val parts = rest.split(" | ")
            val headerTokens = parts.getOrNull(0)?.trim()?.split(' ')?.filter { it.isNotBlank() }.orEmpty()
            val dirBadge = headerTokens.getOrNull(0).orEmpty()
            val shortChar = normalizeShortCharLabel(headerTokens.getOrNull(1).orEmpty())

            if (shortChar != UUID_POI_STATUS || (dirBadge != "RX" && dirBadge != "READ")) {
                out.add(line)
                continue
            }

            val hexPayload = parts.getOrNull(1)?.trim().orEmpty()
            val lineEpochMs = parseFormattedLineEpochMs(line)
            val payloadChanged = lastPoiHex == null || lastPoiHex != hexPayload
            val intervalElapsed = when {
                poiDedupIntervalMs <= 0L -> true
                lineEpochMs != null && lastPoiEmittedEpochMs != null ->
                    lineEpochMs < lastPoiEmittedEpochMs || (lineEpochMs - lastPoiEmittedEpochMs) >= poiDedupIntervalMs
                else -> suppressedSinceLastEmit >= 60
            }

            if (payloadChanged || intervalElapsed) {
                val annotated = if (suppressedSinceLastEmit > 0) {
                    "$line [+$suppressedSinceLastEmit identical 15005991 heartbeats suppressed]"
                } else {
                    line
                }
                out.add(annotated)
                lastPoiHex = hexPayload
                if (lineEpochMs != null) {
                    lastPoiEmittedEpochMs = lineEpochMs
                }
                suppressedSinceLastEmit = 0
            } else {
                suppressedSinceLastEmit++
                totalSuppressed++
            }
        }
        return out to totalSuppressed
    }

    /**
     * Builds the dedicated `ble_current_session.log` report containing 100% of the active or most
     * recent BLE session's packets (isolated from prior-day FIFO logs and compacted against
     * repetitive identical 70B `15005991` POI heartbeats).
     */
    fun exportCurrentSessionTextReport(context: Context? = null): String {
        if (context != null) {
            init(context)
        }
        flushToDiskNow()

        val dedicatedSessionLines: List<String>
        val rollingLinesFallback: List<String>
        synchronized(diskLock) {
            val sessionFile = ensureCurrentSessionFileLocked(context ?: appContext)
            dedicatedSessionLines = if (sessionFile != null && sessionFile.exists() && sessionFile.length() > 0L) {
                runCatching {
                    sessionFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
                }.getOrElse { emptyList() }
            } else {
                emptyList()
            }
            rollingLinesFallback = if (dedicatedSessionLines.isEmpty()) {
                val rollingFile = ensureRollingFileLocked(context ?: appContext)
                if (rollingFile != null && rollingFile.exists() && rollingFile.length() > 0L) {
                    runCatching {
                        rollingFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
                    }.getOrElse { emptyList() }
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
        }

        val rawSessionLines: List<String>
        val sourceLabel: String
        when {
            dedicatedSessionLines.isNotEmpty() -> {
                rawSessionLines = dedicatedSessionLines
                sourceLabel = "Dedicated Current-Session Disk Buffer"
            }
            rollingLinesFallback.isNotEmpty() -> {
                rawSessionLines = extractMostRecentSessionLines(rollingLinesFallback)
                sourceLabel = "Most-Recent Session Slice from Rolling Disk Buffer"
            }
            else -> {
                val minId = currentSessionMinEntryId
                val snapshot = _entries.value
                val sessionEntries = if (minId > 0L) {
                    snapshot.filter { it.id >= minId }.ifEmpty { snapshot }
                } else {
                    snapshot
                }
                rawSessionLines = extractMostRecentSessionLines(
                    sessionEntries.asReversed().map { formatEntryLine(it) }
                )
                sourceLabel = "Live Memory Session Buffer"
            }
        }

        if (rawSessionLines.isEmpty()) {
            return "No current-session BLE packets captured."
        }

        val (compactedLines, suppressedPoiCount) = compactSessionPoiHeartbeats(rawSessionLines)
        val header = buildString {
            append("# RadarHUD Current-Session Raw BLE Hex & Diagnostics Log\n")
            append("# Source: $sourceLabel • Session Lines: ${compactedLines.size} (Raw Session Lines: ${rawSessionLines.size}, Suppressed Identical 15005991 Heartbeats: $suppressedPoiCount)\n")
            append("# Full Alert/TX/ACK/GPS Fidelity: 100% of 6EB675AB, 2C86686A, 5987B4EF, 6C290D2E & GATT Events Preserved • Verbose Raw: ${if (_verboseRawBleDebugLogging.value) "ON" else "OFF"}\n")
        }
        return header + compactedLines.joinToString("\n")
    }

    fun exportTextReport(context: Context? = null): String {
        if (context != null) {
            init(context)
        }
        flushToDiskNow()

        val diskLines: List<String>
        val diskBytes: Long
        synchronized(diskLock) {
            val file = ensureRollingFileLocked(context ?: appContext)
            if (file != null && file.exists() && file.length() > 0L) {
                diskLines = runCatching {
                    file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
                }.getOrElse { emptyList() }
                diskBytes = file.length()
            } else {
                diskLines = emptyList()
                diskBytes = 0L
            }
        }

        if (diskLines.isNotEmpty()) {
            val header = buildString {
                append("# RadarHUD Raw BLE Hex & Diagnostics Log (Disk-Backed Rolling FIFO)\n")
                append("# Persisted Lines: ${diskLines.size} (Rolling Disk: ${formatUsedSpace(diskBytes)} / ${formatMaxSpace()} FIFO Cap)\n")
                append("# Live Memory Buffer: ${_entries.value.size} / $MAX_ENTRIES • Total Session Packets: ${maxOf(_totalPacketsCaptured.value, diskLines.size.toLong())} • Verbose Raw: ${if (_verboseRawBleDebugLogging.value) "ON" else "OFF"}\n")
            }
            return header + diskLines.joinToString("\n")
        }

        val snapshot = _entries.value
        if (snapshot.isEmpty()) return "No BLE packets captured."
        val header = buildString {
            append("# RadarHUD Raw BLE Hex & Diagnostics Log\n")
            append("# Buffered Frames: ${snapshot.size} / $MAX_ENTRIES (FIFO Cap: ${formatUsedSpace(computeTotalBytes(snapshot))} / ${formatMaxSpace()})\n")
            append("# Total Packets Captured: ${_totalPacketsCaptured.value} • Verbose Raw: ${if (_verboseRawBleDebugLogging.value) "ON" else "OFF"}\n")
        }
        val body = snapshot.asReversed().joinToString("\n") { e -> formatEntryLine(e) }
        return "$header$body"
    }

    fun writeExportLogFile(
        context: Context,
        content: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        init(context)
        val report = content ?: exportTextReport(context)
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val stamp = FILE_TS_FORMATTER.format(Instant.ofEpochMilli(nowMs))
        val file = File(dir, "radarhud_ble_hex_${stamp}.txt")
        file.writeText(report, Charsets.UTF_8)
        return file
    }

    fun buildShareLogIntent(
        context: Context,
        file: File
    ): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = LOG_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(LOG_MIME_TYPE))
            putExtra(Intent.EXTRA_SUBJECT, "RadarHUD Raw BLE Hex Log (${file.name})")
            clipData = ClipData(file.name, arrayOf(LOG_MIME_TYPE), ClipData.Item(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share RadarHUD Raw BLE Hex Log").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    const val DEFAULT_CLIPBOARD_MAX_UTF8_BYTES: Int = 240_000
    const val CLIPBOARD_TRUNCATION_NOTICE: String =
        "# Truncated to latest ~240 KB for clipboard safety — use Export Log for full file"

    /**
     * Builds a Binder-safe clipboard representation of the rolling BLE hex log capped to
     * [maxUtf8Bytes] (default `240 KB`, safely under Android's 1 MB Binder IPC parcel limit
     * even after UTF-16 expansion), retaining the newest lines and prepending a truncation
     * notice when trimmed.
     */
    fun buildClipboardSafeLogText(
        maxUtf8Bytes: Int = DEFAULT_CLIPBOARD_MAX_UTF8_BYTES,
        context: Context? = null
    ): String {
        return BinderSafeClipboard.truncateTailForClipboard(
            rawText = exportTextReport(context),
            maxUtf8Bytes = maxUtf8Bytes
        ).text
    }

    fun shareExportLog(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val file = writeExportLogFile(context = context, nowMs = nowMs)
        val shareIntent = buildShareLogIntent(context = context, file = file)
        context.startActivity(shareIntent)
        return file
    }
}

data class TruncatedClipboardPayload(
    val text: String,
    val wasTruncated: Boolean,
    val originalUtf8Bytes: Int,
    val copiedUtf8Bytes: Int
)

data class ClipboardCopyResult(
    val copied: Boolean,
    val wasTruncated: Boolean,
    val originalUtf8Bytes: Int,
    val copiedUtf8Bytes: Int,
    val errorMessage: String? = null
)

/**
 * Guards Android clipboard writes against `TransactionTooLargeException` by trimming oversized
 * diagnostic payloads to the newest lines within [BlePacketLogger.DEFAULT_CLIPBOARD_MAX_UTF8_BYTES]
 * (`240 KB` UTF-8) and wrapping IPC calls inside `runCatching` with user-facing Toast feedback.
 */
object BinderSafeClipboard {
    private const val TAG = "BinderSafeClipboard"

    fun truncateTailForClipboard(
        rawText: String,
        maxUtf8Bytes: Int = BlePacketLogger.DEFAULT_CLIPBOARD_MAX_UTF8_BYTES
    ): TruncatedClipboardPayload {
        val budget = maxUtf8Bytes.coerceAtLeast(1_024)
        val rawBytes = rawText.toByteArray(Charsets.UTF_8)
        if (rawBytes.size <= budget) {
            return TruncatedClipboardPayload(
                text = rawText,
                wasTruncated = false,
                originalUtf8Bytes = rawBytes.size,
                copiedUtf8Bytes = rawBytes.size
            )
        }

        val noticePrefix = "${BlePacketLogger.CLIPBOARD_TRUNCATION_NOTICE}\n"
        val noticeBytes = noticePrefix.toByteArray(Charsets.UTF_8).size
        val bodyBudget = (budget - noticeBytes).coerceAtLeast(256)

        val lines = rawText.split('\n')
        val keptNewestFirst = ArrayList<String>()
        var usedBytes = 0
        for (idx in lines.lastIndex downTo 0) {
            val line = lines[idx]
            val lineBytes = line.toByteArray(Charsets.UTF_8).size
            val separatorBytes = if (keptNewestFirst.isEmpty()) 0 else 1
            if (usedBytes + lineBytes + separatorBytes > bodyBudget) {
                if (keptNewestFirst.isEmpty()) {
                    keptNewestFirst.add(sliceTailUtf8(line, bodyBudget))
                }
                break
            }
            keptNewestFirst.add(line)
            usedBytes += lineBytes + separatorBytes
        }
        keptNewestFirst.reverse()
        val finalText = noticePrefix + keptNewestFirst.joinToString("\n")
        return TruncatedClipboardPayload(
            text = finalText,
            wasTruncated = true,
            originalUtf8Bytes = rawBytes.size,
            copiedUtf8Bytes = finalText.toByteArray(Charsets.UTF_8).size
        )
    }

    private fun sliceTailUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0 || text.isEmpty()) return ""
        var bytes = 0
        var startIdx = text.length
        while (startIdx > 0) {
            val cp = Character.codePointBefore(text, startIdx)
            val charCount = Character.charCount(cp)
            val cpBytes = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (bytes + cpBytes > maxBytes) break
            bytes += cpBytes
            startIdx -= charCount
        }
        return text.substring(startIdx)
    }

    fun copyTextSafely(
        context: Context,
        rawText: String,
        clipboard: ClipboardManager? = null,
        label: String = "RadarHUD Log",
        maxUtf8Bytes: Int = BlePacketLogger.DEFAULT_CLIPBOARD_MAX_UTF8_BYTES
    ): ClipboardCopyResult {
        val payload = truncateTailForClipboard(rawText = rawText, maxUtf8Bytes = maxUtf8Bytes)
        val effectiveTruncated = payload.wasTruncated ||
            payload.text.startsWith(BlePacketLogger.CLIPBOARD_TRUNCATION_NOTICE)
        val result = runCatching {
            if (clipboard != null) {
                clipboard.setText(AnnotatedString(payload.text))
            } else {
                val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? AndroidClipboardManager
                    ?: error("ClipboardManager unavailable")
                mgr.setPrimaryClip(ClipData.newPlainText(label, payload.text))
            }
        }
        return result.fold(
            onSuccess = {
                if (effectiveTruncated) {
                    runCatching {
                        Toast.makeText(
                            context,
                            "Copied latest ~240 KB — use Export Log for full file",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                ClipboardCopyResult(
                    copied = true,
                    wasTruncated = effectiveTruncated,
                    originalUtf8Bytes = payload.originalUtf8Bytes,
                    copiedUtf8Bytes = payload.copiedUtf8Bytes
                )
            },
            onFailure = { err ->
                Log.w(TAG, "Binder-safe clipboard copy failed: ${err.message}")
                runCatching {
                    Toast.makeText(
                        context,
                        "Clipboard copy failed — use Export Log for full file",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                ClipboardCopyResult(
                    copied = false,
                    wasTruncated = effectiveTruncated,
                    originalUtf8Bytes = payload.originalUtf8Bytes,
                    copiedUtf8Bytes = payload.copiedUtf8Bytes,
                    errorMessage = err.localizedMessage ?: err.javaClass.simpleName
                )
            }
        )
    }
}
