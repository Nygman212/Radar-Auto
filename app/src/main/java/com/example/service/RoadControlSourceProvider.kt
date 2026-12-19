package com.example.service

import android.util.Log
import com.example.BuildConfig
import com.example.sabre.AheadFilter
import com.example.state.CachedOsmRoadControl
import com.example.state.LatLngPoint
import com.example.state.RoadControlType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import kotlin.math.cos

/**
 * Dedicated road-control sync radius options (miles), intentionally independent of the
 * camera download radius tiers (`25 / 50 / 100 mi`) to keep dense-metro Overpass node queries fast.
 */
val ROAD_CONTROL_RADIUS_OPTIONS_MI: List<Int> = listOf(10, 15, 25)

/** Default regional road-control sync radius in miles. */
const val DEFAULT_ROAD_CONTROL_RADIUS_MI: Int = 15

/**
 * Pure-JVM sanitizer snapping/clamping any requested road-control fetch radius to
 * `{10, 15, 25}` miles (defaulting non-positive values to [DEFAULT_ROAD_CONTROL_RADIUS_MI]).
 */
fun sanitizeRoadControlRadiusMi(radiusMi: Int): Int = when (radiusMi) {
    10, 15, 25 -> radiusMi
    else -> when {
        radiusMi <= 0 -> DEFAULT_ROAD_CONTROL_RADIUS_MI
        radiusMi <= 12 -> 10
        radiusMi <= 19 -> 15
        else -> 25
    }
}

/**
 * Provider-agnostic request parameters for fetching read-only regional road-control nodes
 * (traffic signals and stop signs).
 */
data class RoadControlFetchRequest(
    val centerLat: Double,
    val centerLon: Double,
    val radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
    val customEndpointUrl: String? = null,
    val apiKey: String? = null,
    val queryTimeoutSec: Int = OverpassRoadControlProvider.DEFAULT_QUERY_TIMEOUT_SEC
)

/**
 * Normalized external road-control node returned by any [RoadControlSourceProvider].
 */
data class ExternalRoadControlNode(
    val id: String,
    val controlType: RoadControlType,
    val latitude: Double,
    val longitude: Double,
    val roadName: String = "",
    val providerId: String = OverpassRoadControlProvider.PROVIDER_ID,
    val sourceTag: String = ""
) {
    fun toCachedOsmRoadControl(): CachedOsmRoadControl = CachedOsmRoadControl(
        id = id,
        controlType = controlType,
        latitude = latitude,
        longitude = longitude,
        roadName = roadName
    )
}

/**
 * Non-fatal result wrapper returned by [RoadControlSourceProvider.fetchRoadControls].
 * Callers can safely keep existing cached nodes intact whenever [success] is `false`.
 */
data class RoadControlFetchResult(
    val success: Boolean,
    val nodes: List<ExternalRoadControlNode> = emptyList(),
    val providerId: String,
    val endpointUsed: String? = null,
    val endpointLabel: String? = null,
    val usedFallback: Boolean = false,
    val attempts: List<OverpassMirrorAttempt> = emptyList(),
    val errorMessage: String? = null,
    val fetchedAtMs: Long = System.currentTimeMillis()
)

/**
 * Pluggable read-only road-control source provider interface designed for zero-key sources
 * first (e.g., [OverpassRoadControlProvider]) and optional BYOK custom-key adapters later.
 */
interface RoadControlSourceProvider {
    val providerId: String
    val displayName: String
    val requiresApiKey: Boolean

    suspend fun fetchRoadControls(request: RoadControlFetchRequest): RoadControlFetchResult
}

/**
 * Zero-key OpenStreetMap Overpass implementation of [RoadControlSourceProvider].
 *
 * - Reuses the established Overpass mirror failover order (`overpass.private.coffee` ->
 *   `overpass-api.de` -> `overpass.kumi.systems`) plus optional custom endpoint override
 *   normalized via [OverpassCameraClient.normalizeCustomEndpointUrl] and optional API key header.
 * - Executes a compact **node-only** Overpass QL query (`highway=traffic_signals`,
 *   `highway=stop`, `traffic_sign=stop`) to avoid public mirror timeouts in dense metros.
 * - Uses pure-JVM query construction and JSON parsing with tight-tolerance deduplication and
 *   non-fatal offline error handling.
 */
