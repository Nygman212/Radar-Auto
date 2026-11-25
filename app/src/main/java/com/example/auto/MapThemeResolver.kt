package com.example.auto

import android.graphics.Color
import android.graphics.ColorFilter
import com.example.service.MapsConfig
import com.example.state.AppThemeMode
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.XYTileSource
import java.time.LocalTime

/**
 * Pure TomTom Map Display tile resolver powering all four driving map styles:
 * - Auto (TomTom Day / Night via vehicle headlights & local time)
 * - TomTom Night (`basic/night`)
 * - TomTom Day (`basic/main`)
 * - Satellite Hybrid (TomTom `sat/main` imagery + TomTom `hybrid/main|night` road & label overlay)
 *
 * When `TOMTOM_API_KEY` is unconfigured, returns a zero-network obsidian cockpit canvas tile source
 * so the live GPS arrow, radar telemetry, and setup prompt remain responsive without any OpenMaps calls.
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
        tomTomApiKeyOverride: String? = MapsConfig.tomTomApiKey()
    ): TileStackSpec {
        val tomTomKey = MapsConfig.sanitizeApiKey(tomTomApiKeyOverride)
            ?: return TileStackSpec(
                baseTileSource = darkCockpitGridTileSource(),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = true
            )

        return when (viewTheme) {
            MapViewTheme.AUTO_ADAPTIVE -> TileStackSpec(
                baseTileSource = tomTomBasicTileSource(isDark = isDark, apiKey = tomTomKey),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = false
            )
            MapViewTheme.STEALTH_DARK -> TileStackSpec(
                baseTileSource = tomTomBasicTileSource(isDark = true, apiKey = tomTomKey),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = false
            )
            MapViewTheme.DAYLIGHT_CRISP -> TileStackSpec(
                baseTileSource = tomTomBasicTileSource(isDark = false, apiKey = tomTomKey),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = false
            )
            MapViewTheme.SATELLITE -> TileStackSpec(
                baseTileSource = tomTomSatelliteTileSource(apiKey = tomTomKey),
                overlayTileSource = null,
                invertBaseColors = false,
                requiresTomTomKey = false,
                useUprightVectorLabels = true,
                vectorLabelApiKey = tomTomKey
            )
        }
    }

    /**
     * TomTom tiles natively render Day, Night, and Satellite styles with zero color-matrix hacks.
     */
    fun colorFilterForTileStack(
        @Suppress("UNUSED_PARAMETER") stack: TileStackSpec,
        @Suppress("UNUSED_PARAMETER") isDark: Boolean
    ): ColorFilter? = null

    fun loadingBackgroundArgb(isDark: Boolean): Int {
        return if (isDark) Color.rgb(8, 12, 20) else Color.rgb(226, 232, 240)
    }

    fun loadingGridLineArgb(isDark: Boolean): Int {
        return if (isDark) Color.rgb(20, 32, 52) else Color.rgb(203, 213, 225)
    }

    fun tomTomBasicTileSource(isDark: Boolean, apiKey: String): OnlineTileSourceBase {
        val style = if (isDark) "night" else "main"
        return XYTileSource(
            if (isDark) "TomTomBasicNight" else "TomTomBasicMain",
            1,
            20,
            256,
            ".png?key=$apiKey",
            arrayOf("${MapsConfig.TOMTOM_MAP_TILE_BASE_URL}/basic/$style/"),
            "© TomTom"
        )
    }

    fun tomTomSatelliteTileSource(apiKey: String): OnlineTileSourceBase {
        return XYTileSource(
            "TomTomSatelliteMain",
            1,
            19,
            256,
            ".jpg?key=$apiKey",
            arrayOf("${MapsConfig.TOMTOM_MAP_TILE_BASE_URL}/sat/main/"),
            "© TomTom"
        )
    }

    fun tomTomHybridOverlayTileSource(isDark: Boolean, apiKey: String): OnlineTileSourceBase {
        val style = if (isDark) "night" else "main"
        return XYTileSource(
            if (isDark) "TomTomHybridNight" else "TomTomHybridMain",
            1,
            20,
            256,
            ".png?key=$apiKey",
            arrayOf("${MapsConfig.TOMTOM_MAP_TILE_BASE_URL}/hybrid/$style/"),
            "© TomTom"
        )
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
