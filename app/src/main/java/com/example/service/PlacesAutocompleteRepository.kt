package com.example.service

import android.content.Context
import android.location.Location
import android.net.Uri
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.PoiCategory
import com.example.state.RouteDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

data class DestinationSuggestion(
    val placeId: String,
    val primaryText: String,
    val secondaryText: String,
    val distanceMeters: Int? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    val isEvChargingStation: Boolean = false
) {
    fun formattedDistanceMiles(): String? {
        val meters = distanceMeters ?: return null
        if (meters < 0) return null
        val miles = meters / 1609.344
        return if (miles < 10.0) {
            String.format(Locale.US, "%.1f mi", miles)
        } else {
            String.format(Locale.US, "%d mi", roundToIntSafe(miles))
        }
    }

    fun formattedSecondaryLine(): String {
        val dist = formattedDistanceMiles()
        return when {
            dist != null && secondaryText.isNotBlank() -> "$dist • $secondaryText"
            dist != null -> dist
            else -> secondaryText
        }
    }

    private fun roundToIntSafe(value: Double): Int =
        if (value.isFinite()) kotlin.math.round(value).toInt() else 0
}

/**
 * Pure TomTom Search API v2 destination autocomplete & geocoding repository used across
 * Android Auto (`DestinationSearchScreen`), Phone (`NavigateScreen`), and Voice Commands.
 */
class PlacesAutocompleteRepository(@Suppress("UNUSED_PARAMETER") context: Context) {

    private val cachedDestinations = ConcurrentHashMap<String, RouteDestination>()

    fun startNewSession() {
        if (cachedDestinations.size > 120) {
            cachedDestinations.clear()
        }
    }

