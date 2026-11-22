package com.example.sabre

import android.location.Location
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.RoadAlert
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spatial filtering engine ("Ahead on My Road").
 *
 * Mode 1 (Active Route Corridor): Projects alerts onto the remaining upcoming route polyline
 * ahead of the car. Retains alerts within [corridorWidthMeters] lateral offset and
 * 0.0..[lookaheadMiles] along the route.
 *
 * Mode 2 (Cruise Heading Cone): When no route is plotted and the car is moving (> 5 mph)
 * with a valid GPS bearing, retains alerts within [lookaheadMiles] and ±30° of heading.
 */
object AheadFilter {

    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val METERS_PER_MILE = 1_609.344
    private const val CRUISE_CONE_HALF_ANGLE_DEG = 30.0
    private const val MIN_CRUISE_SPEED_MPS = 2.2352 // ~5 mph

    data class FilterResult(
        val alerts: List<RoadAlert>,
        val mode: FilterMode
    )

    fun filterAhead(
        carLocation: Location?,
        routePoints: List<LatLngPoint>,
        rawAlerts: List<RoadAlert>,
        corridorWidthMeters: Double = 45.0,
        lookaheadMiles: Double = 5.0
    ): FilterResult {
        if (carLocation == null) {
            return FilterResult(emptyList(), FilterMode.NO_FIX)
        }

        val speedMps = if (carLocation.hasSpeed()) carLocation.speed.toDouble() else 0.0
        val bearingDeg = if (carLocation.hasBearing()) carLocation.bearing.toDouble() else null

        return filterAheadPoints(
            carPoint = LatLngPoint(carLocation.latitude, carLocation.longitude),
            bearingDeg = bearingDeg,
            speedMps = speedMps,
            routePoints = routePoints,
            rawAlerts = rawAlerts,
            corridorWidthMeters = corridorWidthMeters,
            lookaheadMiles = lookaheadMiles
        )
    }

    fun filterAheadPoints(
        carPoint: LatLngPoint,
        bearingDeg: Double?,
        speedMps: Double,
        routePoints: List<LatLngPoint>,
        rawAlerts: List<RoadAlert>,
        corridorWidthMeters: Double = 45.0,
        lookaheadMiles: Double = 5.0
    ): FilterResult {
        val maxLookaheadMeters = lookaheadMiles * METERS_PER_MILE

        if (routePoints.size >= 2) {
            val filtered = filterAlongRoute(
                carPt = carPoint,
                route = routePoints,
                alerts = rawAlerts,
                maxCorridorMeters = corridorWidthMeters,
                maxLookaheadMeters = maxLookaheadMeters
            )
            return FilterResult(filtered, FilterMode.ROUTE_CORRIDOR)
        }

        if (bearingDeg != null && speedMps >= MIN_CRUISE_SPEED_MPS) {
            val filtered = filterByHeadingCone(
                carPt = carPoint,
                bearingDeg = bearingDeg,
                alerts = rawAlerts,
                maxLookaheadMeters = maxLookaheadMeters
            )
            return FilterResult(filtered, FilterMode.CRUISE_CONE)
        }

        // Parked or no valid heading yet without a route: show nothing ahead on road
        return FilterResult(emptyList(), FilterMode.CRUISE_CONE)
    }

    /**
     * Projects [point] onto [route] and returns Pair(cumulativeDistanceAlongRouteMeters, lateralMeters),
     * or null if route has fewer than 2 points.
     */
    fun projectOntoRoute(
        point: LatLngPoint,
        route: List<LatLngPoint>
    ): Pair<Double, Double>? {
        if (route.size < 2) return null
        var bestLateral = Double.MAX_VALUE
        var bestProgress = 0.0
        var cumMeters = 0.0
        for (i in 0 until route.size - 1) {
            val segLen = haversineMeters(route[i], route[i + 1])
            val (perpDist, t) = pointToSegmentMeters(point, route[i], route[i + 1])
            if (perpDist < bestLateral) {
                bestLateral = perpDist
                bestProgress = cumMeters + t * segLen
            }
            cumMeters += segLen
        }
        return bestProgress to bestLateral
    }

    /**
     * Returns signed distance ahead along [route] from [carPt] to [targetPt], or null if route < 2 pts.
     * Negative values mean [targetPt] is behind [carPt] along the route.
     */
    fun signedRouteAheadMeters(
        carPt: LatLngPoint,
        targetPt: LatLngPoint,
        route: List<LatLngPoint>
    ): Pair<Double, Double>? {
        val (carProgress, _) = projectOntoRoute(carPt, route) ?: return null
        val (targetProgress, targetLateral) = projectOntoRoute(targetPt, route) ?: return null
        return (targetProgress - carProgress) to targetLateral
    }

