package com.example.uniden

import android.bluetooth.BluetoothGattCharacteristic
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.UnidenAlert
import java.util.UUID

/**
 * Decodes Uniden R8 / R8w BLE GATT packets (characteristic B612 or Nordic UART TX)
 * and builds control command frames (characteristic B611 or Nordic UART RX).
 */
object UnidenPacketParser {

    const val UNIDEN_SERVICE_SHORT_UUID: String = "b610"
    val COMMAND_CHAR_SHORT_UUID: String = "b611"
    val NOTIFY_CHAR_SHORT_UUID: String = "b612"
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // Standard Bluetooth Base 128-bit UUIDs for B611 / B612
    val UNIDEN_SERVICE_UUID: UUID = UUID.fromString("0000b610-0000-1000-8000-00805f9b34fb")
    val COMMAND_CHAR_UUID: UUID = UUID.fromString("0000b611-0000-1000-8000-00805f9b34fb")
    val NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000b612-0000-1000-8000-00805f9b34fb")

    // Nordic UART Service (NUS) used on Uniden R8w / R4 / Nordic BLE bridges
    val NUS_SERVICE_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    val NUS_RX_COMMAND_UUID: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
    val NUS_TX_NOTIFY_UUID: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")

    // Common transparent UART BLE bridge short UUIDs (HM-10 / custom R8 dongles)
    private val FALLBACK_WRITE_SHORTS = setOf("fff2", "ffe1", "fff1")
    private val FALLBACK_NOTIFY_SHORTS = setOf("fff1", "ffe1")
    private val STANDARD_GAP_GATT_PREFIXES = setOf("00001800-", "00001801-", "0000180a-")

    // Uniden R8wlink protocol framing constants
    private const val FRAME_HEADER_0: Byte = 0xAA.toByte()
    private const val FRAME_HEADER_1: Byte = 0x55.toByte()
    private const val CMD_MUTE: Byte = 0x10.toByte()
    private const val CMD_USER_MARK: Byte = 0x11.toByte()

    data class GattCharacteristicDescriptor(
        val serviceUuid: UUID,
        val characteristicUuid: UUID,
        val properties: Int
    )

    data class ResolvedGattPair(
        val command: GattCharacteristicDescriptor?,
        val notify: GattCharacteristicDescriptor?,
        val profileLabel: String
    )

    fun matchesShortUuid(uuid: UUID, shortHex: String): Boolean {
        val lower = uuid.toString().lowercase()
        val target = shortHex.lowercase()
        return lower.startsWith("0000$target-") || lower.contains(target)
    }

    fun isStandardSystemService(serviceUuid: UUID): Boolean {
        val lower = serviceUuid.toString().lowercase()
        return STANDARD_GAP_GATT_PREFIXES.any { lower.startsWith(it) }
    }

    fun isKnownUnidenServiceUuid(uuid: UUID): Boolean {
        return uuid == UNIDEN_SERVICE_UUID ||
            uuid == NUS_SERVICE_UUID ||
            matchesShortUuid(uuid, UNIDEN_SERVICE_SHORT_UUID) ||
            matchesShortUuid(uuid, COMMAND_CHAR_SHORT_UUID) ||
            matchesShortUuid(uuid, NOTIFY_CHAR_SHORT_UUID)
    }

    fun isWritableProperty(properties: Int): Boolean {
        return (properties and (
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE
            )) != 0
    }

    fun isNotifiableProperty(properties: Int): Boolean {
        return (properties and (
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                BluetoothGattCharacteristic.PROPERTY_INDICATE
            )) != 0
    }

