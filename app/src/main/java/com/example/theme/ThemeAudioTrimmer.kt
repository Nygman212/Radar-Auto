package com.example.theme

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Validates and normalizes theme pack pre-cue and post-cue audio files (`.wav` / `.ogg`):
 * - `preCueFile`: <= 500 ms and <= 128 KB
 * - `postCueFile`: <= 1000 ms and <= 256 KB
 *
 * Clips exceeding the duration limit are truncated cleanly with a 35 ms linear fade-out
 * at the cut boundary and emit a non-blocking import warning. Clips that exceed the byte cap
 * or fail decoding fall back cleanly to the theme's preset with a non-blocking warning.
 */
object ThemeAudioTrimmer {

    const val PRE_CUE_MAX_DURATION_MS = 500
    const val PRE_CUE_MAX_BYTES = 128 * 1024
    const val POST_CUE_MAX_DURATION_MS = 1000
    const val POST_CUE_MAX_BYTES = 256 * 1024
    const val FADE_OUT_MS = 35

    enum class CueSlot(
        val label: String,
        val maxDurationMs: Int,
        val maxBytes: Int
    ) {
        PRE_CUE(
            label = "preCueFile",
            maxDurationMs = PRE_CUE_MAX_DURATION_MS,
            maxBytes = PRE_CUE_MAX_BYTES
        ),
        POST_CUE(
            label = "postCueFile",
            maxDurationMs = POST_CUE_MAX_DURATION_MS,
            maxBytes = POST_CUE_MAX_BYTES
        )
    }

    sealed interface AudioProcessResult {
        data class Accepted(
            val relativeAssetPath: String,
            val wasTrimmed: Boolean,
            val warning: String? = null
        ) : AudioProcessResult

        data class FallbackToPreset(
            val warning: String
        ) : AudioProcessResult
    }

    private data class DecodedPcm(
        val sampleRateHz: Int,
        val channelCount: Int,
        val samples: ShortArray,
        val reportedDurationMs: Long?
    ) {
        val frameCount: Int get() = if (channelCount > 0) samples.size / channelCount else 0
        val decodedDurationMs: Long
            get() = if (sampleRateHz > 0) (frameCount * 1000L) / sampleRateHz else 0L
    }

    fun isSupportedAudioExtension(relativePath: String): Boolean {
        val lower = relativePath.lowercase(Locale.US)
        return lower.endsWith(".wav") || lower.endsWith(".ogg")
    }

    /**
     * Processes [rawBytes] for [slot], writing the validated or trimmed audio file under [themeRootDir].
     */
    fun processCueAudio(
        slot: CueSlot,
        relativePath: String,
        rawBytes: ByteArray,
        themeRootDir: File,
        scratchDir: File
    ): AudioProcessResult {
        val lowerPath = relativePath.lowercase(Locale.US)
        if (!isSupportedAudioExtension(lowerPath)) {
            return AudioProcessResult.FallbackToPreset(
                "${slot.label} '$relativePath' must be a .wav or .ogg file; falling back to preset."
            )
        }

        if (rawBytes.isEmpty()) {
            return AudioProcessResult.FallbackToPreset(
                "${slot.label} '$relativePath' is empty; falling back to preset."
            )
        }

        if (rawBytes.size > slot.maxBytes) {
            val maxKb = slot.maxBytes / 1024
            return AudioProcessResult.FallbackToPreset(
                "${slot.label} '$relativePath' exceeds ${maxKb} KB limit; falling back to preset."
            )
        }

        return if (lowerPath.endsWith(".wav")) {
            processWavAudio(slot, relativePath, rawBytes, themeRootDir, scratchDir)
        } else {
            processOggAudio(slot, relativePath, rawBytes, themeRootDir, scratchDir)
        }
    }

