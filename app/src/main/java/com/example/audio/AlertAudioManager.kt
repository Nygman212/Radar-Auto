package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.UnidenAlert
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles spoken Text-to-Speech radar and road hazard alerts with transient audio focus ducking
 * (AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE + AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK),
 * utterance tracking, pending-init queueing, and cooldown deduplication.
 */
class AlertAudioManager(context: Context) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "AlertAudioManager"
        private const val RADAR_COOLDOWN_MS = 12_000L
        private const val SABRE_COOLDOWN_MS = 180_000L

        fun formatRadarSpeech(alert: UnidenAlert): String {
            val dirPhrase = when (alert.direction) {
                RadarDirection.FRONT -> " ahead"
                RadarDirection.REAR -> " behind"
                RadarDirection.SIDE -> " to the side"
                RadarDirection.UNKNOWN -> ""
            }
            if (alert.band == RadarBand.LASER) {
                return "Laser alert$dirPhrase"
            }
            val bandSpeech = when (alert.band) {
                RadarBand.KA -> "Ka band"
                RadarBand.K -> "K band"
                RadarBand.X -> "X band"
                RadarBand.MRCD -> "M R C D"
                RadarBand.POP -> "POP radar"
                RadarBand.UNKNOWN -> "Radar alert"
                RadarBand.LASER -> "Laser alert"
            }
            val freqPart = alert.frequencyGhz?.takeIf { it > 0.0 }?.let {
                " ${String.format(Locale.US, "%.1f", it)}"
            } ?: ""
            return "$bandSpeech$freqPart$dirPhrase"
        }

        fun formatSabreSpeech(alert: RoadAlert): String {
            val distStr = String.format(Locale.US, "%.1f", alert.distanceMiles.coerceAtLeast(0.1))
            val unit = if (distStr == "1.0") "mile" else "miles"
            val roadSuffix = alert.roadName.trim().takeIf { it.isNotBlank() }?.let { " on $it" } ?: ""
            return "${alert.label} reported $distStr $unit ahead$roadSuffix"
        }
    }

    private data class PendingSpeech(
        val message: String,
        val queueFlush: Boolean,
        val onComplete: (() -> Unit)? = null
    )

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ttsReady = false
    private val hasAudioFocus = AtomicBoolean(false)

    private val announcedSabreIds = ConcurrentHashMap<String, Long>()
    private val announcedRadarKeys = ConcurrentHashMap<String, Long>()
    private val activeUtteranceIds = ConcurrentHashMap.newKeySet<String>()
    private val utteranceCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val pendingQueue = ArrayDeque<PendingSpeech>()

    val navAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    val focusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(navAudioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { /* System handles transient ducking automatically */ }
            .build()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            tts?.setAudioAttributes(navAudioAttributes)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (utteranceId != null) {
                        activeUtteranceIds.add(utteranceId)
                    }
                }

                override fun onDone(utteranceId: String?) {
                    finishUtterance(utteranceId)
                }

                @Deprecated("Deprecated in API 21")
                override fun onError(utteranceId: String?) {
                    finishUtterance(utteranceId)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    finishUtterance(utteranceId)
                }
            })
            ttsReady = true
            flushPendingQueue()
        } else {
            Log.w(TAG, "TTS init failed: status=$status")
        }
    }

    fun shouldAnnounceRadar(alert: UnidenAlert, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (RadarAppState.isInstantMuteActive(nowMs)) return false
        val key = "${alert.band.name}_${alert.frequencyGhz?.let { String.format(Locale.US, "%.2f", it) } ?: "any"}"
        val last = announcedRadarKeys[key] ?: 0L
        return if (nowMs - last > RADAR_COOLDOWN_MS) {
            announcedRadarKeys[key] = nowMs
            true
        } else {
            false
        }
    }

    fun shouldAnnounceSabre(alert: RoadAlert, nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = announcedSabreIds[alert.id] ?: 0L
        return if (nowMs - last > SABRE_COOLDOWN_MS) {
            announcedSabreIds[alert.id] = nowMs
            true
        } else {
            false
        }
    }

    fun speakRadarAlert(alert: UnidenAlert) {
        if (alert.isMuted || RadarAppState.isInstantMuteActive()) return
        speak(formatRadarSpeech(alert), queueFlush = true)
    }

    fun speakSabreAlert(alert: RoadAlert) {
        speak(formatSabreSpeech(alert), queueFlush = false)
    }

    fun speakTestAlert() {
        speak("Radar HUD audio ducking active. Ka band 34.7 ahead.", queueFlush = true)
    }

    /**
     * Immediately stops active TTS playback and drains queued speech (used by 60s Instant Mute).
     */
    fun silenceRadarSpeech() {
        synchronized(pendingQueue) {
            pendingQueue.forEach { it.onComplete?.invoke() }
            pendingQueue.clear()
        }
        activeUtteranceIds.clear()
        utteranceCallbacks.values.forEach { it.invoke() }
        utteranceCallbacks.clear()
        runCatching { tts?.stop() }
        abandonFocus()
    }

    fun speak(message: String, queueFlush: Boolean = false, onComplete: (() -> Unit)? = null) {
        val clean = message.trim()
        if (clean.isEmpty()) {
            onComplete?.invoke()
            return
        }
        val settings = RadarAppState.settings.value
        if (!settings.ttsEnabled) {
            onComplete?.invoke()
            return
        }

        if (!ttsReady) {
            synchronized(pendingQueue) {
                if (queueFlush) {
                    val dropped = pendingQueue.toList()
                    pendingQueue.clear()
                    dropped.forEach { it.onComplete?.invoke() }
                }
                if (pendingQueue.size < 4) {
                    pendingQueue.addLast(PendingSpeech(clean, queueFlush, onComplete))
                } else {
                    onComplete?.invoke()
                }
            }
            return
        }

        dispatchUtterance(clean, queueFlush, settings.audioDuckingEnabled, onComplete)
    }

    private fun flushPendingQueue() {
        val settings = RadarAppState.settings.value
        val items = synchronized(pendingQueue) {
            val copy = pendingQueue.toList()
            pendingQueue.clear()
            copy
        }
        items.forEach { item ->
            if (settings.ttsEnabled) {
                dispatchUtterance(item.message, item.queueFlush, settings.audioDuckingEnabled, item.onComplete)
            } else {
                item.onComplete?.invoke()
            }
        }
    }

    private fun dispatchUtterance(
        message: String,
        queueFlush: Boolean,
        duckAudio: Boolean,
        onComplete: (() -> Unit)? = null
    ) {
        if (duckAudio) {
            val result = audioManager.requestAudioFocus(focusRequest)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                hasAudioFocus.set(true)
            } else {
                Log.w(TAG, "Audio focus not granted for TTS alert (result=$result)")
            }
        }
        val utteranceId = "radar_hud_${System.nanoTime()}"
        if (queueFlush) {
            activeUtteranceIds.clear()
            utteranceCallbacks.values.forEach { it.invoke() }
            utteranceCallbacks.clear()
        }
        activeUtteranceIds.add(utteranceId)
        if (onComplete != null) {
            utteranceCallbacks[utteranceId] = onComplete
        }
        val mode = if (queueFlush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val speakResult = tts?.speak(message, mode, Bundle.EMPTY, utteranceId)
        if (speakResult != TextToSpeech.SUCCESS) {
            finishUtterance(utteranceId)
        }
    }

    private fun finishUtterance(utteranceId: String?) {
        if (utteranceId != null) {
            activeUtteranceIds.remove(utteranceId)
            utteranceCallbacks.remove(utteranceId)?.invoke()
        }
        if (activeUtteranceIds.isEmpty()) {
            abandonFocus()
        }
    }

    private fun abandonFocus() {
        if (hasAudioFocus.compareAndSet(true, false)) {
            runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        }
    }

    fun shutdown() {
        synchronized(pendingQueue) {
            pendingQueue.forEach { it.onComplete?.invoke() }
            pendingQueue.clear()
        }
        activeUtteranceIds.clear()
        utteranceCallbacks.values.forEach { it.invoke() }
        utteranceCallbacks.clear()
        abandonFocus()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ttsReady = false
    }
}
