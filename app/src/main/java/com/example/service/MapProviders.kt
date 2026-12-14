package com.example.service

import android.location.Location
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.example.sabre.AheadFilter
import com.example.state.FavoriteDestination
import com.example.state.FavoriteEtaSummary
import com.example.state.LatLngPoint
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RoutingFallbackNotice
import com.example.state.TrafficIncident
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Provider abstraction for turn-by-turn route computation (TomTom Extended Routing when a
 * key is configured and healthy; zero-key OSRM fallback otherwise).
 */
interface MapRoutingProvider {
    val providerId: String

    suspend fun fetchRoutesSuspend(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = RadarAppState.settings.value.avoidTolls,
        avoidHighways: Boolean = RadarAppState.settings.value.avoidHighways,
        vehicleHeadingDeg: Int? = null,
        maxAlternatives: Int = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
        timeoutMs: Long = TomTomRoutingClient.ROUTE_REQUEST_TIMEOUT_MS
    ): TomTomRoutingClient.RouteFetchOutcome

    fun fetchRoutes(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = RadarAppState.settings.value.avoidTolls,
        avoidHighways: Boolean = RadarAppState.settings.value.avoidHighways,
        vehicleHeadingDeg: Int? = null,
        maxAlternatives: Int = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES
    ): List<OpenRoutePlan>
}

/**
 * Provider abstraction for destination search and autocomplete (TomTom Search v2 when a
 * key is configured and healthy; zero-key Photon OpenStreetMap geocoding otherwise).
 */
interface SearchPlaceProvider {
    val providerId: String

    suspend fun autocomplete(
        query: String,
        originPoint: LatLngPoint?
    ): Result<List<DestinationSuggestion>>
}

/**
 * Provider abstraction for live traffic incidents and Matrix ETAs (TomTom Traffic v5 / Matrix v2
 * when a key is configured and healthy; silent zero-key no-op fallback otherwise).
 */
interface TrafficProvider {
    val providerId: String

    fun fetchFavoriteEtas(
        origin: Location,
        favorites: List<FavoriteDestination>,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false
    ): Map<String, FavoriteEtaSummary>

    fun fetchTrafficIncidents(
        location: Location,
        routePoints: List<LatLngPoint>
    ): List<TrafficIncident>
}

object TomTomRoutingProvider : MapRoutingProvider {
    override val providerId: String = "tomtom"

    override suspend fun fetchRoutesSuspend(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint?,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        vehicleHeadingDeg: Int?,
        maxAlternatives: Int,
        timeoutMs: Long
    ): TomTomRoutingClient.RouteFetchOutcome = TomTomRoutingClient.fetchRoutesSuspend(
        origin = origin,
        destination = destination,
        waypoint = waypoint,
        avoidTolls = avoidTolls,
        avoidHighways = avoidHighways,
        vehicleHeadingDeg = vehicleHeadingDeg,
        maxAlternatives = maxAlternatives,
        timeoutMs = timeoutMs
    )

    override fun fetchRoutes(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint?,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        vehicleHeadingDeg: Int?,
        maxAlternatives: Int
    ): List<OpenRoutePlan> = TomTomRoutingClient.fetchRoutes(
        origin = origin,
        destination = destination,
        waypoint = waypoint,
        avoidTolls = avoidTolls,
        avoidHighways = avoidHighways,
        vehicleHeadingDeg = vehicleHeadingDeg,
        maxAlternatives = maxAlternatives
    )
}

object OsrmRoutingProvider : MapRoutingProvider {
    override val providerId: String = "osrm"

    override suspend fun fetchRoutesSuspend(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint?,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        vehicleHeadingDeg: Int?,
        maxAlternatives: Int,
        timeoutMs: Long
    ): TomTomRoutingClient.RouteFetchOutcome = TomTomRoutingClient.fetchOsrmFallbackRoutesSuspend(
        origin = origin,
        destination = destination,
        waypoint = waypoint,
        maxAlternatives = maxAlternatives,
        timeoutMs = timeoutMs
    )

    override fun fetchRoutes(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint?,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        vehicleHeadingDeg: Int?,
        maxAlternatives: Int
    ): List<OpenRoutePlan> = TomTomRoutingClient.fetchOsrmFallbackRoutes(
        origin = origin,
        destination = destination,
        waypoint = waypoint,
        maxAlternatives = maxAlternatives
    )
}

/**
 * Routes through TomTom when a valid key is configured and the [TomTomEndpointFamily.ROUTING]
 * cooldown is clear; seamlessly falls back to zero-key [OsrmRoutingProvider] otherwise.
 */
object CompositeMapRoutingProvider : MapRoutingProvider {
    override val providerId: String = "composite_tomtom_osrm"

