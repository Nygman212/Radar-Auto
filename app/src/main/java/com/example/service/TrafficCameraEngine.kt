package com.example.service

import android.content.Context
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.BuildConfig
import com.example.db.RadarAlertDatabase
import com.example.db.TrafficCameraDao
import com.example.db.TrafficCameraEntity
import com.example.lockout.LockoutEngine
import com.example.sabre.AheadFilter
import com.example.state.ActiveCameraAlert
import com.example.state.DetectorGpsPoi
import com.example.state.DetectorGpsPoiType
import com.example.state.FavoriteDestination
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteSlotType
import com.example.state.GeoLockoutRule
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraDbStatus
import com.example.state.TrafficCameraType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Shared Overpass HTTP request policy & per-endpoint sequential circuit breaker used by both
 * [OverpassCameraClient] and [OverpassRoadControlProvider]:
 * - Uses a descriptive, non-spoofed app `User-Agent` (`RadarHUD/<versionName> (Android; contact=support@radarhud.app)`).
 * - Sends `Accept` for JSON with wildcard fallback and explicit
 *   `Content-Type: application/x-www-form-urlencoded; charset=UTF-8` with URL-encoded `data=<query>`.
 * - Prioritizes the regional North America mirror (`https://ovp.dresel.systems/api-na/interpreter`)
 *   whenever query coordinates fall inside the North America bounding box, followed by
 *   `https://overpass.private.coffee/api/interpreter`, `https://overpass-api.de/api/interpreter`,
 *   and `https://maps.mail.ru/osm/tools/overpass/api/interpreter` (excluding the NA-only extract
 *   outside North America).
 * - Tracks per-endpoint cooldowns and backoff: `HTTP 429` honors `Retry-After` (minimum `30 s`), while
 *   `HTTP 406` applies escalating client-rejection backoff (`6 hours` base, doubling across repeated
 *   strikes up to `24 hours` and honoring `Retry-After`; cleared on manual retry or app restart) plus
 *   inter-mirror failover backoff so background syncs never hammer a rejecting mirror.
 * - Pre-detects leading `<?xml` / `<html` error bodies prior to JSON parsing so logs record clean
 *   structured statuses instead of raw markup or JSON parser exceptions.
 */
object OverpassEndpointCircuitBreaker {
    const val NA_OVERPASS_URL: String = "https://ovp.dresel.systems/api-na/interpreter"
    const val PRIMARY_OVERPASS_URL: String = "https://overpass.private.coffee/api/interpreter"
    const val FALLBACK_1_OVERPASS_URL: String = "https://overpass-api.de/api/interpreter"
    const val FALLBACK_2_OVERPASS_URL: String = "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
    const val NA_BBOX_MIN_LAT: Double = 14.5
    const val NA_BBOX_MAX_LAT: Double = 84.0
    const val NA_BBOX_MIN_LON: Double = -172.0
    const val NA_BBOX_MAX_LON: Double = -50.0

    const val OVERPASS_ACCEPT_HEADER: String = "application/json, */*;q=0.8"
    const val OVERPASS_FORM_CONTENT_TYPE: String = "application/x-www-form-urlencoded; charset=UTF-8"
    const val RATE_LIMIT_MIN_BACKOFF_MS: Long = 30_000L
    const val RATE_LIMIT_MAX_BACKOFF_MS: Long = 30L * 60L * 1_000L
    const val CLIENT_REJECTION_406_COOLDOWN_MS: Long = 6L * 60L * 60L * 1_000L
    const val HTTP_406_MAX_COOLDOWN_MS: Long = 24L * 60L * 60L * 1_000L
    const val HTTP_406_FAILOVER_BASE_BACKOFF_MS: Long = 1_500L
    const val HTTP_406_FAILOVER_MAX_BACKOFF_MS: Long = 8_000L
    const val NON_JSON_SNIPPET_MAX_CHARS: Int = 120
    private const val ERROR_BODY_INSPECT_LIMIT_CHARS: Int = 8_192

    enum class PreDetectedErrorBodyFormat(val shortLabel: String) {
        XML("XML"),
        HTML("HTML")
    }

    data class PreDetectedOverpassErrorBody(
        val format: PreDetectedErrorBodyFormat,
        val structuredStatus: String,
        val extractedRemark: String? = null
    )

