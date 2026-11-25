package com.example

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.auto.MapThemeResolver
import com.example.db.AlertSource
import com.example.db.AutoMuteZoneEntity
import com.example.db.RadarAlertDatabase
import com.example.heatmap.EnforcementRiskEngine
import com.example.heatmap.HeatmapAlertGroup
import com.example.heatmap.HeatmapClusterSignature
import com.example.heatmap.HeatmapSpatialCluster
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.phone.applyTileStackToMapView
import com.example.sabre.AheadFilter
import com.example.sabre.SabreClient
import com.example.service.RouteBreadcrumbRepository
import com.example.service.TomTomRoadSnapper
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Pass2MapAndSabreFilterTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun roadAlert(
        id: String,
        type: SabreAlertType,
        lat: Double,
        lng: Double,
        label: String,
        bearingDeg: Double?
    ): RoadAlert = RoadAlert(
        id = id,
        type = type,
        label = label,
        description = label,
        lat = lat,
        lng = lng,
        timestampSec = 1_700_000_000L,
        bearingDeg = bearingDeg
    )

    // ── 1. Directional WzSabre Alert Filtering (With Bidirectional Police Exception) ──

    @Test
    fun `SabreClient extracts magvar direction and heading into RoadAlert bearingDeg`() {
        val client = SabreClient(context)
        val json = """
            {
              "alerts": [
                {"id": "p1", "type": "POLICE", "lat": 42.331, "lng": -83.045, "magvar": 182},
                {"id": "h1", "type": "HAZARD", "lat": 42.335, "lng": -83.045, "direction": 359.5},
                {"id": "a1", "type": "ACCIDENT", "lat": 42.338, "lng": -83.045, "heading": 90},
                {"id": "j1", "type": "JAM", "lat": 42.340, "lng": -83.045, "magvar": -1}
              ]
            }
        """.trimIndent()

        val parsed = client.parseSabreJson(json, source = "UnitTest")
        assertEquals(4, parsed.size)
        assertEquals(182.0, parsed[0].bearingDeg!!, 0.01)
        assertEquals(359.5, parsed[1].bearingDeg!!, 0.01)
        assertEquals(90.0, parsed[2].bearingDeg!!, 0.01)
        assertNull("Negative sentinel magvar must be treated as missing bearing", parsed[3].bearingDeg)
    }

    @Test
    fun `shortestCircularAngleDiffDeg handles wraparound and thresholds accurately`() {
        assertEquals(0.0, AheadFilter.shortestCircularAngleDiffDeg(90.0, 90.0), 0.001)
        assertEquals(15.0, AheadFilter.shortestCircularAngleDiffDeg(355.0, 10.0), 0.001)
        assertEquals(45.0, AheadFilter.shortestCircularAngleDiffDeg(0.0, 45.0), 0.001)
        assertEquals(46.0, AheadFilter.shortestCircularAngleDiffDeg(0.0, 46.0), 0.001)
        assertEquals(90.0, AheadFilter.shortestCircularAngleDiffDeg(270.0, 0.0), 0.001)
        assertEquals(180.0, AheadFilter.shortestCircularAngleDiffDeg(10.0, 190.0), 0.001)
    }

    @Test
    fun `directional filter retains bidirectional police speed trap and camera but discards opposite and cross-street hazards`() {
        // Straight northbound highway corridor (bearing ~ 0 deg)
        val route = listOf(
            LatLngPoint(42.3000, -83.0500),
            LatLngPoint(42.3200, -83.0500),
            LatLngPoint(42.3400, -83.0500)
        )

        val policeOpposite = roadAlert("p_opp", SabreAlertType.POLICE, 42.3100, -83.0500, "Police SB", 180.0)
        val speedTrapCross = roadAlert("st_cross", SabreAlertType.SPEED_TRAP, 42.3120, -83.0500, "Trap EB", 90.0)
        val cameraOpposite = roadAlert("cam_opp", SabreAlertType.CAMERA, 42.3140, -83.0500, "Cam SB", 178.0)

        val hazardAligned = roadAlert("h_ok", SabreAlertType.HAZARD, 42.3150, -83.0500, "Debris NB", 20.0)
        val hazardBoundary = roadAlert("h_45", SabreAlertType.HAZARD, 42.3160, -83.0500, "Debris 45deg", 45.0)
        val hazardOpposite = roadAlert("h_opp", SabreAlertType.HAZARD, 42.3170, -83.0500, "Debris SB", 180.0)
        val accidentCross = roadAlert("acc_cross", SabreAlertType.ACCIDENT, 42.3180, -83.0500, "Crash EB", 90.0)
        val roadClosedOffAngle = roadAlert("rc_46", SabreAlertType.CONSTRUCTION, 42.3190, -83.0500, "Road Closed", 46.5)

        val all = listOf(
            policeOpposite,
            speedTrapCross,
            cameraOpposite,
            hazardAligned,
            hazardBoundary,
            hazardOpposite,
            accidentCross,
            roadClosedOffAngle
        )

        val filtered = AheadFilter.filterAlertsByDirection(
            alerts = all,
            routePoints = route,
            vehicleBearingDeg = 0.0
        )
        val keptIds = filtered.map { it.id }.toSet()

        assertTrue("Opposite-direction POLICE must be retained", "p_opp" in keptIds)
        assertTrue("Cross-street SPEED_TRAP must be retained", "st_cross" in keptIds)
        assertTrue("Opposite-direction CAMERA must be retained", "cam_opp" in keptIds)
        assertTrue("Same-direction HAZARD (20 deg) must be retained", "h_ok" in keptIds)
        assertTrue("Exact 45 deg boundary HAZARD must be retained", "h_45" in keptIds)
        assertFalse("Opposite-direction HAZARD (180 deg) must be discarded", "h_opp" in keptIds)
        assertFalse("Cross-street ACCIDENT (90 deg) must be discarded", "acc_cross" in keptIds)
        assertFalse("Off-angle CONSTRUCTION/ROAD_CLOSED (46.5 deg) must be discarded", "rc_46" in keptIds)
    }

    @Test
    fun `missing-bearing non-police alert is retained only within 25m of active route polyline`() {
        val route = listOf(
            LatLngPoint(42.3000, -83.0500),
            LatLngPoint(42.3200, -83.0500)
        )
        // ~11m east of route (~0.00013 deg lng at 42.3N)
        val nearAlert = roadAlert("h_near", SabreAlertType.HAZARD, 42.3100, -83.04987, "Debris near", null)
        // ~40m east of route (~0.00049 deg lng at 42.3N)
        val farAlert = roadAlert("h_far", SabreAlertType.HAZARD, 42.3100, -83.04950, "Debris far", null)

        val navKept = AheadFilter.filterAlertsByDirection(
            alerts = listOf(nearAlert, farAlert),
            routePoints = route,
            vehicleBearingDeg = 0.0
        )
        assertEquals(listOf("h_near"), navKept.map { it.id })

        // Free-driving without an active route polyline: missing-bearing non-police alerts cannot snap within 25m
        val freeDriveKept = AheadFilter.filterAlertsByDirection(
            alerts = listOf(nearAlert, farAlert),
            routePoints = emptyList(),
            vehicleBearingDeg = 0.0
        )
        assertTrue(freeDriveKept.isEmpty())
    }

    @Test
    fun `EnforcementRiskEngine excludes opposite-direction hazards from Risk Score while scoring opposite-direction police`() {
        val route = listOf(
            LatLngPoint(42.3000, -83.0500),
            LatLngPoint(42.3050, -83.0500),
            LatLngPoint(42.3100, -83.0500)
        )
        val vehicle = LatLngPoint(42.3010, -83.0500)

        val oppositeHazardOnly = listOf(
            roadAlert("h_opp", SabreAlertType.HAZARD, 42.3030, -83.0500, "Debris SB", 180.0),
            roadAlert("acc_cross", SabreAlertType.ACCIDENT, 42.3040, -83.0500, "Crash EB", 90.0)
        )
        val oppositePolice = listOf(
            roadAlert("p_opp", SabreAlertType.POLICE, 42.3030, -83.0500, "Police SB", 180.0)
        )

        val riskOppositeHazards = EnforcementRiskEngine.computeRiskState(
            carPoint = vehicle,
            clusters = emptyList(),
            aheadAlerts = oppositeHazardOnly,
            activeRadar = null,
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            routePoints = route,
            vehicleBearingDeg = 0.0
        )
        val riskOppositePolice = EnforcementRiskEngine.computeRiskState(
            carPoint = vehicle,
            clusters = emptyList(),
            aheadAlerts = oppositePolice,
            activeRadar = null,
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            routePoints = route,
            vehicleBearingDeg = 0.0
        )

        assertEquals(
            "Opposite-direction hazards must contribute 0 sabre points",
            0,
            riskOppositeHazards.sabrePoints
        )
        assertEquals(
            "Opposite-direction hazards must not inflate Risk Score (got ${riskOppositeHazards.score})",
            0,
            riskOppositeHazards.score
        )
        assertTrue(
            "Opposite-direction POLICE must still contribute to Risk Score (got ${riskOppositePolice.score})",
            riskOppositePolice.sabrePoints > 0 && riskOppositePolice.score > 0
        )
    }

    // ── 2. Heading-Up Satellite Vector Labels, Decluttering & Z-Order ──

    @Test
    fun `MapThemeResolver Satellite stack disables raster hybrid overlay and enables upright vector labels`() {
        val stack = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.SATELLITE,
            tomTomApiKeyOverride = "demo_key_999"
        )
        assertEquals("TomTomSatelliteMain", stack.baseTileSource.name())
        assertNull(stack.overlayTileSource)
        assertTrue(stack.useUprightVectorLabels)
        assertEquals("demo_key_999", stack.vectorLabelApiKey)
    }

    @Test
    fun `TomTomVectorLabelOverlay MVT protobuf decoder retains interstate shields and major roads while suppressing POI transit neighborhood and residential labels`() {
        val mvtBytes = buildSyntheticMvtTile()
        val decoded = TomTomVectorLabelOverlay.decodeMvtRoadLabels(
            bytes = mvtBytes,
            z = 14,
            x = 4412,
            y = 6093
        )

        val labelsByText = decoded.associateBy { it.text }
        assertTrue("Interstate shield I-94 must be decoded", "I-94" in labelsByText)
        assertEquals(TomTomVectorLabelOverlay.ShieldKind.INTERSTATE, labelsByText["I-94"]?.kind)
        assertEquals(0, labelsByText["I-94"]?.roadClassRank)

        assertTrue("Major arterial Michigan Ave must be decoded", "Michigan Ave" in labelsByText)
        assertEquals(TomTomVectorLabelOverlay.ShieldKind.STREET_NAME, labelsByText["Michigan Ave"]?.kind)
        assertEquals(2, labelsByText["Michigan Ave"]?.roadClassRank)

        assertFalse("Minor residential street must be suppressed", "Maple Ct" in labelsByText)
        assertFalse("Transit station label must be suppressed", "Union Station" in labelsByText)
        assertFalse("POI label must be suppressed", "Corner Coffee" in labelsByText)
        assertFalse("Neighborhood label must be suppressed", "Midtown" in labelsByText)
    }

    @Test
    fun `TomTomVectorLabelOverlay declutters road ranks by driving zoom and mounts at index 0 below routes`() {
        assertEquals(1, TomTomVectorLabelOverlay.maxAllowedRoadRankForZoom(10.0))
        assertEquals(2, TomTomVectorLabelOverlay.maxAllowedRoadRankForZoom(12.5))
        assertEquals(3, TomTomVectorLabelOverlay.maxAllowedRoadRankForZoom(14.5))
        assertEquals(4, TomTomVectorLabelOverlay.maxAllowedRoadRankForZoom(16.0))

        val mapView = MapView(context)
        val routeLine = Polyline(mapView)
        mapView.overlays.add(routeLine)

        var attached: Overlay? = null
        applyTileStackToMapView(
            mapView = mapView,
            context = context,
            useDarkMap = true,
            viewTheme = MapViewTheme.SATELLITE,
            existingLabelsOverlay = null,
            clearCache = false,
            onLabelsOverlayUpdated = { attached = it },
            tomTomApiKeyOverride = "key_abc"
        )

        assertTrue("Satellite stack must attach TomTomVectorLabelOverlay", attached is TomTomVectorLabelOverlay)
        assertEquals("Vector label overlay must be at index 0 beneath active routes", attached, mapView.overlays.first())
        assertTrue(mapView.overlays.indexOf(attached) < mapView.overlays.indexOf(routeLine))
    }

    // ── 3. TomTom Road Snapping (Planned Route + Active Route + Free-Drive Snap to Roads) ──

    @Test
    fun `TomTomRoadSnapper snaps drifted GPS points onto curved active TomTom route geometry`() {
        // Curved highway ramp turning east
        val activeRoute = listOf(
            LatLngPoint(42.3000, -83.0500),
            LatLngPoint(42.3010, -83.0500),
            LatLngPoint(42.3018, -83.0492), // curve apex
            LatLngPoint(42.3022, -83.0480)
        )

        // Drifted ~14m off-road near start and near end
        val rawStart = LatLngPoint(42.3002, -83.05018)
        val rawEnd = LatLngPoint(42.3021, -83.04825)

        val snapped = TomTomRoadSnapper.snapSegmentToActiveRoute(rawStart, rawEnd, activeRoute)
        assertNotNull("Points within 45m of active route must snap onto route geometry", snapped)
        assertTrue("Snapped curve must include intermediate TomTom vertices (got ${snapped!!.size})", snapped.size >= 4)
        // Endpoints should now sit right on the route (within ~2m)
        val startLateral = AheadFilter.nearestRouteSegmentBearingAndDistance(snapped.first(), activeRoute)!!.second
        val endLateral = AheadFilter.nearestRouteSegmentBearingAndDistance(snapped.last(), activeRoute)!!.second
        assertTrue("Snapped start must lie on route (got ${startLateral}m)", startLateral < 2.0)
        assertTrue("Snapped end must lie on route (got ${endLateral}m)", endLateral < 2.0)

        // Far off-route point (> 45m away) returns null so free-drive snapper handles it
        val offRoute = LatLngPoint(42.3002, -83.0600)
        assertNull(TomTomRoadSnapper.snapSegmentToActiveRoute(offRoute, rawEnd, activeRoute))
    }

    @Test
    fun `TomTomRoadSnapper builds Snap to Roads v1 payload and parses route and projectedPoints GeoJSON`() {
        val url = TomTomRoadSnapper.buildSnapToRoadsUrl("tt_snap_key")
        assertTrue(url.startsWith("https://api.tomtom.com/snapToRoads/1?key=tt_snap_key"))
        assertTrue(url.contains("vehicleType=PassengerCar"))

        val body = TomTomRoadSnapper.buildSnapToRoadsRequestBody(
            listOf(
                TomTomRoadSnapper.RawGpsFix(42.3310, -83.0450, 15.0, 1_700_000_000_000L),
                TomTomRoadSnapper.RawGpsFix(42.3320, -83.0445, 18.0, 1_700_000_003_000L)
            )
        )
        assertTrue(body.contains("\"points\""))
        assertTrue(body.contains("\"longitude\":-83.045"))
        assertTrue(body.contains("\"heading\":15"))

        val routeResponse = """
            {
              "route": {
                "type": "FeatureCollection",
                "features": [
                  {
                    "type": "Feature",
                    "geometry": {
                      "type": "LineString",
                      "coordinates": [[-83.0450, 42.3310], [-83.0448, 42.3315], [-83.0445, 42.3320]]
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val parsedRoute = TomTomRoadSnapper.parseSnapToRoadsResponse(routeResponse)
        assertEquals(3, parsedRoute.size)
        assertEquals(42.3315, parsedRoute[1].lat, 0.00001)
        assertEquals(-83.0448, parsedRoute[1].lng, 0.00001)

        val projectedOnlyResponse = """
            {
              "projectedPoints": [
                {"type":"Feature","geometry":{"type":"Point","coordinates":[-83.0450,42.3310]},"properties":{"snapResult":"matched"}},
                {"type":"Feature","geometry":{"type":"Point","coordinates":[-83.0440,42.3325]},"properties":{"snapResult":"matched"}}
              ]
            }
        """.trimIndent()
        val parsedProjected = TomTomRoadSnapper.parseSnapToRoadsResponse(projectedOnlyResponse)
        assertEquals(2, parsedProjected.size)
        assertEquals(42.3325, parsedProjected[1].lat, 0.00001)
    }

    @Test
    fun `RouteBreadcrumbRepository uses active-route snap while navigating and TomTom Snap to Roads while free-driving`() = runBlocking {
        val db = RadarAlertDatabase.getInstance(context)
        val dao = db.routeBreadcrumbDao()
        dao.deleteAll()
        val repo = RouteBreadcrumbRepository(dao)

        val activeRoute = listOf(
            LatLngPoint(42.3000, -83.0500),
            LatLngPoint(42.3010, -83.0500),
            LatLngPoint(42.3020, -83.0490)
        )
        val t0 = System.currentTimeMillis() - 60_000L

        // Active navigation with ~15m lateral drift -> snapped onto route curve
        repo.recordLocation(
            location = makeLocation(42.3001, -83.05018, 0f),
            speedMph = 45.0,
            tripSessionId = "nav_trip",
            nowMs = t0,
            activeRoutePoints = activeRoute
        )
        val recordedNav = repo.recordLocation(
            location = makeLocation(42.3019, -83.0492, 35f),
            speedMph = 45.0,
            tripSessionId = "nav_trip",
            nowMs = t0 + 8_000L,
            activeRoutePoints = activeRoute
        )
        assertTrue(recordedNav)
        val navEntities = dao.getRecentSince(t0 - 10_000L)
        assertTrue("Active-route curve snap should persist >= 2 aligned segments", navEntities.size >= 2)
        navEntities.forEach { seg ->
            val startLatErr = AheadFilter.nearestRouteSegmentBearingAndDistance(
                LatLngPoint(seg.startLat, seg.startLng),
                activeRoute
            )!!.second
            assertTrue("Breadcrumb vertex must sit on TomTom route (got ${startLatErr}m)", startLatErr < 2.5)
        }

        // Free-driving mode -> invokes injected TomTom Snap to Roads batch function
        dao.deleteAll()
        repo.resetAnchor()
        var snapCalled = false
        val snappedRoadLine = listOf(
            LatLngPoint(42.4000, -83.1000),
            LatLngPoint(42.4005, -83.1000),
            LatLngPoint(42.4010, -83.1000),
            LatLngPoint(42.4015, -83.1000)
        )
        val freeDriveFixes = listOf(
            LatLngPoint(42.4000, -83.1002),
            LatLngPoint(42.4005, -83.1002),
            LatLngPoint(42.4010, -83.1002),
            LatLngPoint(42.4015, -83.1002)
        )
        freeDriveFixes.forEachIndexed { idx, pt ->
            repo.recordLocation(
                location = makeLocation(pt.lat, pt.lng, 0f),
                speedMph = 40.0,
                tripSessionId = "free_trip",
                nowMs = t0 + 20_000L + idx * 3_000L,
                activeRoutePoints = emptyList(),
                enableFreeDriveRoadSnap = true,
                freeDriveSnapFn = {
                    snapCalled = true
                    snappedRoadLine
                }
            )
        }
        assertTrue("Free-drive batch should invoke TomTom Snap to Roads", snapCalled)
        val freeEntities = dao.getRecentSince(t0 - 10_000L)
        assertTrue(
            "Snapped free-drive segments should align to -83.1000",
            freeEntities.any { seg -> abs(seg.endLng - (-83.1000)) < 0.00001 }
        )
    }

    // ── 4. Heatmap & Geofence Ring Pill Badges ──

    @Test
    fun `ZoneLabelBadgeOverlay formats Ka frequency K MRCD LASER POLICE CAM HAZARD and LOCKOUT pills`() {
        assertEquals("Ka 34.7", ZoneLabelBadgeOverlay.formatRadarBandBadge(RadarBand.KA, 34.712))
        assertEquals("Ka", ZoneLabelBadgeOverlay.formatRadarBandBadge(RadarBand.KA, null))
        assertEquals("K", ZoneLabelBadgeOverlay.formatRadarBandBadge(RadarBand.K, 24.150))
        assertEquals("MRCD", ZoneLabelBadgeOverlay.formatRadarBandBadge(RadarBand.MRCD, 24.100))
        assertEquals("LASER", ZoneLabelBadgeOverlay.formatRadarBandBadge(RadarBand.LASER, null))

        assertEquals("POLICE", ZoneLabelBadgeOverlay.formatSabreAlertBadge(SabreAlertType.POLICE))
        assertEquals("POLICE", ZoneLabelBadgeOverlay.formatSabreAlertBadge(SabreAlertType.SPEED_TRAP))
        assertEquals("CAM", ZoneLabelBadgeOverlay.formatSabreAlertBadge(SabreAlertType.CAMERA))
        assertEquals("HAZARD", ZoneLabelBadgeOverlay.formatSabreAlertBadge(SabreAlertType.HAZARD))

        val kLockout = AutoMuteZoneEntity(
            id = "lock_1",
            source = AlertSource.RADAR.name,
            lat = 42.33,
            lng = -83.05,
            radiusMeters = 150.0,
            radarBand = RadarBand.K.name,
            frequencyGhz = 24.15,
            roadName = "Pharmacy",
            enabled = true,
            createdAtMs = 1L
        )
        val mrcdLockout = AutoMuteZoneEntity(
            id = "lock_2",
            source = AlertSource.RADAR.name,
            lat = 42.34,
            lng = -83.05,
            radiusMeters = 150.0,
            radarBand = RadarBand.MRCD.name,
            frequencyGhz = 24.10,
            roadName = "Mall",
            enabled = true,
            createdAtMs = 1L
        )
        assertEquals("LOCKOUT", ZoneLabelBadgeOverlay.formatLockoutZoneBadge(kLockout))
        assertEquals("LOCKOUT · MRCD", ZoneLabelBadgeOverlay.formatLockoutZoneBadge(mrcdLockout))

        val overlay = ZoneLabelBadgeOverlay(density = 2.0f)
        val rfBadge = ZoneLabelBadgeOverlay.fromRadarCluster(
            HeatMapCluster(
                id = "c1",
                centerLat = 42.31,
                centerLng = -83.05,
                roadName = "I-94",
                encounterCount = 4,
                threatScore = 88.0,
                dominantBand = RadarBand.KA,
                dominantFrequencyGhz = 34.72,
                dominantTags = emptyList(),
                peakHoursSummary = "8 AM",
                latestAiExplanation = null,
                encounters = emptyList()
            )
        )
        val spatialBadge = ZoneLabelBadgeOverlay.fromSpatialCluster(
            HeatmapSpatialCluster(
                id = "sp1",
                centerLat = 42.32,
                centerLng = -83.05,
                roadName = "I-94",
                totalSessionCount = 5,
                activeSessionCount = 5,
                mutedSessionCount = 0,
                dominantBand = RadarBand.MRCD,
                signatures = listOf(
                    HeatmapClusterSignature(
                        id = "sig1",
                        band = RadarBand.MRCD,
                        frequencyGhz = 24.10,
                        displayLabel = "MRCD 24.100",
                        sessionCount = 5,
                        avgPeakStrengthTen = 6.0,
                        maxPeakStrengthTen = 8,
                        avgBearingDeg = 0.0,
                        isProtected = false,
                        canGeofenceMute = true,
                        isMuted = false,
                        matchedZone = null,
                        lastSeenMs = 100L,
                        encounters = emptyList()
                    )
                ),
                peakHoursSummary = "5 PM",
                lastSeenMs = 100L
            )
        )
        val sabreBadge = ZoneLabelBadgeOverlay.fromSabreZone(
            SabreHeatZone(
                id = "sz1",
                centerLat = 42.33,
                centerLng = -83.05,
                roadName = "I-94",
                totalReports = 6,
                trapScore = 85.0,
                dominantType = SabreAlertType.POLICE,
                lastSeenMs = 100L
            )
        )
        val sabreGrpBadge = ZoneLabelBadgeOverlay.fromSabreGroup(
            HeatmapAlertGroup(
                id = "sg1",
                source = AlertSource.SABRE,
                centerLat = 42.34,
                centerLng = -83.05,
                roadName = "I-94",
                hitCount = 3,
                sabreType = SabreAlertType.CAMERA
            )
        )
        val lockoutBadge = ZoneLabelBadgeOverlay.fromLockoutZone(kLockout)

        assertEquals("Ka 34.7", rfBadge.label)
        assertEquals("MRCD", spatialBadge.label)
        assertEquals("POLICE", sabreBadge.label)
        assertEquals("CAM", sabreGrpBadge.label)
        assertEquals("LOCKOUT", lockoutBadge.label)

        assertTrue(overlay.updateBadges(listOf(lockoutBadge, rfBadge, sabreBadge, spatialBadge, sabreGrpBadge)))
        assertEquals("Highest-priority Ka 34.7 badge should sort first", "Ka 34.7", overlay.currentBadges().first().label)

        // P2-4: Passing the same badges in unsorted order must NOT trigger redundant redraw
        assertFalse(
            "Equivalent unsorted badge list must return false (no redundant redraw)",
            overlay.updateBadges(listOf(sabreGrpBadge, lockoutBadge, spatialBadge, sabreBadge, rfBadge))
        )

        // P2-4: Equal-priority badges must tie-break deterministically by id
        val bA = ZoneLabelBadgeOverlay.ZoneBadge("zone_a", 42.31, -83.05, "POLICE", ZoneLabelBadgeOverlay.BadgeStyle.SABRE_POLICE, priority = 70)
        val bB = ZoneLabelBadgeOverlay.ZoneBadge("zone_b", 42.32, -83.05, "POLICE", ZoneLabelBadgeOverlay.BadgeStyle.SABRE_POLICE, priority = 70)
        overlay.updateBadges(listOf(bB, bA))
        assertEquals(listOf("zone_a", "zone_b"), overlay.currentBadges().map { it.id })
    }

    @Test
    fun `AheadFilter rejects NaN coordinates and skips zero-length degenerate route segments`() {
        assertEquals(180.0, AheadFilter.shortestCircularAngleDiffDeg(Double.NaN, 90.0), 0.001)
        assertEquals(180.0, AheadFilter.shortestCircularAngleDiffDeg(90.0, Double.POSITIVE_INFINITY), 0.001)

        val nanAlert = roadAlert("nan_h", SabreAlertType.HAZARD, Double.NaN, -83.05, "Corrupt", 90.0)
        val nanPolice = roadAlert("nan_p", SabreAlertType.POLICE, 42.31, Double.NaN, "Corrupt Police", 90.0)
        assertFalse(AheadFilter.shouldRetainAlertByDirection(nanAlert, emptyList(), 90.0))
        assertFalse(AheadFilter.shouldRetainAlertByDirection(nanPolice, emptyList(), 90.0))

        // Eastbound route starting with duplicate zero-length vertex -> bearing must be ~90° East, NOT 0° North
        val routeWithZeroSeg = listOf(
            LatLngPoint(42.3000, -83.0500),
            LatLngPoint(42.3000, -83.0500), // zero-length degenerate segment
            LatLngPoint(42.3000, -83.0300)  // eastbound (~90 deg)
        )
        val match = AheadFilter.nearestRouteSegmentBearingAndDistance(LatLngPoint(42.3000, -83.0499), routeWithZeroSeg)
        assertNotNull(match)
        assertTrue("Degenerate zero-length segment must be skipped (got ${match!!.first}°)", abs(match.first - 90.0) < 2.0)

        val eastboundHazard = roadAlert("h_eb", SabreAlertType.HAZARD, 42.3000, -83.0499, "Debris EB", 90.0)
        val northboundHazard = roadAlert("h_nb", SabreAlertType.HAZARD, 42.3000, -83.0499, "Debris NB", 0.0)
        assertTrue(AheadFilter.shouldRetainAlertByDirection(eastboundHazard, routeWithZeroSeg, 90.0))
        assertFalse(AheadFilter.shouldRetainAlertByDirection(northboundHazard, routeWithZeroSeg, 90.0))
    }

    // ── Synthetic Mapbox Vector Tile v2 Protobuf Builder ──

    private fun buildSyntheticMvtTile(): ByteArray {
        val out = ByteArrayOutputStream()

        // Layer 1: "transportation" with I-94 (motorway), Michigan Ave (primary), Maple Ct (residential - suppressed)
        val transportLayer = buildMvtLayer(
            name = "transportation",
            keys = listOf("ref", "name", "class"),
            values = listOf("I-94", "motorway", "Michigan Ave", "primary", "Maple Ct", "residential"),
            features = listOf(
                MvtFeatureSpec(geomType = 2, tags = listOf(0, 0, 2, 1), x = 2048, y = 2048),
                MvtFeatureSpec(geomType = 2, tags = listOf(1, 2, 2, 3), x = 1500, y = 1800),
                MvtFeatureSpec(geomType = 2, tags = listOf(1, 4, 2, 5), x = 1000, y = 1200)
            )
        )
        writeLengthDelimited(out, fieldNumber = 3, payload = transportLayer)

        // Layer 2: "transit" (suppressed)
        val transitLayer = buildMvtLayer(
            name = "transit",
            keys = listOf("name", "class"),
            values = listOf("Union Station", "primary"),
            features = listOf(MvtFeatureSpec(geomType = 1, tags = listOf(0, 0, 1, 1), x = 2048, y = 2048))
        )
        writeLengthDelimited(out, fieldNumber = 3, payload = transitLayer)

        // Layer 3: "poi_label" (suppressed)
        val poiLayer = buildMvtLayer(
            name = "poi_label",
            keys = listOf("name", "class"),
            values = listOf("Corner Coffee", "primary"),
            features = listOf(MvtFeatureSpec(geomType = 1, tags = listOf(0, 0, 1, 1), x = 2200, y = 2200))
        )
        writeLengthDelimited(out, fieldNumber = 3, payload = poiLayer)

        // Layer 4: "place_neighborhood" (suppressed)
        val neighborhoodLayer = buildMvtLayer(
            name = "place_neighborhood",
            keys = listOf("name", "class"),
            values = listOf("Midtown", "primary"),
            features = listOf(MvtFeatureSpec(geomType = 1, tags = listOf(0, 0, 1, 1), x = 2500, y = 2500))
        )
        writeLengthDelimited(out, fieldNumber = 3, payload = neighborhoodLayer)

        return out.toByteArray()
    }

    private data class MvtFeatureSpec(val geomType: Int, val tags: List<Int>, val x: Int, val y: Int)

    private fun buildMvtLayer(
        name: String,
        keys: List<String>,
        values: List<String>,
        features: List<MvtFeatureSpec>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        writeLengthDelimited(out, 1, name.toByteArray(Charsets.UTF_8))
        for (f in features) {
            val featBuf = ByteArrayOutputStream()
            // tags (field 2, packed varints)
            val tagsBuf = ByteArrayOutputStream()
            f.tags.forEach { writeVarint(tagsBuf, it.toLong()) }
            writeLengthDelimited(featBuf, 2, tagsBuf.toByteArray())
            // type (field 3, varint)
            writeVarint(featBuf, (3L shl 3) or 0L)
            writeVarint(featBuf, f.geomType.toLong())
            // geometry (field 4, packed: MoveTo(1) + zigzag(x) + zigzag(y))
            val geomBuf = ByteArrayOutputStream()
            writeVarint(geomBuf, ((1 shl 3) or 1).toLong())
            writeVarint(geomBuf, zigzagEncode(f.x).toLong())
            writeVarint(geomBuf, zigzagEncode(f.y).toLong())
            writeLengthDelimited(featBuf, 4, geomBuf.toByteArray())
            writeLengthDelimited(out, 2, featBuf.toByteArray())
        }
        keys.forEach { writeLengthDelimited(out, 3, it.toByteArray(Charsets.UTF_8)) }
        values.forEach { v ->
            val valBuf = ByteArrayOutputStream()
            writeLengthDelimited(valBuf, 1, v.toByteArray(Charsets.UTF_8))
            writeLengthDelimited(out, 4, valBuf.toByteArray())
        }
        // extent = 4096 (field 5)
        writeVarint(out, (5L shl 3) or 0L)
        writeVarint(out, 4096L)
        return out.toByteArray()
    }

    private fun zigzagEncode(n: Int): Int = (n shl 1) xor (n shr 31)

    private fun writeLengthDelimited(out: ByteArrayOutputStream, fieldNumber: Int, payload: ByteArray) {
        writeVarint(out, (fieldNumber.toLong() shl 3) or 2L)
        writeVarint(out, payload.size.toLong())
        out.write(payload)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while ((v and -128L) != 0L) {
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
        out.write(v.toInt() and 0x7F)
    }

    private fun makeLocation(lat: Double, lng: Double, bearing: Float): Location {
        return Location("gps").apply {
            latitude = lat
            longitude = lng
            this.bearing = bearing
            accuracy = 6f
        }
    }
}