    override suspend fun fetchRoutesSuspend(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint?,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        vehicleHeadingDeg: Int?,
        maxAlternatives: Int,
        timeoutMs: Long
    ): TomTomRoutingClient.RouteFetchOutcome {
        if (!MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.ROUTING)) {
            val preFlightReason = TomTomRoutingClient.resolvePreFlightFallbackReason()
                ?: RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
            val osrmOutcome = OsrmRoutingProvider.fetchRoutesSuspend(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways,
                vehicleHeadingDeg = vehicleHeadingDeg,
                maxAlternatives = maxAlternatives,
                timeoutMs = timeoutMs
            )
            return osrmOutcome.copy(
                usedOsrmFallback = osrmOutcome.routes.isNotEmpty(),
                fallbackReason = preFlightReason
            )
        }
        val tomTomOutcome = TomTomRoutingProvider.fetchRoutesSuspend(
            origin = origin,
            destination = destination,
            waypoint = waypoint,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            vehicleHeadingDeg = vehicleHeadingDeg,
            maxAlternatives = maxAlternatives,
            timeoutMs = timeoutMs
        )
        if (tomTomOutcome.routes.isNotEmpty()) {
            val servedByOsrm = tomTomOutcome.usedOsrmFallback ||
                tomTomOutcome.routes.first().routingProvider.equals(
                    TomTomRoutingClient.OSRM_FALLBACK_PROVIDER_LABEL,
                    ignoreCase = true
                )
            return if (servedByOsrm) {
                tomTomOutcome.copy(
                    usedOsrmFallback = true,
                    fallbackReason = tomTomOutcome.fallbackReason
                        ?: TomTomRoutingClient.resolvePreFlightFallbackReason()
                        ?: RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
                )
            } else {
                tomTomOutcome.copy(
                    usedOsrmFallback = false,
                    fallbackReason = null
                )
            }
        }
        // If TomTom triggered 401/403/429 inside fetchRoutesSuspend, it already executed OSRM fallback.
        // For non-auth/quota failures (e.g., 5xx/timeout/empty), fall back once to zero-key OSRM.
        if (!MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.ROUTING)) {
            val fallbackReason = tomTomOutcome.fallbackReason
                ?: RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
            val osrmOutcome = OsrmRoutingProvider.fetchRoutesSuspend(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways,
                vehicleHeadingDeg = vehicleHeadingDeg,
                maxAlternatives = maxAlternatives,
                timeoutMs = timeoutMs
            )
            if (osrmOutcome.routes.isNotEmpty()) {
                return osrmOutcome.copy(
                    usedOsrmFallback = true,
                    fallbackReason = fallbackReason
                )
            }
        }
        return tomTomOutcome
    }

    override fun fetchRoutes(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint?,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        vehicleHeadingDeg: Int?,
        maxAlternatives: Int
    ): List<OpenRoutePlan> {
        if (!MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.ROUTING)) {
            return OsrmRoutingProvider.fetchRoutes(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways,
                vehicleHeadingDeg = vehicleHeadingDeg,
                maxAlternatives = maxAlternatives
            )
        }
        val tomTomRoutes = TomTomRoutingProvider.fetchRoutes(
            origin = origin,
            destination = destination,
            waypoint = waypoint,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            vehicleHeadingDeg = vehicleHeadingDeg,
            maxAlternatives = maxAlternatives
        )
        if (tomTomRoutes.isNotEmpty()) {
            return tomTomRoutes
        }
        if (!MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.ROUTING)) {
            return OsrmRoutingProvider.fetchRoutes(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways,
                vehicleHeadingDeg = vehicleHeadingDeg,
                maxAlternatives = maxAlternatives
            )
        }
        return emptyList()
    }
}

object TomTomSearchPlaceProvider : SearchPlaceProvider {
    private const val TAG = "TomTomSearchProvider"
    override val providerId: String = "tomtom_search"

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 6L,
        readTimeoutSec = 8L
    )

    override suspend fun autocomplete(
        query: String,
        originPoint: LatLngPoint?
    ): Result<List<DestinationSuggestion>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return@withContext Result.success(emptyList())
        }
        val apiKey = MapsConfig.tomTomApiKey()
            ?: return@withContext Result.failure(IllegalStateException("TomTom API key not configured"))
        if (MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.SEARCH)) {
            return@withContext Result.failure(IllegalStateException("TomTom Search in cooldown"))
        }

        val startMs = SystemClock.elapsedRealtime()
        runCatching {
            val encoded = Uri.encode(trimmed)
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
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                if (!resp.isSuccessful) {
                    if (resp.code == 401 || resp.code == 403) {
                        MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.SEARCH)
                    }
                    RadarAppState.recordTomTomApiResult(
                        httpCode = resp.code,
                        latencyMs = elapsedMs,
                        endpoint = "Search",
                        isPrimaryEndpoint = false
                    )
                    Log.w(TAG, "TomTom Search HTTP ${resp.code}")
                    throw IllegalStateException("TomTom Search HTTP ${resp.code}")
                }
                RadarAppState.recordTomTomApiResult(
                    httpCode = resp.code,
                    latencyMs = elapsedMs,
                    endpoint = "Search"
                )
                PlacesAutocompleteRepository.parseTomTomSearchResponse(
                    rawJson = resp.body?.string().orEmpty(),
                    originPoint = originPoint
                )
            }
        }
    }
}