    private val formMediaType = OVERPASS_FORM_CONTENT_TYPE.toMediaType()
    private val REMARK_TAG_REGEX = Regex("""<remark\b[^>]*>(.*?)</remark>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val TITLE_TAG_REGEX = Regex("""<title\b[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val STRONG_ERROR_REGEX = Regex("""<p\b[^>]*>\s*<strong\b[^>]*>\s*Error\s*</strong>\s*:?\s*(.*?)</p>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val XML_HTML_TAG_STRIP_REGEX = Regex("""<[^>]+>""")
    private val WHITESPACE_COLLAPSE_REGEX = Regex("""\s+""")

    private data class EndpointCooldownEntry(
        val untilEpochMs: Long,
        val statusCode: Int,
        val reason: String
    )

    private val cooldownByEndpointKey = ConcurrentHashMap<String, EndpointCooldownEntry>()
    private val http406StrikeCountByEndpointKey = ConcurrentHashMap<String, Int>()

    fun isWithinNorthAmericaBoundingBox(lat: Double, lon: Double): Boolean {
        return lat.isFinite() &&
            lon.isFinite() &&
            lat in NA_BBOX_MIN_LAT..NA_BBOX_MAX_LAT &&
            lon in NA_BBOX_MIN_LON..NA_BBOX_MAX_LON
    }

    fun buildUserAgent(versionName: String = BuildConfig.VERSION_NAME): String {
        val cleanVersion = versionName.trim().ifEmpty { "1.0" }
        return "RadarHUD/$cleanVersion (Android; contact=support@radarhud.app)"
    }

    fun buildUrlEncodedFormPayload(query: String): String {
        val encodedQuery = URLEncoder.encode(query.trim(), "UTF-8")
        return "data=$encodedQuery"
    }

    fun buildUrlEncodedQueryBody(query: String): RequestBody {
        return buildUrlEncodedFormPayload(query).toRequestBody(formMediaType)
    }

    /**
     * Pure-JVM Overpass HTTP POST request builder enforcing identical `User-Agent`, `Accept`
     * (JSON + wildcard fallback), `Content-Type: application/x-www-form-urlencoded; charset=UTF-8`,
     * optional `Authorization: Bearer` header, and UTF-8 URL-encoded `data=<query>` form body across
     * both [OverpassCameraClient] and [OverpassRoadControlProvider].
     */
    fun buildOverpassPostRequest(
        endpointUrl: String,
        query: String,
        apiKey: String? = null,
        userAgent: String = buildUserAgent()
    ): Request {
        val requestBody = buildUrlEncodedQueryBody(query)
        val cleanUserAgent = userAgent.trim().ifEmpty { buildUserAgent() }
        val cleanApiKey = ApiKeyVault.sanitizeApiKey(apiKey)
        val requestBuilder = Request.Builder()
            .url(endpointUrl)
            .header("User-Agent", cleanUserAgent)
            .header("Accept", OVERPASS_ACCEPT_HEADER)
            .header("Content-Type", OVERPASS_FORM_CONTENT_TYPE)
            .post(requestBody)
        if (cleanApiKey != null) {
            requestBuilder.header("Authorization", "Bearer $cleanApiKey")
        }
        return requestBuilder.build()
    }

    fun parseRetryAfterDelayMs(
        retryAfterHeader: String?,
        minBackoffMs: Long = RATE_LIMIT_MIN_BACKOFF_MS
    ): Long {
        val safeMin = minBackoffMs.coerceAtLeast(1_000L)
        val trimmed = retryAfterHeader?.trim().orEmpty()
        val parsedSeconds = trimmed.toLongOrNull()
        if (parsedSeconds != null && parsedSeconds > 0L) {
            return (parsedSeconds * 1_000L).coerceIn(safeMin, RATE_LIMIT_MAX_BACKOFF_MS)
        }
        return safeMin
    }

    fun computeHttp406CooldownMs(
        strikeCount: Int,
        baseCooldownMs: Long = CLIENT_REJECTION_406_COOLDOWN_MS,
        retryAfterHeader: String? = null
    ): Long {
        val safeBase = baseCooldownMs.coerceAtLeast(RATE_LIMIT_MIN_BACKOFF_MS)
        val maxCap = maxOf(safeBase, HTTP_406_MAX_COOLDOWN_MS)
        val multiplier = when {
            strikeCount <= 1 -> 1L
            strikeCount == 2 -> 2L
            else -> 4L
        }
        val escalated = (safeBase * multiplier).coerceIn(safeBase, maxCap)
        val retryAfterSeconds = retryAfterHeader?.trim()?.toLongOrNull()
        return if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
            maxOf(escalated, (retryAfterSeconds * 1_000L).coerceAtMost(maxCap))
        } else {
            escalated
        }
    }

    fun computeHttp406FailoverBackoffMs(
        attemptIndex: Int,
        baseBackoffMs: Long = HTTP_406_FAILOVER_BASE_BACKOFF_MS
    ): Long {
        if (attemptIndex <= 0) return 0L
        val safeBase = baseBackoffMs.coerceAtLeast(250L)
        val shift = (attemptIndex - 1).coerceIn(0, 3)
        return (safeBase shl shift).coerceAtMost(maxOf(safeBase, HTTP_406_FAILOVER_MAX_BACKOFF_MS))
    }

    /**
     * Pure-JVM pre-detector for leading `<?xml` / `<html` (and `<!DOCTYPE html` / `<osm` / `<remark`)
     * error bodies executed prior to JSON parsing so sync logs record structured statuses rather than
     * raw markup dumps or JSON parser exceptions.
     */
    fun preDetectLeadingXmlOrHtmlErrorBody(
        rawBody: String,
        httpStatusCode: Int? = null
    ): PreDetectedOverpassErrorBody? {
        if (rawBody.isEmpty()) return null
        val trimmed = rawBody.trimStart { it.isWhitespace() || it == '\uFEFF' }
        if (trimmed.isEmpty()) return null

        val isXml = trimmed.startsWith("<?xml", ignoreCase = true) ||
            trimmed.startsWith("<osm", ignoreCase = true) ||
            trimmed.startsWith("<remark", ignoreCase = true)
        val isHtml = !isXml && (
            trimmed.startsWith("<html", ignoreCase = true) ||
                trimmed.startsWith("<!doctype html", ignoreCase = true) ||
                (trimmed.startsWith("<!doctype", ignoreCase = true) &&
                    trimmed.take(256).contains("<html", ignoreCase = true))
            )
        if (!isXml && !isHtml) return null

        val format = if (isXml) PreDetectedErrorBodyFormat.XML else PreDetectedErrorBodyFormat.HTML
        val inspectWindow = if (trimmed.length <= ERROR_BODY_INSPECT_LIMIT_CHARS) {
            trimmed
        } else {
            trimmed.substring(0, ERROR_BODY_INSPECT_LIMIT_CHARS)
        }
        val rawExtracted = REMARK_TAG_REGEX.find(inspectWindow)?.groupValues?.getOrNull(1)
            ?: STRONG_ERROR_REGEX.find(inspectWindow)?.groupValues?.getOrNull(1)
            ?: TITLE_TAG_REGEX.find(inspectWindow)?.groupValues?.getOrNull(1)
        val extractedRemark = rawExtracted
            ?.let { stripMarkupAndEntities(it) }
            ?.takeIf { it.isNotEmpty() }
            ?.take(160)

        val subtype = classifyStructuredErrorSubtype(extractedRemark, httpStatusCode)
        val prefix = if (httpStatusCode != null) "HTTP $httpStatusCode " else "Overpass "
        val structuredStatus = if (subtype != null) {
            "$prefix${format.shortLabel} Error ($subtype)"
        } else {
            "$prefix${format.shortLabel} Error Body"
        }
        return PreDetectedOverpassErrorBody(
            format = format,
            structuredStatus = structuredStatus,
            extractedRemark = extractedRemark
        )
    }

    private fun stripMarkupAndEntities(raw: String): String {
        if (raw.isBlank()) return ""
        val withoutTags = XML_HTML_TAG_STRIP_REGEX.replace(raw, " ")
        val unescaped = withoutTags
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
        return WHITESPACE_COLLAPSE_REGEX.replace(unescaped, " ").trim()
    }

    private fun classifyStructuredErrorSubtype(
        extractedRemark: String?,
        httpStatusCode: Int?
    ): String? {
        if (httpStatusCode == 406) return "Client Rejected"
        if (httpStatusCode == 429) return "Rate Limited"
        val lower = extractedRemark?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            lower.contains("timed out") || lower.contains("timeout") || lower.contains("504") ->
                "Overpass Timeout"
            lower.contains("too many requests") || lower.contains("rate_limited") ||
                lower.contains("rate limit") || lower.contains("429") ->
                "Overpass Rate Limit"
            lower.contains("out of memory") ->
                "Overpass OOM"
            lower.contains("not acceptable") || lower.contains("406") ->
                "Client Rejected"
            lower.contains("runtime error") ->
                "Overpass Runtime Error"
            lower.contains("502") || lower.contains("bad gateway") ->
                "Bad Gateway"
            lower.contains("503") || lower.contains("service unavailable") ->
                "Service Unavailable"
            else -> null
        }
    }

    fun formatNonJsonPayloadDiagnostic(
        httpStatusCode: Int,
        contentType: String?,
        rawBody: String,
        maxSnippetChars: Int = NON_JSON_SNIPPET_MAX_CHARS
    ): String {
        val safeType = contentType?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
        val safeLimit = maxSnippetChars.coerceIn(16, NON_JSON_SNIPPET_MAX_CHARS)
        val flattened = rawBody
            .trim()
            .replace(WHITESPACE_COLLAPSE_REGEX, " ")
        val snippet = if (flattened.isEmpty()) {
            "<empty>"
        } else if (flattened.length <= safeLimit) {
            flattened
        } else {
            flattened.take((safeLimit - 1).coerceAtLeast(1)) + "…"
        }
        return "Non-JSON Overpass payload (HTTP $httpStatusCode, Content-Type=$safeType): $snippet"
    }

    private fun normalizeEndpointKey(endpointUrl: String): String =
        endpointUrl.trim().lowercase(Locale.US)

    fun activeCooldownReason(
        endpointUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val key = normalizeEndpointKey(endpointUrl)
        val entry = cooldownByEndpointKey[key] ?: return null
        val remainingMs = entry.untilEpochMs - nowMs
        if (remainingMs <= 0L) {
            cooldownByEndpointKey.remove(key, entry)
            return null
        }
        val remainingSec = ((remainingMs + 999L) / 1_000L).coerceAtLeast(1L)
        return "${entry.reason} (cooldown ${remainingSec}s)"
    }

    fun activeCooldownStatusCode(
        endpointUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ): Int? {
        val key = normalizeEndpointKey(endpointUrl)
        val entry = cooldownByEndpointKey[key] ?: return null
        if (entry.untilEpochMs <= nowMs) {
            cooldownByEndpointKey.remove(key, entry)
            return null
        }
        return entry.statusCode
    }

    fun recordHttp429(
        endpointUrl: String,
        retryAfterHeader: String?,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val delayMs = parseRetryAfterDelayMs(retryAfterHeader, RATE_LIMIT_MIN_BACKOFF_MS)
        val key = normalizeEndpointKey(endpointUrl)
        cooldownByEndpointKey[key] = EndpointCooldownEntry(
            untilEpochMs = nowMs + delayMs,
            statusCode = 429,
            reason = "HTTP 429"
        )
        return delayMs
    }

    fun recordHttp406(
        endpointUrl: String,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = CLIENT_REJECTION_406_COOLDOWN_MS,
        retryAfterHeader: String? = null
    ): Long {
        val key = normalizeEndpointKey(endpointUrl)
        val nextStrikes = ((http406StrikeCountByEndpointKey[key] ?: 0) + 1).coerceAtMost(16)
        http406StrikeCountByEndpointKey[key] = nextStrikes
        val effectiveCooldown = computeHttp406CooldownMs(
            strikeCount = nextStrikes,
            baseCooldownMs = cooldownMs,
            retryAfterHeader = retryAfterHeader
        )
        cooldownByEndpointKey[key] = EndpointCooldownEntry(
            untilEpochMs = nowMs + effectiveCooldown,
            statusCode = 406,
            reason = "HTTP 406"
        )
        return effectiveCooldown
    }

    fun recordSuccess(endpointUrl: String) {
        val key = normalizeEndpointKey(endpointUrl)
        cooldownByEndpointKey.remove(key)
        http406StrikeCountByEndpointKey.remove(key)
    }

    fun clearClientRejectionCooldownsForManualRetry() {
        val iterator = cooldownByEndpointKey.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.statusCode == 406) {
                iterator.remove()
            }
        }
    }

    internal fun clearAllForTesting() {
        cooldownByEndpointKey.clear()
        http406StrikeCountByEndpointKey.clear()
    }
}

/**
 * Record of a single Overpass mirror attempt during a regional camera refresh.
 */
data class OverpassMirrorAttempt(
    val label: String,
    val url: String,
    val succeeded: Boolean,
    val httpStatusCode: Int? = null,
    val failureReason: String? = null,
    val latencyMs: Long = 0L,
    val overpassRemark: String? = null
)

/**
 * Detailed outcome from [OverpassCameraClient.fetchRegionalCamerasDetailed], preserving
 * per-endpoint attempt diagnostics alongside the winning mirror label.
 */
data class OverpassFetchOutcome(
    val success: Boolean,
    val cameras: List<TrafficCamera>,
    val mirrorUsed: String? = null,
    val mirrorLabel: String? = null,
    val usedFallback: Boolean = false,
    val attempts: List<OverpassMirrorAttempt> = emptyList(),
    val errorMessage: String? = null
)

/**
 * Outcome of a direct regional OpenStreetMap Overpass camera download.
 * When [success] is `false`, the existing offline Room cache is preserved untouched.
 */
data class RegionalCameraRefreshResult(
    val success: Boolean,
    val cameras: List<TrafficCamera>,
    val counts: TrafficCameraDbStatus,
    val updatedAtMs: Long,
    val mirrorUsed: String? = null,
    val errorMessage: String? = null,
    val mirrorLabel: String? = null,
    val usedFallback: Boolean = false,
    val attempts: List<OverpassMirrorAttempt> = emptyList()
) {
    /**
     * Concise, human-friendly status message naming only short Primary/Fallback server labels
     * for inline Settings feedback.
     */
    fun formatUserStatusMessage(
        radiusMiles: Int,
        centerSourceLabel: String,
        isWeeklyAutoRefresh: Boolean = false
    ): String {
        if (success) {
            val resolvedLabel = mirrorLabel
                ?: OverpassCameraClient.friendlyLabelForMirror(
                    mirrorUrl = mirrorUsed.orEmpty(),
                    index = if (usedFallback) 1 else 0
                )
            val endpointSummary = if (usedFallback) {
                "$resolvedLabel server after Primary failed"
            } else {
                "$resolvedLabel server"
            }
            return if (isWeeklyAutoRefresh) {
                "Weekly Wi-Fi sync complete (${counts.totalCameraCount} cameras • ${radiusMiles} mi via $centerSourceLabel • $endpointSummary)"
            } else {
                "Downloaded ${counts.totalCameraCount} cameras (${radiusMiles} mi via $centerSourceLabel • $endpointSummary)"
            }
        }

        val failedLabels = attempts
            .filterNot { it.succeeded }
            .map { it.label }
            .distinct()
            .ifEmpty {
                listOf(
                    OverpassCameraClient.PRIMARY_LABEL,
                    OverpassCameraClient.FALLBACK_1_LABEL,
                    OverpassCameraClient.FALLBACK_2_LABEL
                )
            }

        val failureLead = when (failedLabels.size) {
            1 -> "${failedLabels[0]} server failed"
            2 -> "${failedLabels[0]} and ${failedLabels[1]} servers failed"
            else -> "${failedLabels.dropLast(1).joinToString(", ")} and ${failedLabels.last()} servers failed"
        }
        return "$failureLead — kept ${counts.totalCameraCount} cached camera(s)."
    }

    /**
     * Concise comma-separated per-attempt failure summary for Diagnostics
     * (e.g., `Primary: HTTP 504, Fallback 1: HTTP 406, Fallback 2: Timeout`).
     */
    fun formatPerAttemptFailureSummary(): String? {
        val failedAttempts = attempts.filterNot { it.succeeded }
        if (failedAttempts.isNotEmpty()) {
            return failedAttempts.joinToString(", ") { attempt ->
                val detail = attempt.failureReason?.takeIf { it.isNotBlank() }
                    ?: attempt.httpStatusCode?.let { "HTTP $it" }
                    ?: "Failed"
                "${attempt.label}: $detail"
            }
        }
        return errorMessage?.takeIf { it.isNotBlank() }
    }

    /**
     * Compact technical attempt trace for Diagnostics event logs (e.g., `Primary [HTTP 429] -> Fallback 1 [OK]`).
     */
    fun formatTechnicalAttemptsSummary(): String {
        if (attempts.isEmpty()) {
            return errorMessage ?: mirrorLabel ?: "No attempts"
        }
        return attempts.joinToString(" -> ") { attempt ->
            val detail = when {
                attempt.succeeded -> "OK"
                attempt.httpStatusCode != null -> "HTTP ${attempt.httpStatusCode}"
                !attempt.failureReason.isNullOrBlank() -> attempt.failureReason
                else -> "Failed"
            }
            "${attempt.label} [$detail]"
        }
    }
}

/**
 * Resolved center coordinates and provenance label for a regional Overpass camera download.
 */
data class ResolvedCameraCenter(
    val location: Location,
    val sourceLabel: String
)

/**
 * Network policy helper enforcing unmetered Wi-Fi gating for automatic weekly background
 * camera cache refreshes while leaving manual refreshes available on both Wi-Fi and cellular.
 */
object CameraNetworkPolicy {
    fun isOnUnmeteredWifi(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
            val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val notMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                !cm.isActiveNetworkMetered
            isWifi && hasInternet && notMetered
        }.getOrDefault(false)
    }
}

/**
 * Resolves the regional camera download center around the active GPS fix, falling back to
 * saved Home coordinates (and then last known valid GPS coordinates) when no live fix is active.
 */
object CameraLocationResolver {
    fun isValidLatLng(lat: Double?, lng: Double?): Boolean {
        return lat != null &&
            lng != null &&
            lat.isFinite() &&
            lng.isFinite() &&
            lat in -90.0..90.0 &&
            lng in -180.0..180.0 &&
            (abs(lat) > 1e-5 || abs(lng) > 1e-5)
    }

    fun resolveDownloadCenter(
        currentLocation: Location?,
        favorites: List<FavoriteDestination>,
        settings: RadarHudSettings
    ): ResolvedCameraCenter? {
        if (currentLocation != null && isValidLatLng(currentLocation.latitude, currentLocation.longitude)) {
            return ResolvedCameraCenter(
                location = Location(currentLocation),
                sourceLabel = "GPS"
            )
        }

        val home = favorites.firstOrNull {
            it.slotType == FavoriteSlotType.HOME || it.id == FavoriteDestinationsStore.HOME_ID
        }
        if (home != null) {
            val dest = home.toRoutingDestination()
            if (isValidLatLng(dest.lat, dest.lng)) {
                val homeLoc = Location("saved_home").apply {
                    latitude = dest.lat
                    longitude = dest.lng
                }
                return ResolvedCameraCenter(
                    location = homeLoc,
                    sourceLabel = "Home"
                )
            }
        }

        val lastLat = settings.lastValidGpsLat
        val lastLng = settings.lastValidGpsLng
        if (isValidLatLng(lastLat, lastLng) && lastLat != null && lastLng != null) {
            val lastLoc = Location("last_known").apply {
                latitude = lastLat
                longitude = lastLng
            }
            return ResolvedCameraCenter(
                location = lastLoc,
                sourceLabel = "Last GPS"
            )
        }

        return null
    }
}

/**
 * Direct OpenStreetMap Overpass API client fetching regional speed and red-light enforcement
 * cameras across all three OSM schemas using exact `=` indexed tag selectors:
 * - `node["highway"="speed_camera"]`
 * - `node["highway"="red_light_camera"]`
 * - `relation["type"="enforcement"]["enforcement"="maxspeed"|"traffic_signals"|"red_light"]`
 *
 * Prioritizes the North America Overpass mirror (`https://ovp.dresel.systems/api-na/interpreter`)
 * first when query coordinates lie inside the NA bounding box, failing over across
 * `overpass.private.coffee`, `overpass-api.de`, and `maps.mail.ru/osm/tools/overpass` with the
 * RadarHUD custom `User-Agent`, `HTTP 406` backoff, leading `<?xml` / `<html` error-body
 * pre-detection, and non-destructive error handling.
 */
object OverpassCameraClient {
    private const val TAG = "OverpassCameraClient"
    const val PRIMARY_LABEL = "Primary"
    const val FALLBACK_LABEL = "Fallback"
    const val FALLBACK_1_LABEL = "Fallback 1"
    const val FALLBACK_2_LABEL = "Fallback 2"
    const val FALLBACK_3_LABEL = "Fallback 3"
    const val CUSTOM_LABEL = "Custom"
    const val NA_OVERPASS_URL = OverpassEndpointCircuitBreaker.NA_OVERPASS_URL
    const val PRIMARY_OVERPASS_URL = OverpassEndpointCircuitBreaker.PRIMARY_OVERPASS_URL
    const val FALLBACK_1_OVERPASS_URL = OverpassEndpointCircuitBreaker.FALLBACK_1_OVERPASS_URL
    const val FALLBACK_2_OVERPASS_URL = OverpassEndpointCircuitBreaker.FALLBACK_2_OVERPASS_URL
    const val FALLBACK_OVERPASS_URL = FALLBACK_1_OVERPASS_URL
    val OVERPASS_MIRRORS: List<String> = listOf(
        PRIMARY_OVERPASS_URL,
        FALLBACK_1_OVERPASS_URL,
        FALLBACK_2_OVERPASS_URL
    )
    val NA_OVERPASS_MIRRORS: List<String> = listOf(
        NA_OVERPASS_URL,
        PRIMARY_OVERPASS_URL,
        FALLBACK_1_OVERPASS_URL,
        FALLBACK_2_OVERPASS_URL
    )

    private const val KPH_TO_MPH = 0.62137119
    private const val MILES_TO_KM = 1.609344
    private const val MILES_TO_METERS = 1609.344
    private const val OVERPASS_QUERY_TIMEOUT_SEC = 25
    private const val OVERPASS_READ_TIMEOUT_SEC = 35L
    private const val TRANSIENT_FAILOVER_BACKOFF_MS = 1_000L
    internal val APP_USER_AGENT: String
        get() = OverpassEndpointCircuitBreaker.buildUserAgent()

    internal val defaultHttpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 10L,
        readTimeoutSec = OVERPASS_READ_TIMEOUT_SEC
    )

    private val SCHEME_PREFIX_REGEX = Regex("""^(https?)://""", RegexOption.IGNORE_CASE)

    /**
     * Normalizes a custom Overpass URL:
     * - Trims surrounding whitespace.
     * - Lowercases `http://` or `https://` schemes (fixing mobile auto-capitalized `Https://`).
     * - Auto-appends `/api/interpreter` on bare host URLs (empty or `/` path).
     * - Appends `/interpreter` when the path ends with `/api` or `/api-na`.
     * - Never duplicates `/interpreter` when already present (and collapses duplicate trailing segments).
     */
    fun normalizeCustomEndpointUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val schemeLowered = SCHEME_PREFIX_REGEX.replace(trimmed) { match ->
            "${match.groupValues[1].lowercase(Locale.US)}://"
        }
        val parsed = schemeLowered.toHttpUrlOrNull() ?: return null
        if (!parsed.scheme.equals("https", ignoreCase = true) &&
            !parsed.scheme.equals("http", ignoreCase = true)
        ) {
            return null
        }
        if (parsed.host.isBlank()) return null

        val nonEmptySegments = parsed.pathSegments
            .filter { it.isNotEmpty() }
            .toMutableList()

        // Collapse any accidental duplicate trailing `/interpreter/interpreter` segments.
        while (nonEmptySegments.size >= 2 &&
            nonEmptySegments.last().equals("interpreter", ignoreCase = true) &&
            nonEmptySegments[nonEmptySegments.lastIndex - 1].equals("interpreter", ignoreCase = true)
        ) {
            nonEmptySegments.removeAt(nonEmptySegments.lastIndex)
        }

        val normalizedSegments = when {
            nonEmptySegments.isEmpty() -> listOf("api", "interpreter")
            nonEmptySegments.last().equals("interpreter", ignoreCase = true) -> {
                nonEmptySegments[nonEmptySegments.lastIndex] = "interpreter"
                nonEmptySegments
            }
            nonEmptySegments.last().equals("api", ignoreCase = true) ||
                nonEmptySegments.last().equals("api-na", ignoreCase = true) -> {
                nonEmptySegments.add("interpreter")
                nonEmptySegments
            }
            else -> nonEmptySegments
        }

        val builder = parsed.newBuilder()
            .scheme(parsed.scheme.lowercase(Locale.US))
            .encodedPath("/")
        for (segment in normalizedSegments) {
            builder.addPathSegment(segment)
        }
        return builder.build().toString()
    }

    fun isValidCustomEndpointInput(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        return trimmed.isEmpty() || normalizeCustomEndpointUrl(trimmed) != null
    }

    fun extractEndpointHost(rawUrl: String?): String? {
        val normalized = normalizeCustomEndpointUrl(rawUrl) ?: rawUrl?.trim().orEmpty()
        if (normalized.isEmpty()) return null
        return normalized.toHttpUrlOrNull()?.host?.takeIf { it.isNotBlank() }
    }

    fun isWithinNorthAmericaBoundingBox(lat: Double, lng: Double): Boolean =
        OverpassEndpointCircuitBreaker.isWithinNorthAmericaBoundingBox(lat, lng)

    /**
     * Prioritizes [NA_OVERPASS_URL] (`https://ovp.dresel.systems/api-na/interpreter`) first when
     * `([lat], [lng])` lies inside the North America bounding box (`dresel` -> `private.coffee` ->
     * `overpass-api.de` -> `maps.mail.ru`), while excluding the NA-only extract mirror outside
     * North America (`private.coffee` -> `overpass-api.de` -> `maps.mail.ru`) and leaving custom
     * test/local endpoint lists intact.
     */
    fun prioritizeMirrorsForCoordinates(
        lat: Double,
        lng: Double,
        baseMirrors: List<String> = OVERPASS_MIRRORS
    ): List<String> {
        if (baseMirrors.isEmpty()) return emptyList()
        val dedupedBase = ArrayList<String>(baseMirrors.size)
        val seenKeys = HashSet<String>(baseMirrors.size)
        for (raw in baseMirrors) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty() && seenKeys.add(trimmed.lowercase(Locale.US))) {
                dedupedBase.add(trimmed)
            }
        }
        if (dedupedBase.isEmpty()) return emptyList()
        if (!lat.isFinite() || !lng.isFinite()) {
            val nonNaOnly = dedupedBase.filterNot { it.equals(NA_OVERPASS_URL, ignoreCase = true) }
            return nonNaOnly.ifEmpty { dedupedBase }
        }
        val inNorthAmerica = isWithinNorthAmericaBoundingBox(lat, lng)
        if (!inNorthAmerica) {
            return dedupedBase.filterNot { it.equals(NA_OVERPASS_URL, ignoreCase = true) }
        }
        val usesStandardMirrorPool = dedupedBase.any { url ->
            url.equals(NA_OVERPASS_URL, ignoreCase = true) ||
                url.equals(PRIMARY_OVERPASS_URL, ignoreCase = true) ||
                url.equals(FALLBACK_1_OVERPASS_URL, ignoreCase = true) ||
                url.equals(FALLBACK_2_OVERPASS_URL, ignoreCase = true)
        }
        if (!usesStandardMirrorPool) {
            return dedupedBase
        }
        val ordered = ArrayList<String>(dedupedBase.size + 1)
        ordered.add(NA_OVERPASS_URL)
        for (url in dedupedBase) {
            if (!url.equals(NA_OVERPASS_URL, ignoreCase = true)) {
                ordered.add(url)
            }
        }
        return ordered
    }

