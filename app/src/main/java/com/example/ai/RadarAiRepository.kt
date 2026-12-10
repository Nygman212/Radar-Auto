package com.example.ai

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.service.ApiKeyVault
import com.example.service.MapsConfig
import com.example.service.SharedHttpClient
import com.example.state.ActiveThreatUiState
import com.example.state.AiModelOverrides
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.BogeyTelemetryStatus
import com.example.state.FilterMode
import com.example.state.R8TelemetryRecord
import com.example.state.R8ThreatSummary
import com.example.state.RadarAppState
import com.example.state.RadarMuteReason
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SettingsStore
import com.example.state.TrackedBogey
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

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
 * Typed exception raised when neither an in-app vault Gemini key nor a sanitized
 * `BuildConfig.GEMINI_API_KEY` fallback is configured.
 */
class MissingGeminiApiKeyException(
    message: String = DEFAULT_MESSAGE
) : IllegalStateException(message) {
    companion object {
        const val DEFAULT_MESSAGE: String =
            "Gemini API key is not configured. Add a Gemini key in Settings → API Keys & Integrations."
    }
}

/**
 * Typed outcome wrapper for direct Gemini REST calls so callers can handle missing keys,
 * HTTP errors, and network failures cleanly without catching raw exceptions.
 */
sealed interface GeminiApiResult<out T> {
    data class Success<T>(val value: T) : GeminiApiResult<T>
    data class MissingKey(val message: String = MissingGeminiApiKeyException.DEFAULT_MESSAGE) : GeminiApiResult<Nothing>
    data class Error(
        val message: String,
        val httpCode: Int? = null,
        val cause: Throwable? = null
    ) : GeminiApiResult<Nothing>
}

/**
 * Direct Gemini REST client routed through [SharedHttpClient] (OkHttp) to
 * `https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent`:
 * 1) Structured JSON threat & corridor briefing (`aiCopilotModelId`, default `gemini-3.8-flash`).
 * 2) Co-Pilot Q&A grounded in live multi-bogey R8 + SABRE + route telemetry (`aiCopilotModelId`).
 * 3) R8 threat summary for TTS cockpit alerts (`aiCopilotModelId`).
 * 4) Structured JSON encounter class-tagging for radar heat maps (`aiTaggingModelId`, default `gemini-3.5-flash-lite`).
 *
 * Authenticates strictly via the `x-goog-api-key` HTTP header (never query parameters or logs),
 * resolving keys via [ApiKeyVault.effectiveGeminiApiKey] (in-app vault first, then sanitized
 * `BuildConfig.GEMINI_API_KEY` fallback).
 */
object RadarAiRepository {

    private const val TAG = "RadarAiRepository"
    internal const val GEMINI_API_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val tagByName = AlertClassTag.entries.associateBy { it.name }

    private val httpClient: OkHttpClient by lazy {
        SharedHttpClient.clientWithTimeouts(
            connectTimeoutSec = 10L,
            readTimeoutSec = 45L
        )
    }

    private const val BRIEF_SYSTEM_INSTRUCTION =
        "You are RadarHUD Co-Pilot, an automotive situational-awareness assistant. " +
            "Synthesize live Uniden radar detector multi-bogey telemetry (including primary and secondary bogeys, " +
            "threat correlation, and exact mute reasons), ahead-on-my-road SABRE road alerts, " +
            "and navigation status into calm, factual, distraction-free driving briefings. " +
            "Never fabricate alerts that are not present in the telemetry context."

    private const val COPILOT_SYSTEM_INSTRUCTION =
        "You are RadarHUD Co-Pilot for a driver using Android Auto, TomTom Maps & Live Traffic navigation, a Uniden radar detector, " +
            "and SABRE crowdsourced road alerts. Be concise, accurate, safety-first, and practical. " +
            "Help interpret radar bands/frequencies (X, K, Ka 33.8/34.7/35.5 GHz, MRCD, Laser), concurrent multi-bogey hits, " +
            "structured mute reasons (LOCKOUT, <= LIMIT, BSM, LOW SPEED, MANUAL, AUTO-MUTE, LOW BAR, DETECTOR, UNMUTED), " +
            "route-corridor vs cruise-cone alerts, and trip questions cleanly."

    private const val R8_THREAT_SYSTEM_INSTRUCTION =
        "You analyze active and recent Uniden radar detector telemetry (including all concurrent primary and secondary bogeys, " +
            "threat correlation, and exact mute reasons) for a driver and produce a natural-language " +
            "threat-level summary suitable to be read aloud via Android Text-to-Speech. " +
            "Weight unmuted Laser, high-bar Ka band (33.8/34.7/35.5 GHz), MRCD, POP, correlated threats, and front-ramping signals highest, " +
            "and distinguish muted/locked-out/BSM signals from live unmuted threats. " +
            "Keep spokenSummary natural and easy to hear (spell out gigahertz or omit raw symbols like slashes/brackets). " +
            "Never invent alerts absent from the telemetry."