/**
 * Zero-key OpenStreetMap geocoding and autocomplete via Komoot Photon (`photon.komoot.io/api`).
 * Requires no API key and sends the app's custom [MapsConfig.USER_AGENT].
 */
object PhotonSearchPlaceProvider : SearchPlaceProvider {
    private const val TAG = "PhotonSearchProvider"
    override val providerId: String = "photon"

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 6L,
        readTimeoutSec = 8L
    )

    override suspend fun autocomplete(
        query: String,
        originPoint: LatLngPoint?
    ): Result<List<DestinationSuggestion>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return@withContext Result.success(emptyList())
        }
        runCatching {
            val urlBuilder = Uri.parse(MapsConfig.PHOTON_SEARCH_BASE_URL).buildUpon()
                .appendQueryParameter("q", trimmed)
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
                    Log.w(TAG, "Photon Search HTTP ${resp.code}")
                    throw IllegalStateException("Photon Search HTTP ${resp.code}")
                }
                parsePhotonSearchResponse(
                    rawJson = resp.body?.string().orEmpty(),
                    originPoint = originPoint
                )
            }
        }
    }

    internal fun parsePhotonSearchResponse(
        rawJson: String,
        originPoint: LatLngPoint? = null
    ): List<DestinationSuggestion> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val features = root.optJSONArray("features") ?: return emptyList()
            val seenKeys = HashSet<String>()
            buildList {
                for (i in 0 until features.length()) {
                    val feature = features.optJSONObject(i) ?: continue
                    val geometry = feature.optJSONObject("geometry") ?: continue
                    val coords = geometry.optJSONArray("coordinates") ?: continue
                    if (coords.length() < 2) continue
                    val lng = coords.optDouble(0, Double.NaN)
                    val lat = coords.optDouble(1, Double.NaN)
                    if (!lat.isFinite() || !lng.isFinite()) continue

                    val props = feature.optJSONObject("properties") ?: JSONObject()
                    val name = props.optString("name", "").trim()
                    val houseNumber = props.optString("housenumber", "").trim()
                    val street = props.optString("street", "").trim()
                    val formattedStreet = AddressDisplayFormatter.formatStreetAddressHouseNumberFirst(
                        streetNumber = houseNumber,
                        streetName = street,
                        streetNameAndNumber = null
                    ).orEmpty()

                    val locality = props.optString("city", "").trim()
                        .ifBlank { props.optString("town", "").trim() }
                        .ifBlank { props.optString("village", "").trim() }
                        .ifBlank { props.optString("locality", "").trim() }
                        .ifBlank { props.optString("district", "").trim() }
                        .ifBlank { props.optString("county", "").trim() }
                    val state = props.optString("state", "").trim()
                    val postcode = props.optString("postcode", "").trim()
                    val country = props.optString("country", "").trim()

                    val primary = name
                        .ifBlank { formattedStreet }
                        .ifBlank { locality }
                        .ifBlank { "Location (${String.format(Locale.US, "%.4f, %.4f", lat, lng)})" }

                    val secondaryParts = ArrayList<String>(4)
                    if (name.isNotBlank() && formattedStreet.isNotBlank() && !formattedStreet.equals(name, ignoreCase = true)) {
                        secondaryParts.add(formattedStreet)
                    }
                    if (locality.isNotBlank() && !locality.equals(primary, ignoreCase = true)) {
                        secondaryParts.add(locality)
                    }
                    if (state.isNotBlank() && !state.equals(primary, ignoreCase = true)) {
                        secondaryParts.add(state)
                    }
                    if (postcode.isNotBlank() && secondaryParts.size < 3) {
                        secondaryParts.add(postcode)
                    }
                    if (secondaryParts.isEmpty() && country.isNotBlank() && !country.equals(primary, ignoreCase = true)) {
                        secondaryParts.add(country)
                    }
                    val secondary = secondaryParts.joinToString(", ")

                    val dedupKey = "${primary.lowercase(Locale.US)}|${secondary.lowercase(Locale.US)}"
                    if (!seenKeys.add(dedupKey)) continue

                    val distMeters = originPoint?.let {
                        AheadFilter.haversineMeters(it, LatLngPoint(lat, lng)).roundToInt()
                    }
                    val osmType = props.optString("osm_type", "").trim()
                    val osmId = props.optLong("osm_id", -1L)
                    val placeId = if (osmType.isNotBlank() && osmId > 0L) {
                        "photon_${osmType}_$osmId"
                    } else {
                        String.format(Locale.US, "photon_%d_%.5f_%.5f", i, lat, lng)
                    }

                    val osmKey = props.optString("osm_key", "").lowercase(Locale.US)
                    val osmValue = props.optString("osm_value", "").lowercase(Locale.US)
                    val isEvCharger = (osmKey == "amenity" && osmValue == "charging_station") ||
                        PlacesAutocompleteRepository.detectEvChargingStation(null, primary)

                    add(
                        DestinationSuggestion(
                            placeId = placeId,
                            primaryText = primary,
                            secondaryText = secondary,
                            distanceMeters = distMeters,
                            lat = lat,
                            lng = lng,
                            isEvChargingStation = isEvCharger
                        )
                    )
                    if (size >= 8) break
                }
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * Searches via TomTom Search v2 when configured and healthy; falls back cleanly to zero-key
 * [PhotonSearchPlaceProvider] when keyless, in [TomTomEndpointFamily.SEARCH] cooldown, or when
 * TomTom returns an error.
 */
object CompositeSearchPlaceProvider : SearchPlaceProvider {
    override val providerId: String = "composite_tomtom_photon"

    override suspend fun autocomplete(
        query: String,
        originPoint: LatLngPoint?
    ): Result<List<DestinationSuggestion>> {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return Result.success(emptyList())
        }
        if (MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.SEARCH)) {
            val tomTomResult = TomTomSearchPlaceProvider.autocomplete(trimmed, originPoint)
            if (tomTomResult.isSuccess) {
                return tomTomResult
            }
        }
        return PhotonSearchPlaceProvider.autocomplete(trimmed, originPoint)
    }
}

