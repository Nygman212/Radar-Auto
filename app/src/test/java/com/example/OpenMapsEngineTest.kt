package com.example

import android.content.Context
import android.location.Location
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.auto.MapThemeResolver
import com.example.overlays.MapOverlaysRepository
import com.example.service.NavigatorHolder
import com.example.service.PlacesAutocompleteRepository
import com.example.state.LatLngPoint
import com.example.state.MapStyleMode
import com.example.state.NavSdkStatus
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.MapTileIndex
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenMapsEngineTest {

    @After
    fun tearDown() {
        NavigatorHolder.stopGuidance()
        RadarAppState.resetSessionLifecycleForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `MapThemeResolver creates dark CartoDarkMatter and light CartoVoyager osmdroid tile sources`() {
        val nightDecision = MapThemeResolver.resolve(MapStyleMode.AUTO, carHeadlightsDarkMode = true, hourOfDay = 12)
        assertTrue(nightDecision.isDark)
        val darkSource = MapThemeResolver.osmTileSource(nightDecision.isDark)
        assertEquals("CartoDarkMatter", darkSource.name())

        val dayDecision = MapThemeResolver.resolve(MapStyleMode.AUTO, carHeadlightsDarkMode = false, hourOfDay = 13)
        assertFalse(dayDecision.isDark)
        val lightSource = MapThemeResolver.osmTileSource(dayDecision.isDark)
        assertEquals("CartoVoyager", lightSource.name())
    }

    @Test
    fun `PlacesAutocompleteRepository parses Photon GeoJSON and Nominatim JSON with coordinates and distance`() {
        val origin = LatLngPoint(34.0500, -118.2500)
        val photonJson = """
            {
              "features": [
                {
                  "geometry": { "coordinates": [-118.2437, 34.0522], "type": "Point" },
                  "properties": {
                    "osm_type": "N",
                    "osm_id": 1001,
                    "name": "Los Angeles City Hall",
                    "housenumber": "200",
                    "street": "N Spring St",
                    "city": "Los Angeles",
                    "state": "CA",
                    "countrycode": "US"
                  }
                }
              ]
            }
        """.trimIndent()

        val photonResults = PlacesAutocompleteRepository.parsePhotonResponse(photonJson, origin)
        assertEquals(1, photonResults.size)
        val p = photonResults.first()
        assertEquals("osm_N_1001", p.placeId)
        assertEquals("Los Angeles City Hall", p.primaryText)
        assertTrue(p.secondaryText.contains("200 N Spring St"))
        assertTrue(p.secondaryText.contains("Los Angeles"))
        assertEquals(34.0522, p.lat!!, 0.0001)
        assertEquals(-118.2437, p.lng!!, 0.0001)
        assertNotNull(p.distanceMeters)
        assertTrue(p.distanceMeters!! in 400..1000)

        val nominatimJson = """
            [
              {
                "place_id": 98765,
                "lat": "34.1015",
                "lon": "-118.3267",
                "name": "Hollywood & Vine",
                "display_name": "Hollywood & Vine, Hollywood Boulevard, Los Angeles, California, US"
              }
            ]
        """.trimIndent()

        val nomResults = PlacesAutocompleteRepository.parseNominatimResponse(nominatimJson, origin)
        assertEquals(1, nomResults.size)
        val n = nomResults.first()
        assertEquals("nom_98765", n.placeId)
        assertEquals("Hollywood & Vine", n.primaryText)
        assertTrue(n.secondaryText.contains("Hollywood Boulevard"))
        assertEquals(34.1015, n.lat!!, 0.0001)
        assertEquals(-118.3267, n.lng!!, 0.0001)
        assertTrue(n.distanceMeters!! > 5000)
    }

    @Test
    fun `NavigatorHolder parses OSRM GeoJSON route, formats instructions, and advances steps to arrival`() {
        val destination = RouteDestination(
            placeId = "osm_N_55",
            name = "Union Station",
            address = "800 N Alameda St, Los Angeles",
            lat = 34.0562,
            lng = -118.2365
        )
        val origin = LatLngPoint(34.0500, -118.2500)
        val osrmJson = """
            {
              "code": "Ok",
              "routes": [
                {
                  "distance": 1609.3,
                  "duration": 180.0,
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [
                      [-118.2500, 34.0500],
                      [-118.2430, 34.0530],
                      [-118.2365, 34.0562]
                    ]
                  },
                  "legs": [
                    {
                      "steps": [
                        {
                          "name": "W 1st St",
                          "distance": 800.0,
                          "duration": 90.0,
                          "maneuver": { "type": "depart", "modifier": "east", "location": [-118.2500, 34.0500] }
                        },
                        {
                          "name": "N Alameda St",
                          "distance": 809.3,
                          "duration": 90.0,
                          "maneuver": { "type": "turn", "modifier": "left", "location": [-118.2430, 34.0530] }
                        },
                        {
                          "name": "",
                          "distance": 0.0,
                          "duration": 0.0,
                          "maneuver": { "type": "arrive", "location": [-118.2365, 34.0562] }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val plan = NavigatorHolder.parseOsrmRouteJson(osrmJson, destination, origin)
        assertNotNull(plan)
        plan!!
        assertEquals(3, plan.points.size)
        assertEquals(3, plan.steps.size)
        assertEquals("Head on W 1st St", plan.steps[0].instruction)
        assertEquals("Turn left onto N Alameda St", plan.steps[1].instruction)
        assertEquals("Arrive at Union Station", plan.steps[2].instruction)
        assertNull(NavigatorHolder.parseOsrmRouteJson("""{"code":"NoRoute","routes":[]}""", destination, origin))

        // Verify arrival detection completes trip and clears route preview
        val context = ApplicationProvider.getApplicationContext<Context>()
        NavigatorHolder.initializeInBackground(context.applicationContext as android.app.Application)
        RadarAppState.startNavigation(destination)
        NavigatorHolder.startRoute(destination, autoSimulate = false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(RadarAppState.routePoints.value.isEmpty())

        val arrivedLoc = Location("gps").apply {
            latitude = destination.lat
            longitude = destination.lng
            speed = 12f
        }
        NavigatorHolder.onLocationUpdated(arrivedLoc)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(RadarAppState.tripCompleted.value)
        assertEquals(NavSdkStatus.READY, RadarAppState.navSdkStatus.value)
        assertTrue(RadarAppState.routePoints.value.isEmpty())
    }

    @Test
    fun `MapOverlaysRepository formats Iowa State NEXRAD tile URLs properly`() {
        val source = MapOverlaysRepository.createNexradTileSource()
        val index = MapTileIndex.getTileIndex(7, 22, 50)
        val url = source.getTileURLString(index)
        assertTrue(url.startsWith("https://mesonet.agron.iastate.edu/cache/tile.py/1.0.0/nexrad-n0q-900913/"))
        assertTrue(url.endsWith("7/22/50.png"))
        assertTrue(NavSdkStatus.entries.none { it.name.contains("API_KEY", ignoreCase = true) })
    }

    @Test
    fun `MapsConfig and MapThemeResolver integrate OPEN_MAPS_KEY across supported tile providers`() {
        assertNull(com.example.service.MapsConfig.sanitizeApiKey(null))
        assertNull(com.example.service.MapsConfig.sanitizeApiKey("YOUR_OPEN_MAPS_KEY"))
        assertEquals("test_secret_123", com.example.service.MapsConfig.sanitizeApiKey(" \"test_secret_123\" "))

        val index = MapTileIndex.getTileIndex(4, 5, 6)
        val mapTilerUrl = MapThemeResolver.tileSourceForProvider(
            com.example.auto.OpenMapsTileProvider.MAPTILER,
            isDark = true,
            apiKey = "abc123"
        ).getTileURLString(index)
        assertTrue(mapTilerUrl.contains("api.maptiler.com/maps/streets-v2-dark/256/4/5/6.png?key=abc123"))

        val stadiaUrl = MapThemeResolver.tileSourceForProvider(
            com.example.auto.OpenMapsTileProvider.STADIA,
            isDark = false,
            apiKey = "abc123"
        ).getTileURLString(index)
        assertTrue(stadiaUrl.contains("tiles.stadiamaps.com/tiles/osm_bright/4/5/6.png?api_key=abc123"))

        val geoapifyUrl = MapThemeResolver.tileSourceForProvider(
            com.example.auto.OpenMapsTileProvider.GEOAPIFY,
            isDark = true,
            apiKey = "abc123"
        ).getTileURLString(index)
        assertTrue(geoapifyUrl.contains("maps.geoapify.com/v1/tile/dark-matter-purple-roads/4/5/6.png?apiKey=abc123"))

        val thunderUrl = MapThemeResolver.tileSourceForProvider(
            com.example.auto.OpenMapsTileProvider.THUNDERFOREST,
            isDark = true,
            apiKey = "abc123"
        ).getTileURLString(index)
        assertTrue(thunderUrl.contains("tile.thunderforest.com/transport-dark/4/5/6.png?apikey=abc123"))

        val cartoKeyedUrl = MapThemeResolver.tileSourceForProvider(
            com.example.auto.OpenMapsTileProvider.CARTO_KEYED,
            isDark = true,
            apiKey = "abc123"
        ).getTileURLString(index)
        assertTrue(cartoKeyedUrl.contains("basemaps.cartocdn.com/dark_all/4/5/6.png?key=abc123"))

        assertTrue(MapThemeResolver.shouldInvertColorsInDarkMode(com.example.auto.OpenMapsTileProvider.OSM_MAPNIK, isDark = true))
        assertFalse(MapThemeResolver.shouldInvertColorsInDarkMode(com.example.auto.OpenMapsTileProvider.CARTO_PUBLIC, isDark = true))
    }

    @Test
    fun `NavigatorHolder parses OpenRouteService GeoJSON route fallback accurately`() {
        val destination = RouteDestination(
            placeId = "ors_dest",
            name = "Griffith Observatory",
            address = "2800 E Observatory Rd",
            lat = 34.1184,
            lng = -118.3004
        )
        val origin = LatLngPoint(34.1000, -118.3000)
        val orsJson = """
            {
              "features": [
                {
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[-118.3000, 34.1000], [-118.3002, 34.1100], [-118.3004, 34.1184]]
                  },
                  "properties": {
                    "summary": { "distance": 2100.0, "duration": 240.0 },
                    "segments": [
                      {
                        "steps": [
                          { "distance": 1100.0, "duration": 120.0, "instruction": "Head north on Vermont Ave", "name": "N Vermont Ave", "way_points": [0, 1] },
                          { "distance": 1000.0, "duration": 120.0, "instruction": "Arrive at Griffith Observatory", "name": "-", "way_points": [1, 2] }
                        ]
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val plan = NavigatorHolder.parseOpenRouteServiceGeoJson(orsJson, destination, origin)
        assertNotNull(plan)
        plan!!
        assertEquals(3, plan.points.size)
        assertEquals(2, plan.steps.size)
        assertEquals("Head north on Vermont Ave", plan.steps[0].instruction)
        assertEquals(2100, plan.totalDistanceMeters)
        assertEquals(240, plan.totalDurationSeconds)
    }

    @Test
    fun `MapThemeResolver switches cleanly across all MapViewTheme styles`() {
        val index = MapTileIndex.getTileIndex(5, 10, 12)

        assertTrue(
            MapThemeResolver.resolve(
                mode = MapStyleMode.LIGHT,
                carHeadlightsDarkMode = false,
                viewTheme = com.example.state.MapViewTheme.STEALTH_DARK
            ).isDark
        )
        assertFalse(
            MapThemeResolver.resolve(
                mode = MapStyleMode.DARK,
                carHeadlightsDarkMode = true,
                viewTheme = com.example.state.MapViewTheme.DAYLIGHT_CRISP
            ).isDark
        )

        val streetSource = MapThemeResolver.osmTileSource(
            isDark = true,
            viewTheme = com.example.state.MapViewTheme.STANDARD_STREET
        )
        assertEquals("OsmStandardMapnik", streetSource.name())
        assertTrue(
            MapThemeResolver.shouldInvertColorsInDarkMode(
                com.example.auto.OpenMapsTileProvider.CARTO_PUBLIC,
                isDark = true,
                viewTheme = com.example.state.MapViewTheme.STANDARD_STREET
            )
        )

        val topoSource = MapThemeResolver.osmTileSource(
            isDark = false,
            viewTheme = com.example.state.MapViewTheme.TOPO_TERRAIN
        )
        assertEquals("OpenTopoMap", topoSource.name())
        assertTrue(topoSource.getTileURLString(index).contains("opentopomap.org"))

        val highwaySource = MapThemeResolver.osmTileSource(
            isDark = false,
            viewTheme = com.example.state.MapViewTheme.HIGHWAY_TRANSIT
        )
        assertEquals("MemoMapsTransit", highwaySource.name())
        assertTrue(highwaySource.getTileURLString(index).contains("memomaps.de"))
        assertFalse(
            MapThemeResolver.shouldInvertColorsInDarkMode(
                com.example.auto.OpenMapsTileProvider.CARTO_PUBLIC,
                isDark = true,
                viewTheme = com.example.state.MapViewTheme.TOPO_TERRAIN
            )
        )

        MapThemeResolver.setActiveTileProviderForTest(com.example.auto.OpenMapsTileProvider.CARTO_PUBLIC)
        val satStack = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = com.example.state.MapViewTheme.SATELLITE
        )
        assertEquals("EsriWorldImagery", satStack.baseTileSource.name())
        assertTrue(satStack.baseTileSource.getTileURLString(index).contains("World_Imagery/MapServer/tile/5/12/10"))
        assertNotNull(satStack.overlayTileSource)
        assertEquals("CartoLabelsOverlay", satStack.overlayTileSource?.name())
        assertFalse(satStack.invertBaseColors)

        val satMapTiler = MapThemeResolver.satelliteImageryTileSource(
            provider = com.example.auto.OpenMapsTileProvider.MAPTILER,
            apiKey = "secret_key"
        )
        assertEquals("MapTilerSatellite", satMapTiler.name())
        assertTrue(satMapTiler.getTileURLString(index).contains("maps/satellite/256/5/10/12.jpg?key=secret_key"))
    }
}
