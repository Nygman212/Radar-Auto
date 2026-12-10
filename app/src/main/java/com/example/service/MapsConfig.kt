package com.example.service

import com.example.BuildConfig
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Isolates HTTP 401/403 anti-spin cooldowns per TomTom endpoint family so an unentitled
 * secondary/optional API (e.g. Orbis Traffic tiles, Matrix Routing v2, Snap to Roads,
 * Vector Labels, or EV Charging Availability) can never poison base map tiles, routing,
 * or destination search on cold start.
 */
enum class TomTomEndpointFamily {
    TILES,
    ROUTING,
    TRAFFIC,
    SEARCH,
    POI,
    EV_AVAILABILITY,
    ROAD_SNAP,
    VECTOR_LABELS
}

/**
 * Runtime TomTom API configuration resolving keys dynamically through [ApiKeyVault]
 * (in-app encrypted vault first, then sanitized `BuildConfig.TOMTOM_API_KEY` fallback)
 * across TomTom Map Display, Orbis Traffic Flow & Incidents, Extended Routing, Matrix Routing v2,
 * Search v2, EV Charging Availability, Traffic Incident Details v5, and Reverse Geocoding.
 *
 * Includes endpoint-scoped HTTP 401/403 anti-spin cooldowns so missing or unentitled endpoints
 * never trigger tight retry loops or poison unrelated endpoints, falling back cleanly to cached
 * TomTom tiles / OSM tiles / OSRM routing / Photon search.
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
    const val OSRM_ROUTING_BASE_URL = "https://router.project-osrm.org/route/v1/driving"
    const val PHOTON_SEARCH_BASE_URL = "https://photon.komoot.io/api"
    const val OSM_FALLBACK_TILE_BASE_URL = "https://tile.openstreetmap.org/"
    const val ESRI_WORLD_IMAGERY_TILE_BASE_URL = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"

    const val UNAUTHORIZED_COOLDOWN_MS: Long = 5L * 60L * 1000L

    private val unauthorizedCooldownByFamily: EnumMap<TomTomEndpointFamily, AtomicLong> =
        EnumMap<TomTomEndpointFamily, AtomicLong>(TomTomEndpointFamily::class.java).apply {
            TomTomEndpointFamily.entries.forEach { family ->
                put(family, AtomicLong(0L))
            }
        }

    val USER_AGENT: String = "RadarHUD/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})"

    /**
     * Dynamically resolves the active TomTom API key at call time:
     * 1) In-app encrypted [ApiKeyVault] override
     * 2) Sanitized `BuildConfig.TOMTOM_API_KEY` fallback
     * 3) `null` when unconfigured
     */
    fun tomTomApiKey(): String? = ApiKeyVault.effectiveTomTomApiKey()

    fun tomTomKeySource(): ApiKeySource = ApiKeyVault.tomTomKeySource()

    fun hasConfiguredTomTomKey(): Boolean = tomTomApiKey() != null

    fun classifyTileSourceEndpointFamily(sourceName: String?): TomTomEndpointFamily {
        return if (MapTileCachePolicy.isLiveOverlaySource(sourceName)) {
            TomTomEndpointFamily.TRAFFIC
        } else {
            TomTomEndpointFamily.TILES
        }
    }

    fun recordUnauthorizedResponse(nowMs: Long = System.currentTimeMillis()) {
        recordUnauthorizedResponse(TomTomEndpointFamily.TILES, nowMs)
    }

    fun recordUnauthorizedResponse(
        family: TomTomEndpointFamily,
        nowMs: Long = System.currentTimeMillis()
    ) {
        unauthorizedCooldownByFamily[family]?.set(nowMs + UNAUTHORIZED_COOLDOWN_MS)
    }

    fun isInUnauthorizedCooldown(nowMs: Long = System.currentTimeMillis()): Boolean {
        return isInUnauthorizedCooldown(TomTomEndpointFamily.TILES, nowMs)
    }

    fun isInUnauthorizedCooldown(
        family: TomTomEndpointFamily,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val until = unauthorizedCooldownByFamily[family]?.get() ?: 0L
        return nowMs < until
    }

    fun canAttemptTomTomNetwork(nowMs: Long = System.currentTimeMillis()): Boolean {
        return canAttemptTomTomNetwork(TomTomEndpointFamily.TILES, nowMs)
    }

    fun canAttemptTomTomNetwork(
        family: TomTomEndpointFamily,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return hasConfiguredTomTomKey() && !isInUnauthorizedCooldown(family, nowMs)
    }

    fun resetUnauthorizedCooldown() {
        resetUnauthorizedCooldown(null)
    }

    fun resetUnauthorizedCooldown(family: TomTomEndpointFamily?) {
        if (family == null) {
            unauthorizedCooldownByFamily.values.forEach { it.set(0L) }
        } else {
            unauthorizedCooldownByFamily[family]?.set(0L)
        }
    }

    internal fun sanitizeApiKey(rawKey: String?): String? = ApiKeyVault.sanitizeApiKey(rawKey)

    fun hasValidEndpointUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return trimmed.startsWith("https://") && !trimmed.contains("YOUR_")
    }
}
