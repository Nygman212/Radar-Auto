package com.example.uniden

import com.example.state.Bogey
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.V1AnalyzerModeOption
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Validated Valentine Research Extended Serial Protocol (ESP) binary frame.
 *
 * Frame layout (checksummed ESP v3.012):
 * `[SOF=0xAA, destId, origId, packetId, payloadLen, ...payload(payloadLen-1 bytes)..., checksum, EOF=0xAB]`
 * where `checksum = sum(SOF..lastPayloadByte) & 0xFF`.
 */
data class V1EspFrame(
    val destId: Byte,
    val origId: Byte,
    val packetId: Byte,
    val payload: ByteArray,
    val checksum: Byte,
    val rawBytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is V1EspFrame) return false
        return destId == other.destId &&
            origId == other.origId &&
            packetId == other.packetId &&
            checksum == other.checksum &&
            payload.contentEquals(other.payload) &&
            rawBytes.contentEquals(other.rawBytes)
    }

    override fun hashCode(): Int {
        var result = destId.toInt()
        result = 31 * result + origId.toInt()
        result = 31 * result + packetId.toInt()
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + checksum.toInt()
        result = 31 * result + rawBytes.contentHashCode()
        return result
    }
}

/**
 * Decoded `infDisplayData` (`0x31`) telemetry snapshot from a Valentine One Gen2 / V1 ESP bus.
 */
data class V1DisplayData(
    val bogeyCounterImage1: Int,
    val bogeyCounterImage2: Int,
    val signalStrengthBarMask: Int,
    val bandArrowImage1: Int,
    val bandArrowImage2: Int,
    val aux0: Int,
    val aux1: Int,
    val aux2: Int,
    val isMuted: Boolean,
    val analyzerMode: V1AnalyzerModeOption?,
    val isLaserActive: Boolean,
    val laserDirection: RadarDirection
) {
    val signalStrengthLedBars: Int
        get() = Integer.bitCount(signalStrengthBarMask and 0xFF).coerceIn(0, 8)

    /**
     * Produces a normalized priority Laser [Bogey] when [isLaserActive] is `true`, or `null`
     * when no Laser alert is currently illuminated on the V1 display.
     */
    fun toLaserBogey(isMutedOverride: Boolean = isMuted): Bogey? {
        if (!isLaserActive) return null
        return Bogey(
            id = "v1_LASER_${laserDirection.name}",
            band = RadarBand.LASER,
            frequencyMhz = null,
            signalStrength = 8,
            direction = laserDirection,
            isPriority = true,
            isMuted = isMutedOverride,
            isJunked = false
        )
    }
}

/**
 * Single row decoded from an `infAlertData` (`0x43`) packet.
 */
data class V1AlertRow(
    val index: Int,
    val count: Int,
    val band: RadarBand,
    val frequencyMhz: Int?,
    val frontRawStrength: Int,
    val rearRawStrength: Int,
    val frontBars: Int,
    val rearBars: Int,
    val signalStrength: Int,
    val direction: RadarDirection,
    val isPriority: Boolean,
    val isJunked: Boolean
) {
    fun toBogey(isMuted: Boolean): Bogey {
        val normalizedFreq = if (band == RadarBand.LASER) null else frequencyMhz?.takeIf { it > 0 }
        val normalizedStrength = if (band == RadarBand.LASER) 8 else signalStrength.coerceIn(1, 8)
        val stableId = "v1_${band.name}_${normalizedFreq ?: "row$index"}_${direction.name}"
        return Bogey(
            id = stableId,
            band = band,
            frequencyMhz = normalizedFreq,
            signalStrength = normalizedStrength,
            direction = direction,
            isPriority = isPriority,
            isMuted = isMuted,
            isJunked = isJunked
        )
    }
}

/**
 * Completed multi-bogey radar alert table snapshot emitted when `count == 0` (clear) or
 * `index == count` (full table `1..count` received).
 */
data class V1AlertTableSnapshot(
    val rows: List<V1AlertRow>
) {
    fun toBogeys(isMuted: Boolean): List<Bogey> = rows.map { it.toBogey(isMuted = isMuted) }
}

/**
 * Result returned by [V1EspStreamReassembler.feed] separating extracted valid ESP frames from
 * any malformed/bad-checksum byte slices discarded during stream resynchronization.
 */
