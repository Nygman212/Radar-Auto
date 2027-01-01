package com.example.audio

import android.content.Context
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.service.TrafficCameraAlertEngine
import com.example.service.VoiceAlertPolicy
import com.example.state.GeoLockoutRule
import com.example.state.LowLevelAlertPolicy
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.ThreatDistanceFormatter
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UnidenAlert
import com.example.theme.ResolvedRuntimeTheme
import com.example.theme.RuntimeThemeResolver
import com.example.theme.ThemeAudioCuePreset
import com.example.uniden.RadarSignalIntelligence
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles spoken Text-to-Speech radar and road hazard alerts with transient audio focus ducking
 * (AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE + AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK),
 * utterance tracking, pending-init queueing, and cooldown deduplication. Synthesized band tones
 * and Geiger ticks play without requesting audio focus by default so they mix over background media;
 * the persisted alert-tone ducking toggle can opt them back into transient ducking focus.
 */
class AlertAudioManager(context: Context) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "AlertAudioManager"
        internal const val RADAR_CLEAR_REARM_MS = 6_000L
        private const val SABRE_COOLDOWN_MS = 180_000L
        private const val AERIAL_COOLDOWN_MS = 300_000L
        internal const val KA_LETTER_PAUSE_MS = 120L
        internal const val AUDIO_FOCUS_WATCHDOG_TIMEOUT_MS = 12_000L
        internal const val GEIGER_FOCUS_QUIET_TIMEOUT_MS = 2_500L

        /**
         * Band tones, SABRE chimes and Geiger ticks never request audio focus by default, so they
         * mix over background media instead of ducking it. [RadarHudSettings.duckMusicOnAlertTones]
         * independently restores the legacy AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK behavior for tone
         * playback and active Geiger tick trains. Spoken TTS ducking remains controlled only by
         * [RadarHudSettings.audioDuckingEnabled].
         */
        fun tonePlaybackRequestsAudioFocus(settings: RadarHudSettings): Boolean =
            settings.duckMusicOnAlertTones

        const val CHANNEL_19_LASER_CALLOUT = "Laser! Smokey's got a bead on you!"
        const val CHANNEL_19_INSTANT_ON_KA_CALLOUT = "Instant-on! Smokey just popped K A."
        const val CHANNEL_19_CORRELATED_CALLOUT = "Confirmed Smokey at twelve o'clock!"
        const val CHANNEL_19_POLICE_REPORT_CALLOUT = "Breaker 1-9, Smokey reported ahead."
        const val CHANNEL_19_AERIAL_PATROL_CALLOUT = "Bear in the air!"
        const val CHANNEL_19_CAMERA_CALLOUT = "Picture taker ahead."
        const val CHANNEL_19_TEST_CALLOUT = "Smokey at twelve o'clock, K A."
        const val PIT_WALL_TEST_CALLOUT = "Copy, K A band ahead."
        const val STANDARD_THEME_TEST_CALLOUT = "K A band ahead."

        private val KA_TOKEN_REGEX = Regex("""\bK[\s\-]?A\b""", RegexOption.IGNORE_CASE)

        /**
         * Normalizes any standalone "Ka", "KA", or "K-A" token to explicit phonetic "K A" spacing
         * so Android TTS never runs "Ka" and "band" together as "k-aband".
         */
        fun normalizeKaPhoneticSpacing(raw: String): String =
            raw.replace(KA_TOKEN_REGEX, "K A")

        sealed interface TtsSpeechChunk {
            data class Speak(val text: String) : TtsSpeechChunk
            data class Pause(val durationMs: Long) : TtsSpeechChunk
        }

        fun isChannel19VoiceActive(
            banditModeEnabled: Boolean = RadarAppState.banditModeEnabled.value,
            banditVoicePromptsEnabled: Boolean = RadarAppState.banditVoicePromptsEnabled.value
        ): Boolean = banditModeEnabled && banditVoicePromptsEnabled

        fun isCbRogerBeepActive(
            banditModeEnabled: Boolean = RadarAppState.banditModeEnabled.value,
            banditVoicePromptsEnabled: Boolean = RadarAppState.banditVoicePromptsEnabled.value,
            banditRogerBeepEnabled: Boolean = RadarAppState.banditRogerBeepEnabled.value
        ): Boolean = banditModeEnabled && banditVoicePromptsEnabled && banditRogerBeepEnabled

        fun channel19BandName(band: RadarBand): String = when (band) {
            RadarBand.KA -> "K A"
            RadarBand.K -> "K band"
            RadarBand.X -> "X band"
            RadarBand.MRCD -> "M R C D"
            RadarBand.GATSO -> "Gatso"
            RadarBand.POP -> "POP radar"
            RadarBand.LASER -> "Laser"
            RadarBand.UNKNOWN -> "Radar"
        }

        fun formatChannel19RadarSpeech(
            alert: UnidenAlert,
            isInstantOn: Boolean = false,
            isCorrelatedThreat: Boolean = false
        ): String {
            if (isCorrelatedThreat) {
                return CHANNEL_19_CORRELATED_CALLOUT
            }
            if (alert.band == RadarBand.LASER) {
                return CHANNEL_19_LASER_CALLOUT
            }
            if (isInstantOn || alert.band == RadarBand.POP) {
                val bandName = if (alert.band == RadarBand.POP) "K A" else channel19BandName(alert.band)
                return "Instant-on! Smokey just popped $bandName."
            }
            val bandName = channel19BandName(alert.band)
            return when (alert.direction) {
                RadarDirection.FRONT -> "Smokey at twelve o'clock, $bandName."
                RadarDirection.REAR -> "Smokey on your back door, $bandName."
                RadarDirection.SIDE -> "Smokey alongside, $bandName."
                RadarDirection.UNKNOWN -> "Smokey nearby, $bandName."
            }
        }

        /**
         * Splits any outgoing speech string containing "Ka", "KA", "K-A", or "K A" so that
         * Android TTS speaks "K", inserts an explicit 120 ms silence break via playSilentUtterance,
         * and then speaks "A", preventing voices from pronouncing "KA" as "car" or running "Ka"
         * into "k-aband".
         */
        fun buildSpeechChunksForKaPronunciation(message: String): List<TtsSpeechChunk> {
            val trimmed = normalizeKaPhoneticSpacing(message).trim()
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

        private fun renderThemeTemplate(
            template: String?,
            band: String = "",
            direction: String = "",
            distance: String = "",
            road: String = "",
            callsign: String = "",
            frequency: String = ""
        ): String? {
            val raw = template?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val cleanBand = normalizeKaPhoneticSpacing(band)
            return normalizeKaPhoneticSpacing(
                raw
                    .replace("{band}", cleanBand, ignoreCase = true)
                    .replace("{direction}", direction, ignoreCase = true)
                    .replace("{distance}", distance, ignoreCase = true)
                    .replace("{road}", road, ignoreCase = true)
                    .replace("{callsign}", callsign, ignoreCase = true)
                    .replace("{frequency}", frequency, ignoreCase = true)
            )
                .replace(Regex("\\s+"), " ")
                .trim()
                .takeIf { it.isNotEmpty() }
        }

        fun formatRadarSpeech(
            alert: UnidenAlert,
            concise: Boolean = false,
            isInstantOn: Boolean = false,
            isCorrelatedThreat: Boolean = false,
            channel19VoiceActive: Boolean = isChannel19VoiceActive(),
            runtimeTheme: ResolvedRuntimeTheme = RuntimeThemeResolver.current()
        ): String {
            if (channel19VoiceActive) {
                return formatChannel19RadarSpeech(
                    alert = alert,
                    isInstantOn = isInstantOn,
                    isCorrelatedThreat = isCorrelatedThreat
                )
            }
            val dirPhrase = when (alert.direction) {
                RadarDirection.FRONT -> "ahead"
                RadarDirection.REAR -> "behind"
                RadarDirection.SIDE -> "to the side"
                RadarDirection.UNKNOWN -> ""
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

            if (!runtimeTheme.isBanditOverride &&
                runtimeTheme.isCustomOrNonDefaultActive &&
                runtimeTheme.themeVoicePromptsEnabled
            ) {
                val templates = runtimeTheme.spec.audio.ttsTemplates
                val rawTemplate = when {
                    isCorrelatedThreat -> templates.correlatedThreat
                    alert.band == RadarBand.LASER -> templates.laser
                    isInstantOn || alert.band == RadarBand.POP -> templates.instantOnKa
                    alert.direction == RadarDirection.FRONT -> templates.radarFront
                    alert.direction == RadarDirection.REAR -> templates.radarRear
                    alert.direction == RadarDirection.SIDE -> templates.radarSide
                    else -> templates.radarOmni
                }
                val themed = renderThemeTemplate(
                    template = rawTemplate,
                    band = if (alert.band == RadarBand.KA) "K A" else bandSpeech,
                    direction = dirPhrase,
                    frequency = freqPart.orEmpty()
                )
                if (themed != null) return themed
            }

            if (alert.band == RadarBand.LASER) {
                return if (dirPhrase.isNotEmpty()) {
                    if (concise) "Laser, $dirPhrase" else "Laser alert, $dirPhrase"
                } else {
                    if (concise) "Laser" else "Laser alert"
                }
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

        fun formatSabreSpeech(
            alert: RoadAlert,
            concise: Boolean = false,
            channel19VoiceActive: Boolean = isChannel19VoiceActive(),
            runtimeTheme: ResolvedRuntimeTheme = RuntimeThemeResolver.current()
        ): String {
            val spokenDistance = ThreatDistanceFormatter.formatSpokenDistanceMeters(
                alert.distanceMiles.coerceAtLeast(0.0) * ThreatDistanceFormatter.METERS_PER_MILE
            )
            val cleanRoad = alert.roadName.trim()
            val roadSuffix = cleanRoad.takeIf { it.isNotBlank() }?.let { " on $it" } ?: ""
            if (channel19VoiceActive) {
                return when (alert.type) {
                    SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> CHANNEL_19_POLICE_REPORT_CALLOUT
                    SabreAlertType.CAMERA -> CHANNEL_19_CAMERA_CALLOUT
                    else -> {
                        if (concise) "${alert.label}, $spokenDistance$roadSuffix"
                        else "${alert.label} reported $spokenDistance ahead$roadSuffix"
                    }
                }
            }
            if (!runtimeTheme.isBanditOverride &&
                runtimeTheme.isCustomOrNonDefaultActive &&
                runtimeTheme.themeVoicePromptsEnabled
            ) {
                val templates = runtimeTheme.spec.audio.ttsTemplates
                val rawTemplate = when (alert.type) {
                    SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> templates.policeReport
                    SabreAlertType.CAMERA -> templates.camera
                    else -> null
                }
                val themed = renderThemeTemplate(
                    template = rawTemplate,
                    distance = spokenDistance,
                    road = cleanRoad
                )
                if (themed != null) return themed
            }
            if (concise) {
                return "${alert.label}, $spokenDistance$roadSuffix"
            }
            return "${alert.label} reported $spokenDistance ahead$roadSuffix"
        }

        fun formatCorrelatedThreatSpeech(
            alert: UnidenAlert,
            concise: Boolean = false,
            isInstantOn: Boolean = false,
            channel19VoiceActive: Boolean = isChannel19VoiceActive(),
            runtimeTheme: ResolvedRuntimeTheme = RuntimeThemeResolver.current()
        ): String = if (channel19VoiceActive) {
            CHANNEL_19_CORRELATED_CALLOUT
        } else {
            formatRadarSpeech(
                alert = alert,
                concise = concise,
                isInstantOn = isInstantOn,
                isCorrelatedThreat = true,
                channel19VoiceActive = false,
                runtimeTheme = runtimeTheme
            )
        }

        fun formatAerialPatrolSpeech(
            callsign: String = "patrol aircraft",
            altitudeFeet: Int? = null,
            channel19VoiceActive: Boolean = isChannel19VoiceActive(),
            runtimeTheme: ResolvedRuntimeTheme = RuntimeThemeResolver.current()
        ): String {
            if (channel19VoiceActive) {
                return CHANNEL_19_AERIAL_PATROL_CALLOUT
            }
            val cleanCall = callsign.trim().ifBlank { "patrol aircraft" }
            if (!runtimeTheme.isBanditOverride &&
                runtimeTheme.isCustomOrNonDefaultActive &&
                runtimeTheme.themeVoicePromptsEnabled
            ) {
                val themed = renderThemeTemplate(
                    template = runtimeTheme.spec.audio.ttsTemplates.aircraft,
                    callsign = cleanCall
                )
                if (themed != null) return themed
            }
            val altSuffix = altitudeFeet?.takeIf { it > 0 }?.let { " at $it feet" } ?: ""
            return "Aerial patrol $cleanCall overhead$altSuffix."
        }

        fun formatCameraSpeech(
            label: String = "Speed camera",
            isRedLightCamera: Boolean = false,
            speedLimitMph: Int? = null,
            channel19VoiceActive: Boolean = isChannel19VoiceActive(),
            runtimeTheme: ResolvedRuntimeTheme = RuntimeThemeResolver.current()
        ): String {
            if (channel19VoiceActive) {
                return CHANNEL_19_CAMERA_CALLOUT
            }
            if (!runtimeTheme.isBanditOverride &&
                runtimeTheme.isCustomOrNonDefaultActive &&
                runtimeTheme.themeVoicePromptsEnabled
            ) {
                val themed = renderThemeTemplate(
                    template = runtimeTheme.spec.audio.ttsTemplates.camera
                )
                if (themed != null) return themed
            }
            return buildString {
                append("$label ahead")
                if (!isRedLightCamera && speedLimitMph != null) {
                    append(", limit $speedLimitMph")
                }
                append(".")
            }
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
            val limit = speedLimitMph ?: return false
            if (limit <= 0) return false
            if (com.example.state.SpeedLimitEvaluator.isOverPostedLimit(currentSpeedMph, limit)) {
                return false
            }
            if (VoiceAlertPolicy.isOverSpeedLimitThreshold(currentSpeedMph, limit, settings)) {
                return false
            }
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

        /**
         * Determines whether audio/TTS for an approaching SC or RLC [TrafficCamera] should be
         * suppressed due to a matching enabled geofence lockout (`suppressCameraCallout == true`),
         * manual/instant mute, speed-limit mute, or low-speed voice suppression policy.
         */
        fun shouldSuppressCameraCallout(
            camera: TrafficCamera,
            lockouts: List<GeoLockoutRule>,
            location: Location?,
            speedMph: Double,
            speedLimitMph: Int?,
            settings: RadarHudSettings,
            lastValidHeadingDeg: Double? = null,
            isManuallyOrInstantlyMuted: Boolean = false
        ): Boolean {
            if (isManuallyOrInstantlyMuted) return true
            val safeSpeedMph = if (speedMph.isFinite()) speedMph else 0.0
            val vehicleHeading = location?.takeIf { it.hasBearing() && it.bearing.isFinite() }?.bearing?.toDouble()
            if (settings.autoLockoutsEnabled &&
                TrafficCameraAlertEngine.isCameraSuppressedByLockout(
                    camera = camera,
                    lockouts = lockouts,
                    vehicleHeadingDeg = vehicleHeading,
                    speedMph = safeSpeedMph,
                    lastValidHeadingDeg = lastValidHeadingDeg
                )
            ) {
                return true
            }
            if (shouldMuteAllAudioForSpeedLimit(settings, safeSpeedMph, speedLimitMph)) {
                return true
            }
            if (VoiceAlertPolicy.shouldSuppressVoiceForSpeed(safeSpeedMph, speedLimitMph, settings)) {
                return true
            }
            return false
        }

        /**
         * Pure-JVM guard determining whether an active standalone road lockout zone should
         * suppress alert audio for [band]. Protected priority bands (`KA`, `LASER`, `POP`)
         * ALWAYS return `false` so standalone road lockouts can never silence live priority threats.
         */
        fun isStandaloneLockoutZoneMuted(
            band: RadarBand? = null,
            hasActiveStandaloneLockoutCue: Boolean = RadarAppState.activeStandaloneLockoutCue.value != null,
            exemptFromStandaloneCue: Boolean = false
        ): Boolean {
            if (exemptFromStandaloneCue) return false
            if (!hasActiveStandaloneLockoutCue) return false
            if (band != null && com.example.heatmap.AutoMuteIntelligenceEngine.isRadarBandProtected(band)) {
                return false
            }
            return true
        }

        internal fun shouldDispatchUtteranceOnCancel(
            interrupted: Boolean,
            ttsDispatchFailed: Boolean = false,
            ttsErrorCallback: Boolean = false
        ): Boolean = interrupted || ttsDispatchFailed || ttsErrorCallback
    }

    private data class PendingSpeech(
        val message: String,
        val queueFlush: Boolean,
        val isAlertSpeech: Boolean = false,
        val bypassMute: Boolean = false,
        val allowDucking: Boolean = isAlertSpeech,
        val radarBand: RadarBand? = null,
        val exemptFromStandaloneCue: Boolean = false,
        val onComplete: (() -> Unit)? = null,
        val onCancel: (() -> Unit)? = onComplete
    )

    private data class UtteranceCompletion(
        val onDone: () -> Unit,
        val onCancel: () -> Unit = {}
    )

    private class CueLease {
        val cancelled = AtomicBoolean(false)
        val released = AtomicBoolean(false)
    }

    private val appContext: Context = context.applicationContext
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = TextToSpeech(appContext, this)
    private var ttsReady = false
    private val hasAudioFocus = AtomicBoolean(false)

    private val announcedSabreIds = ConcurrentHashMap<String, Long>()
    private val announcedRadarKeys = ConcurrentHashMap<String, Long>()
    private val announcedAircraftIds = ConcurrentHashMap<String, Long>()
    private val activeUtteranceIds = ConcurrentHashMap.newKeySet<String>()
    private val activeCueLeases = ConcurrentHashMap.newKeySet<CueLease>()
    private val utteranceCallbacks = ConcurrentHashMap<String, UtteranceCompletion>()
    private val pendingQueue = ArrayDeque<PendingSpeech>()
    @Volatile private var lastGeigerTickAtMs: Long = 0L

    private val geigerEpisodeLeaseLock = Any()
    private var geigerEpisodeLease: CueLease? = null
    private var geigerEpisodeTimeoutRunnable: Runnable? = null
    private var geigerEpisodeGeneration = 0L

    private val focusWatchdogRunnable = Runnable {
        onAudioFocusWatchdogTimeout()
    }

    val navAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    val focusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(navAudioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { focusChange ->
                if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                    focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                ) {
                    hasAudioFocus.set(false)
                    cancelFocusWatchdog()
                }
            }
            .build()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            tts?.setAudioAttributes(navAudioAttributes)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (utteranceId != null) {
                        activeUtteranceIds.add(utteranceId)
                        if (hasAudioFocus.get()) {
                            armFocusWatchdog()
                        }
                    }
                }

                override fun onDone(utteranceId: String?) {
                    finishUtterance(utteranceId, interrupted = false)
                }

                @Deprecated("Deprecated in API 21")
                override fun onError(utteranceId: String?) {
                    finishUtterance(
                        utteranceId,
                        interrupted = shouldDispatchUtteranceOnCancel(interrupted = false, ttsErrorCallback = true)
                    )
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    finishUtterance(
                        utteranceId,
                        interrupted = shouldDispatchUtteranceOnCancel(interrupted = false, ttsErrorCallback = true)
                    )
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    finishUtterance(utteranceId, interrupted = interrupted)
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
            maybeAbandonFocusIfIdle()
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

    private fun isStandaloneLockoutZoneMuted(
        band: RadarBand? = null,
        exemptFromStandaloneCue: Boolean = false
    ): Boolean =
        Companion.isStandaloneLockoutZoneMuted(
            band = band,
            hasActiveStandaloneLockoutCue = RadarAppState.activeStandaloneLockoutCue.value != null,
            exemptFromStandaloneCue = exemptFromStandaloneCue
        )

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
            isStandaloneLockoutZoneMuted(alert.band) ||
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

    /**
     * Clears the announcement cooldown for [alert] when transitioning out of speed-limit mute
     * (`MUTED · <= LIMIT`) back to an active over-threshold threat so audible warnings resume immediately.
     */
    fun clearRadarAnnouncementCooldown(alert: UnidenAlert) {
        val freqMhz = alert.frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        val key = RadarSignalIntelligence.frequencyKeyMhz(alert.band, freqMhz)
        announcedRadarKeys.remove(key)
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

    fun speakRadarAlert(
        alert: UnidenAlert,
        isInstantOn: Boolean = false,
        isCorrelatedThreat: Boolean = false
    ) {
        val nowMs = System.currentTimeMillis()
        if (alert.isJunked ||
            alert.isMuted ||
            isGlobalAudioMuted(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs) ||
            isStandaloneLockoutZoneMuted(alert.band) ||
            RadarAppState.isAlertMuted(alert.id, nowMs)
        ) return
        val settings = RadarAppState.settings.value
        val useTone = settings.alertTonesEnabled
        val channel19Active = isChannel19VoiceActive()
        val conciseSpeech = formatRadarSpeech(
            alert = alert,
            concise = useTone,
            isInstantOn = isInstantOn,
            isCorrelatedThreat = isCorrelatedThreat,
            channel19VoiceActive = channel19Active
        )
        val isProtectedPriorityBand =
            com.example.heatmap.AutoMuteIntelligenceEngine.isRadarBandProtected(alert.band)
        if (!useTone) {
            if (!settings.ttsEnabled) return
            speak(
                message = conciseSpeech,
                queueFlush = true,
                isAlertSpeech = true,
                isChannel19Prompt = channel19Active,
                radarBand = alert.band,
                exemptFromStandaloneCue = isProtectedPriorityBand
            )
            return
        }
        val pattern = AlertToneSynthesizer.patternForRadar(alert.band, isInstantOn)
        val lease = beginCueLease(duckAudio = tonePlaybackRequestsAudioFocus(settings))
        AlertToneSynthesizer.playPatternAsync(
            pattern = pattern,
            audioAttributes = navAudioAttributes,
            signalBars = alert.signalBars
        ) {
            if (lease.cancelled.get()) {
                releaseCueLease(lease)
                return@playPatternAsync
            }
            val latestSettings = RadarAppState.settings.value
            if (latestSettings.ttsEnabled &&
                !isGlobalAudioMuted() &&
                !RadarAppState.isInstantMuteActive() &&
                !isStandaloneLockoutZoneMuted(alert.band, exemptFromStandaloneCue = isProtectedPriorityBand)
            ) {
                val latestChannel19 = isChannel19VoiceActive()
                val speechNow = if (latestChannel19 == channel19Active) {
                    conciseSpeech
                } else {
                    formatRadarSpeech(
                        alert = alert,
                        concise = useTone,
                        isInstantOn = isInstantOn,
                        isCorrelatedThreat = isCorrelatedThreat,
                        channel19VoiceActive = latestChannel19
                    )
                }
                speak(
                    message = speechNow,
                    queueFlush = true,
                    isAlertSpeech = true,
                    isChannel19Prompt = latestChannel19,
                    radarBand = alert.band,
                    exemptFromStandaloneCue = isProtectedPriorityBand
                )
            }
            releaseCueLease(lease)
        }
    }

    /**
     * Emits a throttled bar-scaled Geiger ramp tick while an unmuted radar alert continues.
     * Never interrupts active TTS speech or an in-flight primary alert tone. When the alert-tone
     * ducking toggle is enabled, closely spaced ticks share one episode-level cue lease instead of
     * churning audio focus for every 28ms tick; the lease expires after a short quiet period.
     */
    fun maybePlayGeigerTick(alert: UnidenAlert, nowMs: Long = System.currentTimeMillis()) {
        val settings = RadarAppState.settings.value
        val duckTickEpisode = tonePlaybackRequestsAudioFocus(settings)
        if (!duckTickEpisode) {
            releaseGeigerEpisodeLeaseNow()
        }
        if (alert.isJunked ||
            alert.isMuted ||
            isGlobalAudioMuted(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs) ||
            isStandaloneLockoutZoneMuted(alert.band) ||
            RadarAppState.isAlertMuted(alert.id, nowMs)
        ) return
        if (!settings.alertTonesEnabled || !settings.geigerTicksEnabled) return
        if (activeUtteranceIds.isNotEmpty() || AlertToneSynthesizer.isPrimaryTonePlaying()) return
        val minGapMs = geigerIntervalMs(alert.signalBars)
        if ((nowMs - lastGeigerTickAtMs) < minGapMs) return
        lastGeigerTickAtMs = nowMs
        if (duckTickEpisode) {
            acquireOrRefreshGeigerEpisodeLease()
        }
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
        val channel19Active = isChannel19VoiceActive()
        val msg = formatSabreSpeech(alert, concise = useTone, channel19VoiceActive = channel19Active)
        val isPoliceOrTrap = alert.type == SabreAlertType.POLICE ||
            alert.type == SabreAlertType.SPEED_TRAP ||
            alert.type == SabreAlertType.CAMERA
        if (!useTone || !isPoliceOrTrap) {
            if (!settings.ttsEnabled) return
            speak(
                message = msg,
                queueFlush = false,
                isAlertSpeech = true,
                isChannel19Prompt = channel19Active
            )
            return
        }
        val lease = beginCueLease(duckAudio = tonePlaybackRequestsAudioFocus(settings))
        AlertToneSynthesizer.playPatternAsync(
            pattern = AlertTonePattern.POLICE_AHEAD_CHIME,
            audioAttributes = navAudioAttributes,
            signalBars = 5
        ) {
            if (lease.cancelled.get()) {
                releaseCueLease(lease)
                return@playPatternAsync
            }
            val latestSettings = RadarAppState.settings.value
            if (latestSettings.ttsEnabled &&
                !isGlobalAudioMuted() &&
                !RadarAppState.isInstantMuteActive() &&
                !isStandaloneLockoutZoneMuted()
            ) {
                val latestChannel19 = isChannel19VoiceActive()
                val speechNow = if (latestChannel19 == channel19Active) {
                    msg
                } else {
                    formatSabreSpeech(alert, concise = useTone, channel19VoiceActive = latestChannel19)
                }
                speak(
                    message = speechNow,
                    queueFlush = false,
                    isAlertSpeech = true,
                    isChannel19Prompt = latestChannel19
                )
            }
            releaseCueLease(lease)
        }
    }

    /**
     * Announces an orbiting law-enforcement aircraft detected by [com.example.overlays.AircraftOrbitTracker]
     * with per-aircraft cooldown deduplication and full mute/speed-limit gating.
     */
    fun speakAerialPatrolAlert(
        target: com.example.state.AircraftTarget,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!target.isLikelyLawEnforcementOrbit) return
        val settings = RadarAppState.settings.value
        val speedQuiet = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
            currentSpeedMph = RadarAppState.currentSpeedMph.value,
            speedLimitMph = RadarAppState.speedLimitMph.value,
            settings = settings
        )
        if (speedQuiet ||
            isGlobalAudioMuted(nowMs) ||
            RadarAppState.isInstantMuteActive(nowMs) ||
            isStandaloneLockoutZoneMuted()
        ) return
        val key = target.icao24.trim().ifBlank { target.callsign.trim() }.ifBlank { "le_aircraft" }
        pruneExpiredEntries(announcedAircraftIds, nowMs, AERIAL_COOLDOWN_MS * 2L)
        val last = announcedAircraftIds[key]
        if (last != null && (nowMs - last) < AERIAL_COOLDOWN_MS) return
        announcedAircraftIds[key] = nowMs

        val channel19Active = isChannel19VoiceActive()
        val spoken = formatAerialPatrolSpeech(
            callsign = target.callsign,
            altitudeFeet = target.altitudeFeet,
            channel19VoiceActive = channel19Active
        )
        speak(
            message = spoken,
            queueFlush = false,
            isAlertSpeech = true,
            isChannel19Prompt = channel19Active
        )
    }

    /**
     * Resolves the spoken preview phrase for the four Settings preview buttons
     * (`Test Ka`, `Test Laser`, `Test I/O`, `Test K`) through the active theme audio resolver
     * (`CockpitThemeState.effectiveActiveThemeFor(driverMode)`):
     * - When a theme (Pit Wall or an imported `.zip` pack) is active and `Theme Voice Prompts` is ON:
     *   - `Test Ka` -> `radar_front` with `KA` ("K A")
     *   - `Test K` -> `radar_front` with `K`
     *   - `Test Laser` -> `laser`
     *   - `Test I/O` -> `instant_on_ka`
     * - When `Theme Voice Prompts` is OFF (or Default theme is active): speaks standard RadarHUD preview phrase
     *   with explicit `"K A"` phonetic spacing (`"K A band ahead."`, `"Laser alert, ahead."`,
     *   `"Instant on, K A band ahead."`, `"K band ahead."`).
     */
    fun formatPreviewBandSpeech(
        band: RadarBand,
        isInstantOn: Boolean = false,
        channel19VoiceActive: Boolean = isChannel19VoiceActive(),
        runtimeTheme: ResolvedRuntimeTheme = RuntimeThemeResolver.current()
    ): String {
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
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        if (channel19VoiceActive) {
            return formatChannel19RadarSpeech(
                alert = sampleAlert,
                isInstantOn = isInstantOn,
                isCorrelatedThreat = false
            )
        }
        val activeSpec = if (!runtimeTheme.isBanditOverride) {
            RadarAppState.cockpitThemeState.value.effectiveActiveThemeFor(RadarAppState.driverMode.value)
        } else {
            runtimeTheme.spec
        }
        val isNonDefaultActive = !runtimeTheme.isBanditOverride &&
            activeSpec.id != com.example.theme.CockpitThemeSpec.DEFAULT_THEME_ID
        val freqPart = sampleAlert.frequencyGhz?.takeIf { it > 0.0 }?.let {
            String.format(Locale.US, "%.1f", it)
        }.orEmpty()

        if (isNonDefaultActive && runtimeTheme.themeVoicePromptsEnabled) {
            val templates = activeSpec.audio.ttsTemplates
            val rawTemplate = when {
                isInstantOn || band == RadarBand.POP -> templates.instantOnKa ?: templates.radarFront
                band == RadarBand.LASER -> templates.laser
                else -> templates.radarFront ?: templates.radarOmni
            }
            val bandToken = when (band) {
                RadarBand.KA -> "K A"
                RadarBand.K -> "K"
                RadarBand.X -> "X"
                RadarBand.LASER -> "Laser"
                RadarBand.MRCD -> "M R C D"
                RadarBand.GATSO -> "Gatso"
                RadarBand.POP -> "K A"
                RadarBand.UNKNOWN -> "Radar"
            }
            val themed = renderThemeTemplate(
                template = rawTemplate,
                band = bandToken,
                direction = "ahead",
                frequency = freqPart
            )
            if (themed != null) return themed
        }

        return when {
            isInstantOn -> "Instant on, K A band ahead."
            band == RadarBand.KA -> "K A band ahead."
            band == RadarBand.LASER -> "Laser alert, ahead."
            band == RadarBand.K -> "K band ahead."
            band == RadarBand.X -> "X band ahead."
            else -> formatRadarSpeech(
                alert = sampleAlert,
                concise = false,
                isInstantOn = isInstantOn,
                channel19VoiceActive = false,
                runtimeTheme = ResolvedRuntimeTheme.DEFAULT
            )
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
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        val settings = RadarAppState.settings.value
        val pattern = AlertToneSynthesizer.patternForRadar(band, isInstantOn)
        val lease = beginCueLease(duckAudio = tonePlaybackRequestsAudioFocus(settings))
        AlertToneSynthesizer.playPatternAsync(
            pattern = pattern,
            audioAttributes = navAudioAttributes,
            signalBars = sampleAlert.signalBars
        ) {
            if (lease.cancelled.get()) {
                releaseCueLease(lease)
                return@playPatternAsync
            }
            val latestSettings = RadarAppState.settings.value
            val runtimeTheme = RuntimeThemeResolver.current()
            val activeSpec = RadarAppState.cockpitThemeState.value.effectiveActiveThemeFor(
                RadarAppState.driverMode.value
            )
            val isNonDefaultTheme = !runtimeTheme.isBanditOverride &&
                activeSpec.id != com.example.theme.CockpitThemeSpec.DEFAULT_THEME_ID
            val hasThemeCues = isNonDefaultTheme && runtimeTheme.themeAudioCuesEnabled && (
                activeSpec.audio.preCueFile != null ||
                    (activeSpec.audio.preCuePreset != ThemeAudioCuePreset.NONE &&
                        activeSpec.audio.preCuePreset.supportsPreCue) ||
                    activeSpec.audio.postCueFile != null ||
                    activeSpec.audio.postCuePreset != ThemeAudioCuePreset.NONE
                )
            if (latestSettings.ttsEnabled || hasThemeCues) {
                val channel19Active = isChannel19VoiceActive()
                val label = formatPreviewBandSpeech(
                    band = band,
                    isInstantOn = isInstantOn,
                    channel19VoiceActive = channel19Active,
                    runtimeTheme = runtimeTheme
                )
                speak(
                    message = label,
                    queueFlush = true,
                    isAlertSpeech = true,
                    bypassMute = true,
                    allowDucking = true,
                    isChannel19Prompt = channel19Active
                )
            }
            releaseCueLease(lease)
        }
    }

    fun speakTestAlert() {
        speak(
            message = "Radar HUD audio ducking active. K A band, Stalker D S R, 34.7, ahead.",
            queueFlush = true,
            isAlertSpeech = false,
            bypassMute = true,
            allowDucking = true,
            isChannel19Prompt = false
        )
    }

    /**
     * Auditions a sample CB roger beep + Channel 19 callout from the hidden Diagnostics
     * Channel 19 / Bandit Mode control card, respecting the active Voice Prompts and CB Roger Beep
     * sub-toggles without altering live trip state or requiring vehicle motion.
     */
    fun speakTestCbAudio() {
        if (!isChannel19VoiceActive()) return
        speak(
            message = CHANNEL_19_TEST_CALLOUT,
            queueFlush = true,
            isAlertSpeech = false,
            bypassMute = true,
            allowDucking = true,
            isChannel19Prompt = true
        )
    }

    /**
     * Auditions a parked Pit Wall pre-cue squelch chirp + Race Engineer TTS sample
     * ("Copy, K [120ms pause] A band ahead.") from Settings → Appearance when the built-in
     * Pit Wall theme is active. Honors transient AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK request/abandon
     * discipline without altering real driving mute, lockout, or speed-limit safety gates.
     */
    fun speakTestPitRadio() {
        val settings = RadarAppState.settings.value
        val themeState = RadarAppState.cockpitThemeState.value
        val playPreCue = themeState.themeAudioCuesEnabled
        if (!playPreCue) {
            if (!settings.ttsEnabled) return
            enqueueOrDispatchSpeech(
                clean = PIT_WALL_TEST_CALLOUT,
                queueFlush = true,
                isAlertSpeech = false,
                bypassMute = true,
                allowDucking = true,
                onComplete = null
            )
            return
        }
        val preLease = beginCueLease(shouldRequestAudioDucking(settings, isThreatAlertSpeech = true))
        AlertToneSynthesizer.playThemeCueAsync(
            context = appContext,
            themeId = com.example.theme.CockpitThemeSpec.PIT_WALL_THEME_ID,
            preset = ThemeAudioCuePreset.PIT_RADIO_SQUELCH,
            customAssetRelativePath = null,
            isPreCue = true,
            audioAttributes = navAudioAttributes
        ) {
            if (!preLease.cancelled.get() && RadarAppState.settings.value.ttsEnabled) {
                enqueueOrDispatchSpeech(
                    clean = PIT_WALL_TEST_CALLOUT,
                    queueFlush = true,
                    isAlertSpeech = false,
                    bypassMute = true,
                    allowDucking = true,
                    onComplete = null
                )
            }
            releaseCueLease(preLease)
        }
    }

    /**
     * Auditions an imported custom `.zip` theme's `preCue` -> sample TTS -> `postCue` sequence while
     * parked (`speedMph < 3f`), respecting both live toggles (`Theme Voice Prompts` and `Theme Audio Cues`)
     * and transient `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` audio-ducking discipline.
     *
     * - When `Theme Voice Prompts` is ON: speaks the pack's sample `radar_front` TTS phrase
     *   (with phonetic "K [120ms pause] A" substitution, honoring `use_system_voice`).
     * - When `Theme Voice Prompts` is OFF: falls back to standard RadarHUD phrasing ("K [120ms pause] A band ahead.").
     * - Wraps with `preCue` / `postCue` only when `Theme Audio Cues` is ON.
     */
    fun speakTestThemeAudio(
        runtimeTheme: ResolvedRuntimeTheme = RuntimeThemeResolver.current()
    ) {
        val settings = RadarAppState.settings.value
        val themeState = RadarAppState.cockpitThemeState.value
        val spec = if (runtimeTheme.isCustomOrNonDefaultActive && !runtimeTheme.spec.isBuiltIn) {
            runtimeTheme.spec
        } else {
            themeState.effectiveActiveThemeFor(RadarAppState.driverMode.value)
        }
        val audioSpec = spec.audio
        val cuesEnabled = runtimeTheme.themeAudioCuesEnabled
        val voicePromptsEnabled = runtimeTheme.themeVoicePromptsEnabled

        val hasPreCue = cuesEnabled && (
            audioSpec.preCueFile != null ||
                (audioSpec.preCuePreset != ThemeAudioCuePreset.NONE && audioSpec.preCuePreset.supportsPreCue)
            )
        val hasPostCue = cuesEnabled && (
            audioSpec.postCueFile != null ||
                audioSpec.postCuePreset != ThemeAudioCuePreset.NONE
            )
        val useSystemVoice = if (voicePromptsEnabled) {
            audioSpec.ttsTemplates.useSystemVoice
        } else {
            true
        }
        val samplePhrase = if (voicePromptsEnabled) {
            renderThemeTemplate(
                template = audioSpec.ttsTemplates.radarFront ?: audioSpec.ttsTemplates.radarOmni,
                band = "K A",
                direction = "ahead",
                frequency = "34.7"
            ) ?: STANDARD_THEME_TEST_CALLOUT
        } else {
            STANDARD_THEME_TEST_CALLOUT
        }

        val playPostCueIfNeeded: () -> Unit = {
            if (hasPostCue) {
                val postLease = beginCueLease(
                    shouldRequestAudioDucking(
                        RadarAppState.settings.value,
                        isThreatAlertSpeech = true
                    )
                )
                AlertToneSynthesizer.playThemeCueAsync(
                    context = appContext,
                    themeId = spec.id,
                    preset = audioSpec.postCuePreset,
                    customAssetRelativePath = audioSpec.postCueFile,
                    isPreCue = false,
                    audioAttributes = navAudioAttributes
                ) {
                    releaseCueLease(postLease)
                }
            } else {
                maybeAbandonFocusIfIdle()
            }
        }

        val playSampleTtsThenPostCue: () -> Unit = {
            if (useSystemVoice && RadarAppState.settings.value.ttsEnabled) {
                enqueueOrDispatchSpeech(
                    clean = samplePhrase,
                    queueFlush = true,
                    isAlertSpeech = false,
                    bypassMute = true,
                    allowDucking = true,
                    onComplete = if (hasPostCue) ({ playPostCueIfNeeded() }) else null
                )
            } else {
                playPostCueIfNeeded()
            }
        }

        if (hasPreCue) {
            val preLease = beginCueLease(shouldRequestAudioDucking(settings, isThreatAlertSpeech = true))
            AlertToneSynthesizer.playThemeCueAsync(
                context = appContext,
                themeId = spec.id,
                preset = audioSpec.preCuePreset,
                customAssetRelativePath = audioSpec.preCueFile,
                isPreCue = true,
                audioAttributes = navAudioAttributes
            ) {
                if (!preLease.cancelled.get()) {
                    playSampleTtsThenPostCue()
                }
                releaseCueLease(preLease)
            }
        } else {
            playSampleTtsThenPostCue()
        }
    }

    private fun beginCueLease(duckAudio: Boolean): CueLease {
        val lease = CueLease()
        activeCueLeases.add(lease)
        requestTransientDucking(duckAudio)
        return lease
    }

    private fun releaseCueLease(lease: CueLease) {
        if (lease.released.compareAndSet(false, true)) {
            activeCueLeases.remove(lease)
        }
        maybeAbandonFocusIfIdle()
    }

    /**
     * Acquires one cue lease for a sustained Geiger tick episode, or refreshes the existing lease
     * when closely spaced ticks continue. Individual ticks deliberately do not request/abandon
     * focus; this method uses the same cue lease, focus request, and watchdog path as other tones.
     */
    private fun acquireOrRefreshGeigerEpisodeLease() {
        synchronized(geigerEpisodeLeaseLock) {
            val existing = geigerEpisodeLease
            if (existing == null || existing.cancelled.get() || existing.released.get()) {
                geigerEpisodeLease = beginCueLease(duckAudio = true)
            } else if (hasAudioFocus.get()) {
                // Geiger episodes can legitimately run for minutes. Keep the watchdog as a quiet-
                // episode backstop rather than letting it cancel a healthy, actively ticking lease.
                armFocusWatchdog()
            }
            scheduleGeigerEpisodeTimeoutLocked()
        }
    }

    private fun scheduleGeigerEpisodeTimeoutLocked() {
        geigerEpisodeTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val generation = ++geigerEpisodeGeneration
        val timeoutRunnable = Runnable {
            releaseGeigerEpisodeLeaseIfCurrent(generation)
        }
        geigerEpisodeTimeoutRunnable = timeoutRunnable
        mainHandler.postDelayed(timeoutRunnable, GEIGER_FOCUS_QUIET_TIMEOUT_MS)
    }

    private fun releaseGeigerEpisodeLeaseIfCurrent(generation: Long) {
        val leaseToRelease = synchronized(geigerEpisodeLeaseLock) {
            if (generation != geigerEpisodeGeneration) {
                null
            } else {
                geigerEpisodeTimeoutRunnable = null
                geigerEpisodeLease.also { geigerEpisodeLease = null }
            }
        }
        leaseToRelease?.let(::releaseCueLease)
    }

    private fun releaseGeigerEpisodeLeaseNow() {
        val leaseToRelease = synchronized(geigerEpisodeLeaseLock) {
            if (geigerEpisodeLease == null && geigerEpisodeTimeoutRunnable == null) {
                null
            } else {
                geigerEpisodeGeneration++
                geigerEpisodeTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                geigerEpisodeTimeoutRunnable = null
                geigerEpisodeLease.also { geigerEpisodeLease = null }
            }
        }
        leaseToRelease?.let(::releaseCueLease)
    }

    private fun clearGeigerEpisodeLeaseStateOnly() {
        synchronized(geigerEpisodeLeaseLock) {
            geigerEpisodeGeneration++
            geigerEpisodeTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            geigerEpisodeTimeoutRunnable = null
            geigerEpisodeLease = null
        }
    }

    private fun cancelAllCueLeases() {
        clearGeigerEpisodeLeaseStateOnly()
        val snapshot = activeCueLeases.toList()
        activeCueLeases.clear()
        snapshot.forEach {
            it.cancelled.set(true)
            it.released.set(true)
        }
    }

    private fun isAnyPlaybackActive(): Boolean {
        if (activeCueLeases.isNotEmpty() || activeUtteranceIds.isNotEmpty()) return true
        return synchronized(pendingQueue) { pendingQueue.isNotEmpty() }
    }

    private fun armFocusWatchdog() {
        runCatching {
            mainHandler.removeCallbacks(focusWatchdogRunnable)
            mainHandler.postDelayed(focusWatchdogRunnable, AUDIO_FOCUS_WATCHDOG_TIMEOUT_MS)
        }
    }

    private fun cancelFocusWatchdog() {
        runCatching {
            mainHandler.removeCallbacks(focusWatchdogRunnable)
        }
    }

    private fun onAudioFocusWatchdogTimeout() {
        if (!hasAudioFocus.get()) return
        Log.w(TAG, "Audio focus watchdog triggered after ${AUDIO_FOCUS_WATCHDOG_TIMEOUT_MS}ms; forcing focus release")
        cancelAllCueLeases()
        activeUtteranceIds.clear()
        val pendingCallbacks = utteranceCallbacks.values.toList()
        utteranceCallbacks.clear()
        pendingCallbacks.forEach { runCatching { it.onCancel() } }
        abandonFocus()
    }

    private fun requestTransientDucking(duckAudio: Boolean) {
        if (!duckAudio) return
        if (hasAudioFocus.get()) {
            armFocusWatchdog()
            return
        }
        val result = runCatching { audioManager.requestAudioFocus(focusRequest) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasAudioFocus.set(true)
            armFocusWatchdog()
        } else {
            Log.w(TAG, "Audio focus not granted for alert (result=$result)")
        }
    }

    /**
     * Immediately stops active TTS playback and drains queued speech (used by 30s Instant Mute).
     */
    fun silenceRadarSpeech() {
        synchronized(pendingQueue) {
            pendingQueue.forEach { it.onComplete?.invoke() }
            pendingQueue.clear()
        }
        cancelAllCueLeases()
        AlertToneSynthesizer.stopActiveTone()
        activeUtteranceIds.clear()
        val callbacks = utteranceCallbacks.values.toList()
        utteranceCallbacks.clear()
        callbacks.forEach { runCatching { it.onCancel() } }
        runCatching { tts?.stop() }
        abandonFocus()
    }

    /**
     * Plays a brief, subtle downward two-pip chirp after voice/shortcut/volume-key bogey mute.
     * Honors [RadarHudSettings.alertTonesEnabled] (silent visual-only if off) without ducking audio.
     */
    fun playMuteConfirmationChirp() {
        if (!RadarAppState.settings.value.alertTonesEnabled) return
        AlertToneSynthesizer.playPatternAsync(
            pattern = AlertTonePattern.MUTE_CONFIRM_CHIRP,
            audioAttributes = navAudioAttributes,
            signalBars = 2
        )
    }

    /**
     * Speaks short hands-free command confirmations/refusals ("Signal locked out", "Unmuted",
     * "Cannot lock out Ka") without ducking background media or being suppressed by mute windows.
     */
    fun speakVoiceCommandFeedback(
        message: String,
        queueFlush: Boolean = true
    ) {
        speak(
            message = message,
            queueFlush = queueFlush,
            isAlertSpeech = false,
            bypassMute = true,
            allowDucking = false,
            isChannel19Prompt = false
        )
    }

    /**
     * Returns true when threat TTS utterances or primary alert tones are currently playing/queued.
     */
    fun isAlertAudioActivelySounding(): Boolean {
        if (activeUtteranceIds.isNotEmpty() || AlertToneSynthesizer.isPrimaryTonePlaying()) {
            return true
        }
        if (activeCueLeases.isNotEmpty()) return true
        return synchronized(pendingQueue) { pendingQueue.isNotEmpty() }
    }

    /**
     * Announces an approaching SC/RLC [TrafficCamera] via TTS unless suppressed by an active
     * camera-suppressing [GeoLockoutRule] (honoring `< 5 mph` [lastValidHeadingDeg]), manual/instant
     * mute, or speed-limit quiet policy. Returns `true` when speech was queued, `false` if suppressed.
     */
    fun announceTrafficCamera(
        camera: TrafficCamera,
        lockouts: List<GeoLockoutRule>,
        location: Location?,
        speedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings,
        lastValidHeadingDeg: Double? = null,
        isManuallyOrInstantlyMuted: Boolean = false
    ): Boolean {
        if (shouldSuppressCameraCallout(
                camera = camera,
                lockouts = lockouts,
                location = location,
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                settings = settings,
                lastValidHeadingDeg = lastValidHeadingDeg,
                isManuallyOrInstantlyMuted = isManuallyOrInstantlyMuted
            )
        ) {
            return false
        }
        val spoken = formatCameraSpeech(
            label = camera.type.label,
            isRedLightCamera = camera.type == TrafficCameraType.RED_LIGHT_CAMERA,
            speedLimitMph = camera.speedLimitMph
        )
        speak(spoken, queueFlush = false, isThreatAlert = true)
        return true
    }

    fun speak(
        message: String,
        queueFlush: Boolean = false,
        isThreatAlert: Boolean = false,
        onComplete: (() -> Unit)? = null,
        exemptFromStandaloneCue: Boolean = false
    ) {
        speak(
            message = message,
            queueFlush = queueFlush,
            isAlertSpeech = isThreatAlert,
            bypassMute = false,
            allowDucking = isThreatAlert,
            isChannel19Prompt = isThreatAlert && isChannel19VoiceActive(),
            exemptFromStandaloneCue = exemptFromStandaloneCue,
            onComplete = onComplete
        )
    }

    private fun speak(
        message: String,
        queueFlush: Boolean,
        isAlertSpeech: Boolean,
        bypassMute: Boolean = false,
        allowDucking: Boolean = isAlertSpeech,
        isChannel19Prompt: Boolean = isAlertSpeech && isChannel19VoiceActive(),
        radarBand: RadarBand? = null,
        exemptFromStandaloneCue: Boolean = false,
        onComplete: (() -> Unit)? = null
    ) {
        val clean = message.trim()
        if (clean.isEmpty()) {
            onComplete?.invoke()
            maybeAbandonFocusIfIdle()
            return
        }
        val effectiveExemptFromStandaloneCue = exemptFromStandaloneCue ||
            (radarBand != null && com.example.heatmap.AutoMuteIntelligenceEngine.isRadarBandProtected(radarBand))
        val settings = RadarAppState.settings.value
        val runtimeTheme = RuntimeThemeResolver.current()
        val hasActiveThemeCues = isAlertSpeech &&
            !isChannel19Prompt &&
            !runtimeTheme.isBanditOverride &&
            runtimeTheme.isCustomOrNonDefaultActive &&
            runtimeTheme.themeAudioCuesEnabled && (
                runtimeTheme.spec.audio.preCueFile != null ||
                    (runtimeTheme.spec.audio.preCuePreset != ThemeAudioCuePreset.NONE &&
                        runtimeTheme.spec.audio.preCuePreset.supportsPreCue) ||
                    runtimeTheme.spec.audio.postCueFile != null ||
                    runtimeTheme.spec.audio.postCuePreset != ThemeAudioCuePreset.NONE
                )
        if (!settings.ttsEnabled && !hasActiveThemeCues) {
            onComplete?.invoke()
            maybeAbandonFocusIfIdle()
            return
        }
        if (!bypassMute) {
            val globallyMuted = isGlobalAudioMuted()
            val alertMuted = isAlertSpeech && (
                RadarAppState.isInstantMuteActive() ||
                    isStandaloneLockoutZoneMuted(radarBand, effectiveExemptFromStandaloneCue)
                )
            if (globallyMuted || alertMuted) {
                onComplete?.invoke()
                maybeAbandonFocusIfIdle()
                return
            }
        }

        val playRogerBeep = isChannel19Prompt && isCbRogerBeepActive()
        if (playRogerBeep) {
            val lease = beginCueLease(shouldRequestAudioDucking(settings, isThreatAlertSpeech = allowDucking))
            AlertToneSynthesizer.playPatternAsync(
                pattern = AlertTonePattern.CB_ROGER_BEEP,
                audioAttributes = navAudioAttributes,
                signalBars = 5
            ) {
                if (lease.cancelled.get()) {
                    onComplete?.invoke()
                    releaseCueLease(lease)
                    return@playPatternAsync
                }
                val latestSettings = RadarAppState.settings.value
                val mutedAfterBeep = !bypassMute && (
                    isGlobalAudioMuted() ||
                        (isAlertSpeech && (
                            RadarAppState.isInstantMuteActive() ||
                                isStandaloneLockoutZoneMuted(radarBand, effectiveExemptFromStandaloneCue)
                            ))
                    )
                if (!latestSettings.ttsEnabled || mutedAfterBeep) {
                    onComplete?.invoke()
                } else {
                    enqueueOrDispatchSpeech(
                        clean = clean,
                        queueFlush = queueFlush,
                        isAlertSpeech = isAlertSpeech,
                        bypassMute = bypassMute,
                        allowDucking = allowDucking,
                        radarBand = radarBand,
                        exemptFromStandaloneCue = effectiveExemptFromStandaloneCue,
                        onComplete = onComplete
                    )
                }
                releaseCueLease(lease)
            }
            return
        }

        // Ephemeral Universal Theme Engine pre-cue / post-cue & use_system_voice handling
        // (strictly beneath Bandit Mode precedence and strictly gated by mute/lockout/suppression checks above)
        if (isAlertSpeech && !isChannel19Prompt && !runtimeTheme.isBanditOverride && runtimeTheme.isCustomOrNonDefaultActive) {
            val audioSpec = runtimeTheme.spec.audio
            val cuesEnabled = runtimeTheme.themeAudioCuesEnabled
            val hasPreCue = cuesEnabled && (
                audioSpec.preCueFile != null ||
                    (audioSpec.preCuePreset != ThemeAudioCuePreset.NONE && audioSpec.preCuePreset.supportsPreCue)
                )
            val hasPostCue = cuesEnabled && (
                audioSpec.postCueFile != null ||
                    audioSpec.postCuePreset != ThemeAudioCuePreset.NONE
                )
            val useSystemVoice = settings.ttsEnabled && (
                if (runtimeTheme.themeVoicePromptsEnabled) {
                    audioSpec.ttsTemplates.useSystemVoice
                } else {
                    true
                }
                )

            val postCueCompletion: (() -> Unit)? = if (hasPostCue) {
                {
                    val mutedBeforePost = !bypassMute && (
                        isGlobalAudioMuted() ||
                            RadarAppState.isInstantMuteActive() ||
                            isStandaloneLockoutZoneMuted(radarBand, effectiveExemptFromStandaloneCue)
                        )
                    if (mutedBeforePost) {
                        onComplete?.invoke()
                        maybeAbandonFocusIfIdle()
                    } else {
                        val postLease = beginCueLease(
                            shouldRequestAudioDucking(
                                RadarAppState.settings.value,
                                isThreatAlertSpeech = allowDucking
                            )
                        )
                        AlertToneSynthesizer.playThemeCueAsync(
                            context = appContext,
                            themeId = runtimeTheme.spec.id,
                            preset = audioSpec.postCuePreset,
                            customAssetRelativePath = audioSpec.postCueFile,
                            isPreCue = false,
                            audioAttributes = navAudioAttributes
                        ) {
                            onComplete?.invoke()
                            releaseCueLease(postLease)
                        }
                    }
                }
            } else {
                onComplete
            }

            if (!useSystemVoice) {
                if (hasPreCue) {
                    val preLease = beginCueLease(shouldRequestAudioDucking(settings, isThreatAlertSpeech = allowDucking))
                    AlertToneSynthesizer.playThemeCueAsync(
                        context = appContext,
                        themeId = runtimeTheme.spec.id,
                        preset = audioSpec.preCuePreset,
                        customAssetRelativePath = audioSpec.preCueFile,
                        isPreCue = true,
                        audioAttributes = navAudioAttributes
                    ) {
                        if (!preLease.cancelled.get()) {
                            postCueCompletion?.invoke()
                        } else {
                            onComplete?.invoke()
                        }
                        releaseCueLease(preLease)
                    }
                } else if (postCueCompletion != null) {
                    postCueCompletion.invoke()
                } else {
                    maybeAbandonFocusIfIdle()
                }
                return
            }

            if (hasPreCue) {
                val preLease = beginCueLease(shouldRequestAudioDucking(settings, isThreatAlertSpeech = allowDucking))
                AlertToneSynthesizer.playThemeCueAsync(
                    context = appContext,
                    themeId = runtimeTheme.spec.id,
                    preset = audioSpec.preCuePreset,
                    customAssetRelativePath = audioSpec.preCueFile,
                    isPreCue = true,
                    audioAttributes = navAudioAttributes
                ) {
                    if (preLease.cancelled.get()) {
                        onComplete?.invoke()
                        releaseCueLease(preLease)
                        return@playThemeCueAsync
                    }
                    val latestSettings = RadarAppState.settings.value
                    val mutedAfterCue = !bypassMute && (
                        isGlobalAudioMuted() ||
                            RadarAppState.isInstantMuteActive() ||
                            isStandaloneLockoutZoneMuted(radarBand, effectiveExemptFromStandaloneCue)
                        )
                    if (!latestSettings.ttsEnabled || mutedAfterCue) {
                        onComplete?.invoke()
                    } else {
                        enqueueOrDispatchSpeech(
                            clean = clean,
                            queueFlush = queueFlush,
                            isAlertSpeech = isAlertSpeech,
                            bypassMute = bypassMute,
                            allowDucking = allowDucking,
                            radarBand = radarBand,
                            exemptFromStandaloneCue = effectiveExemptFromStandaloneCue,
                            onComplete = postCueCompletion,
                            onCancel = onComplete
                        )
                    }
                    releaseCueLease(preLease)
                }
                return
            }

            enqueueOrDispatchSpeech(
                clean = clean,
                queueFlush = queueFlush,
                isAlertSpeech = isAlertSpeech,
                bypassMute = bypassMute,
                allowDucking = allowDucking,
                radarBand = radarBand,
                exemptFromStandaloneCue = effectiveExemptFromStandaloneCue,
                onComplete = postCueCompletion,
                onCancel = onComplete
            )
            return
        }

        enqueueOrDispatchSpeech(
            clean = clean,
            queueFlush = queueFlush,
            isAlertSpeech = isAlertSpeech,
            bypassMute = bypassMute,
            allowDucking = allowDucking,
            radarBand = radarBand,
            exemptFromStandaloneCue = effectiveExemptFromStandaloneCue,
            onComplete = onComplete
        )
    }

    private fun enqueueOrDispatchSpeech(
        clean: String,
        queueFlush: Boolean,
        isAlertSpeech: Boolean,
        bypassMute: Boolean,
        allowDucking: Boolean,
        radarBand: RadarBand? = null,
        exemptFromStandaloneCue: Boolean = false,
        onComplete: (() -> Unit)?,
        onCancel: (() -> Unit)? = onComplete
    ) {
        val settings = RadarAppState.settings.value
        if (!ttsReady) {
            var droppedDueToOverflow = false
            synchronized(pendingQueue) {
                if (queueFlush) {
                    val dropped = pendingQueue.toList()
                    pendingQueue.clear()
                    dropped.forEach { it.onCancel?.invoke() }
                }
                if (pendingQueue.size < 4) {
                    pendingQueue.addLast(
                        PendingSpeech(
                            message = clean,
                            queueFlush = queueFlush,
                            isAlertSpeech = isAlertSpeech,
                            bypassMute = bypassMute,
                            allowDucking = allowDucking,
                            radarBand = radarBand,
                            exemptFromStandaloneCue = exemptFromStandaloneCue,
                            onComplete = onComplete,
                            onCancel = onCancel
                        )
                    )
                } else {
                    droppedDueToOverflow = true
                }
            }
            if (droppedDueToOverflow) {
                onCancel?.invoke()
                maybeAbandonFocusIfIdle()
            }
            return
        }

        val duckAudio = shouldRequestAudioDucking(settings, isThreatAlertSpeech = allowDucking)
        dispatchUtterance(clean, queueFlush, duckAudio, onComplete, onCancel)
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
                    (item.isAlertSpeech && (
                        RadarAppState.isInstantMuteActive() ||
                            isStandaloneLockoutZoneMuted(item.radarBand, item.exemptFromStandaloneCue)
                        ))
                )
            if (settings.ttsEnabled && !mutedNow) {
                dispatchedAny = true
                val duckAudio = shouldRequestAudioDucking(settings, isThreatAlertSpeech = item.allowDucking)
                dispatchUtterance(item.message, item.queueFlush, duckAudio, item.onComplete, item.onCancel)
            } else {
                item.onCancel?.invoke()
            }
        }
        if (!dispatchedAny) {
            maybeAbandonFocusIfIdle()
        }
    }

    private fun dispatchUtterance(
        message: String,
        queueFlush: Boolean,
        duckAudio: Boolean,
        onComplete: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = onComplete
    ) {
        val chunks = buildSpeechChunksForKaPronunciation(message)
        if (chunks.isEmpty()) {
            onComplete?.invoke()
            maybeAbandonFocusIfIdle()
            return
        }
        if (duckAudio) {
            requestTransientDucking(true)
        }
        if (queueFlush) {
            activeUtteranceIds.clear()
            val staleCallbacks = utteranceCallbacks.values.toList()
            utteranceCallbacks.clear()
            staleCallbacks.forEach { runCatching { it.onCancel() } }
        }
        val baseId = "radar_hud_${System.nanoTime()}"
        val lastIdx = chunks.lastIndex
        chunks.forEachIndexed { idx, chunk ->
            val utteranceId = "${baseId}_$idx"
            val mode = if (idx == 0 && queueFlush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            activeUtteranceIds.add(utteranceId)
            if (idx == lastIdx && (onComplete != null || onCancel != null)) {
                utteranceCallbacks[utteranceId] = UtteranceCompletion(
                    onDone = { onComplete?.invoke() },
                    onCancel = { onCancel?.invoke() }
                )
            }
            val result = when (chunk) {
                is TtsSpeechChunk.Speak -> tts?.speak(chunk.text, mode, Bundle.EMPTY, utteranceId)
                is TtsSpeechChunk.Pause -> tts?.playSilentUtterance(chunk.durationMs, mode, utteranceId)
            }
            if (result != TextToSpeech.SUCCESS) {
                finishUtterance(
                    utteranceId,
                    interrupted = shouldDispatchUtteranceOnCancel(interrupted = false, ttsDispatchFailed = true)
                )
            }
        }
    }

    private fun finishUtterance(utteranceId: String?, interrupted: Boolean = false) {
        if (utteranceId != null) {
            activeUtteranceIds.remove(utteranceId)
            val completion = utteranceCallbacks.remove(utteranceId)
            if (completion != null) {
                if (interrupted) {
                    runCatching { completion.onCancel() }
                } else {
                    runCatching { completion.onDone() }
                }
            }
        }
        maybeAbandonFocusIfIdle()
    }

    private fun maybeAbandonFocusIfIdle() {
        if (!isAnyPlaybackActive()) {
            abandonFocus()
        }
    }

    private fun abandonFocus() {
        cancelFocusWatchdog()
        if (hasAudioFocus.compareAndSet(true, false)) {
            runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        }
    }

    internal val activeUtteranceCountForTest: Int get() = activeUtteranceIds.size
    internal val hasAudioFocusForTest: Boolean get() = hasAudioFocus.get()
    internal val activeCueLeaseCountForTest: Int get() = activeCueLeases.size
    internal val geigerEpisodeLeaseActiveForTest: Boolean
        get() = synchronized(geigerEpisodeLeaseLock) {
            geigerEpisodeLease?.let { !it.cancelled.get() && !it.released.get() } == true
        }
    internal val sabreCacheSizeForTest: Int get() = announcedSabreIds.size
    internal val radarCacheSizeForTest: Int get() = announcedRadarKeys.size

    internal fun simulateUtteranceStartedForTest(utteranceId: String) {
        hasAudioFocus.set(true)
        activeUtteranceIds.add(utteranceId)
        armFocusWatchdog()
    }

    internal fun simulateUtteranceStoppedForTest(utteranceId: String) {
        finishUtterance(utteranceId, interrupted = false)
    }

    internal fun simulateUtteranceErrorForTest(utteranceId: String) {
        finishUtterance(
            utteranceId,
            interrupted = shouldDispatchUtteranceOnCancel(interrupted = false, ttsErrorCallback = true)
        )
    }

    fun shutdown() {
        synchronized(pendingQueue) {
            pendingQueue.forEach { it.onCancel?.invoke() }
            pendingQueue.clear()
        }
        cancelAllCueLeases()
        AlertToneSynthesizer.stopActiveTone()
        activeUtteranceIds.clear()
        val callbacks = utteranceCallbacks.values.toList()
        utteranceCallbacks.clear()
        callbacks.forEach { runCatching { it.onCancel() } }
        abandonFocus()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ttsReady = false
    }
}