    private fun filterAlongRoute(
        carPt: LatLngPoint,
        route: List<LatLngPoint>,
        alerts: List<RoadAlert>,
        maxCorridorMeters: Double,
        maxLookaheadMeters: Double
    ): List<RoadAlert> {
        if (route.size < 2) return emptyList()

        val cumDist = DoubleArray(route.size)
        for (i in 1 until route.size) {
            cumDist[i] = cumDist[i - 1] + haversineMeters(route[i - 1], route[i])
        }

        // Exact vehicle progress along the route polyline (eliminates same-segment behind-car leakage)
        var bestCarLateral = Double.MAX_VALUE
        var carProgressMeters = 0.0
        for (i in 0 until route.size - 1) {
            val (perp, t) = pointToSegmentMeters(carPt, route[i], route[i + 1])
            if (perp < bestCarLateral) {
                bestCarLateral = perp
                val segLen = cumDist[i + 1] - cumDist[i]
                carProgressMeters = cumDist[i] + t * segLen
            }
        }

        return alerts.mapNotNull { alert ->
            val pt = LatLngPoint(alert.lat, alert.lng)
            var bestLateral = Double.MAX_VALUE
            var bestAlertProgress = -1.0

            for (i in 0 until route.size - 1) {
                val (perpDist, t) = pointToSegmentMeters(pt, route[i], route[i + 1])
                if (perpDist < bestLateral) {
                    bestLateral = perpDist
                    val segLen = cumDist[i + 1] - cumDist[i]
                    bestAlertProgress = cumDist[i] + t * segLen
                }
            }

            val signedAhead = bestAlertProgress - carProgressMeters
            // Strictly ahead along route (>= 20m forward) so behind/passed alerts are excluded
            if (bestLateral <= maxCorridorMeters && signedAhead in 20.0..maxLookaheadMeters) {
                alert.copy(
                    distanceMiles = signedAhead / METERS_PER_MILE,
                    lateralMeters = bestLateral
                )
            } else {
                null
            }
        }.sortedBy { it.distanceMiles }
    }

    private fun filterByHeadingCone(
        carPt: LatLngPoint,
        bearingDeg: Double,
        alerts: List<RoadAlert>,
        maxLookaheadMeters: Double
    ): List<RoadAlert> {
        return alerts.mapNotNull { alert ->
            val alertPt = LatLngPoint(alert.lat, alert.lng)
            val dist = haversineMeters(carPt, alertPt)
            if (dist < 20.0 || dist > maxLookaheadMeters) return@mapNotNull null

            val bearingToAlert = bearingDegrees(carPt, alertPt)
            val angleDiff = abs(((bearingToAlert - bearingDeg + 540.0) % 360.0) - 180.0)
            if (angleDiff <= CRUISE_CONE_HALF_ANGLE_DEG) {
                alert.copy(
                    distanceMiles = dist / METERS_PER_MILE,
                    lateralMeters = dist * sin(Math.toRadians(angleDiff))
                )
            } else {
                null
            }
        }.sortedBy { it.distanceMiles }
    }

    fun haversineMeters(a: LatLngPoint, b: LatLngPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val sinDLat = sin(dLat / 2.0)
        val sinDLng = sin(dLng / 2.0)
        val h = sinDLat * sinDLat + cos(lat1) * cos(lat2) * sinDLng * sinDLng
        val c = 2.0 * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
        return EARTH_RADIUS_METERS * c
    }

    fun bearingDegrees(from: LatLngPoint, to: LatLngPoint): Double {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLng = Math.toRadians(to.lng - from.lng)
        val y = sin(dLng) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
        val deg = Math.toDegrees(atan2(y, x))
        return (deg + 360.0) % 360.0
    }

    /**
     * Projects point [p] onto segment [a]-[b] in local equirectangular tangent space.
     * Returns Pair(perpendicularMeters, normalizedProjectionT in 0.0..1.0).
     */
    fun pointToSegmentMeters(
        p: LatLngPoint,
        a: LatLngPoint,
        b: LatLngPoint
    ): Pair<Double, Double> {
        val refLatRad = Math.toRadians((a.lat + b.lat) * 0.5)
        val metersPerDegLat = 111_132.92
        val metersPerDegLng = 111_412.84 * cos(refLatRad)

        val ax = 0.0
        val ay = 0.0
        val bx = (b.lng - a.lng) * metersPerDegLng
        val by = (b.lat - a.lat) * metersPerDegLat
        val px = (p.lng - a.lng) * metersPerDegLng
        val py = (p.lat - a.lat) * metersPerDegLat

        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-6) {
            return hypotDist(px, py) to 0.0
        }
        val t = ((px * dx + py * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = t * dx
        val projY = t * dy
        return hypotDist(px - projX, py - projY) to t
    }

    private fun hypotDist(dx: Double, dy: Double): Double = sqrt(dx * dx + dy * dy)
}
