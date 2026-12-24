package com.example.ai

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.service.ApiKeyVault
import com.example.service.MapsConfig
import com.example.service.SharedHttpClient
import com.example.state.ActiveThreatUiState
import com.example.state.AiKeyTier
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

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

internal data class AiTierExecutionPolicy(
    val effectiveTier: AiKeyTier,
    val connectTimeoutSec: Long,
    val readTimeoutSec: Long,
    val callTimeoutSec: Long,
    val maxOutputTokens: Int,
    val thinkingBudgetTokens: Int?,
    val allowFreeTierFallback: Boolean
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
 * 1) Structured JSON threat & corridor briefing (`aiCopilotModelId`, default `gemini-4-helium`, Free default `gemini-3.8-flash`).
 * 2) Co-Pilot Q&A grounded in live multi-bogey R8 + SABRE + route telemetry (`aiCopilotModelId`).
 * 3) R8 threat summary for TTS cockpit alerts (`aiCopilotModelId`).
 * 4) Structured JSON encounter class-tagging for radar heat maps (`aiTaggingModelId`, default `gemini-4-hydrogen`, Free default `gemini-3.5-flash-lite`).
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

    private val sessionPinLock = Any()
    private var lastPinnedApiKeyHash: String? = null
    private var lastPinnedTier: AiKeyTier? = null
    private val sessionPinnedFallbacks = mutableMapOf<String, String>()

    private data class InFlightTaggingCall(
        val batchIds: Set<String>,
        val hasBlankIds: Boolean,
        val modelKey: String,
        val deferred: CompletableDeferred<GeminiApiResult<List<EncounterTagResult>>>
    )

    private val taggingCoalesceLock = Any()
    private var inFlightTaggingCall: InFlightTaggingCall? = null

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

    private fun canonicalPolicyModelId(modelId: String): String {
        val cleaned = modelId.trim().removePrefix("models/").lowercase(Locale.US)
        return if (cleaned == AiModelOverrides.DEPRECATED_MODEL_GEMINI_4_ARGON) {
            AiModelOverrides.MODEL_GEMINI_4_HELIUM
        } else {
            cleaned
        }
    }

    internal fun resolveAiTierExecutionPolicy(
        configuredTier: AiKeyTier,
        modelId: String,
        isStructuredJsonTask: Boolean = true,
        isBackgroundTagging: Boolean = false
    ): AiTierExecutionPolicy {
        val cleanModel = canonicalPolicyModelId(modelId)
        val allowFallback = configuredTier != AiKeyTier.PAID
        val isFreeFallbackModel =
            cleanModel == AiModelOverrides.MODEL_GEMINI_3_8_FLASH ||
                cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_3_8_FLASH}-") ||
                cleanModel == AiModelOverrides.MODEL_GEMINI_3_5_FLASH_LITE ||
                cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_3_5_FLASH_LITE}-")

        if (configuredTier == AiKeyTier.FREE || isFreeFallbackModel) {
            return AiTierExecutionPolicy(
                effectiveTier = if (configuredTier == AiKeyTier.PAID) AiKeyTier.PAID else AiKeyTier.FREE,
                connectTimeoutSec = 8L,
                readTimeoutSec = if (isBackgroundTagging) 22L else 28L,
                callTimeoutSec = if (isBackgroundTagging) 28L else 34L,
                maxOutputTokens = if (isStructuredJsonTask) 320 else 512,
                thinkingBudgetTokens = 0,
                allowFreeTierFallback = allowFallback
            )
        }

        if (
            cleanModel == AiModelOverrides.MODEL_GEMINI_4_CARBON ||
            cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_4_CARBON}-")
        ) {
            return AiTierExecutionPolicy(
                effectiveTier = configuredTier,
                connectTimeoutSec = 10L,
                readTimeoutSec = 90L,
                callTimeoutSec = 105L,
                maxOutputTokens = if (isStructuredJsonTask) 768 else 1280,
                thinkingBudgetTokens = 512,
                allowFreeTierFallback = allowFallback
            )
        }

        if (
            cleanModel == AiModelOverrides.MODEL_GEMINI_4_NEON ||
            cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_4_NEON}-")
        ) {
            return AiTierExecutionPolicy(
                effectiveTier = configuredTier,
                connectTimeoutSec = 10L,
                readTimeoutSec = 65L,
                callTimeoutSec = 75L,
                maxOutputTokens = if (isStructuredJsonTask) 768 else 1024,
                thinkingBudgetTokens = 256,
                allowFreeTierFallback = allowFallback
            )
        }

        if (
            cleanModel == AiModelOverrides.MODEL_GEMINI_4_HELIUM ||
            cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_4_HELIUM}-") ||
            cleanModel == AiModelOverrides.MODEL_GEMINI_4_HYDROGEN ||
            cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_4_HYDROGEN}-")
        ) {
            return AiTierExecutionPolicy(
                effectiveTier = configuredTier,
                connectTimeoutSec = 8L,
                readTimeoutSec = if (isBackgroundTagging) 16L else 20L,
                callTimeoutSec = if (isBackgroundTagging) 20L else 25L,
                maxOutputTokens = if (isStructuredJsonTask) 384 else 640,
                thinkingBudgetTokens = 0,
                allowFreeTierFallback = allowFallback
            )
        }

        return AiTierExecutionPolicy(
            effectiveTier = configuredTier,
            connectTimeoutSec = 8L,
            readTimeoutSec = if (isBackgroundTagging) 22L else 28L,
            callTimeoutSec = if (isBackgroundTagging) 28L else 34L,
            maxOutputTokens = if (isStructuredJsonTask) 320 else 512,
            thinkingBudgetTokens = 0,
            allowFreeTierFallback = allowFallback
        )
    }

    private fun lookupPinnedFallback(
        modelId: String,
        sessionPinnedFallbacks: Map<String, String>
    ): String? {
        if (sessionPinnedFallbacks.isEmpty()) return null
        val visited = mutableSetOf<String>()
        var current = modelId.trim()
        var pinned: String? = null
        while (visited.add(current.lowercase(Locale.US))) {
            val next = sessionPinnedFallbacks[current]
                ?: sessionPinnedFallbacks[current.lowercase(Locale.US)]
                ?: sessionPinnedFallbacks.entries.firstOrNull {
                    it.key.trim().equals(current, ignoreCase = true)
                }?.value
            val trimmedNext = next?.trim().orEmpty()
            if (trimmedNext.isEmpty() || trimmedNext.equals(current, ignoreCase = true)) {
                break
            }
            pinned = trimmedNext
            current = trimmedNext
        }
        return pinned
    }

    internal fun resolveSessionFallbackModelChain(
        requestedModelId: String,
        tier: AiKeyTier,
        isBackgroundTagging: Boolean = false,
        sessionPinnedFallbacks: Map<String, String> = emptyMap()
    ): List<String> {
        val effectiveStart = if (isBackgroundTagging) {
            AiModelOverrides.effectiveTaggingModelIdForTier(requestedModelId, tier)
        } else {
            AiModelOverrides.effectiveCopilotModelIdForTier(requestedModelId, tier)
        }
        val startModel = lookupPinnedFallback(effectiveStart, sessionPinnedFallbacks) ?: effectiveStart
        val ladder = if (tier == AiKeyTier.FREE) {
            listOf(
                AiModelOverrides.MODEL_GEMINI_3_8_FLASH,
                AiModelOverrides.MODEL_GEMINI_3_5_FLASH_LITE
            )
        } else {
            listOf(
                AiModelOverrides.MODEL_GEMINI_4_HYDROGEN,
                AiModelOverrides.MODEL_GEMINI_3_8_FLASH,
                AiModelOverrides.MODEL_GEMINI_3_5_FLASH_LITE
            )
        }

        val ladderIndex = ladder.indexOfFirst { it.equals(startModel, ignoreCase = true) }
        val candidates = if (ladderIndex >= 0) {
            listOf(startModel) + ladder.drop(ladderIndex + 1)
        } else {
            listOf(startModel) + ladder
        }

        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>(candidates.size)
        for (candidate in candidates) {
            val trimmed = candidate.trim()
            if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase(Locale.US))) {
                result.add(trimmed)
            }
        }
        return result
    }

    internal fun resolveThreatSummaryServiceTimeoutMs(
        tier: AiKeyTier,
        modelId: String
    ): Long {
        if (tier == AiKeyTier.FREE) return 38_000L
        val cleanModel = canonicalPolicyModelId(modelId)
        return when {
            cleanModel == AiModelOverrides.MODEL_GEMINI_4_CARBON ||
                cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_4_CARBON}-") -> 110_000L
            cleanModel == AiModelOverrides.MODEL_GEMINI_4_NEON ||
                cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_4_NEON}-") -> 80_000L
            cleanModel == AiModelOverrides.MODEL_GEMINI_4_HELIUM ||
                cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_4_HELIUM}-") ||
                cleanModel == AiModelOverrides.MODEL_GEMINI_4_HYDROGEN ||
                cleanModel.startsWith("${AiModelOverrides.MODEL_GEMINI_4_HYDROGEN}-") -> 30_000L
            else -> 38_000L
        }
    }

    internal fun clearSessionFallbackPins() {
        synchronized(sessionPinLock) {
            sessionPinnedFallbacks.clear()
            lastPinnedApiKeyHash = null
            lastPinnedTier = null
        }
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }

    private fun snapshotSessionPinsForScope(
        apiKeyHash: String,
        tier: AiKeyTier
    ): Map<String, String> = synchronized(sessionPinLock) {
        if (lastPinnedApiKeyHash != apiKeyHash || lastPinnedTier != tier) {
            sessionPinnedFallbacks.clear()
            lastPinnedApiKeyHash = apiKeyHash
            lastPinnedTier = tier
        }
        sessionPinnedFallbacks.toMap()
    }

    private fun recordSessionFallbackPins(
        apiKeyHash: String,
        tier: AiKeyTier,
        failedModels: Collection<String>,
        workingModel: String
    ) {
        val cleanWorking = workingModel.trim()
        if (cleanWorking.isEmpty() || failedModels.isEmpty()) return
        synchronized(sessionPinLock) {
            if (lastPinnedApiKeyHash != apiKeyHash || lastPinnedTier != tier) {
                sessionPinnedFallbacks.clear()
                lastPinnedApiKeyHash = apiKeyHash
                lastPinnedTier = tier
            }
            for (failed in failedModels) {
                val key = failed.trim().lowercase(Locale.US)
                if (key.isNotEmpty() && !key.equals(cleanWorking, ignoreCase = true)) {
                    sessionPinnedFallbacks[key] = cleanWorking
                }
            }
        }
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
        responseSchema: JSONObject? = null,
        maxOutputTokens: Int? = null,
        thinkingBudgetTokens: Int? = null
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
        if (maxOutputTokens != null && maxOutputTokens > 0) {
            genConfig.put("maxOutputTokens", maxOutputTokens)
        }
        if (thinkingBudgetTokens != null && thinkingBudgetTokens >= 0) {
            genConfig.put(
                "thinkingConfig",
                JSONObject().put("thinkingBudget", thinkingBudgetTokens)
            )
        }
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

    private fun executeSingleGenerateContentRequest(
        client: OkHttpClient,
        apiKey: String,
        modelId: String,
        systemInstruction: String,
        userPrompt: String,
        temperature: Double?,
        responseMimeType: String?,
        responseSchema: JSONObject?,
        maxOutputTokens: Int?,
        thinkingBudgetTokens: Int?
    ): GeminiApiResult<String> {
        val url = buildGenerateContentUrl(modelId)
        val bodyJson = buildGenerateContentRequestBody(
            systemInstruction = systemInstruction,
            userPrompt = userPrompt,
            temperature = temperature,
            responseMimeType = responseMimeType,
            responseSchema = responseSchema,
            maxOutputTokens = maxOutputTokens,
            thinkingBudgetTokens = thinkingBudgetTokens
        )
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Accept", "application/json")
            .header("User-Agent", MapsConfig.USER_AGENT)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            client.newCall(request).execute().use { response ->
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
                    return GeminiApiResult.Error(message = redacted, httpCode = response.code)
                }
                val text = extractTextFromGeminiRestResponse(rawBody)
                if (text.isBlank()) {
                    return GeminiApiResult.Error(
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

    private suspend fun executeGenerateContent(
        modelId: String,
        systemInstruction: String,
        userPrompt: String,
        temperature: Double? = null,
        responseMimeType: String? = null,
        responseSchema: JSONObject? = null,
        apiKeyOverride: String? = null,
        tier: AiKeyTier = RadarAppState.aiModelOverrides.value.aiKeyTier,
        isStructuredJsonTask: Boolean = !responseMimeType.isNullOrBlank() || responseSchema != null,
        isBackgroundTagging: Boolean = false
    ): GeminiApiResult<String> = withContext(Dispatchers.IO) {
        val apiKey = ApiKeyVault.sanitizeApiKey(apiKeyOverride ?: ApiKeyVault.effectiveGeminiApiKey())
            ?: return@withContext GeminiApiResult.MissingKey()

        val apiKeyHash = sha256Hex(apiKey)
        val pinnedSnapshot = snapshotSessionPinsForScope(apiKeyHash, tier)
        val effectiveRequested = if (isBackgroundTagging) {
            AiModelOverrides.effectiveTaggingModelIdForTier(modelId, tier)
        } else {
            AiModelOverrides.effectiveCopilotModelIdForTier(modelId, tier)
        }
        val modelChain = resolveSessionFallbackModelChain(
            requestedModelId = modelId,
            tier = tier,
            isBackgroundTagging = isBackgroundTagging,
            sessionPinnedFallbacks = pinnedSnapshot
        )

        val failedModels = mutableListOf<String>()
        var lastError: GeminiApiResult.Error? = null

        for ((index, candidateModelId) in modelChain.withIndex()) {
            val policy = resolveAiTierExecutionPolicy(
                configuredTier = tier,
                modelId = candidateModelId,
                isStructuredJsonTask = isStructuredJsonTask,
                isBackgroundTagging = isBackgroundTagging
            )
            val callClient = httpClient.newBuilder()
                .connectTimeout(policy.connectTimeoutSec, TimeUnit.SECONDS)
                .readTimeout(policy.readTimeoutSec, TimeUnit.SECONDS)
                .callTimeout(policy.callTimeoutSec, TimeUnit.SECONDS)
                .build()

            var attemptResult = executeSingleGenerateContentRequest(
                client = callClient,
                apiKey = apiKey,
                modelId = candidateModelId,
                systemInstruction = systemInstruction,
                userPrompt = userPrompt,
                temperature = temperature,
                responseMimeType = responseMimeType,
                responseSchema = responseSchema,
                maxOutputTokens = policy.maxOutputTokens,
                thinkingBudgetTokens = policy.thinkingBudgetTokens
            )

            if (
                attemptResult is GeminiApiResult.Error &&
                attemptResult.httpCode == 400 &&
                policy.thinkingBudgetTokens != null
            ) {
                Log.w(
                    TAG,
                    "Gemini REST HTTP 400 with thinkingConfig on model=$candidateModelId; retrying once without thinkingConfig"
                )
                attemptResult = executeSingleGenerateContentRequest(
                    client = callClient,
                    apiKey = apiKey,
                    modelId = candidateModelId,
                    systemInstruction = systemInstruction,
                    userPrompt = userPrompt,
                    temperature = temperature,
                    responseMimeType = responseMimeType,
                    responseSchema = responseSchema,
                    maxOutputTokens = policy.maxOutputTokens,
                    thinkingBudgetTokens = null
                )
            }

            when (attemptResult) {
                is GeminiApiResult.Success -> {
                    if (failedModels.isNotEmpty()) {
                        val toPin = LinkedHashSet<String>(failedModels.size + 1)
                        toPin.add(effectiveRequested)
                        toPin.addAll(failedModels)
                        recordSessionFallbackPins(
                            apiKeyHash = apiKeyHash,
                            tier = tier,
                            failedModels = toPin,
                            workingModel = candidateModelId
                        )
                    }
                    return@withContext attemptResult
                }
                is GeminiApiResult.MissingKey -> return@withContext attemptResult
                is GeminiApiResult.Error -> {
                    lastError = attemptResult
                    val code = attemptResult.httpCode
                    val shouldCascade = when {
                        code == null -> false
                        policy.allowFreeTierFallback -> code == 403 || code == 404 || code == 429
                        else -> code == 404
                    }
                    if (!shouldCascade || index == modelChain.lastIndex) {
                        return@withContext attemptResult
                    }
                    failedModels.add(candidateModelId)
                    Log.w(
                        TAG,
                        "Gemini REST HTTP $code on model=$candidateModelId (tier=$tier); cascading to fallback=${modelChain[index + 1]}"
                    )
                }
            }
        }

        lastError ?: GeminiApiResult.Error(message = "Gemini API request failed.")
    }

    private suspend fun resolveAiModelOverrides(context: Context? = null): AiModelOverrides {
        if (!RadarAppState.isAiModelOverridesHydrated() && context != null) {
            runCatching {
                SettingsStore(context.applicationContext ?: context).getAiModelOverrides()
            }.getOrNull()?.let { return it.normalized() }
        }
        return RadarAppState.aiModelOverrides.value.normalized()
    }

    private suspend fun resolveCopilotSelection(
        overrideModelId: String? = null,
        context: Context? = null
    ): Pair<String, AiKeyTier> {
        val overrides = resolveAiModelOverrides(context)
        val tier = overrides.aiKeyTier
        val rawModel = overrideModelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: overrides.normalizedCopilotModelId
        return AiModelOverrides.effectiveCopilotModelIdForTier(rawModel, tier) to tier
    }

    private suspend fun resolveTaggingSelection(
        overrideModelId: String? = null,
        context: Context? = null
    ): Pair<String, AiKeyTier> {
        val overrides = resolveAiModelOverrides(context)
        val tier = overrides.aiKeyTier
        val rawModel = overrideModelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: overrides.normalizedTaggingModelId
        return AiModelOverrides.effectiveTaggingModelIdForTier(rawModel, tier) to tier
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
        val (activeModelId, activeTier) = resolveCopilotSelection(
            overrideModelId = modelId,
            context = context
        )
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
                responseSchema = buildBriefResponseSchema(),
                tier = activeTier,
                isStructuredJsonTask = true,
                isBackgroundTagging = false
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
            val (activeModelId, activeTier) = resolveCopilotSelection(
                overrideModelId = modelId,
                context = context
            )
            when (
                val res = executeGenerateContent(
                    modelId = activeModelId,
                    systemInstruction = COPILOT_SYSTEM_INSTRUCTION,
                    userPrompt = fullPrompt,
                    temperature = 0.4,
                    tier = activeTier,
                    isStructuredJsonTask = false,
                    isBackgroundTagging = false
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
        val batchIds = batch.map { it.id }.toSet()
        val hasBlankIds = batchIds.any { it.isBlank() }
        val modelKey = modelId?.trim()?.lowercase(Locale.US).orEmpty()

        while (true) {
            currentCoroutineContext().ensureActive()
            var ownedDeferred: CompletableDeferred<GeminiApiResult<List<EncounterTagResult>>>? = null
            var joinCall: InFlightTaggingCall? = null
            var waitDeferred: CompletableDeferred<GeminiApiResult<List<EncounterTagResult>>>? = null

            synchronized(taggingCoalesceLock) {
                val active = inFlightTaggingCall
                when {
                    active == null -> {
                        val deferred = CompletableDeferred<GeminiApiResult<List<EncounterTagResult>>>()
                        inFlightTaggingCall = InFlightTaggingCall(
                            batchIds = batchIds,
                            hasBlankIds = hasBlankIds,
                            modelKey = modelKey,
                            deferred = deferred
                        )
                        ownedDeferred = deferred
                    }
                    !hasBlankIds &&
                        !active.hasBlankIds &&
                        active.modelKey == modelKey &&
                        batchIds.all { it in active.batchIds } -> {
                        joinCall = active
                    }
                    else -> {
                        waitDeferred = active.deferred
                    }
                }
            }

            if (joinCall != null) {
                val target = joinCall!!
                val awaited = runCatching { target.deferred.await() }
                currentCoroutineContext().ensureActive()
                val coalesced = awaited.getOrNull()
                if (coalesced != null) {
                    return when (coalesced) {
                        is GeminiApiResult.Success -> {
                            if (batchIds == target.batchIds) {
                                coalesced
                            } else {
                                GeminiApiResult.Success(
                                    coalesced.value.filter { it.encounterId in batchIds }
                                )
                            }
                        }
                        is GeminiApiResult.MissingKey -> coalesced
                        is GeminiApiResult.Error -> coalesced
                    }
                }
                continue
            }

            if (waitDeferred != null) {
                runCatching { waitDeferred!!.await() }
                currentCoroutineContext().ensureActive()
                continue
            }

            val activeDeferred = ownedDeferred!!
            try {
                val prompt = buildEncounterTaggingPrompt(batch, allHistoricalEncounters)
                val (activeModelId, activeTier) = resolveTaggingSelection(
                    overrideModelId = modelId,
                    context = context
                )
                val result = when (
                    val res = executeGenerateContent(
                        modelId = activeModelId,
                        systemInstruction = ENCOUNTER_TAG_SYSTEM_INSTRUCTION,
                        userPrompt = prompt,
                        temperature = 0.2,
                        responseMimeType = "application/json",
                        responseSchema = buildEncounterTagResponseSchema(),
                        tier = activeTier,
                        isStructuredJsonTask = true,
                        isBackgroundTagging = true
                    )
                ) {
                    is GeminiApiResult.MissingKey -> res
                    is GeminiApiResult.Error -> res
                    is GeminiApiResult.Success -> runCatching {
                        GeminiApiResult.Success(parseEncounterTagsJson(stripMarkdownJsonFence(res.value)))
                    }.getOrElse { err ->
                        GeminiApiResult.Error(
                            message = ApiKeyVault.redactSecrets(
                                err.localizedMessage ?: "Failed to parse encounter tags JSON."
                            ),
                            cause = err
                        )
                    }
                }
                activeDeferred.complete(result)
                return result
            } catch (err: Throwable) {
                activeDeferred.completeExceptionally(err)
                throw err
            } finally {
                synchronized(taggingCoalesceLock) {
                    if (inFlightTaggingCall?.deferred === activeDeferred) {
                        inFlightTaggingCall = null
                    }
                }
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
        val (activeModelId, activeTier) = resolveCopilotSelection(
            overrideModelId = modelId,
            context = context
        )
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
                responseSchema = buildR8ThreatResponseSchema(),
                tier = activeTier,
                isStructuredJsonTask = true,
                isBackgroundTagging = false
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
