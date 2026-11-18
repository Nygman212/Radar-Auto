package com.example.uniden

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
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
 * for real-time inspection in the Devices UI.
 */
object BlePacketLogger {

    private const val MAX_ENTRIES = 250
    private val idGenerator = AtomicLong(0L)

    private val _entries = MutableStateFlow<List<BleHexPacketEntry>>(emptyList())
    val entries: StateFlow<List<BleHexPacketEntry>> = _entries.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _totalPacketsCaptured = MutableStateFlow(0L)
    val totalPacketsCaptured: StateFlow<Long> = _totalPacketsCaptured.asStateFlow()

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
            (listOf(entry) + current).take(MAX_ENTRIES)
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
            (listOf(entry) + current).take(MAX_ENTRIES)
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
        _totalPacketsCaptured.value = 0L
    }

    fun exportTextReport(): String {
        val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val snapshot = _entries.value
        if (snapshot.isEmpty()) return "No BLE packets captured."
        return snapshot.asReversed().joinToString("\n") { e ->
            val ts = formatter.format(Date(e.timestampMs))
            "[$ts] ${e.direction.badge} ${e.characteristicUuid} (${e.byteCount}B) | ${e.hexBytes} | ${e.asciiPreview} | ${e.parseSummary}"
        }
    }
}