    private fun processWavAudio(
        slot: CueSlot,
        relativePath: String,
        rawBytes: ByteArray,
        themeRootDir: File,
        scratchDir: File
    ): AudioProcessResult {
        val parsed = parsePcmWav(rawBytes)
            ?: decodeWithMediaCodec(rawBytes, ".wav", scratchDir, slot.maxDurationMs)
            ?: return AudioProcessResult.FallbackToPreset(
                "${slot.label} '$relativePath' could not be decoded; falling back to preset."
            )

        val actualDurationMs = maxOf(parsed.decodedDurationMs, parsed.reportedDurationMs ?: 0L)
        if (actualDurationMs <= 0L || parsed.frameCount <= 0) {
            return AudioProcessResult.FallbackToPreset(
                "${slot.label} '$relativePath' contains no playable audio; falling back to preset."
            )
        }

        val outFile = File(themeRootDir, relativePath)
        if (actualDurationMs <= slot.maxDurationMs.toLong()) {
            writeBytes(outFile, rawBytes)
            return AudioProcessResult.Accepted(
                relativeAssetPath = relativePath,
                wasTrimmed = false,
                warning = null
            )
        }

        val trimmedSamples = trimWithLinearFadeOut(
            samples = parsed.samples,
            sampleRateHz = parsed.sampleRateHz,
            channelCount = parsed.channelCount,
            maxDurationMs = slot.maxDurationMs,
            fadeOutMs = FADE_OUT_MS
        )
        val wavBytes = encodePcm16Wav(
            samples = trimmedSamples,
            sampleRateHz = parsed.sampleRateHz,
            channelCount = parsed.channelCount
        )
        if (wavBytes.size > slot.maxBytes) {
            // Downmix to mono if stereo trimmed WAV exceeds the byte cap
            val mono = downmixToMono(trimmedSamples, parsed.channelCount)
            val monoWav = encodePcm16Wav(mono, parsed.sampleRateHz, 1)
            if (monoWav.size > slot.maxBytes) {
                return AudioProcessResult.FallbackToPreset(
                    "${slot.label} '$relativePath' exceeded ${slot.maxBytes / 1024} KB after trimming; falling back to preset."
                )
            }
            writeBytes(outFile, monoWav)
        } else {
            writeBytes(outFile, wavBytes)
        }

        return AudioProcessResult.Accepted(
            relativeAssetPath = relativePath,
            wasTrimmed = true,
            warning = "${slot.label} exceeded ${slot.maxDurationMs} ms (${actualDurationMs} ms) and was trimmed with a ${FADE_OUT_MS} ms fade-out."
        )
    }

    private fun processOggAudio(
        slot: CueSlot,
        relativePath: String,
        rawBytes: ByteArray,
        themeRootDir: File,
        scratchDir: File
    ): AudioProcessResult {
        if (!hasOggSignature(rawBytes)) {
            return AudioProcessResult.FallbackToPreset(
                "${slot.label} '$relativePath' is not a valid OGG audio file; falling back to preset."
            )
        }

        val probedDurationMs = probeDurationWithMediaExtractor(rawBytes, ".ogg", scratchDir)
        if (probedDurationMs != null && probedDurationMs in 1L..slot.maxDurationMs.toLong()) {
            val outFile = File(themeRootDir, relativePath)
            writeBytes(outFile, rawBytes)
            return AudioProcessResult.Accepted(
                relativeAssetPath = relativePath,
                wasTrimmed = false,
                warning = null
            )
        }

        val decoded = decodeWithMediaCodec(rawBytes, ".ogg", scratchDir, slot.maxDurationMs)
            ?: return AudioProcessResult.FallbackToPreset(
                "${slot.label} '$relativePath' could not be decoded; falling back to preset."
            )

        val actualDurationMs = maxOf(
            decoded.decodedDurationMs,
            decoded.reportedDurationMs ?: 0L,
            probedDurationMs ?: 0L
        )
        if (actualDurationMs <= 0L || decoded.frameCount <= 0) {
            return AudioProcessResult.FallbackToPreset(
                "${slot.label} '$relativePath' contains no playable audio; falling back to preset."
            )
        }

        if (actualDurationMs <= slot.maxDurationMs.toLong()) {
            val outFile = File(themeRootDir, relativePath)
            writeBytes(outFile, rawBytes)
            return AudioProcessResult.Accepted(
                relativeAssetPath = relativePath,
                wasTrimmed = false,
                warning = null
            )
        }

        val trimmedSamples = trimWithLinearFadeOut(
            samples = decoded.samples,
            sampleRateHz = decoded.sampleRateHz,
            channelCount = decoded.channelCount,
            maxDurationMs = slot.maxDurationMs,
            fadeOutMs = FADE_OUT_MS
        )
        val trimmedRelativePath = replaceExtensionWithTrimmedWav(relativePath)
        val outFile = File(themeRootDir, trimmedRelativePath)
        var wavBytes = encodePcm16Wav(trimmedSamples, decoded.sampleRateHz, decoded.channelCount)
        if (wavBytes.size > slot.maxBytes && decoded.channelCount > 1) {
            val mono = downmixToMono(trimmedSamples, decoded.channelCount)
            wavBytes = encodePcm16Wav(mono, decoded.sampleRateHz, 1)
        }
        if (wavBytes.size > slot.maxBytes) {
            val mono = if (decoded.channelCount > 1) {
                downmixToMono(trimmedSamples, decoded.channelCount)
            } else {
                trimmedSamples
            }
            val resampled = downsampleTo22050(mono, decoded.sampleRateHz)
            wavBytes = encodePcm16Wav(resampled, 22_050, 1)
            if (wavBytes.size > slot.maxBytes) {
                return AudioProcessResult.FallbackToPreset(
                    "${slot.label} '$relativePath' exceeded ${slot.maxBytes / 1024} KB after trimming; falling back to preset."
                )
            }
        }

        writeBytes(outFile, wavBytes)
        return AudioProcessResult.Accepted(
            relativeAssetPath = trimmedRelativePath,
            wasTrimmed = true,
            warning = "${slot.label} exceeded ${slot.maxDurationMs} ms (${actualDurationMs} ms) and was trimmed with a ${FADE_OUT_MS} ms fade-out."
        )
    }

