package com.example.service

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.SpeedLimitEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ResolvedRoadLimit(
    val limitMph: Int?,
    val roadName: String? = null,
    val source: String = "NONE"
)

/**
 * Queries real road posted speed limits (OSM Overpass `maxspeed`, implicit zone tags,
 * and `highway` classification fallback across dual Overpass mirrors) around the driver's
 * current GPS coordinates. Throttled politely by distance/time; returns null when offline.
 */
class SpeedLimitProvider(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private val OVERPASS_MIRRORS = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"
        )
        private const val MIN_DISTANCE_METERS = 160f
        private const val MIN_REFRESH_INTERVAL_MS = 15_000L
        private const val FAILURE_COOLDOWN_MS = 12_000L
        private const val SEARCH_RADIUS_METERS = 120
    }

    private var lastQueryLocation: Location? = null
    private var lastQueryTimeMs: Long = 0L
    private var lastFailureTimeMs: Long = 0L
    private var lastResolvedLimitMph: Int? = null
    private var consecutiveEmptyCount: Int = 0

    fun shouldQuery(location: Location, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (lastFailureTimeMs > 0L && (nowMs - lastFailureTimeMs) < FAILURE_COOLDOWN_MS) {
            return false
        }
        val prevLoc = lastQueryLocation ?: return true
        val elapsed = nowMs - lastQueryTimeMs
        val movedMeters = prevLoc.distanceTo(location)
        return movedMeters >= MIN_DISTANCE_METERS || elapsed >= MIN_REFRESH_INTERVAL_MS
    }

    suspend fun maybeFetchSpeedLimitMph(
        location: Location,
        nowMs: Long = System.currentTimeMillis()
    ): Result<Int?> = maybeFetchRoadLimit(location, nowMs).map { it.limitMph }

    suspend fun maybeFetchRoadLimit(
        location: Location,
        nowMs: Long = System.currentTimeMillis()
    ): Result<ResolvedRoadLimit> = withContext(Dispatchers.IO) {
        if (!shouldQuery(location, nowMs)) {
            return@withContext Result.success(
                ResolvedRoadLimit(limitMph = lastResolvedLimitMph, source = "CACHE")
            )
        }

        val query = String.format(
            Locale.US,
            "[out:json][timeout:8];way(around:%d,%.6f,%.6f)[\"highway\"];out tags center 12;",
            SEARCH_RADIUS_METERS,
            location.latitude,
            location.longitude
        )

        var lastError: Throwable? = null
        for (mirrorUrl in OVERPASS_MIRRORS) {
            val attempt = runCatching {
                val encodedQuery = URLEncoder.encode(query, "UTF-8")
                val request = Request.Builder()
                    .url(mirrorUrl)
                    .header("User-Agent", MapsConfig.USER_AGENT)
                    .post("data=$encodedQuery".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        error("Overpass HTTP ${response.code} (${mirrorUrl.substringAfter("://").substringBefore('/')})")
                    }
                    val body = response.body?.string().orEmpty()
                    val resolved = resolveOverpassRoadLimit(
                        jsonBody = body,
                        refLat = location.latitude,
                        refLng = location.longitude
                    )
                    lastQueryLocation = Location(location)
                    lastQueryTimeMs = nowMs
                    lastFailureTimeMs = 0L

                    if (resolved.limitMph != null) {
                        consecutiveEmptyCount = 0
                        lastResolvedLimitMph = resolved.limitMph
                        resolved
                    } else {
                        consecutiveEmptyCount++
                        // Hold prior valid limit across a single transient ramp/bridge gap
                        if (consecutiveEmptyCount < 2 && lastResolvedLimitMph != null) {
                            resolved.copy(limitMph = lastResolvedLimitMph, source = "HELD")
                        } else {
                            lastResolvedLimitMph = null
                            resolved
                        }
                    }
                }
            }
            if (attempt.isSuccess) {
                return@withContext attempt
            }
            lastError = attempt.exceptionOrNull()
        }

        lastFailureTimeMs = System.currentTimeMillis()
        Result.failure(lastError ?: IllegalStateException("All Overpass mirrors unavailable"))
    }

    internal fun parseOverpassMaxspeedResponse(
        jsonBody: String,
        refLat: Double? = null,
        refLng: Double? = null
    ): Int? = resolveOverpassRoadLimit(jsonBody, refLat, refLng).limitMph

    internal fun resolveOverpassRoadLimit(
        jsonBody: String,
        refLat: Double? = null,
        refLng: Double? = null
    ): ResolvedRoadLimit {
        if (jsonBody.isBlank()) return ResolvedRoadLimit(null)
        val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return ResolvedRoadLimit(null)
        val elements = root.optJSONArray("elements") ?: return ResolvedRoadLimit(null)

        data class Candidate(
            val priority: Int,
            val highwayRank: Int,
            val distanceMeters: Double,
            val mph: Int,
            val roadName: String?,
            val source: String
        )

        val candidates = mutableListOf<Candidate>()
        val refPoint = if (refLat != null && refLng != null) LatLngPoint(refLat, refLng) else null

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val tags = el.optJSONObject("tags") ?: continue
            val highway = tags.optString("highway").trim().lowercase()
            if (highway.isBlank()) continue

            // Ignore non-vehicular paths so sidewalks/cycleways don't override roadways
            if (highway in IGNORED_HIGHWAYS) continue

            val roadName = tags.optString("ref").takeIf { it.isNotBlank() }
                ?: tags.optString("name").takeIf { it.isNotBlank() }

            val explicitCandidate = tags.optString("maxspeed").takeIf { it.isNotBlank() }
                ?: tags.optString("maxspeed:forward").takeIf { it.isNotBlank() }
                ?: tags.optString("maxspeed:backward").takeIf { it.isNotBlank() }
                ?: tags.optString("maxspeed:advisory").takeIf { it.isNotBlank() }

            val zoneCandidate = tags.optString("maxspeed:type").takeIf { it.isNotBlank() }
                ?: tags.optString("source:maxspeed").takeIf { it.isNotBlank() }
                ?: explicitCandidate

            val explicitMph = SpeedLimitEvaluator.parseOsmMaxspeedToMph(explicitCandidate)
            val implicitZoneMph = if (explicitMph == null) {
                SpeedLimitEvaluator.parseImplicitZoneMph(zoneCandidate)
            } else {
                null
            }
            val inferredClassMph = if (explicitMph == null && implicitZoneMph == null) {
                SpeedLimitEvaluator.inferDefaultMphFromHighwayClass(highway)
            } else {
                null
            }

            val mph = explicitMph ?: implicitZoneMph ?: inferredClassMph ?: continue
            val priority = when {
                explicitMph != null -> 0
                implicitZoneMph != null -> 1
                else -> 2
            }
            val source = when (priority) {
                0 -> "OSM_MAXSPEED"
                1 -> "OSM_ZONE"
                else -> "OSM_CLASS_${highway.uppercase(Locale.US)}"
            }

            val center = el.optJSONObject("center")
            val distMeters = if (refPoint != null && center != null) {
                val cLat = center.optDouble("lat", Double.NaN)
                val cLng = center.optDouble("lon", Double.NaN)
                if (cLat.isFinite() && cLng.isFinite()) {
                    AheadFilter.haversineMeters(refPoint, LatLngPoint(cLat, cLng))
                } else {
                    1_000.0
                }
            } else {
                i.toDouble()
            }

            candidates.add(
                Candidate(
                    priority = priority,
                    highwayRank = highwayClassRank(highway),
                    distanceMeters = distMeters,
                    mph = mph,
                    roadName = roadName,
                    source = source
                )
            )
        }

        val best = candidates.minWithOrNull(
            compareBy<Candidate> { it.priority }
                .thenBy { it.highwayRank }
                .thenBy { it.distanceMeters }
        ) ?: return ResolvedRoadLimit(null)

        return ResolvedRoadLimit(
            limitMph = best.mph,
            roadName = best.roadName,
            source = best.source
        )
    }

    private fun highwayClassRank(highway: String): Int = when (highway) {
        "motorway" -> 0
        "trunk" -> 1
        "primary" -> 2
        "secondary" -> 3
        "tertiary" -> 4
        "motorway_link", "trunk_link", "primary_link" -> 5
        "unclassified" -> 6
        "residential", "secondary_link", "tertiary_link" -> 7
        else -> 8
    }

    private val IGNORED_HIGHWAYS = setOf(
        "footway", "cycleway", "path", "steps", "pedestrian", "track", "bridleway", "proposed", "construction"
    )
}