data class V1EspReassemblyResult(
    val frames: List<V1EspFrame>,
    val droppedMalformedBytes: List<ByteArray>
)

/**
 * Stateful BLE notification stream reassembler for Valentine ESP frames.
 *
 * Handles:
 * - Multi-packet BLE fragmentation (e.g., 20-byte ATT payloads split across notifications)
 * - Coalesced back-to-back ESP frames inside a single notification
 * - Leading noise, invalid payload lengths, wrong EOF markers, and corrupt checksums (silently
 *   discarded without throwing or stalling subsequent valid frames)
 */
class V1EspStreamReassembler(
    private val maxBufferBytes: Int = DEFAULT_MAX_BUFFER_BYTES
) {
    companion object {
        const val DEFAULT_MAX_BUFFER_BYTES: Int = 512
        private const val MAX_VALID_ESP_PAYLOAD_LEN: Int = 64
    }

    private val lock = Any()
    private val buffer = ArrayList<Byte>(64)

    fun reset() {
        synchronized(lock) {
            buffer.clear()
        }
    }

    fun bufferedByteCount(): Int = synchronized(lock) { buffer.size }

    fun feed(chunk: ByteArray): V1EspReassemblyResult {
        if (chunk.isEmpty()) {
            return V1EspReassemblyResult(emptyList(), emptyList())
        }
        val validFrames = mutableListOf<V1EspFrame>()
        val droppedSlices = mutableListOf<ByteArray>()

        synchronized(lock) {
            for (b in chunk) {
                buffer.add(b)
            }
            if (buffer.size > maxBufferBytes) {
                val overflowCount = buffer.size - maxBufferBytes
                val discarded = ByteArray(overflowCount) { idx -> buffer[idx] }
                discardPrefixLocked(overflowCount)
                droppedSlices.add(discarded)
            }

            while (buffer.isNotEmpty()) {
                val sofIndex = indexOfSofLocked()
                if (sofIndex < 0) {
                    // No SOF marker anywhere in buffer; discard garbage immediately.
                    droppedSlices.add(drainAllLocked())
                    break
                }
                if (sofIndex > 0) {
                    droppedSlices.add(drainPrefixLocked(sofIndex))
                }

                // Need at least 5 header bytes (SOF, dest, orig, packetId, payloadLen) to know frame length.
                if (buffer.size < V1EspPacketCodec.MIN_HEADER_SIZE) {
                    break
                }

                val payloadLen = buffer[4].toInt() and 0xFF
                if (payloadLen < 1 || payloadLen > MAX_VALID_ESP_PAYLOAD_LEN) {
                    // Impossible checksummed payload length; drop SOF and resync on next 0xAA.
                    droppedSlices.add(drainPrefixLocked(1))
                    continue
                }

                val expectedTotalLen = V1EspPacketCodec.HEADER_AND_EOF_OVERHEAD + payloadLen
                if (buffer.size < expectedTotalLen) {
                    // Check if another SOF appears inside a clearly corrupt header? No — valid binary
                    // payloads (frequencies, signal strengths) can legitimately contain 0xAA. Wait for
                    // remaining BLE notification fragment(s).
                    break
                }

                val candidate = ByteArray(expectedTotalLen) { idx -> buffer[idx] }
                val parsed = V1EspPacketCodec.parseFrame(candidate)
                if (parsed != null) {
                    discardPrefixLocked(expectedTotalLen)
                    validFrames.add(parsed)
                } else {
                    // Bad EOF or bad checksum. If the candidate ends with 0xAB (complete malformed
                    // frame with bad checksum) and contains no embedded 0xAA after index 0, discard
                    // the entire bad frame cleanly; otherwise advance past the false SOF to resync.
                    val embeddedSof = indexOfByte(candidate, V1EspPacketCodec.SOF, startIndex = 1)
                    if (candidate[expectedTotalLen - 1] == V1EspPacketCodec.EOF && embeddedSof < 0) {
                        discardPrefixLocked(expectedTotalLen)
                        droppedSlices.add(candidate)
                    } else if (embeddedSof > 0) {
                        droppedSlices.add(drainPrefixLocked(embeddedSof))
                    } else {
                        droppedSlices.add(drainPrefixLocked(1))
                    }
                }
            }
        }

        return V1EspReassemblyResult(
            frames = validFrames,
            droppedMalformedBytes = droppedSlices
        )
    }

    private fun indexOfSofLocked(): Int {
        for (i in 0 until buffer.size) {
            if (buffer[i] == V1EspPacketCodec.SOF) return i
        }
        return -1
    }

    private fun indexOfByte(bytes: ByteArray, target: Byte, startIndex: Int): Int {
        for (i in startIndex until bytes.size) {
            if (bytes[i] == target) return i
        }
        return -1
    }

    private fun discardPrefixLocked(count: Int) {
        val n = count.coerceIn(0, buffer.size)
        if (n <= 0) return
        if (n == buffer.size) {
            buffer.clear()
        } else {
            buffer.subList(0, n).clear()
        }
    }

    private fun drainPrefixLocked(count: Int): ByteArray {
        val n = count.coerceIn(0, buffer.size)
        val out = ByteArray(n) { idx -> buffer[idx] }
        discardPrefixLocked(n)
        return out
    }

    private fun drainAllLocked(): ByteArray = drainPrefixLocked(buffer.size)
}