    private const val ENCOUNTER_TAG_SYSTEM_INSTRUCTION =
        "You classify historical Uniden radar encounters into threat and false-alert heat-map tags. " +
            "Use Ka sub-bands (33.8 GHz=LEO_KA_MPH_338, 34.7 GHz=LEO_KA_STALKER_347, 35.5 GHz=LEO_KA_KUSTOM_355), " +
            "rapid bar jumps as INSTANT_ON_TRAP, recurring hits at same coordinates/road as STATIONARY_SPEED_TRAP or HIGH_RISK_CORRIDOR, " +
            "Laser as LASER_SCATTER_ZONE, transient 24.1-24.2 GHz K hits without SABRE corroboration as BSM_FALSE_POSITIVE, " +
            "and repeated stationary K/X retail hits as FIXED_DOOR_OPENER or SPEED_SIGN_K."

    private fun buildBriefResponseSchema(): JSONObject = JSONObject().apply {
        put("type", "OBJECT")
        put(
            "properties",
            JSONObject().apply {
                put(
                    "riskLevel",
                    JSONObject().apply {
                        put("type", "STRING")
                        put("enum", JSONArray(listOf("LOW", "ELEVATED", "HIGH")))
                        put("description", "Overall situational awareness level for the road ahead")
                    }
                )
                put(
                    "headline",
                    JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Short 5-8 word headline for the driver")
                    }
                )
                put(
                    "briefing",
                    JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Concise 1-2 sentence synthesis of road alerts and multi-bogey radar state")
                    }
                )
                put(
                    "recommendedAction",
                    JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Practical driving or detector tuning tip")
                    }
                )
                put(
                    "speakableSummary",
                    JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Ultra-concise 1-sentence TTS summary under 18 words")
                    }
                )
            }
        )
        put("required", JSONArray(listOf("riskLevel", "headline", "briefing", "recommendedAction", "speakableSummary")))
    }

    private fun buildR8ThreatResponseSchema(): JSONObject = JSONObject().apply {
        put("type", "OBJECT")
        put(
            "properties",
            JSONObject().apply {
                put(
                    "threatLevel",
                    JSONObject().apply {
                        put("type", "STRING")
                        put("enum", JSONArray(listOf("CLEAR", "LOW", "ELEVATED", "HIGH", "CRITICAL")))
                        put("description", "Overall radar threat level derived strictly from active and recent detections")
                    }
                )
                put(
                    "headline",
                    JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Short 4-7 word cockpit status headline")
                    }
                )
                put(
                    "spokenSummary",
                    JSONObject().apply {
                        put("type", "STRING")
                        put(
                            "description",
                            "Natural-language 1-2 sentence threat summary under 30 words optimized for Text-To-Speech readout without slashes or brackets"
                        )
                    }
                )
                put(
                    "recommendation",
                    JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Brief actionable guidance for the driver")
                    }
                )
            }
        )
        put("required", JSONArray(listOf("threatLevel", "headline", "spokenSummary", "recommendation")))
    }

    private fun buildEncounterTagResponseSchema(): JSONObject = JSONObject().apply {
        put("type", "OBJECT")
        put(
            "properties",
            JSONObject().apply {
                put(
                    "classifications",
                    JSONObject().apply {
                        put("type", "ARRAY")
                        put(
                            "items",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put("encounterId", JSONObject().put("type", "STRING"))
                                        put(
                                            "tags",
                                            JSONObject().apply {
                                                put("type", "ARRAY")
                                                put(
                                                    "items",
                                                    JSONObject().apply {
                                                        put("type", "STRING")
                                                        put("enum", JSONArray(AlertClassTag.entries.map { it.name }))
                                                    }
                                                )
                                            }
                                        )
                                        put("confidence", JSONObject().put("type", "NUMBER"))
                                        put("explanation", JSONObject().put("type", "STRING"))
                                    }
                                )
                                put("required", JSONArray(listOf("encounterId", "tags", "confidence", "explanation")))
                            }
                        )
                    }
                )
            }
        )
        put("required", JSONArray(listOf("classifications")))
    }

    internal fun buildGenerateContentUrl(modelId: String): String {
        val cleanModel = modelId.trim().removePrefix("models/")
        return "$GEMINI_API_BASE_URL/${Uri.encode(cleanModel)}:generateContent"
    }

    internal fun buildGenerateContentRequestBody(
        systemInstruction: String,
        userPrompt: String,
        temperature: Double? = null,
        responseMimeType: String? = null,
        responseSchema: JSONObject? = null
    ): String {
        val root = JSONObject()
        root.put(
            "systemInstruction",
            JSONObject().put(
                "parts",
                JSONArray().put(JSONObject().put("text", systemInstruction))
            )
        )
        root.put(
            "contents",
            JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
            )
        )
        val genConfig = JSONObject()
        if (temperature != null) genConfig.put("temperature", temperature)
        if (!responseMimeType.isNullOrBlank()) genConfig.put("responseMimeType", responseMimeType)
        if (responseSchema != null) genConfig.put("responseSchema", responseSchema)
        if (genConfig.length() > 0) {
            root.put("generationConfig", genConfig)
        }
        return root.toString()
    }

    internal fun extractTextFromGeminiRestResponse(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        val root = JSONObject(rawBody)
        val candidates = root.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val first = candidates.optJSONObject(0) ?: return ""
        val content = first.optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val text = parts.optJSONObject(i)?.optString("text", "").orEmpty()
            if (text.isNotEmpty()) sb.append(text)
        }
        return sb.toString().trim()
    }

    private fun stripMarkdownJsonFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val withoutStart = trimmed
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .trimStart()
        return withoutStart.removeSuffix("```").trim()
    }

    private suspend fun executeGenerateContent(
        modelId: String,
        systemInstruction: String,
        userPrompt: String,
        temperature: Double? = null,
        responseMimeType: String? = null,
        responseSchema: JSONObject? = null,
        apiKeyOverride: String? = null
    ): GeminiApiResult<String> = withContext(Dispatchers.IO) {
        val apiKey = ApiKeyVault.sanitizeApiKey(apiKeyOverride ?: ApiKeyVault.effectiveGeminiApiKey())
            ?: return@withContext GeminiApiResult.MissingKey()

        val url = buildGenerateContentUrl(modelId)
        val bodyJson = buildGenerateContentRequestBody(
            systemInstruction = systemInstruction,
            userPrompt = userPrompt,
            temperature = temperature,
            responseMimeType = responseMimeType,
            responseSchema = responseSchema
        )
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Accept", "application/json")
            .header("User-Agent", MapsConfig.USER_AGENT)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val apiErr = runCatching {
                        JSONObject(rawBody).optJSONObject("error")?.optString("message", "")
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    val friendly = when (response.code) {
                        401, 403 -> "Gemini API key was rejected (HTTP ${response.code}). Verify your key in Settings -> API Keys."
                        404 -> "Gemini model '$modelId' was not found (HTTP 404). Check AI model settings."
                        429 -> "Gemini API rate limit reached (HTTP 429). Please try again shortly."
                        else -> apiErr ?: "Gemini API request failed (HTTP ${response.code})."
                    }
                    val redacted = ApiKeyVault.redactSecrets(friendly)
                    Log.w(TAG, "Gemini REST HTTP ${response.code} for model=$modelId: $redacted")
                    return@withContext GeminiApiResult.Error(message = redacted, httpCode = response.code)
                }
                val text = extractTextFromGeminiRestResponse(rawBody)
                if (text.isBlank()) {
                    return@withContext GeminiApiResult.Error(
                        message = "Gemini returned an empty response.",
                        httpCode = response.code
                    )
                }
                GeminiApiResult.Success(text)
            }
        } catch (err: IOException) {
            val msg = ApiKeyVault.redactSecrets(err.localizedMessage ?: "Network error contacting Gemini API.")
            Log.w(TAG, "Gemini REST IO error: $msg")
            GeminiApiResult.Error(message = msg, cause = err)
        } catch (err: Exception) {
            val msg = ApiKeyVault.redactSecrets(err.localizedMessage ?: "Gemini API request failed.")
            Log.w(TAG, "Gemini REST error: $msg")
            GeminiApiResult.Error(message = msg, cause = err)
        }
    }

    private suspend fun resolveCopilotModelId(
        overrideModelId: String? = null,
        context: Context? = null
    ): String {
        overrideModelId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        if (!RadarAppState.isAiModelOverridesHydrated() && context != null) {
            runCatching { SettingsStore(context.applicationContext ?: context).getAiCopilotModelId() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return AiModelOverrides.normalizeModelId(
            RadarAppState.aiCopilotModelId.value,
            AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID
        )
    }

    private suspend fun resolveTaggingModelId(
        overrideModelId: String? = null,
        context: Context? = null
    ): String {
        overrideModelId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        if (!RadarAppState.isAiModelOverridesHydrated() && context != null) {
            runCatching { SettingsStore(context.applicationContext ?: context).getAiTaggingModelId() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return AiModelOverrides.normalizeModelId(
            RadarAppState.aiTaggingModelId.value,
            AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID
        )
    }

    suspend fun generateDriveBriefResult(
        speedMph: Double,
        destination: RouteDestination?,
        filterMode: FilterMode,
        unidenState: UnidenConnectionState,
        activeRadar: UnidenAlert?,
        alertsAhead: List<RoadAlert>,
        modelId: String? = null,
        context: Context? = null,
        activeBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value,
        activeThreatUiState: ActiveThreatUiState = RadarAppState.activeThreatUiState.value,
        rfSuppressionReason: String? = RadarAppState.activeAlertSuppressionReason.value
    ): GeminiApiResult<DriveThreatBrief> {
        val activeModelId = resolveCopilotModelId(overrideModelId = modelId, context = context)
        val telemetryPrompt = buildTelemetryContext(
            speedMph = speedMph,
            destination = destination,
            filterMode = filterMode,
            unidenState = unidenState,
            activeRadar = activeRadar,
            alertsAhead = alertsAhead,
            activeBogeys = activeBogeys,
            activeThreatUiState = activeThreatUiState,
            rfSuppressionReason = rfSuppressionReason
        )
        val prompt = """
            Analyze this live vehicle telemetry snapshot and produce a situational drive briefing JSON:
            $telemetryPrompt
        """.trimIndent()

        return when (
            val res = executeGenerateContent(
                modelId = activeModelId,
                systemInstruction = BRIEF_SYSTEM_INSTRUCTION,
                userPrompt = prompt,
                temperature = 0.3,
                responseMimeType = "application/json",
                responseSchema = buildBriefResponseSchema()
            )
        ) {
            is GeminiApiResult.MissingKey -> res
            is GeminiApiResult.Error -> res
            is GeminiApiResult.Success -> runCatching {
                val json = JSONObject(stripMarkdownJsonFence(res.value))
                GeminiApiResult.Success(
                    DriveThreatBrief(
                        riskLevel = json.optString("riskLevel", "LOW"),
                        headline = json.optString("headline", "Telemetry Snapshot Ready"),
                        briefing = json.optString("briefing", ""),
                        recommendedAction = json.optString("recommendedAction", ""),
                        speakableSummary = json.optString("speakableSummary", "")
                    )
                )
            }.getOrElse { err ->
                GeminiApiResult.Error(
                    message = ApiKeyVault.redactSecrets(err.localizedMessage ?: "Failed to parse drive briefing JSON."),
                    cause = err
                )
            }
        }
    }

    suspend fun generateDriveBrief(
        speedMph: Double,
        destination: RouteDestination?,
        filterMode: FilterMode,
        unidenState: UnidenConnectionState,
        activeRadar: UnidenAlert?,
        alertsAhead: List<RoadAlert>,
        modelId: String? = null,
        context: Context? = null,
        activeBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value,
        activeThreatUiState: ActiveThreatUiState = RadarAppState.activeThreatUiState.value,
        rfSuppressionReason: String? = RadarAppState.activeAlertSuppressionReason.value
    ): DriveThreatBrief {
        return when (
            val result = generateDriveBriefResult(
                speedMph = speedMph,
                destination = destination,
                filterMode = filterMode,
                unidenState = unidenState,
                activeRadar = activeRadar,
                alertsAhead = alertsAhead,
                modelId = modelId,
                context = context,
                activeBogeys = activeBogeys,
                activeThreatUiState = activeThreatUiState,
                rfSuppressionReason = rfSuppressionReason
            )
        ) {
            is GeminiApiResult.Success -> result.value
            is GeminiApiResult.MissingKey -> throw MissingGeminiApiKeyException(result.message)
            is GeminiApiResult.Error -> throw IllegalStateException(result.message, result.cause)
        }
    }

    fun streamCopilotAnswer(
        userQuestion: String,
        speedMph: Double,
        destination: RouteDestination?,
        filterMode: FilterMode,
        unidenState: UnidenConnectionState,
        activeRadar: UnidenAlert?,
        alertsAhead: List<RoadAlert>,
        modelId: String? = null,
        context: Context? = null,
        activeBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value,
        activeThreatUiState: ActiveThreatUiState = RadarAppState.activeThreatUiState.value,
        rfSuppressionReason: String? = RadarAppState.activeAlertSuppressionReason.value
    ): Flow<String> {
        val telemetry = buildTelemetryContext(
            speedMph = speedMph,
            destination = destination,
            filterMode = filterMode,
            unidenState = unidenState,
            activeRadar = activeRadar,
            alertsAhead = alertsAhead,
            activeBogeys = activeBogeys,
            activeThreatUiState = activeThreatUiState,
            rfSuppressionReason = rfSuppressionReason
        )
        val fullPrompt = """
            Live Telemetry Context:
            $telemetry

            Driver Question:
            $userQuestion
        """.trimIndent()

        return flow {
            val activeModelId = resolveCopilotModelId(overrideModelId = modelId, context = context)
            when (
                val res = executeGenerateContent(
                    modelId = activeModelId,
                    systemInstruction = COPILOT_SYSTEM_INSTRUCTION,
                    userPrompt = fullPrompt,
                    temperature = 0.4
                )
            ) {
                is GeminiApiResult.Success -> emit(res.value)
                is GeminiApiResult.MissingKey -> throw MissingGeminiApiKeyException(res.message)
                is GeminiApiResult.Error -> throw IllegalStateException(res.message, res.cause)
            }
        }.flowOn(Dispatchers.IO)
    }

    suspend fun classifyAlertEncountersResult(
        encounters: List<AlertEncounter>,
        allHistoricalEncounters: List<AlertEncounter>,
        modelId: String? = null,
        context: Context? = null
    ): GeminiApiResult<List<EncounterTagResult>> {
        if (encounters.isEmpty()) return GeminiApiResult.Success(emptyList())
        val batch = encounters.take(12)
        val prompt = buildEncounterTaggingPrompt(batch, allHistoricalEncounters)
        val activeModelId = resolveTaggingModelId(overrideModelId = modelId, context = context)
        return when (
            val res = executeGenerateContent(
                modelId = activeModelId,
                systemInstruction = ENCOUNTER_TAG_SYSTEM_INSTRUCTION,
                userPrompt = prompt,
                temperature = 0.2,
                responseMimeType = "application/json",
                responseSchema = buildEncounterTagResponseSchema()
            )
        ) {
            is GeminiApiResult.MissingKey -> res
            is GeminiApiResult.Error -> res
            is GeminiApiResult.Success -> runCatching {
                GeminiApiResult.Success(parseEncounterTagsJson(stripMarkdownJsonFence(res.value)))
            }.getOrElse { err ->
                GeminiApiResult.Error(
                    message = ApiKeyVault.redactSecrets(err.localizedMessage ?: "Failed to parse encounter tags JSON."),
                    cause = err
                )
            }
        }
    }

    suspend fun classifyAlertEncounters(
        encounters: List<AlertEncounter>,
        allHistoricalEncounters: List<AlertEncounter>,
        modelId: String? = null,
        context: Context? = null
    ): List<EncounterTagResult> {
        return when (
            val result = classifyAlertEncountersResult(
                encounters = encounters,
                allHistoricalEncounters = allHistoricalEncounters,
                modelId = modelId,
                context = context
            )
        ) {
            is GeminiApiResult.Success -> result.value
            is GeminiApiResult.MissingKey -> throw MissingGeminiApiKeyException(result.message)
            is GeminiApiResult.Error -> throw IllegalStateException(result.message, result.cause)
        }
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
            val freqStr = e.frequencyGhz?.let { String.format(Locale.US, "%.3f GHz", it) } ?: "unknown"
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
        val root = JSONObject(stripMarkdownJsonFence(rawJson))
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

    internal fun resolveMuteReasonTagForBogey(
        bogey: TrackedBogey,
        isPrimary: Boolean,
        activeRadar: UnidenAlert?,
        primaryMuteReason: RadarMuteReason?,
        rfSuppressionReason: String?,
        isDetectorMuted: Boolean
    ): String {
        val isLockedOut = bogey.status == BogeyTelemetryStatus.LOCKED_OUT
        val isBsm = bogey.status == BogeyTelemetryStatus.BSM
        val resolved = when {
            isLockedOut -> RadarMuteReason.LOCKOUT
            isBsm -> RadarMuteReason.BSM
            isPrimary && primaryMuteReason != null -> primaryMuteReason
            else -> RadarMuteReason.resolve(
                rawReason = bogey.detailLabel ?: if (isPrimary) rfSuppressionReason else null,
                isLockedOut = false,
                isBsmMuted = false,
                isDetectorHardwareMuted = isPrimary && (activeRadar?.isMuted == true || isDetectorMuted)
            )
        }
        return resolved?.shortTag ?: "UNMUTED"
    }

    internal fun resolveMuteReasonTagForAlert(
        alert: UnidenAlert,
        primaryMuteReason: RadarMuteReason? = null,
        rfSuppressionReason: String? = null,
        isDetectorMuted: Boolean = false
    ): String {
        val resolved = primaryMuteReason ?: RadarMuteReason.resolve(
            rawReason = rfSuppressionReason,
            isDetectorHardwareMuted = alert.isMuted || isDetectorMuted
        )
        return resolved?.shortTag ?: "UNMUTED"
    }

    /**
     * Serializes the full active bogey list (primary + all secondary/concurrent non-junked bogeys),
     * including each bogey's band, frequency, signal bars, direction, `isCorrelatedThreat` flag,
     * and structured [RadarMuteReason] tag (or `UNMUTED`).
     */
    internal fun formatActiveBogeyLines(
        activeRadar: UnidenAlert?,
        activeBogeys: List<TrackedBogey>,
        primaryMuteReason: RadarMuteReason?,
        rfSuppressionReason: String?,
        isDetectorMuted: Boolean
    ): String {
        val cleanActive = activeRadar?.takeUnless { it.isJunked }
        val cleanBogeys = activeBogeys.filterNot { it.isJunked }

        if (cleanBogeys.isEmpty() && cleanActive == null) {
            return "None"
        }

        val lines = mutableListOf<String>()
        var primaryIncluded = false

        val sortedBogeys = cleanBogeys.sortedWith(
            compareByDescending<TrackedBogey> { it.isPriority || (cleanActive != null && it.alertId == cleanActive.id) }
                .thenBy { it.status.sortPriority }
                .thenByDescending { it.signalBars }
        )

        sortedBogeys.forEachIndexed { idx, bogey ->
            val isPrimary = bogey.isPriority ||
                (cleanActive != null && bogey.alertId == cleanActive.id) ||
                (cleanActive == null && idx == 0)
            if (isPrimary) primaryIncluded = true
            val roleTag = if (isPrimary) "PRIMARY" else "SECONDARY"
            val correlated = bogey.isCorrelatedThreat || (isPrimary && cleanActive?.isCorrelatedThreat == true)
            val muteTag = resolveMuteReasonTagForBogey(
                bogey = bogey,
                isPrimary = isPrimary,
                activeRadar = cleanActive,
                primaryMuteReason = primaryMuteReason,
                rfSuppressionReason = rfSuppressionReason,
                isDetectorMuted = isDetectorMuted
            )
            val maxBars = bogey.maxBars.coerceAtLeast(1)
            lines.add(
                "- [$roleTag] band=${bogey.band.displayName} | freq=${bogey.formattedFrequency()} " +
                    "| signal=${bogey.signalBars}/$maxBars | dir=${bogey.direction.displayName} " +
                    "| isCorrelatedThreat=$correlated | muteReason=$muteTag"
            )
        }

        if (cleanActive != null && !primaryIncluded) {
            val muteTag = resolveMuteReasonTagForAlert(
                alert = cleanActive,
                primaryMuteReason = primaryMuteReason,
                rfSuppressionReason = rfSuppressionReason,
                isDetectorMuted = isDetectorMuted
            )
            lines.add(
                0,
                "- [PRIMARY] band=${cleanActive.band.displayName} | freq=${cleanActive.formattedFrequency()} " +
                    "| signal=${cleanActive.signalBars}/${cleanActive.maxBars.coerceAtLeast(1)} " +
                    "| dir=${cleanActive.direction.displayName} " +
                    "| isCorrelatedThreat=${cleanActive.isCorrelatedThreat} | muteReason=$muteTag"
            )
        }

        return lines.joinToString("\n")
    }

    internal fun buildTelemetryContext(
        speedMph: Double,
        destination: RouteDestination?,
        filterMode: FilterMode,
        unidenState: UnidenConnectionState,
        activeRadar: UnidenAlert?,
        alertsAhead: List<RoadAlert>,
        activeBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value,
        activeThreatUiState: ActiveThreatUiState = RadarAppState.activeThreatUiState.value,
        rfSuppressionReason: String? = RadarAppState.activeAlertSuppressionReason.value
    ): String {
        val isDetectorMuted = (unidenState as? UnidenConnectionState.Connected)?.isMuted == true ||
            RadarAppState.r8Muted.value
        val r8Status = when (unidenState) {
            is UnidenConnectionState.Connected ->
                "Connected (${unidenState.deviceName}, muted=${unidenState.isMuted})"
            is UnidenConnectionState.Connecting -> "Connecting (${unidenState.deviceName})"
            is UnidenConnectionState.PairingRequired -> "Pairing Required"
            is UnidenConnectionState.Scanning -> "Scanning"
            is UnidenConnectionState.Error -> "Error: ${unidenState.message}"
            UnidenConnectionState.Disconnected -> "Disconnected"
        }

        val activeBogeysBlock = formatActiveBogeyLines(
            activeRadar = activeRadar,
            activeBogeys = activeBogeys,
            primaryMuteReason = activeThreatUiState.primaryRadarMuteReason,
            rfSuppressionReason = rfSuppressionReason,
            isDetectorMuted = isDetectorMuted
        )
        val activeBogeyCount = maxOf(
            activeBogeys.count { !it.isJunked },
            if (activeRadar?.isJunked == false) 1 else 0
        )

        val alertsText = if (alertsAhead.isEmpty()) {
            "None within lookahead corridor."
        } else {
            alertsAhead.take(8).joinToString("\n") { a ->
                "- ${a.label} (${a.description}) at ${String.format(Locale.US, "%.1f", a.distanceMiles)} mi ahead" +
                    (if (a.roadName.isNotBlank()) " on ${a.roadName}" else "") +
                    " [${a.lateralMeters.toInt()}m offset, thumbs=${a.confidenceThumbs}]"
            }
        }

        return """
            - Vehicle Speed: ${speedMph.toInt()} mph
            - Active Destination: ${destination?.let { "${it.name} (${it.address})" } ?: "None (Cruise Mode)"}
            - Spatial Filter Mode: ${filterMode.label}
            - Detector State: $r8Status
            - Active Radar Bogeys ($activeBogeyCount):
            $activeBogeysBlock
            - Ahead on My Road Alerts (${alertsAhead.size}):
            $alertsText
        """.trimIndent()
    }

    suspend fun generateR8ThreatSummaryResult(
        records: List<R8TelemetryRecord>,
        r8State: UnidenConnectionState,
        currentSpeedMph: Double,
        nowMs: Long = System.currentTimeMillis(),
        modelId: String? = null,
        context: Context? = null,
        activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value,
        activeBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value,
        primaryMuteReason: RadarMuteReason? = RadarAppState.activeThreatUiState.value.primaryRadarMuteReason,
        rfSuppressionReason: String? = RadarAppState.activeAlertSuppressionReason.value
    ): GeminiApiResult<R8ThreatSummary> {
        val activeModelId = resolveCopilotModelId(overrideModelId = modelId, context = context)
        val telemetryPrompt = buildR8TelemetryPrompt(
            records = records,
            r8State = r8State,
            currentSpeedMph = currentSpeedMph,
            nowMs = nowMs,
            activeRadar = activeRadar,
            activeBogeys = activeBogeys,
            primaryMuteReason = primaryMuteReason,
            rfSuppressionReason = rfSuppressionReason
        )
        return when (
            val res = executeGenerateContent(
                modelId = activeModelId,
                systemInstruction = R8_THREAT_SYSTEM_INSTRUCTION,
                userPrompt = telemetryPrompt,
                temperature = 0.25,
                responseMimeType = "application/json",
                responseSchema = buildR8ThreatResponseSchema()
            )
        ) {
            is GeminiApiResult.MissingKey -> res
            is GeminiApiResult.Error -> res
            is GeminiApiResult.Success -> runCatching {
                GeminiApiResult.Success(
                    parseR8ThreatSummaryJson(
                        rawJson = stripMarkdownJsonFence(res.value),
                        alertsAnalyzed = maxOf(records.size, activeBogeys.count { !it.isJunked }),
                        nowMs = nowMs
                    )
                )
            }.getOrElse { err ->
                GeminiApiResult.Error(
                    message = ApiKeyVault.redactSecrets(err.localizedMessage ?: "Failed to parse R8 threat summary JSON."),
                    cause = err
                )
            }
        }
    }

    suspend fun generateR8ThreatSummary(
        records: List<R8TelemetryRecord>,
        r8State: UnidenConnectionState,
        currentSpeedMph: Double,
        nowMs: Long = System.currentTimeMillis(),
        modelId: String? = null,
        context: Context? = null,
        activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value,
        activeBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value,
        primaryMuteReason: RadarMuteReason? = RadarAppState.activeThreatUiState.value.primaryRadarMuteReason,
        rfSuppressionReason: String? = RadarAppState.activeAlertSuppressionReason.value
    ): R8ThreatSummary {
        return when (
            val result = generateR8ThreatSummaryResult(
                records = records,
                r8State = r8State,
                currentSpeedMph = currentSpeedMph,
                nowMs = nowMs,
                modelId = modelId,
                context = context,
                activeRadar = activeRadar,
                activeBogeys = activeBogeys,
                primaryMuteReason = primaryMuteReason,
                rfSuppressionReason = rfSuppressionReason
            )
        ) {
            is GeminiApiResult.Success -> result.value
            is GeminiApiResult.MissingKey -> throw MissingGeminiApiKeyException(result.message)
            is GeminiApiResult.Error -> throw IllegalStateException(result.message, result.cause)
        }
    }

    internal fun buildR8TelemetryPrompt(
        records: List<R8TelemetryRecord>,
        r8State: UnidenConnectionState,
        currentSpeedMph: Double,
        nowMs: Long = System.currentTimeMillis(),
        activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value,
        activeBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value,
        primaryMuteReason: RadarMuteReason? = RadarAppState.activeThreatUiState.value.primaryRadarMuteReason,
        rfSuppressionReason: String? = RadarAppState.activeAlertSuppressionReason.value
    ): String {
        val isDetectorMuted = (r8State as? UnidenConnectionState.Connected)?.isMuted == true ||
            RadarAppState.r8Muted.value
        val r8Status = when (r8State) {
            is UnidenConnectionState.Connected ->
                "Connected (${r8State.deviceName}, muted=${r8State.isMuted})"
            is UnidenConnectionState.Connecting -> "Connecting (${r8State.deviceName})"
            is UnidenConnectionState.PairingRequired -> "Pairing Required"
            is UnidenConnectionState.Scanning -> "Scanning"
            is UnidenConnectionState.Error -> "Error (${r8State.message})"
            UnidenConnectionState.Disconnected -> "Disconnected"
        }

        val activeBogeysText = formatActiveBogeyLines(
            activeRadar = activeRadar,
            activeBogeys = activeBogeys,
            primaryMuteReason = primaryMuteReason,
            rfSuppressionReason = rfSuppressionReason,
            isDetectorMuted = isDetectorMuted
        )
        val activeCount = maxOf(
            activeBogeys.count { !it.isJunked },
            if (activeRadar?.isJunked == false) 1 else 0
        )

        val detectorModelName = RadarAppState.activeDetectorCapabilities.value.modelName.ifBlank { "Radar Detector" }
        val recordsText = if (records.isEmpty()) {
            "No recent $detectorModelName radar or laser detections recorded in the past 10 minutes."
        } else {
            records.takeLast(12).joinToString("\n") { rec ->
                val ageSec = ((nowMs - rec.recordedAtMs).coerceAtLeast(0L) / 1000L)
                val a = rec.alert
                val isCurrentPrimary = activeRadar != null && a.id == activeRadar.id
                val muteTag = resolveMuteReasonTagForAlert(
                    alert = a,
                    primaryMuteReason = if (isCurrentPrimary) primaryMuteReason else null,
                    rfSuppressionReason = if (isCurrentPrimary) rfSuppressionReason else null,
                    isDetectorMuted = a.isMuted
                )
                "- ${ageSec}s ago: ${a.band.displayName} ${a.formattedFrequency()}, " +
                    "signal=${a.signalBars}/${a.maxBars}, dir=${a.direction.displayName}, " +
                    "isCorrelatedThreat=${a.isCorrelatedThreat}, muteReason=$muteTag, speed=${rec.speedMph.toInt()} mph"
            }
        }

        return """
            Assess the current $detectorModelName radar threat level and write a natural-language TTS summary:
            - Current Speed: ${currentSpeedMph.toInt()} mph
            - Detector Status: $r8Status
            - Active Radar Bogeys ($activeCount):
            $activeBogeysText
            - Recent R8 Alert Telemetry (${records.size} entries):
            $recordsText
        """.trimIndent()
    }

    internal fun parseR8ThreatSummaryJson(
        rawJson: String,
        alertsAnalyzed: Int,
        nowMs: Long = System.currentTimeMillis()
    ): R8ThreatSummary {
        val detectorModelName = RadarAppState.activeDetectorCapabilities.value.modelName.ifBlank { "Radar Detector" }
        val json = JSONObject(stripMarkdownJsonFence(rawJson))
        return R8ThreatSummary(
            threatLevel = json.optString("threatLevel", "LOW").uppercase(Locale.US),
            headline = json.optString("headline", "$detectorModelName Threat Update"),
            spokenSummary = json.optString("spokenSummary", "").ifBlank {
                json.optString("headline", "$detectorModelName threat summary ready.")
            },
            recommendation = json.optString("recommendation", ""),
            alertsAnalyzed = alertsAnalyzed,
            generatedAtMs = nowMs
        )
    }
}
