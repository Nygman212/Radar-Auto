package com.example.service

import android.content.Context
import com.example.BuildConfig

/**
 * Zero-API-key OpenMaps configuration defining public OpenStreetMap, CartoDB,
 * Photon geocoding, Nominatim fallback, and OSRM turn-by-turn routing endpoints.
 */
object MapsConfig {

    const val PHOTON_SEARCH_URL = "https://photon.komoot.io/api/"
    const val NOMINATIM_SEARCH_URL = "https://nominatim.openstreetmap.org/search"
    const val OSRM_ROUTE_BASE_URL = "https://router.project-osrm.org/route/v1/driving"
    const val NEXRAD_TILE_BASE_URL = "https://mesonet.agron.iastate.edu/cache/tile.py/1.0.0/nexrad-n0q-900913/"

    val USER_AGENT: String = "RadarHUD/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})"

    fun isOpenMapsReady(@Suppress("UNUSED_PARAMETER") context: Context? = null): Boolean = true

    fun hasValidEndpointUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return trimmed.startsWith("https://") && !trimmed.contains("YOUR_")
    }
}
