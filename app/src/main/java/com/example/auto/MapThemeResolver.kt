package com.example.auto

import android.util.Log
import com.example.service.MapsConfig
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.XYTileSource
import java.time.LocalTime
import java.util.concurrent.TimeUnit

enum class OpenMapsTileProvider(val label: String) {
    CARTO_PUBLIC("CARTO Public"),
    MAPTILER("MapTiler"),
    STADIA("Stadia Maps"),
    GEOAPIFY("Geoapify"),
    THUNDERFOREST("Thunderforest"),
    CARTO_KEYED("CARTO Keyed"),
    OSM_MAPNIK("OpenStreetMap Standard")
}

/**
 * Resolves dark/light map style and builds OpenMaps (osmdroid) tile sources across multiple
 * selectable visual themes (`MapViewTheme`). Integrates `OPEN_MAPS_KEY` (via Secrets / BuildConfig)
 * with zero-key public CARTO, OpenStreetMap, OpenTopoMap, and CyclOSM/Transit tile servers.
 */
object MapThemeResolver {

    data class MapThemeDecision(
        val isDark: Boolean,
        val reason: String
    )

    data class TileStackSpec(
        val baseTileSource: OnlineTileSourceBase,
        val overlayTileSource: OnlineTileSourceBase? = null,
        val invertBaseColors: Boolean = false
    )

    private val _activeTileProvider = MutableStateFlow(OpenMapsTileProvider.CARTO_PUBLIC)
    val activeTileProvider: StateFlow<OpenMapsTileProvider> = _activeTileProvider.asStateFlow()

