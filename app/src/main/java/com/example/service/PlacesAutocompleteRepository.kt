package com.example.service

import android.content.Context
import android.location.Location
import android.net.Uri
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.RouteDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class DestinationSuggestion(
    val placeId: String,
    val primaryText: String,
    val secondaryText: String,
    val distanceMeters: Int? = null,
    val lat: Double? = null,
    val lng: Double? = null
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
 * Zero-API-key OpenStreetMap destination search repository used across
 * Android Auto's SearchTemplate (`DestinationSearchScreen`), Phone Companion (`NavigateScreen`),
 * and Voice Commands (`VoiceCommandCoordinator`).
 *
 * Uses Photon (Komoot OpenStreetMap geocoder) as primary fast autocomplete and falls back
 * to OpenStreetMap Nominatim when Photon returns no results or is unreachable.
 */
class PlacesAutocompleteRepository(@Suppress("UNUSED_PARAMETER") context: Context) {

    private val cachedDestinations = ConcurrentHashMap<String, RouteDestination>()

    fun startNewSession() {
        // Photon/Nominatim are stateless; keep recent search cache bounded.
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

        val originPt = originLocation?.let { LatLngPoint(it.latitude, it.longitude) }
        val photonResult = queryPhoton(trimmed, originPt)
        if (photonResult.isSuccess) {
            val hits = photonResult.getOrDefault(emptyList())
            if (hits.isNotEmpty()) {
                cacheSuggestions(hits)
                return@withContext Result.success(hits)
            }
        }

        val nominatimResult = queryNominatim(trimmed, originPt)
        if (nominatimResult.isSuccess) {
            val hits = nominatimResult.getOrDefault(emptyList())
            if (hits.isNotEmpty()) {
                cacheSuggestions(hits)
                return@withContext Result.success(hits)
            }
        }

        val apiKey = MapsConfig.openMapsApiKey()
        if (apiKey != null) {
            val geoapifyHits = queryGeoapify(trimmed, originPt, apiKey).getOrDefault(emptyList())
            if (geoapifyHits.isNotEmpty()) {
                cacheSuggestions(geoapifyHits)
                return@withContext Result.success(geoapifyHits)
            }
            val mapTilerHits = queryMapTilerGeocode(trimmed, originPt, apiKey).getOrDefault(emptyList())
            if (mapTilerHits.isNotEmpty()) {
                cacheSuggestions(mapTilerHits)
                return@withContext Result.success(mapTilerHits)
            }
        }

        if (nominatimResult.isSuccess) {
            return@withContext Result.success(emptyList())
        }

        val failure = nominatimResult.exceptionOrNull()
            ?: photonResult.exceptionOrNull()
            ?: IllegalStateException("OpenMaps destination search unavailable offline.")
        Result.failure(failure)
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
        if (lookupQuery.isNotBlank()) {
            val resolved = queryNominatim(lookupQuery, originPoint = null).getOrNull()?.firstOrNull()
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

    private fun queryPhoton(
        query: String,
        originPoint: LatLngPoint?
    ): Result<List<DestinationSuggestion>> = runCatching {
        val urlBuilder = Uri.parse(MapsConfig.PHOTON_SEARCH_URL).buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("limit", "8")
            .appendQueryParameter("lang", "en")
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
                throw IllegalStateException("Photon search HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            parsePhotonResponse(body, originPoint)
        }
    }

    private fun queryNominatim(
        query: String,
        originPoint: LatLngPoint?
    ): Result<List<DestinationSuggestion>> = runCatching {
        val urlBuilder = Uri.parse(MapsConfig.NOMINATIM_SEARCH_URL).buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("format", "jsonv2")
            .appendQueryParameter("addressdetails", "1")
            .appendQueryParameter("limit", "8")
        if (originPoint != null) {
            val delta = 0.6
            val left = (originPoint.lng - delta).coerceIn(-180.0, 180.0)
            val right = (originPoint.lng + delta).coerceIn(-180.0, 180.0)
            val top = (originPoint.lat + delta).coerceIn(-85.0, 85.0)
            val bottom = (originPoint.lat - delta).coerceIn(-85.0, 85.0)
            urlBuilder.appendQueryParameter("viewbox", String.format(Locale.US, "%.4f,%.4f,%.4f,%.4f", left, top, right, bottom))
        }
        val req = Request.Builder()
            .url(urlBuilder.build().toString())
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Nominatim search HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            parseNominatimResponse(body, originPoint)
        }
    }

    private fun queryGeoapify(
        query: String,
        originPoint: LatLngPoint?,
        apiKey: String
    ): Result<List<DestinationSuggestion>> = runCatching {
        val urlBuilder = Uri.parse(MapsConfig.GEOAPIFY_AUTOCOMPLETE_URL).buildUpon()
            .appendQueryParameter("text", query)
            .appendQueryParameter("limit", "8")
            .appendQueryParameter("apiKey", apiKey)
        if (originPoint != null) {
            urlBuilder.appendQueryParameter(
                "bias",
                String.format(Locale.US, "proximity:%.5f,%.5f", originPoint.lng, originPoint.lat)
            )
        }
        val req = Request.Builder()
            .url(urlBuilder.build().toString())
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Geoapify geocode HTTP ${resp.code}")
            }
            parsePhotonResponse(resp.body?.string().orEmpty(), originPoint)
        }
    }

    private fun queryMapTilerGeocode(
        query: String,
        originPoint: LatLngPoint?,
        apiKey: String
    ): Result<List<DestinationSuggestion>> = runCatching {
        val encoded = Uri.encode(query)
        val urlBuilder = Uri.parse("${MapsConfig.MAPTILER_GEOCODE_BASE_URL}/$encoded.json").buildUpon()
            .appendQueryParameter("limit", "8")
            .appendQueryParameter("key", apiKey)
        if (originPoint != null) {
            urlBuilder.appendQueryParameter(
                "proximity",
                String.format(Locale.US, "%.5f,%.5f", originPoint.lng, originPoint.lat)
            )
        }
        val req = Request.Builder()
            .url(urlBuilder.build().toString())
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("MapTiler geocode HTTP ${resp.code}")
            }
            parsePhotonResponse(resp.body?.string().orEmpty(), originPoint)
        }
    }

    companion object {
        private val httpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()

        fun parsePhotonResponse(
            rawJson: String,
            originPoint: LatLngPoint? = null
        ): List<DestinationSuggestion> {
            if (rawJson.isBlank()) return emptyList()
            return runCatching {
                val root = JSONObject(rawJson)
                val features = root.optJSONArray("features") ?: return emptyList()
                buildList {
                    for (i in 0 until features.length()) {
                        val feat = features.optJSONObject(i) ?: continue
                        val geom = feat.optJSONObject("geometry") ?: continue
                        val coords = geom.optJSONArray("coordinates") ?: continue
                        if (coords.length() < 2) continue
                        val lng = coords.optDouble(0, Double.NaN)
                        val lat = coords.optDouble(1, Double.NaN)
                        if (!lat.isFinite() || !lng.isFinite()) continue

                        val props = feat.optJSONObject("properties") ?: JSONObject()
                        val osmType = props.optString("osm_type", "N")
                        val osmId = props.optLong("osm_id", i.toLong())
                        val streetLine = listOf(
                            props.optString("housenumber", ""),
                            props.optString("street", "")
                        ).filter { it.isNotBlank() }.joinToString(" ")
                        val name = props.optString("name", "")
                            .ifBlank { streetLine }
                            .ifBlank { props.optString("city", "") }
                            .ifBlank { "Location (${String.format(Locale.US, "%.4f, %.4f", lat, lng)})" }

                        val localityParts = listOf(
                            streetLine.takeIf { it.isNotBlank() && it != name },
                            props.optString("city", "").ifBlank { props.optString("town", "") }.ifBlank { null },
                            props.optString("state", "").ifBlank { null },
                            props.optString("countrycode", "").ifBlank { null }
                        ).filterNotNull().distinct()

                        val distMeters = originPoint?.let { origin ->
                            AheadFilter.haversineMeters(origin, LatLngPoint(lat, lng)).roundToInt()
                        }

                        add(
                            DestinationSuggestion(
                                placeId = "osm_${osmType}_$osmId",
                                primaryText = name,
                                secondaryText = localityParts.joinToString(", "),
                                distanceMeters = distMeters,
                                lat = lat,
                                lng = lng
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        fun parseNominatimResponse(
            rawJson: String,
            originPoint: LatLngPoint? = null
        ): List<DestinationSuggestion> {
            if (rawJson.isBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(rawJson)
                buildList {
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val lat = obj.optString("lat", "").toDoubleOrNull() ?: continue
                        val lng = obj.optString("lon", "").toDoubleOrNull() ?: continue
                        if (!lat.isFinite() || !lng.isFinite()) continue

                        val displayName = obj.optString("display_name", "")
                        val parts = displayName.split(",").map { it.trim() }.filter { it.isNotBlank() }
                        val primary = obj.optString("name", "").ifBlank {
                            parts.firstOrNull().orEmpty()
                        }.ifBlank { "Destination" }
                        val secondary = parts.drop(if (parts.firstOrNull() == primary) 1 else 0)
                            .take(3)
                            .joinToString(", ")

                        val distMeters = originPoint?.let { origin ->
                            AheadFilter.haversineMeters(origin, LatLngPoint(lat, lng)).roundToInt()
                        }

                        add(
                            DestinationSuggestion(
                                placeId = "nom_${obj.optLong("place_id", i.toLong())}",
                                primaryText = primary,
                                secondaryText = secondary,
                                distanceMeters = distMeters,
                                lat = lat,
                                lng = lng
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
