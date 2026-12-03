package com.example.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.state.RadarBand
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

enum class AlertTonePattern(val label: String) {
    KA_DOUBLE_CHIRP("Ka Double Chirp"),
    K_SOFT_PIP("K Soft Pip"),
    X_LOW_CHIRP("X Low Chime"),
    LASER_SIREN_WARBLE("Laser Warble"),
    MRCD_PULSE("MRCD Pulse"),
    INSTANT_ON_URGENT("Instant-On Urgent"),
    POLICE_AHEAD_CHIME("Police Ahead Chime"),
    GEIGER_TICK("Geiger Tick")
}

/**
 * Pure Kotlin PCM synthesizer for band-distinct radar/Instant-On tones and Geiger ramp ticks.
 * Plays short tones on [AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE] via [AudioTrack]
 * and invokes [onComplete] so TTS speech immediately follows without collision.
 */
object AlertToneSynthesizer {

    private const val TAG = "AlertToneSynthesizer"
    const val SAMPLE_RATE_HZ: Int = 22_050

    private val playbackExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RadarHudToneWorker").apply { isDaemon = true }
    }

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var primaryToneInFlight: Boolean = false

    internal var playbackRunnerForTest: ((AlertTonePattern, Int, () -> Unit) -> Unit)? = null

    fun isPrimaryTonePlaying(): Boolean = primaryToneInFlight

    fun patternForRadar(band: RadarBand, isInstantOn: Boolean): AlertTonePattern {
        if (isInstantOn) return AlertTonePattern.INSTANT_ON_URGENT
        return when (band) {
            RadarBand.LASER -> AlertTonePattern.LASER_SIREN_WARBLE
            RadarBand.KA -> AlertTonePattern.KA_DOUBLE_CHIRP
            RadarBand.MRCD, RadarBand.GATSO, RadarBand.POP -> AlertTonePattern.MRCD_PULSE
            RadarBand.K -> AlertTonePattern.K_SOFT_PIP
            RadarBand.X, RadarBand.UNKNOWN -> AlertTonePattern.X_LOW_CHIRP
        }
    }

    /**
     * Generates normalized 16-bit PCM mono samples for unit-tested waveform distinctness.
     */
    fun generateTonePcm(
        pattern: AlertTonePattern,
        signalBars: Int = 4,
        sampleRateHz: Int = SAMPLE_RATE_HZ
    ): ShortArray {
        return when (pattern) {
            AlertTonePattern.KA_DOUBLE_CHIRP -> concatWithSilence(
                sampleRateHz = sampleRateHz,
                silenceMs = 35,
                first = synthSweep(1480.0, 1780.0, durationMs = 75, amplitude = 0.65, sampleRateHz = sampleRateHz),
                second = synthSweep(1760.0, 2120.0, durationMs = 85, amplitude = 0.72, sampleRateHz = sampleRateHz)
            )
            AlertTonePattern.K_SOFT_PIP -> concatWithSilence(
                sampleRateHz = sampleRateHz,
                silenceMs = 45,
                first = synthSine(960.0, durationMs = 55, amplitude = 0.42, sampleRateHz = sampleRateHz),
                second = synthSine(960.0, durationMs = 55, amplitude = 0.42, sampleRateHz = sampleRateHz)
            )
            AlertTonePattern.X_LOW_CHIRP -> {
                synthSine(640.0, durationMs = 95, amplitude = 0.36, sampleRateHz = sampleRateHz)
            }
            AlertTonePattern.LASER_SIREN_WARBLE -> {
                val segA = synthSweep(1200.0, 2200.0, durationMs = 70, amplitude = 0.78, sampleRateHz = sampleRateHz)
                val segB = synthSweep(2200.0, 1200.0, durationMs = 70, amplitude = 0.78, sampleRateHz = sampleRateHz)
                val segC = synthSweep(1200.0, 2200.0, durationMs = 70, amplitude = 0.78, sampleRateHz = sampleRateHz)
                segA + segB + segC
            }
            AlertTonePattern.MRCD_PULSE -> {
                val p1 = synthSine(1640.0, durationMs = 45, amplitude = 0.62, sampleRateHz = sampleRateHz)
                val gap = ShortArray((sampleRateHz * 30) / 1000)
                val p2 = synthSine(1320.0, durationMs = 45, amplitude = 0.62, sampleRateHz = sampleRateHz)
                val p3 = synthSine(1640.0, durationMs = 55, amplitude = 0.65, sampleRateHz = sampleRateHz)
                p1 + gap + p2 + gap + p3
            }
            AlertTonePattern.INSTANT_ON_URGENT -> {
                val pulse = synthSine(2240.0, durationMs = 50, amplitude = 0.80, sampleRateHz = sampleRateHz)
                val gap = ShortArray((sampleRateHz * 26) / 1000)
                pulse + gap + pulse + gap + pulse
            }
            AlertTonePattern.POLICE_AHEAD_CHIME -> concatWithSilence(
                sampleRateHz = sampleRateHz,
                silenceMs = 30,
                first = synthSine(784.0, durationMs = 65, amplitude = 0.48, sampleRateHz = sampleRateHz),
                second = synthSine(1046.5, durationMs = 95, amplitude = 0.52, sampleRateHz = sampleRateHz)
            )
            AlertTonePattern.GEIGER_TICK -> {
                val clampedBars = signalBars.coerceIn(1, 8)
                val freq = 820.0 + (clampedBars * 130.0)
                val amp = 0.25 + (clampedBars * 0.04)
                synthSine(freq, durationMs = 28, amplitude = amp.coerceAtMost(0.65), sampleRateHz = sampleRateHz)
            }
        }
    }

    /**
     * Plays a short tone on a background worker and fires [onComplete] on the main thread
     * immediately after playback finishes (without double-sleeping) so TTS follows cleanly.
     */
    fun playPatternAsync(
        pattern: AlertTonePattern,
        audioAttributes: AudioAttributes,
        signalBars: Int = 4,
        onComplete: (() -> Unit)? = null
    ) {
        if (pattern == AlertTonePattern.GEIGER_TICK && primaryToneInFlight) {
            onComplete?.invoke()
            return
        }

        val testRunner = playbackRunnerForTest
        if (testRunner != null) {
            val isPrimary = pattern != AlertTonePattern.GEIGER_TICK
            if (isPrimary) primaryToneInFlight = true
            try {
                testRunner.invoke(pattern, signalBars) {
                    if (isPrimary) primaryToneInFlight = false
                    onComplete?.invoke()
                }
            } finally {
                if (isPrimary && onComplete == null) {
                    primaryToneInFlight = false
                }
            }
            return
        }

        val samples = generateTonePcm(pattern, signalBars)
        val isPrimary = pattern != AlertTonePattern.GEIGER_TICK

        playbackExecutor.execute {
            if (isPrimary) primaryToneInFlight = true
            val started = try {
                playPcmBlocking(samples, audioAttributes)
            } finally {
                if (isPrimary) primaryToneInFlight = false
            }
            if (onComplete != null) {
                val handler = Handler(Looper.getMainLooper())
                if (started) {
                    // playPcmBlocking() already waited for the full PCM duration; add only a brief 25ms gap
                    handler.postDelayed({ onComplete.invoke() }, 25L)
                } else {
                    handler.post { onComplete.invoke() }
                }
            }
        }
    }

    fun stopActiveTone() {
        primaryToneInFlight = false
        val track = activeTrack
        activeTrack = null
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
                track.release()
            }
        }
    }

    private fun playPcmBlocking(samples: ShortArray, audioAttributes: AudioAttributes): Boolean {
        val prev = activeTrack
        activeTrack = null
        if (prev != null) {
            runCatching {
                if (prev.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    prev.stop()
                }
                prev.release()
            }
        }
        return runCatching {
            val byteSize = samples.size * 2
            val track = AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(byteSize.coerceAtLeast(1024))
                .build()

            val written = track.write(samples, 0, samples.size)
            if (written <= 0) {
                track.release()
                return@runCatching false
            }
            activeTrack = track
            track.play()
            val sleepMs = ((samples.size * 1000L) / SAMPLE_RATE_HZ).coerceAtLeast(25L)
            Thread.sleep(sleepMs + 20L)
            if (activeTrack === track) {
                activeTrack = null
            }
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
                track.release()
            }
            true
        }.onFailure { err ->
            Log.d(TAG, "AudioTrack tone playback skipped: ${err.message}")
        }.getOrDefault(false)
    }

    private fun concatWithSilence(
        sampleRateHz: Int,
        silenceMs: Int,
        first: ShortArray,
        second: ShortArray
    ): ShortArray {
        val gap = ShortArray((sampleRateHz * silenceMs) / 1000)
        return first + gap + second
    }

    private fun synthSine(
        freqHz: Double,
        durationMs: Int,
        amplitude: Double,
        sampleRateHz: Int
    ): ShortArray {
        val count = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        val out = ShortArray(count)
        val fadeSamples = min(count / 6, (sampleRateHz * 6) / 1000).coerceAtLeast(1)
        for (i in 0 until count) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > count - fadeSamples -> (count - i).toDouble() / fadeSamples
                else -> 1.0
            }.coerceIn(0.0, 1.0)
            val s = sin(2.0 * PI * freqHz * i / sampleRateHz) * amplitude * env
            out[i] = (s * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun synthSweep(
        startHz: Double,
        endHz: Double,
        durationMs: Int,
        amplitude: Double,
        sampleRateHz: Int
    ): ShortArray {
        val count = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        val out = ShortArray(count)
        val fadeSamples = min(count / 6, (sampleRateHz * 6) / 1000).coerceAtLeast(1)
        var phase = 0.0
        for (i in 0 until count) {
            val frac = i.toDouble() / count.coerceAtLeast(1)
            val freq = startHz + (endHz - startHz) * frac
            phase += 2.0 * PI * freq / sampleRateHz
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > count - fadeSamples -> (count - i).toDouble() / fadeSamples
                else -> 1.0
            }.coerceIn(0.0, 1.0)
            val s = sin(phase) * amplitude * env
            out[i] = (s * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}
