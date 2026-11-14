package com.example.auto

import com.example.state.MapStyleMode
import com.google.android.gms.maps.model.MapStyleOptions
import java.time.LocalTime

/**
 * Resolves whether the Android Auto navigation map should render in dark (night) or light (day) style
 * based on user preference, vehicle headlight / CarContext dark mode signal, and time of day.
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

    /**
     * High-contrast obsidian cockpit JSON map style for GoogleMap on Android Auto at night.
     */
    fun darkMapStyleOptions(): MapStyleOptions = MapStyleOptions(DARK_MAP_STYLE_JSON)

    private const val DARK_MAP_STYLE_JSON = """
    [
      {
        "elementType": "geometry",
        "stylers": [{ "color": "#0b111e" }]
      },
      {
        "elementType": "labels.icon",
        "stylers": [{ "visibility": "off" }]
      },
      {
        "elementType": "labels.text.fill",
        "stylers": [{ "color": "#8ea2c4" }]
      },
      {
        "elementType": "labels.text.stroke",
        "stylers": [{ "color": "#0b111e" }]
      },
      {
        "featureType": "administrative",
        "elementType": "geometry",
        "stylers": [{ "color": "#1e293b" }]
      },
      {
        "featureType": "poi",
        "elementType": "geometry",
        "stylers": [{ "color": "#111a2c" }]
      },
      {
        "featureType": "road",
        "elementType": "geometry.fill",
        "stylers": [{ "color": "#1e293b" }]
      },
      {
        "featureType": "road",
        "elementType": "geometry.stroke",
        "stylers": [{ "color": "#0f172a" }]
      },
      {
        "featureType": "road.highway",
        "elementType": "geometry.fill",
        "stylers": [{ "color": "#263854" }]
      },
      {
        "featureType": "road.highway",
        "elementType": "geometry.stroke",
        "stylers": [{ "color": "#00b8d4" }, { "weight": 0.6 }]
      },
      {
        "featureType": "water",
        "elementType": "geometry",
        "stylers": [{ "color": "#060b14" }]
      }
    ]
    """
}
