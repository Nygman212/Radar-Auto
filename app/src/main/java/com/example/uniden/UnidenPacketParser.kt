package com.example.uniden

import android.bluetooth.BluetoothGattCharacteristic
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.UnidenAlert
import com.example.state.UnidenSensitivityMode
import com.example.state.isValidFrequencyForBand
import com.example.state.sanitizeFrequencyMhzForBand
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Decodes Uniden R8 / R8w BLE GATT packets across both:
 * 1. Native Uniden R8w / R4w ASCII CSV telemetry (`6eb675ab-...` alerts, `15005991-...` POI/status)
 * 2. Legacy Uniden B6xx (`0xAA 0x55` binary frames on `B612` / `B611`) and Nordic UART (NUS)
 */
object UnidenPacketParser {

    const val UNIDEN_SERVICE_SHORT_UUID: String = "b610"
    val COMMAND_CHAR_SHORT_UUID: String = "b611"
    val NOTIFY_CHAR_SHORT_UUID: String = "b612"
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // Native Uniden R8w / R4w BLE GATT UUIDs (DA14531 / R8wLink profile)
    val R8W_SERVICE_UUID: UUID = UUID.fromString("18424398-7cbc-11e9-8f9e-2a86e4085a59")
    val R8W_ALERTS_CHAR_UUID: UUID = UUID.fromString("6eb675ab-8bd1-1b9a-7444-621e52ec6823")
    val R8W_POI_STATUS_CHAR_UUID: UUID = UUID.fromString("15005991-b131-3396-014c-664c9867b917")
    const val R8W_ALERTS_SHORT_UUID: String = "6eb675ab"
    const val R8W_POI_STATUS_SHORT_UUID: String = "15005991"
    const val R8W_SECONDARY_NON_ALERT_SHORT_UUID: String = "4d3f832c"
    const val R8W_RAW_STATUS_DUMP_SHORT_UUID: String = "c05217f8"
    const val R8W_SECONDARY_NON_ALERT_FRAME_BYTES: Int = 24
    const val R8W_RAW_STATUS_DUMP_FRAME_BYTES: Int = 79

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
    private const val CMD_SENSITIVITY_MODE: Byte = 0x12.toByte()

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
        val lower = uuid.toString().lowercase(Locale.US)
        val target = shortHex.lowercase(Locale.US)
        return lower.startsWith("0000$target-") ||
            lower.startsWith("$target-") ||
            lower.contains(target)
    }

    fun isStandardSystemService(serviceUuid: UUID): Boolean {
        val lower = serviceUuid.toString().lowercase(Locale.US)
        return STANDARD_GAP_GATT_PREFIXES.any { lower.startsWith(it) }
    }

    fun isR8wAlertsCharacteristic(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return uuid == R8W_ALERTS_CHAR_UUID || matchesShortUuid(uuid, R8W_ALERTS_SHORT_UUID)
    }

    fun isR8wPoiStatusCharacteristic(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return uuid == R8W_POI_STATUS_CHAR_UUID || matchesShortUuid(uuid, R8W_POI_STATUS_SHORT_UUID)
    }

    fun isR8wSecondaryNonAlertCharacteristic(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return matchesShortUuid(uuid, R8W_SECONDARY_NON_ALERT_SHORT_UUID)
    }

    fun isR8wRawStatusDumpCharacteristic(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return matchesShortUuid(uuid, R8W_RAW_STATUS_DUMP_SHORT_UUID)
    }

    fun isKnownR8wSecondaryCharacteristic(uuid: UUID?): Boolean {
        return isR8wSecondaryNonAlertCharacteristic(uuid) || isR8wRawStatusDumpCharacteristic(uuid)
    }

    fun isKnownR8wSecondaryNonAlertFrame(uuid: UUID?, byteCount: Int): Boolean {
        if (uuid == null) return false
        return (isR8wSecondaryNonAlertCharacteristic(uuid) && byteCount == R8W_SECONDARY_NON_ALERT_FRAME_BYTES) ||
            (isR8wRawStatusDumpCharacteristic(uuid) && byteCount == R8W_RAW_STATUS_DUMP_FRAME_BYTES)
    }

    fun isKnownUnidenServiceUuid(uuid: UUID): Boolean {
        return uuid == R8W_SERVICE_UUID ||
            uuid == R8W_ALERTS_CHAR_UUID ||
            uuid == R8W_POI_STATUS_CHAR_UUID ||
            uuid == UNIDEN_SERVICE_UUID ||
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
     * 1) Native Uniden R8w (`6EB675AB` alerts / `15005991` POI)
     * 2) Uniden B611 / B612
     * 3) Nordic UART 6E400002 (RX Write) / 6E400003 (TX Notify)
     * 4) Transparent UART / vendor custom service writable + notifiable characteristics
     */
    fun selectGattPair(descriptors: List<GattCharacteristicDescriptor>): ResolvedGattPair {
        val r8wAlerts = descriptors.firstOrNull { isR8wAlertsCharacteristic(it.characteristicUuid) }
        if (r8wAlerts != null) {
            val r8wCmd = descriptors.firstOrNull { d ->
                d.serviceUuid == r8wAlerts.serviceUuid &&
                    d.characteristicUuid != r8wAlerts.characteristicUuid &&
                    !isR8wPoiStatusCharacteristic(d.characteristicUuid) &&
                    isWritableProperty(d.properties)
            } ?: r8wAlerts.takeIf { isWritableProperty(it.properties) }
                ?: descriptors.firstOrNull { d ->
                    d.serviceUuid == r8wAlerts.serviceUuid && isWritableProperty(d.properties)
                }
            return ResolvedGattPair(
                command = r8wCmd,
                notify = r8wAlerts,
                profileLabel = "Uniden R8w Native (6EB675AB)"
            )
        }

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
     * Builds the command frame to toggle/trigger MUTE on the Uniden R8/R8w (legacy B6xx binary).
     */
    fun buildMuteCommand(): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_MUTE, 0x01, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    /**
     * Builds the command frame to explicitly UNMUTE on the Uniden R4/R8/R9.
     */
    fun buildUnmuteCommand(): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_MUTE, 0x00, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    /**
     * Builds protocol-matched MUTE command payloads for the connected GATT profile.
     * - Native Uniden R8w / R4w (`6EB675AB`): sends ASCII `MUTE\r\n` plus the checksummed
     *   binary `0xAA 0x55 0x10` frame for firmware compatibility.
     * - Nordic UART / Vendor UART bridges: sends binary frame + ASCII `MUTE\r\n`.
     * - Uniden B6xx: sends the standard binary `0xAA 0x55 0x10` frame.
     */
    fun buildMuteCommandsForProfile(profileLabel: String): List<ByteArray> {
        val lower = profileLabel.lowercase(Locale.US)
        val asciiMute = "MUTE\r\n".toByteArray(StandardCharsets.US_ASCII)
        val binaryMute = buildMuteCommand()
        return when {
            lower.contains("r8w") || lower.contains("6eb675ab") -> listOf(asciiMute, binaryMute)
            lower.contains("uart") || lower.contains("nus") -> listOf(binaryMute, asciiMute)
            else -> listOf(binaryMute)
        }
    }

    /**
     * Builds protocol-matched UNMUTE command payloads for the connected GATT profile.
     */
    fun buildUnmuteCommandsForProfile(profileLabel: String): List<ByteArray> {
        val lower = profileLabel.lowercase(Locale.US)
        val asciiUnmute = "UNMUTE\r\n".toByteArray(StandardCharsets.US_ASCII)
        val binaryUnmute = buildUnmuteCommand()
        return when {
            lower.contains("r8w") || lower.contains("6eb675ab") -> listOf(asciiUnmute, binaryUnmute)
            lower.contains("uart") || lower.contains("nus") -> listOf(binaryUnmute, asciiUnmute)
            else -> listOf(binaryUnmute)
        }
    }

    /**
     * Builds the command frame to drop a User Mark on the Uniden R8/R8w.
     */
    fun buildUserMarkCommand(): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_USER_MARK, 0x01, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    /**
     * Builds protocol-matched USER MARK command payloads for the connected GATT profile.
     */
    fun buildUserMarkCommandsForProfile(profileLabel: String): List<ByteArray> {
        val lower = profileLabel.lowercase(Locale.US)
        val asciiMark = "MARK\r\n".toByteArray(StandardCharsets.US_ASCII)
        val binaryMark = buildUserMarkCommand()
        return when {
            lower.contains("r8w") || lower.contains("6eb675ab") -> listOf(asciiMark, binaryMark)
            lower.contains("uart") || lower.contains("nus") -> listOf(binaryMark, asciiMark)
            else -> listOf(binaryMark)
        }
    }

    fun buildModeCommand(mode: UnidenSensitivityMode): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_SENSITIVITY_MODE, mode.binaryCode, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    fun buildModeCommandsForProfile(profileLabel: String, mode: UnidenSensitivityMode): List<ByteArray> {
        val lower = profileLabel.lowercase(Locale.US)
        val asciiCmd = mode.asciiCommand.toByteArray(StandardCharsets.US_ASCII)
        val binaryCmd = buildModeCommand(mode)
        return when {
            lower.contains("r8w") || lower.contains("6eb675ab") -> listOf(asciiCmd, binaryCmd)
            lower.contains("uart") || lower.contains("nus") -> listOf(binaryCmd, asciiCmd)
            else -> listOf(binaryCmd)
        }
    }

    fun computeChecksum(bytes: ByteArray, length: Int = bytes.size): Byte {
        var sum = 0
        val bound = length.coerceIn(0, bytes.size)
        for (i in 0 until bound) {
            sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    /**
     * Builds a checksummed 10-byte Uniden B6xx binary alert frame for testing or replay.
     */
    fun buildChecksummedAlertFrame(
        bandByte: Int = 0x03,
        signalBars: Int = 6,
        directionByte: Int = 0x01,
        isMuted: Boolean = false,
        frequencyMhz: Int = 34_712
    ): ByteArray {
        val payload = byteArrayOf(
            FRAME_HEADER_0,
            FRAME_HEADER_1,
            0x01,
            bandByte.toByte(),
            signalBars.coerceIn(1, 8).toByte(),
            directionByte.toByte(),
            if (isMuted) 0x01 else 0x00,
            ((frequencyMhz ushr 8) and 0xFF).toByte(),
            (frequencyMhz and 0xFF).toByte()
        )
        return payload + computeChecksum(payload)
    }

    /**
     * Validates a raw Uniden BLE frame (binary `0xAA 0x55` or ASCII CSV / telemetry) for framing
     * integrity and checksum correctness. Returns `false` for malformed or corrupted frames.
     */
    fun validateUnidenFrame(raw: ByteArray): Boolean {
        if (raw.isEmpty()) return false

        // 1. Binary framed packet (0xAA 0x55)
        if (raw.size >= 2 && raw[0] == FRAME_HEADER_0 && raw[1] == FRAME_HEADER_1) {
            if (raw.size < 6) return false
            if (raw.size == 6) {
                val expectedSum = computeChecksum(raw, 5)
                val expectedXor = RadarDetectorAdapter.computeXorChecksum(raw, 0, 5)
                return raw[5] == expectedSum || raw[5] == expectedXor
            }
            val packetType = raw[2].toInt() and 0xFF
            val bandByte = raw[3].toInt() and 0xFF
            val signalByte = raw[4].toInt() and 0xFF
            val directionByte = raw[5].toInt() and 0xFF
            if (packetType != 0x00) {
                if (bandByte !in 0x00..0x07) return false
                if (signalByte !in 0..100) return false
                if ((directionByte and 0xFC) != 0) return false
            }
            return when (raw.size) {
                7 -> true
                8 -> {
                    val expectedSum = computeChecksum(raw, 7)
                    val expectedXor = RadarDetectorAdapter.computeXorChecksum(raw, 0, 7)
                    raw[7] == expectedSum || raw[7] == expectedXor
                }
                9 -> {
                    val mhz = ((raw[7].toInt() and 0xFF) shl 8) or (raw[8].toInt() and 0xFF)
                    mhz == 0 || mhz in Bogey.MIN_VALID_RADAR_FREQ_MHZ..Bogey.MAX_VALID_RADAR_FREQ_MHZ
                }
                10 -> {
                    val mhz = ((raw[7].toInt() and 0xFF) shl 8) or (raw[8].toInt() and 0xFF)
                    val freqOk = mhz == 0 || mhz in Bogey.MIN_VALID_RADAR_FREQ_MHZ..Bogey.MAX_VALID_RADAR_FREQ_MHZ
                    val expectedSum = computeChecksum(raw, 9)
                    val expectedXor = RadarDetectorAdapter.computeXorChecksum(raw, 0, 9)
                    freqOk && (raw[9] == expectedSum || raw[9] == expectedXor)
                }
                else -> {
                    val last = raw.lastIndex
                    val expectedSum = computeChecksum(raw, last)
                    val expectedXor = RadarDetectorAdapter.computeXorChecksum(raw, 0, last)
                    raw[last] == expectedSum || raw[last] == expectedXor
                }
            }
        }

        // 2. Printable ASCII CSV alert or GPS/POI telemetry frame
        var printable = 0
        var meaningfulLen = 0
        for (b in raw) {
            val code = b.toInt() and 0xFF
            if (code == 0x00 || code == 0x0A || code == 0x0D) continue
            meaningfulLen++
            if (code in 0x20..0x7E) printable++
        }
        if (meaningfulLen < 4 || printable != meaningfulLen) return false

        val text = String(raw, StandardCharsets.US_ASCII)
            .replace("\u0000", "")
            .trim()
        val starIdx = text.lastIndexOf('*')
        if (starIdx > 0 && starIdx < text.length - 1) {
            val hexTail = text.substring(starIdx + 1).trim()
            val expectedCs = hexTail.toIntOrNull(16) ?: return false
            val bodyBytes = text.substring(0, starIdx).toByteArray(StandardCharsets.US_ASCII)
            val xorCs = RadarDetectorAdapter.computeXorChecksum(bodyBytes).toInt() and 0xFF
            val sumCs = computeChecksum(bodyBytes).toInt() and 0xFF
            if (expectedCs != xorCs && expectedCs != sumCs) return false
        }

        if (looksLikeAsciiCsvFrame(raw)) {
            val cleanText = if (starIdx > 0) text.substring(0, starIdx) else text
            val tokens = cleanText.split(',').map { it.trim() }
            if (tokens.size < 3) return false
            val firstInt = tokens.firstOrNull()?.toIntOrNull()
            val hasKnownPrefix = tokens.firstOrNull()?.uppercase(Locale.US) in setOf("GPS", "STS", "STATUS", "POI", "SPD")
            val hasBand = tokens.any { parseAsciiBandToken(it) != null }
            return firstInt == 0 || firstInt == 1 || hasKnownPrefix || hasBand
        }

        return parseSpeedAndLimitTelemetry(raw) != null
    }

    /**
     * Returns true if the payload looks like a printable ASCII CSV frame from Uniden R8w/R4w
     * (e.g., `1,00,KA,1,28,34.725,...` or idle `0,00,...`).
     */
    fun looksLikeAsciiCsvFrame(raw: ByteArray): Boolean {
        if (raw.size < 4) return false
        if (raw[0] == FRAME_HEADER_0 && raw[1] == FRAME_HEADER_1) return false
        var printable = 0
        var commas = 0
        var meaningfulLen = 0
        for (b in raw) {
            val code = b.toInt() and 0xFF
            if (code == 0x00 || code == 0x0A || code == 0x0D) continue
            meaningfulLen++
            if (code == 0x2C) commas++
            if (code in 0x20..0x7E) printable++
        }
        return meaningfulLen >= 4 && commas >= 2 && printable == meaningfulLen
    }

    /**
     * Parses a BLE notification packet from the Uniden R8/R8w.
     * Supports:
     * - Native Uniden R8w ASCII CSV frames (`1,00,KA,1,28,34.725,...`)
     * - Legacy binary framed packets (`0xAA 0x55 ...`) and compact 6+ byte payloads
     */
    fun parseAlertPacket(raw: ByteArray): ParsedR8Packet {
        if (raw.isEmpty()) return ParsedR8Packet.Heartbeat(isMuted = false)

        if (looksLikeAsciiCsvFrame(raw)) {
            return parseAsciiCsvAlertPacket(raw)
        }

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
            0x07 -> RadarBand.GATSO
            else -> RadarBand.UNKNOWN
        }

        val direction = when (directionByte and 0x03) {
            0x01 -> RadarDirection.FRONT
            0x02 -> RadarDirection.SIDE
            0x03 -> RadarDirection.REAR
            else -> RadarDirection.UNKNOWN
        }

        val bars = signalByte.coerceIn(1, 8)

        val freqMhz: Int? = if (raw.size - offset >= 7 && band != RadarBand.UNKNOWN && band != RadarBand.LASER) {
            val mhz = ((raw[offset + 5].toInt() and 0xFF) shl 8) or (raw[offset + 6].toInt() and 0xFF)
            sanitizeFrequencyMhzForBand(band, mhz)
        } else {
            null
        }
        val freqGhz: Double? = freqMhz?.let { it / 1000.0 }

        val alertId = "r8_${band.name}_${freqGhz?.let { String.format(Locale.US, "%.3f", it) } ?: "any"}_${direction.name}"
        return ParsedR8Packet.Alert(
            alert = UnidenAlert(
                id = alertId,
                band = band,
                frequencyGhz = freqGhz,
                signalBars = bars,
                maxBars = 8,
                direction = direction,
                isMuted = isMuted
            ),
            frequencyMhz = freqMhz
        )
    }

    /**
     * Parses Uniden R8w / R4w ASCII CSV alert frames observed on characteristic `6EB675AB`:
     * Example live frames:
     * - `1,00,KA,1,28,34.725,...` (active=1, mute/flags=00, band=KA, dir/arrow=1, strength=28, freq=34.725...)
     * - `0,00,00,0,00,...` (idle / clear heartbeat)
     */
    internal fun parseAsciiCsvAlertPacket(raw: ByteArray): ParsedR8Packet {
        val rawText = String(raw, StandardCharsets.US_ASCII)
            .replace("\u0000", "")
            .trim()
        val starIdx = rawText.lastIndexOf('*')
        val text = if (starIdx > 0) rawText.substring(0, starIdx).trim() else rawText
        val tokens = text.split(',').map { it.trim() }
        if (tokens.size < 3) {
            return ParsedR8Packet.Heartbeat(isMuted = false, rawSummary = text)
        }

        var bandIdx = -1
        var parsedBand: RadarBand? = null
        for (i in tokens.indices) {
            val b = parseAsciiBandToken(tokens[i])
            if (b != null) {
                bandIdx = i
                parsedBand = b
                break
            }
        }

        val muteToken = if (bandIdx >= 2) tokens[1].uppercase(Locale.US) else ""
        val hasMuteFlag = muteToken == "01" || muteToken == "1" || muteToken == "M" || muteToken == "MUTE" ||
            tokens.any { it.equals("MUTE", ignoreCase = true) || it.equals("MUTED", ignoreCase = true) }

        val activeToken = tokens.firstOrNull()?.toIntOrNull()
        if (parsedBand == null || (activeToken != null && activeToken == 0)) {
            return ParsedR8Packet.Heartbeat(isMuted = hasMuteFlag, rawSummary = text)
        }

        // Scan tokens after band for frequency, explicit direction letter, and signal strength
        var freqGhz: Double? = null
        var freqTokenIdx = -1
        if (parsedBand != RadarBand.UNKNOWN && parsedBand != RadarBand.LASER) {
            for (i in (bandIdx + 1) until tokens.size) {
                val parsedFreq = parseFrequencyGhzToken(tokens[i], parsedBand)
                if (parsedFreq != null) {
                    freqGhz = parsedFreq
                    freqTokenIdx = i
                    break
                }
            }
        }

        var direction: RadarDirection? = null
        var dirTokenIdx = -1
        for (i in (bandIdx + 1) until tokens.size) {
            if (i == freqTokenIdx) continue
            val letterDir = parseDirectionLetterToken(tokens[i])
            if (letterDir != null) {
                direction = letterDir
                dirTokenIdx = i
                break
            }
        }

        // Collect remaining numeric tokens after bandIdx (excluding frequency & explicit direction)
        val numericAfterBand = mutableListOf<Pair<Int, Int>>()
        for (i in (bandIdx + 1) until tokens.size) {
            if (i == freqTokenIdx || i == dirTokenIdx) continue
            val n = tokens[i].toIntOrNull() ?: continue
            numericAfterBand.add(i to n)
        }

        var rawStrength: Int? = null
        if (direction == null && numericAfterBand.size >= 2) {
            val firstVal = numericAfterBand[0].second
            val secondVal = numericAfterBand[1].second
            // Standard R8w CSV layout: <band>,<dirCode:0..3>,<strength:0..100> (e.g., KA,1,28)
            if (firstVal in 0..3) {
                direction = when (firstVal) {
                    1 -> RadarDirection.FRONT
                    2 -> RadarDirection.SIDE
                    3 -> RadarDirection.REAR
                    else -> RadarDirection.FRONT
                }
                rawStrength = secondVal
            } else {
                rawStrength = firstVal
                direction = when (secondVal) {
                    1 -> RadarDirection.FRONT
                    2 -> RadarDirection.SIDE
                    3 -> RadarDirection.REAR
                    else -> RadarDirection.FRONT
                }
            }
        } else if (numericAfterBand.isNotEmpty()) {
            rawStrength = numericAfterBand.first().second
        }

        val resolvedDirection = direction ?: RadarDirection.FRONT
        val bars = normalizeR8wSignalBars(rawStrength, parsedBand)
        val freqMhz = sanitizeFrequencyMhzForBand(parsedBand, Bogey.normalizeGhzToMhz(freqGhz))
        val validFreqGhz = freqMhz?.let { it / 1_000.0 }

        val alertId = "r8w_${parsedBand.name}_${validFreqGhz?.let { String.format(Locale.US, "%.3f", it) } ?: "any"}_${resolvedDirection.name}"
        return ParsedR8Packet.Alert(
            alert = UnidenAlert(
                id = alertId,
                band = parsedBand,
                frequencyGhz = validFreqGhz,
                signalBars = bars,
                maxBars = 8,
                direction = resolvedDirection,
                isMuted = hasMuteFlag,
                frequencyMhz = freqMhz
            ),
            rawStrength = rawStrength,
            frequencyMhz = freqMhz
        )
    }

    /**
     * Parses a validated Uniden packet directly into capability-normalized [Bogey] objects
     * with integer [Bogey.frequencyMhz] (`34712`) and capability-gated [Bogey.direction].
     */
    fun parseNormalizedBogeyFrame(
        raw: ByteArray,
        capabilities: DetectorCapabilities = DetectorCapabilities.UNIDEN_R8
    ): List<Bogey> {
        return when (val parsed = parseAlertPacket(raw)) {
            is ParsedR8Packet.Alert -> {
                if (parsed.alert.band == RadarBand.UNKNOWN) {
                    emptyList()
                } else {
                    val direction = if (capabilities.supportsArrows) {
                        parsed.alert.direction
                    } else {
                        RadarDirection.UNKNOWN
                    }
                    val freqMhz = if (capabilities.supportsFrequency && parsed.alert.band != RadarBand.LASER) {
                        sanitizeFrequencyMhzForBand(
                            parsed.alert.band,
                            parsed.frequencyMhz ?: Bogey.normalizeGhzToMhz(parsed.alert.frequencyGhz)
                        )
                    } else {
                        null
                    }
                    val strength = if (parsed.alert.band == RadarBand.LASER) {
                        8
                    } else {
                        parsed.alert.signalBars.coerceIn(1, 8)
                    }
                    val bogeyId = "uniden_${capabilities.shortName.lowercase(Locale.US)}_${parsed.alert.band.name}_${freqMhz ?: "any"}_${direction.name}"
                    listOf(
                        Bogey(
                            id = bogeyId,
                            band = parsed.alert.band,
                            frequencyMhz = freqMhz,
                            signalStrength = strength,
                            direction = direction,
                            isPriority = true,
                            isMuted = parsed.alert.isMuted,
                            isJunked = false
                        )
                    )
                }
            }
            is ParsedR8Packet.Heartbeat -> emptyList()
        }
    }

    private fun parseAsciiBandToken(token: String): RadarBand? {
        return when (token.uppercase(Locale.US)) {
            "KA", "KA-BAND", "KABAND" -> RadarBand.KA
            "K", "K-BAND", "KBAND" -> RadarBand.K
            "X", "X-BAND", "XBAND" -> RadarBand.X
            "LA", "L", "LASER", "LSR", "LIDAR" -> RadarBand.LASER
            "MRCD", "MRCT", "MULTARADAR" -> RadarBand.MRCD
            "GATSO" -> RadarBand.GATSO
            "POP" -> RadarBand.POP
            else -> null
        }
    }

    private fun parseDirectionLetterToken(token: String): RadarDirection? {
        return when (token.uppercase(Locale.US)) {
            "F", "FR", "FWD", "FRONT", "AHEAD" -> RadarDirection.FRONT
            "S", "SD", "SIDE" -> RadarDirection.SIDE
            "R", "RR", "REAR", "BACK" -> RadarDirection.REAR
            else -> null
        }
    }

    internal fun parseFrequencyGhzToken(token: String, band: RadarBand? = null): Double? {
        if (token.isBlank()) return null
        if (band == RadarBand.UNKNOWN || band == RadarBand.LASER) return null
        val candidateMhz: Int = if (token.contains('.')) {
            val d = token.toDoubleOrNull() ?: return null
            if (!d.isFinite() || d <= 0.0) return null
            (d * 1_000.0).roundToInt()
        } else {
            val intVal = token.toIntOrNull() ?: return null
            when (intVal) {
                in 10_450..36_100 -> intVal
                in 1_045..3_610 -> intVal * 10
                else -> return null
            }
        }
        val valid = if (band != null) {
            isValidFrequencyForBand(band, candidateMhz)
        } else {
            isValidFrequencyForBand(RadarBand.X, candidateMhz) ||
                isValidFrequencyForBand(RadarBand.K, candidateMhz) ||
                isValidFrequencyForBand(RadarBand.KA, candidateMhz)
        }
        return if (valid) candidateMhz / 1_000.0 else null
    }

    internal fun normalizeR8wSignalBars(rawStrength: Int?, band: RadarBand): Int {
        if (band == RadarBand.LASER) return 8
        val raw = rawStrength ?: return 4
        return when {
            raw <= 0 -> 1
            raw in 1..8 -> raw
            raw in 9..32 -> ((raw * 8 + 31) / 32).coerceIn(1, 8)
            raw in 33..100 -> ((raw * 8 + 99) / 100).coerceIn(1, 8)
            else -> 8
        }
    }

    sealed interface ParsedR8Packet {
        data class Alert(
            val alert: UnidenAlert,
            val rawStrength: Int? = null,
            val frequencyMhz: Int? = Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        ) : ParsedR8Packet

        data class Heartbeat(
            val isMuted: Boolean,
            val rawSummary: String? = null
        ) : ParsedR8Packet
    }

    /**
     * Extracted vehicle speed (mph), posted speed limit (mph), and optional GPS altitude (meters)
     * telemetry reported directly by the Uniden R8 / R8w GPS & POI status channel (`15005991` or
     * annotated CSV frames).
     */
    data class R8SpeedLimitTelemetry(
        val speedMph: Double? = null,
        val speedLimitMph: Int? = null,
        val altitudeMeters: Double? = null
    )

    private const val KPH_TO_MPH = 0.62137119
    private const val FEET_TO_METERS = 0.3048

    fun parseSpeedAndLimitTelemetry(raw: ByteArray): R8SpeedLimitTelemetry? {
        if (raw.isEmpty()) return null
        val text = String(raw, StandardCharsets.US_ASCII)
            .replace("\u0000", "")
            .trim()
        if (text.isEmpty()) return null

        var speedMph: Double? = null
        var limitMph: Int? = null
        var altitudeMeters: Double? = null

        // Key-value / labeled format (e.g., SPD=62,LIM=55,ALT=420FT or SPEED:62MPH,LIMIT:55)
        val speedKeyMatch = Regex("""(?i)\b(?:SPD|SPEED)\s*[:=]\s*(\d+(?:\.\d+)?)\s*(KPH|KMH|KM/H|MPH)?""").find(text)
        if (speedKeyMatch != null) {
            val rawVal = speedKeyMatch.groupValues[1].toDoubleOrNull()
            val unit = speedKeyMatch.groupValues[2].uppercase(Locale.US)
            if (rawVal != null && rawVal in 0.0..320.0) {
                speedMph = if (unit.startsWith("K")) rawVal * KPH_TO_MPH else rawVal
            }
        }

        val limitKeyMatch = Regex("""(?i)\b(?:LIM|LIMIT|SL|SPEEDLIMIT|SPD_LIM)\s*[:=]\s*(\d+)\s*(KPH|KMH|KM/H|MPH)?""").find(text)
        if (limitKeyMatch != null) {
            val rawVal = limitKeyMatch.groupValues[1].toDoubleOrNull()
            val unit = limitKeyMatch.groupValues[2].uppercase(Locale.US)
            if (rawVal != null) {
                val converted = if (unit.startsWith("K")) kotlin.math.round(rawVal * KPH_TO_MPH).toInt() else rawVal.toInt()
                if (converted in 5..100) limitMph = converted
            }
        }

        val altKeyMatch = Regex("""(?i)\b(?:ALT|ALTITUDE|ELEV)\s*[:=]\s*(-?\d+(?:\.\d+)?)\s*(FT|FEET|M|METERS)?""").find(text)
        if (altKeyMatch != null) {
            val rawAlt = altKeyMatch.groupValues[1].toDoubleOrNull()
            val unit = altKeyMatch.groupValues[2].uppercase(Locale.US)
            if (rawAlt != null && rawAlt.isFinite()) {
                val meters = if (unit == "M" || unit == "METERS") rawAlt else rawAlt * FEET_TO_METERS
                if (meters in -500.0..9_500.0) altitudeMeters = meters
            }
        }

        // Uniden R8w POI/Status CSV pattern: e.g. `GPS,62,55,...` or `POI,SPD,62,LIM,55`
        if (speedMph == null && limitMph == null && text.contains(',')) {
            val tokens = text.split(',').map { it.trim().uppercase(Locale.US) }
            val unitIsKph = tokens.any { it == "KPH" || it == "KMH" || it == "KM/H" }
            if (tokens.firstOrNull() in setOf("GPS", "STS", "STATUS", "POI", "SPD") && tokens.size >= 2) {
                val spdVal = tokens.getOrNull(1)?.toDoubleOrNull()
                if (spdVal != null && spdVal in 0.0..240.0) {
                    speedMph = if (unitIsKph) spdVal * KPH_TO_MPH else spdVal
                }
                val limVal = tokens.getOrNull(2)?.toIntOrNull()
                if (limVal != null) {
                    val conv = if (unitIsKph) kotlin.math.round(limVal * KPH_TO_MPH).toInt() else limVal
                    if (conv in 5..100) limitMph = conv
                }
            }
        }

        return if (speedMph != null || limitMph != null || altitudeMeters != null) {
            R8SpeedLimitTelemetry(
                speedMph = speedMph,
                speedLimitMph = limitMph,
                altitudeMeters = altitudeMeters
            )
        } else {
            null
        }
    }
}


