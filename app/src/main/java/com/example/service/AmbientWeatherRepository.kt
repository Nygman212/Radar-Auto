package com.example.service

import android.util.Log
import com.example.state.AmbientWeatherSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight, zero-API-key Open-Meteo current weather fetcher for automating convertible roofs
 * in [com.example.state.ConvertibleRoofMode.AUTO_WEATHER].
 *
 * Throttles network requests to at most once every [REFRESH_INTERVAL_MS] (10 minutes) or
 * [REFRESH_DISTANCE_METERS] (5 km) of travel, and never blocks or logs errors loudly offline.
 */
class AmbientWeatherRepository {

    companion object {
        private const val TAG = "AmbientWeatherRepo"
        const val REFRESH_INTERVAL_MS: Long = 10 * 60 * 1000L
        const val REFRESH_DISTANCE_METERS: Double = 5_000.0
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 5_000

        /**
         * Returns true when WMO weather interpretation code indicates active drizzle, rain,
         * freezing rain, snow, sleet, showers, or thunderstorm precipitation.
         */
        fun isPrecipitatingWmoCode(code: Int): Boolean {
            return code in 51..67 || code in 71..77 || code in 80..86 || code in 95..99
        }

        fun shouldRefresh(
            lastSnapshot: AmbientWeatherSnapshot?,
            latitude: Double,
            longitude: Double,
            nowMs: Long
        ): Boolean {
            if (!latitude.isFinite() || !longitude.isFinite()) return false
            if (lastSnapshot == null) return true
            if (nowMs - lastSnapshot.updatedAtMs >= REFRESH_INTERVAL_MS) return true
            val movedMeters = haversineMeters(
                lastSnapshot.latitude,
                lastSnapshot.longitude,
                latitude,
                longitude
            )
            return movedMeters >= REFRESH_DISTANCE_METERS
        }

        fun parseOpenMeteoJson(
            rawJson: String,
            latitude: Double,
            longitude: Double,
            nowMs: Long
        ): AmbientWeatherSnapshot? {
            return runCatching {
                val root = JSONObject(rawJson)
                val current = root.optJSONObject("current") ?: return null
                if (!current.has("temperature_2m")) return null
                val tempF = current.optDouble("temperature_2m", Double.NaN)
                if (!tempF.isFinite()) return null
                val precip = current.optDouble("precipitation", 0.0).takeIf { it.isFinite() } ?: 0.0
                val rain = current.optDouble("rain", 0.0).takeIf { it.isFinite() } ?: 0.0
                val showers = current.optDouble("showers", 0.0).takeIf { it.isFinite() } ?: 0.0
                val snowfall = current.optDouble("snowfall", 0.0).takeIf { it.isFinite() } ?: 0.0
                val weatherCode = current.optInt("weather_code", 0)
                val isPrecipitating = precip > 0.0 ||
                    rain > 0.0 ||
                    showers > 0.0 ||
                    snowfall > 0.0 ||
                    isPrecipitatingWmoCode(weatherCode)
                AmbientWeatherSnapshot(
                    temperatureF = tempF,
                    isPrecipitating = isPrecipitating,
                    weatherCode = weatherCode,
                    updatedAtMs = nowMs,
                    latitude = latitude,
                    longitude = longitude
                )
            }.getOrNull()
        }

        private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2.0).pow(2.0) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2.0).pow(2.0)
            return 2.0 * r * asin(sqrt(a).coerceIn(0.0, 1.0))
        }
    }

    private val inFlight = AtomicBoolean(false)
    @Volatile
    private var lastAttemptAtMs: Long = 0L

    suspend fun fetchIfNeeded(
        currentSnapshot: AmbientWeatherSnapshot?,
        latitude: Double,
        longitude: Double,
        nowMs: Long = System.currentTimeMillis()
    ): AmbientWeatherSnapshot? {
        if (!shouldRefresh(currentSnapshot, latitude, longitude, nowMs)) return null
        // Back off 60s between failed attempts when offline
        if (nowMs - lastAttemptAtMs < 60_000L && currentSnapshot == null) return null
        if (!inFlight.compareAndSet(false, true)) return null
        lastAttemptAtMs = nowMs
        return try {
            withContext(Dispatchers.IO) {
                fetchCurrentWeather(latitude, longitude, nowMs)
            }
        } finally {
            inFlight.set(false)
        }
    }

    private fun fetchCurrentWeather(
        latitude: Double,
        longitude: Double,
        nowMs: Long
    ): AmbientWeatherSnapshot? {
        val urlString = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                "&current=temperature_2m,precipitation,rain,showers,snowfall,weather_code" +
                "&temperature_unit=fahrenheit",
            latitude,
            longitude
        )
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                parseOpenMeteoJson(body, latitude, longitude, nowMs)
            } else {
                null
            }
        } catch (err: Throwable) {
            Log.d(TAG, "Ambient weather fetch skipped: ${err.message}")
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
