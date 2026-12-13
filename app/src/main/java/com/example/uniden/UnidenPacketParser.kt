package com.example.uniden

import android.bluetooth.BluetoothGattCharacteristic
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.DetectorGpsPoi
import com.example.state.DetectorGpsPoiType
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarMuteReason
import com.example.state.UnidenAlert
import com.example.state.UnidenSensitivityMode
import com.example.state.isValidFrequencyForBand
import com.example.state.sanitizeFrequencyMhzForBand
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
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
    // Service 18424398: settings / telemetry / alerts (2D86686A, 5A87B4EF, 15005991, 6EB675AB, 6C290D2E)
    // Service 1842467C: command channel (2C86686A write-without-response 0x04, 5987B4EF notify 0x12)
    val R8W_SERVICE_UUID: UUID = UUID.fromString("18424398-7cbc-11e9-8f9e-2a86e4085a59")
    val R8W_ALERTS_CHAR_UUID: UUID = UUID.fromString("6eb675ab-8bd1-1b9a-7444-621e52ec6823")
    val R8W_POI_STATUS_CHAR_UUID: UUID = UUID.fromString("15005991-b131-3396-014c-664c9867b917")
    const val R8W_ALERTS_SHORT_UUID: String = "6eb675ab"
    const val R8W_POI_STATUS_SHORT_UUID: String = "15005991"
    const val R8W_CMD_SERVICE_SHORT_UUID: String = "1842467c"
    const val R8W_CMD_WRITE_SHORT_UUID: String = "2c86686a"
    const val R8W_CMD_RESP_SHORT_UUID: String = "5987b4ef"
    const val R8W_TELEMETRY_SHORT_UUID: String = "6c290d2e"
    const val R8W_LEGACY_WRITE_SHORT_UUID: String = "2d86686a"
    const val R8W_SECONDARY_NON_ALERT_SHORT_UUID: String = "4d3f832c"
    const val R8W_RAW_STATUS_DUMP_SHORT_UUID: String = "c05217f8"
    const val R8W_SECONDARY_NON_ALERT_FRAME_BYTES: Int = 24
    const val R8W_RAW_STATUS_DUMP_FRAME_BYTES: Int = 79

    /**
     * Enables outbound R8w `2C86686A` TX writes for HCI-verified UTF-8 commands
     * (`BTreqMUTE:1`, `BTreqMUTE:0`, `BTreqMMEM:1,<freqMHz>`). Unverified legacy
     * `SetSensitivityMode` and `UserMark` writes remain suppressed on native R8w
     * sessions to avoid `RDrespNAK`.
     */
    const val UNIDEN_R8W_EXPERIMENTAL_TX_ENABLED: Boolean = true

    const val R8W_CMD_MUTE: String = "BTreqMUTE:1"
    const val R8W_CMD_UNMUTE: String = "BTreqMUTE:0"
    const val R8W_CMD_MMEM_PREFIX: String = "BTreqMMEM:1,"

    fun isR8wNativeProfile(profileLabel: String): Boolean {
        val lower = profileLabel.lowercase(Locale.US)
        return lower.contains("r8w") || lower.contains("6eb675ab")
    }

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

    fun isR8wCommandService(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return matchesShortUuid(uuid, R8W_CMD_SERVICE_SHORT_UUID)
    }

    fun isR8wCommandWriteCharacteristic(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return matchesShortUuid(uuid, R8W_CMD_WRITE_SHORT_UUID)
    }

    fun isR8wCommandRespCharacteristic(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return matchesShortUuid(uuid, R8W_CMD_RESP_SHORT_UUID)
    }

    fun isR8wTelemetryCharacteristic(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return matchesShortUuid(uuid, R8W_TELEMETRY_SHORT_UUID)
    }

    fun isR8wLegacyWriteCharacteristic(uuid: UUID?): Boolean {
        if (uuid == null) return false
        return matchesShortUuid(uuid, R8W_LEGACY_WRITE_SHORT_UUID)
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
            isR8wCommandService(uuid) ||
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

    fun preferredWriteType(properties: Int, characteristicUuid: UUID? = null): Int {
        val supportsDefault = (properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val supportsNoResponse = (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        if (isR8wCommandWriteCharacteristic(characteristicUuid)) {
            return BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        return when {
            supportsDefault -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            supportsNoResponse -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
    }

    /**
     * Resolves command (write) and telemetry (notify) characteristics in strict priority order:
     * 1) Native Uniden R8w (`2C86686A` in command service `1842467C` for outbound commands, falling
     *    back to `2D86686A` / `18424398` only when `1842467C` is absent; `6EB675AB` for alerts)
     * 2) Uniden B611 / B612
     * 3) Nordic UART 6E400002 (RX Write) / 6E400003 (TX Notify)
     * 4) Transparent UART / vendor custom service writable + notifiable characteristics
     */
    fun selectGattPair(descriptors: List<GattCharacteristicDescriptor>): ResolvedGattPair {
        val r8wAlerts = descriptors.firstOrNull { isR8wAlertsCharacteristic(it.characteristicUuid) }
        if (r8wAlerts != null) {
            val r8wCmd2c86InCmdSvc = descriptors.firstOrNull { d ->
                isR8wCommandService(d.serviceUuid) &&
                    isR8wCommandWriteCharacteristic(d.characteristicUuid) &&
                    isWritableProperty(d.properties)
            }
            val r8wCmd2c86AnySvc = descriptors.firstOrNull { d ->
                isR8wCommandWriteCharacteristic(d.characteristicUuid) &&
                    isWritableProperty(d.properties)
            }
            val r8wCmdSvcAnyWritable = descriptors.firstOrNull { d ->
                isR8wCommandService(d.serviceUuid) &&
                    isWritableProperty(d.properties)
            }
            val hasCommandService = descriptors.any { isR8wCommandService(it.serviceUuid) }
            val r8wCmd = r8wCmd2c86InCmdSvc
                ?: r8wCmd2c86AnySvc
                ?: r8wCmdSvcAnyWritable
                ?: if (!hasCommandService) {
                    descriptors.firstOrNull { d ->
                        isR8wLegacyWriteCharacteristic(d.characteristicUuid) &&
                            isWritableProperty(d.properties)
                    } ?: descriptors.firstOrNull { d ->
                        d.serviceUuid == r8wAlerts.serviceUuid &&
                            d.characteristicUuid != r8wAlerts.characteristicUuid &&
                            !isR8wPoiStatusCharacteristic(d.characteristicUuid) &&
                            isWritableProperty(d.properties)
                    } ?: r8wAlerts.takeIf { isWritableProperty(it.properties) }
                        ?: descriptors.firstOrNull { d ->
                            d.serviceUuid == r8wAlerts.serviceUuid && isWritableProperty(d.properties)
                        }
                } else {
                    null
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
     * Builds the verified Uniden R8w UTF-8 command frame for `2C86686A` (`WRITE_TYPE_NO_RESPONSE`,
     * no `\r\n`): `"BTreqMUTE:1"` (`42 54 72 65 71 4D 55 54 45 3A 31`).
     */
    fun buildR8wMuteCommand(): ByteArray =
        R8W_CMD_MUTE.toByteArray(StandardCharsets.UTF_8)

    /**
     * Builds the verified Uniden R8w UTF-8 command frame for `2C86686A` (`WRITE_TYPE_NO_RESPONSE`,
     * no `\r\n`): `"BTreqMUTE:0"` (`42 54 72 65 71 4D 55 54 45 3A 30`).
     */
    fun buildR8wUnmuteCommand(): ByteArray =
        R8W_CMD_UNMUTE.toByteArray(StandardCharsets.UTF_8)

    /**
     * Builds the verified Uniden R8w UTF-8 Mute Memory command frame for `2C86686A`
     * (`WRITE_TYPE_NO_RESPONSE`, no `\r\n`): `"BTreqMMEM:1,<freqMHz>"` (e.g., `24.1150` -> `"BTreqMMEM:1,24115"`).
     */
    fun buildR8wAddMuteMemoryCommand(frequencyGhz: Double): ByteArray? {
        if (!frequencyGhz.isFinite() || frequencyGhz <= 0.0) return null
        val freqMhz = (frequencyGhz * 1_000.0).roundToInt()
        if (freqMhz <= 0) return null
        return "$R8W_CMD_MMEM_PREFIX$freqMhz".toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Builds protocol-matched MUTE command payloads for the connected GATT profile.
     * - Native Uniden R8w / R4w (`6EB675AB` / `2C86686A`): sends the verified UTF-8 `"BTreqMUTE:1"` frame (no `\r\n`).
     * - Nordic UART / Vendor UART bridges: sends binary frame + ASCII `MUTE\r\n`.
     * - Uniden B6xx: sends the standard binary `0xAA 0x55 0x10` frame.
     */
    fun buildMuteCommandsForProfile(profileLabel: String): List<ByteArray> {
        val lower = profileLabel.lowercase(Locale.US)
        val asciiMute = "MUTE\r\n".toByteArray(StandardCharsets.US_ASCII)
        val binaryMute = buildMuteCommand()
        return when {
            isR8wNativeProfile(profileLabel) -> listOf(buildR8wMuteCommand())
            lower.contains("uart") || lower.contains("nus") -> listOf(binaryMute, asciiMute)
            else -> listOf(binaryMute)
        }
    }

    /**
     * Builds protocol-matched UNMUTE command payloads for the connected GATT profile.
     * - Native Uniden R8w / R4w (`6EB675AB` / `2C86686A`): sends the verified UTF-8 `"BTreqMUTE:0"` frame (no `\r\n`).
     */
    fun buildUnmuteCommandsForProfile(profileLabel: String): List<ByteArray> {
        val lower = profileLabel.lowercase(Locale.US)
        val asciiUnmute = "UNMUTE\r\n".toByteArray(StandardCharsets.US_ASCII)
        val binaryUnmute = buildUnmuteCommand()
        return when {
            isR8wNativeProfile(profileLabel) -> listOf(buildR8wUnmuteCommand())
            lower.contains("uart") || lower.contains("nus") -> listOf(binaryUnmute, asciiUnmute)
            else -> listOf(binaryUnmute)
        }
    }

    /**
     * Builds protocol-matched Mute Memory (`BTreqMMEM:1,<freqMHz>`) payloads for native R8w profiles.
     */
    fun buildAddMuteMemoryCommandsForProfile(
        profileLabel: String,
        frequencyGhz: Double
    ): List<ByteArray> {
        if (!isR8wNativeProfile(profileLabel)) return emptyList()
        return buildR8wAddMuteMemoryCommand(frequencyGhz)?.let { listOf(it) } ?: emptyList()
    }

    /**
     * Builds the command frame to drop a User Mark on the Uniden R8/R8w (legacy B6xx binary).
     */
    fun buildUserMarkCommand(): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_USER_MARK, 0x01, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    /**
     * Builds protocol-matched USER MARK command payloads for the connected GATT profile.
     * Suppressed on native R8w (`2C86686A`) until verified via HCI snoop to prevent `RDrespNAK`.
     */
    fun buildUserMarkCommandsForProfile(profileLabel: String): List<ByteArray> {
        val lower = profileLabel.lowercase(Locale.US)
        val asciiMark = "MARK\r\n".toByteArray(StandardCharsets.US_ASCII)
        val binaryMark = buildUserMarkCommand()
        return when {
            isR8wNativeProfile(profileLabel) -> emptyList()
            lower.contains("uart") || lower.contains("nus") -> listOf(binaryMark, asciiMark)
            else -> listOf(binaryMark)
        }
    }

    fun buildModeCommand(mode: UnidenSensitivityMode): ByteArray {
        val payload = byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1, CMD_SENSITIVITY_MODE, mode.binaryCode, 0x00)
        val checksum = computeChecksum(payload)
        return payload + checksum
    }

    /**
     * Builds protocol-matched sensitivity mode payloads for the connected GATT profile.
     * Legacy `CITY\r\n`/`HWY\r\n`/`AA 55 12` writes are suppressed on native R8w (`2C86686A`)
     * until verified via HCI snoop so invalid frames stop triggering `RDrespNAK`.
     */
    fun buildModeCommandsForProfile(profileLabel: String, mode: UnidenSensitivityMode): List<ByteArray> {
        val lower = profileLabel.lowercase(Locale.US)
        val asciiCmd = mode.asciiCommand.toByteArray(StandardCharsets.US_ASCII)
        val binaryCmd = buildModeCommand(mode)
        return when {
            isR8wNativeProfile(profileLabel) -> emptyList()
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

        if (isR8wAlertClearFrame(raw) || isR8wCommandResponseFrame(raw)) {
            return true
        }

        if (looksLikeAsciiCsvFrame(raw)) {
            val cleanText = if (starIdx > 0) text.substring(0, starIdx) else text
            val primarySlot = if (cleanText.contains('&')) {
                cleanText.split('&').map { it.trim() }.firstOrNull { it.isNotEmpty() && it != "0" } ?: cleanText
            } else {
                cleanText
            }
            val tokens = primarySlot.split(',').map { it.trim() }
            if (tokens.size < 3) return false
            val firstInt = tokens.firstOrNull()?.toIntOrNull()
            val hasKnownPrefix = tokens.firstOrNull()?.uppercase(Locale.US) in setOf("GPS", "STS", "STATUS", "POI", "SPD")
            val hasBand = tokens.any { parseAsciiBandToken(it) != null }
            return (firstInt != null && firstInt in 0..4) || hasKnownPrefix || hasBand
        }

        return parseSpeedAndLimitTelemetry(raw) != null
    }

    /**
     * Recognizes the Uniden R8w `6EB675AB` Alert Clear payload (`0&0&0&0`, 7 bytes representing
     * four empty bogey slots) so active radar banners clear cleanly without malformed-frame drops.
     */
    fun isR8wAlertClearFrame(raw: ByteArray): Boolean {
        if (raw.size < 3) return false
        val text = String(raw, StandardCharsets.US_ASCII)
            .replace("\u0000", "")
            .replace("\r", "")
            .replace("\n", "")
            .trim()
        if (text.isEmpty() || !text.contains('&')) return false
        val slots = text.split('&').map { it.trim() }
        return slots.size >= 2 && slots.all { it == "0" }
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
     * - Native Uniden R8w Alert Clear (`0&0&0&0`)
     * - Native Uniden R8w ASCII CSV frames (`1,00,KA,1,28,34.725,...`)
     * - Legacy binary framed packets (`0xAA 0x55 ...`) and compact 6+ byte payloads
     */
    fun parseAlertPacket(raw: ByteArray): ParsedR8Packet {
        if (raw.isEmpty()) return ParsedR8Packet.Heartbeat(isMuted = false)

        if (isR8wAlertClearFrame(raw)) {
            val text = String(raw, StandardCharsets.US_ASCII)
                .replace("\u0000", "")
                .trim()
            return ParsedR8Packet.Heartbeat(
                isMuted = false,
                rawSummary = "Alert Clear ($text)",
                isAlertClear = true
            )
        }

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
     * - `1,00,K,1,90,24.1840,...` (field 1=active, field 2=flags/mute, field 3=band,
     *   field 4=bar count 1..8, field 5=raw signal strength, field 6=freq GHz, field 7=direction/extra)
     * - `0&0&0&0` (four empty bogey slots -> Alert Clear)
     * - `0,00,00,0,00,...` (idle / clear heartbeat)
     */
    private data class ParsedAsciiSlotResult(
        val alert: UnidenAlert? = null,
        val rawStrength: Int? = null,
        val frequencyMhz: Int? = null,
        val isMuted: Boolean = false,
        val hardwareMuteReason: RadarMuteReason? = null,
        val isDecayingZeroBar: Boolean = false,
        val heartbeatSummary: String? = null
    )

    /**
     * Decodes Uniden R8w `6EB675AB` `field[7]` hardware mute/status codes (`1..6`):
     * - `1` -> unmuted (active)
     * - `2` -> Manual / Detector Mute (`DETECTOR_MUTED`)
     * - `3` -> Saved Mute Memory (`LOCKOUT`)
     * - `4` -> Learned Auto-Mute Memory (`AUTO_MUTE`)
     * - `5` -> Blocked Mute (`LOCKOUT`)
     * - `6` -> Quiet Ride (`LOW_SPEED`)
     */
    fun decodeR8wField7MuteState(field7Code: Int?): Pair<Boolean, RadarMuteReason?> = when (field7Code) {
        1 -> false to null
        2 -> true to RadarMuteReason.DETECTOR_MUTED
        3 -> true to RadarMuteReason.LOCKOUT
        4 -> true to RadarMuteReason.AUTO_MUTE
        5 -> true to RadarMuteReason.LOCKOUT
        6 -> true to RadarMuteReason.LOW_SPEED
        else -> false to null
    }

    internal fun parseAsciiCsvAlertPacket(raw: ByteArray): ParsedR8Packet {
        val rawText = String(raw, StandardCharsets.US_ASCII)
            .replace("\u0000", "")
            .trim()
        val starIdx = rawText.lastIndexOf('*')
        val unstarred = if (starIdx > 0) rawText.substring(0, starIdx).trim() else rawText
        val rawSlots: List<String> = if (unstarred.contains('&')) {
            val split = unstarred.split('&').map { it.trim() }
            if (split.all { it == "0" || it.isEmpty() }) {
                return ParsedR8Packet.Heartbeat(
                    isMuted = false,
                    rawSummary = "Alert Clear ($unstarred)",
                    isAlertClear = true
                )
            }
            split.take(4)
        } else {
            listOf(unstarred)
        }

        val parsedAlerts = ArrayList<UnidenAlert>(4)
        val parsedRawStrengths = ArrayList<Int?>(4)
        val seenIds = HashSet<String>(4)
        var primaryFreqMhz: Int? = null
        var anyMuted = false
        var sawDecayingZeroBar = false
        var firstHeartbeatSummary: String? = null

        for ((slotIdx, slotText) in rawSlots.withIndex()) {
            if (slotText.isEmpty() || slotText == "0" || !slotText.contains(',')) continue
            val slotResult = parseSingleAsciiCsvSlot(
                slotText = slotText,
                rawByteCount = raw.size,
                slotIndex = slotIdx,
                seenIds = seenIds
            )
            if (slotResult.isDecayingZeroBar) {
                sawDecayingZeroBar = true
                if (firstHeartbeatSummary == null && !slotResult.heartbeatSummary.isNullOrBlank()) {
                    firstHeartbeatSummary = slotResult.heartbeatSummary
                }
                continue
            }
            if (slotResult.isMuted) anyMuted = true
            if (slotResult.alert != null) {
                if (parsedAlerts.isEmpty()) {
                    primaryFreqMhz = slotResult.frequencyMhz
                }
                parsedAlerts.add(slotResult.alert)
                parsedRawStrengths.add(slotResult.rawStrength)
            } else if (firstHeartbeatSummary == null && !slotResult.heartbeatSummary.isNullOrBlank()) {
                firstHeartbeatSummary = slotResult.heartbeatSummary
            }
        }

        if (parsedAlerts.isEmpty()) {
            return ParsedR8Packet.Heartbeat(
                isMuted = anyMuted,
                rawSummary = firstHeartbeatSummary ?: unstarred,
                isAlertClear = false,
                isDecayingZeroBar = sawDecayingZeroBar
            )
        }

        val primaryAlert = parsedAlerts.first()
        return ParsedR8Packet.Alert(
            alert = primaryAlert,
            rawStrength = parsedRawStrengths.firstOrNull(),
            frequencyMhz = primaryFreqMhz ?: primaryAlert.frequencyMhz,
            allAlerts = parsedAlerts,
            allRawStrengths = parsedRawStrengths,
            hardwareMuteReason = primaryAlert.hardwareMuteReason
        )
    }

    private fun parseSingleAsciiCsvSlot(
        slotText: String,
        rawByteCount: Int,
        slotIndex: Int,
        seenIds: MutableSet<String>
    ): ParsedAsciiSlotResult {
        val tokens = slotText.split(',').map { it.trim() }
        if (tokens.size < 3) {
            return ParsedAsciiSlotResult(heartbeatSummary = slotText)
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
            return ParsedAsciiSlotResult(isMuted = hasMuteFlag, heartbeatSummary = slotText)
        }

        val nonEmptyTokenCount = tokens.count { it.isNotEmpty() }
        val isStandardR8wLayout = bandIdx == 2 && (activeToken != null && activeToken in 1..4)
        val hasValidField6Freq = tokens.size >= 6 &&
            parseFrequencyGhzToken(tokens[5], parsedBand) != null
        val minRequiredNonEmpty = when {
            !isStandardR8wLayout -> 3
            parsedBand == RadarBand.LASER -> 4
            hasValidField6Freq -> 5
            else -> 6
        }
        if (nonEmptyTokenCount < minRequiredNonEmpty) {
            // Reject truncated pre-MTU fragments that lack complete band/bar/frequency fields
            // so field 5 (raw strength like 90) can never be misread as S8/8.
            return ParsedAsciiSlotResult(
                isMuted = hasMuteFlag,
                heartbeatSummary = "Truncated R8w CSV (${rawByteCount}B): $slotText"
            )
        }

        // Scan tokens after band for frequency and explicit direction letter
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

        var rawStrength: Int? = null
        val bars: Int
        if (isStandardR8wLayout) {
            // Strict R8w 6EB675AB CSV layout:
            // Field 1 [0]: active (1)
            // Field 2 [1]: flags/mute (00)
            // Field 3 [2]: band (K / KA / X / LA)
            // Field 4 [3]: bar count (1..8) — NEVER read Field 5 (raw signal strength e.g. 90) as bars!
            // Field 5 [4]: raw signal strength / quality (diagnostic only)
            // Field 6 [5]: frequency GHz (e.g. 24.1840 or 34.7190)
            // Field 7 [6]: optional arrow/direction (F/S/R or numeric code)
            val field4Bars = tokens.getOrNull(3)?.toIntOrNull()
            if (parsedBand != RadarBand.LASER && field4Bars == 0) {
                // Ignore 0-bar decaying bogey entries (e.g., `1,00,K,0,42,24.1980,R,1`) so fading
                // slots never trigger new chimes, encounters, or mute resets right before clearing.
                return ParsedAsciiSlotResult(
                    isMuted = false,
                    isDecayingZeroBar = true,
                    heartbeatSummary = "Decaying 0-bar slot ignored ($slotText)"
                )
            }
            if (parsedBand != RadarBand.LASER && (field4Bars == null || field4Bars !in 1..8)) {
                return ParsedAsciiSlotResult(
                    isMuted = hasMuteFlag,
                    heartbeatSummary = "Invalid/truncated bar field ($slotText)"
                )
            }
            bars = if (parsedBand == RadarBand.LASER) 8 else field4Bars!!.coerceIn(1, 8)
            rawStrength = tokens.getOrNull(4)?.toIntOrNull()
            if (direction == null) {
                val trailingDirCode = tokens.getOrNull(6)?.toIntOrNull()
                direction = when (trailingDirCode) {
                    1 -> RadarDirection.FRONT
                    2 -> RadarDirection.SIDE
                    3 -> RadarDirection.REAR
                    else -> RadarDirection.FRONT
                }
            }
        } else {
            // Non-standard / legacy CSV layout fallback
            val numericAfterBand = mutableListOf<Pair<Int, Int>>()
            for (i in (bandIdx + 1) until tokens.size) {
                if (i == freqTokenIdx || i == dirTokenIdx) continue
                val n = tokens[i].toIntOrNull() ?: continue
                numericAfterBand.add(i to n)
            }
            if (direction == null && numericAfterBand.size >= 2) {
                val firstVal = numericAfterBand[0].second
                val secondVal = numericAfterBand[1].second
                if (firstVal == 0 && parsedBand != RadarBand.LASER) {
                    return ParsedAsciiSlotResult(
                        isMuted = false,
                        isDecayingZeroBar = true,
                        heartbeatSummary = "Decaying 0-bar slot ignored ($slotText)"
                    )
                }
                if (firstVal in 1..8) {
                    rawStrength = secondVal
                    bars = if (parsedBand == RadarBand.LASER) 8 else firstVal.coerceIn(1, 8)
                } else {
                    rawStrength = firstVal
                    direction = when (secondVal) {
                        1 -> RadarDirection.FRONT
                        2 -> RadarDirection.SIDE
                        3 -> RadarDirection.REAR
                        else -> RadarDirection.FRONT
                    }
                    bars = normalizeR8wSignalBars(rawStrength, parsedBand)
                }
            } else {
                rawStrength = numericAfterBand.firstOrNull()?.second
                bars = normalizeR8wSignalBars(rawStrength, parsedBand)
            }
        }

        val field8StateCode = if (isStandardR8wLayout) tokens.getOrNull(7)?.toIntOrNull() else null
        // R8w 6EB675AB field[7] live hardware mute/status state (codes 1..6):
        // `1` -> unmuted (active),
        // `2` -> Manual/Detector Mute (`DETECTOR_MUTED`),
        // `3` -> Saved Mute Memory (`LOCKOUT`),
        // `4` -> Learned Auto-Mute Memory (`AUTO_MUTE`),
        // `5` -> Blocked Mute (`LOCKOUT`),
        // `6` -> Quiet Ride (`LOW_SPEED`).
        val (resolvedMuted, resolvedHardwareMuteReason) = when (field8StateCode) {
            in 1..6 -> decodeR8wField7MuteState(field8StateCode)
            else -> if (hasMuteFlag) {
                true to RadarMuteReason.DETECTOR_MUTED
            } else {
                false to null
            }
        }

        val resolvedDirection = direction ?: RadarDirection.FRONT
        val freqMhz = sanitizeFrequencyMhzForBand(parsedBand, Bogey.normalizeGhzToMhz(freqGhz))
        val validFreqGhz = freqMhz?.let { it / 1_000.0 }

        val baseId = "r8w_${parsedBand.name}_${validFreqGhz?.let { String.format(Locale.US, "%.3f", it) } ?: "any"}_${resolvedDirection.name}"
        val alertId = if (seenIds.add(baseId)) baseId else "${baseId}_s${slotIndex + 1}".also { seenIds.add(it) }
        return ParsedAsciiSlotResult(
            alert = UnidenAlert(
                id = alertId,
                band = parsedBand,
                frequencyGhz = validFreqGhz,
                signalBars = bars,
                maxBars = 8,
                direction = resolvedDirection,
                isMuted = resolvedMuted,
                frequencyMhz = freqMhz,
                hardwareMuteReason = resolvedHardwareMuteReason
            ),
            rawStrength = rawStrength,
            frequencyMhz = freqMhz,
            isMuted = resolvedMuted,
            hardwareMuteReason = resolvedHardwareMuteReason
        )
    }

    /**
     * Parses a validated Uniden packet directly into capability-normalized [Bogey] objects
     * (all active `&`-delimited slots `1..4`) with integer [Bogey.frequencyMhz] (`34712`) and
     * capability-gated [Bogey.direction].
     */
    fun parseNormalizedBogeyFrame(
        raw: ByteArray,
        capabilities: DetectorCapabilities = DetectorCapabilities.UNIDEN_R8
    ): List<Bogey> {
        return when (val parsed = parseAlertPacket(raw)) {
            is ParsedR8Packet.Alert -> {
                val alerts = parsed.allAlerts.ifEmpty { listOf(parsed.alert) }
                val seenIds = HashSet<String>(alerts.size)
                buildList(alerts.size) {
                    alerts.forEachIndexed { idx, slotAlert ->
                        if (slotAlert.band == RadarBand.UNKNOWN) return@forEachIndexed
                        val direction = if (capabilities.supportsArrows) {
                            slotAlert.direction
                        } else {
                            RadarDirection.UNKNOWN
                        }
                        val freqMhz = if (capabilities.supportsFrequency && slotAlert.band != RadarBand.LASER) {
                            sanitizeFrequencyMhzForBand(
                                slotAlert.band,
                                slotAlert.frequencyMhz
                                    ?: (if (idx == 0) parsed.frequencyMhz else null)
                                    ?: Bogey.normalizeGhzToMhz(slotAlert.frequencyGhz)
                            )
                        } else {
                            null
                        }
                        val strength = if (slotAlert.band == RadarBand.LASER) {
                            8
                        } else {
                            slotAlert.signalBars.coerceIn(1, 8)
                        }
                        val baseId = "uniden_${capabilities.shortName.lowercase(Locale.US)}_${slotAlert.band.name}_${freqMhz ?: "any"}_${direction.name}"
                        val bogeyId = if (seenIds.add(baseId)) baseId else "${baseId}_s${idx + 1}".also { seenIds.add(it) }
                        add(
                            Bogey(
                                id = bogeyId,
                                band = slotAlert.band,
                                frequencyMhz = freqMhz,
                                signalStrength = strength,
                                direction = direction,
                                isPriority = isEmpty(),
                                isMuted = slotAlert.isMuted,
                                isJunked = false
                            )
                        )
                    }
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
            val frequencyMhz: Int? = Bogey.normalizeGhzToMhz(alert.frequencyGhz),
            val allAlerts: List<UnidenAlert> = listOf(alert),
            val allRawStrengths: List<Int?> = listOf(rawStrength),
            val hardwareMuteReason: RadarMuteReason? = alert.hardwareMuteReason
        ) : ParsedR8Packet

        data class Heartbeat(
            val isMuted: Boolean,
            val rawSummary: String? = null,
            val isAlertClear: Boolean = false,
            val isDecayingZeroBar: Boolean = false
        ) : ParsedR8Packet
    }

    /**
     * Structured command response or confirmation report decoded from R8w notify characteristic
     * `5987B4EF` (`RDrespACK`, `RDrespNAK`, `RDrptMUTE:1=1`, `RDrptMUTE:0=1`, `RDrptMMEM:1=0,24115`).
     */
    data class R8wCommandResponse(
        val rawText: String,
        val isAck: Boolean,
        val isNak: Boolean,
        val statusLabel: String,
        val isMuteReport: Boolean = false,
        val isMmemReport: Boolean = false,
        val reportedMuted: Boolean? = null,
        val reportedMmemFreqMhz: Int? = null,
        val isRecognized: Boolean = isAck || isNak || isMuteReport || isMmemReport
    )

    fun isR8wCommandResponseFrame(raw: ByteArray): Boolean {
        if (raw.isEmpty()) return false
        val cleaned = String(raw, StandardCharsets.UTF_8)
            .replace("\u0000", "")
            .replace("\r", "")
            .replace("\n", "")
            .trim()
        val upper = cleaned.uppercase(Locale.US)
        return upper.startsWith("RDRESPACK") ||
            upper.startsWith("RDRESPNAK") ||
            upper.startsWith("RDRPTMUTE:") ||
            upper.startsWith("RDRPTMMEM:")
    }

    fun parseCommandResponse(raw: ByteArray): R8wCommandResponse {
        val cleaned = String(raw, StandardCharsets.UTF_8)
            .replace("\u0000", "")
            .replace("\r", "")
            .replace("\n", "")
            .trim()
        val upper = cleaned.uppercase(Locale.US)
        val isMuteReport = upper.startsWith("RDRPTMUTE:")
        val isMmemReport = upper.startsWith("RDRPTMMEM:")
        val isNak = !isMuteReport && !isMmemReport && (upper.startsWith("RDRESPNAK") || upper.contains("NAK") || upper.contains("ERR"))
        val isAck = !isNak && !isMuteReport && !isMmemReport && (upper.startsWith("RDRESPACK") || upper.contains("ACK") || upper == "OK")
        val reportedMuted: Boolean? = if (isMuteReport) {
            val payload = cleaned.substringAfter(':', "").trim()
            val targetState = payload.substringBefore('=').trim()
            when (targetState) {
                "1" -> true
                "0" -> false
                else -> null
            }
        } else {
            null
        }
        val reportedMmemFreqMhz: Int? = if (isMmemReport) {
            val payload = cleaned.substringAfter(':', "").trim()
            payload.substringAfter(',', "").trim().toIntOrNull()
        } else {
            null
        }
        val isRecognized = isAck || isNak || isMuteReport || isMmemReport
        val statusLabel = when {
            isAck -> "ACK"
            isNak -> "NAK"
            isMuteReport -> when (reportedMuted) {
                true -> "RPT_MUTE_ON"
                false -> "RPT_MUTE_OFF"
                null -> "RPT_MUTE"
            }
            isMmemReport -> if (reportedMmemFreqMhz != null) "RPT_MMEM($reportedMmemFreqMhz)" else "RPT_MMEM"
            cleaned.isNotEmpty() -> cleaned
            else -> "EMPTY"
        }
        return R8wCommandResponse(
            rawText = cleaned.ifBlank { BlePacketLogger.formatHex(raw) },
            isAck = isAck,
            isNak = isNak,
            statusLabel = statusLabel,
            isMuteReport = isMuteReport,
            isMmemReport = isMmemReport,
            reportedMuted = reportedMuted,
            reportedMmemFreqMhz = reportedMmemFreqMhz,
            isRecognized = isRecognized
        )
    }

    /**
     * Defensive telemetry heartbeat decoded from R8w characteristic `6C290D2E`
     * (e.g., `12.7&0&SE,67,124,C&0&4&N&D` or `12.7&0&0,0,0,D&0&1&N&D`).
     * The 4th comma field of the nav block (`C` / `D`) reports R8w internal GPS lock status
     * (`C` = GPS locked, `D` = GPS lost).
     */
    data class R8wTelemetryHeartbeat(
        val batteryVolts: Double? = null,
        val isMuted: Boolean = false,
        val compass: String? = null,
        val speedMph: Double? = null,
        val altitudeFeet: Double? = null,
        val altitudeMeters: Double? = null,
        val modeCode: String? = null,
        val modeLabel: String? = null,
        val sensitivityMode: UnidenSensitivityMode? = null,
        val isGpsLocked: Boolean? = null,
        val gpsLockCode: String? = null,
        val rawText: String = ""
    ) {
        val summary: String
            get() = buildList {
                batteryVolts?.let { add(String.format(Locale.US, "%.1fV", it)) }
                if (isMuted) add("MUTED")
                when (isGpsLocked) {
                    true -> add("GPS:LOCK")
                    false -> add("GPS:LOST")
                    null -> modeLabel?.let { add(it) }
                }
                compass?.let { add(it) }
                speedMph?.let { add("${it.toInt()}mph") }
                altitudeFeet?.let { add("${it.toInt()}ft") }
            }.joinToString(" • ").ifBlank { rawText.ifBlank { "Heartbeat" } }
    }

    /**
     * Stateful `6C290D2E` GPS cold-lock spike filter.
     * Tracks `D -> C` GPS re-lock transitions and clamps implausible single-frame speed
     * (`> 120 mph` jump in `<= 2s`) or altitude (`< -300 ft` or `> 500 ft` single-second jump)
     * spikes during the first [COLD_LOCK_CLAMP_WINDOW_MS] (`2_000L` ms) after re-lock.
     */
    class R8wGpsColdLockFilter {
        companion object {
            const val COLD_LOCK_CLAMP_WINDOW_MS: Long = 2_000L
            const val MAX_COLD_LOCK_SPEED_JUMP_MPH: Double = 120.0
            const val MIN_COLD_LOCK_ALTITUDE_FEET: Double = -300.0
            const val MAX_COLD_LOCK_ALTITUDE_JUMP_FEET_PER_SEC: Double = 500.0
        }

        data class FilterResult(
            val heartbeat: R8wTelemetryHeartbeat,
            val speedClamped: Boolean = false,
            val altitudeClamped: Boolean = false,
            val relockTransitionDetected: Boolean = false
        )

        private var lastGpsLocked: Boolean? = null
        private var coldLockWindowUntilMs: Long = 0L
        private var lastAcceptedSpeedMph: Double? = null
        private var lastAcceptedSpeedAtMs: Long = 0L
        private var lastAcceptedAltitudeFeet: Double? = null
        private var lastAcceptedAltitudeAtMs: Long = 0L

        @Synchronized
        fun reset() {
            lastGpsLocked = null
            coldLockWindowUntilMs = 0L
            lastAcceptedSpeedMph = null
            lastAcceptedSpeedAtMs = 0L
            lastAcceptedAltitudeFeet = null
            lastAcceptedAltitudeAtMs = 0L
        }

        @Synchronized
        fun filter(
            heartbeat: R8wTelemetryHeartbeat,
            nowMs: Long = System.currentTimeMillis()
        ): FilterResult {
            val prevLocked = lastGpsLocked
            val currLocked = heartbeat.isGpsLocked
            val relockDetected = prevLocked == false && currLocked == true
            if (relockDetected) {
                coldLockWindowUntilMs = nowMs + COLD_LOCK_CLAMP_WINDOW_MS
            }
            if (currLocked != null) {
                lastGpsLocked = currLocked
            }

            // While R8w internal GPS reports `D` (lost), do not emit detector speed/altitude spikes
            if (currLocked == false) {
                return FilterResult(
                    heartbeat = heartbeat.copy(
                        speedMph = null,
                        altitudeFeet = null,
                        altitudeMeters = null
                    )
                )
            }

            val inColdLockWindow = coldLockWindowUntilMs > 0L && nowMs <= coldLockWindowUntilMs
            var outSpeed = heartbeat.speedMph
            var speedClamped = false
            if (outSpeed != null) {
                if (inColdLockWindow) {
                    val baselineSpeed = if (
                        lastAcceptedSpeedMph != null &&
                        (nowMs - lastAcceptedSpeedAtMs) in 0L..COLD_LOCK_CLAMP_WINDOW_MS
                    ) {
                        lastAcceptedSpeedMph!!
                    } else {
                        0.0
                    }
                    if (abs(outSpeed - baselineSpeed) > MAX_COLD_LOCK_SPEED_JUMP_MPH) {
                        outSpeed = null
                        speedClamped = true
                    }
                }
                if (outSpeed != null) {
                    lastAcceptedSpeedMph = outSpeed
                    lastAcceptedSpeedAtMs = nowMs
                }
            }

            var outAltFeet = heartbeat.altitudeFeet
            var outAltMeters = heartbeat.altitudeMeters
            var altitudeClamped = false
            if (outAltFeet != null) {
                if (inColdLockWindow) {
                    val belowFloor = outAltFeet < MIN_COLD_LOCK_ALTITUDE_FEET
                    val prevAlt = lastAcceptedAltitudeFeet
                    val singleSecondSpike = if (prevAlt != null && lastAcceptedAltitudeAtMs > 0L) {
                        val dtMs = (nowMs - lastAcceptedAltitudeAtMs).coerceAtLeast(1L)
                        val deltaFt = abs(outAltFeet - prevAlt)
                        (dtMs <= 1_500L && deltaFt > MAX_COLD_LOCK_ALTITUDE_JUMP_FEET_PER_SEC) ||
                            (dtMs <= COLD_LOCK_CLAMP_WINDOW_MS &&
                                (deltaFt * 1_000.0 / dtMs.toDouble()) > MAX_COLD_LOCK_ALTITUDE_JUMP_FEET_PER_SEC)
                    } else {
                        false
                    }
                    if (belowFloor || singleSecondSpike) {
                        outAltFeet = null
                        outAltMeters = null
                        altitudeClamped = true
                    }
                }
                if (outAltFeet != null) {
                    lastAcceptedAltitudeFeet = outAltFeet
                    lastAcceptedAltitudeAtMs = nowMs
                }
            }

            val adjusted = if (speedClamped || altitudeClamped) {
                heartbeat.copy(
                    speedMph = outSpeed,
                    altitudeFeet = outAltFeet,
                    altitudeMeters = outAltMeters
                )
            } else {
                heartbeat
            }
            return FilterResult(
                heartbeat = adjusted,
                speedClamped = speedClamped,
                altitudeClamped = altitudeClamped,
                relockTransitionDetected = relockDetected
            )
        }
    }

    /**
     * Defensively parses R8w `6C290D2E` `&`-delimited ASCII telemetry heartbeats without crashing
     * on variable field lengths. Parses the 4th comma field of the nav block (`C` = GPS locked,
     * `D` = GPS lost) strictly as GPS lock status rather than sensitivity mode.
     */
    fun parseR8wTelemetryHeartbeat(raw: ByteArray): R8wTelemetryHeartbeat? {
        if (raw.isEmpty()) return null
        val text = String(raw, StandardCharsets.US_ASCII)
            .replace("\u0000", "")
            .replace("\r", "")
            .replace("\n", "")
            .trim()
        if (text.isEmpty() || !text.contains('&')) return null
        val parts = text.split('&').map { it.trim() }
        if (parts.size < 2) return null

        val batteryVolts = parts.getOrNull(0)?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 4.0..24.0 }
        val muteRaw = parts.getOrNull(1)?.uppercase(Locale.US).orEmpty()
        val isMuted = muteRaw == "1" || muteRaw == "M" || muteRaw == "MUTE" || muteRaw == "TRUE"

        var compass: String? = null
        var speedMph: Double? = null
        var altitudeFeet: Double? = null
        var altitudeMeters: Double? = null
        var modeCode: String? = null
        var modeLabel: String? = null
        var sensitivityMode: UnidenSensitivityMode? = null
        var isGpsLocked: Boolean? = null
        var gpsLockCode: String? = null

        val navBlock = parts.getOrNull(2).orEmpty()
        if (navBlock.isNotEmpty()) {
            val sub = navBlock.split(',').map { it.trim() }
            val rawCompass = sub.getOrNull(0)?.uppercase(Locale.US).orEmpty()
            if (rawCompass in setOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")) {
                compass = rawCompass
            }
            val rawGpsOrMode = sub.getOrNull(3)?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
            if (rawGpsOrMode != null) {
                modeCode = rawGpsOrMode
                when (rawGpsOrMode) {
                    "C" -> {
                        isGpsLocked = true
                        gpsLockCode = "C"
                        modeLabel = "GPS Lock"
                        sensitivityMode = null
                    }
                    "D" -> {
                        isGpsLocked = false
                        gpsLockCode = "D"
                        modeLabel = "GPS Lost"
                        sensitivityMode = null
                    }
                    "H" -> {
                        modeLabel = "Highway"
                        sensitivityMode = UnidenSensitivityMode.HIGHWAY
                    }
                    "A" -> {
                        modeLabel = "Auto"
                        sensitivityMode = UnidenSensitivityMode.AUTO
                    }
                    else -> {
                        modeLabel = rawGpsOrMode
                        sensitivityMode = null
                    }
                }
            }
            if (isGpsLocked != false) {
                val rawSpeed = sub.getOrNull(1)?.toDoubleOrNull()
                if (rawSpeed != null && rawSpeed.isFinite() && rawSpeed in 0.0..240.0) {
                    if (compass != null || rawSpeed > 0.0 || isGpsLocked == true) {
                        speedMph = rawSpeed
                    }
                }
                val rawAlt = sub.getOrNull(2)?.toDoubleOrNull()
                if (rawAlt != null && rawAlt.isFinite() && rawAlt in -1_500.0..30_000.0) {
                    if (compass != null || rawAlt != 0.0 || isGpsLocked == true) {
                        altitudeFeet = rawAlt
                        altitudeMeters = rawAlt * FEET_TO_METERS
                    }
                }
            }
        }

        if (batteryVolts == null && compass == null && speedMph == null && modeCode == null && parts.size < 3) {
            return null
        }
        return R8wTelemetryHeartbeat(
            batteryVolts = batteryVolts,
            isMuted = isMuted,
            compass = compass,
            speedMph = speedMph,
            altitudeFeet = altitudeFeet,
            altitudeMeters = altitudeMeters,
            modeCode = modeCode,
            modeLabel = modeLabel,
            sensitivityMode = sensitivityMode,
            isGpsLocked = isGpsLocked,
            gpsLockCode = gpsLockCode,
            rawText = text
        )
    }

    /**
     * Decodes Uniden R8w `15005991` binary TLV GPS POI notifications (`00 00` or `<= 2B` -> empty list):
     * - `type == 0x01 && len == 0x0B` (13B): float32 BE lat, float32 BE lon, uint16 BE headingDeg (`0..359`), uint8 speedLimit (`0 -> null`) -> [DetectorGpsPoiType.SPEED_CAMERA]
     * - `type == 0x02 && len == 0x0A` (12B): float32 BE lat, float32 BE lon, uint16 BE headingDeg (`0..359`) -> [DetectorGpsPoiType.RED_LIGHT_CAMERA]
     * - `type == 0x03 && len == 0x08` (10B): float32 BE lat, float32 BE lon, `headingDeg = null` -> [DetectorGpsPoiType.USER_MARK] (plot-only)
     *
     * Drops any record with non-finite, zero, or out-of-range coordinates (`lat !in -90.0..90.0 || lon !in -180.0..180.0`).
     */
    fun parseDetectorGpsPois(bytes: ByteArray): List<DetectorGpsPoi> {
        if (bytes.size <= 2) return emptyList()
        if (bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte()) return emptyList()

        val result = ArrayList<DetectorGpsPoi>()
        var pos = 0
        while (pos + 2 <= bytes.size) {
            val type = bytes[pos].toInt() and 0xFF
            val len = bytes[pos + 1].toInt() and 0xFF
            if (type == 0x00 && len == 0x00) break
            if (len <= 0 || pos + 2 + len > bytes.size) break

            when {
                type == 0x01 && len == 0x0B -> {
                    val lat = readFloat32Be(bytes, pos + 2).toDouble()
                    val lon = readFloat32Be(bytes, pos + 6).toDouble()
                    if (isValidDetectorPoiCoordinate(lat, lon)) {
                        val rawHeading = readUint16Be(bytes, pos + 10)
                        val headingDeg = rawHeading.takeIf { it in 0..359 }
                        val rawSpeedLimit = bytes[pos + 12].toInt() and 0xFF
                        val speedLimit = rawSpeedLimit.takeIf { it > 0 }
                        result.add(
                            DetectorGpsPoi(
                                type = DetectorGpsPoiType.SPEED_CAMERA,
                                latitude = lat,
                                longitude = lon,
                                headingDeg = headingDeg,
                                speedLimit = speedLimit
                            )
                        )
                    }
                }
                type == 0x02 && len == 0x0A -> {
                    val lat = readFloat32Be(bytes, pos + 2).toDouble()
                    val lon = readFloat32Be(bytes, pos + 6).toDouble()
                    if (isValidDetectorPoiCoordinate(lat, lon)) {
                        val rawHeading = readUint16Be(bytes, pos + 10)
                        val headingDeg = rawHeading.takeIf { it in 0..359 }
                        result.add(
                            DetectorGpsPoi(
                                type = DetectorGpsPoiType.RED_LIGHT_CAMERA,
                                latitude = lat,
                                longitude = lon,
                                headingDeg = headingDeg,
                                speedLimit = null
                            )
                        )
                    }
                }
                type == 0x03 && len == 0x08 -> {
                    val lat = readFloat32Be(bytes, pos + 2).toDouble()
                    val lon = readFloat32Be(bytes, pos + 6).toDouble()
                    if (isValidDetectorPoiCoordinate(lat, lon)) {
                        result.add(
                            DetectorGpsPoi(
                                type = DetectorGpsPoiType.USER_MARK,
                                latitude = lat,
                                longitude = lon,
                                headingDeg = null,
                                speedLimit = null
                            )
                        )
                    }
                }
            }
            pos += 2 + len
        }
        return result
    }

    private fun isValidDetectorPoiCoordinate(lat: Double, lon: Double): Boolean {
        if (!lat.isFinite() || !lon.isFinite()) return false
        if (lat == 0.0 || lon == 0.0) return false
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
        return true
    }

    private fun readFloat32Be(bytes: ByteArray, offset: Int): Float {
        val bits = ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
        return Float.fromBits(bits)
    }

    private fun readUint16Be(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 8) or
            (bytes[offset + 1].toInt() and 0xFF)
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


