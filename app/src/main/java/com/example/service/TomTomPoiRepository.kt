package com.example.service

import android.location.Location
import android.net.Uri
import android.util.Log
import com.example.sabre.AheadFilter
import com.example.state.EvChargingAvailability
import com.example.state.LatLngPoint
import com.example.state.PoiCategory
import com.example.state.RoutePoi
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Fetches Points of Interest (EV Chargers, Gas Stations, Restaurants, Banks/ATMs, Coffee,
 * Rest Areas/Parking) along the active route via TomTom Search API v2 `searchAlongRoute`
 * or nearby in Cruise Mode via `nearbySearch`, and enriches EV Charging stations with live
 * plug availability via TomTom EV Charging Stations Availability API (cached for 3 minutes).
 */
object TomTomPoiRepository {

    private const val TAG = "TomTomPoiRepository"
    private const val MAX_DETOUR_SECONDS = 300
    private const val DEFAULT_NEARBY_RADIUS_METERS = 8_000
    private const val MAX_RESULTS = 18
    private const val MAX_ROUTE_SAMPLES = 24
    private const val EV_AVAILABILITY_TTL_MS = 180_000L // Matches TomTom's ~3-minute refresh cadence
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private data class CachedAvailability(
        val availability: EvChargingAvailability,
        val fetchedAtMs: Long
    )

