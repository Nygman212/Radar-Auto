package com.example

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.DestinationSearchScreen
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.phone.RouteOverviewGeometry
import com.example.service.AddressDisplayFormatter
import com.example.service.DestinationSuggestion
import com.example.service.PlacesAutocompleteRepository
import com.example.service.SpeedAutoZoomController
import com.example.service.SpeedLimitProvider
import com.example.service.TomTomPoiRepository
import com.example.state.AlertEncounter
import com.example.state.LatLngPoint
import com.example.state.OpenRoutePlan
import com.example.state.PoiCategory
import com.example.state.RadarBand
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert
import kotlinx.coroutines.isActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.BoundingBox
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PrePhase4AutoHotfixTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    // -------------------------------------------------------------------------
    // 1. Bulletproof Heatmap Persistence (Both RF Radar & WzSabre)
    // -------------------------------------------------------------------------

    @Test
    fun `both RF and WzSabre heatmaps render across highway zoom-out and street zoom-in without culling`() {
        val lat = 43.1566
        val lng = -77.6088

        val rfProvider = RadarHeatmapTileProvider(
            initialEncounters = listOf(
                AlertEncounter(
                    id = "rf_hist_1",
                    lat = lat,
                    lng = lng,
                    band = RadarBand.KA,
                    frequencyGhz = 34.702,
                    peakBars = 7,
                    roadName = "I-490"
                )
            ),
            colorScheme = HeatmapColorScheme.RADAR_RF
        )
        val sabreProvider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
        assertTrue(
            sabreProvider.updateSabreAlerts(
                listOf(
                    SabreHistoricalAlert(
                        id = "sabre_hist_1",
                        lat = lat,
                        lng = lng,
                        type = SabreAlertType.POLICE,
                        roadName = "I-490",
                        hitCount = 4
                    )
                )
            )
        )

        val (wx, wy) = RadarHeatmapTileProvider.latLngToWorldFraction(lat, lng)
        // Verify zoomed-out (>33 mph auto-zoom: zooms 2, 6, 10, 12, 13) AND street zoom-in (16, 18, 21, 22)
        val testZooms = listOf(2, 6, 10, 12, 13, 16, 18, 21, 22)
        for (z in testZooms) {
            val n = 1 shl z
            val tx = (wx * n).toInt().coerceIn(0, n - 1)
            val ty = (wy * n).toInt().coerceIn(0, n - 1)

            val rfBmp = rfProvider.getTileBitmap(tx, ty, z)
            assertNotNull("RF heatmap tile must stay visible at zoom=$z", rfBmp)
            rfBmp?.recycle()

            val sabreBmp = sabreProvider.getTileBitmap(tx, ty, z)
            assertNotNull("WzSabre heatmap tile must stay visible at zoom=$z", sabreBmp)
            sabreBmp?.recycle()
        }
    }

    @Test
    fun `HeatmapOsmdroidOverlay adapts tile zoom on wide rotated viewports instead of blanking above 48 tiles`() {
        // Wide rotated bounding box at zoom 14 (>33 mph auto-zoom + heading-up rotation) that previously
        // exceeded the 48-tile cutoff and aborted blank.
        val wideHighwayBbox = BoundingBox(43.55, -77.15, 42.75, -78.15)
        val grid = HeatmapOsmdroidOverlay.resolveEffectiveTileGrid(rawZoom = 14.0, bbox = wideHighwayBbox)

        assertTrue("Adaptive tile grid must produce at least 1 tile", grid.tileCount >= 1)
        assertTrue(
            "Adaptive tile grid must stay within MAX_TILES_PER_FRAME (${HeatmapOsmdroidOverlay.MAX_TILES_PER_FRAME})",
            grid.tileCount <= HeatmapOsmdroidOverlay.MAX_TILES_PER_FRAME
        )
        assertTrue("Adaptive zoom must step down gracefully when needed", grid.zoom in 0..14)
    }

    @Test
    fun `HeatmapOsmdroidOverlay recovers renderScope after onDetach and throttles continuous movement updates`() {
        val provider = RadarHeatmapTileProvider(
            initialEncounters = listOf(
                AlertEncounter(id = "e1", lat = 43.15, lng = -77.61, band = RadarBand.KA, peakBars = 6)
            )
        )
        val overlay = HeatmapOsmdroidOverlay(provider, layerId = HeatmapOsmdroidOverlay.LAYER_ID_RADAR_RF)
        assertEquals(HeatmapOsmdroidOverlay.LAYER_ID_RADAR_RF, overlay.layerId)

        // Simulate surface destroy/detach followed by re-bind
        overlay.onDetach(null)
        val recoveredScope = overlay.ensureRenderScope()
        assertTrue("Render scope must recover automatically after onDetach", recoveredScope.isActive)

        // Throttling (NOT debouncing): continuous ticks at 100ms intervals still trigger every 350ms
        assertTrue("First GPS move tick should refresh immediately", overlay.notifyViewportOrLocationMoved(null, nowMs = 1_000L))
        assertFalse("Tick within 350ms throttle window should be skipped", overlay.notifyViewportOrLocationMoved(null, nowMs = 1_100L))
        assertFalse("Second tick within 350ms window must NOT reset throttle timer", overlay.notifyViewportOrLocationMoved(null, nowMs = 1_250L))
        assertTrue("Tick at +350ms must fire even under continuous movement", overlay.notifyViewportOrLocationMoved(null, nowMs = 1_350L))
    }

    @Test
    fun `heatmap state preservation retains last-known-good dataset on empty refreshes and appends live hits`() {
        val histRf = AlertEncounter(id = "rf_h1", lat = 43.156, lng = -77.608, band = RadarBand.KA, peakBars = 6)
        val liveRf = AlertEncounter(id = "rf_live_1", lat = 43.162, lng = -77.612, band = RadarBand.LASER, peakBars = 8)
        val rfProvider = RadarHeatmapTileProvider(listOf(histRf))
        assertEquals(1, rfProvider.pointCount)

        // Empty background refresh must NOT wipe last-known-good points
        assertFalse(rfProvider.updateEncounters(emptyList()))
        assertTrue(rfProvider.hasData())
        assertEquals(1, rfProvider.pointCount)

        // Live telemetry tick appends without overwriting history
        assertTrue(rfProvider.appendLiveEncounters(listOf(liveRf)))
        assertEquals(2, rfProvider.pointCount)

        // Subsequent historical refresh retains live-appended point until Room contains it
        assertFalse(rfProvider.updateEncounters(listOf(histRf)))
        assertEquals(2, rfProvider.pointCount)

        // Same guarantees for WzSabre trap heatmap
        val histSabre = SabreHistoricalAlert(id = "s_h1", lat = 43.156, lng = -77.608, type = SabreAlertType.POLICE)
        val liveSabre = SabreHistoricalAlert(id = "s_live_1", lat = 43.168, lng = -77.620, type = SabreAlertType.SPEED_TRAP)
        val sabreProvider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
        assertTrue(sabreProvider.updateSabreAlerts(listOf(histSabre)))
        assertFalse(sabreProvider.updateSabreAlerts(emptyList()))
        assertEquals(1, sabreProvider.pointCount)
        assertTrue(sabreProvider.appendLiveSabreAlerts(listOf(liveSabre)))
        assertEquals(2, sabreProvider.pointCount)
    }

    @Test
    fun `enforcePersistentLayerOrder pins heatmaps above traffic and labels and below routes avatar and 340pm pills`() {
        val vectorLabels = TomTomVectorLabelOverlay(apiKey = null, density = 2f)
        val weatherLayer = object : Overlay() {}
        val trafficLayer = object : Overlay() {}
        val incidentsLayer = object : Overlay() {}
        val rfHeatmap = HeatmapOsmdroidOverlay(RadarHeatmapTileProvider(), HeatmapOsmdroidOverlay.LAYER_ID_RADAR_RF)
        val sabreHeatmap = HeatmapOsmdroidOverlay(
            RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP),
            HeatmapOsmdroidOverlay.LAYER_ID_SABRE_TRAP
        )
        val geofenceRing = Polygon()
        val routePolyline = Polyline()
        val cameraMarker = object : Overlay() {}
        val zoneBadge = object : Overlay() {}
        val vehicleAvatar = object : Overlay() {}
        val routeDeltaPill = object : Overlay() {}

        // Start intentionally scrambled (e.g. after style reload + traffic add(0) + route creation)
        val overlays = mutableListOf<Overlay>(
            routeDeltaPill,
            vehicleAvatar,
            routePolyline,
            rfHeatmap,
            trafficLayer,
            cameraMarker,
            sabreHeatmap,
            vectorLabels,
            zoneBadge,
            incidentsLayer,
            weatherLayer,
            geofenceRing
        )

        CarMapOverlayRenderer.enforcePersistentLayerOrder(
            overlays = overlays,
            vectorLabelOverlay = vectorLabels,
            weatherTileOverlay = weatherLayer,
            trafficTileOverlay = trafficLayer,
            incidentsTileOverlay = incidentsLayer,
            rfHeatmapOverlay = rfHeatmap,
            sabreHeatmapOverlay = sabreHeatmap,
            routeOverlays = listOf(routePolyline),
            zoneBadgeOverlay = zoneBadge,
            vehicleMarker = vehicleAvatar,
            routeOverviewPillMarkers = listOf(routeDeltaPill)
        )

        assertEquals(12, overlays.size)
        val idxLabels = overlays.indexOf(vectorLabels)
        val idxWeather = overlays.indexOf(weatherLayer)
        val idxTraffic = overlays.indexOf(trafficLayer)
        val idxIncidents = overlays.indexOf(incidentsLayer)
        val idxRfHeat = overlays.indexOf(rfHeatmap)
        val idxSabreHeat = overlays.indexOf(sabreHeatmap)
        val idxGeofence = overlays.indexOf(geofenceRing)
        val idxRoute = overlays.indexOf(routePolyline)
        val idxCamera = overlays.indexOf(cameraMarker)
        val idxZoneBadge = overlays.indexOf(zoneBadge)
        val idxAvatar = overlays.indexOf(vehicleAvatar)
        val idxPill = overlays.indexOf(routeDeltaPill)

        assertEquals("Vector labels must remain at index 0", 0, idxLabels)
        assertTrue(idxLabels < idxWeather && idxWeather < idxTraffic && idxTraffic < idxIncidents)
        assertTrue("RF heatmap must render above traffic/incidents", idxIncidents < idxRfHeat)
        assertTrue("SABRE heatmap must sit right after RF heatmap", idxRfHeat < idxSabreHeat)
        assertTrue("Heatmaps must render below geofences and active route", idxSabreHeat < idxGeofence && idxGeofence < idxRoute)
        assertTrue("Active route must render below markers, zone badges, avatar, and 3:40 PM pills", idxRoute < idxCamera && idxCamera < idxZoneBadge && idxZoneBadge < idxAvatar && idxAvatar < idxPill)
    }

    // -------------------------------------------------------------------------
    // 2. Android Auto Search Keyboard Auto-Dismiss Fix (Stationary Typing)
    // -------------------------------------------------------------------------

    @Test
    fun `stationary search typing suppresses invalidate on 1-2 chars, debounces 350ms at 3+ chars, and blocks background LiveData resets`() {
        val guard = DestinationSearchScreen.Companion.SearchTypingSessionGuard()
        assertTrue("Background updates allowed when idle & empty", guard.shouldAllowBackgroundInvalidation())

        // Typing "1", "18", "18 " must NEVER invalidate or trigger early search/loading spinner
        for (partial in listOf("1", "18", "18 ")) {
            val d = guard.onSearchTextChanged(partial)
            assertFalse("Must NOT invalidate while typing '$partial'", d.shouldInvalidateNow)
            assertFalse("Must NOT schedule autocomplete below 3 chars for '$partial'", d.shouldScheduleAutocomplete)
            assertFalse("Must NOT toggle loading spinner while typing '$partial'", d.shouldShowLoadingSpinner)
            assertFalse("Background ETA/Recent LiveData must NOT invalidate while typing '$partial'", guard.shouldAllowBackgroundInvalidation())
        }

        // Typing 3+ chars schedules silent 350ms debounced autocomplete without immediate invalidate
        val d3 = guard.onSearchTextChanged("18 V")
        assertTrue(d3.shouldScheduleAutocomplete)
        assertEquals(DestinationSearchScreen.AUTOCOMPLETE_DEBOUNCE_MS, d3.debounceDelayMs)
        assertEquals(350L, d3.debounceDelayMs)
        assertFalse(d3.shouldInvalidateNow)
        assertFalse(d3.shouldShowLoadingSpinner)
        assertFalse(guard.shouldAllowBackgroundInvalidation())

        // Silent autocomplete result arrival updates once, skips duplicate emissions
        val suggestions = listOf(
            DestinationSuggestion(
                placeId = "p_vermont",
                primaryText = "18 Vermont Avenue",
                secondaryText = "Rochester, NY",
                distanceMeters = 1_200,
                lat = 43.165,
                lng = -77.585
            )
        )
        assertTrue("First results batch should update ItemList silently", guard.onAutocompleteResults(suggestions, "Ready"))
        assertFalse("Identical results batch should NOT trigger redundant invalidate", guard.onAutocompleteResults(suggestions, "Ready"))

        // Stationary SearchTemplate stays non-loading with keyboard enabled and ItemList populated
        val tpl = DestinationSearchScreen.buildSearchTemplate(
            context = context,
            currentQuery = "18 Vermont",
            isLoading = false,
            isListening = false,
            statusMessage = "Ready",
            recentDestinations = emptyList(),
            suggestions = suggestions,
            onVoiceClick = {},
            onSearchTextChanged = {},
            onSearchSubmitted = {},
            onRecentClick = {},
            onSuggestionClick = {},
            isKeyboardRestricted = false
        )
        assertFalse(tpl.isLoading)
        assertTrue("Stationary SearchTemplate must keep keyboard open by default", tpl.isShowKeyboardByDefault)
        assertNotNull(tpl.itemList)
        assertEquals(1, tpl.itemList!!.items.size)
    }

    // -------------------------------------------------------------------------
    // 3. Location Map & Search Address Order (House Number First)
    // -------------------------------------------------------------------------

    @Test
    fun `AddressDisplayFormatter enforces house number first while preserving highway shields`() {
        assertEquals(
            "18 Vermont Avenue",
            AddressDisplayFormatter.formatStreetAddressHouseNumberFirst("18", "Vermont Avenue")
        )
        assertEquals(
            "18 Vermont Avenue",
            AddressDisplayFormatter.formatStreetAddressHouseNumberFirst(null, "Vermont Avenue", "Vermont Avenue 18")
        )
        assertEquals(
            "18A Vermont Ave",
            AddressDisplayFormatter.formatStreetAddressHouseNumberFirst("18A", "Vermont Ave")
        )
        assertEquals(
            "18 Vermont Avenue, Rochester, NY",
            AddressDisplayFormatter.normalizeFreeformString("Vermont Avenue 18, Rochester, NY")
        )
        // Highway & route designations must NEVER be reordered
        assertEquals("I-90", AddressDisplayFormatter.normalizeFreeformString("I-90"))
        assertEquals("Route 18", AddressDisplayFormatter.normalizeFreeformString("Route 18"))
        assertEquals("US-20", AddressDisplayFormatter.normalizeFreeformString("US-20"))
        assertEquals("NY-104", AddressDisplayFormatter.normalizeFreeformString("NY-104"))
        assertEquals("State Route 18", AddressDisplayFormatter.normalizeFreeformString("State Route 18"))
    }

    @Test
    fun `TomTom reverse geocode, autocomplete search, and POI parsers output house number first`() {
        // 1) Reverse Geocode (Location Map HUD)
        val reverseJson = """
            {
              "addresses": [{
                "address": {
                  "streetNumber": "18",
                  "streetName": "Vermont Avenue",
                  "streetNameAndNumber": "Vermont Avenue 18",
                  "municipality": "Rochester",
                  "countrySubdivisionCode": "NY",
                  "speedLimit": "30MPH"
                }
              }]
            }
        """.trimIndent()
        val resolved = SpeedLimitProvider().parseTomTomReverseGeocodeJson(reverseJson)
        assertEquals("18", resolved.streetNumber)
        assertEquals("18 Vermont Avenue", resolved.formattedAddress)
        assertEquals("18 Vermont Avenue", resolved.roadName)

        // 2) Autocomplete Search Results (Point Address + POI with house number)
        val searchJson = """
            {
              "results": [
                {
                  "id": "res_18_vermont",
                  "type": "Point Address",
                  "position": { "lat": 43.165, "lon": -77.585 },
                  "address": {
                    "streetNumber": "18",
                    "streetName": "Vermont Avenue",
                    "streetNameAndNumber": "Vermont Avenue 18",
                    "municipality": "Rochester",
                    "countrySubdivision": "NY",
                    "freeformAddress": "Vermont Avenue 18, Rochester, NY"
                  }
                },
                {
                  "id": "res_poi_vermont",
                  "type": "POI",
                  "poi": { "name": "Vermont Coffee" },
                  "position": { "lat": 43.165, "lon": -77.585 },
                  "address": {
                    "streetNumber": "18",
                    "streetName": "Vermont Avenue",
                    "streetNameAndNumber": "Vermont Avenue 18",
                    "municipality": "Rochester",
                    "countrySubdivision": "NY",
                    "freeformAddress": "Vermont Avenue 18, Rochester, NY"
                  }
                }
              ]
            }
        """.trimIndent()
        val suggestions = PlacesAutocompleteRepository.parseTomTomSearchResponse(searchJson)
        assertEquals(2, suggestions.size)
        assertEquals("18 Vermont Avenue", suggestions[0].primaryText)
        assertEquals("Rochester, NY", suggestions[0].secondaryText)
        assertEquals("Vermont Coffee", suggestions[1].primaryText)
        assertEquals("18 Vermont Avenue, Rochester, NY", suggestions[1].secondaryText)

        // 3) POI Search Results
        val poiJson = """
            {
              "results": [{
                "id": "poi_1",
                "poi": { "name": "Vermont Coffee" },
                "position": { "lat": 43.165, "lon": -77.585 },
                "address": {
                  "streetNumber": "18",
                  "streetName": "Vermont Avenue",
                  "streetNameAndNumber": "Vermont Avenue 18",
                  "freeformAddress": "Vermont Avenue 18, Rochester, NY"
                }
              }]
            }
        """.trimIndent()
        val pois = TomTomPoiRepository.parseTomTomPoiSearchJson(
            rawJson = poiJson,
            origin = null,
            requestedCategories = setOf(PoiCategory.COFFEE)
        )
        assertEquals(1, pois.size)
        assertEquals("18 Vermont Avenue, Rochester, NY", pois[0].address)
    }

    // -------------------------------------------------------------------------
    // 4. Guardrail Regression & Version Bump Verification
    // -------------------------------------------------------------------------

    @Test
    fun `versionCode bumped strictly above 27 while preserving applicationId and 340pm route selector invariants`() {
        assertTrue("versionCode must be > 27 for Play Console upload", BuildConfig.VERSION_CODE > 27)
        assertTrue("versionCode must be >= 28", BuildConfig.VERSION_CODE >= 28)
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)

        // Verify SYNC 4A stationary zoom constant & 3:40 PM route overview snapshot intact
        assertTrue(SpeedAutoZoomController.STATIONARY_SPEED_THRESHOLD_MPH > 0.0)
        val dest = RouteDestination("dest_1", "18 Vermont Avenue", "18 Vermont Avenue, Rochester, NY", 43.20, -77.55)
        val alt1 = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(43.15, -77.60), LatLngPoint(43.20, -77.55)),
            steps = emptyList(),
            totalDistanceMeters = 8_000,
            totalDurationSeconds = 600,
            routeSummary = "I-490 E"
        )
        val alt2 = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(43.15, -77.60), LatLngPoint(43.18, -77.52), LatLngPoint(43.20, -77.55)),
            steps = emptyList(),
            totalDistanceMeters = 9_200,
            totalDurationSeconds = 780,
            routeSummary = "NY-104 E"
        )
        val snap = RouteOverviewGeometry.computeRouteOverviewSnapshot(listOf(alt1, alt2), selectedIndex = 0)
        assertEquals(2, snap.entries.size)
        assertEquals(0, snap.selectedIndex)
    }
}