class OverpassRoadControlProvider(
    private val httpClient: OkHttpClient = defaultHttpClient,
    private val defaultMirrors: List<String> = DEFAULT_MIRRORS
) : RoadControlSourceProvider {

    override val providerId: String = PROVIDER_ID
    override val displayName: String = DISPLAY_NAME
    override val requiresApiKey: Boolean = false

    companion object {
        private const val TAG = "OverpassRoadControl"
        const val PROVIDER_ID: String = "osm_overpass"
        const val DISPLAY_NAME: String = "OpenStreetMap Overpass"
        const val DEFAULT_QUERY_TIMEOUT_SEC: Int = 18
        const val DUPLICATE_NODE_TOLERANCE_METERS: Double = 8.0

        private const val MILES_TO_KM: Double = 1.609344
        private const val MILES_TO_METERS: Double = 1609.344
        private const val OVERPASS_CONNECT_TIMEOUT_SEC: Long = 10L
        private const val OVERPASS_READ_TIMEOUT_SEC: Long = 28L

        val DEFAULT_MIRRORS: List<String> = listOf(
            OverpassCameraClient.PRIMARY_OVERPASS_URL,
            OverpassCameraClient.FALLBACK_1_OVERPASS_URL,
            OverpassCameraClient.FALLBACK_2_OVERPASS_URL
        )

        private val BROWSER_COMPATIBLE_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Mobile Safari/537.36 RadarHUD/${BuildConfig.VERSION_NAME}"

        internal val defaultHttpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
            connectTimeoutSec = OVERPASS_CONNECT_TIMEOUT_SEC,
            readTimeoutSec = OVERPASS_READ_TIMEOUT_SEC
        )

        private class OverpassHttpException(val statusCode: Int, message: String) : IllegalStateException(message)
        private class OverpassRemarkException(val remark: String) : IllegalStateException("Overpass remark error: $remark")

        /**
         * Pure-JVM helper resolving the ordered endpoint list for a road-control fetch:
         * uses the normalized custom endpoint exclusively when configured, or falls back
         * to the established 3-mirror Overpass chain.
         */
        fun resolveEndpoints(
            customEndpointUrl: String? = null,
            mirrors: List<String> = DEFAULT_MIRRORS
        ): List<String> {
            val trimmed = customEndpointUrl?.trim().orEmpty()
            if (trimmed.isEmpty()) return mirrors
            val normalized = OverpassCameraClient.normalizeCustomEndpointUrl(trimmed)
            return if (normalized != null) listOf(normalized) else emptyList()
        }

        /**
         * Pure-JVM helper building a compact **node-only** Overpass QL query for
         * `highway=traffic_signals`, `highway=stop`, and `traffic_sign=stop` within the
         * sanitized regional bounding box (`10 / 15 / 25 mi`).
         */
        fun buildOverpassRoadControlsQuery(
            centerLat: Double,
            centerLon: Double,
            radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
            timeoutSec: Int = DEFAULT_QUERY_TIMEOUT_SEC
        ): String {
            val safeLat = (if (centerLat.isFinite()) centerLat else 0.0).coerceIn(-89.99999, 89.99999)
            val safeLon = (if (centerLon.isFinite()) centerLon else 0.0).coerceIn(-179.99999, 179.99999)
            val safeRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles)
            val safeTimeout = timeoutSec.coerceIn(5, 60)

            val radiusKm = safeRadiusMi * MILES_TO_KM
            val latDelta = radiusKm / 111.132
            val lngDelta = radiusKm / (111.412 * cos(Math.toRadians(safeLat)).coerceAtLeast(0.2))
            val south = (safeLat - latDelta).coerceIn(-89.99999, 89.99999)
            val north = (safeLat + latDelta).coerceIn(-89.99999, 89.99999)
            val west = (safeLon - lngDelta).coerceIn(-179.99999, 179.99999)
            val east = (safeLon + lngDelta).coerceIn(-179.99999, 179.99999)
            val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", south, west, north, east)

            return "[out:json][timeout:$safeTimeout];(" +
                "node[\"highway\"=\"traffic_signals\"]($bbox);" +
                "node[\"highway\"=\"stop\"]($bbox);" +
                "node[\"traffic_sign\"=\"stop\"]($bbox);" +
                ");out body;"
        }

        /**
         * Pure-JVM JSON parser converting an Overpass API response into deduplicated
         * [ExternalRoadControlNode] items:
         * - Maps `highway=traffic_signals` -> [RoadControlType.TRAFFIC_LIGHT]
         * - Maps `highway=stop` and `traffic_sign=stop` -> [RoadControlType.STOP_SIGN]
         * - Deduplicates exact node IDs and near-duplicate nodes of the same control type
         *   within [dedupeToleranceMeters] (default `8.0 m`)
         * - Safely ignores malformed payloads or incomplete elements without throwing.
         */
        fun parseOverpassRoadControlsJson(
            json: String,
            providerId: String = PROVIDER_ID,
            dedupeToleranceMeters: Double = DUPLICATE_NODE_TOLERANCE_METERS
        ): List<ExternalRoadControlNode> {
            if (json.isBlank()) return emptyList()
            val root = MiniJsonParser.parseObject(json) ?: return emptyList()
            val elements = root["elements"] as? List<*> ?: return emptyList()

            val safeTolerance = if (dedupeToleranceMeters.isFinite()) {
                dedupeToleranceMeters.coerceAtLeast(0.0)
            } else {
                DUPLICATE_NODE_TOLERANCE_METERS
            }

            val seenIds = HashSet<String>()
            val parsed = ArrayList<ExternalRoadControlNode>(elements.size)

            for (rawEl in elements) {
                val el = rawEl as? Map<*, *> ?: continue
                val elementType = (el["type"] as? String)?.trim()?.lowercase(Locale.US)
                if (!elementType.isNullOrEmpty() && elementType != "node") continue

                val idNum = asLong(el["id"]) ?: continue
                if (idNum == 0L) continue
                val lat = asDouble(el["lat"]) ?: continue
                val lon = asDouble(el["lon"]) ?: continue
                if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                    continue
                }

                val tags = el["tags"] as? Map<*, *> ?: continue
                val highway = asTrimmedString(tags["highway"]).lowercase(Locale.US)
                val trafficSign = asTrimmedString(tags["traffic_sign"]).lowercase(Locale.US)

                val classification: Pair<RoadControlType, String> = when {
                    highway == "traffic_signals" -> RoadControlType.TRAFFIC_LIGHT to "highway=traffic_signals"
                    highway == "stop" -> RoadControlType.STOP_SIGN to "highway=stop"
                    hasStopTrafficSignTag(trafficSign) -> RoadControlType.STOP_SIGN to "traffic_sign=stop"
                    else -> continue
                }

                val nodeId = "osm_rc_$idNum"
                if (!seenIds.add(nodeId)) continue

                val roadName = asTrimmedString(tags["name"])
                    .ifBlank { asTrimmedString(tags["ref"]) }
                    .ifBlank { asTrimmedString(tags["addr:street"]) }

                val candidate = ExternalRoadControlNode(
                    id = nodeId,
                    controlType = classification.first,
                    latitude = lat,
                    longitude = lon,
                    roadName = roadName,
                    providerId = providerId,
                    sourceTag = classification.second
                )

                if (safeTolerance > 0.0) {
                    val candidatePt = LatLngPoint(lat, lon)
                    val dupIdx = parsed.indexOfFirst { existing ->
                        existing.controlType == candidate.controlType &&
                            AheadFilter.haversineMeters(
                                candidatePt,
                                LatLngPoint(existing.latitude, existing.longitude)
                            ) <= safeTolerance
                    }
                    if (dupIdx >= 0) {
                        val existing = parsed[dupIdx]
                        if (existing.roadName.isBlank() && candidate.roadName.isNotBlank()) {
                            parsed[dupIdx] = existing.copy(roadName = candidate.roadName)
                        }
                        continue
                    }
                }

                parsed.add(candidate)
            }

            return parsed
        }

        internal fun inspectOverpassPayloadForErrors(rawJson: String): String? {
            if (rawJson.isBlank()) return "Empty Overpass response"
            val root = MiniJsonParser.parseObject(rawJson)
                ?: return "Invalid Overpass JSON response"
            val elements = root["elements"] as? List<*>
                ?: return "Invalid Overpass response (missing elements array)"
            val remark = asTrimmedString(root["remark"])
            if (elements.isEmpty() && remark.isNotEmpty()) {
                val lower = remark.lowercase(Locale.US)
                if (lower.contains("runtime error") ||
                    lower.contains("timed out") ||
                    lower.contains("timeout") ||
                    lower.contains("too many requests") ||
                    lower.contains("out of memory")
                ) {
                    throw OverpassRemarkException(remark)
                }
            }
            return null
        }

        private fun hasStopTrafficSignTag(rawTrafficSign: String): Boolean {
            if (rawTrafficSign.isEmpty()) return false
            if (rawTrafficSign == "stop") return true
            val tokens = rawTrafficSign.split(';', ',')
            for (token in tokens) {
                val trimmed = token.trim()
                if (trimmed == "stop") return true
            }
            return false
        }

        private fun asTrimmedString(value: Any?): String = when (value) {
            is String -> value.trim()
            else -> ""
        }

        private fun asDouble(value: Any?): Double? = when (value) {
            is Double -> value.takeIf { it.isFinite() }
            is Long -> value.toDouble()
            is Int -> value.toDouble()
            is Number -> value.toDouble().takeIf { it.isFinite() }
            is String -> value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }

        private fun asLong(value: Any?): Long? = when (value) {
            is Long -> value
            is Int -> value.toLong()
            is Double -> if (value.isFinite()) value.toLong() else null
            is Number -> value.toLong()
            is String -> value.trim().toLongOrNull()
            else -> null
        }
    }

    override suspend fun fetchRoadControls(request: RoadControlFetchRequest): RoadControlFetchResult =
        withContext(Dispatchers.IO) {
            if (!request.centerLat.isFinite() || !request.centerLon.isFinite() ||
                request.centerLat !in -90.0..90.0 || request.centerLon !in -180.0..180.0
            ) {
                return@withContext RoadControlFetchResult(
                    success = false,
                    providerId = providerId,
                    errorMessage = "Invalid road-control fetch coordinates"
                )
            }

            val rawCustomUrl = request.customEndpointUrl?.trim().orEmpty()
            val isCustomEndpoint = rawCustomUrl.isNotEmpty()
            val endpoints = resolveEndpoints(rawCustomUrl, defaultMirrors)
            if (endpoints.isEmpty()) {
                return@withContext RoadControlFetchResult(
                    success = false,
                    providerId = providerId,
                    errorMessage = if (isCustomEndpoint) {
                        "Invalid custom Overpass endpoint URL"
                    } else {
                        "No Overpass mirrors configured"
                    }
                )
            }

            val safeRadiusMi = sanitizeRoadControlRadiusMi(request.radiusMiles)
            val query = buildOverpassRoadControlsQuery(
                centerLat = request.centerLat,
                centerLon = request.centerLon,
                radiusMiles = safeRadiusMi,
                timeoutSec = request.queryTimeoutSec
            )
            val maxDistanceMeters = safeRadiusMi * MILES_TO_METERS
            val centerPt = LatLngPoint(request.centerLat, request.centerLon)
            val cleanApiKey = ApiKeyVault.sanitizeApiKey(request.apiKey)

            val attempts = ArrayList<OverpassMirrorAttempt>(endpoints.size)
            var lastErrorMessage = "Overpass road-control request failed"

            for ((index, endpointUrl) in endpoints.withIndex()) {
                val label = if (isCustomEndpoint) {
                    OverpassCameraClient.CUSTOM_LABEL
                } else {
                    OverpassCameraClient.friendlyLabelForMirror(endpointUrl, index)
                }
                val startedNanos = System.nanoTime()

                val attempt = runCatching {
                    val formBody = FormBody.Builder()
                        .add("data", query)
                        .build()
                    val reqBuilder = Request.Builder()
                        .url(endpointUrl)
                        .header("User-Agent", BROWSER_COMPATIBLE_USER_AGENT)
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .post(formBody)
                    if (cleanApiKey != null) {
                        reqBuilder.header("Authorization", "Bearer $cleanApiKey")
                    }
                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        val code = resp.code
                        if (!resp.isSuccessful) {
                            val reason = when {
                                code == 429 -> "HTTP 429 (rate limited)"
                                code in 500..599 -> "HTTP $code (server error)"
                                else -> "HTTP $code"
                            }
                            throw OverpassHttpException(code, "Overpass $reason")
                        }
                        val body = resp.body?.string().orEmpty()
                        val structuralError = inspectOverpassPayloadForErrors(body)
                        if (structuralError != null) {
                            error(structuralError)
                        }
                        val parsed = parseOverpassRoadControlsJson(
                            json = body,
                            providerId = providerId
                        ).filter { node ->
                            AheadFilter.haversineMeters(
                                centerPt,
                                LatLngPoint(node.latitude, node.longitude)
                            ) <= maxDistanceMeters
                        }
                        code to parsed
                    }
                }

                val latencyMs = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
                if (attempt.isSuccess) {
                    val (httpCode, nodes) = attempt.getOrThrow()
                    val hadPriorFailure = attempts.any { !it.succeeded }
                    attempts.add(
                        OverpassMirrorAttempt(
                            label = label,
                            url = endpointUrl,
                            succeeded = true,
                            httpStatusCode = httpCode,
                            latencyMs = latencyMs
                        )
                    )
                    return@withContext RoadControlFetchResult(
                        success = true,
                        nodes = nodes,
                        providerId = providerId,
                        endpointUsed = endpointUrl,
                        endpointLabel = label,
                        usedFallback = !isCustomEndpoint && (hadPriorFailure || index > 0),
                        attempts = attempts.toList()
                    )
                }

                val err = attempt.exceptionOrNull()
                val httpCode = (err as? OverpassHttpException)?.statusCode
                val remark = (err as? OverpassRemarkException)?.remark
                val safeErrMsg = ApiKeyVault.redactSecrets(err?.localizedMessage.orEmpty())
                val reason = when {
                    httpCode != null -> "HTTP $httpCode"
                    remark != null -> "Overpass Remark"
                    err is java.net.SocketTimeoutException || err is java.io.InterruptedIOException -> "Timeout"
                    err is java.net.UnknownHostException -> "DNS Error"
                    err is java.net.ConnectException -> "Connect Failed"
                    err is javax.net.ssl.SSLException -> "TLS Error"
                    safeErrMsg.startsWith("Overpass remark error:", ignoreCase = true) -> "Overpass Overload"
                    else -> safeErrMsg.trim().takeIf { it.isNotBlank() }?.take(48) ?: "Request Failed"
                }
                lastErrorMessage = safeErrMsg.takeIf { it.isNotBlank() } ?: reason
                attempts.add(
                    OverpassMirrorAttempt(
                        label = label,
                        url = endpointUrl,
                        succeeded = false,
                        httpStatusCode = httpCode,
                        failureReason = reason,
                        latencyMs = latencyMs,
                        overpassRemark = remark
                    )
                )
                runCatching {
                    Log.w(
                        TAG,
                        "Overpass road-control $label mirror failed " +
                            "(${OverpassCameraClient.extractEndpointHost(endpointUrl) ?: "unknown"}, ${latencyMs}ms): $reason"
                    )
                }
            }

            val combinedError = attempts
                .joinToString(", ") { "${it.label}: ${it.failureReason ?: "Failed"}" }
                .ifBlank { lastErrorMessage }

            RoadControlFetchResult(
                success = false,
                nodes = emptyList(),
                providerId = providerId,
                attempts = attempts.toList(),
                errorMessage = ApiKeyVault.redactSecrets(combinedError)
            )
        }
}