/**
 * Stateful multi-bogey alert table assembler for `infAlertData` (`0x43`) rows.
 *
 * Buffers rows `1..count` and emits a complete [V1AlertTableSnapshot] when `index == count`,
 * or immediately emits an empty snapshot when `count == 0`.
 */
class V1AlertTableAssembler {
    private val lock = Any()
    private var expectedCount: Int = 0
    private val bufferedRows = LinkedHashMap<Int, V1AlertRow>()

    fun reset() {
        synchronized(lock) {
            expectedCount = 0
            bufferedRows.clear()
        }
    }

    fun onAlertRow(row: V1AlertRow): V1AlertTableSnapshot? {
        synchronized(lock) {
            if (row.count <= 0) {
                expectedCount = 0
                bufferedRows.clear()
                return V1AlertTableSnapshot(emptyList())
            }
            if (row.index !in 1..row.count) {
                return null
            }
            if (row.index == 1 || row.count != expectedCount) {
                bufferedRows.clear()
                expectedCount = row.count
            }
            bufferedRows[row.index] = row
            if (row.index == row.count) {
                val ordered = (1..row.count).mapNotNull { idx -> bufferedRows[idx] }
                bufferedRows.clear()
                expectedCount = 0
                return V1AlertTableSnapshot(ordered)
            }
            return null
        }
    }
}

/**
 * Pure Valentine Research ESP binary framing, parsing, and outbound command codec.
 *
 * Implements Valentine ESP v3.012 checksummed binary framing (`SOF = 0xAA`, `EOF = 0xAB`,
 * 8-bit additive checksum `sum(SOF..lastPayloadByte) & 0xFF`), `infDisplayData` (`0x31`),
 * `infAlertData` (`0x43`) multi-bogey decoding, `respVersion` (`0x02`), and outbound command
 * encoders (`reqVersion`, `reqStartAlertData`, `reqMuteOn`, `reqMuteOff`, `reqChangeMode`).
 */
object V1EspPacketCodec {

    // Framing markers
    const val SOF: Byte = 0xAA.toByte()
    const val EOF: Byte = 0xAB.toByte()
    const val MIN_HEADER_SIZE: Int = 5 // SOF + destId + origId + packetId + payloadLen
    const val HEADER_AND_EOF_OVERHEAD: Int = 6 // 5-byte header + 1-byte EOF (payloadLen includes checksum)
    const val MIN_CHECKSUMMED_FRAME_SIZE: Int = 7 // 5-byte header + 1-byte checksum + 1-byte EOF

    // ESP Destination Identifiers (0xD0 + deviceId)
    const val DEST_CONCEALED_DISPLAY: Byte = 0xD0.toByte()
    const val DEST_REMOTE_AUDIO: Byte = 0xD1.toByte()
    const val DEST_SAVVY: Byte = 0xD2.toByte()
    const val DEST_V1CONNECTION: Byte = 0xD4.toByte()
    const val DEST_GENERAL_BROADCAST: Byte = 0xD8.toByte()
    const val DEST_V1_NO_CHECKSUM: Byte = 0xD9.toByte()
    const val DEST_V1_CHECKSUM: Byte = 0xDA.toByte()

