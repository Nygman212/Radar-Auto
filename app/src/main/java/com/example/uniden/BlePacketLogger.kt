package com.example.uniden

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

enum class BlePacketDirection(val badge: String) {
    RX_NOTIFY("RX"),
    RX_READ("READ"),
    TX_WRITE("TX"),
    GATT_EVENT("EVT")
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
    val isParserMatch: Boolean = true
)

/**
 * Thread-safe diagnostic logger capturing raw Uniden R8 BLE GATT hexadecimal packets
 * (incoming notifications, reads, outgoing commands, and GATT discovery/status events)
 * for real-time inspection in the Devices and Diagnostics UIs.
 *
 * Enforces a strict FIFO (oldest-first) buffer cap of [MAX_BUFFER_BYTES] (5 MB) or
 * [MAX_ENTRIES] (3,000 latest frames), whichever is reached first.
 */
object BlePacketLogger {

    const val MAX_ENTRIES: Int = 3_000
    const val MAX_BUFFER_BYTES: Long = 5L * 1_048_576L // 5 MB FIFO cap
    private const val EXPORTS_SUBDIR = "exports"
    private const val LOG_MIME_TYPE = "text/plain"

    private val FILE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneOffset.UTC)

    private val idGenerator = AtomicLong(0L)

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

    fun isVerboseRawBleDebugEnabled(): Boolean = _verboseRawBleDebugLogging.value

    fun setVerboseRawBleDebugLogging(enabled: Boolean) {
        _verboseRawBleDebugLogging.value = enabled
    }

    fun toggleVerboseRawBleDebugLogging() {
        _verboseRawBleDebugLogging.update { !it }
    }

    fun estimateEntryBytes(entry: BleHexPacketEntry): Long {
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
        return "${formatUsedSpace(usedBytes)} / ${formatMaxSpace()} FIFO • $entryCount/$MAX_ENTRIES frames"
    }

    private fun prependAndEnforceFifoCap(
        current: List<BleHexPacketEntry>,
        newest: BleHexPacketEntry
    ): List<BleHexPacketEntry> {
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
        _bufferUsedBytes.value = accumulatedBytes
        return result
    }

    fun formatHex(bytes: ByteArray): String {
        if (bytes.isEmpty()) return "<empty>"
        return bytes.joinToString(" ") { b ->
            String.format(Locale.US, "%02X", b.toInt() and 0xFF)
        }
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
        _entries.update { current ->
            prependAndEnforceFifoCap(current, entry)
        }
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
        _entries.update { current ->
            prependAndEnforceFifoCap(current, entry)
        }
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
    }

    fun exportTextReport(): String {
        val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val snapshot = _entries.value
        if (snapshot.isEmpty()) return "No BLE packets captured."
        val header = buildString {
            append("# RadarHUD Raw BLE Hex Log\n")
            append("# Buffered Frames: ${snapshot.size} / $MAX_ENTRIES (FIFO Cap: ${formatUsedSpace(computeTotalBytes(snapshot))} / ${formatMaxSpace()})\n")
            append("# Total Packets Captured: ${_totalPacketsCaptured.value} • Verbose Raw: ${if (_verboseRawBleDebugLogging.value) "ON" else "OFF"}\n")
        }
        val body = snapshot.asReversed().joinToString("\n") { e ->
            val ts = formatter.format(Date(e.timestampMs))
            "[$ts] ${e.direction.badge} ${e.characteristicUuid} (${e.byteCount}B) | ${e.hexBytes} | ${e.asciiPreview} | ${e.parseSummary}"
        }
        return "$header$body"
    }

    fun writeExportLogFile(
        context: Context,
        content: String = exportTextReport(),
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val stamp = FILE_TS_FORMATTER.format(Instant.ofEpochMilli(nowMs))
        val file = File(dir, "radarhud_ble_hex_${stamp}.txt")
        file.writeText(content, Charsets.UTF_8)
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