/**
 * Lightweight, zero-Android-dependency pure-Kotlin JSON parser so Overpass road-control
 * payload parsing runs deterministically in pure-JVM unit tests without Robolectric or
 * `org.json` Android stubs. Never throws on malformed input.
 */
internal object MiniJsonParser {
    private const val MAX_DEPTH = 64

    fun parseObject(input: String): Map<String, Any?>? {
        val parser = Cursor(input)
        val parsed = parser.parseRoot()
        return parsed as? Map<String, Any?>
    }

    private class Cursor(private val s: String) {
        private var pos: Int = 0
        private val len: Int = s.length

        fun parseRoot(): Any? {
            skipWs()
            if (pos >= len) return null
            val value = parseValue(0) ?: return null
            skipWs()
            return if (pos == len) value else null
        }

        private fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) return null
            skipWs()
            if (pos >= len) return null
            return when (s[pos]) {
                '{' -> parseObj(depth + 1)
                '[' -> parseArr(depth + 1)
                '"' -> parseStr()
                't' -> if (consumeLiteral("true")) true else null
                'f' -> if (consumeLiteral("false")) false else null
                'n' -> if (consumeLiteral("null")) NULL_SENTINEL else null
                '-', in '0'..'9' -> parseNumber()
                else -> null
            }
        }

        private fun parseObj(depth: Int): Map<String, Any?>? {
            if (s[pos] != '{') return null
            pos++
            skipWs()
            val map = LinkedHashMap<String, Any?>()
            if (pos < len && s[pos] == '}') {
                pos++
                return map
            }
            while (pos < len) {
                skipWs()
                if (pos >= len || s[pos] != '"') return null
                val key = parseStr() ?: return null
                skipWs()
                if (pos >= len || s[pos] != ':') return null
                pos++
                val rawVal = parseValue(depth) ?: return null
                map[key] = if (rawVal === NULL_SENTINEL) null else rawVal
                skipWs()
                if (pos >= len) return null
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseArr(depth: Int): List<Any?>? {
            if (s[pos] != '[') return null
            pos++
            skipWs()
            val list = ArrayList<Any?>()
            if (pos < len && s[pos] == ']') {
                pos++
                return list
            }
            while (pos < len) {
                val rawVal = parseValue(depth) ?: return null
                list.add(if (rawVal === NULL_SENTINEL) null else rawVal)
                skipWs()
                if (pos >= len) return null
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseStr(): String? {
            if (s[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < len) {
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= len) return null
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > len) return null
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    c.code < 0x20 -> return null
                    else -> sb.append(c)
                }
            }
            return null
        }

        private fun parseNumber(): Number? {
            val start = pos
            if (pos < len && s[pos] == '-') pos++
            if (pos >= len || s[pos] !in '0'..'9') return null
            if (s[pos] == '0') {
                pos++
            } else {
                while (pos < len && s[pos] in '0'..'9') pos++
            }
            var isFloating = false
            if (pos < len && s[pos] == '.') {
                isFloating = true
                pos++
                if (pos >= len || s[pos] !in '0'..'9') return null
                while (pos < len && s[pos] in '0'..'9') pos++
            }
            if (pos < len && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloating = true
                pos++
                if (pos < len && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= len || s[pos] !in '0'..'9') return null
                while (pos < len && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            return if (isFloating) {
                token.toDoubleOrNull()?.takeIf { it.isFinite() }
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()?.takeIf { it.isFinite() }
            }
        }

        private fun consumeLiteral(literal: String): Boolean {
            if (!s.startsWith(literal, startIndex = pos)) return false
            pos += literal.length
            return true
        }

        private fun skipWs() {
            while (pos < len) {
                when (s[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }
    }

    private val NULL_SENTINEL = Any()
}
