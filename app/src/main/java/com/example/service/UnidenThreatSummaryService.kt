package com.example.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.example.ai.MissingGeminiApiKeyException
import com.example.ai.RadarAiRepository
import com.example.ai.formatAiErrorMessage
import com.example.audio.AlertAudioManager
import com.example.state.AiModelOverrides
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.R8TelemetryRecord
import com.example.state.SettingsStore
import com.example.state.ThreatSummaryStatus
import com.example.state.UnidenAlert
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Android Service that collects active multi-bogey + recent Uniden radar telemetry, sends it
 * directly to the Gemini REST API to generate a natural-language threat-level summary, updates
 * shared cockpit/Auto state, and reads the assessment aloud via Text-to-Speech.
 */
class UnidenThreatSummaryService : Service() {

    companion object {
        private const val TAG = "UnidenThreatService"
        private const val TTS_WAIT_TIMEOUT_MS = 15_000L
        private const val AUTO_SUMMARY_COOLDOWN_MS = 60_000L

        internal fun formatThreatSummaryTimeoutMessage(timeoutMs: Long): String =
            "Threat summary timed out after ${timeoutMs / 1000L} seconds."

        const val ACTION_SUMMARIZE_AND_SPEAK = "com.example.service.ACTION_SUMMARIZE_R8_THREAT"
        const val EXTRA_SPEAK_RESULT = "extra_speak_result"
        const val EXTRA_AUTO_TRIGGERED = "extra_auto_triggered"

        fun requestSummary(
            context: Context,
            speakResult: Boolean = true,
            autoTriggered: Boolean = false
        ) {
            val intent = Intent(context, UnidenThreatSummaryService::class.java).apply {
                action = ACTION_SUMMARIZE_AND_SPEAK
                putExtra(EXTRA_SPEAK_RESULT, speakResult)
                putExtra(EXTRA_AUTO_TRIGGERED, autoTriggered)
            }
            runCatching {
                context.startService(intent)
            }.onFailure { err ->
                Log.w(TAG, "Unable to start UnidenThreatSummaryService: ${err.localizedMessage}")
            }
        }

        fun shouldAutoTrigger(
            alert: UnidenAlert,
            nowMs: Long,
            lastAutoTriggerMs: Long,
            settings: RadarHudSettings
        ): Boolean {
            if (!settings.autoAiR8ThreatSummary || alert.isMuted) return false
            if (lastAutoTriggerMs > 0L && (nowMs - lastAutoTriggerMs) < AUTO_SUMMARY_COOLDOWN_MS) {
                return false
            }
            val highPriorityBand = alert.band == RadarBand.KA ||
                alert.band == RadarBand.LASER ||
                alert.band == RadarBand.MRCD ||
                alert.band == RadarBand.POP
            return highPriorityBand || alert.signalBars >= 4
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeSummaryJob: Job? = null
    private var localAudioManager: AlertAudioManager? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val speakResult = intent?.getBooleanExtra(EXTRA_SPEAK_RESULT, true) ?: true
        val autoTriggered = intent?.getBooleanExtra(EXTRA_AUTO_TRIGGERED, false) ?: false

        if (activeSummaryJob?.isActive == true) {
            return START_NOT_STICKY
        }

        activeSummaryJob = serviceScope.launch {
            try {
                executeThreatSummary(speakResult = speakResult, autoTriggered = autoTriggered)
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun executeThreatSummary(speakResult: Boolean, autoTriggered: Boolean) {
        val records = snapshotTelemetryRecords()
        val activeRadar = RadarAppState.activeRadarAlert.value
        val activeBogeys = RadarAppState.activeTrackedBogeys.value
        val primaryMuteReason = RadarAppState.activeThreatUiState.value.primaryRadarMuteReason
        val rfSuppressionReason = RadarAppState.activeAlertSuppressionReason.value

        RadarAppState.updateR8ThreatSummary(
            ThreatSummaryStatus.Analyzing(maxOf(records.size, activeBogeys.count { !it.isJunked }))
        )
        RadarAppState.recordAiTriageAnalyzing(true)
        val startedMs = SystemClock.elapsedRealtime()
        val aiKeyTier = runCatching {
            SettingsStore(applicationContext).getAiKeyTier()
        }.getOrElse {
            RadarAppState.aiModelOverrides.value.aiKeyTier
        }
        val rawCopilotModelId = runCatching {
            SettingsStore(applicationContext).getAiCopilotModelId()
        }.getOrElse {
            RadarAppState.aiCopilotModelId.value
        }
        val activeCopilotModelId = AiModelOverrides.effectiveCopilotModelIdForTier(
            modelId = rawCopilotModelId,
            tier = aiKeyTier
        )
        val timeoutMs = RadarAiRepository.resolveThreatSummaryServiceTimeoutMs(
            aiKeyTier,
            activeCopilotModelId
        )

        try {
            val summary = withTimeout(timeoutMs) {
                RadarAiRepository.generateR8ThreatSummary(
                    records = records,
                    r8State = RadarAppState.unidenConnectionState.value,
                    currentSpeedMph = RadarAppState.currentSpeedMph.value,
                    modelId = activeCopilotModelId,
                    context = applicationContext,
                    activeRadar = activeRadar,
                    activeBogeys = activeBogeys,
                    primaryMuteReason = primaryMuteReason,
                    rfSuppressionReason = rfSuppressionReason
                )
            }
            val elapsedMs = SystemClock.elapsedRealtime() - startedMs
            RadarAppState.recordAiTriageResult(latencyMs = elapsedMs)
            RadarAppState.updateR8ThreatSummary(ThreatSummaryStatus.Ready(summary))
            val tagPrefix = if (autoTriggered) "Auto R8 AI" else "R8 AI"
            RadarAppState.appendLog(
                tagPrefix.uppercase(),
                "[${summary.threatLevel}] ${summary.spokenSummary}",
                isWarning = summary.threatLevel in setOf("ELEVATED", "HIGH", "CRITICAL")
            )

            if (speakResult && summary.spokenSummary.isNotBlank()) {
                speakSummaryText(summary.spokenSummary, queueFlush = !autoTriggered)
            }
        } catch (e: MissingGeminiApiKeyException) {
            val msg = formatAiErrorMessage(e, MissingGeminiApiKeyException.DEFAULT_MESSAGE)
            RadarAppState.recordAiTriageResult(
                latencyMs = SystemClock.elapsedRealtime() - startedMs,
                errorMessage = msg
            )
            RadarAppState.updateR8ThreatSummary(ThreatSummaryStatus.Error(msg))
            RadarAppState.appendLog("R8 AI", msg, isWarning = true)
        } catch (e: TimeoutCancellationException) {
            Log.e(
                TAG,
                "Gemini R8 threat summary timed out after ${timeoutMs}ms (tier=${aiKeyTier.storageKey}, model=$activeCopilotModelId)",
                e
            )
            val msg = formatThreatSummaryTimeoutMessage(timeoutMs)
            RadarAppState.recordAiTriageResult(
                latencyMs = SystemClock.elapsedRealtime() - startedMs,
                errorMessage = "Timeout"
            )
            RadarAppState.updateR8ThreatSummary(ThreatSummaryStatus.Error(msg))
            RadarAppState.appendLog("R8 AI", msg, isWarning = true)
        } catch (e: CancellationException) {
            RadarAppState.recordAiTriageAnalyzing(false)
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini R8 threat summary failed", e)
            val msg = formatAiErrorMessage(e, "Unable to summarize Uniden R8 telemetry.")
            RadarAppState.recordAiTriageResult(
                latencyMs = SystemClock.elapsedRealtime() - startedMs,
                errorMessage = msg
            )
            RadarAppState.updateR8ThreatSummary(ThreatSummaryStatus.Error(msg))
            RadarAppState.appendLog("R8 AI", msg, isWarning = true)
        }
    }

    private fun snapshotTelemetryRecords(): List<R8TelemetryRecord> {
        val recent = RadarAppState.recentR8Telemetry.value
        if (recent.isNotEmpty()) return recent
        val active = RadarAppState.activeRadarAlert.value ?: return emptyList()
        return listOf(R8TelemetryRecord(alert = active, speedMph = RadarAppState.currentSpeedMph.value))
    }

    private suspend fun speakSummaryText(spokenText: String, queueFlush: Boolean) {
        if (RadarAppState.serviceRunning.value) {
            RadarAppState.requestSpeakTts(spokenText, queueFlush, isThreatAlert = true)
            return
        }

        val audio = localAudioManager ?: AlertAudioManager(applicationContext).also {
            localAudioManager = it
        }
        withTimeoutOrNull(TTS_WAIT_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                audio.speak(
                    spokenText,
                    queueFlush = queueFlush,
                    isThreatAlert = true,
                    onComplete = {
                        if (cont.isActive) {
                            cont.resume(Unit)
                        }
                    }
                )
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        activeSummaryJob?.cancel()
        localAudioManager?.shutdown()
        localAudioManager = null
        serviceScope.cancel()
        super.onDestroy()
    }
}