    fun resolveEffectiveMirrors(
        customEndpointUrl: String?,
        defaultMirrors: List<String> = OVERPASS_MIRRORS,
        lat: Double = Double.NaN,
        lng: Double = Double.NaN
    ): List<String> {
        val custom = normalizeCustomEndpointUrl(customEndpointUrl)
        if (custom != null) return listOf(custom)
        return prioritizeMirrorsForCoordinates(lat, lng, defaultMirrors)
    }

    fun friendlyLabelForMirror(mirrorUrl: String, index: Int = 0): String {
        if (index == 1) return FALLBACK_1_LABEL
        if (index == 2) return FALLBACK_2_LABEL
        if (index == 3) return FALLBACK_3_LABEL
        if (index > 3) return "$FALLBACK_LABEL $index"
        return when {
            mirrorUrl.equals(NA_OVERPASS_URL, ignoreCase = true) -> PRIMARY_LABEL
            mirrorUrl.equals(PRIMARY_OVERPASS_URL, ignoreCase = true) -> PRIMARY_LABEL
            mirrorUrl.equals(FALLBACK_1_OVERPASS_URL, ignoreCase = true) -> FALLBACK_1_LABEL
            mirrorUrl.equals(FALLBACK_2_OVERPASS_URL, ignoreCase = true) -> FALLBACK_2_LABEL
            else -> PRIMARY_LABEL
        }
    }

    /**
     * Pure-JVM Overpass camera POST request builder delegating to
     * [OverpassEndpointCircuitBreaker.buildOverpassPostRequest] for strict header & form-body parity.
     */
    fun buildOverpassPostRequest(
        endpointUrl: String,
        query: String,
        apiKey: String? = null,
        userAgent: String = APP_USER_AGENT
    ): Request = OverpassEndpointCircuitBreaker.buildOverpassPostRequest(
        endpointUrl = endpointUrl,
        query = query,
        apiKey = apiKey,
        userAgent = userAgent
    )

    fun isFallbackLabel(label: String?): Boolean {
        val trimmed = label?.trim().orEmpty()
        return trimmed.isNotEmpty() && trimmed.startsWith(FALLBACK_LABEL, ignoreCase = true)
    }

    fun formatLiveProgressMessage(label: String, isFallback: Boolean): String {
        return if (isFallback) {
            if (label.equals(FALLBACK_1_LABEL, ignoreCase = true) ||
                label.equals(FALLBACK_LABEL, ignoreCase = true)
            ) {
                "Primary server unavailable — trying $label server…"
            } else {
                "Previous server unavailable — trying $label server…"
            }
        } else {
            "Downloading from $label server…"
        }
    }

    private class OverpassHttpException(
        val statusCode: Int,
        message: String,
        val structuredReason: String = "HTTP $statusCode",
        val extractedRemark: String? = null
    ) : IllegalStateException(message)

    private class OverpassPayloadFormatException(
        val statusCode: Int?,
        val structuredStatus: String,
        val extractedRemark: String? = null,
        diagnosticMessage: String = structuredStatus
    ) : IllegalStateException(diagnosticMessage)

    private class OverpassRemarkException(val remark: String) : IllegalStateException("Overpass remark error: $remark")

