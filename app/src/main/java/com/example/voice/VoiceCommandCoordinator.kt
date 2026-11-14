package com.example.voice

import android.content.Context
import android.util.Log
import com.example.ai.RadarAiRepository
import com.example.audio.AlertAudioManager
import com.example.service.UnidenThreatSummaryService
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.google.android.gms.maps.model.LatLng
import com.google.android.libraries.places.api.Places
import com.google.android.libraries.places.api.model.Place
import com.google.android.libraries.places.api.model.RectangularBounds
import com.google.android.libraries.places.api.net.FetchPlaceRequest
import com.google.android.libraries.places.api.net.FindAutocompletePredictionsRequest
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

    companion object {
        @Volatile
        var onAiBriefUiRequested: (() -> Unit)? = null

        @Volatile
        var onCopilotUiRequested: ((String) -> Unit)? = null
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
                RadarAppState.setR8Muted(true)
                val feedback = "Radar detector muted"
                voiceManager.reportFeedback(cleaned, feedback)
                audioManager.speak(feedback, queueFlush = true)
            }

            VoiceIntent.UnmuteRadar -> {
                RadarAppState.setR8Muted(false)
                val feedback = "Radar detector unmuted"
                voiceManager.reportFeedback(cleaned, feedback)
                audioManager.speak(feedback, queueFlush = true)
            }

            VoiceIntent.UserMark -> {
                RadarAppState.sendR8UserMark()
                val feedback = "User mark command sent to R8"
                voiceManager.reportFeedback(cleaned, feedback)
                audioManager.speak(feedback, queueFlush = true)
            }

            VoiceIntent.LockoutAlert -> {
                val active = RadarAppState.activeRadarAlert.value
                val loc = RadarAppState.currentLocation.value
                when {
                    active == null || loc == null -> {
                        val feedback = "Active K or X band alert and GPS fix required to lock out"
                        voiceManager.reportFeedback(cleaned, feedback)
                        audioManager.speak(feedback, queueFlush = true)
                    }
                    !com.example.lockout.LockoutEngine.isEligibleForAutoLockout(active.band) -> {
                        val feedback = "${active.band.displayName} alerts cannot be locked out for safety"
                        voiceManager.reportFeedback(cleaned, feedback)
                        audioManager.speak(feedback, queueFlush = true)
                    }
                    else -> {
                        RadarAppState.requestLockoutActiveAlert()
                        val feedback = "GPS lockout saved for ${active.band.displayName}"
                        voiceManager.reportFeedback(cleaned, feedback)
                        audioManager.speak(feedback, queueFlush = true)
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
                voiceManager.reportFeedback(cleaned, "Summarizing Uniden R8 threat level")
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

    private fun findAndNavigateNearest(transcript: String, query: String) {
        if (!com.example.service.MapsConfig.ensurePlacesInitialized(appContext)) {
            val msg = "Configure MAPS_API_KEY in AI Studio Secrets for voice navigation search."
            voiceManager.reportError(msg)
            audioManager.speak("Maps API key required for place search", queueFlush = true)
            return
        }

        val client = Places.createClient(appContext)
        val reqBuilder = FindAutocompletePredictionsRequest.builder()
            .setQuery(query)

        RadarAppState.currentLocation.value?.let { loc ->
            val origin = LatLng(loc.latitude, loc.longitude)
            reqBuilder.setOrigin(origin)
            val latDelta = 0.15
            val lngDelta = 0.15
            reqBuilder.setLocationBias(
                RectangularBounds.newInstance(
                    LatLng((loc.latitude - latDelta).coerceAtLeast(-89.0), loc.longitude - lngDelta),
                    LatLng((loc.latitude + latDelta).coerceAtMost(89.0), loc.longitude + lngDelta)
                )
            )
        }

        client.findAutocompletePredictions(reqBuilder.build())
            .addOnSuccessListener { response ->
                val predictions = response.autocompletePredictions
                val nearest = predictions.minByOrNull { it.distanceMeters ?: Int.MAX_VALUE }
                if (nearest == null) {
                    voiceManager.reportError("No matches found for \"$query\"")
                    audioManager.speak("No nearby $query found", queueFlush = true)
                    return@addOnSuccessListener
                }

                val fields = listOf(
                    Place.Field.ID,
                    Place.Field.DISPLAY_NAME,
                    Place.Field.FORMATTED_ADDRESS,
                    Place.Field.LOCATION
                )
                client.fetchPlace(FetchPlaceRequest.newInstance(nearest.placeId, fields))
                    .addOnSuccessListener { placeResponse ->
                        val place = placeResponse.place
                        val loc = place.location ?: run {
                            voiceManager.reportError("Location coordinates unavailable for ${nearest.getPrimaryText(null)}")
                            return@addOnSuccessListener
                        }
                        val dest = RouteDestination(
                            placeId = place.id ?: nearest.placeId,
                            name = place.displayName ?: nearest.getPrimaryText(null).toString(),
                            address = place.formattedAddress ?: nearest.getSecondaryText(null).toString(),
                            lat = loc.latitude,
                            lng = loc.longitude
                        )
                        RadarAppState.startNavigation(dest)
                        val feedback = "Routing to ${dest.name}"
                        voiceManager.reportFeedback(transcript, feedback)
                        audioManager.speak(feedback, queueFlush = true)
                    }
                    .addOnFailureListener { err ->
                        val msg = err.localizedMessage ?: "Could not load place details"
                        voiceManager.reportError(msg)
                        audioManager.speak("Unable to load destination details", queueFlush = true)
                    }
            }
            .addOnFailureListener { err ->
                voiceManager.reportError(err.localizedMessage ?: "Voice place lookup failed")
                audioManager.speak("Place search failed", queueFlush = true)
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
