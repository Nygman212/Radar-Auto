package com.example.phone

import android.app.Application
import android.util.Log
import com.example.ai.MissingGeminiApiKeyException
import com.example.ai.RadarAiRepository
import com.example.ai.formatAiErrorMessage
import com.example.db.AlertDatabaseRepository
import com.example.service.UnidenThreatSummaryService
import com.example.state.AlertEncounter
import com.example.state.RadarAppState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val AI_DELEGATE_TAG = "RadarHudAiVM"

/**
 * Cohesive delegate owning direct Gemini REST drive briefs, Co-Pilot chat,
 * R8 threat summaries, and AI encounter classification for [RadarHudViewModel].
 */
internal class AiCopilotDelegate(
    private val application: Application,
    private val scope: CoroutineScope,
    private val alertDbRepository: AlertDatabaseRepository,
    private val alertEncountersProvider: () -> List<AlertEncounter>
) {
    private val _aiBriefState = MutableStateFlow<AiBriefUiState>(AiBriefUiState.Idle)
    val aiBriefState: StateFlow<AiBriefUiState> = _aiBriefState.asStateFlow()

    private val _copilotState = MutableStateFlow<CopilotUiState>(CopilotUiState.Idle)
    val copilotState: StateFlow<CopilotUiState> = _copilotState.asStateFlow()

    private val _copilotHistory = MutableStateFlow<List<CopilotExchange>>(emptyList())
    val copilotHistory: StateFlow<List<CopilotExchange>> = _copilotHistory.asStateFlow()

    fun generateAiDriveBrief() {
        scope.launch {
            _aiBriefState.value = AiBriefUiState.Loading
            try {
                val brief = withTimeout(60_000L) {
                    RadarAiRepository.generateDriveBrief(
                        speedMph = RadarAppState.currentSpeedMph.value,
                        destination = RadarAppState.activeDestination.value,
                        filterMode = RadarAppState.filterMode.value,
                        unidenState = RadarAppState.unidenConnectionState.value,
                        activeRadar = RadarAppState.activeRadarAlert.value,
                        alertsAhead = RadarAppState.filteredSabreAlerts.value,
                        context = application,
                        activeBogeys = RadarAppState.activeTrackedBogeys.value,
                        activeThreatUiState = RadarAppState.activeThreatUiState.value,
                        rfSuppressionReason = RadarAppState.activeAlertSuppressionReason.value
                    )
                }
                _aiBriefState.value = AiBriefUiState.Success(brief)
            } catch (e: MissingGeminiApiKeyException) {
                _aiBriefState.value = AiBriefUiState.Error(
                    formatAiErrorMessage(e, MissingGeminiApiKeyException.DEFAULT_MESSAGE)
                )
            } catch (e: TimeoutCancellationException) {
                Log.e(AI_DELEGATE_TAG, "AI drive brief timed out", e)
                _aiBriefState.value = AiBriefUiState.Error(
                    "Drive briefing timed out after 60 seconds. Please try again."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(AI_DELEGATE_TAG, "Gemini drive brief failed", e)
                _aiBriefState.value = AiBriefUiState.Error(
                    formatAiErrorMessage(e, "Unable to generate drive briefing.")
                )
            }
        }
    }

    fun requestR8ThreatSummary(speakResult: Boolean = true) {
        UnidenThreatSummaryService.requestSummary(
            context = application,
            speakResult = speakResult,
            autoTriggered = false
        )
    }

    fun askCopilot(question: String) {
        val trimmed = question.trim()
        if (trimmed.isBlank()) return

        scope.launch {
            _copilotState.value = CopilotUiState.Loading
            val accumulated = StringBuilder()
            try {
                withTimeout(60_000L) {
                    RadarAiRepository.streamCopilotAnswer(
                        userQuestion = trimmed,
                        speedMph = RadarAppState.currentSpeedMph.value,
                        destination = RadarAppState.activeDestination.value,
                        filterMode = RadarAppState.filterMode.value,
                        unidenState = RadarAppState.unidenConnectionState.value,
                        activeRadar = RadarAppState.activeRadarAlert.value,
                        alertsAhead = RadarAppState.filteredSabreAlerts.value,
                        context = application,
                        activeBogeys = RadarAppState.activeTrackedBogeys.value,
                        activeThreatUiState = RadarAppState.activeThreatUiState.value,
                        rfSuppressionReason = RadarAppState.activeAlertSuppressionReason.value
                    ).collect { chunk ->
                        accumulated.append(chunk)
                        _copilotState.value = CopilotUiState.Streaming(accumulated.toString())
                    }
                }
                val finalAnswer = accumulated.toString().trim()
                if (finalAnswer.isNotEmpty()) {
                    _copilotState.value = CopilotUiState.Success(finalAnswer)
                    _copilotHistory.value = listOf(
                        CopilotExchange(question = trimmed, answer = finalAnswer)
                    ) + _copilotHistory.value.take(11)
                } else {
                    _copilotState.value = CopilotUiState.Error("Gemini returned an empty response.")
                }
            } catch (e: MissingGeminiApiKeyException) {
                _copilotState.value = CopilotUiState.Error(
                    formatAiErrorMessage(e, MissingGeminiApiKeyException.DEFAULT_MESSAGE)
                )
            } catch (e: TimeoutCancellationException) {
                Log.e(AI_DELEGATE_TAG, "Co-Pilot request timed out", e)
                _copilotState.value = CopilotUiState.Error(
                    "Co-Pilot timed out after 60 seconds. Please try again."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(AI_DELEGATE_TAG, "Co-Pilot request failed", e)
                _copilotState.value = CopilotUiState.Error(
                    formatAiErrorMessage(e, "Co-Pilot request failed.")
                )
            }
        }
    }

    fun tagEncountersWithAi() {
        if (RadarAppState.serviceRunning.value) {
            RadarAppState.requestAiTagEncounters()
            return
        }
        val all = alertEncountersProvider()
        val targets = all.filter { !it.aiTagged }.ifEmpty { all.take(8) }
        if (targets.isEmpty()) return
        scope.launch {
            RadarAppState.setTaggingEncounters(true)
            try {
                val results = withTimeout(45_000L) {
                    RadarAiRepository.classifyAlertEncounters(
                        encounters = targets,
                        allHistoricalEncounters = all,
                        context = application
                    )
                }
                val map = results.associateBy { it.encounterId }
                val updated = targets.mapNotNull { enc ->
                    val r = map[enc.id] ?: return@mapNotNull null
                    enc.copy(
                        tags = r.tags,
                        aiConfidence = r.confidence,
                        aiExplanation = r.explanation,
                        aiTagged = true
                    )
                }
                if (updated.isNotEmpty()) {
                    alertDbRepository.updateRadarEncounters(updated)
                    RadarAppState.appendLog("AI TAG", "Tagged ${updated.size} encounter(s) with Gemini")
                }
            } catch (e: Exception) {
                RadarAppState.appendLog("AI TAG", formatAiErrorMessage(e, "AI class tagging failed"), isWarning = true)
            } finally {
                RadarAppState.setTaggingEncounters(false)
            }
        }
    }
}
