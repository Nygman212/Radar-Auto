package com.example.service

import android.content.Context
import com.example.BuildConfig

/**
 * OpenMaps configuration integrating `BuildConfig.OPEN_MAPS_KEY` (from AI Studio Secrets)
 * with zero-key public OpenStreetMap, CartoDB, Photon geocoding, Nominatim fallback,
 * and OSRM / OpenRouteService turn-by-turn routing endpoints.
 */
object MapsConfig {

    const val PHOTON_SEARCH_URL = "https://photon.komoot.io/api/"
    const val NOMINATIM_SEARCH_URL = "https://nominatim.openstreetmap.org/search"
    const val OSRM_ROUTE_BASE_URL = "https://router.project-osrm.org/route/v1/driving"
    const val ORS_ROUTE_URL = "https://api.openrouteservice.org/v2/directions/driving-car/geojson"
    const val GEOAPIFY_AUTOCOMPLETE_URL = "https://api.geoapify.com/v1/geocode/autocomplete"
    const val MAPTILER_GEOCODE_BASE_URL = "https://api.maptiler.com/geocoding"
    const val NEXRAD_TILE_BASE_URL = "https://mesonet.agron.iastate.edu/cache/tile.py/1.0.0/nexrad-n0q-900913/"

    val USER_AGENT: String = "RadarHUD/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})"

    fun openMapsApiKey(): String? = sanitizeApiKey(runCatching { BuildConfig.OPEN_MAPS_KEY }.getOrNull())

    fun hasConfiguredOpenMapsKey(): Boolean = openMapsApiKey() != null

    internal fun sanitizeApiKey(rawKey: String?): String? {
        val trimmed = rawKey?.trim()?.trim('"', '\'').orEmpty()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("YOUR_") ||
            trimmed.equals("null", ignoreCase = true) ||
            trimmed.contains("DEFAULT_VALUE", ignoreCase = true)
        ) {
            return null
        }
        return trimmed
    }

    fun isOpenMapsReady(@Suppress("UNUSED_PARAMETER") context: Context? = null): Boolean = true

    fun hasValidEndpointUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return trimmed.startsWith("https://") && !trimmed.contains("YOUR_")
    }
}
