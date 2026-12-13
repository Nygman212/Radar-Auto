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
        const val HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH: Double = 45.0
        const val PARALLEL_LOCAL_MAX_REJECT_LIMIT_MPH: Int = 35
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
    private var lastConfirmedHighwayLimitMph: Int? = null
    private var lastConfirmedHighwayRoadName: String? = null
    private var lastConfirmedHighwayRoadUseTags: List<String> = emptyList()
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
        minRefreshIntervalMs: Long = MIN_REFRESH_INTERVAL_MS,
        currentSpeedMphOverride: Double? = null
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
        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown(nowMs)) {
            return@withContext Result.success(
                ResolvedRoadLimit(
                    limitMph = lastResolvedLimitMph,
                    roadName = lastResolvedRoadName,
                    source = "AUTH_COOLDOWN",
                    roadUseTags = lastResolvedRoadUseTags,
                    city = lastResolvedCity,
                    state = lastResolvedState,
                    streetNumber = lastResolvedStreetNumber,
                    formattedAddress = lastResolvedFormattedAddress
                )
            )
        }

        val effectiveSpeedMph = currentSpeedMphOverride ?: run {
            val locMph = if (location.hasSpeed()) location.speed * 2.23693629 else 0.0
            maxOf(locMph, RadarAppState.currentSpeedMph.value)
        }
        val isHighwayContext = effectiveSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH ||
            RadarAppState.drivingEnvironmentMode.value == DrivingEnvironmentMode.HIGHWAY

        val headingDeg = location.takeIf { it.hasBearing() && it.bearing.isFinite() }?.bearing?.toDouble()
        val url = buildReverseGeocodeUrl(location.latitude, location.longitude, apiKey, headingDeg)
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
                if (apiKeyOverride == null && (response.code == 401 || response.code == 403)) {
                    MapsConfig.recordUnauthorizedResponse(nowMs)
                }
                RadarAppState.recordTomTomApiResult(
                    httpCode = response.code,
                    latencyMs = elapsedMs,
                    endpoint = "SpeedLimit"
                )
                if (!response.isSuccessful) {
                    error("TomTom Reverse Geocode HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val rawResolved = parseTomTomReverseGeocodeJson(
                    rawJson = body,
                    currentSpeedMph = effectiveSpeedMph,
                    isHighwayContext = isHighwayContext
                )
                val resolved = applyHighwayParallelRoadGuard(
                    candidate = rawResolved,
                    currentSpeedMph = effectiveSpeedMph
                )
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

    /**
     * Prevents highway-speed (`> 45 mph`) reverse-geocoding regressions where TomTom snaps onto
     * a parallel local service road (e.g. Riverside Dr `25 mph` alongside Henry Hudson Pkwy `50 mph`).
     * When traveling `> 45 mph` and the candidate road is a local/city road with a speed limit `<= 35 mph`
     * (and not an explicit highway route), holds the last confirmed highway speed limit (`>= 45 mph`)
     * and highway road metadata until a valid highway-class limit is resolved or speed drops.
     */
    internal fun applyHighwayParallelRoadGuard(
        candidate: ResolvedRoadLimit,
        currentSpeedMph: Double
    ): ResolvedRoadLimit {
        val isCandidateHighwayRoad = LocationDrivingModeClassifier.isExplicitHighwayMetadata(
            roadName = candidate.roadName,
            roadUseTags = candidate.roadUseTags
        )
        val isCandidateHighwayLimit = (candidate.limitMph != null && candidate.limitMph >= 45) ||
            (isCandidateHighwayRoad && candidate.limitMph != null && candidate.limitMph >= 40)

        if (isCandidateHighwayLimit) {
            lastConfirmedHighwayLimitMph = candidate.limitMph
            if (!candidate.roadName.isNullOrBlank()) {
                lastConfirmedHighwayRoadName = candidate.roadName
            }
            if (candidate.roadUseTags.isNotEmpty()) {
                lastConfirmedHighwayRoadUseTags = candidate.roadUseTags
            }
            return candidate
        }

        if (isCandidateHighwayRoad) {
            if (!candidate.roadName.isNullOrBlank()) {
                lastConfirmedHighwayRoadName = candidate.roadName
            }
            if (candidate.roadUseTags.isNotEmpty()) {
                lastConfirmedHighwayRoadUseTags = candidate.roadUseTags
            }
            if (candidate.limitMph == null && currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH && lastConfirmedHighwayLimitMph != null) {
                return candidate.copy(
                    limitMph = lastConfirmedHighwayLimitMph,
                    source = "HELD_HIGHWAY_GUARD"
                )
            }
            return candidate
        }

        val isTravelingAtHighwaySpeed = currentSpeedMph.isFinite() &&
            currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH
        if (!isTravelingAtHighwaySpeed) {
            return candidate
        }

        val isCandidateLocalLowSpeed = (candidate.limitMph != null && candidate.limitMph <= PARALLEL_LOCAL_MAX_REJECT_LIMIT_MPH) ||
            LocationDrivingModeClassifier.isExplicitCityMetadata(candidate.roadName, candidate.roadUseTags)

        if (isCandidateLocalLowSpeed) {
            val heldHighwayLimit = lastConfirmedHighwayLimitMph
                ?: lastResolvedLimitMph?.takeIf { it >= 45 }
            val heldHighwayRoad = lastConfirmedHighwayRoadName ?: candidate.roadName
            val heldHighwayTags = lastConfirmedHighwayRoadUseTags.ifEmpty { emptyList() }
            if (heldHighwayLimit != null) {
                return candidate.copy(
                    limitMph = heldHighwayLimit,
                    roadName = heldHighwayRoad,
                    roadUseTags = heldHighwayTags,
                    source = "HELD_HIGHWAY_GUARD"
                )
            }
        }

        return candidate
    }

    internal fun buildReverseGeocodeUrl(
        lat: Double,
        lng: Double,
        apiKey: String,
        headingDeg: Double? = null
    ): String {
        val baseUrl = String.format(
            Locale.US,
            "%s/reverseGeocode/%.6f,%.6f.json?key=%s&returnSpeedLimit=true&returnRoadUse=true&radius=%d",
            MapsConfig.TOMTOM_SEARCH_BASE_URL,
            lat,
            lng,
            apiKey,
            SEARCH_RADIUS_METERS
        )
        return if (headingDeg != null && headingDeg.isFinite()) {
            val normalizedHeading = (((headingDeg % 360.0) + 360.0) % 360.0).roundToInt() % 360
            "$baseUrl&heading=$normalizedHeading"
        } else {
            baseUrl
        }
    }

    internal fun parseTomTomReverseGeocodeJson(
        rawJson: String,
        currentSpeedMph: Double = 0.0,
        isHighwayContext: Boolean = false
    ): ResolvedRoadLimit {
        if (rawJson.isBlank()) return ResolvedRoadLimit(null)
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ResolvedRoadLimit(null)
        val addresses = root.optJSONArray("addresses") ?: return ResolvedRoadLimit(null)
        if (addresses.length() == 0) return ResolvedRoadLimit(null)

        val candidates = mutableListOf<ResolvedRoadLimit>()
        for (idx in 0 until addresses.length()) {
            val item = addresses.optJSONObject(idx) ?: continue
            val addr = item.optJSONObject("address") ?: continue
            candidates.add(parseSingleAddressCandidate(addr))
        }
        if (candidates.isEmpty()) return ResolvedRoadLimit(null)

        if (candidates.size > 1 && (currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH || isHighwayContext)) {
            val highwayCandidate = candidates.firstOrNull { cand ->
                LocationDrivingModeClassifier.isExplicitHighwayMetadata(cand.roadName, cand.roadUseTags) ||
                    (cand.limitMph != null && cand.limitMph >= 45)
            }
            if (highwayCandidate != null) {
                return highwayCandidate
            }
        }
        return candidates.first()
    }

    private fun parseSingleAddressCandidate(addr: JSONObject): ResolvedRoadLimit {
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
