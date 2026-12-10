package com.example.auto

import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import com.example.service.MapTileCacheManager
import com.example.service.MapTileCachePolicy
import com.example.service.MapsConfig
import com.example.service.TomTomEndpointFamily
import com.example.state.AppThemeMode
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.MapTileIndex
import java.time.LocalTime

/**
 * Dynamic TomTom Map Display tile resolver powering all four driving map styles:
 * - Auto (TomTom Day / Night via vehicle headlights & local time)
 * - TomTom Night (`basic/night`)
 * - TomTom Day (`basic/main`)
 * - Satellite Hybrid (TomTom `sat/main` imagery + upright vector road & shield labels)
 *
 * Tile source names (`TomTomBasicNight`, `TomTomBasicMain`, `TomTomSatelliteMain`,
 * `TomTomHybridNight`, `TomTomHybridMain`) are strictly preserved across key changes so all
 * already-cached tiles on disk remain intact and immediately readable.
 *
 * When no TomTom API key is configured at startup:
 * - Runtime map surfaces keep existing cached TomTom tiles readable in zero-network mode if cached
 *   tiles exist, or fall back cleanly to OpenStreetMap standard tiles without HTTP 401/403 loops.
 * - Callers using the default `preferCachedTilesWhenKeyMissing = false` receive the zero-network
 *   `TomTomKeyRequiredGrid` canvas.
 */
object MapThemeResolver {

    data class MapThemeDecision(
        val isDark: Boolean,
        val reason: String
    )

    data class TileStackSpec(
        val baseTileSource: OnlineTileSourceBase,
        val overlayTileSource: OnlineTileSourceBase? = null,
        val invertBaseColors: Boolean = false,
        val requiresTomTomKey: Boolean = false,
        val useUprightVectorLabels: Boolean = false,
        val vectorLabelApiKey: String? = null
    )

    fun resolveEffectiveDarkMode(
        appThemeMode: AppThemeMode,
        hostIsDark: Boolean
    ): Boolean = when (appThemeMode) {
        AppThemeMode.DAY -> false
        AppThemeMode.NIGHT -> true
        AppThemeMode.SYSTEM -> hostIsDark
    }

    fun resolve(
        mode: MapStyleMode,
        carHeadlightsDarkMode: Boolean,
        viewTheme: MapViewTheme = MapViewTheme.AUTO_ADAPTIVE,
        hourOfDay: Int = LocalTime.now().hour,
        appThemeMode: AppThemeMode = AppThemeMode.SYSTEM
    ): MapThemeDecision {
        return when (viewTheme) {
            MapViewTheme.STEALTH_DARK -> MapThemeDecision(isDark = true, reason = "TomTom Night")
            MapViewTheme.DAYLIGHT_CRISP -> MapThemeDecision(isDark = false, reason = "TomTom Day")
            else -> when (appThemeMode) {
                AppThemeMode.NIGHT -> MapThemeDecision(isDark = true, reason = "App Night Theme")
                AppThemeMode.DAY -> MapThemeDecision(isDark = false, reason = "App Day Theme")
                AppThemeMode.SYSTEM -> when (mode) {
                    MapStyleMode.DARK -> MapThemeDecision(isDark = true, reason = "Forced Night")
                    MapStyleMode.LIGHT -> MapThemeDecision(isDark = false, reason = "Forced Day")
                    MapStyleMode.AUTO -> {
                        if (carHeadlightsDarkMode) {
                            MapThemeDecision(isDark = true, reason = "Headlights / Car Dark Mode")
                        } else if (isNightHour(hourOfDay)) {
                            MapThemeDecision(isDark = true, reason = "Night Hours")
                        } else {
                            MapThemeDecision(isDark = false, reason = "Daytime")
                        }
                    }
                }
            }
        }
    }

    fun isNightHour(hourOfDay: Int): Boolean {
        val normalized = ((hourOfDay % 24) + 24) % 24
        return normalized >= 19 || normalized < 6
    }