    internal fun trimWithLinearFadeOut(
        samples: ShortArray,
        sampleRateHz: Int,
        channelCount: Int,
        maxDurationMs: Int,
        fadeOutMs: Int = FADE_OUT_MS
    ): ShortArray {
        val safeChannels = channelCount.coerceAtLeast(1)
        val totalFrames = samples.size / safeChannels
        val maxFrames = ((sampleRateHz.toLong() * maxDurationMs.toLong()) / 1000L)
            .toInt()
            .coerceIn(1, totalFrames.coerceAtLeast(1))
        val out = ShortArray(maxFrames * safeChannels)
        System.arraycopy(samples, 0, out, 0, out.size)

        val fadeFrames = min(
            maxFrames,
            ((sampleRateHz.toLong() * fadeOutMs.toLong()) / 1000L).toInt().coerceAtLeast(1)
        )
        val fadeStartFrame = maxFrames - fadeFrames
        for (f in 0 until fadeFrames) {
            val gain = ((fadeFrames - 1 - f).toFloat() / fadeFrames.toFloat()).coerceIn(0f, 1f)
            val frameIndex = fadeStartFrame + f
            for (ch in 0 until safeChannels) {
                val sampleIdx = frameIndex * safeChannels + ch
                out[sampleIdx] = (out[sampleIdx] * gain).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
        return out
    }

    private fun parsePcmWav(bytes: ByteArray): DecodedPcm? {
        if (bytes.size < 44) return null
        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) return null
        if (bytes[8] != 'W'.code.toByte() || bytes[9] != 'A'.code.toByte() ||
            bytes[10] != 'V'.code.toByte() || bytes[11] != 'E'.code.toByte()
        ) return null

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var bitsPerSample = -1
        var dataStart = -1
        var dataLength = -1

        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(offset + 4)
            offset += 8
            if (chunkSize < 0 || offset + chunkSize > bytes.size) {
                if (chunkId == "data" && offset < bytes.size) {
                    dataStart = offset
                    dataLength = bytes.size - offset
                }
                break
            }
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16) return null
                    audioFormat = bb.getShort(offset).toInt() and 0xFFFF
                    channels = bb.getShort(offset + 2).toInt() and 0xFFFF
                    sampleRate = bb.getInt(offset + 4)
                    bitsPerSample = bb.getShort(offset + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataStart = offset
                    dataLength = chunkSize
                }
            }
            offset += chunkSize + (chunkSize and 1)
        }

        if (audioFormat != 1) return null // PCM only
        if (channels !in 1..2 || sampleRate !in 8_000..192_000) return null
        if (bitsPerSample != 8 && bitsPerSample != 16) return null
        if (dataStart < 0 || dataLength <= 0) return null

        val samples = if (bitsPerSample == 16) {
            val count = dataLength / 2
            val out = ShortArray(count)
            for (i in 0 until count) {
                out[i] = bb.getShort(dataStart + i * 2)
            }
            out
        } else {
            val out = ShortArray(dataLength)
            for (i in 0 until dataLength) {
                val unsigned = bytes[dataStart + i].toInt() and 0xFF
                out[i] = ((unsigned - 128) shl 8).toShort()
            }
            out
        }
        return DecodedPcm(
            sampleRateHz = sampleRate,
            channelCount = channels,
            samples = samples,
            reportedDurationMs = null
        )
    }

    private fun probeDurationWithMediaExtractor(
        rawBytes: ByteArray,
        extension: String,
        scratchDir: File
    ): Long? {
        scratchDir.mkdirs()
        val tempFile = File.createTempFile("theme_audio_probe_", extension, scratchDir)
        val extractor = MediaExtractor()
        return try {
            FileOutputStream(tempFile).use { it.write(rawBytes) }
            extractor.setDataSource(tempFile.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/")) continue
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    val us = format.getLong(MediaFormat.KEY_DURATION)
                    if (us > 0L) return (us + 500L) / 1000L
                }
                return null
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { extractor.release() }
            tempFile.delete()
        }
    }

    private fun decodeWithMediaCodec(
        rawBytes: ByteArray,
        extension: String,
        scratchDir: File,
        maxDurationMs: Int
    ): DecodedPcm? {
        scratchDir.mkdirs()
        val tempFile = File.createTempFile("theme_audio_decode_", extension, scratchDir)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            FileOutputStream(tempFile).use { it.write(rawBytes) }
            extractor.setDataSource(tempFile.absolutePath)

            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) return null

            extractor.selectTrack(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val reportedDurationMs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                val us = trackFormat.getLong(MediaFormat.KEY_DURATION)
                if (us > 0L) (us + 500L) / 1000L else null
            } else {
                null
            }

            // Collect just enough PCM to confirm over-duration and cleanly slice up to maxDurationMs
            val targetCollectDurationMs = maxDurationMs + 150
            var maxBytesToCollect = ((sampleRate.toLong() * channelCount * 2L * targetCollectDurationMs) / 1000L)
                .toInt()
                .coerceAtLeast(32_768)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val pcmBytes = ByteArrayOutputStream()
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var iterations = 0

            while (!outputDone && iterations < 5000) {
                iterations++
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val readSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (readSize < 0) {
                            codec.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inIdx,
                                0,
                                readSize,
                                extractor.sampleTime,
                                0
                            )
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        maxBytesToCollect = ((sampleRate.toLong() * channelCount * 2L * targetCollectDurationMs) / 1000L)
                            .toInt()
                            .coerceAtLeast(32_768)
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            outBuf.get(chunk)
                            pcmBytes.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
                            pcmBytes.size() >= maxBytesToCollect
                        ) {
                            outputDone = true
                        }
                    }
                }
            }

            val rawPcm = pcmBytes.toByteArray()
            if (rawPcm.size < 2) return null
            val sampleCount = rawPcm.size / 2
            val shortSamples = ShortArray(sampleCount)
            ByteBuffer.wrap(rawPcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shortSamples)

            DecodedPcm(
                sampleRateHz = sampleRate.coerceAtLeast(8_000),
                channelCount = channelCount.coerceIn(1, 2),
                samples = shortSamples,
                reportedDurationMs = reportedDurationMs
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            tempFile.delete()
        }
    }

    internal fun encodePcm16Wav(
        samples: ShortArray,
        sampleRateHz: Int,
        channelCount: Int
    ): ByteArray {
        val dataBytes = samples.size * 2
        val byteRate = sampleRateHz * channelCount * 2
        val blockAlign = channelCount * 2
        val totalSize = 44 + dataBytes
        val out = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(36 + dataBytes)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16) // PCM fmt chunk size
        out.putShort(1) // AudioFormat = PCM
        out.putShort(channelCount.toShort())
        out.putInt(sampleRateHz)
        out.putInt(byteRate)
        out.putShort(blockAlign.toShort())
        out.putShort(16) // BitsPerSample
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(dataBytes)
        for (sample in samples) {
            out.putShort(sample)
        }
        return out.array()
    }

    private fun downmixToMono(samples: ShortArray, channelCount: Int): ShortArray {
        if (channelCount <= 1) return samples
        val frames = samples.size / channelCount
        val out = ShortArray(frames)
        for (f in 0 until frames) {
            var sum = 0
            for (ch in 0 until channelCount) {
                sum += samples[f * channelCount + ch].toInt()
            }
            out[f] = (sum / channelCount)
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    private fun downsampleTo22050(monoSamples: ShortArray, sourceRateHz: Int): ShortArray {
        if (sourceRateHz <= 22_050 || monoSamples.isEmpty()) return monoSamples
        val ratio = sourceRateHz.toDouble() / 22_050.0
        val outCount = (monoSamples.size / ratio).toInt().coerceAtLeast(1)
        val out = ShortArray(outCount)
        for (i in 0 until outCount) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, monoSamples.lastIndex)
            val idx1 = (idx0 + 1).coerceIn(0, monoSamples.lastIndex)
            val frac = srcPos - idx0
            val interp = monoSamples[idx0] * (1.0 - frac) + monoSamples[idx1] * frac
            out[i] = interp.roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    private fun hasOggSignature(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 'O'.code.toByte() &&
            bytes[1] == 'g'.code.toByte() &&
            bytes[2] == 'g'.code.toByte() &&
            bytes[3] == 'S'.code.toByte()
    }

    private fun replaceExtensionWithTrimmedWav(relativePath: String): String {
        val dot = relativePath.lastIndexOf('.')
        val stem = if (dot > 0) relativePath.substring(0, dot) else relativePath
        return "${stem}_trimmed.wav"
    }

    private fun writeBytes(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { it.write(bytes) }
    }
}