    suspend fun findAutocompleteSuggestions(
        query: String,
        originLocation: Location?
    ): Result<List<DestinationSuggestion>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return@withContext Result.success(emptyList())
        }

        val tomTomKey = MapsConfig.tomTomApiKey()
            ?: return@withContext Result.failure(
                IllegalStateException("Add a TomTom API key in Settings → API Keys & Integrations to enable destination search.")
            )
        if (MapsConfig.isInUnauthorizedCooldown()) {
            return@withContext Result.failure(
                IllegalStateException("TomTom API key was rejected (HTTP 401/403). Verify your key in Settings → API Keys & Integrations.")
            )
        }

        val originPt = originLocation?.let { LatLngPoint(it.latitude, it.longitude) }
        val tomTomResult = queryTomTomSearch(trimmed, originPt, tomTomKey)
        tomTomResult.onSuccess { hits -> cacheSuggestions(hits) }
        tomTomResult
    }

    suspend fun resolvePlaceDestination(
        placeId: String,
        fallbackName: String = "",
        fallbackAddress: String = "",
        lat: Double? = null,
        lng: Double? = null
    ): Result<RouteDestination> = withContext(Dispatchers.IO) {
        if (lat != null && lng != null && lat.isFinite() && lng.isFinite()) {
            return@withContext Result.success(
                RouteDestination(
                    placeId = placeId,
                    name = fallbackName.ifBlank { "Selected Destination" },
                    address = fallbackAddress,
                    lat = lat,
                    lng = lng
                )
            )
        }

        cachedDestinations[placeId]?.let { cached ->
            return@withContext Result.success(cached)
        }

        val lookupQuery = listOf(fallbackName, fallbackAddress)
            .filter { it.isNotBlank() }
            .joinToString(", ")
        val tomTomKey = MapsConfig.tomTomApiKey()
        if (lookupQuery.isNotBlank() && tomTomKey != null && !MapsConfig.isInUnauthorizedCooldown()) {
            val resolved = queryTomTomSearch(lookupQuery, originPoint = null, apiKey = tomTomKey)
                .getOrNull()
                ?.firstOrNull()
            if (resolved?.lat != null && resolved.lng != null) {
                return@withContext Result.success(
                    RouteDestination(
                        placeId = resolved.placeId,
                        name = fallbackName.ifBlank { resolved.primaryText },
                        address = fallbackAddress.ifBlank { resolved.secondaryText },
                        lat = resolved.lat,
                        lng = resolved.lng
                    )
                )
            }
        }

        Result.failure(IllegalStateException("Coordinates unavailable for selected destination."))
    }

    private fun cacheSuggestions(suggestions: List<DestinationSuggestion>) {
        suggestions.forEach { s ->
            val la = s.lat
            val ln = s.lng
            if (la != null && ln != null && la.isFinite() && ln.isFinite()) {
                cachedDestinations[s.placeId] = RouteDestination(
                    placeId = s.placeId,
                    name = s.primaryText,
                    address = s.secondaryText,
                    lat = la,
                    lng = ln
                )
            }
        }
    }

    private fun queryTomTomSearch(
        query: String,
        originPoint: LatLngPoint?,
        apiKey: String
    ): Result<List<DestinationSuggestion>> = runCatching {
        val encoded = Uri.encode(query)
        val urlBuilder = Uri.parse("${MapsConfig.TOMTOM_SEARCH_BASE_URL}/search/$encoded.json").buildUpon()
            .appendQueryParameter("key", apiKey)
            .appendQueryParameter("typeahead", "true")
            .appendQueryParameter("limit", "8")
            .appendQueryParameter("language", "en-US")
        if (originPoint != null) {
            urlBuilder.appendQueryParameter("lat", String.format(Locale.US, "%.5f", originPoint.lat))
            urlBuilder.appendQueryParameter("lon", String.format(Locale.US, "%.5f", originPoint.lng))
        }
        val req = Request.Builder()
            .url(urlBuilder.build().toString())
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code == 401 || resp.code == 403) {
                    MapsConfig.recordUnauthorizedResponse()
                }
                throw IllegalStateException("TomTom Search HTTP ${resp.code}")
            }
            parseTomTomSearchResponse(resp.body?.string().orEmpty(), originPoint)
        }
    }

    companion object {
        private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
            connectTimeoutSec = 6L,
            readTimeoutSec = 8L
        )

        fun parseTomTomSearchResponse(
            rawJson: String,
            originPoint: LatLngPoint? = null
        ): List<DestinationSuggestion> {
            if (rawJson.isBlank()) return emptyList()
            return runCatching {
                val root = JSONObject(rawJson)
                val results = root.optJSONArray("results") ?: return emptyList()
                buildList {
                    for (i in 0 until results.length()) {
                        val item = results.optJSONObject(i) ?: continue
                        val pos = item.optJSONObject("position") ?: continue
                        val lat = pos.optDouble("lat", Double.NaN)
                        val lng = pos.optDouble("lon", Double.NaN)
                        if (!lat.isFinite() || !lng.isFinite()) continue

                        val poi = item.optJSONObject("poi")
                        val addr = item.optJSONObject("address")
                        val freeform = AddressDisplayFormatter.formatFreeformAddressHouseNumberFirst(addr)
                        val poiName = poi?.optString("name", "")?.trim().orEmpty()
                        val streetNumber = addr?.optString("streetNumber", "")?.trim()
                        val rawStreetName = addr?.optString("streetName", "")?.trim()
                        val rawStreetNameAndNumber = addr?.optString("streetNameAndNumber", "")?.trim()
                        val streetName = AddressDisplayFormatter.formatStreetAddressHouseNumberFirst(
                            streetNumber = streetNumber,
                            streetName = rawStreetName,
                            streetNameAndNumber = rawStreetNameAndNumber
                        ).orEmpty()
                        val primary = poiName
                            .ifBlank { streetName }
                            .ifBlank { freeform.substringBefore(",").trim() }
                            .ifBlank { "Location (${String.format(Locale.US, "%.4f, %.4f", lat, lng)})" }

                        val secondary = when {
                            poiName.isNotBlank() && freeform.isNotBlank() -> freeform
                            freeform.contains(",") -> freeform.substringAfter(",").trim()
                            else -> listOf(
                                addr?.optString("municipality", "")?.trim().orEmpty(),
                                addr?.optString("countrySubdivision", "")?.trim().orEmpty()
                            ).filter { it.isNotBlank() }.joinToString(", ")
                        }

                        val distFromApi = item.optDouble("dist", Double.NaN)
                        val distMeters = when {
                            distFromApi.isFinite() && distFromApi >= 0.0 -> distFromApi.roundToInt()
                            originPoint != null -> AheadFilter.haversineMeters(originPoint, LatLngPoint(lat, lng)).roundToInt()
                            else -> null
                        }
                        val id = item.optString("id", "").ifBlank { "tt_$i" }
                        val isEvCharger = detectEvChargingStation(poi, primary)

                        add(
                            DestinationSuggestion(
                                placeId = "tt_$id",
                                primaryText = primary,
                                secondaryText = secondary,
                                distanceMeters = distMeters,
                                lat = lat,
                                lng = lng,
                                isEvChargingStation = isEvCharger
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        internal fun detectEvChargingStation(poiObj: JSONObject?, primaryName: String): Boolean {
            val catSetArr = poiObj?.optJSONArray("categorySet")
            if (catSetArr != null) {
                for (i in 0 until catSetArr.length()) {
                    val id = catSetArr.optJSONObject(i)?.optInt("id", -1) ?: -1
                    if (id > 0 && PoiCategory.EV_CHARGING.matchesTomTomCategoryId(id)) {
                        return true
                    }
                }
            }
            val categoriesArr = poiObj?.optJSONArray("categories")
            if (categoriesArr != null) {
                for (i in 0 until categoriesArr.length()) {
                    val cat = categoriesArr.optString(i, "").lowercase(Locale.US)
                    if (cat.contains("electric vehicle") ||
                        cat.contains("charging station") ||
                        cat.contains("ev charging")
                    ) {
                        return true
                    }
                }
            }
            val classificationsArr = poiObj?.optJSONArray("classifications")
            if (classificationsArr != null) {
                for (i in 0 until classificationsArr.length()) {
                    val code = classificationsArr.optJSONObject(i)?.optString("code", "")?.uppercase(Locale.US).orEmpty()
                    if (code.contains("ELECTRIC_VEHICLE") || code.contains("CHARGING_STATION")) {
                        return true
                    }
                }
            }
            val lowerName = primaryName.lowercase(Locale.US)
            return lowerName.contains("supercharger") ||
                lowerName.contains("electrify america") ||
                lowerName.contains("evgo") ||
                lowerName.contains("chargepoint") ||
                lowerName.contains("charging station") ||
                lowerName.contains("ev charger") ||
                lowerName.contains("fast charger") ||
                lowerName.contains("ionna") ||
                lowerName.contains("blink charging")
        }
    }
}