    fun resolveTileStack(
        isDark: Boolean,
        viewTheme: MapViewTheme = MapViewTheme.AUTO_ADAPTIVE,
        tomTomApiKeyOverride: String? = MapsConfig.tomTomApiKey(),
        preferCachedTilesWhenKeyMissing: Boolean = false
    ): TileStackSpec {
        val tomTomKey = MapsConfig.sanitizeApiKey(tomTomApiKeyOverride)
        if (tomTomKey == null) {
            if (preferCachedTilesWhenKeyMissing) {
                if (MapTileCacheManager.hasCachedStaticTiles()) {
                    // Keep exact TomTom tile source name in read-only cache mode (URL returns "")
                    // so all previously cached TomTom tiles remain readable without 401/403 traffic.
                    val readOnlySource = when (viewTheme) {
                        MapViewTheme.AUTO_ADAPTIVE -> tomTomBasicTileSource(isDark = isDark, apiKey = null, readOnlyCacheOnly = true)
                        MapViewTheme.STEALTH_DARK -> tomTomBasicTileSource(isDark = true, apiKey = null, readOnlyCacheOnly = true)
                        MapViewTheme.DAYLIGHT_CRISP -> tomTomBasicTileSource(isDark = false, apiKey = null, readOnlyCacheOnly = true)
                        MapViewTheme.SATELLITE -> tomTomSatelliteTileSource(apiKey = null, readOnlyCacheOnly = true)
                    }
                    return TileStackSpec(
                        baseTileSource = readOnlySource,
                        overlayTileSource = null,
                        invertBaseColors = false,
                        requiresTomTomKey = true
                    )
                }
                val effectiveDark = when (viewTheme) {
                    MapViewTheme.STEALTH_DARK -> true
                    MapViewTheme.DAYLIGHT_CRISP -> false
                    else -> isDark
                }
                val keylessFallback = if (viewTheme == MapViewTheme.SATELLITE) {
                    esriWorldImageryFallbackTileSource()
                } else {
                    osmFallbackTileSource(isDark = effectiveDark)
                }
                return TileStackSpec(
                    baseTileSource = keylessFallback,
                    overlayTileSource = null,
                    invertBaseColors = effectiveDark && viewTheme != MapViewTheme.SATELLITE,
                    requiresTomTomKey = true
                )
            }
            return TileStackSpec(
                baseTileSource = darkCockpitGridTileSource(),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = true
            )
        }

        // Only pin an explicit test override when it differs from the live runtime key;
        // normal runtime tile sources resolve MapsConfig.tomTomApiKey() dynamically on each request.
        val pinnedOverride = tomTomKey.takeIf { it != MapsConfig.tomTomApiKey() }

        return when (viewTheme) {
            MapViewTheme.AUTO_ADAPTIVE -> TileStackSpec(
                baseTileSource = tomTomBasicTileSource(isDark = isDark, apiKey = pinnedOverride),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = false
            )
            MapViewTheme.STEALTH_DARK -> TileStackSpec(
                baseTileSource = tomTomBasicTileSource(isDark = true, apiKey = pinnedOverride),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = false
            )
            MapViewTheme.DAYLIGHT_CRISP -> TileStackSpec(
                baseTileSource = tomTomBasicTileSource(isDark = false, apiKey = pinnedOverride),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = false
            )
            MapViewTheme.SATELLITE -> TileStackSpec(
                baseTileSource = tomTomSatelliteTileSource(apiKey = pinnedOverride),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = false,
                useUprightVectorLabels = true,
                vectorLabelApiKey = pinnedOverride
            )
        }
    }