    @Volatile
    private var lastProbedKey: String? = null

    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun resolve(
        mode: MapStyleMode,
        carHeadlightsDarkMode: Boolean,
        viewTheme: MapViewTheme = MapViewTheme.AUTO_ADAPTIVE,
        hourOfDay: Int = LocalTime.now().hour
    ): MapThemeDecision {
        return when (viewTheme) {
            MapViewTheme.STEALTH_DARK -> MapThemeDecision(isDark = true, reason = "Stealth Dark theme")
            MapViewTheme.DAYLIGHT_CRISP -> MapThemeDecision(isDark = false, reason = "Daylight Crisp theme")
            else -> when (mode) {
                MapStyleMode.DARK -> MapThemeDecision(isDark = true, reason = "Forced Dark")
                MapStyleMode.LIGHT -> MapThemeDecision(isDark = false, reason = "Forced Light")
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

    fun isNightHour(hourOfDay: Int): Boolean {
        val normalized = ((hourOfDay % 24) + 24) % 24
        return normalized >= 19 || normalized < 6
    }

    fun resolveTileStack(
        isDark: Boolean,
        viewTheme: MapViewTheme = MapViewTheme.AUTO_ADAPTIVE
    ): TileStackSpec {
        val provider = _activeTileProvider.value
        val base = osmTileSource(isDark = isDark, viewTheme = viewTheme)
        val overlay = when (viewTheme) {
            MapViewTheme.SATELLITE -> satelliteLabelsOverlayTileSource()
            else -> null
        }
        val invert = shouldInvertColorsInDarkMode(provider, isDark, viewTheme)
        return TileStackSpec(
            baseTileSource = base,
            overlayTileSource = overlay,
            invertBaseColors = invert
        )
    }

    fun osmTileSource(
        isDark: Boolean,
        viewTheme: MapViewTheme = MapViewTheme.AUTO_ADAPTIVE
    ): OnlineTileSourceBase {
        val key = MapsConfig.openMapsApiKey()
        val provider = _activeTileProvider.value
        return when (viewTheme) {
            MapViewTheme.AUTO_ADAPTIVE -> tileSourceForProvider(provider, isDark = isDark, apiKey = key)
            MapViewTheme.STEALTH_DARK -> tileSourceForProvider(provider, isDark = true, apiKey = key)
            MapViewTheme.DAYLIGHT_CRISP -> tileSourceForProvider(provider, isDark = false, apiKey = key)
            MapViewTheme.STANDARD_STREET -> osmStandardTileSource()
            MapViewTheme.SATELLITE -> satelliteImageryTileSource(provider = provider, apiKey = key)
            MapViewTheme.TOPO_TERRAIN -> topoTileSource(provider = provider, apiKey = key)
            MapViewTheme.HIGHWAY_TRANSIT -> highwayTransitTileSource(provider = provider, isDark = isDark, apiKey = key)
        }
    }

    fun shouldInvertColorsInDarkMode(
        provider: OpenMapsTileProvider,
        isDark: Boolean,
        viewTheme: MapViewTheme = MapViewTheme.AUTO_ADAPTIVE
    ): Boolean {
        return when (viewTheme) {
            MapViewTheme.STANDARD_STREET -> isDark
            MapViewTheme.SATELLITE,
            MapViewTheme.TOPO_TERRAIN,
            MapViewTheme.HIGHWAY_TRANSIT,
            MapViewTheme.DAYLIGHT_CRISP,
            MapViewTheme.STEALTH_DARK -> false
            MapViewTheme.AUTO_ADAPTIVE -> isDark && provider == OpenMapsTileProvider.OSM_MAPNIK
        }
    }

    internal fun setActiveTileProviderForTest(provider: OpenMapsTileProvider) {
        _activeTileProvider.value = provider
    }

    fun tileSourceForProvider(
        provider: OpenMapsTileProvider,
        isDark: Boolean,
        apiKey: String? = MapsConfig.openMapsApiKey()
    ): OnlineTileSourceBase {
        val cleanKey = MapsConfig.sanitizeApiKey(apiKey)
        if (cleanKey == null) {
            return when (provider) {
                OpenMapsTileProvider.OSM_MAPNIK -> osmStandardTileSource()
                else -> if (isDark) darkTileSource() else lightTileSource()
            }
        }

        return when (provider) {
            OpenMapsTileProvider.MAPTILER -> XYTileSource(
                if (isDark) "MapTilerDark" else "MapTilerStreets",
                1,
                19,
                256,
                ".png?key=$cleanKey",
                arrayOf(
                    if (isDark) "https://api.maptiler.com/maps/streets-v2-dark/256/"
                    else "https://api.maptiler.com/maps/streets-v2/256/"
                ),
                "© MapTiler © OpenStreetMap contributors"
            )

            OpenMapsTileProvider.STADIA -> XYTileSource(
                if (isDark) "StadiaSmoothDark" else "StadiaOsmBright",
                1,
                19,
                256,
                ".png?api_key=$cleanKey",
                arrayOf(
                    if (isDark) "https://tiles.stadiamaps.com/tiles/alidade_smooth_dark/"
                    else "https://tiles.stadiamaps.com/tiles/osm_bright/"
                ),
                "© Stadia Maps © OpenStreetMap contributors"
            )

            OpenMapsTileProvider.GEOAPIFY -> XYTileSource(
                if (isDark) "GeoapifyDarkMatter" else "GeoapifyOsmBright",
                1,
                19,
                256,
                ".png?apiKey=$cleanKey",
                arrayOf(
                    if (isDark) "https://maps.geoapify.com/v1/tile/dark-matter-purple-roads/"
                    else "https://maps.geoapify.com/v1/tile/osm-bright/"
                ),
                "© Geoapify © OpenStreetMap contributors"
            )

            OpenMapsTileProvider.THUNDERFOREST -> XYTileSource(
                if (isDark) "ThunderforestDark" else "ThunderforestAtlas",
                1,
                19,
                256,
                ".png?apikey=$cleanKey",
                arrayOf(
                    if (isDark) "https://tile.thunderforest.com/transport-dark/"
                    else "https://tile.thunderforest.com/atlas/"
                ),
                "© Thunderforest © OpenStreetMap contributors"
            )

            OpenMapsTileProvider.CARTO_KEYED -> XYTileSource(
                if (isDark) "CartoDarkMatterKeyed" else "CartoVoyagerKeyed",
                2,
                19,
                256,
                ".png?key=$cleanKey",
                if (isDark) CARTO_DARK_BASE_URLS else CARTO_LIGHT_BASE_URLS,
                "© OpenStreetMap contributors © CARTO"
            )

            OpenMapsTileProvider.OSM_MAPNIK -> osmStandardTileSource()
            OpenMapsTileProvider.CARTO_PUBLIC -> if (isDark) darkTileSource() else lightTileSource()
        }
    }

    /**
     * Probes tile backends concurrently to automatically select whichever OpenMaps provider
     * accepts the configured `OPEN_MAPS_KEY` (falling back to healthy public CARTO or OSM tiles).
     */
    suspend fun probeAndSelectBestTileProviderAsync(
        apiKey: String? = MapsConfig.openMapsApiKey(),
        force: Boolean = false
    ): OpenMapsTileProvider = withContext(Dispatchers.IO) {
        val cleanKey = MapsConfig.sanitizeApiKey(apiKey)
        if (!force && lastProbedKey == cleanKey && _activeTileProvider.value != OpenMapsTileProvider.CARTO_PUBLIC) {
            return@withContext _activeTileProvider.value
        }

        val keyedCandidates = if (cleanKey != null) {
            listOf(
                OpenMapsTileProvider.MAPTILER,
                OpenMapsTileProvider.STADIA,
                OpenMapsTileProvider.GEOAPIFY,
                OpenMapsTileProvider.THUNDERFOREST,
                OpenMapsTileProvider.CARTO_KEYED
            )
        } else {
            emptyList()
        }

        val orderedCandidates = keyedCandidates + listOf(
            OpenMapsTileProvider.CARTO_PUBLIC,
            OpenMapsTileProvider.OSM_MAPNIK
        )

        val results: List<Pair<OpenMapsTileProvider, Boolean>> = coroutineScope {
            orderedCandidates.map { provider ->
                async {
                    val source = tileSourceForProvider(provider, isDark = true, apiKey = cleanKey)
                    val sampleUrl = probeSampleUrl(source)
                    provider to checkTileUrlHealthy(sampleUrl)
                }
            }.awaitAll()
        }

        val selected = results.firstOrNull { it.second }?.first ?: OpenMapsTileProvider.CARTO_PUBLIC
        lastProbedKey = cleanKey
        if (_activeTileProvider.value != selected) {
            _activeTileProvider.value = selected
        }
        val keyStatus = if (cleanKey != null) "OPEN_MAPS_KEY detected" else "zero-key mode"
        RadarAppState.appendLog("OPENMAPS", "Tile backend active: ${selected.label} ($keyStatus)")
        selected
    }

    internal fun probeSampleUrl(source: OnlineTileSourceBase): String {
        return source.getTileURLString(org.osmdroid.util.MapTileIndex.getTileIndex(2, 1, 1))
    }

    private fun checkTileUrlHealthy(url: String): Boolean {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", MapsConfig.USER_AGENT)
                .header("Accept", "image/png,image/*,*/*")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val ok = resp.isSuccessful && (contentType.isBlank() || contentType.startsWith("image/"))
                if (!ok) {
                    Log.d("MapThemeResolver", "Tile probe $url -> HTTP ${resp.code} ($contentType)")
                }
                ok
            }
        }.getOrDefault(false)
    }

    /**
     * Obsidian dark cockpit tiles via CartoDB DarkMatter (public fallback).
     */
    fun darkTileSource(): OnlineTileSourceBase = XYTileSource(
        "CartoDarkMatter",
        2,
        19,
        256,
        ".png",
        CARTO_DARK_BASE_URLS,
        "© OpenStreetMap contributors © CARTO"
    )

    /**
     * Crisp daylight road map tiles via CartoDB Voyager (public fallback).
     */
    fun lightTileSource(): OnlineTileSourceBase = XYTileSource(
        "CartoVoyager",
        2,
        19,
        256,
        ".png",
        CARTO_LIGHT_BASE_URLS,
        "© OpenStreetMap contributors © CARTO"
    )

    fun osmStandardTileSource(): OnlineTileSourceBase = XYTileSource(
        "OsmStandardMapnik",
        1,
        19,
        256,
        ".png",
        arrayOf("https://tile.openstreetmap.org/"),
        "© OpenStreetMap contributors"
    )

    fun topoTileSource(
        provider: OpenMapsTileProvider = _activeTileProvider.value,
        apiKey: String? = MapsConfig.openMapsApiKey()
    ): OnlineTileSourceBase {
        val cleanKey = MapsConfig.sanitizeApiKey(apiKey)
        if (cleanKey != null) {
            when (provider) {
                OpenMapsTileProvider.MAPTILER -> return XYTileSource(
                    "MapTilerOutdoor",
                    1,
                    19,
                    256,
                    ".png?key=$cleanKey",
                    arrayOf("https://api.maptiler.com/maps/outdoor-v2/256/"),
                    "© MapTiler © OpenStreetMap contributors"
                )
                OpenMapsTileProvider.STADIA -> return XYTileSource(
                    "StadiaOutdoors",
                    1,
                    19,
                    256,
                    ".png?api_key=$cleanKey",
                    arrayOf("https://tiles.stadiamaps.com/tiles/outdoors/"),
                    "© Stadia Maps © OpenStreetMap contributors"
                )
                OpenMapsTileProvider.THUNDERFOREST -> return XYTileSource(
                    "ThunderforestOutdoors",
                    1,
                    19,
                    256,
                    ".png?apikey=$cleanKey",
                    arrayOf("https://tile.thunderforest.com/outdoors/"),
                    "© Thunderforest © OpenStreetMap contributors"
                )
                else -> Unit
            }
        }
        return XYTileSource(
            "OpenTopoMap",
            1,
            17,
            256,
            ".png",
            arrayOf(
                "https://a.tile.opentopomap.org/",
                "https://b.tile.opentopomap.org/",
                "https://c.tile.opentopomap.org/"
            ),
            "© OpenTopoMap © OpenStreetMap contributors"
        )
    }

    fun highwayTransitTileSource(
        provider: OpenMapsTileProvider = _activeTileProvider.value,
        isDark: Boolean = false,
        apiKey: String? = MapsConfig.openMapsApiKey()
    ): OnlineTileSourceBase {
        val cleanKey = MapsConfig.sanitizeApiKey(apiKey)
        if (cleanKey != null && provider == OpenMapsTileProvider.THUNDERFOREST) {
            return XYTileSource(
                if (isDark) "ThunderforestTransportDark" else "ThunderforestTransport",
                1,
                19,
                256,
                ".png?apikey=$cleanKey",
                arrayOf(
                    if (isDark) "https://tile.thunderforest.com/transport-dark/"
                    else "https://tile.thunderforest.com/transport/"
                ),
                "© Thunderforest © OpenStreetMap contributors"
            )
        }
        return XYTileSource(
            "MemoMapsTransit",
            1,
            18,
            256,
            ".png",
            arrayOf("https://tileserver.memomaps.de/tilegen/"),
            "© MEMOMaps © OpenStreetMap contributors"
        )
    }

    fun satelliteImageryTileSource(
        provider: OpenMapsTileProvider = _activeTileProvider.value,
        apiKey: String? = MapsConfig.openMapsApiKey()
    ): OnlineTileSourceBase {
        val cleanKey = MapsConfig.sanitizeApiKey(apiKey)
        if (cleanKey != null && provider == OpenMapsTileProvider.MAPTILER) {
            return XYTileSource(
                "MapTilerSatellite",
                1,
                19,
                256,
                ".jpg?key=$cleanKey",
                arrayOf("https://api.maptiler.com/maps/satellite/256/"),
                "© MapTiler © OpenStreetMap contributors"
            )
        }
        return object : OnlineTileSourceBase(
            "EsriWorldImagery",
            1,
            19,
            256,
            ".jpg",
            arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"),
            "© Esri, Maxar, Earthstar Geographics"
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = org.osmdroid.util.MapTileIndex.getZoom(pMapTileIndex)
                val x = org.osmdroid.util.MapTileIndex.getX(pMapTileIndex)
                val y = org.osmdroid.util.MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl$z/$y/$x"
            }
        }
    }

    fun satelliteLabelsOverlayTileSource(): OnlineTileSourceBase = XYTileSource(
        "CartoLabelsOverlay",
        2,
        19,
        256,
        ".png",
        CARTO_DARK_LABELS_BASE_URLS,
        "© OpenStreetMap contributors © CARTO"
    )

    private val CARTO_DARK_BASE_URLS = arrayOf(
        "https://a.basemaps.cartocdn.com/dark_all/",
        "https://b.basemaps.cartocdn.com/dark_all/",
        "https://c.basemaps.cartocdn.com/dark_all/",
        "https://d.basemaps.cartocdn.com/dark_all/"
    )

    private val CARTO_DARK_LABELS_BASE_URLS = arrayOf(
        "https://a.basemaps.cartocdn.com/dark_only_labels/",
        "https://b.basemaps.cartocdn.com/dark_only_labels/",
        "https://c.basemaps.cartocdn.com/dark_only_labels/",
        "https://d.basemaps.cartocdn.com/dark_only_labels/"
    )

    private val CARTO_LIGHT_BASE_URLS = arrayOf(
        "https://a.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://b.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://c.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://d.basemaps.cartocdn.com/rastertiles/voyager/"
    )
}
