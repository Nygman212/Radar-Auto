package com.example.ai

import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.FilterMode
import com.example.state.R8TelemetryRecord
import com.example.state.R8ThreatSummary
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

data class DriveThreatBrief(
    val riskLevel: String,
    val headline: String,
    val briefing: String,
    val recommendedAction: String,
    val speakableSummary: String
)

data class EncounterTagResult(
    val encounterId: String,
    val tags: List<AlertClassTag>,
    val confidence: Double,
    val explanation: String
)

/**
 * Provides lazy-initialized Gemini 3.8 Flash models via Firebase AI Logic:
 * 1) Structured JSON threat & corridor briefing model.
 * 2) Streaming Co-Pilot Q&A model grounded in live R8 + SABRE + route telemetry.
 * 3) Structured JSON encounter class-tagging for radar alert heat maps.
 */
object RadarAiRepository {

    private const val TAG = "RadarAiRepository"
    private const val MODEL_NAME = "gemini-3.8-flash"
    private val tagByName = AlertClassTag.entries.associateBy { it.name }

    private suspend fun <T> withAppCheckRetry(block: suspend () -> T): T {
        ensureFreshAppCheckToken(context = null, forceRefresh = false)
        return try {
            block()
        } catch (err: Throwable) {
            if (isAppCheckTokenError(err)) {
                Log.w(TAG, "App Check token rejected; requesting fresh token and retrying once.")
                ensureFreshAppCheckToken(context = null, forceRefresh = true)
                block()
            } else {
                throw err
            }
        }
    }

    private val briefSchema = Schema.obj(
        properties = mapOf(
            "riskLevel" to Schema.enumeration(
                values = listOf("LOW", "ELEVATED", "HIGH"),
                description = "Overall situational awareness level for the road ahead"
            ),
            "headline" to Schema.string(description = "Short 5-8 word headline for the driver"),
            "briefing" to Schema.string(description = "Concise 1-2 sentence synthesis of road alerts and radar state"),
            "recommendedAction" to Schema.string(description = "Practical driving or detector tuning tip"),
            "speakableSummary" to Schema.string(description = "Ultra-concise 1-sentence TTS summary under 18 words")
        )
    )

    private val briefConfig = generationConfig {
        responseMimeType = "application/json"
        responseSchema = briefSchema
        temperature = 0.3f
    }

