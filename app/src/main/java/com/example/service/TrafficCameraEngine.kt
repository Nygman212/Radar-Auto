package com.example.service

import android.content.Context
import android.location.Location
import android.util.Log
import com.example.db.RadarAlertDatabase
import com.example.db.TrafficCameraDao
import com.example.db.TrafficCameraEntity
import com.example.sabre.AheadFilter
import com.example.state.ActiveCameraAlert
import com.example.state.LatLngPoint
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Queries real speed & red-light enforcement camera nodes from the public OpenStreetMap Overpass API
 * (`highway=speed_camera`, `enforcement=speed|maxspeed|traffic_signals|red_light`) around the
 * vehicle's region, throttled cleanly by distance and TTL and cached locally in Room.
 */
object OverpassCameraClient {
    private const val TAG = "OverpassCameraClient"
    private const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"
    private const val KPH_TO_MPH = 0.62137119

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 8L,
        readTimeoutSec = 14L
    )

    fun buildOverpassQuery(lat: Double, lng: Double, radiusKm: Double = 15.0): String {
        val latDelta = radiusKm / 111.132
        val lngDelta = radiusKm / (111.412 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        val south = lat - latDelta
        val west = lng - lngDelta
        val north = lat + latDelta
        val east = lng + lngDelta
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", south, west, north, east)
        return "[out:json][timeout:12];(" +
            "node[\"highway\"=\"speed_camera\"]($bbox);" +
            "node[\"enforcement\"~\"speed|maxspeed|traffic_signals|red_light\"]($bbox);" +
            ");out body;"
    }

    suspend fun fetchNearbyCameras(
        lat: Double,
        lng: Double,
        radiusKm: Double = 15.0
    ): Result<List<TrafficCamera>> = withContext(Dispatchers.IO) {
        runCatching {
            val query = buildOverpassQuery(lat, lng, radiusKm)
            val encoded = URLEncoder.encode(query, "UTF-8")
            val request = Request.Builder()
                .url("$OVERPASS_URL?data=$encoded")
                .header("User-Agent", MapsConfig.USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Overpass camera HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                parseOverpassJson(body)
            }
        }.onFailure { err ->
            Log.w(TAG, "Overpass camera refresh skipped: ${err.localizedMessage}")
        }
    }

    internal fun parseOverpassJson(
        rawJson: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera> {
        if (rawJson.isBlank()) return emptyList()
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val elements = root.optJSONArray("elements") ?: return emptyList()
        return buildList {
            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val idNum = el.optLong("id", 0L)
                val lat = el.optDouble("lat", Double.NaN)
                val lng = el.optDouble("lon", Double.NaN)
                if (idNum == 0L || !lat.isFinite() || !lng.isFinite()) continue
                val tags = el.optJSONObject("tags")
                val enforcement = tags?.optString("enforcement", "")?.lowercase(Locale.US).orEmpty()
                val highway = tags?.optString("highway", "")?.lowercase(Locale.US).orEmpty()
                val desc = tags?.optString("description", "")?.lowercase(Locale.US).orEmpty()
                val isRedLight = enforcement.contains("red_light") ||
                    enforcement.contains("traffic_signals") ||
                    desc.contains("red light") ||
                    desc.contains("red-light")
                val isSpeed = highway == "speed_camera" ||
                    enforcement.contains("speed") ||
                    enforcement.contains("maxspeed")
                val type = when {
                    isRedLight && isSpeed -> TrafficCameraType.COMBINED
                    isRedLight -> TrafficCameraType.RED_LIGHT_CAMERA
                    else -> TrafficCameraType.SPEED_CAMERA
                }
                val speedLimitMph = parseMaxSpeedMph(tags?.optString("maxspeed", ""))
                val bearing = parseDirectionDegrees(tags?.optString("direction", ""))
                val roadName = tags?.optString("name", "").orEmpty()
                    .ifBlank { tags?.optString("ref", "").orEmpty() }
                    .ifBlank { tags?.optString("addr:street", "").orEmpty() }
                add(
                    TrafficCamera(
                        id = "osm_$idNum",
                        type = type,
                        lat = lat,
                        lng = lng,
                        bearingDeg = bearing,
                        speedLimitMph = speedLimitMph,
                        roadName = roadName,
                        source = "OSM",
                        updatedAtMs = nowMs
                    )
                )
            }
        }
    }

    internal fun parseMaxSpeedMph(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().uppercase(Locale.US)
        val num = Regex("""(\d+)""").find(cleaned)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        val mph = if (cleaned.contains("MPH")) num.roundToInt() else (num * KPH_TO_MPH).roundToInt()
        return mph.takeIf { it in 10..95 }
    }

    internal fun parseDirectionDegrees(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().uppercase(Locale.US)
        cleaned.toDoubleOrNull()?.let { deg ->
            if (deg in 0.0..360.0) return deg % 360.0
        }
        return when (cleaned) {
            "N", "NORTH" -> 0.0
            "NE", "NORTHEAST" -> 45.0
            "E", "EAST" -> 90.0
            "SE", "SOUTHEAST" -> 135.0
            "S", "SOUTH" -> 180.0
            "SW", "SOUTHWEST" -> 225.0
            "W", "WEST" -> 270.0
            "NW", "NORTHWEST" -> 315.0
            else -> null
        }
    }
}