    private val evAvailabilityCache = ConcurrentHashMap<String, CachedAvailability>()

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 6L,
        readTimeoutSec = 9L
    )

    fun fetchPoisAlongRoute(
        routePoints: List<LatLngPoint>,
        currentLocation: Location?,
        categories: Set<PoiCategory>,
        apiKeyOverride: String? = null
    ): List<RoutePoi> {
        if (categories.isEmpty()) return emptyList()
        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.POI)) return emptyList()
        val apiKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey()) ?: return emptyList()
        val origin = currentLocation?.let { LatLngPoint(it.latitude, it.longitude) } ?: routePoints.firstOrNull()
        val sampled = subsampleUpcomingRoute(routePoints, origin, maxSamples = MAX_ROUTE_SAMPLES)
        if (sampled.size < 2) {
            return if (currentLocation != null) {
                fetchNearbyPois(currentLocation, categories, apiKeyOverride)
            } else {
                emptyList()
            }
        }

        val categorySet = categories.joinToString(",") { it.tomTomCategorySet }
        val url = "${MapsConfig.TOMTOM_SEARCH_BASE_URL}/searchAlongRoute/poi.json" +
            "?key=$apiKey" +
            "&maxDetourTime=$MAX_DETOUR_SECONDS" +
            "&limit=$MAX_RESULTS" +
            "&categorySet=$categorySet"

        val bodyJson = buildAlongRouteRequestBody(sampled)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (apiKeyOverride == null && (resp.code == 401 || resp.code == 403)) {
                        MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.POI)
                    }
                    Log.w(TAG, "TomTom searchAlongRoute HTTP ${resp.code}")
                    return emptyList()
                }
                val parsed = parseTomTomPoiSearchJson(resp.body?.string().orEmpty(), origin, categories)
                enrichTopEvChargers(parsed, apiKeyOverride)
            }
        }.onFailure {
            Log.w(TAG, "TomTom searchAlongRoute failed")
        }.getOrDefault(emptyList())
    }

    fun fetchNearbyPois(
        location: Location,
        categories: Set<PoiCategory>,
        apiKeyOverride: String? = null
    ): List<RoutePoi> {
        if (categories.isEmpty()) return emptyList()
        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.POI)) return emptyList()
        val apiKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey()) ?: return emptyList()
        val categorySet = categories.joinToString(",") { it.tomTomCategorySet }
        val url = String.format(
            Locale.US,
            "%s/nearbySearch/.json?key=%s&lat=%.6f&lon=%.6f&radius=%d&limit=%d&categorySet=%s",
            MapsConfig.TOMTOM_SEARCH_BASE_URL,
            apiKey,
            location.latitude,
            location.longitude,
            DEFAULT_NEARBY_RADIUS_METERS,
            MAX_RESULTS,
            categorySet
        )

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val origin = LatLngPoint(location.latitude, location.longitude)
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (apiKeyOverride == null && (resp.code == 401 || resp.code == 403)) {
                        MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.POI)
                    }
                    Log.w(TAG, "TomTom nearbySearch HTTP ${resp.code}")
                    return emptyList()
                }
                val parsed = parseTomTomPoiSearchJson(resp.body?.string().orEmpty(), origin, categories)
                enrichTopEvChargers(parsed, apiKeyOverride)
            }
        }.onFailure {
            Log.w(TAG, "TomTom nearbySearch failed")
        }.getOrDefault(emptyList())
    }

    /**
     * Queries TomTom EV Charging Stations Availability API for live open/occupied stall counts
     * and maximum kW power rating (with 3-minute TTL cache).
     */
    fun fetchEvChargingAvailability(
        chargingAvailabilityId: String,
        apiKeyOverride: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): EvChargingAvailability? {
        val cleanId = chargingAvailabilityId.trim()
        if (cleanId.isBlank()) return null

        evAvailabilityCache[cleanId]?.let { cached ->
            if ((nowMs - cached.fetchedAtMs) < EV_AVAILABILITY_TTL_MS) {
                return cached.availability
            }
        }

        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.EV_AVAILABILITY, nowMs)) return null
        val apiKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey()) ?: return null
        val url = "${MapsConfig.TOMTOM_SEARCH_BASE_URL}/chargingAvailability.json" +
            "?chargingAvailability=${Uri.encode(cleanId)}&key=$apiKey"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (apiKeyOverride == null && (resp.code == 401 || resp.code == 403)) {
                        MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.EV_AVAILABILITY)
                    }
                    Log.w(TAG, "TomTom chargingAvailability HTTP ${resp.code}")
                    return null
                }
                val parsed = parseEvChargingAvailabilityJson(resp.body?.string().orEmpty())
                if (parsed != null) {
                    evAvailabilityCache[cleanId] = CachedAvailability(parsed, nowMs)
                }
                parsed
            }
        }.onFailure {
            Log.w(TAG, "TomTom chargingAvailability failed")
        }.getOrNull()
    }

    private fun enrichTopEvChargers(pois: List<RoutePoi>, apiKeyOverride: String?): List<RoutePoi> {
        var enrichedCount = 0
        return pois.map { poi ->
            val availId = poi.chargingAvailabilityId
            if (poi.category == PoiCategory.EV_CHARGING && !availId.isNullOrBlank() && enrichedCount < 4) {
                enrichedCount++
                val avail = fetchEvChargingAvailability(availId, apiKeyOverride = apiKeyOverride)
                if (avail != null) poi.copy(evAvailability = avail) else poi
            } else {
                poi
            }
        }
    }

    internal fun parseEvChargingAvailabilityJson(rawJson: String): EvChargingAvailability? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawJson)
            val connectors = root.optJSONArray("connectors") ?: return null
            var totalPlugs = 0
            var availablePlugs = 0
            var maxKw = 0.0
            val connectorTypes = mutableListOf<String>()

            for (i in 0 until connectors.length()) {
                val conn = connectors.optJSONObject(i) ?: continue
                val typeRaw = conn.optString("type", "").trim()
                if (typeRaw.isNotBlank()) {
                    connectorTypes.add(formatConnectorLabel(typeRaw))
                }
                val total = conn.optInt("total", 0).coerceAtLeast(0)
                totalPlugs += total

                val availObj = conn.optJSONObject("availability")
                val currentObj = availObj?.optJSONObject("current") ?: availObj
                availablePlugs += currentObj?.optInt("available", 0)?.coerceAtLeast(0) ?: 0

                val perPower = availObj?.optJSONArray("perPowerLevel")
                if (perPower != null) {
                    for (p in 0 until perPower.length()) {
                        val tier = perPower.optJSONObject(p) ?: continue
                        val kw = tier.optDouble("powerKW", 0.0)
                        if (kw.isFinite() && kw > maxKw) maxKw = kw
                    }
                }
            }
            if (totalPlugs <= 0) return null
            EvChargingAvailability(
                availableConnectors = availablePlugs.coerceAtMost(totalPlugs),
                totalConnectors = totalPlugs,
                maxPowerKw = maxKw.takeIf { it > 0.0 },
                connectorSummary = connectorTypes.distinct().take(2).joinToString(" / ")
            )
        }.getOrNull()
    }

    private fun formatConnectorLabel(raw: String): String {
        val lower = raw.lowercase(Locale.US)
        return when {
            lower.contains("nacs") || lower.contains("tesla") -> "NACS/Tesla"
            lower.contains("combo") || lower.contains("ccs") -> "CCS"
            lower.contains("chademo") -> "CHAdeMO"
            lower.contains("type2") -> "Type 2"
            lower.contains("type1") || lower.contains("j1772") -> "J1772"
            else -> raw.take(12)
        }
    }

    internal fun subsampleUpcomingRoute(
        routePoints: List<LatLngPoint>,
        origin: LatLngPoint?,
        maxSamples: Int = MAX_ROUTE_SAMPLES
    ): List<LatLngPoint> {
        if (routePoints.size < 2) return routePoints
        val startIdx = if (origin != null) {
            var bestIdx = 0
            var bestDist = Double.MAX_VALUE
            for (i in routePoints.indices) {
                val d = AheadFilter.haversineMeters(origin, routePoints[i])
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = i
                }
            }
            bestIdx.coerceAtMost(routePoints.lastIndex - 1)
        } else {
            0
        }
        val upcoming = routePoints.subList(startIdx, routePoints.size)
        if (upcoming.size <= maxSamples) return upcoming

        val step = (upcoming.size - 1).toDouble() / (maxSamples - 1).coerceAtLeast(1)
        return buildList(maxSamples) {
            for (i in 0 until maxSamples) {
                val idx = (i * step).roundToInt().coerceIn(0, upcoming.lastIndex)
                add(upcoming[idx])
            }
        }.distinct()
    }

    internal fun buildAlongRouteRequestBody(points: List<LatLngPoint>): String {
        val arr = JSONArray()
        points.forEach { pt ->
            arr.put(
                JSONObject().apply {
                    put("lat", pt.lat)
                    put("lon", pt.lng)
                }
            )
        }
        return JSONObject().apply {
            put("route", JSONObject().apply { put("points", arr) })
        }.toString()
    }

    internal fun parseTomTomPoiSearchJson(
        rawJson: String,
        origin: LatLngPoint?,
        requestedCategories: Set<PoiCategory>
    ): List<RoutePoi> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val results = root.optJSONArray("results") ?: return emptyList()
            val seenIds = HashSet<String>()
            val parsed = buildList {
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i) ?: continue
                    val id = item.optString("id").ifBlank { "poi_$i" }
                    if (!seenIds.add(id)) continue

                    val pos = item.optJSONObject("position") ?: continue
                    val lat = pos.optDouble("lat", Double.NaN)
                    val lon = pos.optDouble("lon", Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) continue

                    val poiObj = item.optJSONObject("poi")
                    val addrObj = item.optJSONObject("address")
                    val address = AddressDisplayFormatter.formatFreeformAddressHouseNumberFirst(addrObj)
                    val name = poiObj?.optString("name")?.trim().orEmpty()
                        .ifBlank { address }
                    if (name.isBlank()) continue
                    val matchedCategory = resolveCategory(poiObj, requestedCategories)
                    val distanceMeters = if (item.has("dist") && !item.isNull("dist")) {
                        item.optDouble("dist", 0.0).roundToInt().coerceAtLeast(0)
                    } else if (origin != null) {
                        AheadFilter.haversineMeters(origin, LatLngPoint(lat, lon)).roundToInt().coerceAtLeast(0)
                    } else {
                        0
                    }
                    val detourSec = if (item.has("detourTime") && !item.isNull("detourTime")) {
                        item.optInt("detourTime", -1).takeIf { it >= 0 }
                    } else {
                        null
                    }
                    val chargingAvailId = item.optJSONObject("dataSources")
                        ?.optJSONObject("chargingAvailability")
                        ?.optString("id", "")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }

                    add(
                        RoutePoi(
                            id = id,
                            name = name,
                            category = matchedCategory,
                            address = address,
                            lat = lat,
                            lng = lon,
                            distanceFromCarMeters = distanceMeters,
                            detourSeconds = detourSec,
                            chargingAvailabilityId = chargingAvailId
                        )
                    )
                }
            }
            parsed.sortedWith(
                compareBy<RoutePoi> { it.distanceFromCarMeters }
                    .thenBy { it.detourSeconds ?: Int.MAX_VALUE }
            )
        }.getOrDefault(emptyList())
    }

    private fun resolveCategory(
        poiObj: JSONObject?,
        requestedCategories: Set<PoiCategory>
    ): PoiCategory {
        val catSetArr = poiObj?.optJSONArray("categorySet")
        if (catSetArr != null) {
            for (i in 0 until catSetArr.length()) {
                val id = catSetArr.optJSONObject(i)?.optInt("id", -1) ?: -1
                if (id > 0) {
                    val exactRequested = requestedCategories.firstOrNull { it.matchesTomTomCategoryId(id) }
                    if (exactRequested != null) return exactRequested
                    val anyMatch = PoiCategory.entries.firstOrNull { it.matchesTomTomCategoryId(id) }
                    if (anyMatch != null) return anyMatch
                }
            }
        }
        val categoriesArr = poiObj?.optJSONArray("categories")
        val text = buildString {
            if (categoriesArr != null) {
                for (i in 0 until categoriesArr.length()) {
                    append(categoriesArr.optString(i, "")).append(' ')
                }
            }
        }.lowercase()
        return when {
            text.contains("electric") || text.contains("charging") -> PoiCategory.EV_CHARGING
            text.contains("petrol") || text.contains("gas") || text.contains("fuel") -> PoiCategory.GAS_STATION
            text.contains("bank") || text.contains("atm") || text.contains("cash") -> PoiCategory.BANK
            text.contains("coffee") || text.contains("cafe") -> PoiCategory.COFFEE
            text.contains("parking") || text.contains("rest area") -> PoiCategory.REST_PARKING
            text.contains("restaurant") || text.contains("food") -> PoiCategory.RESTAURANT
            else -> requestedCategories.firstOrNull() ?: PoiCategory.RESTAURANT
        }
    }
}