    fun preferredWriteType(properties: Int): Int {
        val supportsDefault = (properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val supportsNoResponse = (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        return when {
            supportsDefault -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            supportsNoResponse -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
    }

    /**
     * Resolves command (write) and telemetry (notify) characteristics in strict priority order:
     * 1) Uniden B611 / B612
     * 2) Nordic UART 6E400002 (RX Write) / 6E400003 (TX Notify)
     * 3) Transparent UART / vendor custom service writable + notifiable characteristics
     */
    fun selectGattPair(descriptors: List<GattCharacteristicDescriptor>): ResolvedGattPair {
        val b611 = descriptors.firstOrNull {
            it.characteristicUuid == COMMAND_CHAR_UUID ||
                matchesShortUuid(it.characteristicUuid, COMMAND_CHAR_SHORT_UUID)
        }
        val b612 = descriptors.firstOrNull {
            it.characteristicUuid == NOTIFY_CHAR_UUID ||
                matchesShortUuid(it.characteristicUuid, NOTIFY_CHAR_SHORT_UUID)
        }
        if (b611 != null || b612 != null) {
            return ResolvedGattPair(
                command = b611 ?: descriptors.firstOrNull { d ->
                    d.serviceUuid == b612?.serviceUuid && isWritableProperty(d.properties)
                },
                notify = b612 ?: descriptors.firstOrNull { d ->
                    d.serviceUuid == b611?.serviceUuid && isNotifiableProperty(d.properties)
                },
                profileLabel = "Uniden B6xx"
            )
        }

        val nusCmd = descriptors.firstOrNull {
            it.characteristicUuid == NUS_RX_COMMAND_UUID && isWritableProperty(it.properties)
        } ?: descriptors.firstOrNull { it.characteristicUuid == NUS_RX_COMMAND_UUID }
        val nusNotify = descriptors.firstOrNull {
            it.characteristicUuid == NUS_TX_NOTIFY_UUID && isNotifiableProperty(it.properties)
        } ?: descriptors.firstOrNull { it.characteristicUuid == NUS_TX_NOTIFY_UUID }

        if (nusCmd != null || nusNotify != null) {
            return ResolvedGattPair(
                command = nusCmd,
                notify = nusNotify,
                profileLabel = "Nordic UART (NUS)"
            )
        }

        val vendorChars = descriptors.filterNot { isStandardSystemService(it.serviceUuid) }
        val namedWrite = vendorChars.firstOrNull { d ->
            FALLBACK_WRITE_SHORTS.any { matchesShortUuid(d.characteristicUuid, it) } &&
                isWritableProperty(d.properties)
        }
        val namedNotify = vendorChars.firstOrNull { d ->
            FALLBACK_NOTIFY_SHORTS.any { matchesShortUuid(d.characteristicUuid, it) } &&
                isNotifiableProperty(d.properties)
        }
        if (namedWrite != null || namedNotify != null) {
            return ResolvedGattPair(
                command = namedWrite ?: vendorChars.firstOrNull {
                    it.serviceUuid == namedNotify?.serviceUuid && isWritableProperty(it.properties)
                },
                notify = namedNotify ?: vendorChars.firstOrNull {
                    it.serviceUuid == namedWrite?.serviceUuid && isNotifiableProperty(it.properties)
                },
                profileLabel = "Vendor UART Bridge"
            )
        }

        val genericNotify = vendorChars.firstOrNull { isNotifiableProperty(it.properties) }
        val genericWrite = vendorChars.firstOrNull {
            it.serviceUuid == genericNotify?.serviceUuid && isWritableProperty(it.properties)
        } ?: vendorChars.firstOrNull { isWritableProperty(it.properties) }

        return ResolvedGattPair(
            command = genericWrite,
            notify = genericNotify,
            profileLabel = if (genericWrite != null || genericNotify != null) "Custom Vendor GATT" else "None"
        )
    }

    /**
     * Builds the command frame to toggle/trigger MUTE on the Uniden R8/R8w.
     */
    fun buildMuteCommand(): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_MUTE, 0x01, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    /**
     * Builds the command frame to drop a User Mark on the Uniden R8/R8w.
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
     */
    fun parseAlertPacket(raw: ByteArray): ParsedR8Packet {
        if (raw.isEmpty()) return ParsedR8Packet.Heartbeat(isMuted = false)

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
