package com.example.service

import android.location.Location
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.example.sabre.AheadFilter
import com.example.state.FavoriteDestination
import com.example.state.FavoriteEtaSummary
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Integrates TomTom Matrix Routing v2 (synchronous live traffic ETAs for Home, Work, and Favorites)
 * and TomTom Traffic Incident Details v5 (real-time crashes, road closures, roadworks, and jams
 * along the active corridor or ahead in Cruise Mode).
 */
object TomTomTrafficAndRoadRepository {

    private const val TAG = "TomTomTrafficRoadRepo"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private const val INCIDENT_FIELDS =
        "{incidents{type,geometry{type,coordinates},properties{id,iconCategory,magnitudeOfDelay,events{description},delay,roadNumbers}}}"

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 6L,
        readTimeoutSec = 9L
    )

    /**
     * Fetches live traffic travel times from [origin] to all [favorites] in a single synchronous
     * TomTom Matrix Routing v2 request.
     */
    fun fetchFavoriteEtas(
        origin: Location,
        favorites: List<FavoriteDestination>,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        apiKeyOverride: String? = null
    ): Map<String, FavoriteEtaSummary> = fetchFavoriteEtas(
        origin = LatLngPoint(origin.latitude, origin.longitude),
        favorites = favorites,
        avoidTolls = avoidTolls,
        avoidHighways = avoidHighways,
        apiKeyOverride = apiKeyOverride
    )

    fun fetchFavoriteEtas(
        origin: LatLngPoint,
        favorites: List<FavoriteDestination>,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        apiKeyOverride: String? = null
    ): Map<String, FavoriteEtaSummary> {
        if (favorites.isEmpty()) return emptyMap()
        val apiKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey())
        if (apiKey == null) {
            RadarAppState.recordTomTomApiResult(missingKey = true, endpoint = "Matrix")
            return emptyMap()
        }
        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown()) {
            return emptyMap()
        }
        val cappedFavs = favorites.take(10)
        val payload = buildMatrixRequestBody(
            origin = origin,
            favorites = cappedFavs,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways
        )
        val url = "${MapsConfig.TOMTOM_MATRIX_ROUTING_URL}?key=$apiKey"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val startMs = SystemClock.elapsedRealtime()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                if (!resp.isSuccessful) {
                    if (apiKeyOverride == null && (resp.code == 401 || resp.code == 403)) {
                        MapsConfig.recordUnauthorizedResponse()
                    }
                    RadarAppState.recordTomTomApiResult(
                        httpCode = resp.code,
                        latencyMs = elapsedMs,
                        endpoint = "Matrix"
                    )
                    Log.w(TAG, "TomTom Matrix v2 HTTP ${resp.code}")
                    return emptyMap()
                }
                RadarAppState.recordTomTomApiResult(
                    httpCode = resp.code,
                    latencyMs = elapsedMs,
                    endpoint = "Matrix"
                )
                parseMatrixRoutingResponse(resp.body?.string().orEmpty(), cappedFavs)
            }
        }.onFailure {
            RadarAppState.recordTomTomApiResult(
                latencyMs = SystemClock.elapsedRealtime() - startMs,
                networkError = true,
                endpoint = "Matrix"
            )
            Log.w(TAG, "TomTom Matrix v2 request failed")
        }.getOrDefault(emptyMap())
    }

    internal fun buildMatrixRequestBody(
        origin: LatLngPoint,
        favorites: List<FavoriteDestination>,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false
    ): String {
        val originsArr = JSONArray().apply {
            put(
                JSONObject().put(
                    "point",
                    JSONObject().put("latitude", origin.lat).put("longitude", origin.lng)
                )
            )
        }
        val destinationsArr = JSONArray()
        favorites.forEach { fav ->
            destinationsArr.put(
                JSONObject().put(
                    "point",
                    JSONObject()
                        .put("latitude", fav.destination.lat)
                        .put("longitude", fav.destination.lng)
                )
            )
        }
        val options = JSONObject()
            .put("departAt", "now")
            .put("traffic", "live")
            .put("routeType", "fastest")
            .put("travelMode", "car")

        if (avoidTolls || avoidHighways) {
            val avoidArr = JSONArray()
            if (avoidTolls) avoidArr.put("tollRoads")
            if (avoidHighways) avoidArr.put("motorways")
            options.put("avoid", avoidArr)
        }

        return JSONObject()
            .put("origins", originsArr)
            .put("destinations", destinationsArr)
            .put("options", options)
            .toString()
    }

    internal fun parseMatrixRoutingResponse(
        rawJson: String,
        favorites: List<FavoriteDestination>,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, FavoriteEtaSummary> {
        if (rawJson.isBlank() || favorites.isEmpty()) return emptyMap()
        return runCatching {
            val root = JSONObject(rawJson)
            val data = root.optJSONArray("data") ?: return emptyMap()
            val out = LinkedHashMap<String, FavoriteEtaSummary>()
            for (i in 0 until data.length()) {
                val cell = data.optJSONObject(i) ?: continue
                val destIdx = cell.optInt("destinationIndex", -1)
                if (destIdx !in favorites.indices) continue
                val summary = cell.optJSONObject("routeSummary") ?: continue
                val travelSec = summary.optInt("travelTimeInSeconds", 0)
                if (travelSec <= 0) continue
                val delaySec = summary.optInt("trafficDelayInSeconds", 0).coerceAtLeast(0)
                val distMeters = summary.optInt("lengthInMeters", 0).coerceAtLeast(0)
                val fav = favorites[destIdx]
                out[fav.id] = FavoriteEtaSummary(
                    favoriteId = fav.id,
                    travelTimeSeconds = travelSec,
                    trafficDelaySeconds = delaySec,
                    distanceMeters = distMeters,
                    updatedAtMs = nowMs
                )
            }
            out
        }.getOrDefault(emptyMap())
    }

    /**
     * Queries TomTom Traffic Incident Details v5 along the active route bounding box (or a 6 km
     * radius around [location] in Cruise Mode) and filters to relevant upcoming road incidents.
     */
    fun fetchTrafficIncidents(
        location: Location,
        routePoints: List<LatLngPoint>,
        apiKeyOverride: String? = null
    ): List<TrafficIncident> {
        val apiKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey())
        if (apiKey == null) {
            RadarAppState.recordTomTomApiResult(missingKey = true, endpoint = "Traffic")
            return emptyList()
        }
        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown()) {
            return emptyList()
        }
        val origin = LatLngPoint(location.latitude, location.longitude)
        val bbox = computeQueryBbox(origin, routePoints)
        val url = Uri.parse(MapsConfig.TOMTOM_TRAFFIC_INCIDENTS_V5_URL).buildUpon()
            .appendQueryParameter("key", apiKey)
            .appendQueryParameter("bbox", bbox)
            .appendQueryParameter("fields", INCIDENT_FIELDS)
            .appendQueryParameter("language", "en-US")
            .appendQueryParameter("timeValidityFilter", "present")
            .build()
            .toString()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val startMs = SystemClock.elapsedRealtime()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                if (!resp.isSuccessful) {
                    if (apiKeyOverride == null && (resp.code == 401 || resp.code == 403)) {
                        MapsConfig.recordUnauthorizedResponse()
                    }
                    RadarAppState.recordTomTomApiResult(
                        httpCode = resp.code,
                        latencyMs = elapsedMs,
                        endpoint = "Traffic"
                    )
                    Log.w(TAG, "TomTom Traffic Incidents v5 HTTP ${resp.code}")
                    return emptyList()
                }
                RadarAppState.recordTomTomApiResult(
                    httpCode = resp.code,
                    latencyMs = elapsedMs,
                    endpoint = "Traffic"
                )
                parseTrafficIncidentsJson(
                    rawJson = resp.body?.string().orEmpty(),
                    origin = origin,
                    routePoints = routePoints
                )
            }
        }.onFailure {
            RadarAppState.recordTomTomApiResult(
                latencyMs = SystemClock.elapsedRealtime() - startMs,
                networkError = true,
                endpoint = "Traffic"
            )
            Log.w(TAG, "TomTom Traffic Incidents v5 failed")
        }.getOrDefault(emptyList())
    }

    internal fun computeQueryBbox(
        origin: LatLngPoint,
        routePoints: List<LatLngPoint>
    ): String {
        var minLat = origin.lat
        var maxLat = origin.lat
        var minLng = origin.lng
        var maxLng = origin.lng

        if (routePoints.size >= 2) {
            // Focus on the next ~15 miles of the route so bbox stays tight and fast
            var accumMeters = 0.0
            var prev = routePoints.first()
            for (pt in routePoints) {
                accumMeters += AheadFilter.haversineMeters(prev, pt)
                prev = pt
                minLat = min(minLat, pt.lat)
                maxLat = max(maxLat, pt.lat)
                minLng = min(minLng, pt.lng)
                maxLng = max(maxLng, pt.lng)
                if (accumMeters > 24_000.0) break
            }
        }

        val padLat = 0.045 // ~5 km margin
        val padLng = (0.045 / cos(Math.toRadians(origin.lat)).coerceAtLeast(0.2))
        val loMin = (minLng - padLng).coerceIn(-179.9, 179.9)
        val laMin = (minLat - padLat).coerceIn(-85.0, 85.0)
        val loMax = (maxLng + padLng).coerceIn(-179.9, 179.9)
        val laMax = (maxLat + padLat).coerceIn(-85.0, 85.0)
        return String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", loMin, laMin, loMax, laMax)
    }

    internal fun parseTrafficIncidentsJson(
        rawJson: String,
        origin: LatLngPoint,
        routePoints: List<LatLngPoint> = emptyList()
    ): List<TrafficIncident> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val incidents = root.optJSONArray("incidents") ?: return emptyList()
            val seen = HashSet<String>()
            val parsed = buildList {
                for (i in 0 until incidents.length()) {
                    val feat = incidents.optJSONObject(i) ?: continue
                    val props = feat.optJSONObject("properties") ?: continue
                    val geom = feat.optJSONObject("geometry") ?: continue
                    val coord = extractFirstCoordinate(geom) ?: continue
                    val id = props.optString("id", "").ifBlank { "tt_inc_$i" }
                    if (!seen.add(id)) continue

                    val iconCat = props.optInt("iconCategory", 0)
                    val category = mapIconCategory(iconCat)
                    val magnitude = props.optInt("magnitudeOfDelay", 0).coerceAtLeast(0)
                    val delaySec = props.optInt("delay", 0).coerceAtLeast(0)

                    val roadNumbers = props.optJSONArray("roadNumbers")
                    val roadNumber = if (roadNumbers != null && roadNumbers.length() > 0) {
                        roadNumbers.optString(0, "").trim()
                    } else {
                        ""
                    }

                    val eventsArr = props.optJSONArray("events")
                    val description = if (eventsArr != null && eventsArr.length() > 0) {
                        eventsArr.optJSONObject(0)?.optString("description", "")?.trim().orEmpty()
                    } else {
                        ""
                    }.ifBlank { category.label }

                    val distFromCar = AheadFilter.haversineMeters(origin, coord).roundToInt().coerceAtLeast(0)

                    // When actively navigating, prioritize incidents within 350 m of the route corridor
                    if (routePoints.size >= 2) {
                        val distToRoute = NavigatorHolder.computeDistanceToPolylineMeters(coord, routePoints)
                        if (distToRoute > 350.0) continue
                    } else if (distFromCar > 9_000) {
                        continue
                    }

                    add(
                        TrafficIncident(
                            id = id,
                            category = category,
                            description = description,
                            roadNumber = roadNumber,
                            delaySeconds = delaySec,
                            magnitude = magnitude,
                            lat = coord.lat,
                            lng = coord.lng,
                            distanceAheadMeters = distFromCar
                        )
                    )
                }
            }
            parsed.sortedWith(
                compareByDescending<TrafficIncident> {
                    it.category == TrafficIncidentCategory.ACCIDENT ||
                        it.category == TrafficIncidentCategory.ROAD_CLOSED
                }.thenBy { it.distanceAheadMeters }
            ).take(12)
        }.getOrDefault(emptyList())
    }

    private fun extractFirstCoordinate(geom: JSONObject): LatLngPoint? {
        val type = geom.optString("type", "")
        val coords = geom.optJSONArray("coordinates") ?: return null
        return when (type) {
            "Point" -> {
                val lng = coords.optDouble(0, Double.NaN)
                val lat = coords.optDouble(1, Double.NaN)
                if (lat.isFinite() && lng.isFinite()) LatLngPoint(lat, lng) else null
            }
            "LineString" -> {
                val first = coords.optJSONArray(0) ?: return null
                val lng = first.optDouble(0, Double.NaN)
                val lat = first.optDouble(1, Double.NaN)
                if (lat.isFinite() && lng.isFinite()) LatLngPoint(lat, lng) else null
            }
            else -> null
        }
    }

    internal fun mapIconCategory(code: Int): TrafficIncidentCategory = when (code) {
        1 -> TrafficIncidentCategory.ACCIDENT
        8 -> TrafficIncidentCategory.ROAD_CLOSED
        7, 9 -> TrafficIncidentCategory.ROADWORKS
        6 -> TrafficIncidentCategory.JAM
        2, 4, 5, 10, 11 -> TrafficIncidentCategory.WEATHER
        3, 14 -> TrafficIncidentCategory.HAZARD
        else -> TrafficIncidentCategory.OTHER
    }
}