    fun buildOverpassQuery(
        lat: Double,
        lng: Double,
        radiusMiles: Int = RadarHudSettings.DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI
    ): String {
        val safeRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(radiusMiles)
        val radiusKm = safeRadiusMi * MILES_TO_KM
        val latDelta = radiusKm / 111.132
        val lngDelta = radiusKm / (111.412 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        val south = (lat - latDelta).coerceIn(-89.99999, 89.99999)
        val north = (lat + latDelta).coerceIn(-89.99999, 89.99999)
        val west = (lng - lngDelta).coerceIn(-179.99999, 179.99999)
        val east = (lng + lngDelta).coerceIn(-179.99999, 179.99999)
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", south, west, north, east)
        return "[out:json][timeout:$OVERPASS_QUERY_TIMEOUT_SEC];(" +
            "node[\"highway\"=\"speed_camera\"]($bbox);" +
            "node[\"highway\"=\"red_light_camera\"]($bbox);" +
            "relation[\"type\"=\"enforcement\"][\"enforcement\"=\"maxspeed\"]($bbox);" +
            "relation[\"type\"=\"enforcement\"][\"enforcement\"=\"traffic_signals\"]($bbox);" +
            "relation[\"type\"=\"enforcement\"][\"enforcement\"=\"red_light\"]($bbox);" +
            ");out body center;>;out skel qt;"
    }

    /**
     * Fetches regional enforcement cameras from Overpass mirrors (prioritizing
     * `ovp.dresel.systems/api-na` inside North America, followed by `overpass.private.coffee`,
     * `overpass-api.de`, and `maps.mail.ru/osm/tools/overpass`) with per-endpoint attempt tracking,
     * `HTTP 406` backoff, leading `<?xml` / `<html` pre-detection, and live failover callbacks.
     */
    suspend fun fetchRegionalCamerasDetailed(
        lat: Double,
        lng: Double,
        radiusMiles: Int = RadarHudSettings.DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI,
        nowMs: Long = System.currentTimeMillis(),
        mirrors: List<String> = OVERPASS_MIRRORS,
        client: OkHttpClient = defaultHttpClient,
        apiKey: String? = null,
        isCustomEndpoint: Boolean = false,
        logContext: Context? = null,
        isManualRetry: Boolean = false,
        onMirrorAttempt: ((label: String, isFallback: Boolean) -> Unit)? = null
    ): OverpassFetchOutcome = withContext(Dispatchers.IO) {
        val effectiveMirrors = if (isCustomEndpoint) {
            mirrors
        } else {
            prioritizeMirrorsForCoordinates(lat, lng, mirrors)
        }
        if (effectiveMirrors.isEmpty()) {
            return@withContext OverpassFetchOutcome(
                success = false,
                cameras = emptyList(),
                errorMessage = "No Overpass mirrors configured"
            )
        }
        if (isManualRetry) {
            OverpassEndpointCircuitBreaker.clearClientRejectionCooldownsForManualRetry()
        }
        val safeRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(radiusMiles)
        val query = buildOverpassQuery(lat, lng, safeRadiusMi)
        val maxDistanceMeters = safeRadiusMi * MILES_TO_METERS
        val centerPt = LatLngPoint(lat, lng)
        val cleanApiKey = ApiKeyVault.sanitizeApiKey(apiKey)
        val effectiveLogContext = OsmCameraSyncLogger.resolveContext(logContext)
        if (effectiveLogContext != null) {
            runCatching { OsmCameraSyncLogger.ensureInitialized(effectiveLogContext) }
        }
        val attempts = mutableListOf<OverpassMirrorAttempt>()
        var lastErrorMessage = "Overpass request failed"
        var executedHttpRequests = 0
        var lastFailedHttpCode: Int? = null

        for ((index, mirrorUrl) in effectiveMirrors.withIndex()) {
            val label = if (isCustomEndpoint) CUSTOM_LABEL else friendlyLabelForMirror(mirrorUrl, index)
            val isFallback = !isCustomEndpoint && index > 0
            val activeCooldownReason = OverpassEndpointCircuitBreaker.activeCooldownReason(mirrorUrl, nowMs)
            if (activeCooldownReason != null) {
                val cooldownCode = OverpassEndpointCircuitBreaker.activeCooldownStatusCode(mirrorUrl, nowMs)
                lastErrorMessage = activeCooldownReason
                attempts.add(
                    OverpassMirrorAttempt(
                        label = label,
                        url = mirrorUrl,
                        succeeded = false,
                        httpStatusCode = cooldownCode,
                        failureReason = activeCooldownReason,
                        latencyMs = 0L
                    )
                )
                runCatching {
                    Log.i(
                        TAG,
                        "Skipping Overpass $label mirror during circuit-breaker cooldown " +
                            "(${extractEndpointHost(mirrorUrl) ?: "unknown"}): $activeCooldownReason"
                    )
                }
                continue
            }
            if (!isCustomEndpoint && executedHttpRequests >= 1) {
                val failoverBackoffMs = if (lastFailedHttpCode == 406) {
                    OverpassEndpointCircuitBreaker.computeHttp406FailoverBackoffMs(executedHttpRequests)
                } else {
                    TRANSIENT_FAILOVER_BACKOFF_MS
                }
                if (failoverBackoffMs > 0L) {
                    delay(failoverBackoffMs)
                }
            }
            executedHttpRequests++

            if (isFallback && effectiveLogContext != null && attempts.isNotEmpty()) {
                val previous = attempts.last()
                OsmCameraSyncLogger.logFailover(
                    context = effectiveLogContext,
                    fromLabel = previous.label,
                    toLabel = label,
                    reason = previous.failureReason ?: previous.httpStatusCode?.let { "HTTP $it" } ?: "Failed"
                )
            }
            onMirrorAttempt?.invoke(label, isFallback)

            val startedNanos = System.nanoTime()
            var observedHttpCode: Int? = null
            val attempt = try {
                val request = buildOverpassPostRequest(
                    endpointUrl = mirrorUrl,
                    query = query,
                    apiKey = cleanApiKey,
                    userAgent = APP_USER_AGENT
                )
                client.newCall(request).execute().use { resp ->
                    val code = resp.code
                    observedHttpCode = code
                    val contentType = resp.header("Content-Type")
                    if (!resp.isSuccessful) {
                        val errBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                        val preDetected = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(
                            rawBody = errBody,
                            httpStatusCode = code
                        )
                        if (code == 429) {
                            OverpassEndpointCircuitBreaker.recordHttp429(
                                endpointUrl = mirrorUrl,
                                retryAfterHeader = resp.header("Retry-After"),
                                nowMs = nowMs
                            )
                        } else if (code == 406) {
                            OverpassEndpointCircuitBreaker.recordHttp406(
                                endpointUrl = mirrorUrl,
                                nowMs = nowMs,
                                retryAfterHeader = resp.header("Retry-After")
                            )
                        }
                        val humanReason = when {
                            code == 429 -> "HTTP 429 (rate limited)"
                            code == 406 -> "HTTP 406 (client/header rejected)"
                            code in 500..599 -> "HTTP $code (server error)"
                            else -> "HTTP $code"
                        }
                        val structuredReason = if (preDetected != null) {
                            "HTTP $code (${preDetected.format.shortLabel} Error Body)"
                        } else {
                            "HTTP $code"
                        }
                        if (code == 406 || preDetected != null) {
                            RadarAppState.appendLog(
                                "CAMERA SYNC",
                                "$label: $structuredReason",
                                isWarning = true
                            )
                        }
                        throw OverpassHttpException(
                            statusCode = code,
                            message = "Overpass $humanReason",
                            structuredReason = structuredReason,
                            extractedRemark = preDetected?.extractedRemark
                        )
                    }
                    val body = resp.body?.string().orEmpty()
                    val preDetected = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(
                        rawBody = body,
                        httpStatusCode = code
                    )
                    if (preDetected != null) {
                        val diag = OverpassEndpointCircuitBreaker.formatNonJsonPayloadDiagnostic(
                            httpStatusCode = code,
                            contentType = contentType,
                            rawBody = body
                        )
                        runCatching { Log.w(TAG, "$label mirror returned ${preDetected.structuredStatus}: $diag") }
                        RadarAppState.appendLog(
                            "CAMERA SYNC",
                            "$label: ${preDetected.structuredStatus}",
                            isWarning = true
                        )
                        throw OverpassPayloadFormatException(
                            statusCode = code,
                            structuredStatus = preDetected.structuredStatus,
                            extractedRemark = preDetected.extractedRemark,
                            diagnosticMessage = "${preDetected.structuredStatus} — $diag"
                        )
                    }
                    val trimmedBody = body.trimStart()
                    if (trimmedBody.isEmpty() || !trimmedBody.startsWith("{")) {
                        val structured = if (trimmedBody.isEmpty()) {
                            "HTTP $code Empty Response Body"
                        } else {
                            "HTTP $code Non-JSON Payload"
                        }
                        val diag = OverpassEndpointCircuitBreaker.formatNonJsonPayloadDiagnostic(
                            httpStatusCode = code,
                            contentType = contentType,
                            rawBody = body
                        )
                        runCatching { Log.w(TAG, "$label mirror returned non-JSON ($structured): $diag") }
                        RadarAppState.appendLog("CAMERA SYNC", "$label: $structured", isWarning = true)
                        throw OverpassPayloadFormatException(
                            statusCode = code,
                            structuredStatus = structured,
                            diagnosticMessage = diag
                        )
                    }
                    val parsed = try {
                        parseValidatedOverpassPayload(body, nowMs)
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        if (t !is OverpassRemarkException &&
                            t !is OverpassPayloadFormatException &&
                            !(t.message?.contains("Overpass remark", ignoreCase = true) == true)
                        ) {
                            val diag = OverpassEndpointCircuitBreaker.formatNonJsonPayloadDiagnostic(
                                httpStatusCode = code,
                                contentType = contentType,
                                rawBody = body
                            )
                            runCatching { Log.w(TAG, "$label mirror payload parse failed: $diag") }
                        }
                        throw t
                    }
                    val filtered = parsed.filter { cam ->
                        AheadFilter.haversineMeters(centerPt, LatLngPoint(cam.lat, cam.lng)) <= maxDistanceMeters
                    }
                    OverpassEndpointCircuitBreaker.recordSuccess(mirrorUrl)
                    Result.success(code to filtered)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val latencyMs = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
            if (attempt.isSuccess) {
                val (httpCode, cameras) = attempt.getOrThrow()
                val hadPriorFailure = attempts.any { !it.succeeded }
                attempts.add(
                    OverpassMirrorAttempt(
                        label = label,
                        url = mirrorUrl,
                        succeeded = true,
                        httpStatusCode = httpCode,
                        latencyMs = latencyMs
                    )
                )
                if (effectiveLogContext != null) {
                    OsmCameraSyncLogger.logServerAttempt(
                        context = effectiveLogContext,
                        label = label,
                        url = mirrorUrl,
                        latencyMs = latencyMs,
                        httpStatusCode = httpCode,
                        failureReason = null,
                        overpassRemark = null,
                        succeeded = true
                    )
                }
                return@withContext OverpassFetchOutcome(
                    success = true,
                    cameras = cameras,
                    mirrorUsed = mirrorUrl,
                    mirrorLabel = label,
                    usedFallback = !isCustomEndpoint && (hadPriorFailure || isFallback),
                    attempts = attempts.toList()
                )
            }

            val err = attempt.exceptionOrNull()
            val httpErr = err as? OverpassHttpException
            val payloadErr = err as? OverpassPayloadFormatException
            val httpCode = httpErr?.statusCode ?: payloadErr?.statusCode ?: observedHttpCode
            lastFailedHttpCode = httpCode
            val remark = (err as? OverpassRemarkException)?.remark
                ?: payloadErr?.extractedRemark
                ?: httpErr?.extractedRemark
            val safeErrMsg = ApiKeyVault.redactSecrets(err?.localizedMessage.orEmpty())
            val reason = when {
                httpErr != null -> httpErr.structuredReason
                payloadErr != null -> payloadErr.structuredStatus
                err is OverpassRemarkException -> "Overpass Remark"
                err is java.net.SocketTimeoutException || err is java.io.InterruptedIOException -> "Timeout"
                err is java.net.UnknownHostException -> "DNS Error"
                err is java.net.ConnectException -> "Connect Failed"
                err is javax.net.ssl.SSLException -> "TLS Error"
                safeErrMsg.startsWith("Non-JSON Overpass payload", ignoreCase = true) ->
                    safeErrMsg.take(120)
                safeErrMsg.startsWith("Overpass remark error:", ignoreCase = true) -> "Overpass Overload"
                else -> safeErrMsg.trim().takeIf { it.isNotBlank() }?.take(80) ?: "Request Failed"
            }
            lastErrorMessage = safeErrMsg.takeIf { it.isNotBlank() } ?: reason
            attempts.add(
                OverpassMirrorAttempt(
                    label = label,
                    url = mirrorUrl,
                    succeeded = false,
                    httpStatusCode = httpCode,
                    failureReason = reason,
                    latencyMs = latencyMs,
                    overpassRemark = remark
                )
            )
            if (effectiveLogContext != null) {
                OsmCameraSyncLogger.logServerAttempt(
                    context = effectiveLogContext,
                    label = label,
                    url = mirrorUrl,
                    latencyMs = latencyMs,
                    httpStatusCode = httpCode,
                    failureReason = reason,
                    overpassRemark = remark,
                    succeeded = false
                )
            }
            runCatching {
                Log.w(
                    TAG,
                    "Overpass $label mirror failed (${extractEndpointHost(mirrorUrl) ?: "unknown"}, ${latencyMs}ms): $reason"
                )
            }
        }

        val combinedError = attempts
            .joinToString(", ") { "${it.label}: ${it.failureReason ?: "Failed"}" }
            .ifBlank { lastErrorMessage }
        OverpassFetchOutcome(
            success = false,
            cameras = emptyList(),
            attempts = attempts.toList(),
            errorMessage = ApiKeyVault.redactSecrets(combinedError)
        )
    }

    /**
     * Fetches regional enforcement cameras from Overpass mirrors (prioritizing
     * `ovp.dresel.systems/api-na` inside North America, then `overpass.private.coffee`,
     * `overpass-api.de`, and `maps.mail.ru/osm/tools/overpass`). Returns `(cameras, mirrorUrl)`
     * wrapped in [Result].
     */
    suspend fun fetchRegionalCameras(
        lat: Double,
        lng: Double,
        radiusMiles: Int = RadarHudSettings.DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI,
        nowMs: Long = System.currentTimeMillis(),
        mirrors: List<String> = OVERPASS_MIRRORS
    ): Result<Pair<List<TrafficCamera>, String>> {
        val outcome = fetchRegionalCamerasDetailed(
            lat = lat,
            lng = lng,
            radiusMiles = radiusMiles,
            nowMs = nowMs,
            mirrors = mirrors,
            logContext = OsmCameraSyncLogger.cachedApplicationContext()
        )
        return if (outcome.success && outcome.mirrorUsed != null) {
            Result.success(outcome.cameras to outcome.mirrorUsed)
        } else {
            Result.failure(IllegalStateException(outcome.errorMessage ?: "Overpass request failed"))
        }
    }

    private fun parseValidatedOverpassPayload(
        rawJson: String,
        nowMs: Long
    ): List<TrafficCamera> {
        if (rawJson.isBlank()) error("Empty Overpass response")
        val preDetected = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(rawJson)
        if (preDetected != null) {
            throw OverpassPayloadFormatException(
                statusCode = null,
                structuredStatus = preDetected.structuredStatus,
                extractedRemark = preDetected.extractedRemark
            )
        }
        val root = JSONObject(rawJson)
        val elements = root.optJSONArray("elements")
            ?: error("Invalid Overpass response (missing elements array)")
        val remark = root.optString("remark", "").lowercase(Locale.US)
        if (elements.length() == 0 && (
                remark.contains("runtime error") ||
                    remark.contains("timed out") ||
                    remark.contains("timeout") ||
                    remark.contains("too many requests") ||
                    remark.contains("out of memory")
                )
        ) {
            throw OverpassRemarkException(root.optString("remark").trim())
        }
        return parseOverpassJson(rawJson, nowMs)
    }

    private data class IndexedOsmNode(
        val id: Long,
        val lat: Double,
        val lng: Double,
        val tags: JSONObject?
    )

    internal fun parseOverpassJson(
        rawJson: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera> {
        if (rawJson.isBlank()) return emptyList()
        if (OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(rawJson) != null) {
            return emptyList()
        }
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val elements = root.optJSONArray("elements") ?: return emptyList()

        val nodeIndex = HashMap<Long, IndexedOsmNode>(elements.length())
        val wayNodeRefs = HashMap<Long, List<Long>>()
        val relationObjects = ArrayList<JSONObject>()

        // Pass 1: Index all nodes and ways for relation member resolution, and collect relations.
        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val elType = el.optString("type", "").lowercase(Locale.US)
            val idNum = el.optLong("id", 0L)
            if (idNum == 0L) continue

            when (elType) {
                "node", "" -> {
                    val lat = el.optDouble("lat", Double.NaN)
                    val lng = el.optDouble("lon", Double.NaN)
                    if (CameraLocationResolver.isValidLatLng(lat, lng)) {
                        val tags = el.optJSONObject("tags")
                        val existing = nodeIndex[idNum]
                        // Prefer the body representation (with tags) if both body & skel appear.
                        if (existing == null || (existing.tags == null && tags != null)) {
                            nodeIndex[idNum] = IndexedOsmNode(idNum, lat, lng, tags)
                        }
                    }
                }
                "way" -> {
                    val nodesArr = el.optJSONArray("nodes")
                    if (nodesArr != null && nodesArr.length() > 0) {
                        val refs = ArrayList<Long>(nodesArr.length())
                        for (j in 0 until nodesArr.length()) {
                            val nodeId = nodesArr.optLong(j, 0L)
                            if (nodeId != 0L) refs.add(nodeId)
                        }
                        if (refs.isNotEmpty()) {
                            wayNodeRefs[idNum] = refs
                        }
                    }
                }
                "relation" -> {
                    relationObjects.add(el)
                }
            }
        }

        // Pass 2: Extract standalone camera nodes (ignore untagged skeleton child nodes).
        val camerasByNodeId = LinkedHashMap<Long, TrafficCamera>()
        for (node in nodeIndex.values) {
            val tags = node.tags ?: continue
            val highway = tags.optString("highway", "").lowercase(Locale.US)
            val enforcement = tags.optString("enforcement", "").lowercase(Locale.US)
            val isCameraNode = highway == "speed_camera" ||
                highway == "red_light_camera" ||
                enforcement.contains("speed") ||
                enforcement.contains("maxspeed") ||
                enforcement.contains("red_light") ||
                enforcement.contains("traffic_signals")
            if (!isCameraNode) continue

            val type = classifyOsmCameraType(
                highway = highway,
                enforcement = enforcement,
                description = tags.optString("description", "")
            )
            val speedLimitMph = parseMaxSpeedMph(tags.optString("maxspeed", ""))
            val bearing = parseDirectionFromTags(tags)
            val roadName = extractRoadName(tags)
            camerasByNodeId[node.id] = TrafficCamera(
                id = "osm_${node.id}",
                type = type,
                lat = node.lat,
                lng = node.lng,
                bearingDeg = bearing,
                speedLimitMph = speedLimitMph,
                roadName = roadName,
                source = "OSM",
                updatedAtMs = nowMs
            )
        }

        // Pass 3: Resolve enforcement relations and merge into existing device node or append new.
        val relationCameras = ArrayList<TrafficCamera>(relationObjects.size)
        for (rel in relationObjects) {
            val relId = rel.optLong("id", 0L)
            if (relId == 0L) continue
            val tags = rel.optJSONObject("tags") ?: continue
            val relType = tags.optString("type", "").lowercase(Locale.US)
            val enforcement = tags.optString("enforcement", "").lowercase(Locale.US)
            if (relType != "enforcement") continue
            if (!isSupportedEnforcementTag(enforcement)) continue

            val members = rel.optJSONArray("members")
            var deviceNode: IndexedOsmNode? = null
            var deviceCoord: LatLngPoint? = null
            var forceOrFromCoord: LatLngPoint? = null
            var fromCoord: LatLngPoint? = null
            var toCoord: LatLngPoint? = null
            var firstResolvableCoord: LatLngPoint? = null

            if (members != null) {
                for (m in 0 until members.length()) {
                    val member = members.optJSONObject(m) ?: continue
                    val memberType = member.optString("type", "").lowercase(Locale.US)
                    val refId = member.optLong("ref", 0L)
                    val role = member.optString("role", "").lowercase(Locale.US)
                    if (refId == 0L) continue

                    val resolvedNode = if (memberType == "node") nodeIndex[refId] else null
                    val coord = when (memberType) {
                        "node" -> resolvedNode?.let { LatLngPoint(it.lat, it.lng) }
                        "way" -> resolveWayMidpoint(refId, wayNodeRefs, nodeIndex)
                        else -> null
                    } ?: continue

                    if (firstResolvableCoord == null) {
                        firstResolvableCoord = coord
                    }
                    when (role) {
                        "device" -> {
                            if (deviceCoord == null) {
                                deviceCoord = coord
                                if (resolvedNode != null) deviceNode = resolvedNode
                            }
                        }
                        "force" -> {
                            if (forceOrFromCoord == null) forceOrFromCoord = coord
                        }
                        "from" -> {
                            if (fromCoord == null) fromCoord = coord
                            if (forceOrFromCoord == null) forceOrFromCoord = coord
                        }
                        "to" -> {
                            if (toCoord == null) toCoord = coord
                        }
                    }
                }
            }

            val centerCoord = rel.optJSONObject("center")?.let { c ->
                val cLat = c.optDouble("lat", Double.NaN)
                val cLng = c.optDouble("lon", Double.NaN)
                if (CameraLocationResolver.isValidLatLng(cLat, cLng)) LatLngPoint(cLat, cLng) else null
            }

            val resolvedCoord = deviceCoord ?: forceOrFromCoord ?: centerCoord ?: firstResolvableCoord
                ?: continue

            val deviceTags = deviceNode?.tags
            val combinedHighway = deviceTags?.optString("highway", "")?.lowercase(Locale.US).orEmpty()
            val combinedEnforcement = listOfNotNull(
                enforcement.takeIf { it.isNotBlank() },
                deviceTags?.optString("enforcement", "")?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
            ).joinToString(";")
            val combinedDesc = listOfNotNull(
                tags.optString("description", "").takeIf { it.isNotBlank() },
                deviceTags?.optString("description", "")?.takeIf { it.isNotBlank() }
            ).joinToString(" ")

            val cameraType = classifyOsmCameraType(
                highway = combinedHighway,
                enforcement = combinedEnforcement,
                description = combinedDesc
            )
            val speedLimitMph = parseMaxSpeedMph(tags.optString("maxspeed", ""))
                ?: parseMaxSpeedMph(deviceTags?.optString("maxspeed", ""))
            val bearingFromTags = parseDirectionFromTags(tags)
                ?: parseDirectionFromTags(deviceTags)
            val bearingFromMembers = if (bearingFromTags == null && fromCoord != null && toCoord != null) {
                val dist = AheadFilter.haversineMeters(fromCoord, toCoord)
                if (dist >= 2.0) AheadFilter.bearingDegrees(fromCoord, toCoord) else null
            } else {
                null
            }
            val bearing = bearingFromTags ?: bearingFromMembers
            val roadName = extractRoadName(tags).ifBlank { extractRoadName(deviceTags) }

            val existingNodeCam = deviceNode?.let { camerasByNodeId[it.id] }
            if (existingNodeCam != null && deviceNode != null) {
                camerasByNodeId[deviceNode.id] = existingNodeCam.copy(
                    type = mergeCameraTypes(existingNodeCam.type, cameraType),
                    bearingDeg = existingNodeCam.bearingDeg ?: bearing,
                    speedLimitMph = existingNodeCam.speedLimitMph ?: speedLimitMph,
                    roadName = existingNodeCam.roadName.ifBlank { roadName },
                    updatedAtMs = nowMs
                )
            } else {
                relationCameras.add(
                    TrafficCamera(
                        id = "osm_rel_$relId",
                        type = cameraType,
                        lat = resolvedCoord.lat,
                        lng = resolvedCoord.lng,
                        bearingDeg = bearing,
                        speedLimitMph = speedLimitMph,
                        roadName = roadName,
                        source = "OSM",
                        updatedAtMs = nowMs
                    )
                )
            }
        }

        val combined = ArrayList<TrafficCamera>(camerasByNodeId.size + relationCameras.size)
        combined.addAll(camerasByNodeId.values)
        combined.addAll(relationCameras)
        return combined
    }

    private fun isSupportedEnforcementTag(enforcementLower: String): Boolean {
        if (enforcementLower.isBlank()) return false
        return enforcementLower.contains("maxspeed") ||
            enforcementLower.contains("traffic_signals") ||
            enforcementLower.contains("red_light")
    }

    private fun resolveWayMidpoint(
        wayId: Long,
        wayNodeRefs: Map<Long, List<Long>>,
        nodeIndex: Map<Long, IndexedOsmNode>
    ): LatLngPoint? {
        val refs = wayNodeRefs[wayId] ?: return null
        val coords = refs.mapNotNull { id -> nodeIndex[id]?.let { LatLngPoint(it.lat, it.lng) } }
        if (coords.isEmpty()) return null
        return coords[coords.size / 2]
    }

    private fun classifyOsmCameraType(
        highway: String,
        enforcement: String,
        description: String
    ): TrafficCameraType {
        val descLower = description.lowercase(Locale.US)
        val isRedLight = highway == "red_light_camera" ||
            enforcement.contains("red_light") ||
            enforcement.contains("traffic_signals") ||
            descLower.contains("red light") ||
            descLower.contains("red-light")
        val isSpeed = highway == "speed_camera" ||
            enforcement.contains("speed") ||
            enforcement.contains("maxspeed")
        return when {
            isRedLight && isSpeed -> TrafficCameraType.COMBINED
            isRedLight -> TrafficCameraType.RED_LIGHT_CAMERA
            else -> TrafficCameraType.SPEED_CAMERA
        }
    }

    private fun mergeCameraTypes(a: TrafficCameraType, b: TrafficCameraType): TrafficCameraType = when {
        a == b -> a
        a == TrafficCameraType.COMBINED || b == TrafficCameraType.COMBINED -> TrafficCameraType.COMBINED
        else -> TrafficCameraType.COMBINED
    }

    private fun extractRoadName(tags: JSONObject?): String {
        if (tags == null) return ""
        return tags.optString("name", "").trim()
            .ifBlank { tags.optString("ref", "").trim() }
            .ifBlank { tags.optString("addr:street", "").trim() }
            .take(120)
    }

    private fun parseDirectionFromTags(tags: JSONObject?): Double? {
        if (tags == null) return null
        val camDir = tags.optString("camera:direction", "").takeIf { it.isNotBlank() }
        val dir = tags.optString("direction", "").takeIf { it.isNotBlank() }
        return parseDirectionDegrees(camDir) ?: parseDirectionDegrees(dir)
    }

    internal fun parseMaxSpeedMph(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().uppercase(Locale.US)
        val num = Regex("""(\d+)""").find(cleaned)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        val mph = if (cleaned.contains("MPH")) {
            num.roundToInt()
        } else {
            (num * KPH_TO_MPH).roundToInt()
        }
        return mph.takeIf { it in 10..95 }
    }

    internal fun parseDirectionDegrees(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().uppercase(Locale.US).replace("°", "")
        // Bi-directional / multi-direction cameras (e.g. "90;270" or "both") should alert omnidirectionally.
        if (cleaned.contains(";") || cleaned == "BOTH" || cleaned == "ALL" || cleaned == "FORWARD;BACKWARD") {
            return null
        }
        cleaned.toDoubleOrNull()?.let { deg ->
            if (deg in 0.0..360.0) return deg % 360.0
        }
        return when (cleaned) {
            "N", "NORTH", "NB" -> 0.0
            "NE", "NORTHEAST" -> 45.0
            "E", "EAST", "EB" -> 90.0
            "SE", "SOUTHEAST" -> 135.0
            "S", "SOUTH", "SB" -> 180.0
            "SW", "SOUTHWEST" -> 225.0
            "W", "WEST", "WB" -> 270.0
            "NW", "NORTHWEST" -> 315.0
            else -> null
        }
    }
}

/**
 * Local Room-backed camera repository merging direct regional OpenStreetMap Overpass camera
 * downloads with live WzSabre v2.3 crowdsourced traffic camera alerts using ~35 m spatial
 * deduplication.
 */
class TrafficCameraRepository(
    private val dao: TrafficCameraDao,
    private val mirrors: List<String> = OverpassCameraClient.OVERPASS_MIRRORS,
    private val isUnmeteredWifiProvider: (Context) -> Boolean = { CameraNetworkPolicy.isOnUnmeteredWifi(it) },
    private val httpClient: OkHttpClient = OverpassCameraClient.defaultHttpClient,
    private val customEndpointProvider: () -> String? = {
        OverpassCameraClient.normalizeCustomEndpointUrl(RadarAppState.settings.value.overpassEndpointUrl)
    },
    private val apiKeyProvider: () -> String? = {
        ApiKeyVault.effectiveOverpassApiKey()
    },
    private val appContext: Context? = null
) {
    init {
        appContext?.let { OsmCameraSyncLogger.bindApplicationContext(it) }
    }

    constructor(context: Context) : this(
        dao = RadarAlertDatabase.getInstance(context).trafficCameraDao(),
        appContext = context.applicationContext ?: context
    )

    companion object {
        const val WEEKLY_REFRESH_INTERVAL_MS: Long = 7L * 24L * 60L * 60L * 1_000L
        const val AUTO_REFRESH_RETRY_COOLDOWN_MS: Long = 15L * 60L * 1_000L
        const val DEDUP_RADIUS_METERS: Double = 35.0
        const val DETECTOR_GPS_DEDUP_RADIUS_METERS: Double = 40.0
        const val PROMOTED_RLC_MERGE_RADIUS_METERS: Double = 45.0
        const val DETECTOR_GPS_SOURCE: String = "DETECTOR_GPS"
        private const val GRID_CELL_DEG: Double = 0.0004 // ~44 m lat cell

        @Volatile
        var promotedRlcCamerasProvider: () -> List<TrafficCamera> = { emptyList() }

        fun shouldRunWeeklyAutoRefresh(
            weeklyWifiAutoRefreshEnabled: Boolean,
            isOnUnmeteredWifi: Boolean,
            lastUpdatedMs: Long,
            cachedCameraCount: Int,
            hasValidLocation: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            if (!weeklyWifiAutoRefreshEnabled) return false
            if (!isOnUnmeteredWifi) return false
            if (!hasValidLocation) return false
            val isEmpty = cachedCameraCount <= 0
            val isStale = lastUpdatedMs <= 0L || (nowMs - lastUpdatedMs) >= WEEKLY_REFRESH_INTERVAL_MS
            return isEmpty || isStale
        }

        fun classifySabreCamera(alert: RoadAlert, nowMs: Long = System.currentTimeMillis()): TrafficCamera? {
            if (alert.type != SabreAlertType.CAMERA) return null
            val text = "${alert.label} ${alert.description}".lowercase(Locale.US)
            val isRedLight = text.contains("red light") || text.contains("red-light") ||
                text.contains("redlight") || text.contains("signal")
            val isSpeed = text.contains("speed") || text.contains("radar") || !isRedLight
            val type = when {
                isRedLight && text.contains("speed") -> TrafficCameraType.COMBINED
                isRedLight -> TrafficCameraType.RED_LIGHT_CAMERA
                isSpeed -> TrafficCameraType.SPEED_CAMERA
                else -> TrafficCameraType.SPEED_CAMERA
            }
            return TrafficCamera(
                id = "sabre_cam_${alert.id}",
                type = type,
                lat = alert.lat,
                lng = alert.lng,
                roadName = alert.roadName,
                source = "SABRE",
                updatedAtMs = nowMs
            )
        }

        /**
         * Spatially deduplicates cameras across regional Overpass OSM cache and live WzSabre v2.3
         * reports within [radiusMeters] (default 35 m) using a fast spatial grid hash so cameras
         * never double-pin or double-alert the driver.
         */
        fun deduplicateCameras(
            overpassCameras: List<TrafficCamera>,
            sabreCameras: List<TrafficCamera>,
            radiusMeters: Double = DEDUP_RADIUS_METERS
        ): List<TrafficCamera> {
            val ordered = ArrayList<TrafficCamera>(
                overpassCameras.size + sabreCameras.size
            ).apply {
                addAll(overpassCameras)
                addAll(sabreCameras)
            }
            if (ordered.size <= 1) return ordered

            val accepted = ArrayList<TrafficCamera>(ordered.size)
            val grid = HashMap<Long, MutableList<Int>>(ordered.size)

            fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFF_FFFFL)

            for (cam in ordered) {
                if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
                val cx = floor(cam.lat / GRID_CELL_DEG).toInt()
                val cy = floor(cam.lng / GRID_CELL_DEG).toInt()
                var matchedIdx = -1
                val camPt = LatLngPoint(cam.lat, cam.lng)

                outer@ for (dx in -1..1) {
                    for (dy in -1..1) {
                        val bucket = grid[cellKey(cx + dx, cy + dy)] ?: continue
                        for (idx in bucket) {
                            val existing = accepted[idx]
                            val dist = AheadFilter.haversineMeters(
                                camPt,
                                LatLngPoint(existing.lat, existing.lng)
                            )
                            if (dist <= radiusMeters) {
                                matchedIdx = idx
                                break@outer
                            }
                        }
                    }
                }

                if (matchedIdx >= 0) {
                    val existing = accepted[matchedIdx]
                    val mergedType = when {
                        existing.type == cam.type -> existing.type
                        existing.type == TrafficCameraType.COMBINED || cam.type == TrafficCameraType.COMBINED ->
                            TrafficCameraType.COMBINED
                        else -> TrafficCameraType.COMBINED
                    }
                    accepted[matchedIdx] = existing.copy(
                        type = mergedType,
                        bearingDeg = existing.bearingDeg ?: cam.bearingDeg,
                        speedLimitMph = existing.speedLimitMph ?: cam.speedLimitMph,
                        roadName = existing.roadName.ifBlank { cam.roadName },
                        updatedAtMs = maxOf(existing.updatedAtMs, cam.updatedAtMs)
                    )
                } else {
                    val newIdx = accepted.size
                    accepted.add(cam)
                    grid.getOrPut(cellKey(cx, cy)) { ArrayList(2) }.add(newIdx)
                }
            }
            return accepted
        }

        /**
         * Converts an active Uniden R8w internal GPS POI (`0x01` speed camera or `0x02` red-light
         * camera) into a [TrafficCamera] with `source = DETECTOR_GPS`.
         *
         * `0x03` ([DetectorGpsPoiType.USER_MARK]) records are strictly plot-only and always
         * return `null` so they are never merged into camera alerts or lockouts.
         */
        fun classifyDetectorGpsPoi(
            poi: DetectorGpsPoi,
            nowMs: Long = System.currentTimeMillis()
        ): TrafficCamera? {
            if (!CameraLocationResolver.isValidLatLng(poi.latitude, poi.longitude)) return null
            val cameraType = when (poi.type) {
                DetectorGpsPoiType.SPEED_CAMERA -> TrafficCameraType.SPEED_CAMERA
                DetectorGpsPoiType.RED_LIGHT_CAMERA -> TrafficCameraType.RED_LIGHT_CAMERA
                DetectorGpsPoiType.USER_MARK -> return null
            }
            val typeTag = if (cameraType == TrafficCameraType.SPEED_CAMERA) "sc" else "rlc"
            val latE5 = (poi.latitude * 100_000.0).roundToInt()
            val lngE5 = (poi.longitude * 100_000.0).roundToInt()
            val bearingDeg = poi.headingDeg?.takeIf { it in 0..359 }?.toDouble()
            val speedLimitMph = if (cameraType == TrafficCameraType.SPEED_CAMERA) {
                poi.speedLimit?.takeIf { it > 0 }
            } else {
                null
            }
            return TrafficCamera(
                id = "r8_gps_${typeTag}_${latE5}_${lngE5}",
                type = cameraType,
                lat = poi.latitude,
                lng = poi.longitude,
                bearingDeg = bearingDeg,
                speedLimitMph = speedLimitMph,
                roadName = "",
                source = DETECTOR_GPS_SOURCE,
                updatedAtMs = nowMs
            )
        }

        /**
         * Merges active Uniden R8w `0x01` Speed Camera and `0x02` Red-Light Camera POIs into the
         * OSM/WzSabre camera list with [radiusMeters] (default `40.0 m`) deduplication.
         *
         * - Matching an existing OSM/WzSabre camera within [radiusMeters] preserves that camera's
         *   existing subtype and source (never downgrading or overwriting known Speed vs. Red-Light
         *   classifications), only backfilling missing heading or speed limit metadata.
         * - Unmatched `0x01` / `0x02` POIs append with `source = DETECTOR_GPS`, preserving
         *   `headingDeg` and `speedLimit`.
         * - `0x03` User Marks are strictly excluded.
         */
        fun mergeDetectorGpsCameras(
            baseCameras: List<TrafficCamera>,
            detectorGpsPois: List<DetectorGpsPoi>,
            radiusMeters: Double = DETECTOR_GPS_DEDUP_RADIUS_METERS,
            nowMs: Long = System.currentTimeMillis()
        ): List<TrafficCamera> {
            val detectorCameras = detectorGpsPois.mapNotNull { classifyDetectorGpsPoi(it, nowMs) }
            if (detectorCameras.isEmpty()) return baseCameras

            val safeRadius = if (radiusMeters.isFinite() && radiusMeters > 0.0) {
                radiusMeters
            } else {
                DETECTOR_GPS_DEDUP_RADIUS_METERS
            }
            val result = ArrayList<TrafficCamera>(baseCameras.size + detectorCameras.size).apply {
                addAll(baseCameras)
            }
            val baseCount = baseCameras.size

            for (detCam in detectorCameras) {
                val detPt = LatLngPoint(detCam.lat, detCam.lng)
                var bestBaseIdx = -1
                var bestBaseDist = Double.POSITIVE_INFINITY
                for (i in 0 until baseCount) {
                    val existing = result[i]
                    if (!existing.lat.isFinite() || !existing.lng.isFinite()) continue
                    val dist = AheadFilter.haversineMeters(detPt, LatLngPoint(existing.lat, existing.lng))
                    if (dist.isFinite() && dist <= safeRadius && dist < bestBaseDist) {
                        bestBaseDist = dist
                        bestBaseIdx = i
                    }
                }
                if (bestBaseIdx >= 0) {
                    val existing = result[bestBaseIdx]
                    result[bestBaseIdx] = existing.copy(
                        bearingDeg = existing.bearingDeg ?: detCam.bearingDeg,
                        speedLimitMph = existing.speedLimitMph ?: detCam.speedLimitMph
                    )
                    continue
                }

                var matchedDetectorIdx = -1
                var bestDetDist = Double.POSITIVE_INFINITY
                for (i in baseCount until result.size) {
                    val existingDet = result[i]
                    val dist = AheadFilter.haversineMeters(detPt, LatLngPoint(existingDet.lat, existingDet.lng))
                    if (dist.isFinite() && dist <= safeRadius && dist < bestDetDist) {
                        bestDetDist = dist
                        matchedDetectorIdx = i
                    }
                }
                if (matchedDetectorIdx >= 0) {
                    val existingDet = result[matchedDetectorIdx]
                    result[matchedDetectorIdx] = existingDet.copy(
                        bearingDeg = existingDet.bearingDeg ?: detCam.bearingDeg,
                        speedLimitMph = existingDet.speedLimitMph ?: detCam.speedLimitMph
                    )
                } else {
                    result.add(detCam)
                }
            }
            return result
        }

        /**
         * Pure-JVM `45.0 m` (`IDEA-01`) merger upgrading any existing `RED_LIGHT_CAMERA` or
         * `COMBINED` camera within [mergeRadiusMeters] in place to `mrcdVerified = true` as a
         * single deduplicated marker, or appending unmatched promoted `RED_LIGHT_CAMERA` markers.
         */
        fun mergePromotedMrcdRlcCameras(
            baseCameras: List<TrafficCamera>,
            promotedRlcCameras: List<TrafficCamera>,
            mergeRadiusMeters: Double = PROMOTED_RLC_MERGE_RADIUS_METERS
        ): List<TrafficCamera> {
            if (promotedRlcCameras.isEmpty()) return baseCameras
            val safeRadius = if (mergeRadiusMeters.isFinite() && mergeRadiusMeters > 0.0) {
                mergeRadiusMeters
            } else {
                PROMOTED_RLC_MERGE_RADIUS_METERS
            }
            val result = ArrayList<TrafficCamera>(baseCameras.size + promotedRlcCameras.size).apply {
                addAll(baseCameras)
            }

            for (i in promotedRlcCameras.indices) {
                val promoted = promotedRlcCameras[i]
                if (promoted.type != TrafficCameraType.RED_LIGHT_CAMERA &&
                    promoted.type != TrafficCameraType.COMBINED
                ) {
                    continue
                }
                if (!CameraLocationResolver.isValidLatLng(promoted.lat, promoted.lng)) continue
                val promotedPt = LatLngPoint(promoted.lat, promoted.lng)

                var bestMatchIdx = -1
                var bestMatchDist = Double.POSITIVE_INFINITY
                for (j in result.indices) {
                    val existing = result[j]
                    if (existing.type != TrafficCameraType.RED_LIGHT_CAMERA &&
                        existing.type != TrafficCameraType.COMBINED
                    ) {
                        continue
                    }
                    if (promoted.id.isNotBlank() && existing.id == promoted.id) {
                        bestMatchIdx = j
                        bestMatchDist = 0.0
                        break
                    }
                    if (!CameraLocationResolver.isValidLatLng(existing.lat, existing.lng)) continue
                    val dist = AheadFilter.haversineMeters(
                        promotedPt,
                        LatLngPoint(existing.lat, existing.lng)
                    )
                    if (dist.isFinite() && dist <= safeRadius && dist < bestMatchDist) {
                        bestMatchDist = dist
                        bestMatchIdx = j
                    }
                }

                if (bestMatchIdx >= 0) {
                    val existing = result[bestMatchIdx]
                    result[bestMatchIdx] = existing.copy(
                        bearingDeg = existing.bearingDeg ?: promoted.bearingDeg,
                        roadName = existing.roadName.ifBlank { promoted.roadName },
                        mrcdVerified = true,
                        promotedFromRoadControlId = existing.promotedFromRoadControlId
                            ?: promoted.promotedFromRoadControlId
                    )
                } else {
                    result.add(promoted.copy(mrcdVerified = true))
                }
            }

            return result
        }

        /**
         * Merges cached OSM/SABRE cameras with live WzSabre [RoadAlert] camera reports (35 m dedup),
         * active Uniden R8w `0x01`/`0x02` detector GPS camera POIs (40 m subtype-preserving dedup,
         * excluding `0x03` User Marks), and `IDEA-01` MRCD-promoted Red-Light Cameras (45 m in-place
         * RLC/Combined verification merge) so directional lookahead, map plotting, and 75 m
         * RLC-to-Traffic-Light corroboration always reflect all active sources.
         */
        fun mergedCachedAndLiveCameras(
            cachedCameras: List<TrafficCamera>,
            liveSabreAlerts: List<RoadAlert> = emptyList(),
            nowMs: Long = System.currentTimeMillis(),
            detectorGpsPois: List<DetectorGpsPoi> = RadarAppState.detectorGpsPois.value,
            promotedRlcCameras: List<TrafficCamera> = promotedRlcCamerasProvider()
        ): List<TrafficCamera> {
            val persistentCached = cachedCameras.filterNot {
                it.source.equals(DETECTOR_GPS_SOURCE, ignoreCase = true) ||
                    it.id.startsWith("idea01_rlc_")
            }
            val liveCameras = liveSabreAlerts.mapNotNull { classifySabreCamera(it, nowMs) }
            val osmAndSabre = when {
                liveCameras.isEmpty() -> persistentCached
                persistentCached.isEmpty() -> deduplicateCameras(
                    overpassCameras = emptyList(),
                    sabreCameras = liveCameras,
                    radiusMeters = DEDUP_RADIUS_METERS
                )
                else -> deduplicateCameras(
                    overpassCameras = persistentCached,
                    sabreCameras = liveCameras,
                    radiusMeters = DEDUP_RADIUS_METERS
                )
            }
            val withDetectorPois = if (detectorGpsPois.isEmpty()) {
                osmAndSabre
            } else {
                mergeDetectorGpsCameras(
                    baseCameras = osmAndSabre,
                    detectorGpsPois = detectorGpsPois,
                    radiusMeters = DETECTOR_GPS_DEDUP_RADIUS_METERS,
                    nowMs = nowMs
                )
            }
            return if (promotedRlcCameras.isEmpty()) {
                withDetectorPois
            } else {
                mergePromotedMrcdRlcCameras(
                    baseCameras = withDetectorPois,
                    promotedRlcCameras = promotedRlcCameras,
                    mergeRadiusMeters = PROMOTED_RLC_MERGE_RADIUS_METERS
                )
            }
        }

        /**
         * Fail-closed pure-JVM additive union merge for cached OpenStreetMap cameras.
         *
         * - If [incoming] has no valid coordinate rows, returns [existing] unchanged.
         * - Preserves all [existing] cached cameras (never deletes old markers on update).
         * - Deduplicates incoming rows by exact [TrafficCamera.id] first, then by tight
         *   Haversine proximity (<= [dedupeRadiusMeters], default 35 m) + matching
         *   [TrafficCamera.type], upgrading missing road-name / speed-limit / bearing metadata
         *   and refreshing [TrafficCamera.updatedAtMs] without duplicating co-located pins.
         */
        fun mergeAdditiveOsmCameras(
            existing: List<TrafficCamera>,
            incoming: List<TrafficCamera>,
            dedupeRadiusMeters: Double = DEDUP_RADIUS_METERS
        ): List<TrafficCamera> {
            val validIncoming = incoming.filter { cam ->
                cam.id.isNotBlank() && CameraLocationResolver.isValidLatLng(cam.lat, cam.lng)
            }
            if (validIncoming.isEmpty()) return existing

            val safeRadius = if (dedupeRadiusMeters.isFinite() && dedupeRadiusMeters > 0.0) {
                dedupeRadiusMeters
            } else {
                DEDUP_RADIUS_METERS
            }
            val latCellDeg = maxOf(GRID_CELL_DEG, safeRadius / 111_000.0)
            val lngCellDeg = maxOf(GRID_CELL_DEG * 4.0, safeRadius / 25_000.0)

            val merged = ArrayList<TrafficCamera>(existing.size + validIncoming.size)
            val idToIndex = HashMap<String, Int>(existing.size + validIncoming.size)
            val grid = HashMap<Long, MutableList<Int>>(existing.size + validIncoming.size)

            fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFF_FFFFL)

            for (cam in existing) {
                val idx = merged.size
                merged.add(cam)
                if (cam.id.isNotBlank() && !idToIndex.containsKey(cam.id)) {
                    idToIndex[cam.id] = idx
                }
                if (CameraLocationResolver.isValidLatLng(cam.lat, cam.lng)) {
                    val cx = floor(cam.lat / latCellDeg).toInt()
                    val cy = floor(cam.lng / lngCellDeg).toInt()
                    grid.getOrPut(cellKey(cx, cy)) { ArrayList(2) }.add(idx)
                }
            }

            for (inc in validIncoming) {
                val exactIdx = idToIndex[inc.id]
                if (exactIdx != null) {
                    val cur = merged[exactIdx]
                    val mergedType = if (cur.type == inc.type) {
                        cur.type
                    } else {
                        TrafficCameraType.COMBINED
                    }
                    merged[exactIdx] = cur.copy(
                        type = mergedType,
                        bearingDeg = cur.bearingDeg ?: inc.bearingDeg,
                        speedLimitMph = cur.speedLimitMph ?: inc.speedLimitMph,
                        roadName = cur.roadName.ifBlank { inc.roadName },
                        source = cur.source.ifBlank { inc.source },
                        updatedAtMs = maxOf(cur.updatedAtMs, inc.updatedAtMs)
                    )
                    continue
                }

                val cx = floor(inc.lat / latCellDeg).toInt()
                val cy = floor(inc.lng / lngCellDeg).toInt()
                val incPt = LatLngPoint(inc.lat, inc.lng)
                var bestIdx = -1
                var bestDist = Double.POSITIVE_INFINITY

                for (dx in -1..1) {
                    for (dy in -1..1) {
                        val bucket = grid[cellKey(cx + dx, cy + dy)] ?: continue
                        for (idx in bucket) {
                            val candidate = merged[idx]
                            if (candidate.type != inc.type) continue
                            if (!CameraLocationResolver.isValidLatLng(candidate.lat, candidate.lng)) continue
                            val dist = AheadFilter.haversineMeters(
                                incPt,
                                LatLngPoint(candidate.lat, candidate.lng)
                            )
                            if (dist.isFinite() && dist <= safeRadius && dist < bestDist) {
                                bestDist = dist
                                bestIdx = idx
                            }
                        }
                    }
                }

                if (bestIdx >= 0) {
                    val cur = merged[bestIdx]
                    merged[bestIdx] = cur.copy(
                        bearingDeg = cur.bearingDeg ?: inc.bearingDeg,
                        speedLimitMph = cur.speedLimitMph ?: inc.speedLimitMph,
                        roadName = cur.roadName.ifBlank { inc.roadName },
                        source = cur.source.ifBlank { inc.source },
                        updatedAtMs = maxOf(cur.updatedAtMs, inc.updatedAtMs)
                    )
                } else {
                    val newIdx = merged.size
                    merged.add(inc)
                    idToIndex[inc.id] = newIdx
                    grid.getOrPut(cellKey(cx, cy)) { ArrayList(2) }.add(newIdx)
                }
            }

            return merged
        }
    }

    @Volatile
    private var lastAutoRefreshAttemptAtMs: Long = 0L

    private suspend fun loadMergedDeduplicatedCameras(): List<TrafficCamera> {
        val baseAll = dao.getAllCameras().map { it.toModel() }
        val overpass = baseAll.filterNot { it.source.equals("SABRE", ignoreCase = true) }
        val sabre = baseAll.filter { it.source.equals("SABRE", ignoreCase = true) }
        return deduplicateCameras(
            overpassCameras = overpass,
            sabreCameras = sabre,
            radiusMeters = DEDUP_RADIUS_METERS
        )
    }

    suspend fun loadCachedCameras(): List<TrafficCamera> = withContext(Dispatchers.IO) {
        OsmCameraSyncLogger.resolveContext(appContext)?.let { ctx ->
            runCatching { OsmCameraSyncLogger.ensureInitialized(ctx) }
        }
        loadMergedDeduplicatedCameras()
    }

    suspend fun ingestSabreAlerts(
        alerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera> = withContext(Dispatchers.IO) {
        val cameras = alerts.mapNotNull { classifySabreCamera(it, nowMs) }
        if (cameras.isNotEmpty()) {
            dao.upsertCameras(cameras.map { TrafficCameraEntity.fromModel(it) })
        }
        loadMergedDeduplicatedCameras()
    }

    /**
     * Regional Overpass camera refresh. Works on both Wi-Fi and cellular, queries all three OSM
     * camera schemas within [radiusMiles] (`10`, `15`, or `25`), defaults to fail-closed additive
     * merge (`replaceExisting = false`) so previously cached OSM cameras are preserved across
     * regions, and NEVER overwrites or clears the existing cache if Overpass fails, times out,
     * is rate-limited, or returns an empty camera list.
     */
    suspend fun refreshRegionalCamerasNow(
        location: Location,
        radiusMiles: Int = RadarHudSettings.DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI,
        nowMs: Long = System.currentTimeMillis(),
        centerSourceLabel: String = "GPS",
        isWeeklyAutoRefresh: Boolean = false,
        logContext: Context? = appContext,
        replaceExisting: Boolean = false,
        onMirrorAttempt: ((label: String, isFallback: Boolean) -> Unit)? = null
    ): RegionalCameraRefreshResult = withContext(Dispatchers.IO) {
        val safeRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(radiusMiles)
        val customUrl = OverpassCameraClient.normalizeCustomEndpointUrl(customEndpointProvider())
        val effectiveMirrors = OverpassCameraClient.resolveEffectiveMirrors(
            customEndpointUrl = customUrl,
            defaultMirrors = mirrors,
            lat = location.latitude,
            lng = location.longitude
        )
        val activeLogContext = OsmCameraSyncLogger.resolveContext(logContext ?: appContext)
        if (activeLogContext != null) {
            runCatching { OsmCameraSyncLogger.init(activeLogContext) }
            OsmCameraSyncLogger.logSyncStart(
                context = activeLogContext,
                isWeeklyAutoRefresh = isWeeklyAutoRefresh,
                radiusMiles = safeRadiusMi,
                centerSourceLabel = centerSourceLabel,
                isCustomEndpoint = customUrl != null,
                nowMs = nowMs
            )
        }
        val outcome = OverpassCameraClient.fetchRegionalCamerasDetailed(
            lat = location.latitude,
            lng = location.longitude,
            radiusMiles = safeRadiusMi,
            nowMs = nowMs,
            mirrors = effectiveMirrors,
            client = httpClient,
            apiKey = apiKeyProvider(),
            isCustomEndpoint = customUrl != null,
            logContext = activeLogContext,
            isManualRetry = !isWeeklyAutoRefresh,
            onMirrorAttempt = onMirrorAttempt
        )
        if (outcome.success) {
            val validIncoming = outcome.cameras.filter { cam ->
                cam.id.isNotBlank() && CameraLocationResolver.isValidLatLng(cam.lat, cam.lng)
            }
            if (validIncoming.isNotEmpty()) {
                if (replaceExisting) {
                    val dedupedOsm = mergeAdditiveOsmCameras(
                        existing = emptyList(),
                        incoming = validIncoming,
                        dedupeRadiusMeters = DEDUP_RADIUS_METERS
                    )
                    if (dedupedOsm.isNotEmpty()) {
                        dao.replaceOsmCameras(dedupedOsm.map { TrafficCameraEntity.fromModel(it) })
                    }
                } else {
                    val existingOsm = dao.getAllCameras()
                        .map { it.toModel() }
                        .filter { it.source.equals("OSM", ignoreCase = true) }
                    val mergedOsm = mergeAdditiveOsmCameras(
                        existing = existingOsm,
                        incoming = validIncoming,
                        dedupeRadiusMeters = DEDUP_RADIUS_METERS
                    )
                    val existingById = existingOsm.associateBy { it.id }
                    val toUpsert = mergedOsm.filter { cam -> existingById[cam.id] != cam }
                    if (toUpsert.isNotEmpty()) {
                        dao.mergeOsmCameras(toUpsert.map { TrafficCameraEntity.fromModel(it) })
                    }
                }
            }
            val merged = loadMergedDeduplicatedCameras()
            val counts = TrafficCameraDbStatus.countsFromCameras(merged).copy(
                lastFailureSummary = null
            )
            val resolvedLabel = outcome.mirrorLabel
                ?: OverpassCameraClient.friendlyLabelForMirror(
                    mirrorUrl = outcome.mirrorUsed.orEmpty(),
                    index = if (outcome.usedFallback) 1 else 0
                )
            if (activeLogContext != null) {
                OsmCameraSyncLogger.logSyncSuccess(
                    context = activeLogContext,
                    speedCount = counts.speedCameraCount,
                    redLightCount = counts.redLightCameraCount,
                    combinedCount = counts.combinedCameraCount,
                    totalCount = counts.totalCameraCount,
                    mirrorLabel = resolvedLabel
                )
                runCatching { OsmCameraSyncLogger.refreshStats(activeLogContext) }
            }
            runCatching {
                RadarAppState.updateTrafficCameraDbStatus(
                    RadarAppState.trafficCameraDbStatus.value.copy(lastFailureSummary = null)
                )
            }
            RegionalCameraRefreshResult(
                success = true,
                cameras = merged,
                counts = counts,
                updatedAtMs = nowMs,
                mirrorUsed = outcome.mirrorUsed,
                errorMessage = null,
                mirrorLabel = outcome.mirrorLabel,
                usedFallback = outcome.usedFallback,
                attempts = outcome.attempts
            )
        } else {
            val failureSummary = outcome.attempts
                .filterNot { it.succeeded }
                .joinToString(", ") { attempt ->
                    val detail = attempt.failureReason?.takeIf { it.isNotBlank() }
                        ?: attempt.httpStatusCode?.let { "HTTP $it" }
                        ?: "Failed"
                    "${attempt.label}: $detail"
                }
                .ifBlank { outcome.errorMessage?.takeIf { it.isNotBlank() } ?: "Overpass unavailable" }
            val existing = loadMergedDeduplicatedCameras()
            val counts = TrafficCameraDbStatus.countsFromCameras(existing).copy(
                lastFailureSummary = failureSummary
            )
            if (activeLogContext != null) {
                OsmCameraSyncLogger.logSyncFailure(
                    context = activeLogContext,
                    cachedCount = counts.totalCameraCount,
                    failureSummary = failureSummary
                )
                runCatching { OsmCameraSyncLogger.refreshStats(activeLogContext) }
            }
            runCatching {
                RadarAppState.updateTrafficCameraDbStatus(
                    RadarAppState.trafficCameraDbStatus.value.copy(lastFailureSummary = failureSummary)
                )
            }
            RegionalCameraRefreshResult(
                success = false,
                cameras = existing,
                counts = counts,
                updatedAtMs = 0L,
                mirrorUsed = null,
                errorMessage = failureSummary,
                mirrorLabel = null,
                usedFallback = false,
                attempts = outcome.attempts
            )
        }
    }

    /**
     * Automatic weekly Wi-Fi background refresh. Runs ONLY when:
     * 1. [weeklyWifiAutoRefreshEnabled] is `true`
     * 2. Device is currently on unmetered Wi-Fi
     * 3. Cache is empty or older than 7 days ([WEEKLY_REFRESH_INTERVAL_MS])
     * 4. Valid location is available and retry cooldown has elapsed
     *
     * Returns `null` when skipped without touching the network.
     */
    suspend fun maybeRefreshWeeklyOnWifi(
        context: Context,
        location: Location,
        radiusMiles: Int,
        weeklyWifiAutoRefreshEnabled: Boolean,
        lastUpdatedMs: Long,
        cachedCameraCount: Int,
        nowMs: Long = System.currentTimeMillis(),
        centerSourceLabel: String = "GPS",
        replaceExisting: Boolean = false,
        onMirrorAttempt: ((label: String, isFallback: Boolean) -> Unit)? = null
    ): RegionalCameraRefreshResult? = withContext(Dispatchers.IO) {
        val effectiveLogCtx = OsmCameraSyncLogger.resolveContext(appContext ?: context)
        if (effectiveLogCtx != null) {
            runCatching { OsmCameraSyncLogger.init(effectiveLogCtx) }
        }
        val isUnmeteredWifi = isUnmeteredWifiProvider(context)
        val eligible = shouldRunWeeklyAutoRefresh(
            weeklyWifiAutoRefreshEnabled = weeklyWifiAutoRefreshEnabled,
            isOnUnmeteredWifi = isUnmeteredWifi,
            lastUpdatedMs = lastUpdatedMs,
            cachedCameraCount = cachedCameraCount,
            hasValidLocation = CameraLocationResolver.isValidLatLng(location.latitude, location.longitude),
            nowMs = nowMs
        )
        if (!eligible) return@withContext null
        if (lastAutoRefreshAttemptAtMs > 0L && (nowMs - lastAutoRefreshAttemptAtMs) < AUTO_REFRESH_RETRY_COOLDOWN_MS) {
            return@withContext null
        }
        lastAutoRefreshAttemptAtMs = nowMs
        refreshRegionalCamerasNow(
            location = location,
            radiusMiles = radiusMiles,
            nowMs = nowMs,
            centerSourceLabel = centerSourceLabel,
            isWeeklyAutoRefresh = true,
            logContext = effectiveLogCtx,
            replaceExisting = replaceExisting,
            onMirrorAttempt = onMirrorAttempt
        )
    }
}

/**
 * Evaluates cached speed and red-light cameras ahead of the vehicle, strictly honoring
 * individual Speed Camera and Red-Light Camera settings toggles.
 */
object TrafficCameraAlertEngine {
    const val ALERT_LOOKAHEAD_METERS: Double = 650.0 // ~0.40 miles
    const val ALERT_CONE_HALF_ANGLE_DEG: Double = 38.0
    const val CAMERA_HEADING_TOLERANCE_DEG: Double = 55.0
    const val MRCD_CAMERA_MATCH_RADIUS_METERS: Double = 100.0
    const val LOW_SPEED_HEADING_GUARD_MPH: Double = LockoutEngine.LOW_SPEED_HEADING_GUARD_MPH
    const val RF_WINS_RLC_DEDUP_WINDOW_MS: Long = 15_000L
    const val RF_WINS_RLC_DEDUP_DISTANCE_METERS: Double = 150.0

    data class RfWinsRlcDedupDecision(
        val rfWinsSuppressStaticCameraCallout: Boolean,
        val attachRlcPillToActiveMrcdBanner: Boolean,
        val corroboratedCameraId: String? = null
    )

    fun isCameraTypeEnabled(type: TrafficCameraType, settings: RadarHudSettings): Boolean = when (type) {
        TrafficCameraType.SPEED_CAMERA -> settings.speedCameraAlertsEnabled
        TrafficCameraType.RED_LIGHT_CAMERA -> settings.redLightCameraAlertsEnabled
        TrafficCameraType.COMBINED -> settings.speedCameraAlertsEnabled || settings.redLightCameraAlertsEnabled
    }

    /**
     * Matches a cached SC/RLC [TrafficCamera] pin against active [GeoLockoutRule] entries using
     * direct `linkedCameraId` matching first and Haversine radius + directional heading cone
     * fallback (with `< 5 mph` last-valid-heading guard).
     */
    fun findMatchingLockout(
        camera: TrafficCamera,
        lockouts: List<GeoLockoutRule>,
        vehicleHeadingDeg: Double? = null,
        speedMph: Double? = null,
        lastValidHeadingDeg: Double? = null,
        headingMode: LockoutEngine.CameraHeadingMatchMode = LockoutEngine.CameraHeadingMatchMode.DIRECTIONAL
    ): GeoLockoutRule? {
        return LockoutEngine.findMatchingCameraLockout(
            camera = camera,
            lockouts = lockouts,
            vehicleHeadingDeg = vehicleHeadingDeg,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg,
            headingMode = headingMode
        )
    }

    fun isCameraSuppressedByLockout(
        camera: TrafficCamera,
        lockouts: List<GeoLockoutRule>,
        vehicleHeadingDeg: Double? = null,
        speedMph: Double? = null,
        lastValidHeadingDeg: Double? = null,
        headingMode: LockoutEngine.CameraHeadingMatchMode = LockoutEngine.CameraHeadingMatchMode.DIRECTIONAL
    ): Boolean {
        return findMatchingLockout(
            camera = camera,
            lockouts = lockouts,
            vehicleHeadingDeg = vehicleHeadingDeg,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg,
            headingMode = headingMode
        ) != null
    }

    /**
     * Finds the nearest cached SC/RLC camera pin within [maxRadiusMeters] (default `100 m`) of an
     * incoming encounter point. When the camera carries a direction tag (`bearingDeg != null`),
     * enforces directional heading-cone alignment (using [lastValidHeadingDeg] when `< 5 mph`).
     */
    fun findNearestCameraForMrcdConfirmation(
        lat: Double,
        lng: Double,
        headingDeg: Double?,
        cameras: List<TrafficCamera>,
        maxRadiusMeters: Double = MRCD_CAMERA_MATCH_RADIUS_METERS,
        speedMph: Double? = null,
        lastValidHeadingDeg: Double? = null,
        headingToleranceDeg: Double = CAMERA_HEADING_TOLERANCE_DEG
    ): TrafficCamera? {
        if (cameras.isEmpty() || !lat.isFinite() || !lng.isFinite()) return null
        val targetPt = LatLngPoint(lat, lng)
        val safeRadius = (if (maxRadiusMeters.isFinite()) maxRadiusMeters else MRCD_CAMERA_MATCH_RADIUS_METERS)
            .coerceIn(25.0, 300.0)
        val effectiveHeading = LockoutEngine.resolveEffectiveHeadingDeg(
            speedMph = speedMph,
            currentHeadingDeg = headingDeg,
            lastValidHeadingDeg = lastValidHeadingDeg
        )
        val safeTol = (if (headingToleranceDeg.isFinite()) headingToleranceDeg else CAMERA_HEADING_TOLERANCE_DEG)
            .coerceIn(15.0, 90.0)

        var bestCam: TrafficCamera? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (i in cameras.indices) {
            val cam = cameras[i]
            if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
            val dist = AheadFilter.haversineMeters(targetPt, LatLngPoint(cam.lat, cam.lng))
            if (!dist.isFinite() || dist > safeRadius) continue

            val camDir = cam.bearingDeg?.takeIf { it.isFinite() }
            if (camDir != null) {
                if (effectiveHeading == null) continue
                if (angularDifferenceDeg(effectiveHeading, camDir) > safeTol) continue
            }

            if (dist < bestDist) {
                bestDist = dist
                bestCam = cam
            }
        }
        return bestCam
    }

    fun findNearestAheadCamera(
        location: Location,
        cameras: List<TrafficCamera>,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): ActiveCameraAlert? {
        if (cameras.isEmpty() || !location.latitude.isFinite() || !location.longitude.isFinite()) return null
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val hasHeading = location.hasBearing() &&
            location.bearing.isFinite() &&
            (!location.hasSpeed() || (location.speed.isFinite() && location.speed >= 1.5f))
        val carHeading = if (hasHeading) location.bearing.toDouble() else 0.0

        var best: ActiveCameraAlert? = null
        for (cam in cameras) {
            if (!isCameraTypeEnabled(cam.type, settings)) continue
            if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
            val camPt = LatLngPoint(cam.lat, cam.lng)
            val dist = AheadFilter.haversineMeters(carPt, camPt)
            if (!dist.isFinite() || dist > ALERT_LOOKAHEAD_METERS || dist < 12.0) continue

            if (hasHeading) {
                val bearingToCam = AheadFilter.bearingDegrees(carPt, camPt)
                val angleDiff = angularDifferenceDeg(carHeading, bearingToCam)
                if (angleDiff > ALERT_CONE_HALF_ANGLE_DEG) continue

                val camDir = cam.bearingDeg?.takeIf { it.isFinite() }
                if (camDir != null && angularDifferenceDeg(carHeading, camDir) > CAMERA_HEADING_TOLERANCE_DEG) {
                    continue
                }
            }

            if (best == null || dist < best.distanceMeters) {
                best = ActiveCameraAlert(
                    camera = cam,
                    distanceMeters = dist.roundToInt(),
                    announcedAtMs = nowMs
                )
            }
        }
        return best
    }

    /**
     * Suppresses phone-speaker TTS callouts for detector-only (`DETECTOR_GPS`) camera alerts while
     * the Uniden R8 BLE link is actively connected so the R8w handles audio without double-speaking.
     * Visual HUD/map proximity alerts and linked lockout suppression (`suppressCameraCallout`)
     * remain unaffected.
     */
    fun shouldSuppressCameraAudioForDetectorLink(
        camera: TrafficCamera,
        isR8BleConnected: Boolean
    ): Boolean = isR8BleConnected &&
        camera.source.equals(TrafficCameraRepository.DETECTOR_GPS_SOURCE, ignoreCase = true)

    /**
     * Pure-JVM `15 s / 150 m` RF-Wins Red-Light Camera alert deduplication evaluator:
     * - When the detector is silent (no active MRCD/GATSO bogey and no recent MRCD RF within
     *   [RF_WINS_RLC_DEDUP_WINDOW_MS] + [RF_WINS_RLC_DEDUP_DISTANCE_METERS]), returns
     *   `rfWinsSuppressStaticCameraCallout = false` so the static `650 m` RLC callout fires normally.
     * - When live MRCD/GATSO RF is active on the `<= 650 m` RLC approach, suppresses the duplicate
     *   static camera callout and sets `attachRlcPillToActiveMrcdBanner = true`.
     * - When live MRCD/GATSO RF was seen within the last `15_000 ms` and `<= 150.0 m`, continues
     *   suppressing the duplicate static camera callout (`attachRlcPillToActiveMrcdBanner = false`
     *   once the live bogey is no longer active).
     */
    fun evaluateRfWinsRlcAlertDedup(
        aheadCameraAlert: ActiveCameraAlert?,
        hasLiveMrcdOrGatsoBogeyNow: Boolean,
        lastLiveMrcdRfSeenAtMs: Long,
        lastLiveMrcdRfPoint: LatLngPoint?,
        carPoint: LatLngPoint?,
        nowMs: Long
    ): RfWinsRlcDedupDecision {
        val alert = aheadCameraAlert ?: return RfWinsRlcDedupDecision(
            rfWinsSuppressStaticCameraCallout = false,
            attachRlcPillToActiveMrcdBanner = false,
            corroboratedCameraId = null
        )
        val camera = alert.camera
        if (camera.type != TrafficCameraType.RED_LIGHT_CAMERA &&
            camera.type != TrafficCameraType.COMBINED
        ) {
            return RfWinsRlcDedupDecision(
                rfWinsSuppressStaticCameraCallout = false,
                attachRlcPillToActiveMrcdBanner = false,
                corroboratedCameraId = null
            )
        }
        if (alert.distanceMeters < 0 || alert.distanceMeters > ALERT_LOOKAHEAD_METERS.roundToInt()) {
            return RfWinsRlcDedupDecision(
                rfWinsSuppressStaticCameraCallout = false,
                attachRlcPillToActiveMrcdBanner = false,
                corroboratedCameraId = null
            )
        }

        if (hasLiveMrcdOrGatsoBogeyNow) {
            return RfWinsRlcDedupDecision(
                rfWinsSuppressStaticCameraCallout = true,
                attachRlcPillToActiveMrcdBanner = true,
                corroboratedCameraId = camera.id
            )
        }

        val withinRecentTimeWindow = lastLiveMrcdRfSeenAtMs > 0L &&
            nowMs >= lastLiveMrcdRfSeenAtMs &&
            (nowMs - lastLiveMrcdRfSeenAtMs) <= RF_WINS_RLC_DEDUP_WINDOW_MS
        val withinRecentDistanceWindow = withinRecentTimeWindow &&
            lastLiveMrcdRfPoint != null &&
            carPoint != null &&
            lastLiveMrcdRfPoint.lat.isFinite() &&
            lastLiveMrcdRfPoint.lng.isFinite() &&
            carPoint.lat.isFinite() &&
            carPoint.lng.isFinite() &&
            AheadFilter.haversineMeters(lastLiveMrcdRfPoint, carPoint) <= RF_WINS_RLC_DEDUP_DISTANCE_METERS

        return if (withinRecentDistanceWindow) {
            RfWinsRlcDedupDecision(
                rfWinsSuppressStaticCameraCallout = true,
                attachRlcPillToActiveMrcdBanner = false,
                corroboratedCameraId = camera.id
            )
        } else {
            RfWinsRlcDedupDecision(
                rfWinsSuppressStaticCameraCallout = false,
                attachRlcPillToActiveMrcdBanner = false,
                corroboratedCameraId = null
            )
        }
    }

    private fun angularDifferenceDeg(a: Double, b: Double): Double {
        val diff = abs((a - b + 540.0) % 360.0 - 180.0)
        return diff.coerceIn(0.0, 180.0)
    }
}