    /**
     * Native TomTom tiles render Day, Night, and Satellite styles with zero color-matrix hacks.
     * When running in zero-key OpenStreetMap dark fallback mode (`invertBaseColors = true`),
     * applies a clean dark cockpit inversion filter.
     */
    fun colorFilterForTileStack(
        stack: TileStackSpec,
        isDark: Boolean
    ): ColorFilter? {
        if (!stack.invertBaseColors || !isDark) return null
        val matrix = ColorMatrix(
            floatArrayOf(
                -0.88f, 0f, 0f, 0f, 232f,
                0f, -0.88f, 0f, 0f, 236f,
                0f, 0f, -0.82f, 0f, 242f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        return ColorMatrixColorFilter(matrix)
    }

    fun loadingBackgroundArgb(isDark: Boolean): Int {
        return if (isDark) Color.rgb(8, 12, 20) else Color.rgb(226, 232, 240)
    }

    fun loadingGridLineArgb(isDark: Boolean): Int {
        return if (isDark) Color.rgb(20, 32, 52) else Color.rgb(203, 213, 225)
    }

    fun tomTomBasicTileSource(
        isDark: Boolean,
        apiKey: String? = null,
        readOnlyCacheOnly: Boolean = false
    ): OnlineTileSourceBase {
        val style = if (isDark) "night" else "main"
        val sourceName = if (isDark) "TomTomBasicNight" else "TomTomBasicMain"
        val pinnedKey = apiKey?.takeIf { it.isNotBlank() && it != "local_cache_lookup" }
        val localLookupOnly = readOnlyCacheOnly || apiKey == "local_cache_lookup"
        return object : OnlineTileSourceBase(
            sourceName,
            1,
            20,
            256,
            ".png",
            arrayOf("${MapsConfig.TOMTOM_MAP_TILE_BASE_URL}/basic/$style/"),
            "© TomTom"
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                if (localLookupOnly) return ""
                val activeKey = if (pinnedKey != null) {
                    pinnedKey
                } else {
                    if (MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.TILES)) return ""
                    MapsConfig.tomTomApiKey() ?: return ""
                }
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "${baseUrl}$zoom/$x/$y.png?key=$activeKey"
            }
        }
    }

