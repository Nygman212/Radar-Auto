package com.example.uniden

import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.UnidenAlert
import java.util.UUID

/**
 * Decodes Uniden R8 / R8w BLE GATT packets (characteristic B612 notifications)
 * and builds control command frames (characteristic B611 writes).
 */
object UnidenPacketParser {

    val COMMAND_CHAR_SHORT_UUID: String = "b611"
    val NOTIFY_CHAR_SHORT_UUID: String = "b612"
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // Standard Bluetooth Base 128-bit UUIDs for B611 / B612
    val COMMAND_CHAR_UUID: UUID = UUID.fromString("0000b611-0000-1000-8000-00805f9b34fb")
    val NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000b612-0000-1000-8000-00805f9b34fb")

    // Uniden R8wlink protocol framing constants
    private const val FRAME_HEADER_0: Byte = 0xAA.toByte()
    private const val FRAME_HEADER_1: Byte = 0x55.toByte()
    private const val CMD_MUTE: Byte = 0x10.toByte()
    private const val CMD_USER_MARK: Byte = 0x11.toByte()

    fun matchesShortUuid(uuid: UUID, shortHex: String): Boolean {
        val lower = uuid.toString().lowercase()
        return lower.startsWith("0000${shortHex.lowercase()}-") || lower.contains(shortHex.lowercase())
    }

    /**
     * Builds the B611 command frame to toggle/trigger MUTE on the Uniden R8/R8w.
     */
    fun buildMuteCommand(): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_MUTE, 0x01, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    /**
     * Builds the B611 command frame to drop a User Mark on the Uniden R8/R8w.
     */
    fun buildUserMarkCommand(): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_USER_MARK, 0x01, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    private fun computeChecksum(bytes: ByteArray): Byte {
        var sum = 0
        for (b in bytes) {
            sum = (sum + (b.toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    /**
     * Parses a BLE notification packet from the Uniden R8/R8w.
     * Supports framed packets (0xAA 0x55 ...) as well as compact 6+ byte alert payloads.
     * Returns null if the packet represents an idle heartbeat with no active alert.
     */
    fun parseAlertPacket(raw: ByteArray): ParsedR8Packet {
        if (raw.isEmpty()) return ParsedR8Packet.Heartbeat(isMuted = false)

        // Offset past 0xAA 0x55 header if present
        val offset = if (raw.size >= 4 && raw[0] == FRAME_HEADER_0 && raw[1] == FRAME_HEADER_1) 2 else 0
        if (raw.size - offset < 5) {
            val mutedOnly = (raw.last().toInt() and 0x01) != 0
            return ParsedR8Packet.Heartbeat(isMuted = mutedOnly)
        }

        val packetType = raw[offset].toInt() and 0xFF
        val bandByte = raw[offset + 1].toInt() and 0xFF
        val signalByte = raw[offset + 2].toInt() and 0xFF
        val directionByte = raw[offset + 3].toInt() and 0xFF
        val flagsByte = raw[offset + 4].toInt() and 0xFF

        val isMuted = (flagsByte and 0x01) != 0

        // packetType 0x00 or bandByte 0x00 indicates idle / alert cleared
        if (packetType == 0x00 || bandByte == 0x00 || signalByte == 0x00) {
            return ParsedR8Packet.Heartbeat(isMuted = isMuted)
        }

        val band = when (bandByte) {
            0x01 -> RadarBand.X
            0x02 -> RadarBand.K
            0x03 -> RadarBand.KA
            0x04 -> RadarBand.LASER
            0x05 -> RadarBand.POP
            0x06 -> RadarBand.MRCD
            else -> RadarBand.UNKNOWN
        }

        val direction = when (directionByte and 0x03) {
            0x01 -> RadarDirection.FRONT
            0x02 -> RadarDirection.SIDE
            0x03 -> RadarDirection.REAR
            else -> RadarDirection.UNKNOWN
        }

        val bars = signalByte.coerceIn(1, 8)

        // Frequency in MHz encoded across bytes (offset+5, offset+6) big-endian if available
        val freqGhz: Double? = if (raw.size - offset >= 7) {
            val mhz = ((raw[offset + 5].toInt() and 0xFF) shl 8) or (raw[offset + 6].toInt() and 0xFF)
            if (mhz in 9000..40000) mhz / 1000.0 else null
        } else {
            null
        }

        val alertId = "r8_${band.name}_${freqGhz?.let { String.format(java.util.Locale.US, "%.3f", it) } ?: "any"}_${direction.name}"
        return ParsedR8Packet.Alert(
            alert = UnidenAlert(
                id = alertId,
                band = band,
                frequencyGhz = freqGhz,
                signalBars = bars,
                maxBars = 8,
                direction = direction,
                isMuted = isMuted
            )
        )
    }

    sealed interface ParsedR8Packet {
        data class Alert(val alert: UnidenAlert) : ParsedR8Packet
        data class Heartbeat(val isMuted: Boolean) : ParsedR8Packet
    }
}
