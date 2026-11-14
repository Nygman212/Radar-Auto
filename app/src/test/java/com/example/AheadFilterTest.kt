package com.example

import com.example.sabre.AheadFilter
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AheadFilterTest {

    @Test
    fun `route corridor keeps on-route alerts and rejects parallel frontage road and behind alerts`() {
        // Northbound route along ~122.0° W from 37.30 to 37.38 (~5.5 miles)
        val car = LatLngPoint(37.3100, -122.0000)
        val route = listOf(
            LatLngPoint(37.3000, -122.0000),
            LatLngPoint(37.3100, -122.0000),
            LatLngPoint(37.3400, -122.0000),
            LatLngPoint(37.3800, -122.0000)
        )

        val onRouteAhead = RoadAlert(
            id = "on_route",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Hidden",
            lat = 37.3250,
            lng = -122.0001, // ~9m off route
            timestampSec = 1000L
        )
        val frontageRoad = RoadAlert(
            id = "frontage",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Parallel street",
            lat = 37.3250,
            lng = -122.0015, // ~132m off route (> 45m corridor)
            timestampSec = 1000L
        )
        val behindCar = RoadAlert(
            id = "behind",
            type = SabreAlertType.HAZARD,
            label = "Hazard",
            description = "Behind",
            lat = 37.3020,
            lng = -122.0000,
            timestampSec = 1000L
        )

        val result = AheadFilter.filterAheadPoints(
            carPoint = car,
            bearingDeg = 0.0,
            speedMps = 30.0,
            routePoints = route,
            rawAlerts = listOf(frontageRoad, behindCar, onRouteAhead),
            corridorWidthMeters = 45.0,
            lookaheadMiles = 5.0
        )

        assertEquals(FilterMode.ROUTE_CORRIDOR, result.mode)
        assertEquals(1, result.alerts.size)
        assertEquals("on_route", result.alerts.first().id)
        assertTrue(result.alerts.first().distanceMiles > 0.5)
    }

    @Test
    fun `cruise heading cone retains forward alerts within 30 degrees and drops cross street alerts`() {
        val car = LatLngPoint(37.3100, -122.0000)
        val straightAhead = RoadAlert(
            id = "ahead",
            type = SabreAlertType.SPEED_TRAP,
            label = "Speed Trap",
            description = "Ahead",
            lat = 37.3250,
            lng = -122.0000, // 0 deg bearing
            timestampSec = 1000L
        )
        val eastCrossStreet = RoadAlert(
            id = "east",
            type = SabreAlertType.HAZARD,
            label = "Hazard",
            description = "Cross street",
            lat = 37.3100,
            lng = -121.9850, // 90 deg bearing
            timestampSec = 1000L
        )

        val result = AheadFilter.filterAheadPoints(
            carPoint = car,
            bearingDeg = 0.0,
            speedMps = 25.0, // > 5 mph
            routePoints = emptyList(),
            rawAlerts = listOf(eastCrossStreet, straightAhead),
            lookaheadMiles = 5.0
        )

        assertEquals(FilterMode.CRUISE_CONE, result.mode)
        assertEquals(listOf("ahead"), result.alerts.map { it.id })
    }
}