object TomTomTrafficProvider : TrafficProvider {
    override val providerId: String = "tomtom_traffic"

    override fun fetchFavoriteEtas(
        origin: Location,
        favorites: List<FavoriteDestination>,
        avoidTolls: Boolean,
        avoidHighways: Boolean
    ): Map<String, FavoriteEtaSummary> = TomTomTrafficAndRoadRepository.fetchFavoriteEtas(
        origin = origin,
        favorites = favorites,
        avoidTolls = avoidTolls,
        avoidHighways = avoidHighways
    )

    override fun fetchTrafficIncidents(
        location: Location,
        routePoints: List<LatLngPoint>
    ): List<TrafficIncident> = TomTomTrafficAndRoadRepository.fetchTrafficIncidents(
        location = location,
        routePoints = routePoints
    )
}

object ZeroKeyTrafficProvider : TrafficProvider {
    override val providerId: String = "zero_key_traffic"

    override fun fetchFavoriteEtas(
        origin: Location,
        favorites: List<FavoriteDestination>,
        avoidTolls: Boolean,
        avoidHighways: Boolean
    ): Map<String, FavoriteEtaSummary> = emptyMap()

    override fun fetchTrafficIncidents(
        location: Location,
        routePoints: List<LatLngPoint>
    ): List<TrafficIncident> = emptyList()
}

object CompositeTrafficProvider : TrafficProvider {
    override val providerId: String = "composite_tomtom_zero_key"

    override fun fetchFavoriteEtas(
        origin: Location,
        favorites: List<FavoriteDestination>,
        avoidTolls: Boolean,
        avoidHighways: Boolean
    ): Map<String, FavoriteEtaSummary> {
        if (!MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.TRAFFIC)) {
            return ZeroKeyTrafficProvider.fetchFavoriteEtas(origin, favorites, avoidTolls, avoidHighways)
        }
        return TomTomTrafficProvider.fetchFavoriteEtas(origin, favorites, avoidTolls, avoidHighways)
    }

    override fun fetchTrafficIncidents(
        location: Location,
        routePoints: List<LatLngPoint>
    ): List<TrafficIncident> {
        if (!MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.TRAFFIC)) {
            return ZeroKeyTrafficProvider.fetchTrafficIncidents(location, routePoints)
        }
        return TomTomTrafficProvider.fetchTrafficIncidents(location, routePoints)
    }
}

/**
 * Central registry exposing the active composite providers for routing, search/autocomplete,
 * and traffic across Phone Map, Cockpit, Background Polling, and Android Auto.
 */
object MapProviderRegistry {
    val routingProvider: MapRoutingProvider = CompositeMapRoutingProvider
    val searchProvider: SearchPlaceProvider = CompositeSearchPlaceProvider
    val trafficProvider: TrafficProvider = CompositeTrafficProvider

    fun activeRoutingProviderLabel(): String =
        if (MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.ROUTING)) {
            TomTomRoutingClient.PROVIDER_LABEL
        } else {
            TomTomRoutingClient.OSRM_FALLBACK_PROVIDER_LABEL
        }
}
