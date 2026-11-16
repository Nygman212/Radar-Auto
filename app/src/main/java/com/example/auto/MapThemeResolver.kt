package com.example.auto

import com.example.state.MapStyleMode
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.XYTileSource
import java.time.LocalTime

/**
 * Resolves whether the map should render in dark (night) or light (day) style
 * based on user preference, vehicle headlight / CarContext dark mode signal, and time of day,
 * and builds zero-API-key OpenStreetMap / CartoDB tile sources for osmdroid.
 */
object MapThemeResolver {

    data class MapThemeDecision(
        val isDark: Boolean,
        val reason: String
    )

    fun resolve(
        mode: MapStyleMode,
        carHeadlightsDarkMode: Boolean,
        hourOfDay: Int = LocalTime.now().hour
    ): MapThemeDecision {
        return when (mode) {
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

    fun isNightHour(hourOfDay: Int): Boolean {
        val normalized = ((hourOfDay % 24) + 24) % 24
        return normalized >= 19 || normalized < 6
    }

    fun osmTileSource(isDark: Boolean): OnlineTileSourceBase {
        return if (isDark) darkTileSource() else lightTileSource()
    }

    /**
     * Obsidian dark cockpit tiles via CartoDB DarkMatter (no API key required).
     */
    fun darkTileSource(): OnlineTileSourceBase = XYTileSource(
        "CartoDarkMatter",
        2,
        19,
        256,
        ".png",
        arrayOf(
            "https://a.basemaps.cartocdn.com/dark_all/",
            "https://b.basemaps.cartocdn.com/dark_all/",
            "https://c.basemaps.cartocdn.com/dark_all/",
            "https://d.basemaps.cartocdn.com/dark_all/"
        ),
        "© OpenStreetMap contributors © CARTO"
    )

    /**
     * Crisp daylight road map tiles via CartoDB Voyager (no API key required).
     */
    fun lightTileSource(): OnlineTileSourceBase = XYTileSource(
        "CartoVoyager",
        2,
        19,
        256,
        ".png",
        arrayOf(
            "https://a.basemaps.cartocdn.com/rastertiles/voyager/",
            "https://b.basemaps.cartocdn.com/rastertiles/voyager/",
            "https://c.basemaps.cartocdn.com/rastertiles/voyager/",
            "https://d.basemaps.cartocdn.com/rastertiles/voyager/"
        ),
        "© OpenStreetMap contributors © CARTO"
    )
}
