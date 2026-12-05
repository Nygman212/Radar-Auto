package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.service.VoiceAlertPolicy
import com.example.state.LowLevelAlertPolicy
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.ThreatDistanceFormatter
import com.example.state.UnidenAlert
import com.example.uniden.RadarSignalIntelligence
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
        internal const val RADAR_CLEAR_REARM_MS = 6_000L
        private const val SABRE_COOLDOWN_MS = 180_000L
        internal const val KA_LETTER_PAUSE_MS = 120L

        private val KA_TOKEN_REGEX = Regex("""\bK[\s\-]?A\b""", RegexOption.IGNORE_CASE)

        sealed interface TtsSpeechChunk {
            data class Speak(val text: String) : TtsSpeechChunk
            data class Pause(val durationMs: Long) : TtsSpeechChunk
        }

        /**
         * Splits any outgoing speech string containing "Ka", "KA", "K-A", or "K A" so that
         * Android TTS speaks "K", inserts an explicit 120 ms silence break via playSilentUtterance,
         * and then speaks "A", preventing voices from pronouncing "KA" as "car".
         */
        fun buildSpeechChunksForKaPronunciation(message: String): List<TtsSpeechChunk> {
            val trimmed = message.trim()
            if (trimmed.isEmpty()) return emptyList()
            val matches = KA_TOKEN_REGEX.findAll(trimmed).toList()
            if (matches.isEmpty()) return listOf(TtsSpeechChunk.Speak(trimmed))

            val chunks = ArrayList<TtsSpeechChunk>(matches.size * 3 + 1)
            var cursor = 0
            for (match in matches) {
                val before = trimmed.substring(cursor, match.range.first).trimEnd()
                val kSegment = if (before.isNotEmpty()) "$before K" else "K"
                chunks.add(TtsSpeechChunk.Speak(kSegment))
                chunks.add(TtsSpeechChunk.Pause(KA_LETTER_PAUSE_MS))
                cursor = match.range.last + 1
                // Prepend "A" to the start of the remaining phrase
                val nextStart = matches.firstOrNull { it.range.first >= cursor }?.range?.first ?: trimmed.length
                val tail = trimmed.substring(cursor, nextStart).trim()
                val aSegment = when {
                    tail.isEmpty() -> "A"
                    tail[0] in ",.;:!?" -> "A$tail"
                    else -> "A $tail"
                }
                chunks.add(TtsSpeechChunk.Speak(aSegment))
                cursor = nextStart
            }
            return chunks
        }

        fun formatRadarSpeech(alert: UnidenAlert, concise: Boolean = false): String {
            val dirPhrase = when (alert.direction) {
                RadarDirection.FRONT -> "ahead"
                RadarDirection.REAR -> "behind"
                RadarDirection.SIDE -> "to the side"
                RadarDirection.UNKNOWN -> ""
            }
            if (alert.band == RadarBand.LASER) {
                return if (dirPhrase.isNotEmpty()) {
                    if (concise) "Laser, $dirPhrase" else "Laser alert, $dirPhrase"
                } else {
                    if (concise) "Laser" else "Laser alert"
                }
            }
            val bandSpeech = when (alert.band) {
                RadarBand.KA -> if (concise) "K A" else "K A band"
                RadarBand.K -> if (concise) "K" else "K band"
                RadarBand.X -> if (concise) "X" else "X band"
                RadarBand.MRCD -> "M R C D"
                RadarBand.GATSO -> "Gatso"
                RadarBand.POP -> if (concise) "Instant on" else "POP radar"
                RadarBand.UNKNOWN -> if (concise) "Radar" else "Radar alert"
                RadarBand.LASER -> "Laser"
            }
            val freqPart = alert.frequencyGhz?.takeIf { it > 0.0 }?.let {
                String.format(Locale.US, "%.1f", it)
            }
            if (concise) {
                return buildList {
                    add(bandSpeech)
                    if (!freqPart.isNullOrBlank()) add(freqPart)
                    if (dirPhrase.isNotEmpty()) add(dirPhrase)
                }.joinToString(", ")
            }
            val gunFamily = RadarSignalIntelligence.spokenGunFamilyName(alert.band, alert.frequencyGhz)
            return buildList {
                add(bandSpeech)
                if (!gunFamily.isNullOrBlank()) add(gunFamily)
                if (!freqPart.isNullOrBlank()) add(freqPart)
                if (dirPhrase.isNotEmpty()) add(dirPhrase)
            }.joinToString(", ")
        }

        fun formatSabreSpeech(alert: RoadAlert, concise: Boolean = false): String {
            val spokenDistance = ThreatDistanceFormatter.formatSpokenDistanceMeters(
                alert.distanceMiles.coerceAtLeast(0.0) * ThreatDistanceFormatter.METERS_PER_MILE
            )
            val roadSuffix = alert.roadName.trim().takeIf { it.isNotBlank() }?.let { " on $it" } ?: ""
            if (concise) {
                return "${alert.label}, $spokenDistance$roadSuffix"
            }
            return "${alert.label} reported $spokenDistance ahead$roadSuffix"
        }

        fun geigerIntervalMs(signalBars: Int): Long {
            val bars = signalBars.coerceIn(1, 8)
            return (1_150L - (bars - 1) * 125L).coerceIn(240L, 1_150L)
        }

        /**
         * Returns true when "Mute all alerts when under the speed limit" is enabled and GPS speed
         * is at or below a known positive speed limit. When true, ALL audio output (radar, SABRE,
         * cameras, synthesized tones, Geiger ticks, and turn-by-turn voice) is suppressed while
         * visual HUD alerts remain active.
         */
        fun shouldMuteAllAudioForSpeedLimit(
            settings: RadarHudSettings,
            currentSpeedMph: Double,
            speedLimitMph: Int?
        ): Boolean {
            if (!settings.muteAllAlertsUnderSpeedLimit) return false
            if (VoiceAlertPolicy.isOverSpeedLimitThreshold(currentSpeedMph, speedLimitMph, settings)) {
                return false
            }
            val limit = speedLimitMph ?: return false
            if (limit <= 0) return false
            return currentSpeedMph <= limit.toDouble()
        }

        /**
         * Navigation Audio Ducking is strictly bound to spoken radar/SABRE threat TTS alerts
         * (and explicit threat-audio preview/test calls) so silent visual navigation route
         * transitions and non-threat prompts never duck background media audio.
         */
        fun shouldRequestAudioDucking(
            settings: RadarHudSettings,
            isThreatAlertSpeech: Boolean
        ): Boolean = settings.audioDuckingEnabled && isThreatAlertSpeech
    }

    private data class PendingSpeech(
        val message: String,
        val queueFlush: Boolean,
        val isAlertSpeech: Boolean = false,
        val bypassMute: Boolean = false,
        val allowDucking: Boolean = isAlertSpeech,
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
    @Volatile private var lastGeigerTickAtMs: Long = 0L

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

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    finishUtterance(utteranceId)
                }
            })
            ttsReady = true
            flushPendingQueue()
        } else {
            Log.w(TAG, "TTS init failed: status=$status")
            synchronized(pendingQueue) {
                val dropped = pendingQueue.toList()
                pendingQueue.clear()
                dropped.forEach { it.onComplete?.invoke() }
            }
            if (activeUtteranceIds.isEmpty()) {
                abandonFocus()
            }
        }
    }

    private fun pruneExpiredEntries(map: ConcurrentHashMap<String, Long>, nowMs: Long, ttlMs: Long) {
        if (map.size <= 64) return
        val cutoff = nowMs - ttlMs
        map.entries.removeIf { it.value < cutoff }
    }

    private fun isSpeedLimitAudioMuted(): Boolean = shouldMuteAllAudioForSpeedLimit(
        settings = RadarAppState.settings.value,
        currentSpeedMph = RadarAppState.currentSpeedMph.value,
        speedLimitMph = RadarAppState.speedLimitMph.value
    )

    private fun isStandaloneLockoutZoneMuted(): Boolean =
        RadarAppState.activeStandaloneLockoutCue.value != null

    private fun isGlobalAudioMuted(nowMs: Long = System.currentTimeMillis()): Boolean {
        RadarAppState.enforceMuteExpirations(nowMs)
        return RadarAppState.isManualMuteActive(nowMs) || isSpeedLimitAudioMuted()
    }

    /**
     * Announces each distinct radar encounter ONCE when first acquired.
     * While the signal continues arriving (packets <= 6s apart), the last-seen timestamp
     * is refreshed and voice stays silent so the HUD provides visual updates only.
     * Re-arms automatically once the signal has disappeared for >= RADAR_CLEAR_REARM_MS.
     */
    fun shouldAnnounceRadar(alert: UnidenAlert, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (alert.isJunked ||
            isGlobalAudioMuted(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs) ||
            isStandaloneLockoutZoneMuted() ||
            RadarAppState.isAlertMuted(alert.id, nowMs)
        ) return false
        pruneExpiredEntries(announcedRadarKeys, nowMs, RADAR_CLEAR_REARM_MS * 4L)
        val freqMhz = alert.frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        val key = RadarSignalIntelligence.frequencyKeyMhz(alert.band, freqMhz)
        val lastSeen = announcedRadarKeys[key]
        announcedRadarKeys[key] = nowMs
        return lastSeen == null || (nowMs - lastSeen) >= RADAR_CLEAR_REARM_MS
    }

    /**
     * Refreshes the announcement cooldown timestamp for an active radar frequency without firing
     * duplicate TTS speech (used when an IO Ghost Tail re-triggers back to live ACTIVE status).
     */
    fun refreshRadarAnnouncementWindow(alert: UnidenAlert, nowMs: Long = System.currentTimeMillis()) {
        if (alert.isJunked) return
        val freqMhz = alert.frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        val key = RadarSignalIntelligence.frequencyKeyMhz(alert.band, freqMhz)
        announcedRadarKeys[key] = nowMs
    }

    fun shouldAnnounceSabre(alert: RoadAlert, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (LowLevelAlertPolicy.isTrafficJamAlert(alert)) return false
        if (isGlobalAudioMuted(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs) ||
            isStandaloneLockoutZoneMuted() ||
            RadarAppState.isAlertMuted(alert.id, nowMs)
        ) return false
        return recordSabreCooldown(alert.id, nowMs)
    }

    /**
     * Checks per-alert cooldown for posting a silent visual HUD banner when audio is muted
     * (e.g., under-speed-limit mute), without playing any sound.
     */
    fun shouldPostSilentSabreBanner(alert: RoadAlert, nowMs: Long = System.currentTimeMillis()): Boolean {
        return recordSabreCooldown(alert.id, nowMs)
    }

    private fun recordSabreCooldown(alertId: String, nowMs: Long): Boolean {
        pruneExpiredEntries(announcedSabreIds, nowMs, SABRE_COOLDOWN_MS * 2L)
        val last = announcedSabreIds[alertId]
        return if (last == null || nowMs - last > SABRE_COOLDOWN_MS) {
            announcedSabreIds[alertId] = nowMs
            true
        } else {
            false
        }
    }

    fun speakRadarAlert(alert: UnidenAlert, isInstantOn: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        if (alert.isJunked ||
            alert.isMuted ||
            isGlobalAudioMuted(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs) ||
            isStandaloneLockoutZoneMuted() ||
            RadarAppState.isAlertMuted(alert.id, nowMs)
        ) return
        val settings = RadarAppState.settings.value
        val useTone = settings.alertTonesEnabled
        val conciseSpeech = formatRadarSpeech(alert, concise = useTone)
        if (!useTone) {
            speak(conciseSpeech, queueFlush = true, isAlertSpeech = true)
            return
        }
        val pattern = AlertToneSynthesizer.patternForRadar(alert.band, isInstantOn)
        requestTransientDucking(settings.audioDuckingEnabled)
        AlertToneSynthesizer.playPatternAsync(
            pattern = pattern,
            audioAttributes = navAudioAttributes,
            signalBars = alert.signalBars
        ) {
            val latestSettings = RadarAppState.settings.value
            if (latestSettings.ttsEnabled &&
                !isGlobalAudioMuted() &&
                !RadarAppState.isInstantMuteActive() &&
                !isStandaloneLockoutZoneMuted()
            ) {
                speak(conciseSpeech, queueFlush = true, isAlertSpeech = true)
            } else if (activeUtteranceIds.isEmpty()) {
                abandonFocus()
            }
        }
    }

    /**
     * Emits a throttled bar-scaled Geiger ramp tick while an unmuted radar alert continues.
     * Never interrupts active TTS speech or an in-flight primary alert tone.
     */
    fun maybePlayGeigerTick(alert: UnidenAlert, nowMs: Long = System.currentTimeMillis()) {
        if (alert.isJunked ||
            alert.isMuted ||
            isGlobalAudioMuted(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs) ||
            isStandaloneLockoutZoneMuted() ||
            RadarAppState.isAlertMuted(alert.id, nowMs)
        ) return
        val settings = RadarAppState.settings.value
        if (!settings.alertTonesEnabled || !settings.geigerTicksEnabled) return
        if (activeUtteranceIds.isNotEmpty() || AlertToneSynthesizer.isPrimaryTonePlaying()) return
        val minGapMs = geigerIntervalMs(alert.signalBars)
        if ((nowMs - lastGeigerTickAtMs) < minGapMs) return
        lastGeigerTickAtMs = nowMs
        AlertToneSynthesizer.playPatternAsync(
            pattern = AlertTonePattern.GEIGER_TICK,
            audioAttributes = navAudioAttributes,
            signalBars = alert.signalBars
        )
    }

    fun speakSabreAlert(alert: RoadAlert) {
        if (LowLevelAlertPolicy.isTrafficJamAlert(alert)) return
        val nowMs = System.currentTimeMillis()
        if (isGlobalAudioMuted(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs) ||
            isStandaloneLockoutZoneMuted() ||
            RadarAppState.isAlertMuted(alert.id, nowMs)
        ) return
        val settings = RadarAppState.settings.value
        val useTone = settings.alertTonesEnabled
        val msg = formatSabreSpeech(alert, concise = useTone)
        val isPoliceOrTrap = alert.type == SabreAlertType.POLICE ||
            alert.type == SabreAlertType.SPEED_TRAP ||
            alert.type == SabreAlertType.CAMERA
        if (!useTone || !isPoliceOrTrap) {
            speak(msg, queueFlush = false, isAlertSpeech = true)
            return
        }
        requestTransientDucking(settings.audioDuckingEnabled)
        AlertToneSynthesizer.playPatternAsync(
            pattern = AlertTonePattern.POLICE_AHEAD_CHIME,
            audioAttributes = navAudioAttributes,
            signalBars = 5
        ) {
            val latestSettings = RadarAppState.settings.value
            if (latestSettings.ttsEnabled &&
                !isGlobalAudioMuted() &&
                !RadarAppState.isInstantMuteActive() &&
                !isStandaloneLockoutZoneMuted()
            ) {
                speak(msg, queueFlush = false, isAlertSpeech = true)
            } else if (activeUtteranceIds.isEmpty()) {
                abandonFocus()
            }
        }
    }

    fun previewBandTone(band: RadarBand, isInstantOn: Boolean = false) {
        val sampleAlert = UnidenAlert(
            id = "preview_${band.name}",
            band = band,
            frequencyGhz = when (band) {
                RadarBand.KA -> 34.7
                RadarBand.K -> 24.15
                RadarBand.X -> 10.52
                else -> null
            },
            signalBars = if (isInstantOn) 7 else 5,
            direction = com.example.state.RadarDirection.FRONT,
            isMuted = false
        )
        val settings = RadarAppState.settings.value
        val pattern = AlertToneSynthesizer.patternForRadar(band, isInstantOn)
        requestTransientDucking(settings.audioDuckingEnabled)
        AlertToneSynthesizer.playPatternAsync(
            pattern = pattern,
            audioAttributes = navAudioAttributes,
            signalBars = sampleAlert.signalBars
        ) {
            val latestSettings = RadarAppState.settings.value
            if (latestSettings.ttsEnabled) {
                val label = if (isInstantOn) "Instant on, ${formatRadarSpeech(sampleAlert, concise = true)}"
                else formatRadarSpeech(sampleAlert, concise = true)
                speak(
                    message = label,
                    queueFlush = true,
                    isAlertSpeech = false,
                    bypassMute = true,
                    allowDucking = true
                )
            } else if (activeUtteranceIds.isEmpty()) {
                abandonFocus()
            }
        }
    }

    fun speakTestAlert() {
        speak(
            message = "Radar HUD audio ducking active. K A band, Stalker D S R, 34.7, ahead.",
            queueFlush = true,
            isAlertSpeech = false,
            bypassMute = true,
            allowDucking = true
        )
    }

    private fun requestTransientDucking(duckAudio: Boolean) {
        if (!duckAudio) return
        val result = audioManager.requestAudioFocus(focusRequest)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasAudioFocus.set(true)
        }
    }

    /**
     * Immediately stops active TTS playback and drains queued speech (used by 60s Instant Mute).
     */
    fun silenceRadarSpeech() {
        synchronized(pendingQueue) {
            pendingQueue.forEach { it.onComplete?.invoke() }
            pendingQueue.clear()
        }
        AlertToneSynthesizer.stopActiveTone()
        activeUtteranceIds.clear()
        utteranceCallbacks.values.forEach { it.invoke() }
        utteranceCallbacks.clear()
        runCatching { tts?.stop() }
        abandonFocus()
    }

    fun speak(
        message: String,
        queueFlush: Boolean = false,
        isThreatAlert: Boolean = false,
        onComplete: (() -> Unit)? = null
    ) {
        speak(
            message = message,
            queueFlush = queueFlush,
            isAlertSpeech = isThreatAlert,
            bypassMute = false,
            allowDucking = isThreatAlert,
            onComplete = onComplete
        )
    }

    private fun speak(
        message: String,
        queueFlush: Boolean,
        isAlertSpeech: Boolean,
        bypassMute: Boolean = false,
        allowDucking: Boolean = isAlertSpeech,
        onComplete: (() -> Unit)? = null
    ) {
        val clean = message.trim()
        if (clean.isEmpty()) {
            onComplete?.invoke()
            if (activeUtteranceIds.isEmpty()) abandonFocus()
            return
        }
        val settings = RadarAppState.settings.value
        if (!settings.ttsEnabled) {
            onComplete?.invoke()
            if (activeUtteranceIds.isEmpty()) abandonFocus()
            return
        }
        if (!bypassMute) {
            val globallyMuted = isGlobalAudioMuted()
            val alertMuted = isAlertSpeech &&
                (RadarAppState.isInstantMuteActive() || isStandaloneLockoutZoneMuted())
            if (globallyMuted || alertMuted) {
                onComplete?.invoke()
                if (activeUtteranceIds.isEmpty()) abandonFocus()
                return
            }
        }

        if (!ttsReady) {
            var droppedDueToOverflow = false
            synchronized(pendingQueue) {
                if (queueFlush) {
                    val dropped = pendingQueue.toList()
                    pendingQueue.clear()
                    dropped.forEach { it.onComplete?.invoke() }
                }
                if (pendingQueue.size < 4) {
                    pendingQueue.addLast(
                        PendingSpeech(
                            message = clean,
                            queueFlush = queueFlush,
                            isAlertSpeech = isAlertSpeech,
                            bypassMute = bypassMute,
                            allowDucking = allowDucking,
                            onComplete = onComplete
                        )
                    )
                } else {
                    droppedDueToOverflow = true
                }
            }
            if (droppedDueToOverflow) {
                onComplete?.invoke()
                if (activeUtteranceIds.isEmpty()) abandonFocus()
            }
            return
        }

        val duckAudio = shouldRequestAudioDucking(settings, isThreatAlertSpeech = allowDucking)
        dispatchUtterance(clean, queueFlush, duckAudio, onComplete)
    }

    private fun flushPendingQueue() {
        val settings = RadarAppState.settings.value
        val items = synchronized(pendingQueue) {
            val copy = pendingQueue.toList()
            pendingQueue.clear()
            copy
        }
        var dispatchedAny = false
        items.forEach { item ->
            val mutedNow = !item.bypassMute && (
                isGlobalAudioMuted() ||
                    (item.isAlertSpeech &&
                        (RadarAppState.isInstantMuteActive() || isStandaloneLockoutZoneMuted()))
                )
            if (settings.ttsEnabled && !mutedNow) {
                dispatchedAny = true
                val duckAudio = shouldRequestAudioDucking(settings, isThreatAlertSpeech = item.allowDucking)
                dispatchUtterance(item.message, item.queueFlush, duckAudio, item.onComplete)
            } else {
                item.onComplete?.invoke()
            }
        }
        if (!dispatchedAny && activeUtteranceIds.isEmpty()) {
            abandonFocus()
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
        val chunks = buildSpeechChunksForKaPronunciation(message)
        if (chunks.isEmpty()) {
            onComplete?.invoke()
            if (activeUtteranceIds.isEmpty()) abandonFocus()
            return
        }
        if (queueFlush) {
            activeUtteranceIds.clear()
            utteranceCallbacks.values.forEach { it.invoke() }
            utteranceCallbacks.clear()
        }
        val baseId = "radar_hud_${System.nanoTime()}"
        val lastIdx = chunks.lastIndex
        chunks.forEachIndexed { idx, chunk ->
            val utteranceId = "${baseId}_$idx"
            val mode = if (idx == 0 && queueFlush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            activeUtteranceIds.add(utteranceId)
            if (idx == lastIdx && onComplete != null) {
                utteranceCallbacks[utteranceId] = onComplete
            }
            val result = when (chunk) {
                is TtsSpeechChunk.Speak -> tts?.speak(chunk.text, mode, Bundle.EMPTY, utteranceId)
                is TtsSpeechChunk.Pause -> tts?.playSilentUtterance(chunk.durationMs, mode, utteranceId)
            }
            if (result != TextToSpeech.SUCCESS) {
                finishUtterance(utteranceId)
            }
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

    internal val activeUtteranceCountForTest: Int get() = activeUtteranceIds.size
    internal val hasAudioFocusForTest: Boolean get() = hasAudioFocus.get()
    internal val sabreCacheSizeForTest: Int get() = announcedSabreIds.size
    internal val radarCacheSizeForTest: Int get() = announcedRadarKeys.size

    internal fun simulateUtteranceStartedForTest(utteranceId: String) {
        hasAudioFocus.set(true)
        activeUtteranceIds.add(utteranceId)
    }

    internal fun simulateUtteranceStoppedForTest(utteranceId: String) {
        finishUtterance(utteranceId)
    }

    fun shutdown() {
        synchronized(pendingQueue) {
            pendingQueue.forEach { it.onComplete?.invoke() }
            pendingQueue.clear()
        }
        AlertToneSynthesizer.stopActiveTone()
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
