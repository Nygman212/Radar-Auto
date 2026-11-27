package com.example.service

import android.location.Location
import android.os.SystemClock
import com.example.state.RadarAppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

data class ResolvedRoadLimit(
    val limitMph: Int?,
    val roadName: String? = null,
    val source: String = "NONE",
    val roadUseTags: List<String> = emptyList(),
    val city: String? = null,
    val state: String? = null,
    val streetNumber: String? = null,
    val formattedAddress: String? = null
)

/**
 * Queries real posted road speed limits and active street/highway names exclusively via the
 * TomTom Reverse Geocoding API (`returnSpeedLimit=true`). Throttled cleanly by distance and time
 * to conserve battery and API quota.
 */
class SpeedLimitProvider(
    private val client: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 5L,
        readTimeoutSec = 8L
    )
) {
    companion object {
        private const val MIN_DISTANCE_METERS = 120f
        private const val MIN_STATIONARY_MOVE_METERS = 25f
        private const val MIN_REFRESH_INTERVAL_MS = 12_000L
        private const val FAILURE_COOLDOWN_MS = 12_000L
        private const val SEARCH_RADIUS_METERS = 100
        private const val KPH_TO_MPH = 0.62137119
    }

    private var lastQueryLocation: Location? = null
    private var lastQueryTimeMs: Long = 0L
    private var lastFailureTimeMs: Long = 0L
    private var lastResolvedLimitMph: Int? = null
    private var lastResolvedRoadName: String? = null
    private var lastResolvedRoadUseTags: List<String> = emptyList()
    private var lastResolvedCity: String? = null
    private var lastResolvedState: String? = null
    private var lastResolvedStreetNumber: String? = null
    private var lastResolvedFormattedAddress: String? = null
    private var consecutiveEmptyCount: Int = 0

    fun shouldQuery(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        minRefreshIntervalMs: Long = MIN_REFRESH_INTERVAL_MS
    ): Boolean {
        if (minRefreshIntervalMs <= 0L) return false
        if (lastFailureTimeMs > 0L && (nowMs - lastFailureTimeMs) < FAILURE_COOLDOWN_MS) {
            return false
        }
        val prevLoc = lastQueryLocation ?: return true
        val elapsed = nowMs - lastQueryTimeMs
        val movedMeters = prevLoc.distanceTo(location)
        if (movedMeters >= MIN_DISTANCE_METERS) return true
        if (elapsed < minRefreshIntervalMs) return false
        return movedMeters >= MIN_STATIONARY_MOVE_METERS || lastResolvedLimitMph == null
    }

    suspend fun maybeFetchSpeedLimitMph(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        apiKeyOverride: String? = null
    ): Result<Int?> = maybeFetchRoadLimit(location, nowMs, apiKeyOverride).map { it.limitMph }

    suspend fun maybeFetchRoadLimit(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        apiKeyOverride: String? = null,
        minRefreshIntervalMs: Long = MIN_REFRESH_INTERVAL_MS
    ): Result<ResolvedRoadLimit> = withContext(Dispatchers.IO) {
        if (!shouldQuery(location, nowMs, minRefreshIntervalMs)) {
            return@withContext Result.success(
                ResolvedRoadLimit(
                    limitMph = lastResolvedLimitMph,
                    roadName = lastResolvedRoadName,
                    source = "CACHE",
                    roadUseTags = lastResolvedRoadUseTags,
                    city = lastResolvedCity,
                    state = lastResolvedState,
                    streetNumber = lastResolvedStreetNumber,
                    formattedAddress = lastResolvedFormattedAddress
                )
            )
        }

        val apiKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey())
        if (apiKey == null) {
            RadarAppState.recordTomTomApiResult(missingKey = true, endpoint = "SpeedLimit")
            return@withContext Result.success(ResolvedRoadLimit(null, null, "NO_TOMTOM_KEY"))
        }

        val url = buildReverseGeocodeUrl(location.latitude, location.longitude, apiKey)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val startMs = SystemClock.elapsedRealtime()
        var recordedHttpStatus = false
        val attempt = runCatching {
            client.newCall(request).execute().use { response ->
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                recordedHttpStatus = true
                RadarAppState.recordTomTomApiResult(
                    httpCode = response.code,
                    latencyMs = elapsedMs,
                    endpoint = "SpeedLimit"
                )
                if (!response.isSuccessful) {
                    error("TomTom Reverse Geocode HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val resolved = parseTomTomReverseGeocodeJson(body)
                lastQueryLocation = Location(location)
                lastQueryTimeMs = nowMs
                lastFailureTimeMs = 0L

                if (resolved.roadName != null) {
                    lastResolvedRoadName = resolved.roadName
                    lastResolvedStreetNumber = resolved.streetNumber
                } else if (resolved.streetNumber != null) {
                    lastResolvedStreetNumber = resolved.streetNumber
                }
                if (resolved.formattedAddress != null) {
                    lastResolvedFormattedAddress = resolved.formattedAddress
                } else if (resolved.roadName != null) {
                    lastResolvedFormattedAddress = resolved.roadName
                }
                if (resolved.city != null) {
                    lastResolvedCity = resolved.city
                }
                if (resolved.state != null) {
                    lastResolvedState = resolved.state
                }
                if (resolved.roadUseTags.isNotEmpty()) {
                    lastResolvedRoadUseTags = resolved.roadUseTags
                }

                if (resolved.limitMph != null) {
                    consecutiveEmptyCount = 0
                    lastResolvedLimitMph = resolved.limitMph
                    resolved
                } else {
                    consecutiveEmptyCount++
                    if (consecutiveEmptyCount < 2 && lastResolvedLimitMph != null) {
                        resolved.copy(limitMph = lastResolvedLimitMph, source = "HELD")
                    } else {
                        lastResolvedLimitMph = null
                        resolved
                    }
                }
            }
        }
        if (attempt.isFailure) {
            lastFailureTimeMs = nowMs
            if (!recordedHttpStatus) {
                RadarAppState.recordTomTomApiResult(
                    latencyMs = SystemClock.elapsedRealtime() - startMs,
                    networkError = true,
                    endpoint = "SpeedLimit"
                )
            }
        }
        attempt
    }

    internal fun buildReverseGeocodeUrl(lat: Double, lng: Double, apiKey: String): String {
        return String.format(
            Locale.US,
            "%s/reverseGeocode/%.6f,%.6f.json?key=%s&returnSpeedLimit=true&returnRoadUse=true&radius=%d",
            MapsConfig.TOMTOM_SEARCH_BASE_URL,
            lat,
            lng,
            apiKey,
            SEARCH_RADIUS_METERS
        )
    }

    internal fun parseTomTomReverseGeocodeJson(rawJson: String): ResolvedRoadLimit {
        if (rawJson.isBlank()) return ResolvedRoadLimit(null)
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ResolvedRoadLimit(null)
        val addresses = root.optJSONArray("addresses") ?: return ResolvedRoadLimit(null)
        if (addresses.length() == 0) return ResolvedRoadLimit(null)

        val first = addresses.optJSONObject(0) ?: return ResolvedRoadLimit(null)
        val addr = first.optJSONObject("address") ?: return ResolvedRoadLimit(null)

        val speedLimitStr = addr.optString("speedLimit", "").trim()
        val parsedMph = parseTomTomSpeedLimitToMph(speedLimitStr)

        val routeNumbers = addr.optJSONArray("routeNumbers")
        val routeNum = if (routeNumbers != null && routeNumbers.length() > 0) {
            routeNumbers.optString(0, "").trim()
        } else {
            ""
        }
        val streetNumber = addr.optString("streetNumber", "").trim().takeIf { it.isNotEmpty() }
        val street = addr.optString("streetName", "").trim()
            .ifBlank { addr.optString("street", "").trim() }
        val streetNameAndNumber = addr.optString("streetNameAndNumber", "").trim()
        val formattedStreet = AddressDisplayFormatter.formatStreetAddressHouseNumberFirst(
            streetNumber = streetNumber,
            streetName = street,
            streetNameAndNumber = streetNameAndNumber
        )

        val roadName = when {
            routeNum.isNotBlank() && formattedStreet != null && !formattedStreet.contains(routeNum, ignoreCase = true) ->
                "$routeNum • $formattedStreet"
            routeNum.isNotBlank() && street.isNotBlank() && !street.contains(routeNum, ignoreCase = true) ->
                "$routeNum • $street"
            routeNum.isNotBlank() -> routeNum
            formattedStreet != null -> formattedStreet
            street.isNotBlank() -> street
            else -> null
        }

        val roadUseTags = buildList {
            val arr = addr.optJSONArray("roadUse")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val tag = arr.optString(i, "").trim()
                    if (tag.isNotEmpty()) add(tag)
                }
            }
        }

        val city = addr.optString("municipality", "").trim()
            .ifBlank { addr.optString("municipalitySubdivision", "").trim() }
            .ifBlank { addr.optString("localName", "").trim() }
            .ifBlank { null }
        val state = addr.optString("countrySubdivisionCode", "").trim()
            .ifBlank { addr.optString("countrySubdivisionName", "").trim() }
            .ifBlank { addr.optString("countrySubdivision", "").trim() }
            .ifBlank { null }

        return ResolvedRoadLimit(
            limitMph = parsedMph,
            roadName = roadName,
            source = if (parsedMph != null) "TOMTOM_SPEED_LIMIT" else "TOMTOM_ROAD_ONLY",
            roadUseTags = roadUseTags,
            city = city,
            state = state,
            streetNumber = streetNumber,
            formattedAddress = formattedStreet ?: roadName
        )
    }

    internal fun parseTomTomSpeedLimitToMph(rawSpeedLimit: String?): Int? {
        if (rawSpeedLimit.isNullOrBlank()) return null
        val cleaned = rawSpeedLimit.trim().uppercase(Locale.US)
        val numericMatch = Regex("""(\d+(?:\.\d+)?)""").find(cleaned) ?: return null
        val value = numericMatch.groupValues[1].toDoubleOrNull() ?: return null
        if (!value.isFinite() || value <= 0.0) return null

        val mph = when {
            cleaned.contains("KPH") || cleaned.contains("KMH") || cleaned.contains("KM/H") ->
                (value * KPH_TO_MPH).roundToInt()
            else -> value.roundToInt()
        }
        return mph.takeIf { it in 5..100 }
    }
}
