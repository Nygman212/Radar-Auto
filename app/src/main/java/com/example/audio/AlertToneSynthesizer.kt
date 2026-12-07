package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.state.RadarBand
import com.example.theme.CockpitThemeSpec
import com.example.theme.ThemeAudioCuePreset
import com.example.theme.ThemePackImporter
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.exp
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
    GEIGER_TICK("Geiger Tick"),
    CB_ROGER_BEEP("CB Roger Beep"),
    MUTE_CONFIRM_CHIRP("Mute Confirm Chirp")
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
    private var activeMediaPlayer: MediaPlayer? = null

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
            AlertTonePattern.CB_ROGER_BEEP -> {
                synthCbRogerBeep(sampleRateHz = sampleRateHz)
            }
            AlertTonePattern.MUTE_CONFIRM_CHIRP -> concatWithSilence(
                sampleRateHz = sampleRateHz,
                silenceMs = 18,
                first = synthSine(880.0, durationMs = 36, amplitude = 0.28, sampleRateHz = sampleRateHz),
                second = synthSine(587.33, durationMs = 46, amplitude = 0.24, sampleRateHz = sampleRateHz)
            )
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

        val isNonPrimary = pattern == AlertTonePattern.GEIGER_TICK ||
            pattern == AlertTonePattern.MUTE_CONFIRM_CHIRP
        val testRunner = playbackRunnerForTest
        if (testRunner != null) {
            val isPrimary = !isNonPrimary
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
        val isPrimary = !isNonPrimary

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

    /**
     * Synthesizes 16-bit mono PCM for any built-in [ThemeAudioCuePreset].
     */
    fun generateThemeCuePcm(
        preset: ThemeAudioCuePreset,
        sampleRateHz: Int = SAMPLE_RATE_HZ
    ): ShortArray = when (preset) {
        ThemeAudioCuePreset.NONE -> ShortArray(0)
        ThemeAudioCuePreset.CB_MIC_CLICK -> synthMicClick(durationMs = 45, sampleRateHz = sampleRateHz)
        ThemeAudioCuePreset.CB_ROGER_BEEP -> synthCbRogerBeep(durationMs = 80, sampleRateHz = sampleRateHz)
        ThemeAudioCuePreset.SQUELCH_TAIL -> synthSquelchNoise(durationMs = 150, amplitude = 0.28, sampleRateHz = sampleRateHz)
        ThemeAudioCuePreset.PIT_RADIO_CHIRP -> concatWithSilence(
            sampleRateHz = sampleRateHz,
            silenceMs = 22,
            first = synthSweep(1880.0, 2380.0, durationMs = 55, amplitude = 0.56, sampleRateHz = sampleRateHz),
            second = synthSine(2150.0, durationMs = 58, amplitude = 0.52, sampleRateHz = sampleRateHz)
        )
        ThemeAudioCuePreset.PIT_RADIO_SQUELCH -> concatWithSilence(
            sampleRateHz = sampleRateHz,
            silenceMs = 12,
            first = synthSine(1960.0, durationMs = 48, amplitude = 0.48, sampleRateHz = sampleRateHz),
            second = synthSquelchNoise(durationMs = 105, amplitude = 0.24, sampleRateHz = sampleRateHz)
        )
        ThemeAudioCuePreset.RWR_CHIRP -> {
            val a = synthSine(2420.0, durationMs = 44, amplitude = 0.62, sampleRateHz = sampleRateHz)
            val gap = ShortArray((sampleRateHz * 18) / 1000)
            val b = synthSine(1980.0, durationMs = 44, amplitude = 0.60, sampleRateHz = sampleRateHz)
            val c = synthSine(2420.0, durationMs = 56, amplitude = 0.64, sampleRateHz = sampleRateHz)
            a + gap + b + gap + c
        }
        ThemeAudioCuePreset.SONAR_PING -> synthDecayingSine(
            freqHz = 1320.0,
            durationMs = 260,
            amplitude = 0.62,
            decayRate = 6.5,
            sampleRateHz = sampleRateHz
        )
        ThemeAudioCuePreset.INTERCOM_CLICK -> concatWithSilence(
            sampleRateHz = sampleRateHz,
            silenceMs = 15,
            first = synthMicClick(durationMs = 20, sampleRateHz = sampleRateHz),
            second = synthMicClick(durationMs = 20, sampleRateHz = sampleRateHz)
        )
        ThemeAudioCuePreset.TELEMETRY_DOUBLE_BEEP -> concatWithSilence(
            sampleRateHz = sampleRateHz,
            silenceMs = 30,
            first = synthSine(1560.0, durationMs = 65, amplitude = 0.54, sampleRateHz = sampleRateHz),
            second = synthSine(1980.0, durationMs = 75, amplitude = 0.56, sampleRateHz = sampleRateHz)
        )
        ThemeAudioCuePreset.GEIGER_BURST -> {
            val tick = synthSine(1680.0, durationMs = 22, amplitude = 0.52, sampleRateHz = sampleRateHz)
            val g1 = ShortArray((sampleRateHz * 36) / 1000)
            val g2 = ShortArray((sampleRateHz * 26) / 1000)
            val g3 = ShortArray((sampleRateHz * 22) / 1000)
            tick + g1 + tick + g2 + tick + g3 + tick
        }
        ThemeAudioCuePreset.LASER_ZAP -> synthSweep(
            startHz = 2800.0,
            endHz = 520.0,
            durationMs = 210,
            amplitude = 0.60,
            sampleRateHz = sampleRateHz
        )
        ThemeAudioCuePreset.ARCADE_BLIP -> concatWithSilence(
            sampleRateHz = sampleRateHz,
            silenceMs = 14,
            first = synthSine(660.0, durationMs = 52, amplitude = 0.54, sampleRateHz = sampleRateHz),
            second = synthSine(990.0, durationMs = 64, amplitude = 0.58, sampleRateHz = sampleRateHz)
        )
        ThemeAudioCuePreset.RETRO_CHIME -> {
            val n1 = synthSine(523.25, durationMs = 80, amplitude = 0.46, sampleRateHz = sampleRateHz)
            val n2 = synthSine(659.25, durationMs = 80, amplitude = 0.48, sampleRateHz = sampleRateHz)
            val n3 = synthSine(783.99, durationMs = 100, amplitude = 0.50, sampleRateHz = sampleRateHz)
            val gap = ShortArray((sampleRateHz * 10) / 1000)
            n1 + gap + n2 + gap + n3
        }
        ThemeAudioCuePreset.UK_TWO_TONE -> concatWithSilence(
            sampleRateHz = sampleRateHz,
            silenceMs = 20,
            first = synthSine(675.0, durationMs = 200, amplitude = 0.54, sampleRateHz = sampleRateHz),
            second = synthSine(535.0, durationMs = 200, amplitude = 0.54, sampleRateHz = sampleRateHz)
        )
        ThemeAudioCuePreset.EURO_HILO -> concatWithSilence(
            sampleRateHz = sampleRateHz,
            silenceMs = 20,
            first = synthSine(587.33, durationMs = 210, amplitude = 0.54, sampleRateHz = sampleRateHz),
            second = synthSine(440.0, durationMs = 210, amplitude = 0.54, sampleRateHz = sampleRateHz)
        )
        ThemeAudioCuePreset.SIREN_WAIL -> {
            val rise = synthSweep(620.0, 1480.0, durationMs = 380, amplitude = 0.56, sampleRateHz = sampleRateHz)
            val fall = synthSweep(1480.0, 720.0, durationMs = 380, amplitude = 0.54, sampleRateHz = sampleRateHz)
            rise + fall
        }
        ThemeAudioCuePreset.SIREN_YELP -> {
            val up = synthSweep(680.0, 1520.0, durationMs = 110, amplitude = 0.56, sampleRateHz = sampleRateHz)
            val down = synthSweep(1520.0, 680.0, durationMs = 110, amplitude = 0.56, sampleRateHz = sampleRateHz)
            up + down + up + down + up + down
        }
    }

    fun resolveThemeAudioFile(
        context: Context,
        themeId: String,
        relativePath: String?
    ): File? {
        val cleanPath = relativePath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!CockpitThemeSpec.isValidCustomThemeId(themeId)) return null
        if (!cleanPath.startsWith("assets/") || cleanPath.contains("..")) return null
        val themeDir = ThemePackImporter.themeDirectory(context.applicationContext, themeId)
        val candidate = File(themeDir, cleanPath)
        val rootCanonical = runCatching { themeDir.canonicalPath + File.separator }.getOrNull() ?: return null
        val fileCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!fileCanonical.startsWith(rootCanonical)) return null
        return candidate.takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Plays a theme pre-cue (`<= 500 ms`) or post-cue (`<= 1000 ms`) on a background worker,
     * preferring the validated custom `.wav`/`.ogg` asset if present and falling back cleanly
     * to the theme's built-in [preset]. Always invokes [onComplete] on the main thread.
     */
    fun playThemeCueAsync(
        context: Context,
        themeId: String,
        preset: ThemeAudioCuePreset,
        customAssetRelativePath: String?,
        isPreCue: Boolean,
        audioAttributes: AudioAttributes,
        onComplete: (() -> Unit)? = null
    ) {
        val effectivePreset = if (isPreCue && !preset.supportsPreCue) {
            ThemeAudioCuePreset.NONE
        } else {
            preset
        }
        val audioFile = resolveThemeAudioFile(context, themeId, customAssetRelativePath)
        if (audioFile == null && effectivePreset == ThemeAudioCuePreset.NONE) {
            onComplete?.invoke()
            return
        }

        playbackExecutor.execute {
            primaryToneInFlight = true
            val played = try {
                val playedCustom = if (audioFile != null) {
                    playAudioFileBlocking(
                        file = audioFile,
                        audioAttributes = audioAttributes,
                        maxWaitMs = if (isPreCue) 650L else 1_200L
                    )
                } else {
                    false
                }
                if (playedCustom) {
                    true
                } else if (effectivePreset != ThemeAudioCuePreset.NONE) {
                    val samples = generateThemeCuePcm(effectivePreset)
                    if (samples.isNotEmpty()) playPcmBlocking(samples, audioAttributes) else false
                } else {
                    false
                }
            } finally {
                primaryToneInFlight = false
            }

            if (onComplete != null) {
                val handler = Handler(Looper.getMainLooper())
                if (played) {
                    handler.postDelayed({ onComplete.invoke() }, 20L)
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
        val player = activeMediaPlayer
        activeMediaPlayer = null
        if (player != null) {
            runCatching {
                if (player.isPlaying) {
                    player.stop()
                }
                player.release()
            }
        }
    }

    private fun playAudioFileBlocking(
        file: File,
        audioAttributes: AudioAttributes,
        maxWaitMs: Long
    ): Boolean {
        val prevPlayer = activeMediaPlayer
        activeMediaPlayer = null
        if (prevPlayer != null) {
            runCatching {
                if (prevPlayer.isPlaying) prevPlayer.stop()
                prevPlayer.release()
            }
        }
        return runCatching {
            val doneLatch = CountDownLatch(1)
            val player = MediaPlayer()
            player.setAudioAttributes(audioAttributes)
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { doneLatch.countDown() }
            player.setOnErrorListener { _, _, _ ->
                doneLatch.countDown()
                true
            }
            player.prepare()
            activeMediaPlayer = player
            player.start()
            doneLatch.await(maxWaitMs.coerceIn(150L, 1_500L), TimeUnit.MILLISECONDS)
            if (activeMediaPlayer === player) {
                activeMediaPlayer = null
            }
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
            true
        }.onFailure { err ->
            Log.d(TAG, "Custom theme cue playback skipped (${file.name}): ${err.message}")
        }.getOrDefault(false)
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

    /**
     * Synthesizes a lightweight ~80 ms CB mic-key release click + 2,475 Hz classic roger beep
     * (14 ms mic-key transient followed by 66 ms CB roger tone).
     */
    private fun synthCbRogerBeep(
        durationMs: Int = 80,
        sampleRateHz: Int = SAMPLE_RATE_HZ
    ): ShortArray {
        val totalCount = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        val out = ShortArray(totalCount)
        val clickSamples = ((sampleRateHz * 14) / 1000).coerceIn(1, (totalCount / 4).coerceAtLeast(1))
        val toneCount = (totalCount - clickSamples).coerceAtLeast(1)
        val toneFadeSamples = min(toneCount / 6, (sampleRateHz * 5) / 1000).coerceAtLeast(1)

        // Stage 1: ~14 ms CB mic-key mechanical release click (dual-harmonic fast-decay transient)
        for (i in 0 until clickSamples) {
            val decay = (1.0 - (i.toDouble() / clickSamples)).coerceIn(0.0, 1.0)
            val clickWave = (0.65 * sin(2.0 * PI * 1850.0 * i / sampleRateHz) +
                0.35 * sin(2.0 * PI * 3120.0 * i / sampleRateHz)) * 0.45 * decay
            out[i] = (clickWave * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }

        // Stage 2: ~66 ms 2,475 Hz CB roger beep pip
        for (j in 0 until toneCount) {
            val env = when {
                j < toneFadeSamples -> j.toDouble() / toneFadeSamples
                j > toneCount - toneFadeSamples -> (toneCount - j).toDouble() / toneFadeSamples
                else -> 1.0
            }.coerceIn(0.0, 1.0)
            val s = sin(2.0 * PI * 2475.0 * j / sampleRateHz) * 0.62 * env
            out[clickSamples + j] = (s * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    private fun synthMicClick(
        durationMs: Int,
        sampleRateHz: Int
    ): ShortArray {
        val count = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        val out = ShortArray(count)
        for (i in 0 until count) {
            val decay = exp(-5.0 * i.toDouble() / count)
            val wave = (0.60 * sin(2.0 * PI * 1920.0 * i / sampleRateHz) +
                0.40 * sin(2.0 * PI * 3240.0 * i / sampleRateHz)) * 0.48 * decay
            out[i] = (wave * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    private fun synthDecayingSine(
        freqHz: Double,
        durationMs: Int,
        amplitude: Double,
        decayRate: Double,
        sampleRateHz: Int
    ): ShortArray {
        val count = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        val out = ShortArray(count)
        val attackSamples = min(count / 12, (sampleRateHz * 4) / 1000).coerceAtLeast(1)
        for (i in 0 until count) {
            val frac = i.toDouble() / count.coerceAtLeast(1)
            val attack = if (i < attackSamples) i.toDouble() / attackSamples else 1.0
            val env = attack * exp(-decayRate * frac)
            val s = sin(2.0 * PI * freqHz * i / sampleRateHz) * amplitude * env
            out[i] = (s * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    private fun synthSquelchNoise(
        durationMs: Int,
        amplitude: Double,
        sampleRateHz: Int
    ): ShortArray {
        val count = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        val out = ShortArray(count)
        val fadeSamples = min(count / 5, (sampleRateHz * 14) / 1000).coerceAtLeast(1)
        var lfsr = 0x5A3C_91F3L
        var prev = 0.0
        for (i in 0 until count) {
            // Deterministic white-noise PRNG smoothed with a gentle low-pass filter for warm FM squelch
            lfsr = (lfsr * 1664525L + 1013904223L) and 0xFFFF_FFFFL
            val raw = ((lfsr.toDouble() / 0xFFFF_FFFFL.toDouble()) * 2.0) - 1.0
            prev = prev * 0.62 + raw * 0.38
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > count - fadeSamples -> (count - i).toDouble() / fadeSamples
                else -> 1.0 - 0.35 * (i.toDouble() / count)
            }.coerceIn(0.0, 1.0)
            val s = prev * amplitude * env
            out[i] = (s * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }
}