    private val briefModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = briefConfig,
            systemInstruction = content {
                text(
                    "You are RadarHUD Co-Pilot, an automotive situational-awareness assistant. " +
                        "Synthesize live Uniden R8 radar detector telemetry, ahead-on-my-road SABRE road alerts, " +
                        "and navigation status into calm, factual, distraction-free driving briefings. " +
                        "Never fabricate alerts that are not present in the telemetry context."
                )
            }
        )
    }

    private val copilotModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            systemInstruction = content {
                text(
                    "You are RadarHUD Co-Pilot for a driver using Android Auto, TomTom Maps & Live Traffic navigation, a Uniden R8 BLE radar detector, " +
                        "and SABRE crowdsourced road alerts. Be concise, accurate, safety-first, and practical. " +
                        "Help interpret radar bands/frequencies (X, K, Ka 33.8/34.7/35.5 GHz, MRCD, Laser), " +
                        "explain route-corridor vs cruise-cone alerts, and answer trip questions cleanly."
                )
            }
        )
    }

    private val r8ThreatSchema = Schema.obj(
        properties = mapOf(
            "threatLevel" to Schema.enumeration(
                values = listOf("CLEAR", "LOW", "ELEVATED", "HIGH", "CRITICAL"),
                description = "Overall radar threat level derived strictly from recent Uniden R8 detections"
            ),
            "headline" to Schema.string(description = "Short 4-7 word cockpit status headline"),
            "spokenSummary" to Schema.string(
                description = "Natural-language 1-2 sentence threat summary under 30 words optimized for Text-To-Speech readout without slashes or brackets"
            ),
            "recommendation" to Schema.string(description = "Brief actionable guidance for the driver")
        )
    )

    private val r8ThreatConfig = generationConfig {
        responseMimeType = "application/json"
        responseSchema = r8ThreatSchema
        temperature = 0.25f
    }

    private val r8ThreatModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = r8ThreatConfig,
            systemInstruction = content {
                text(
                    "You analyze recent Uniden R8 radar detector telemetry for a driver and produce a natural-language " +
                        "threat-level summary suitable to be read aloud via Android Text-to-Speech. " +
                        "Weight Laser, high-bar Ka band (33.8/34.7/35.5 GHz), MRCD, POP, and front-ramping signals highest. " +
                        "Keep spokenSummary natural and easy to hear (spell out gigahertz or omit raw symbols like slashes/brackets). " +
                        "Never invent alerts absent from the telemetry."
                )
            }
        )
    }

    private val encounterTagSchema = Schema.obj(
        properties = mapOf(
            "classifications" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "encounterId" to Schema.string(description = "Exact id of the encounter being classified"),
                        "tags" to Schema.array(
                            items = Schema.enumeration(
                                values = AlertClassTag.entries.map { it.name },
                                description = "Semantic threat or false-alert class tags"
                            )
                        ),
                        "confidence" to Schema.double(description = "Confidence score from 0.0 to 1.0"),
                        "explanation" to Schema.string(description = "Concise 8-16 word rationale referencing band, frequency, recurrence, or corroboration")
                    )
                )
            )
        )
    )

    private val encounterTagConfig = generationConfig {
        responseMimeType = "application/json"
        responseSchema = encounterTagSchema
        temperature = 0.2f
    }

    private val encounterTagModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = encounterTagConfig,
            systemInstruction = content {
                text(
                    "You classify historical Uniden R8 radar encounters into threat and false-alert heat-map tags. " +
                        "Use Ka sub-bands (33.8 GHz=LEO_KA_MPH_338, 34.7 GHz=LEO_KA_STALKER_347, 35.5 GHz=LEO_KA_KUSTOM_355), " +
                        "rapid bar jumps as INSTANT_ON_TRAP, recurring hits at same coordinates/road as STATIONARY_SPEED_TRAP or HIGH_RISK_CORRIDOR, " +
                        "Laser as LASER_SCATTER_ZONE, transient 24.1-24.2 GHz K hits without SABRE corroboration as BSM_FALSE_POSITIVE, " +
                        "and repeated stationary K/X retail hits as FIXED_DOOR_OPENER or SPEED_SIGN_K."
                )
            }
        )
    }

    suspend fun generateDriveBrief(
        speedMph: Double,
        destination: RouteDestination?,
        filterMode: FilterMode,
        unidenState: UnidenConnectionState,
        activeRadar: UnidenAlert?,
        alertsAhead: List<RoadAlert>
    ): DriveThreatBrief {
        val telemetryPrompt = buildTelemetryContext(
            speedMph = speedMph,
            destination = destination,
            filterMode = filterMode,
            unidenState = unidenState,
            activeRadar = activeRadar,
            alertsAhead = alertsAhead
        )
        val prompt = """
            Analyze this live vehicle telemetry snapshot and produce a situational drive briefing JSON:
            $telemetryPrompt
        """.trimIndent()

        val response = withAppCheckRetry { briefModel.generateContent(prompt) }
        val rawJson = response.text ?: throw IllegalStateException("Gemini returned an empty response.")
        val json = JSONObject(rawJson)

        return DriveThreatBrief(
            riskLevel = json.optString("riskLevel", "LOW"),
            headline = json.optString("headline", "Telemetry Snapshot Ready"),
            briefing = json.optString("briefing", ""),
            recommendedAction = json.optString("recommendedAction", ""),
            speakableSummary = json.optString("speakableSummary", "")
        )
    }

    fun streamCopilotAnswer(
        userQuestion: String,
        speedMph: Double,
        destination: RouteDestination?,
        filterMode: FilterMode,
        unidenState: UnidenConnectionState,
        activeRadar: UnidenAlert?,
        alertsAhead: List<RoadAlert>
    ): Flow<String> {
        val telemetry = buildTelemetryContext(
            speedMph = speedMph,
            destination = destination,
            filterMode = filterMode,
            unidenState = unidenState,
            activeRadar = activeRadar,
            alertsAhead = alertsAhead
        )
        val fullPrompt = """
            Live Telemetry Context:
            $telemetry

            Driver Question:
            $userQuestion
        """.trimIndent()

        return flow {
            ensureFreshAppCheckToken(context = null, forceRefresh = false)
            var emittedAny = false
            try {
                copilotModel.generateContentStream(fullPrompt).collect { chunk ->
                    val text = chunk.text.orEmpty()
                    if (text.isNotEmpty()) {
                        emittedAny = true
                        emit(text)
                    }
                }
            } catch (err: Throwable) {
                if (!emittedAny && isAppCheckTokenError(err)) {
                    Log.w(TAG, "Co-Pilot stream hit App Check token error; force-refreshing token and retrying once.")
                    ensureFreshAppCheckToken(context = null, forceRefresh = true)
                    copilotModel.generateContentStream(fullPrompt).collect { chunk ->
                        val text = chunk.text.orEmpty()
                        if (text.isNotEmpty()) emit(text)
                    }
                } else {
                    throw err
                }
            }
        }
    }

    suspend fun classifyAlertEncounters(
        encounters: List<AlertEncounter>,
        allHistoricalEncounters: List<AlertEncounter>
    ): List<EncounterTagResult> {
        if (encounters.isEmpty()) return emptyList()
        val batch = encounters.take(12)
        val prompt = buildEncounterTaggingPrompt(batch, allHistoricalEncounters)
        val response = withAppCheckRetry { encounterTagModel.generateContent(prompt) }
        val rawJson = response.text ?: throw IllegalStateException("Gemini returned empty classification JSON.")
        return parseEncounterTagsJson(rawJson)
    }

    internal fun buildEncounterTaggingPrompt(
        batch: List<AlertEncounter>,
        allHistory: List<AlertEncounter>
    ): String {
        val lines = batch.joinToString("\n") { e ->
            val nearbyRepeats = allHistory.count { other ->
                other.id != e.id &&
                    other.band == e.band &&
                    kotlin.math.abs(other.lat - e.lat) < 0.003 &&
                    kotlin.math.abs(other.lng - e.lng) < 0.003
            }
            val freqStr = e.frequencyGhz?.let { String.format(java.util.Locale.US, "%.3f GHz", it) } ?: "unknown"
            "- id=${e.id} | band=${e.band.name} | freq=$freqStr | bars=${e.initialBars}->${e.peakBars} " +
                "| instantOn=${e.isInstantOn} | dir=${e.direction.name}->${e.endDirection.name} " +
                "| durationMs=${e.durationMs} | speed=${e.speedMph.toInt()}mph | limit=${e.speedLimitMph ?: "N/A"} " +
                "| road=${e.roadName.ifBlank { "unknown" }} | sabrePoliceMatch=${e.sabreCorroborated} | nearbyRepeats=$nearbyRepeats"
        }
        return """
            Classify each radar encounter below into heat-map AlertClassTag entries:
            $lines
        """.trimIndent()
    }

    internal fun parseEncounterTagsJson(rawJson: String): List<EncounterTagResult> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("classifications") ?: JSONArray()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("encounterId", "").ifBlank { continue }
                val tagsArr = obj.optJSONArray("tags") ?: JSONArray()
                val tags = mutableListOf<AlertClassTag>()
                for (j in 0 until tagsArr.length()) {
                    tagByName[tagsArr.optString(j, "")]?.let { tags.add(it) }
                }
                add(
                    EncounterTagResult(
                        encounterId = id,
                        tags = tags.distinct().ifEmpty { listOf(AlertClassTag.UNCLASSIFIED) },
                        confidence = obj.optDouble("confidence", 0.75).coerceIn(0.0, 1.0),
                        explanation = obj.optString("explanation", "Classified from RF & spatial telemetry")
                    )
                )
            }
        }
    }

    private fun buildTelemetryContext(
        speedMph: Double,
        destination: RouteDestination?,
        filterMode: FilterMode,
        unidenState: UnidenConnectionState,
        activeRadar: UnidenAlert?,
        alertsAhead: List<RoadAlert>
    ): String {
        val r8Status = when (unidenState) {
            is UnidenConnectionState.Connected ->
                "Connected (${unidenState.deviceName}, muted=${unidenState.isMuted})"
            is UnidenConnectionState.Connecting -> "Connecting (${unidenState.deviceName})"
            is UnidenConnectionState.PairingRequired -> "Pairing Required"
            is UnidenConnectionState.Scanning -> "Scanning"
            is UnidenConnectionState.Error -> "Error: ${unidenState.message}"
            UnidenConnectionState.Disconnected -> "Disconnected"
        }

        val radarLine = activeRadar?.let {
            "Active R8 Hit: ${it.band.displayName} ${it.formattedFrequency()}, " +
                "signal=${it.signalBars}/${it.maxBars}, dir=${it.direction.displayName}, muted=${it.isMuted}"
        } ?: "Active R8 Hit: None"

        val alertsText = if (alertsAhead.isEmpty()) {
            "None within lookahead corridor."
        } else {
            alertsAhead.take(8).joinToString("\n") { a ->
                "- ${a.label} (${a.description}) at ${String.format(java.util.Locale.US, "%.1f", a.distanceMiles)} mi ahead" +
                    (if (a.roadName.isNotBlank()) " on ${a.roadName}" else "") +
                    " [${a.lateralMeters.toInt()}m offset, thumbs=${a.confidenceThumbs}]"
            }
        }

        return """
            - Vehicle Speed: ${speedMph.toInt()} mph
            - Active Destination: ${destination?.let { "${it.name} (${it.address})" } ?: "None (Cruise Mode)"}
            - Spatial Filter Mode: ${filterMode.label}
            - Uniden R8 State: $r8Status
            - $radarLine
            - Ahead on My Road Alerts (${alertsAhead.size}):
            $alertsText
        """.trimIndent()
    }

    suspend fun generateR8ThreatSummary(
        records: List<R8TelemetryRecord>,
        r8State: UnidenConnectionState,
        currentSpeedMph: Double,
        nowMs: Long = System.currentTimeMillis()
    ): R8ThreatSummary {
        val telemetryPrompt = buildR8TelemetryPrompt(
            records = records,
            r8State = r8State,
            currentSpeedMph = currentSpeedMph,
            nowMs = nowMs
        )
        val response = withAppCheckRetry { r8ThreatModel.generateContent(telemetryPrompt) }
        val rawJson = response.text ?: throw IllegalStateException("Gemini returned an empty threat summary.")
        return parseR8ThreatSummaryJson(
            rawJson = rawJson,
            alertsAnalyzed = records.size,
            nowMs = nowMs
        )
    }

    internal fun buildR8TelemetryPrompt(
        records: List<R8TelemetryRecord>,
        r8State: UnidenConnectionState,
        currentSpeedMph: Double,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val r8Status = when (r8State) {
            is UnidenConnectionState.Connected ->
                "Connected (${r8State.deviceName}, muted=${r8State.isMuted})"
            is UnidenConnectionState.Connecting -> "Connecting (${r8State.deviceName})"
            is UnidenConnectionState.PairingRequired -> "Pairing Required"
            is UnidenConnectionState.Scanning -> "Scanning"
            is UnidenConnectionState.Error -> "Error (${r8State.message})"
            UnidenConnectionState.Disconnected -> "Disconnected"
        }

        val recordsText = if (records.isEmpty()) {
            "No recent Uniden R8 radar or laser detections recorded in the past 10 minutes."
        } else {
            records.takeLast(12).joinToString("\n") { rec ->
                val ageSec = ((nowMs - rec.recordedAtMs).coerceAtLeast(0L) / 1000L)
                val a = rec.alert
                "- ${ageSec}s ago: ${a.band.displayName} ${a.formattedFrequency()}, " +
                    "signal=${a.signalBars}/${a.maxBars}, dir=${a.direction.displayName}, " +
                    "muted=${a.isMuted}, speed=${rec.speedMph.toInt()} mph"
            }
        }

        return """
            Assess the current Uniden R8 radar threat level and write a natural-language TTS summary:
            - Current Speed: ${currentSpeedMph.toInt()} mph
            - Detector Status: $r8Status
            - Recent R8 Alert Telemetry (${records.size} entries):
            $recordsText
        """.trimIndent()
    }

    internal fun parseR8ThreatSummaryJson(
        rawJson: String,
        alertsAnalyzed: Int,
        nowMs: Long = System.currentTimeMillis()
    ): R8ThreatSummary {
        val json = JSONObject(rawJson)
        return R8ThreatSummary(
            threatLevel = json.optString("threatLevel", "LOW").uppercase(),
            headline = json.optString("headline", "Uniden R8 Threat Update"),
            spokenSummary = json.optString("spokenSummary", "").ifBlank {
                json.optString("headline", "Uniden R8 threat summary ready.")
            },
            recommendation = json.optString("recommendation", ""),
            alertsAnalyzed = alertsAnalyzed,
            generatedAtMs = nowMs
        )
    }
}