/**
 * Local Room-backed camera repository merging live OpenStreetMap Overpass camera nodes with
 * SABRE/Waze crowdsourced traffic camera alerts.
 */
class TrafficCameraRepository(
    private val dao: TrafficCameraDao
) {
    constructor(context: Context) : this(RadarAlertDatabase.getInstance(context).trafficCameraDao())

    companion object {
        private const val REFRESH_DISTANCE_METERS = 5_000f
        private const val REFRESH_TTL_MS = 30L * 60L * 1_000L
        private const val CACHE_MAX_AGE_MS = 30L * 24L * 60L * 60L * 1_000L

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
    }

    private var lastOsmQueryLoc: Location? = null
    private var lastOsmQueryAtMs: Long = 0L

    suspend fun loadCachedCameras(): List<TrafficCamera> = withContext(Dispatchers.IO) {
        dao.getAllCameras().map { it.toModel() }
    }

    suspend fun ingestSabreAlerts(
        alerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera> = withContext(Dispatchers.IO) {
        val cameras = alerts.mapNotNull { classifySabreCamera(it, nowMs) }
        if (cameras.isNotEmpty()) {
            dao.upsertCameras(cameras.map { TrafficCameraEntity.fromModel(it) })
        }
        dao.getAllCameras().map { it.toModel() }
    }

    suspend fun maybeRefreshOsmCameras(
        location: Location,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrafficCamera>? = withContext(Dispatchers.IO) {
        val prev = lastOsmQueryLoc
        val movedEnough = prev == null || prev.distanceTo(location) >= REFRESH_DISTANCE_METERS
        val ttlExpired = (nowMs - lastOsmQueryAtMs) >= REFRESH_TTL_MS
        if (!movedEnough && !ttlExpired) return@withContext null

        lastOsmQueryLoc = Location(location)
        lastOsmQueryAtMs = nowMs

        val fetched = OverpassCameraClient.fetchNearbyCameras(location.latitude, location.longitude)
            .getOrNull()
        if (!fetched.isNullOrEmpty()) {
            dao.upsertCameras(fetched.map { TrafficCameraEntity.fromModel(it) })
            dao.pruneOlderThan(nowMs - CACHE_MAX_AGE_MS)
        }
        dao.getAllCameras().map { it.toModel() }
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

    fun isCameraTypeEnabled(type: TrafficCameraType, settings: RadarHudSettings): Boolean = when (type) {
        TrafficCameraType.SPEED_CAMERA -> settings.speedCameraAlertsEnabled
        TrafficCameraType.RED_LIGHT_CAMERA -> settings.redLightCameraAlertsEnabled
        TrafficCameraType.COMBINED -> settings.speedCameraAlertsEnabled || settings.redLightCameraAlertsEnabled
    }

    fun findNearestAheadCamera(
        location: Location,
        cameras: List<TrafficCamera>,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): ActiveCameraAlert? {
        if (cameras.isEmpty()) return null
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val hasHeading = location.hasBearing() && (!location.hasSpeed() || location.speed >= 1.5f)
        val carHeading = location.bearing.toDouble()

        var best: ActiveCameraAlert? = null
        for (cam in cameras) {
            if (!isCameraTypeEnabled(cam.type, settings)) continue
            val camPt = LatLngPoint(cam.lat, cam.lng)
            val dist = AheadFilter.haversineMeters(carPt, camPt)
            if (dist > ALERT_LOOKAHEAD_METERS || dist < 12.0) continue

            if (hasHeading) {
                val bearingToCam = AheadFilter.bearingDegrees(carPt, camPt)
                val angleDiff = angularDifferenceDeg(carHeading, bearingToCam)
                if (angleDiff > ALERT_CONE_HALF_ANGLE_DEG) continue

                val camDir = cam.bearingDeg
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

    private fun angularDifferenceDeg(a: Double, b: Double): Double {
        val diff = abs((a - b + 540.0) % 360.0 - 180.0)
        return diff.coerceIn(0.0, 180.0)
    }
}