    // ESP Originator Identifiers (0xE0 + deviceId)
    const val ORIG_V1CONNECTION: Byte = 0xE4.toByte()
    const val ORIG_V1_NO_CHECKSUM: Byte = 0xE9.toByte()
    const val ORIG_V1_CHECKSUM: Byte = 0xEA.toByte()

    // ESP Packet Identifiers
    const val PACKET_REQ_VERSION: Byte = 0x01.toByte()
    const val PACKET_RESP_VERSION: Byte = 0x02.toByte()
    const val PACKET_INF_DISPLAY_DATA: Byte = 0x31.toByte()
    const val PACKET_REQ_MUTE_ON: Byte = 0x34.toByte()
    const val PACKET_REQ_MUTE_OFF: Byte = 0x35.toByte()
    const val PACKET_REQ_CHANGE_MODE: Byte = 0x36.toByte()
    const val PACKET_REQ_START_ALERT_DATA: Byte = 0x41.toByte()
    const val PACKET_REQ_STOP_ALERT_DATA: Byte = 0x42.toByte()
    const val PACKET_INF_ALERT_DATA: Byte = 0x43.toByte()
    const val PACKET_INF_V1_BUSY: Byte = 0x68.toByte()

    // reqChangeMode (0x36) mode argument bytes
    const val MODE_BYTE_ALL_BOGEYS: Byte = 0x01.toByte()
    const val MODE_BYTE_LOGIC: Byte = 0x02.toByte()
    const val MODE_BYTE_ADVANCED_LOGIC: Byte = 0x03.toByte()

    // infDisplayData (0x31) 7-segment mode glyphs (bits 0..6, ignoring bit 7 decimal point)
    private const val SEG_CHAR_ALL_BOGEYS_A: Int = 0x77 // 'A' (a,b,c,e,f,g)
    private const val SEG_CHAR_LOGIC_SMALL_L_ESP: Int = 0x18 // 'l' (d,e)
    private const val SEG_CHAR_LOGIC_SMALL_L_ALT: Int = 0x30 // 'l' (e,f)
    private const val SEG_CHAR_ADVANCED_LOGIC_BIG_L: Int = 0x38 // 'L' (d,e,f)

    // Band / Arrow bitmasks shared by infDisplayData (d3/d4) and infAlertData (b5)
    const val BIT_BAND_LASER: Int = 0x01
    const val BIT_BAND_KA: Int = 0x02
    const val BIT_BAND_K: Int = 0x04
    const val BIT_BAND_X: Int = 0x08
    const val BIT_BAND_KU: Int = 0x10
    const val BIT_ARROW_FRONT: Int = 0x20
    const val BIT_ARROW_SIDE: Int = 0x40
    const val BIT_ARROW_REAR: Int = 0x80

    // infDisplayData aux0 & band-arrow display image mute bits
    const val DISPLAY_AUX0_SOFT_MUTE_BIT: Int = 0x01
    const val DISPLAY_BAND_ARROW_MUTE_BIT: Int = 0x10

    // infAlertData aux0 bits
    const val ALERT_AUX0_JUNKED_BIT: Int = 0x40 // Bit 6: K-Verifier false-alarm retraction
    const val ALERT_AUX0_PRIORITY_BIT: Int = 0x80 // Bit 7: Priority bogey

