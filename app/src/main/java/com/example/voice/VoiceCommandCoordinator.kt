package com.example.voice

import android.content.Context
import android.util.Log
import com.example.ai.RadarAiRepository
import com.example.audio.AlertAudioManager
import com.example.service.DestinationSuggestion
import com.example.service.PlacesAutocompleteRepository
import com.example.service.UnidenThreatSummaryService
import com.example.state.DriverMode
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RouteDestination
import com.example.theme.CockpitThemeRepository
import com.example.theme.CockpitThemeSpec
import com.example.theme.CockpitThemeState
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Shared hands-free SpeechRecognizer command coordinator bridging Android Auto head-unit
 * actions, RadarForegroundService, Google Places nearest-destination routing, and Gemini Co-Pilot.
 */
class VoiceCommandCoordinator(
    context: Context,
    private val scope: CoroutineScope,
    private val audioManager: AlertAudioManager
) {
    private val appContext = context.applicationContext
    private val placesRepo = PlacesAutocompleteRepository(appContext)

    companion object {
        @Volatile
        var onAiBriefUiRequested: (() -> Unit)? = null

        @Volatile
        var onCopilotUiRequested: ((String) -> Unit)? = null

        /**
         * Pure-JVM guard verifying that [intent] bypasses the AI Co-Pilot trivia fallback.
         */
        internal fun shouldBypassCopilotFallback(intent: VoiceIntent): Boolean =
            intent !is VoiceIntent.AskCopilot

        /**
         * Pure-JVM selector choosing the top relevance match for explicit
         * [VoiceIntent.NavigateToDestination] queries.
         */
        internal fun selectPrimaryDestinationSuggestion(
            suggestions: List<DestinationSuggestion>
        ): DestinationSuggestion? = suggestions.firstOrNull()

        /**
         * Pure-JVM native Android Auto / RadarHUD routing handoff dispatching [destination]
         * directly to [onStartNavigation] ([RadarAppState.startNavigation] ->
         * `RadarCommand.NavigateToDestination`) without falling back to AI trivia.
         */
        internal fun handOffToNativeAutoNavigation(
            destination: RouteDestination,
            onStartNavigation: (RouteDestination) -> Unit = RadarAppState::startNavigation
        ): String {
            onStartNavigation(destination)
            return "Routing to ${destination.name}"
        }

        private val LEADING_THE_REGEX = Regex("^the\\s+", RegexOption.IGNORE_CASE)
        private val TRAILING_THEME_TOKEN_REGEX = Regex("\\s+theme$", RegexOption.IGNORE_CASE)
        private val NON_ALNUM_THEME_REGEX = Regex("[^a-z0-9]+")

        private fun normalizeThemeKey(raw: String): String =
            raw.lowercase(Locale.US).replace(NON_ALNUM_THEME_REGEX, " ").trim()

        private fun collapseThemeKey(raw: String): String =
            raw.lowercase(Locale.US).replace(NON_ALNUM_THEME_REGEX, "")

        /**
         * Pure-JVM catalog theme resolver matching [query] strictly against
         * `themeState.catalogThemesFor(driverMode)` so Enthusiast-only themes stay gated
         * to [DriverMode.ENTHUSIAST] and uncataloged names never resolve.
         */
        internal fun resolveSpoilerFreeCatalogTheme(
            query: String,
            driverMode: DriverMode,
            themeState: CockpitThemeState
        ): CockpitThemeSpec? {
            var cleaned = VoiceCommandParser.normalizeTypographicApostrophes(query)
                .trim()
                .trim('"', '\'', '.', ',', '!', '?', ';', ':', '-')
                .replace(Regex("\\s+"), " ")
                .trim()
            cleaned = cleaned.replace(LEADING_THE_REGEX, "").trim()
            while (TRAILING_THEME_TOKEN_REGEX.containsMatchIn(cleaned)) {
                cleaned = cleaned.replace(TRAILING_THEME_TOKEN_REGEX, "")
                    .trim('"', '\'', '.', ',', '!', '?', ';', ':', '-')
                    .trim()
            }
            if (cleaned.isEmpty()) return null

            val candidates = themeState.catalogThemesFor(driverMode)
            if (candidates.isEmpty()) return null

            candidates.firstOrNull { it.id.equals(cleaned, ignoreCase = true) }?.let { return it }

            val normalizedQuery = normalizeThemeKey(cleaned)
            if (normalizedQuery.isEmpty()) return null

            candidates.firstOrNull { normalizeThemeKey(it.name) == normalizedQuery }?.let { return it }

            candidates.firstOrNull { candidate ->
                normalizeThemeKey(candidate.id) == normalizedQuery ||
                    (candidate.id.contains('.') &&
                        normalizeThemeKey(candidate.id.substringAfter('.')) == normalizedQuery)
            }?.let { return it }

            val collapsedQuery = collapseThemeKey(cleaned)
            if (collapsedQuery.isEmpty()) return null

            return candidates.firstOrNull { candidate ->
                collapseThemeKey(candidate.name) == collapsedQuery ||
                    collapseThemeKey(candidate.id) == collapsedQuery ||
                    (candidate.id.contains('.') &&
                        collapseThemeKey(candidate.id.substringAfter('.')) == collapsedQuery)
            }
        }
    }

    private val voiceManager = VoiceCommandManager(appContext) { transcript ->
        handleTranscript(transcript)
    }

    init {
        scope.launch {
            voiceManager.state.collectLatest { state ->
                RadarAppState.updateVoiceState(state)
            }
        }
    }

    fun startListening() {
        voiceManager.startListening()
    }

    fun stopListening() {
        voiceManager.stopListening()
    }

    fun handleTranscript(transcript: String) {
        val cleaned = transcript.trim()
        if (cleaned.isBlank()) return

        RadarAppState.appendLog("VOICE", "Heard: \"$cleaned\"")
        when (val intent = VoiceCommandParser.parse(cleaned)) {
            VoiceIntent.MuteRadar -> {
                audioManager.silenceRadarSpeech()
                RadarAppState.activateQuickBogeyMute(durationMs = RadarAppState.MAX_MUTE_DURATION_MS)
                val feedback = "MUTED 30s"
                voiceManager.reportFeedback(cleaned, feedback)
                audioManager.playMuteConfirmationChirp()
            }

            VoiceIntent.UnmuteRadar -> {
                RadarAppState.unmuteFromQuickHook()
                val feedback = "Unmuted"
                voiceManager.reportFeedback(cleaned, feedback)
                audioManager.speakVoiceCommandFeedback(feedback)
            }

            VoiceIntent.UserMark -> {
                val caps = RadarAppState.activeDetectorCapabilities.value
                val isConnected = RadarAppState.unidenConnectionState.value is com.example.state.UnidenConnectionState.Connected
                if (!caps.supportsUserMark) {
                    val feedback = "User mark is not supported on this radar detector"
                    voiceManager.reportFeedback(cleaned, feedback)
                    audioManager.speak(feedback, queueFlush = true)
                } else {
                    RadarAppState.sendR8UserMark()
                    val label = if (isConnected) caps.shortName.ifBlank { "radar detector" } else "radar detector"
                    val feedback = "User mark command sent to $label"
                    voiceManager.reportFeedback(cleaned, feedback)
                    audioManager.speak(feedback, queueFlush = true)
                }
            }

            VoiceIntent.LockoutAlert -> {
                val active = RadarAppState.activeRadarAlert.value
                val loc = RadarAppState.currentLocation.value
                when {
                    active == null || loc == null -> {
                        val feedback = "No lockable signal active"
                        voiceManager.reportFeedback(cleaned, feedback)
                        audioManager.speakVoiceCommandFeedback(feedback)
                    }
                    active.band == RadarBand.K || active.band == RadarBand.X || active.band == RadarBand.MRCD -> {
                        RadarAppState.requestLockoutActiveAlert()
                        val feedback = "Signal locked out"
                        voiceManager.reportFeedback(cleaned, feedback)
                        audioManager.speakVoiceCommandFeedback(feedback)
                    }
                    active.band == RadarBand.KA || active.band == RadarBand.LASER -> {
                        val feedback = "Cannot lock out ${active.band.displayName}"
                        voiceManager.reportFeedback(cleaned, feedback)
                        audioManager.speakVoiceCommandFeedback(feedback)
                    }
                    else -> {
                        val feedback = "No lockable signal active"
                        voiceManager.reportFeedback(cleaned, feedback)
                        audioManager.speakVoiceCommandFeedback(feedback)
                    }
                }
            }

            VoiceIntent.ConfirmAlert -> {
                val nearest = RadarAppState.filteredSabreAlerts.value.firstOrNull()
                if (nearest != null) {
                    RadarAppState.submitCrowdVote(nearest.id, com.example.state.CrowdVoteType.CONFIRM)
                    val feedback = "Confirmed ${nearest.label} still present"
                    voiceManager.reportFeedback(cleaned, feedback)
                    audioManager.speak(feedback, queueFlush = true)
                } else {
                    val feedback = "No ahead alert to confirm"
                    voiceManager.reportFeedback(cleaned, feedback)
                    audioManager.speak(feedback, queueFlush = true)
                }
            }

            VoiceIntent.DismissAlert -> {
                val nearest = RadarAppState.filteredSabreAlerts.value.firstOrNull()
                if (nearest != null) {
                    RadarAppState.submitCrowdVote(nearest.id, com.example.state.CrowdVoteType.NOT_THERE)
                    val feedback = "Marked ${nearest.label} as cleared"
                    voiceManager.reportFeedback(cleaned, feedback)
                    audioManager.speak(feedback, queueFlush = true)
                } else {
                    val feedback = "No ahead alert to dismiss"
                    voiceManager.reportFeedback(cleaned, feedback)
                    audioManager.speak(feedback, queueFlush = true)
                }
            }

            VoiceIntent.ReportPoliceTrap -> {
                RadarAppState.reportCrowdTrap(com.example.state.SabreAlertType.POLICE)
                val feedback = "Police trap report logged at current location"
                voiceManager.reportFeedback(cleaned, feedback)
                audioManager.speak(feedback, queueFlush = true)
            }

            VoiceIntent.StopNavigation -> {
                RadarAppState.stopNavigation()
                val feedback = "Navigation guidance stopped"
                voiceManager.reportFeedback(cleaned, feedback)
                audioManager.speak(feedback, queueFlush = true)
            }

            VoiceIntent.SaveTrip -> {
                RadarAppState.saveAndResetTrip()
                val feedback = "Current driving trip saved to history"
                voiceManager.reportFeedback(cleaned, feedback)
                audioManager.speak(feedback, queueFlush = true)
            }

            VoiceIntent.AlertRecap -> {
                val nowMs = System.currentTimeMillis()
                val recap = AlertRecapFormatter.buildRecap(
                    events = RadarAppState.snapshotRecentAlertRecapEvents(nowMs),
                    nowMs = nowMs
                )
                voiceManager.reportFeedback(cleaned, recap)
                audioManager.speakPreemptibleRecap(recap)
            }

            is VoiceIntent.SwitchCockpitTheme -> {
                val driverMode = RadarAppState.driverMode.value
                val themeState = RadarAppState.cockpitThemeState.value
                val matched = resolveSpoilerFreeCatalogTheme(
                    query = intent.themeQuery,
                    driverMode = driverMode,
                    themeState = themeState
                )
                if (matched != null) {
                    RadarAppState.updateCockpitThemeState(
                        themeState.copy(activeThemeId = matched.id)
                    )
                    val expectedVersion = RadarAppState.currentCockpitThemeMutationVersion()
                    scope.launch {
                        CockpitThemeRepository(appContext).selectTheme(
                            matched.id,
                            expectedMutationVersion = expectedVersion
                        )
                    }
                    val feedback = "Switched theme to ${matched.name}."
                    voiceManager.reportFeedback(cleaned, feedback)
                    audioManager.speakVoiceCommandFeedback(feedback)
                } else {
                    val availableNames = themeState.catalogThemesFor(driverMode)
                        .joinToString(", ") { it.name }
                        .ifBlank { CockpitThemeSpec.DEFAULT.name }
                    val feedback = "Theme ${intent.themeQuery} unavailable. Available themes: $availableNames."
                    voiceManager.reportFeedback(cleaned, feedback)
                    audioManager.speakVoiceCommandFeedback(feedback)
                }
            }

            VoiceIntent.VoiceCommandsHelp -> {
                val helpPrompt = AlertRecapFormatter.buildVoiceHelpPrompt(
                    RadarAppState.driverMode.value
                )
                voiceManager.reportFeedback(cleaned, helpPrompt)
                audioManager.speakPreemptibleRecap(helpPrompt)
            }

            VoiceIntent.AiDriveBrief -> {
                val uiHook = onAiBriefUiRequested
                if (uiHook != null) {
                    uiHook.invoke()
                    voiceManager.reportFeedback(cleaned, "Generating live AI Drive Brief")
                } else {
                    speakAiDriveBriefStandalone(cleaned)
                }
            }

            VoiceIntent.SummarizeR8Threat -> {
                UnidenThreatSummaryService.requestSummary(
                    context = appContext,
                    speakResult = true,
                    autoTriggered = false
                )
                voiceManager.reportFeedback(cleaned, "Summarizing radar telemetry")
            }

            is VoiceIntent.NavigateToDestination -> {
                navigateToDestination(cleaned, intent.destination)
            }

            is VoiceIntent.FindNearest -> {
                findAndNavigateNearest(cleaned, intent.query)
            }

            is VoiceIntent.AskCopilot -> {
                val uiHook = onCopilotUiRequested
                if (uiHook != null) {
                    uiHook.invoke(intent.question)
                    voiceManager.reportFeedback(cleaned, "Sent to RadarHUD Co-Pilot")
                } else {
                    askCopilotStandalone(cleaned, intent.question)
                }
            }
        }
    }

    private fun navigateToDestination(transcript: String, destinationQuery: String) {
        val targetQuery = destinationQuery.trim()
        if (targetQuery.isBlank()) {
            voiceManager.reportError("No destination specified")
            audioManager.speak("No destination specified", queueFlush = true)
            return
        }
        scope.launch {
            placesRepo.findAutocompleteSuggestions(
                query = targetQuery,
                originLocation = RadarAppState.currentLocation.value
            ).onSuccess { suggestions ->
                val primary = selectPrimaryDestinationSuggestion(suggestions)
                if (primary == null) {
                    voiceManager.reportError("No matches found for \"$targetQuery\"")
                    audioManager.speak("Destination $targetQuery not found", queueFlush = true)
                    return@onSuccess
                }
                placesRepo.resolvePlaceDestination(
                    placeId = primary.placeId,
                    fallbackName = primary.primaryText,
                    fallbackAddress = primary.secondaryText,
                    lat = primary.lat,
                    lng = primary.lng
                ).onSuccess { dest ->
                    val feedback = handOffToNativeAutoNavigation(dest)
                    voiceManager.reportFeedback(transcript, feedback)
                    audioManager.speak(feedback, queueFlush = true)
                }.onFailure { err ->
                    val msg = err.localizedMessage ?: "Could not load place details"
                    voiceManager.reportError(msg)
                    audioManager.speak("Unable to load destination details", queueFlush = true)
                }
            }.onFailure { err ->
                voiceManager.reportError(err.localizedMessage ?: "Voice destination lookup failed")
                audioManager.speak("Destination search failed", queueFlush = true)
            }
        }
    }

    private fun findAndNavigateNearest(transcript: String, query: String) {
        scope.launch {
            placesRepo.findAutocompleteSuggestions(
                query = query,
                originLocation = RadarAppState.currentLocation.value
            ).onSuccess { suggestions ->
                val nearest = suggestions.minByOrNull { it.distanceMeters ?: Int.MAX_VALUE }
                if (nearest == null) {
                    voiceManager.reportError("No matches found for \"$query\"")
                    audioManager.speak("No nearby $query found", queueFlush = true)
                    return@onSuccess
                }
                placesRepo.resolvePlaceDestination(
                    placeId = nearest.placeId,
                    fallbackName = nearest.primaryText,
                    fallbackAddress = nearest.secondaryText,
                    lat = nearest.lat,
                    lng = nearest.lng
                ).onSuccess { dest ->
                    RadarAppState.startNavigation(dest)
                    val feedback = "Routing to ${dest.name}"
                    voiceManager.reportFeedback(transcript, feedback)
                    audioManager.speak(feedback, queueFlush = true)
                }.onFailure { err ->
                    val msg = err.localizedMessage ?: "Could not load place details"
                    voiceManager.reportError(msg)
                    audioManager.speak("Unable to load destination details", queueFlush = true)
                }
            }.onFailure { err ->
                voiceManager.reportError(err.localizedMessage ?: "Voice place lookup failed")
                audioManager.speak("Place search failed", queueFlush = true)
            }
        }
    }

    private fun speakAiDriveBriefStandalone(transcript: String) {
        scope.launch {
            try {
                val brief = withTimeout(30_000L) {
                    RadarAiRepository.generateDriveBrief(
                        speedMph = RadarAppState.currentSpeedMph.value,
                        destination = RadarAppState.activeDestination.value,
                        filterMode = RadarAppState.filterMode.value,
                        unidenState = RadarAppState.unidenConnectionState.value,
                        activeRadar = RadarAppState.activeRadarAlert.value,
                        alertsAhead = RadarAppState.filteredSabreAlerts.value
                    )
                }
                val spoken = brief.speakableSummary.ifBlank { brief.headline }
                voiceManager.reportFeedback(transcript, spoken)
                audioManager.speak(spoken, queueFlush = true)
            } catch (e: TimeoutCancellationException) {
                Log.w("VoiceCoordinator", "AI Drive Brief timed out", e)
                voiceManager.reportError("AI Drive Brief timed out.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("VoiceCoordinator", "AI Drive Brief failed", e)
                voiceManager.reportError(e.localizedMessage ?: "AI Drive Brief failed.")
            }
        }
    }

    private fun askCopilotStandalone(transcript: String, question: String) {
        scope.launch {
            val answer = StringBuilder()
            try {
                withTimeout(30_000L) {
                    RadarAiRepository.streamCopilotAnswer(
                        userQuestion = question,
                        speedMph = RadarAppState.currentSpeedMph.value,
                        destination = RadarAppState.activeDestination.value,
                        filterMode = RadarAppState.filterMode.value,
                        unidenState = RadarAppState.unidenConnectionState.value,
                        activeRadar = RadarAppState.activeRadarAlert.value,
                        alertsAhead = RadarAppState.filteredSabreAlerts.value
                    ).collect { chunk ->
                        answer.append(chunk)
                    }
                }
                val finalAnswer = answer.toString().trim()
                if (finalAnswer.isNotEmpty()) {
                    voiceManager.reportFeedback(transcript, finalAnswer)
                    audioManager.speak(finalAnswer.take(260), queueFlush = true)
                } else {
                    voiceManager.reportError("No response from Co-Pilot.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.w("VoiceCoordinator", "Co-Pilot voice query timed out", e)
                voiceManager.reportError("Co-Pilot voice query timed out.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("VoiceCoordinator", "Co-Pilot voice query failed", e)
                voiceManager.reportError(e.localizedMessage ?: "Co-Pilot voice query failed.")
            }
        }
    }

    fun destroy() {
        voiceManager.destroy()
    }
}
