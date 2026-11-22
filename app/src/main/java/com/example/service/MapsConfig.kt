package com.example.service

import com.example.BuildConfig

/**
 * Pure TomTom API configuration integrating `BuildConfig.TOMTOM_API_KEY` (from AI Studio Secrets)
 * across TomTom Map Display, Orbis Traffic Flow & Incidents, Extended Routing, Matrix Routing v2,
 * Search v2, EV Charging Availability, Traffic Incident Details v5, and Reverse Geocoding.
 */
object MapsConfig {

    const val TOMTOM_MAP_TILE_BASE_URL = "https://api.tomtom.com/map/1/tile"
    const val TOMTOM_ORBIS_TRAFFIC_FLOW_TILE_BASE_URL = "https://api.tomtom.com/maps/orbis/traffic/flow/raster/tile"
    const val TOMTOM_ORBIS_TRAFFIC_INCIDENTS_TILE_BASE_URL = "https://api.tomtom.com/maps/orbis/traffic/tile/incidents"
    const val TOMTOM_ROUTING_BASE_URL = "https://api.tomtom.com/routing/1/calculateRoute"
    const val TOMTOM_MATRIX_ROUTING_URL = "https://api.tomtom.com/routing/matrix/2"
    const val TOMTOM_TRAFFIC_INCIDENTS_V5_URL = "https://api.tomtom.com/traffic/services/5/incidentDetails"
    const val TOMTOM_SEARCH_BASE_URL = "https://api.tomtom.com/search/2"
    const val NEXRAD_TILE_BASE_URL = "https://mesonet.agron.iastate.edu/cache/tile.py/1.0.0/nexrad-n0q-900913/"

    val USER_AGENT: String = "RadarHUD/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})"

    fun tomTomApiKey(): String? = sanitizeApiKey(runCatching { BuildConfig.TOMTOM_API_KEY }.getOrNull())

    fun hasConfiguredTomTomKey(): Boolean = tomTomApiKey() != null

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

    fun hasValidEndpointUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return trimmed.startsWith("https://") && !trimmed.contains("YOUR_")
    }
}