    /**
     * Computes the Valentine ESP 8-bit additive checksum (`sum(bytes[0 until length]) & 0xFF`).
     */
    fun computeChecksum(bytes: ByteArray, length: Int = bytes.size): Byte {
        var sum = 0
        val bound = length.coerceIn(0, bytes.size)
        for (i in 0 until bound) {
            sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    /**
     * Builds a checksummed Valentine ESP frame (`SOF=0xAA .. EOF=0xAB`) where `payloadLen` equals
     * `payload.size + 1` (covering payload bytes plus the trailing 8-bit additive checksum).
     */
    fun buildChecksummedEspFrame(
        packetId: Byte,
        payload: ByteArray = ByteArray(0),
        destId: Byte = DEST_V1_CHECKSUM,
        origId: Byte = ORIG_V1CONNECTION
    ): ByteArray {
        val payloadLenWithChecksum = (payload.size + 1) and 0xFF
        val totalLen = HEADER_AND_EOF_OVERHEAD + payloadLenWithChecksum
        val frame = ByteArray(totalLen)
        frame[0] = SOF
        frame[1] = destId
        frame[2] = origId
        frame[3] = packetId
        frame[4] = payloadLenWithChecksum.toByte()
        if (payload.isNotEmpty()) {
            payload.copyInto(frame, destinationOffset = 5)
        }
        val checksumIndex = 5 + payload.size
        frame[checksumIndex] = computeChecksum(frame, checksumIndex)
        frame[checksumIndex + 1] = EOF
        return frame
    }

    /**
     * Validates a single complete checksummed ESP binary frame without throwing.
     */
    fun validateChecksummedFrame(bytes: ByteArray): Boolean {
        if (bytes.size < MIN_CHECKSUMMED_FRAME_SIZE) return false
        if (bytes[0] != SOF || bytes[bytes.lastIndex] != EOF) return false
        val payloadLen = bytes[4].toInt() and 0xFF
        if (payloadLen < 1) return false
        if (HEADER_AND_EOF_OVERHEAD + payloadLen != bytes.size) return false
        val checksumIndex = bytes.size - 2
        val expected = computeChecksum(bytes, checksumIndex)
        return bytes[checksumIndex] == expected
    }

    /**
     * Parses and validates a single complete checksummed ESP frame, returning `null` if malformed
     * or if the 8-bit checksum does not match.
     */
    fun parseFrame(bytes: ByteArray): V1EspFrame? {
        if (!validateChecksummedFrame(bytes)) return null
        val payloadLenWithChecksum = bytes[4].toInt() and 0xFF
        val dataLen = payloadLenWithChecksum - 1
        val payload = if (dataLen > 0) {
            bytes.copyOfRange(5, 5 + dataLen)
        } else {
            ByteArray(0)
        }
        val checksum = bytes[bytes.size - 2]
        return V1EspFrame(
            destId = bytes[1],
            origId = bytes[2],
            packetId = bytes[3],
            payload = payload,
            checksum = checksum,
            rawBytes = bytes.copyOf()
        )
    }

    /**
     * Parses an `infDisplayData` (`0x31`) payload (8 bytes: `d0..d7`) into [V1DisplayData].
     * Returns `null` if the payload is truncated.
     */
    fun parseInfDisplayData(payload: ByteArray): V1DisplayData? {
        if (payload.size < 8) return null
        val d0 = payload[0].toInt() and 0xFF
        val d1 = payload[1].toInt() and 0xFF
        val d2 = payload[2].toInt() and 0xFF
        val d3 = payload[3].toInt() and 0xFF
        val d4 = payload[4].toInt() and 0xFF
        val aux0 = payload[5].toInt() and 0xFF
        val aux1 = payload[6].toInt() and 0xFF
        val aux2 = payload[7].toInt() and 0xFF

        val combinedBandArrow = d3 or d4
        val isMuted = (aux0 and DISPLAY_AUX0_SOFT_MUTE_BIT) != 0 ||
            (combinedBandArrow and DISPLAY_BAND_ARROW_MUTE_BIT) != 0
        val analyzerMode = decodeAnalyzerModeFromDisplayImages(d0, d1)
        val isLaserActive = (combinedBandArrow and BIT_BAND_LASER) != 0
        val laserDirection = decodeArrowDirection(combinedBandArrow)

        return V1DisplayData(
            bogeyCounterImage1 = d0,
            bogeyCounterImage2 = d1,
            signalStrengthBarMask = d2,
            bandArrowImage1 = d3,
            bandArrowImage2 = d4,
            aux0 = aux0,
            aux1 = aux1,
            aux2 = aux2,
            isMuted = isMuted,
            analyzerMode = analyzerMode,
            isLaserActive = isLaserActive,
            laserDirection = laserDirection
        )
    }

    /**
     * Parses an `infAlertData` (`0x43`) payload (7 bytes: `b0..b6`) into a [V1AlertRow].
     * Returns `null` if the payload is truncated.
     */
    fun parseInfAlertDataRow(payload: ByteArray): V1AlertRow? {
        if (payload.size < 7) return null
        val b0 = payload[0].toInt() and 0xFF
        val index = (b0 ushr 4) and 0x0F
        val count = b0 and 0x0F

        val freqMsb = payload[1].toInt() and 0xFF
        val freqLsb = payload[2].toInt() and 0xFF
        val rawFreqMhz = (freqMsb shl 8) or freqLsb

        val frontRaw = payload[3].toInt() and 0xFF
        val rearRaw = payload[4].toInt() and 0xFF
        val frontBars = normalizeRawStrengthToBars(frontRaw)
        val rearBars = normalizeRawStrengthToBars(rearRaw)
        val signalStrength = maxOf(frontBars, rearBars).coerceIn(1, 8)

        val bandArrow = payload[5].toInt() and 0xFF
        val band = decodeBand(bandArrow)
        val direction = decodeArrowDirection(bandArrow)

        val aux0 = payload[6].toInt() and 0xFF
        val isPriority = (aux0 and ALERT_AUX0_PRIORITY_BIT) != 0
        val isJunked = (aux0 and ALERT_AUX0_JUNKED_BIT) != 0

        val normalizedFreqMhz: Int? = if (count == 0 || band == RadarBand.LASER || rawFreqMhz <= 0) {
            null
        } else {
            rawFreqMhz
        }

        return V1AlertRow(
            index = index,
            count = count,
            band = band,
            frequencyMhz = normalizedFreqMhz,
            frontRawStrength = frontRaw,
            rearRawStrength = rearRaw,
            frontBars = frontBars,
            rearBars = rearBars,
            signalStrength = signalStrength,
            direction = direction,
            isPriority = isPriority,
            isJunked = isJunked
        )
    }

    /**
     * Parses a `respVersion` (`0x02`) ASCII payload (e.g., `"V4.1028"`).
     */
    fun parseRespVersion(payload: ByteArray): String? {
        if (payload.isEmpty()) return null
        val cleaned = payload
            .map { it.toInt() and 0xFF }
            .filter { it in 0x20..0x7E }
            .map { it.toChar() }
            .joinToString("")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    /**
     * Normalizes a raw V1 ESP 8-bit signal strength byte (`0..255`) into `0..8` bars
     * (`0` when inactive, `1..8` monotonic progression calibrated to real V1 hardware
     * strengths where `~130..182` maps into `5..6` bars and `180+` reaches `>= 6` bars).
     */
    fun normalizeRawStrengthToBars(rawStrength: Int): Int {
        val clamped = rawStrength.coerceIn(0, 255)
        return when {
            clamped == 0 -> 0
            clamped < 40 -> 1
            clamped < 70 -> 2
            clamped < 100 -> 3
            clamped < 130 -> 4
            clamped < 165 -> 5
            clamped < 195 -> 6
            clamped < 225 -> 7
            else -> 8
        }
    }

    fun decodeBand(bandArrowByte: Int): RadarBand = when {
        (bandArrowByte and BIT_BAND_LASER) != 0 -> RadarBand.LASER
        (bandArrowByte and BIT_BAND_KA) != 0 -> RadarBand.KA
        (bandArrowByte and BIT_BAND_K) != 0 -> RadarBand.K
        (bandArrowByte and BIT_BAND_X) != 0 -> RadarBand.X
        else -> RadarBand.UNKNOWN
    }

    fun decodeArrowDirection(bandArrowByte: Int): RadarDirection = when {
        (bandArrowByte and BIT_ARROW_FRONT) != 0 -> RadarDirection.FRONT
        (bandArrowByte and BIT_ARROW_SIDE) != 0 -> RadarDirection.SIDE
        (bandArrowByte and BIT_ARROW_REAR) != 0 -> RadarDirection.REAR
        else -> RadarDirection.UNKNOWN
    }

    fun decodeAnalyzerModeFromDisplayImages(image1: Int, image2: Int): V1AnalyzerModeOption? {
        return decodeSevenSegMode(image1 and 0x7F) ?: decodeSevenSegMode(image2 and 0x7F)
    }

    private fun decodeSevenSegMode(segments: Int): V1AnalyzerModeOption? = when (segments) {
        SEG_CHAR_ALL_BOGEYS_A -> V1AnalyzerModeOption.ALL_BOGEYS
        SEG_CHAR_LOGIC_SMALL_L_ESP,
        SEG_CHAR_LOGIC_SMALL_L_ALT -> V1AnalyzerModeOption.LOGIC
        SEG_CHAR_ADVANCED_LOGIC_BIG_L -> V1AnalyzerModeOption.ADVANCED_LOGIC
        else -> null
    }

    fun analyzerModeToByte(mode: V1AnalyzerModeOption): Byte = when (mode) {
        V1AnalyzerModeOption.ALL_BOGEYS -> MODE_BYTE_ALL_BOGEYS
        V1AnalyzerModeOption.LOGIC -> MODE_BYTE_LOGIC
        V1AnalyzerModeOption.ADVANCED_LOGIC -> MODE_BYTE_ADVANCED_LOGIC
    }

    fun packetIdLabel(packetId: Byte): String = when (packetId) {
        PACKET_REQ_VERSION -> "reqVersion(0x01)"
        PACKET_RESP_VERSION -> "respVersion(0x02)"
        PACKET_INF_DISPLAY_DATA -> "infDisplayData(0x31)"
        PACKET_REQ_MUTE_ON -> "reqMuteOn(0x34)"
        PACKET_REQ_MUTE_OFF -> "reqMuteOff(0x35)"
        PACKET_REQ_CHANGE_MODE -> "reqChangeMode(0x36)"
        PACKET_REQ_START_ALERT_DATA -> "reqStartAlertData(0x41)"
        PACKET_REQ_STOP_ALERT_DATA -> "reqStopAlertData(0x42)"
        PACKET_INF_ALERT_DATA -> "infAlertData(0x43)"
        PACKET_INF_V1_BUSY -> "infV1Busy(0x68)"
        else -> String.format(Locale.US, "esp(0x%02X)", packetId.toInt() and 0xFF)
    }

    // ── Outbound Command Encoders (Live TX & Replay/Test) ───────────────────────────────────

    fun encodeReqVersion(
        destId: Byte = DEST_V1_CHECKSUM,
        origId: Byte = ORIG_V1CONNECTION
    ): ByteArray = buildChecksummedEspFrame(
        packetId = PACKET_REQ_VERSION,
        payload = ByteArray(0),
        destId = destId,
        origId = origId
    )

    fun encodeReqStartAlertData(
        destId: Byte = DEST_V1_CHECKSUM,
        origId: Byte = ORIG_V1CONNECTION
    ): ByteArray = buildChecksummedEspFrame(
        packetId = PACKET_REQ_START_ALERT_DATA,
        payload = ByteArray(0),
        destId = destId,
        origId = origId
    )

    fun encodeReqStopAlertData(
        destId: Byte = DEST_V1_CHECKSUM,
        origId: Byte = ORIG_V1CONNECTION
    ): ByteArray = buildChecksummedEspFrame(
        packetId = PACKET_REQ_STOP_ALERT_DATA,
        payload = ByteArray(0),
        destId = destId,
        origId = origId
    )

    fun encodeReqMuteOn(
        destId: Byte = DEST_V1_CHECKSUM,
        origId: Byte = ORIG_V1CONNECTION
    ): ByteArray = buildChecksummedEspFrame(
        packetId = PACKET_REQ_MUTE_ON,
        payload = ByteArray(0),
        destId = destId,
        origId = origId
    )

    fun encodeReqMuteOff(
        destId: Byte = DEST_V1_CHECKSUM,
        origId: Byte = ORIG_V1CONNECTION
    ): ByteArray = buildChecksummedEspFrame(
        packetId = PACKET_REQ_MUTE_OFF,
        payload = ByteArray(0),
        destId = destId,
        origId = origId
    )

    fun encodeReqChangeMode(
        mode: V1AnalyzerModeOption,
        destId: Byte = DEST_V1_CHECKSUM,
        origId: Byte = ORIG_V1CONNECTION
    ): ByteArray = buildChecksummedEspFrame(
        packetId = PACKET_REQ_CHANGE_MODE,
        payload = byteArrayOf(analyzerModeToByte(mode)),
        destId = destId,
        origId = origId
    )

    // ── Reusable Inbound Frame Builders (for Steps 10.2 / 10.3 Replay & Unit Tests) ─────────

    fun encodeInfDisplayData(
        isMuted: Boolean = false,
        analyzerMode: V1AnalyzerModeOption? = V1AnalyzerModeOption.ALL_BOGEYS,
        isLaserActive: Boolean = false,
        laserDirection: RadarDirection = RadarDirection.UNKNOWN,
        signalStrengthBarMask: Int = 0,
        destId: Byte = DEST_GENERAL_BROADCAST,
        origId: Byte = ORIG_V1_CHECKSUM
    ): ByteArray {
        val segByte = when (analyzerMode) {
            V1AnalyzerModeOption.ALL_BOGEYS -> SEG_CHAR_ALL_BOGEYS_A
            V1AnalyzerModeOption.LOGIC -> SEG_CHAR_LOGIC_SMALL_L_ESP
            V1AnalyzerModeOption.ADVANCED_LOGIC -> SEG_CHAR_ADVANCED_LOGIC_BIG_L
            null -> 0x00
        }
        var bandArrow = 0
        if (isLaserActive) {
            bandArrow = bandArrow or BIT_BAND_LASER
            bandArrow = bandArrow or encodeArrowBits(laserDirection)
        }
        val aux0 = (if (isMuted) DISPLAY_AUX0_SOFT_MUTE_BIT else 0) or 0x04 // System status bit
        val payload = byteArrayOf(
            segByte.toByte(),
            segByte.toByte(),
            (signalStrengthBarMask and 0xFF).toByte(),
            bandArrow.toByte(),
            bandArrow.toByte(),
            aux0.toByte(),
            0x00,
            0x00
        )
        return buildChecksummedEspFrame(
            packetId = PACKET_INF_DISPLAY_DATA,
            payload = payload,
            destId = destId,
            origId = origId
        )
    }

    fun encodeInfAlertData(
        index: Int,
        count: Int,
        band: RadarBand = RadarBand.UNKNOWN,
        frequencyMhz: Int = 0,
        frontRawStrength: Int = 0,
        rearRawStrength: Int = 0,
        direction: RadarDirection = RadarDirection.UNKNOWN,
        isPriority: Boolean = false,
        isJunked: Boolean = false,
        destId: Byte = DEST_V1CONNECTION,
        origId: Byte = ORIG_V1_CHECKSUM
    ): ByteArray {
        val indexCount = (((index and 0x0F) shl 4) or (count and 0x0F)).toByte()
        val freqClamped = frequencyMhz.coerceIn(0, 0xFFFF)
        val freqMsb = ((freqClamped ushr 8) and 0xFF).toByte()
        val freqLsb = (freqClamped and 0xFF).toByte()
        val frontByte = frontRawStrength.coerceIn(0, 255).toByte()
        val rearByte = rearRawStrength.coerceIn(0, 255).toByte()
        val bandBits = when (band) {
            RadarBand.LASER -> BIT_BAND_LASER
            RadarBand.KA -> BIT_BAND_KA
            RadarBand.K -> BIT_BAND_K
            RadarBand.X -> BIT_BAND_X
            else -> 0
        }
        val bandArrowByte = (bandBits or encodeArrowBits(direction)).toByte()
        var aux0 = 0
        if (isPriority) aux0 = aux0 or ALERT_AUX0_PRIORITY_BIT
        if (isJunked) aux0 = aux0 or ALERT_AUX0_JUNKED_BIT
        val payload = byteArrayOf(
            indexCount,
            freqMsb,
            freqLsb,
            frontByte,
            rearByte,
            bandArrowByte,
            aux0.toByte()
        )
        return buildChecksummedEspFrame(
            packetId = PACKET_INF_ALERT_DATA,
            payload = payload,
            destId = destId,
            origId = origId
        )
    }

    fun encodeEmptyAlertTable(
        destId: Byte = DEST_V1CONNECTION,
        origId: Byte = ORIG_V1_CHECKSUM
    ): ByteArray = encodeInfAlertData(
        index = 0,
        count = 0,
        destId = destId,
        origId = origId
    )

    /**
     * Concatenates multiple ESP frames into a single contiguous byte stream (useful for testing
     * coalesced BLE notifications or multi-packet chunk splitting).
     */
    fun concatFrames(vararg frames: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (frame in frames) {
            out.write(frame)
        }
        return out.toByteArray()
    }

    private fun encodeArrowBits(direction: RadarDirection): Int = when (direction) {
        RadarDirection.FRONT -> BIT_ARROW_FRONT
        RadarDirection.SIDE -> BIT_ARROW_SIDE
        RadarDirection.REAR -> BIT_ARROW_REAR
        RadarDirection.UNKNOWN -> 0
    }
}
