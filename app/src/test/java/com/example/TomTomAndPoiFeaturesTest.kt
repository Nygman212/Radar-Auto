package com.example

import android.content.Context
import android.location.Location
import androidx.car.app.model.CarColor
import androidx.car.app.model.Row
import androidx.test.core.app.ApplicationProvider
import com.example.auto.CarNavigationTemplateHelper
import com.example.auto.DestinationSearchScreen
import com.example.auto.MapThemeResolver
import com.example.overlays.MapOverlaysRepository
import com.example.overlays.PoiMarkerDrawable
import com.example.service.NavigatorHolder
import com.example.service.PlacesAutocompleteRepository
import com.example.service.TomTomPoiRepository
import com.example.service.TomTomRoutingClient
import com.example.service.TomTomTrafficAndRoadRepository
import com.example.state.EvChargingAvailability
import com.example.state.FavoriteDestination
import com.example.state.FavoriteEtaSummary
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.MapViewTheme
import com.example.state.NavStepPreview
import com.example.state.PoiCategory
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RoutePoi
import com.example.state.TrafficIncidentCategory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.MapTileIndex
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TomTomAndPoiFeaturesTest {

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
        NavigatorHolder.cleanup()
    }

    @After
    fun tearDown() {
        NavigatorHolder.cleanup()
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun tomTomMapDisplayStylesReturnNativeTomTomTilesAndSatelliteHybridWithoutOpenMapsFallbacks() {
        val sampleTile = MapTileIndex.getTileIndex(12, 655, 1583)
        val fakeKey = "test_tomtom_key_123"

        val nightStack = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.STEALTH_DARK,
            tomTomApiKeyOverride = fakeKey
        )
        assertFalse(nightStack.requiresTomTomKey)
        assertFalse("TomTom night tiles are natively dark and must not be inverted", nightStack.invertBaseColors)
        val nightUrl = nightStack.baseTileSource.getTileURLString(sampleTile)
        assertTrue("Expected TomTom basic/night tile URL, got: $nightUrl", nightUrl.contains("/basic/night/12/655/1583.png?key=$fakeKey"))
        assertNull(nightStack.overlayTileSource)

        val dayStack = MapThemeResolver.resolveTileStack(
            isDark = false,
            viewTheme = MapViewTheme.DAYLIGHT_CRISP,
            tomTomApiKeyOverride = fakeKey
        )
        assertFalse(dayStack.requiresTomTomKey)
        assertFalse(dayStack.invertBaseColors)
        val dayUrl = dayStack.baseTileSource.getTileURLString(sampleTile)
        assertTrue("Expected TomTom basic/main tile URL, got: $dayUrl", dayUrl.contains("/basic/main/12/655/1583.png?key=$fakeKey"))

        val satStack = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.SATELLITE,
            tomTomApiKeyOverride = fakeKey
        )
        assertFalse(satStack.requiresTomTomKey)
        assertFalse(satStack.invertBaseColors)
        val satBaseUrl = satStack.baseTileSource.getTileURLString(sampleTile)
        assertTrue("Expected TomTom sat/main tile URL, got: $satBaseUrl", satBaseUrl.contains("/sat/main/12/655/1583.jpg?key=$fakeKey"))
        assertNotNull("Satellite Hybrid should pair TomTom Satellite with TomTom Hybrid labels", satStack.overlayTileSource)
        val hybridUrl = satStack.overlayTileSource!!.getTileURLString(sampleTile)
        assertTrue("Expected TomTom hybrid overlay URL, got: $hybridUrl", hybridUrl.contains("/hybrid/night/12/655/1583.png?key=$fakeKey"))
    }

    @Test
    fun mapThemeResolverUsesDarkCockpitGridWhenTomTomKeyAbsent() {
        val stack = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.STEALTH_DARK,
            tomTomApiKeyOverride = ""
        )
        assertTrue("Missing TomTom key must flag requiresTomTomKey", stack.requiresTomTomKey)
        assertEquals("TomTomKeyRequiredGrid", stack.baseTileSource.name())
        assertNull(stack.overlayTileSource)
    }

    @Test
    fun mapViewThemeHasFourPureTomTomStylesAndMigratesLegacyStorageNames() {
        assertEquals(
            listOf(
                MapViewTheme.AUTO_ADAPTIVE,
                MapViewTheme.STEALTH_DARK,
                MapViewTheme.DAYLIGHT_CRISP,
                MapViewTheme.SATELLITE
            ),
            MapViewTheme.entries
        )
        assertEquals(MapViewTheme.AUTO_ADAPTIVE, MapViewTheme.fromStorageName("STANDARD_STREET"))
        assertEquals(MapViewTheme.AUTO_ADAPTIVE, MapViewTheme.fromStorageName("TOPO_TERRAIN"))
        assertEquals(MapViewTheme.AUTO_ADAPTIVE, MapViewTheme.fromStorageName("HIGHWAY_TRANSIT"))
        assertEquals(MapViewTheme.SATELLITE, MapViewTheme.fromStorageName("SATELLITE"))
    }

    @Test
    fun orbisTrafficFlowAndIncidentsTileSourcesMatchDayAndNightStyles() {
        val tile = MapTileIndex.getTileIndex(12, 655, 1583)
        val darkFlow = MapOverlaysRepository.createTomTomTrafficTileSource("k123", isDark = true).getTileURLString(tile)
        val lightFlow = MapOverlaysRepository.createTomTomTrafficTileSource("k123", isDark = false).getTileURLString(tile)
        assertTrue(darkFlow.contains("/maps/orbis/traffic/flow/raster/tile/12/655/1583?apiVersion=2&key=k123&style=dark"))
        assertTrue(lightFlow.contains("/maps/orbis/traffic/flow/raster/tile/12/655/1583?apiVersion=2&key=k123&style=light"))

        val darkInc = MapOverlaysRepository.createTomTomIncidentsTileSource("k123", isDark = true).getTileURLString(tile)
        val lightInc = MapOverlaysRepository.createTomTomIncidentsTileSource("k123", isDark = false).getTileURLString(tile)
        assertTrue(darkInc.contains("/maps/orbis/traffic/tile/incidents/12/655/1583.png?apiVersion=1&key=k123&style=dark"))
        assertTrue(lightInc.contains("/maps/orbis/traffic/tile/incidents/12/655/1583.png?apiVersion=1&key=k123&style=light"))
    }

    @Test
    fun tomTomExtendedRoutingBuildsAvoidFlagsAndParsesLiveVsHistoricTravelTimes() {
        val origin = LatLngPoint(34.0522, -118.2437)
        val dest = RouteDestination("d1", "LAX", "Los Angeles, CA", 33.9416, -118.4085)
        val url = TomTomRoutingClient.buildRoutingUrl(
            origin = origin,
            destination = dest,
            apiKey = "demo_key",
            avoidTolls = true,
            avoidHighways = true
        )
        assertTrue(url.contains("traffic=true"))
        assertTrue(url.contains("departAt=now"))
        assertTrue(url.contains("routeType=fastest"))
        assertTrue(url.contains("computeTravelTimeFor=all"))
        assertTrue(url.contains("avoid=tollRoads"))
        assertTrue(url.contains("avoid=motorways"))
        assertTrue(url.contains("maxAlternatives=3"))

        val waypointUrl = TomTomRoutingClient.buildRoutingUrl(
            origin = origin,
            destination = dest,
            apiKey = "demo_key",
            waypoint = LatLngPoint(34.0100, -118.3000)
        )
        assertTrue(waypointUrl.contains("34.010000,-118.300000"))
        assertFalse(waypointUrl.contains("maxAlternatives"))

        // Route 0 is slower (2400s live vs 2100s historic), Route 1 is faster (1800s live vs 2100s historic)
        val json = """
            {
              "routes": [
                {
                  "summary": {
                    "lengthInMeters": 22000,
                    "travelTimeInSeconds": 2400,
                    "trafficDelayInSeconds": 600,
                    "historicTrafficTravelTimeInSeconds": 2100,
                    "noTrafficTravelTimeInSeconds": 1800
                  },
                  "legs": [{"points": [{"latitude": 34.0522, "longitude": -118.2437}, {"latitude": 33.9416, "longitude": -118.4085}]}]
                },
                {
                  "summary": {
                    "lengthInMeters": 23500,
                    "travelTimeInSeconds": 1800,
                    "trafficDelayInSeconds": 60,
                    "historicTrafficTravelTimeInSeconds": 2100,
                    "noTrafficTravelTimeInSeconds": 1740
                  },
                  "legs": [{"points": [{"latitude": 34.0522, "longitude": -118.2437}, {"latitude": 33.9416, "longitude": -118.4085}]}]
                }
              ]
            }
        """.trimIndent()

        val plans = TomTomRoutingClient.parseTomTomRoutesJson(json, dest, origin)
        assertEquals(2, plans.size)
        assertEquals("Fastest traffic-minimized route must be sorted first", 1800, plans[0].totalDurationSeconds)
        assertEquals(2100, plans[0].historicDurationSeconds)
        assertEquals(1740, plans[0].noTrafficDurationSeconds)
        assertEquals(2400, plans[1].totalDurationSeconds)

        // Verify live vs historic delta label formatting
        val fasterPreview = NavStepPreview(
            instruction = "Continue on I-405",
            roadName = "I-405",
            distanceMeters = 500,
            remainingMeters = 10_000,
            remainingSeconds = 1800,
            historicDurationSeconds = 2100
        )
        assertEquals("5m faster than usual", fasterPreview.formattedLiveVsHistoricLabel())

        val slowerPreview = fasterPreview.copy(remainingSeconds = 2400, historicDurationSeconds = 2100)
        assertEquals("+5m vs typical", slowerPreview.formattedLiveVsHistoricLabel())
    }

    @Test
    fun matrixRoutingV2BuildsRequestAndPopulatesFavoriteEtasInAndroidAutoSearch() {
        val origin = LatLngPoint(34.0522, -118.2437)
        val home = FavoriteDestination(
            id = "fav_home",
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination("p_home", "123 Maple St", "LA, CA", 34.08, -118.30)
        )
        val work = FavoriteDestination(
            id = "fav_work",
            slotType = FavoriteSlotType.WORK,
            label = "Work",
            destination = RouteDestination("p_work", "500 Tech Way", "Santa Monica, CA", 34.01, -118.49)
        )
        val favs = listOf(home, work)

        val body = TomTomTrafficAndRoadRepository.buildMatrixRequestBody(
            origin = origin,
            favorites = favs,
            avoidTolls = true,
            avoidHighways = false
        )
        assertTrue(body.contains("\"traffic\":\"live\""))
        assertTrue(body.contains("\"departAt\":\"now\""))
        assertTrue(body.contains("\"tollRoads\""))
        assertFalse(body.contains("\"motorways\""))

        val responseJson = """
            {
              "data": [
                {
                  "originIndex": 0,
                  "destinationIndex": 0,
                  "routeSummary": {
                    "lengthInMeters": 9656,
                    "travelTimeInSeconds": 900,
                    "trafficDelayInSeconds": 60
                  }
                },
                {
                  "originIndex": 0,
                  "destinationIndex": 1,
                  "routeSummary": {
                    "lengthInMeters": 24140,
                    "travelTimeInSeconds": 2220,
                    "trafficDelayInSeconds": 480
                  }
                }
              ]
            }
        """.trimIndent()

        val etas = TomTomTrafficAndRoadRepository.parseMatrixRoutingResponse(responseJson, favs, nowMs = 50_000L)
        assertEquals(2, etas.size)
        assertEquals("15 min", etas["fav_home"]?.formattedCompactEta())
        assertEquals("37 min (+8m)", etas["fav_work"]?.formattedCompactEta())

        // Verify Android Auto DestinationSearchScreen surfaces live Matrix ETA on favorite rows
        val context = ApplicationProvider.getApplicationContext<Context>()
        val template = DestinationSearchScreen.buildSearchTemplate(
            context = context,
            currentQuery = "",
            isLoading = false,
            isListening = false,
            statusMessage = "Ready",
            favoriteDestinations = favs,
            favoriteEtas = etas,
            recentDestinations = emptyList(),
            suggestions = emptyList(),
            onVoiceClick = {},
            onSearchTextChanged = {},
            onSearchSubmitted = {},
            onFavoriteClick = {},
            onRecentClick = {},
            onSuggestionClick = {}
        )
        val rows = template.itemList!!.items.map { it as Row }
        assertTrue(rows[0].title?.toString().orEmpty().contains("15 min"))
        assertTrue(rows[1].title?.toString().orEmpty().contains("37 min"))
        assertTrue(rows[1].texts.joinToString(" ").contains("+8m traffic"))
    }

    @Test
    fun trafficIncidentsV5ComputesBboxFiltersCorridorAndPrioritizesCrashesAndClosures() {
        val origin = LatLngPoint(34.0500, -118.2500)
        val route = listOf(
            LatLngPoint(34.0500, -118.2500),
            LatLngPoint(34.0700, -118.2500),
            LatLngPoint(34.0900, -118.2500)
        )
        val bbox = TomTomTrafficAndRoadRepository.computeQueryBbox(origin, route)
        assertEquals(4, bbox.split(",").size)

        val incidentsJson = """
            {
              "incidents": [
                {
                  "type": "Feature",
                  "geometry": {"type": "Point", "coordinates": [-118.2502, 34.0600]},
                  "properties": {
                    "id": "inc_jam",
                    "iconCategory": 6,
                    "magnitudeOfDelay": 2,
                    "delay": 180,
                    "roadNumbers": ["I-110"],
                    "events": [{"description": "Slow traffic"}]
                  }
                },
                {
                  "type": "Feature",
                  "geometry": {"type": "LineString", "coordinates": [[-118.2500, 34.0800], [-118.2500, 34.0820]]},
                  "properties": {
                    "id": "inc_crash",
                    "iconCategory": 1,
                    "magnitudeOfDelay": 3,
                    "delay": 540,
                    "roadNumbers": ["I-110"],
                    "events": [{"description": "Multi-vehicle accident"}]
                  }
                },
                {
                  "type": "Feature",
                  "geometry": {"type": "Point", "coordinates": [-118.3500, 34.0700]},
                  "properties": {
                    "id": "inc_far_off_corridor",
                    "iconCategory": 8,
                    "magnitudeOfDelay": 3,
                    "delay": 600,
                    "events": [{"description": "Road closed far away"}]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = TomTomTrafficAndRoadRepository.parseTrafficIncidentsJson(incidentsJson, origin, route)
        assertEquals("Off-corridor incident (>350m) must be filtered out", 2, parsed.size)
        assertEquals("Accident must be prioritized ahead of jam", TrafficIncidentCategory.ACCIDENT, parsed[0].category)
        assertEquals("I-110", parsed[0].roadNumber)
        assertTrue(parsed[0].shortBanner().contains("Crash"))
        assertTrue(parsed[0].shortBanner().contains("+9m"))
        assertEquals(TrafficIncidentCategory.JAM, parsed[1].category)
    }

    @Test
    fun evChargingAvailabilityParserAndRoutePoiLabelShowLiveOpenStallsAndPower() {
        val availJson = """
            {
              "chargingAvailability": "ch_avail_123",
              "connectors": [
                {
                  "type": "IEC62196Type2Outlet",
                  "total": 4,
                  "availability": {
                    "current": {"available": 2, "occupied": 2},
                    "perPowerLevel": [{"powerKW": 150.0, "available": 2}]
                  }
                },
                {
                  "type": "NACS",
                  "total": 4,
                  "availability": {
                    "current": {"available": 4, "occupied": 0},
                    "perPowerLevel": [{"powerKW": 250.0, "available": 4}]
                  }
                }
              ]
            }
        """.trimIndent()

        val availability: EvChargingAvailability? = TomTomPoiRepository.parseEvChargingAvailabilityJson(availJson)
        assertNotNull(availability)
        assertEquals(6, availability!!.availableConnectors)
        assertEquals(8, availability.totalConnectors)
        assertEquals(250.0, availability.maxPowerKw ?: 0.0, 0.1)
        assertEquals("6/8 open • 250 kW", availability.compactLabel())

        val evPoi = RoutePoi(
            id = "ev_sc_1",
            name = "Supercharger",
            category = PoiCategory.EV_CHARGING,
            address = "100 Main St",
            lat = 34.06,
            lng = -118.24,
            distanceFromCarMeters = 1609,
            detourSeconds = 120,
            chargingAvailabilityId = "ch_avail_123",
            evAvailability = availability
        )
        assertTrue(evPoi.formattedDetourLabel().contains("6/8 open • 250 kW"))
    }

    @Test
    fun carNavigationTemplateHelperBuildsStepsAndTrafficColoredEstimates() {
        val clearStep = NavStepPreview(
            instruction = "Turn right onto Sunset Blvd",
            roadName = "Sunset Blvd",
            distanceMeters = 500,
            remainingMeters = 8_000,
            remainingSeconds = 600,
            trafficDelaySeconds = 30,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        val carStep = CarNavigationTemplateHelper.buildCarStep(clearStep)
        assertEquals("Sunset Blvd", carStep.road?.toString())
        assertEquals(CarColor.GREEN, CarNavigationTemplateHelper.buildDestinationTravelEstimate(clearStep).remainingTimeColor)

        val threeMinNormalStep = clearStep.copy(trafficDelaySeconds = 180)
        assertEquals(CarColor.GREEN, CarNavigationTemplateHelper.buildDestinationTravelEstimate(threeMinNormalStep).remainingTimeColor)

        val moderateStep = clearStep.copy(trafficDelaySeconds = 240)
        assertEquals(CarColor.YELLOW, CarNavigationTemplateHelper.buildDestinationTravelEstimate(moderateStep).remainingTimeColor)

        val tenMinModerateStep = clearStep.copy(trafficDelaySeconds = 600)
        assertEquals(CarColor.YELLOW, CarNavigationTemplateHelper.buildDestinationTravelEstimate(tenMinModerateStep).remainingTimeColor)

        val heavyStep = clearStep.copy(trafficDelaySeconds = 660)
        assertEquals(CarColor.RED, CarNavigationTemplateHelper.buildDestinationTravelEstimate(heavyStep).remainingTimeColor)
    }

    @Test
    fun navigatorHolderTrafficAutoSwitchRequiresThreeMinutesSavings() {
        assertFalse(NavigatorHolder.shouldAutoSwitchTrafficRoute(currentRemainingSeconds = 1800, candidateDurationSeconds = 1700))
        assertFalse(NavigatorHolder.shouldAutoSwitchTrafficRoute(currentRemainingSeconds = 1800, candidateDurationSeconds = 1621))
        assertTrue(NavigatorHolder.shouldAutoSwitchTrafficRoute(currentRemainingSeconds = 1800, candidateDurationSeconds = 1620))
        assertTrue(NavigatorHolder.shouldAutoSwitchTrafficRoute(currentRemainingSeconds = 2400, candidateDurationSeconds = 1900))
        assertFalse(NavigatorHolder.shouldAutoSwitchTrafficRoute(currentRemainingSeconds = 0, candidateDurationSeconds = 600))
    }

    @Test
    fun navigatorHolderPitStopWaypointLifecycleAndAutoArrivalClear() {
        val dest = RouteDestination("dest_1", "Downtown", "LA", 34.1000, -118.2000)
        val stop = RoutePoi(
            id = "poi_ev_1",
            name = "Supercharger Plaza",
            category = PoiCategory.EV_CHARGING,
            address = "100 Main St",
            lat = 34.0600,
            lng = -118.2400,
            distanceFromCarMeters = 1200,
            detourSeconds = 120
        )

        val startLoc = Location("gps").apply {
            latitude = 34.0500
            longitude = -118.2500
            speed = 20f
        }
        RadarAppState.updateLocation(startLoc)
        RadarAppState.startNavigation(dest)
        NavigatorHolder.startRoute(dest)
        NavigatorHolder.setPitStopWaypoint(stop)
        assertEquals("Active pit-stop should be published immediately", stop.id, RadarAppState.activePitStop.value?.id)

        // Simulate arriving within 80m of the pit-stop (still far from final destination)
        val atStopLoc = Location("gps").apply {
            latitude = 34.0601
            longitude = -118.2400
            speed = 5f
        }
        NavigatorHolder.onLocationUpdated(atStopLoc)
        assertNull("Arriving within 80m of pit-stop must auto-clear it", RadarAppState.activePitStop.value)

        // Re-set and test manual skip
        NavigatorHolder.setPitStopWaypoint(stop)
        assertNotNull(RadarAppState.activePitStop.value)
        NavigatorHolder.clearPitStopWaypoint("Driver skipped")
        assertNull(RadarAppState.activePitStop.value)
    }

    @Test
    fun tomTomPoiRepositorySubsampleRequestBodyAndCategoryParsing() {
        val car = LatLngPoint(34.050, -118.250)
        val route = (0..100).map { i -> LatLngPoint(34.000 + i * 0.002, -118.250) }
        val sampled = TomTomPoiRepository.subsampleUpcomingRoute(route, car, maxSamples = 15)
        assertTrue(sampled.size in 2..15)
        assertTrue("Sampled route should begin near or ahead of car", sampled.first().lat >= 34.048)

        val reqBody = TomTomPoiRepository.buildAlongRouteRequestBody(sampled)
        assertTrue(reqBody.contains("\"route\""))
        assertTrue(reqBody.contains("\"points\""))

        val sampleJson = """
            {
              "results": [
                {
                  "id": "ev_01",
                  "dist": 2400,
                  "detourTime": 125,
                  "dataSources": {"chargingAvailability": {"id": "ev_avail_99"}},
                  "poi": {
                    "name": "Electrify America",
                    "categorySet": [{"id": 7309}]
                  },
                  "address": {"freeformAddress": "500 Ventura Blvd, Studio City, CA"},
                  "position": {"lat": 34.070, "lon": -118.250}
                },
                {
                  "id": "gas_01",
                  "dist": 1609,
                  "detourTime": 35,
                  "poi": {
                    "name": "Shell Station",
                    "categorySet": [{"id": 7311}]
                  },
                  "address": {"freeformAddress": "120 Sunset Blvd, LA, CA"},
                  "position": {"lat": 34.062, "lon": -118.251}
                },
                {
                  "id": "bank_01",
                  "dist": 3100,
                  "detourTime": 180,
                  "poi": {
                    "name": "Chase ATM",
                    "categorySet": [{"id": 7397}]
                  },
                  "address": {"freeformAddress": "400 Wilshire Blvd, LA, CA"},
                  "position": {"lat": 34.075, "lon": -118.252}
                }
              ]
            }
        """.trimIndent()

        val pois = TomTomPoiRepository.parseTomTomPoiSearchJson(
            rawJson = sampleJson,
            origin = car,
            requestedCategories = setOf(PoiCategory.EV_CHARGING, PoiCategory.GAS_STATION, PoiCategory.BANK)
        )
        assertEquals(3, pois.size)
        assertEquals("Shell Station", pois[0].name)
        assertEquals(PoiCategory.GAS_STATION, pois[0].category)
        assertEquals("1.0 mi ahead", pois[0].formattedDetourLabel())
        assertEquals(
            "On route",
            pois[0].copy(distanceFromCarMeters = 0, detourSeconds = 20).formattedDetourLabel()
        )

        assertEquals("Electrify America", pois[1].name)
        assertEquals(PoiCategory.EV_CHARGING, pois[1].category)
        assertEquals("ev_avail_99", pois[1].chargingAvailabilityId)
        assertTrue(pois[1].formattedDetourLabel().contains("+2 min"))

        assertEquals("Chase ATM", pois[2].name)
        assertEquals(PoiCategory.BANK, pois[2].category)
    }

    @Test
    fun placesAutocompleteRepositoryParsesTomTomFuzzySearchResponse() {
        val origin = LatLngPoint(34.0522, -118.2437)
        val json = """
            {
              "results": [
                {
                  "id": "abc123",
                  "dist": 4828,
                  "poi": {"name": "Griffith Observatory"},
                  "address": {
                    "freeformAddress": "2800 E Observatory Rd, Los Angeles, CA 90027",
                    "municipality": "Los Angeles",
                    "countrySubdivision": "CA"
                  },
                  "position": {"lat": 34.1184, "lon": -118.3004}
                }
              ]
            }
        """.trimIndent()

        val hits = PlacesAutocompleteRepository.parseTomTomSearchResponse(json, origin)
        assertEquals(1, hits.size)
        assertEquals("tt_abc123", hits[0].placeId)
        assertEquals("Griffith Observatory", hits[0].primaryText)
        assertEquals("2800 E Observatory Rd, Los Angeles, CA 90027", hits[0].secondaryText)
        assertEquals(4828, hits[0].distanceMeters)
    }

    @Test
    fun poiMarkerDrawableRendersDistinctBitmapsForAllCategoriesAndPitStop() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val glyphs = PoiCategory.entries.map { it.badgeGlyph }.toSet()
        assertEquals("All POI categories must have distinct glyphs", PoiCategory.entries.size, glyphs.size)

        PoiCategory.entries.forEach { category ->
            val normalBmp = PoiMarkerDrawable.createBitmap(category, sizePx = 72, isActivePitStop = false)
            assertEquals(72, normalBmp.width)
            assertEquals(72, normalBmp.height)
            assertEquals(android.graphics.Bitmap.Config.ARGB_8888, normalBmp.config)
            assertFalse(normalBmp.isRecycled)

            val pitStopBmp = PoiMarkerDrawable.createBitmap(category, sizePx = 84, isActivePitStop = true)
            assertEquals(84, pitStopBmp.width)
            assertEquals(84, pitStopBmp.height)

            val drawable = PoiMarkerDrawable.create(context, category, sizeDp = 28f, isActivePitStop = true)
            assertTrue(drawable is android.graphics.drawable.BitmapDrawable)
            assertTrue(drawable.intrinsicWidth >= 32)
        }

        // Verify size clamping boundaries (min 28px, max 160px)
        assertEquals(28, PoiMarkerDrawable.createBitmap(PoiCategory.EV_CHARGING, sizePx = 10).width)
        assertEquals(160, PoiMarkerDrawable.createBitmap(PoiCategory.EV_CHARGING, sizePx = 400).width)
    }
}
