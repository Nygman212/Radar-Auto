package com.example.overlays

import android.content.Context
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.location.Location
import com.example.service.MapTileCacheManager
import com.example.service.MapsConfig
import com.example.service.SharedHttpClient
import com.example.service.TomTomEndpointFamily
import com.example.state.AircraftTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Provides situational map tile overlays for RadarHUD:
 * 1) TomTom Orbis Traffic Flow Extended Tiles (`light` / `dark` style).
 * 2) TomTom Orbis Traffic Incidents Extended Tiles (`light` / `dark` style).
 * 3) NWS NEXRAD precipitation composite radar tiles.
 * 4) OpenSky Network ADS-B aircraft tracking feed.
 */
object MapOverlaysRepository {

    private val httpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 6L,
        readTimeoutSec = 8L
    )

    fun createNexradTileSource(): OnlineTileSourceBase {
        return object : OnlineTileSourceBase(
            "NwsNexrad",
            3,
            14,
            256,
            ".png",
            arrayOf(MapsConfig.NEXRAD_TILE_BASE_URL)
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl$zoom/$x/$y.png"
            }
        }
    }

    fun createNexradOsmdroidOverlay(context: Context): TilesOverlay {
        val provider = MapTileCacheManager.createTileProvider(
            context.applicationContext,
            createNexradTileSource()
        )
        return TilesOverlay(provider, context.applicationContext).apply {
            loadingBackgroundColor = Color.TRANSPARENT
            loadingLineColor = Color.TRANSPARENT
            val matrix = ColorMatrix().apply {
                setScale(1f, 1f, 1f, 0.58f)
            }
            setColorFilter(ColorMatrixColorFilter(matrix))
        }
    }

    /**
     * TomTom Orbis Traffic Flow Extended Tiles (API v2) matched to active Day/Night style.
     * Resolves the runtime TomTom key dynamically on each tile request unless an explicit test key
     * override is supplied, and returns an empty URL during 401/403 cooldown.
     */
    fun createTomTomTrafficTileSource(apiKey: String? = null, isDark: Boolean = true): OnlineTileSourceBase {
        val pinnedKey = MapsConfig.sanitizeApiKey(apiKey)?.takeIf { it != MapsConfig.tomTomApiKey() }
        val style = if (isDark) "dark" else "light"
        return object : OnlineTileSourceBase(
            if (isDark) "TomTomOrbisTrafficFlowDark" else "TomTomOrbisTrafficFlowLight",
            5,
            20,
            256,
            ".png",
            arrayOf(MapsConfig.TOMTOM_ORBIS_TRAFFIC_FLOW_TILE_BASE_URL)
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val activeKey = if (pinnedKey != null) {
                    pinnedKey
                } else {
                    if (MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.TRAFFIC)) return ""
                    MapsConfig.tomTomApiKey() ?: return ""
                }
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl/$zoom/$x/$y?apiVersion=2&key=$activeKey&style=$style"
            }
        }
    }

    fun createTomTomTrafficOsmdroidOverlay(
        context: Context,
        apiKey: String? = null,
        isDark: Boolean = true
    ): TilesOverlay {
        val provider = MapTileCacheManager.createTileProvider(
            context.applicationContext,
            createTomTomTrafficTileSource(apiKey, isDark)
        )
        return TilesOverlay(provider, context.applicationContext).apply {
            loadingBackgroundColor = Color.TRANSPARENT
            loadingLineColor = Color.TRANSPARENT
        }
    }

    /**
     * TomTom Orbis Traffic Incidents Extended Tiles (API v1) rendering live crashes, closures,
     * roadworks, and congestion icons matched to active Day/Night style.
     */
    fun createTomTomIncidentsTileSource(apiKey: String? = null, isDark: Boolean = true): OnlineTileSourceBase {
        val pinnedKey = MapsConfig.sanitizeApiKey(apiKey)?.takeIf { it != MapsConfig.tomTomApiKey() }
        val style = if (isDark) "dark" else "light"
        return object : OnlineTileSourceBase(
            if (isDark) "TomTomOrbisIncidentsDark" else "TomTomOrbisIncidentsLight",
            6,
            20,
            256,
            ".png",
            arrayOf(MapsConfig.TOMTOM_ORBIS_TRAFFIC_INCIDENTS_TILE_BASE_URL)
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val activeKey = if (pinnedKey != null) {
                    pinnedKey
                } else {
                    if (MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.TRAFFIC)) return ""
                    MapsConfig.tomTomApiKey() ?: return ""
                }
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl/$zoom/$x/$y.png?apiVersion=1&key=$activeKey&style=$style"
            }
        }
    }

    fun createTomTomIncidentsOsmdroidOverlay(
        context: Context,
        apiKey: String? = null,
        isDark: Boolean = true
    ): TilesOverlay {
        val provider = MapTileCacheManager.createTileProvider(
            context.applicationContext,
            createTomTomIncidentsTileSource(apiKey, isDark)
        )
        return TilesOverlay(provider, context.applicationContext).apply {
            loadingBackgroundColor = Color.TRANSPARENT
            loadingLineColor = Color.TRANSPARENT
        }
    }

    private val orbitTracker = AircraftOrbitTracker()

    fun resetOrbitTrackerForTest() {
        orbitTracker.clear()
    }

    suspend fun fetchNearbyAircraft(
        location: Location,
        radiusMiles: Double = 25.0
    ): List<AircraftTarget> = withContext(Dispatchers.IO) {
        // 1. Primary ADS-B feed: airplanes.live v2 /point/{lat}/{lon}/{radiusNm} (includes dbFlags, reg, type)
        val radiusNm = (radiusMiles * 0.868976).roundToInt().coerceIn(5, 100)
        val airplanesUrl = String.format(
            Locale.US,
            "https://api.airplanes.live/v2/point/%.4f/%.4f/%d",
            location.latitude,
            location.longitude,
            radiusNm
        )
        val airplanesReq = Request.Builder()
            .url(airplanesUrl)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .build()

        val primaryRaw = runCatching {
            httpClient.newCall(airplanesReq).execute().use { resp ->
                if (!resp.isSuccessful) emptyList()
                else parseAirplanesLiveJson(resp.body?.string().orEmpty())
            }
        }.getOrDefault(emptyList())

        val rawTargets = if (primaryRaw.isNotEmpty()) {
            primaryRaw
        } else {
            fetchOpenSkyAircraft(location, radiusMiles)
        }

        orbitTracker.enrichAndEvaluate(rawTargets)
    }

    private fun fetchOpenSkyAircraft(
        location: Location,
        radiusMiles: Double
    ): List<AircraftTarget> {
        val meters = radiusMiles * 1609.344
        val latDelta = meters / 111_132.0
        val lngDelta = meters / (111_412.84 * cos(Math.toRadians(location.latitude)).coerceAtLeast(0.1))

        val laMin = (location.latitude - latDelta).coerceIn(-89.0, 89.0)
        val laMax = (location.latitude + latDelta).coerceIn(-89.0, 89.0)
        val loMin = location.longitude - lngDelta
        val loMax = location.longitude + lngDelta

        val url = String.format(
            Locale.US,
            "https://opensky-network.org/api/states/all?lamin=%.4f&lomin=%.4f&lamax=%.4f&lomax=%.4f",
            laMin,
            loMin,
            laMax,
            loMax
        )
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string().orEmpty()
                parseOpenSkyStates(body)
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseAirplanesLiveJson(rawJson: String): List<AircraftTarget> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val ac = root.optJSONArray("ac") ?: return emptyList()
            buildList {
                for (i in 0 until ac.length()) {
                    val obj = ac.optJSONObject(i) ?: continue
                    val hex = obj.optString("hex", "").trim().ifBlank { continue }
                    val lat = obj.optDouble("lat", Double.NaN)
                    val lng = obj.optDouble("lon", Double.NaN)
                    if (lat.isNaN() || lng.isNaN()) continue
                    val altRaw = obj.opt("alt_baro")
                    if (altRaw is String && altRaw.equals("ground", ignoreCase = true)) continue
                    val altFeet = when (altRaw) {
                        is Number -> altRaw.toInt()
                        is String -> altRaw.toIntOrNull() ?: 0
                        else -> obj.optInt("alt_geom", 0)
                    }
                    val speedKnots = obj.optDouble("gs", 0.0).roundToInt().coerceAtLeast(0)
                    val trackDeg = obj.optDouble("track", 0.0)
                    val reg = obj.optString("r", "").trim()
                    val type = obj.optString("t", "").trim()
                    val callsign = obj.optString("flight", "").trim()
                        .ifBlank { reg }
                        .ifBlank { hex.uppercase(Locale.US) }
                    val dbFlags = obj.optInt("dbFlags", 0)

                    add(
                        AircraftTarget(
                            icao24 = hex.lowercase(Locale.US),
                            callsign = callsign,
                            lat = lat,
                            lng = lng,
                            altitudeFeet = altFeet,
                            speedKnots = speedKnots,
                            headingDeg = trackDeg,
                            registration = reg,
                            aircraftType = type,
                            dbFlags = dbFlags,
                            feedSource = "airplanes.live"
                        )
                    )
                }
            }.take(35)
        }.getOrDefault(emptyList())
    }

    internal fun parseOpenSkyStates(rawJson: String): List<AircraftTarget> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val states = root.optJSONArray("states") ?: return emptyList()
            buildList {
                for (i in 0 until states.length()) {
                    val row = states.optJSONArray(i) ?: continue
                    val icao = row.optString(0, "").ifBlank { continue }
                    val callsign = row.optString(1, "").trim().ifBlank { icao.uppercase() }
                    val lng = row.optDouble(5, Double.NaN)
                    val lat = row.optDouble(6, Double.NaN)
                    if (lat.isNaN() || lng.isNaN()) continue
                    val altMeters = row.optDouble(7, row.optDouble(13, Double.NaN))
                    val onGround = row.optBoolean(8, false)
                    if (onGround) continue
                    val velocityMps = row.optDouble(9, 0.0)
                    val trackDeg = row.optDouble(10, 0.0)

                    val altFeet = if (altMeters.isNaN()) 0 else (altMeters * 3.28084).roundToInt()
                    val speedKnots = (velocityMps * 1.94384).roundToInt().coerceAtLeast(0)
                    val likelyOrbit = altFeet in 400..6_500 && speedKnots in 35..145

                    add(
                        AircraftTarget(
                            icao24 = icao,
                            callsign = callsign,
                            lat = lat,
                            lng = lng,
                            altitudeFeet = altFeet,
                            speedKnots = speedKnots,
                            headingDeg = trackDeg,
                            isLikelyLawEnforcementOrbit = likelyOrbit,
                            feedSource = "OpenSky"
                        )
                    )
                }
            }.take(30)
        }.getOrDefault(emptyList())
    }
}
