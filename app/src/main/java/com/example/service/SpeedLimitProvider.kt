package com.example.service

import android.location.Location
import com.example.state.SpeedLimitEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Queries real road posted speed limits (OSM Overpass `maxspeed` tag) around the driver's
 * current GPS coordinates. Throttled by movement distance and elapsed time to stay polite
 * and battery-friendly, returning null cleanly when offline or unmapped (never simulated data).
 */
class SpeedLimitProvider(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"
        private const val MIN_DISTANCE_METERS = 200f
        private const val MIN_REFRESH_INTERVAL_MS = 18_000L
        private const val FAILURE_COOLDOWN_MS = 45_000L
    }

    private var lastQueryLocation: Location? = null
    private var lastQueryTimeMs: Long = 0L
    private var lastFailureTimeMs: Long = 0L
    private var lastResolvedLimitMph: Int? = null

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
    ): Result<Int?> = withContext(Dispatchers.IO) {
        if (!shouldQuery(location, nowMs)) {
            return@withContext Result.success(lastResolvedLimitMph)
        }
        lastQueryLocation = Location(location)
        lastQueryTimeMs = nowMs

        val query = String.format(
            Locale.US,
            "[out:json][timeout:5];way(around:35,%.6f,%.6f)[\"highway\"][\"maxspeed\"];out tags 4;",
            location.latitude,
            location.longitude
        )

        return@withContext runCatching {
            val request = Request.Builder()
                .url(OVERPASS_URL)
                .header("User-Agent", "RadarHUD-Android/1.0")
                .post("data=$query".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("Overpass HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val parsed = parseOverpassMaxspeedResponse(body)
                lastResolvedLimitMph = parsed
                lastFailureTimeMs = 0L
                parsed
            }
        }.onFailure {
            lastFailureTimeMs = System.currentTimeMillis()
        }
    }

    internal fun parseOverpassMaxspeedResponse(jsonBody: String): Int? {
        if (jsonBody.isBlank()) return null
        val root = JSONObject(jsonBody)
        val elements = root.optJSONArray("elements") ?: return null
        for (i in 0 until elements.length()) {
            val tags = elements.optJSONObject(i)?.optJSONObject("tags") ?: continue
            val candidate = tags.optString("maxspeed").takeIf { it.isNotBlank() }
                ?: tags.optString("maxspeed:forward").takeIf { it.isNotBlank() }
            val mph = SpeedLimitEvaluator.parseOsmMaxspeedToMph(candidate)
            if (mph != null) {
                return mph
            }
        }
        return null
    }
}