    fun tomTomSatelliteTileSource(
        apiKey: String? = null,
        readOnlyCacheOnly: Boolean = false
    ): OnlineTileSourceBase {
        val pinnedKey = apiKey?.takeIf { it.isNotBlank() && it != "local_cache_lookup" }
        val localLookupOnly = readOnlyCacheOnly || apiKey == "local_cache_lookup"
        return object : OnlineTileSourceBase(
            "TomTomSatelliteMain",
            1,
            19,
            256,
            ".jpg",
            arrayOf("${MapsConfig.TOMTOM_MAP_TILE_BASE_URL}/sat/main/"),
            "© TomTom"
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                if (localLookupOnly) return ""
                val activeKey = if (pinnedKey != null) {
                    pinnedKey
                } else {
                    if (MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.TILES)) return ""
                    MapsConfig.tomTomApiKey() ?: return ""
                }
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "${baseUrl}$zoom/$x/$y.jpg?key=$activeKey"
            }
        }
    }

    fun tomTomHybridOverlayTileSource(
        isDark: Boolean,
        apiKey: String? = null,
        readOnlyCacheOnly: Boolean = false
    ): OnlineTileSourceBase {
        val style = if (isDark) "night" else "main"
        val sourceName = if (isDark) "TomTomHybridNight" else "TomTomHybridMain"
        val pinnedKey = apiKey?.takeIf { it.isNotBlank() && it != "local_cache_lookup" }
        val localLookupOnly = readOnlyCacheOnly || apiKey == "local_cache_lookup"
        return object : OnlineTileSourceBase(
            sourceName,
            1,
            20,
            256,
            ".png",
            arrayOf("${MapsConfig.TOMTOM_MAP_TILE_BASE_URL}/hybrid/$style/"),
            "© TomTom"
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                if (localLookupOnly) return ""
                val activeKey = if (pinnedKey != null) {
                    pinnedKey
                } else {
                    if (MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.TILES)) return ""
                    MapsConfig.tomTomApiKey() ?: return ""
                }
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "${baseUrl}$zoom/$x/$y.png?key=$activeKey"
            }
        }
    }

    /**
     * Clean OpenStreetMap standard raster fallback used on zero-key builds when no cached TomTom
     * tiles are present on disk yet. Namespaced by `(providerId, style, dayNightOrSatelliteMode)`
     * so TomTom cache entries and day/night OSM variants never collide or get overwritten.
     */
    fun osmFallbackTileSource(isDark: Boolean = false): OnlineTileSourceBase {
        val sourceName = MapTileCachePolicy.buildNamespacedSourceName(
            providerId = "osm",
            style = "standard",
            dayNightOrSatelliteMode = if (isDark) "night" else "day"
        )
        return object : OnlineTileSourceBase(
            sourceName,
            1,
            19,
            256,
            ".png",
            arrayOf(MapsConfig.OSM_FALLBACK_TILE_BASE_URL),
            "© OpenStreetMap contributors"
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "${baseUrl}$zoom/$x/$y.png"
            }
        }
    }

    /**
     * Keyless Esri World Imagery raster fallback for uncached Satellite/Hybrid tiles when TomTom
     * returns HTTP 401/403 or is in unauthorized cooldown. Namespaced by `(providerId, style, mode)`
     * so existing cached TomTom satellite tiles remain untouched.
     */
    fun esriWorldImageryFallbackTileSource(): OnlineTileSourceBase {
        val sourceName = MapTileCachePolicy.buildNamespacedSourceName(
            providerId = "esri",
            style = "world_imagery",
            dayNightOrSatelliteMode = "satellite"
        )
        return object : OnlineTileSourceBase(
            sourceName,
            1,
            19,
            256,
            ".jpg",
            arrayOf(MapsConfig.ESRI_WORLD_IMAGERY_TILE_BASE_URL),
            "© Esri"
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "${baseUrl}$zoom/$y/$x"
            }
        }
    }

    /**
     * Maps a primary TomTom tile source name to its keyless cache-miss fallback tile source:
     * - Satellite (`TomTomSatelliteMain`) -> Esri World Imagery (`esri_world_imagery_satellite`)
     * - Night (`TomTomBasicNight`) -> Standard OSM (`osm_standard_night`)
     * - Day (`TomTomBasicMain`) -> Standard OSM (`osm_standard_day`)
     * - Hybrid label overlays or non-TomTom sources -> `null` (never paint opaque OSM over satellite).
     */
    fun resolveKeylessFallbackTileSource(primarySourceName: String?): OnlineTileSourceBase? {
        val name = primarySourceName?.trim().orEmpty()
        if (name.isEmpty()) return null
        return when {
            name.equals("TomTomSatelliteMain", ignoreCase = true) ||
                (name.startsWith("TomTom", ignoreCase = true) && name.contains("Satellite", ignoreCase = true)) ->
                esriWorldImageryFallbackTileSource()
            name.equals("TomTomBasicNight", ignoreCase = true) ->
                osmFallbackTileSource(isDark = true)
            name.equals("TomTomBasicMain", ignoreCase = true) ->
                osmFallbackTileSource(isDark = false)
            else -> null
        }
    }

    /**
     * Returns the keyless fallback URL for an uncached TomTom tile miss (HTTP 401/403 or cooldown),
     * or `null` if the source does not have a keyless raster fallback.
     */
    fun resolveFallbackTileUrl(primarySourceName: String?, pMapTileIndex: Long): String? {
        return resolveKeylessFallbackTileSource(primarySourceName)?.getTileURLString(pMapTileIndex)
    }

    /**
     * Zero-network dark cockpit grid tile source shown when `TOMTOM_API_KEY` is unconfigured.
     */
    fun darkCockpitGridTileSource(): OnlineTileSourceBase {
        return object : OnlineTileSourceBase(
            "TomTomKeyRequiredGrid",
            1,
            20,
            256,
            ".png",
            emptyArray()
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String = ""
        }
    }
}
