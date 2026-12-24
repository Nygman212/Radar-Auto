package com.example.sabre

import android.location.Location
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spatial & directional filtering engine ("Ahead on My Road").
 *
 * Directional WzSabre Rule:
 * - **Bidirectional Police/Enforcement Exception:** Always retains `POLICE`, `SPEED_TRAP`, and
 *   `CAMERA` alerts regardless of heading so radar/speed traps on both sides of divided highways
 *   are displayed, logged to heatmaps, and scored.
 * - **Directional Filter for Other Alerts (`HAZARD`, `ACCIDENT`, `JAM`, `ROAD_CLOSED` /
 *   `CONSTRUCTION`, `WEATHER`, `OTHER`):** Compares reported alert heading (`magvar` / `direction`)
 *   against the nearest active route polyline segment bearing (or live vehicle GPS heading when
 *   free-driving) and discards alerts with circular angular difference > 45°.
 * - **Missing-Bearing Fallback:** Non-police alerts without a valid bearing are retained only if
 *   they snap within 25m of the active route polyline.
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
    const val MAX_DIRECTIONAL_ALERT_ANGLE_DEG: Double = 45.0
    const val MISSING_BEARING_ROUTE_SNAP_MAX_METERS: Double = 25.0

    data class FilterResult(
        val alerts: List<RoadAlert>,
        val mode: FilterMode
    )

    /**
     * Bidirectional Police / Enforcement exception: `POLICE`, `SPEED_TRAP`, and `CAMERA` alerts
     * are always retained regardless of travel heading.
     */
    fun isBidirectionalPoliceException(type: SabreAlertType): Boolean {
        return type == SabreAlertType.POLICE ||
            type == SabreAlertType.SPEED_TRAP ||
            type == SabreAlertType.CAMERA
    }

    /**
     * Shortest circular angular difference in degrees (`0.0..180.0`) between two bearings (`0..359°`):
     * `abs((((alertBearing - travelBearing + 540) % 360 + 360) % 360) - 180)`.
     */
    fun shortestCircularAngleDiffDeg(alertBearingDeg: Double, travelBearingDeg: Double): Double {
        if (!alertBearingDeg.isFinite() || !travelBearingDeg.isFinite()) return 180.0
        val raw = ((alertBearingDeg - travelBearingDeg + 540.0) % 360.0 + 360.0) % 360.0
        return abs(raw - 180.0)
    }

    /**
     * Finds the nearest segment on [route] to [point] and returns Pair(segmentBearingDeg, lateralMeters),
     * or null when [route] has fewer than 2 non-degenerate points.
     */
    fun nearestRouteSegmentBearingAndDistance(
        point: LatLngPoint,
        route: List<LatLngPoint>
    ): Pair<Double, Double>? {
        if (!point.lat.isFinite() || !point.lng.isFinite() || route.size < 2) return null
        var bestLateral = Double.MAX_VALUE
        var bestBearing = 0.0
        for (i in 0 until route.size - 1) {
            val a = route[i]
            val b = route[i + 1]
            if (!a.lat.isFinite() || !a.lng.isFinite() || !b.lat.isFinite() || !b.lng.isFinite()) continue
            if (haversineMeters(a, b) < 0.5) continue
            val (perpDist, _) = pointToSegmentMeters(point, a, b)
            if (perpDist < bestLateral) {
                bestLateral = perpDist
                bestBearing = bearingDegrees(a, b)
            }
        }
        return if (bestLateral < Double.MAX_VALUE) bestBearing to bestLateral else null
    }

    /**
     * Evaluates whether a single WzSabre [alert] passes directional filtering.
     */
    fun shouldRetainAlertByDirection(
        alert: RoadAlert,
        routePoints: List<LatLngPoint>,
        vehicleBearingDeg: Double?,
        maxAngleDiffDeg: Double = MAX_DIRECTIONAL_ALERT_ANGLE_DEG,
        missingBearingMaxRouteMeters: Double = MISSING_BEARING_ROUTE_SNAP_MAX_METERS
    ): Boolean {
        if (!alert.lat.isFinite() || !alert.lng.isFinite()) {
            return false
        }
        if (isBidirectionalPoliceException(alert.type)) {
            return true
        }

        val alertPt = LatLngPoint(alert.lat, alert.lng)
        val routeMatch = nearestRouteSegmentBearingAndDistance(alertPt, routePoints)
        val travelBearing = routeMatch?.first ?: vehicleBearingDeg?.takeIf { it.isFinite() }
        val alertBearing = alert.bearingDeg?.takeIf { it.isFinite() && it in 0.0..360.0 }

        if (alertBearing != null) {
            if (travelBearing == null) {
                // Without any route or GPS travel heading yet, retain only if snapped tightly to route
                return routeMatch != null && routeMatch.second <= missingBearingMaxRouteMeters
            }
            val diff = shortestCircularAngleDiffDeg(alertBearing, travelBearing)
            return diff <= maxAngleDiffDeg
        }

        // Non-police alert omits a valid bearing: retain only if it snaps within 25m of active route polyline
        return routeMatch != null && routeMatch.second <= missingBearingMaxRouteMeters
    }

    /**
     * Filters WzSabre alerts across ingestion, heatmap persistence, map markers, and Risk Score
     * so opposite-direction (`~180°`) and cross-street (`~90°`) non-police alerts are excluded
     * while bidirectional `POLICE` / `SPEED_TRAP` / `CAMERA` alerts are always retained.
     */
    fun filterAlertsByDirection(
        alerts: List<RoadAlert>,
        routePoints: List<LatLngPoint>,
        vehicleBearingDeg: Double?,
        maxAngleDiffDeg: Double = MAX_DIRECTIONAL_ALERT_ANGLE_DEG,
        missingBearingMaxRouteMeters: Double = MISSING_BEARING_ROUTE_SNAP_MAX_METERS
    ): List<RoadAlert> {
        if (alerts.isEmpty()) return emptyList()
        return alerts.filter { alert ->
            shouldRetainAlertByDirection(
                alert = alert,
                routePoints = routePoints,
                vehicleBearingDeg = vehicleBearingDeg,
                maxAngleDiffDeg = maxAngleDiffDeg,
                missingBearingMaxRouteMeters = missingBearingMaxRouteMeters
            )
        }
    }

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
        val directionallyValidAlerts = filterAlertsByDirection(
            alerts = rawAlerts,
            routePoints = routePoints,
            vehicleBearingDeg = bearingDeg
        )

        if (routePoints.size >= 2) {
            val filtered = filterAlongRoute(
                carPt = carPoint,
                route = routePoints,
                alerts = directionallyValidAlerts,
                maxCorridorMeters = corridorWidthMeters,
                maxLookaheadMeters = maxLookaheadMeters
            )
            return FilterResult(filtered, FilterMode.ROUTE_CORRIDOR)
        }

        if (bearingDeg != null && speedMps >= MIN_CRUISE_SPEED_MPS) {
            val filtered = filterByHeadingCone(
                carPt = carPoint,
                bearingDeg = bearingDeg,
                alerts = directionallyValidAlerts,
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

    const val PASS_DISTANCE_FEET: Double = 150.0
    const val PASS_DISTANCE_METERS: Double = PASS_DISTANCE_FEET / 3.2808399
    const val DIVERGE_INCREASE_FEET: Double = 150.0
    const val DIVERGE_INCREASE_METERS: Double = DIVERGE_INCREASE_FEET / 3.2808399

    /**
     * Computes the forward projection (dot-product component in meters along [headingDeg])
     * from [carPoint] to [targetPoint] in local tangent space.
     * Positive = ahead of current heading; Negative = behind current heading.
     */
    fun forwardDotProductMeters(
        carPoint: LatLngPoint,
        headingDeg: Double,
        targetPoint: LatLngPoint
    ): Double {
        if (!headingDeg.isFinite()) return 0.0
        val refLatRad = Math.toRadians((carPoint.lat + targetPoint.lat) * 0.5)
        val metersPerDegLat = 111_132.92
        val metersPerDegLng = 111_412.84 * cos(refLatRad)
        val dx = (targetPoint.lng - carPoint.lng) * metersPerDegLng
        val dy = (targetPoint.lat - carPoint.lat) * metersPerDegLat
        val hRad = Math.toRadians(headingDeg)
        val fwdX = sin(hRad)
        val fwdY = cos(hRad)
        return dx * fwdX + dy * fwdY
    }

    /**
     * Returns true when [alertPoint] remains within the active route corridor (or forward heading
     * cone in free-drive). Used on every GPS tick to auto-dismiss alerts once the driver turns
     * off-corridor or diverges away from an active Waze/SABRE hazard.
     */
    fun isAlertWithinActiveCorridorOrCone(
        alertPoint: LatLngPoint,
        carPoint: LatLngPoint,
        bearingDeg: Double?,
        speedMps: Double,
        routePoints: List<LatLngPoint>,
        corridorWidthMeters: Double = 45.0,
        lookaheadMiles: Double = 5.0
    ): Boolean {
        if (!alertPoint.lat.isFinite() || !alertPoint.lng.isFinite() ||
            !carPoint.lat.isFinite() || !carPoint.lng.isFinite()
        ) {
            return false
        }
        val maxLookaheadMeters = lookaheadMiles.coerceAtLeast(0.1) * METERS_PER_MILE
        val distMeters = haversineMeters(carPoint, alertPoint)
        if (distMeters > maxLookaheadMeters) return false

        if (routePoints.size >= 2) {
            val carProj = projectOntoRoute(carPoint, routePoints) ?: return false
            val alertProj = projectOntoRoute(alertPoint, routePoints) ?: return false
            val signedAhead = alertProj.first - carProj.first
            return carProj.second <= corridorWidthMeters &&
                alertProj.second <= corridorWidthMeters &&
                signedAhead in -PASS_DISTANCE_METERS..maxLookaheadMeters
        }

        if (bearingDeg != null && bearingDeg.isFinite()) {
            val bearingToAlert = bearingDegrees(carPoint, alertPoint)
            val angleDiff = shortestCircularAngleDiffDeg(bearingToAlert, bearingDeg)
            if (speedMps >= MIN_CRUISE_SPEED_MPS || angleDiff > CRUISE_CONE_HALF_ANGLE_DEG) {
                return angleDiff <= CRUISE_CONE_HALF_ANGLE_DEG
            }
        }
        return true
    }

    /**
     * Returns signed distance ahead along [route] from [carPt] to [targetPt], or null if route < 2 pts.
     * Negative values mean [targetPt] is behind [carPt] along the route.
     */
    fun signedRouteAheadMeters(
        carPt: LatLngPoint,
        targetPt: LatLngPoint,
        route: List<LatLngPoint>,
        routeProjection: RouteProjectionCache? = null,
        targetKey: String? = null
    ): Pair<Double, Double>? {
        if (routeProjection != null && routeProjection.route.size >= 2) {
            val (carProgress, _) = routeProjection.projectCarWindowed(carPt) ?: return null
            val (targetProgress, targetLateral) = (
                if (!targetKey.isNullOrBlank()) {
                    routeProjection.projectEventCached(targetKey, targetPt)
                } else {
                    routeProjection.projectUncached(targetPt)
                }
            ) ?: return null
            return (targetProgress - carProgress) to targetLateral
        }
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

/**
 * Pure-JVM per-route spatial projection cache that precomputes [cumulativeMeters] once per route,
 * memoizes static/quasi-static event projections by `(eventKey, latBits, lngBits)` in a bounded
 * LRU [LinkedHashMap], and tracks the vehicle's active route segment with a windowed scan
 * (`±windowSegments`) and automatic off-corridor full-scan fallback.
 */
class RouteProjectionCache(
    val route: List<LatLngPoint>,
    val routeSignature: Long = computeRouteSignature(route),
    private val maxMemoEntries: Int = 512
) {
    val cumulativeMeters: DoubleArray = DoubleArray(route.size)

    var projectionCount: Int = 0
        private set

    private var lastBestSegmentIndex: Int = -1
    private val effectiveMaxMemoEntries: Int = maxMemoEntries.coerceAtLeast(0)

    private data class MemoizedProjection(
        val latBits: Long,
        val lngBits: Long,
        val result: Pair<Double, Double>
    )

    private data class SegmentScanResult(
        val alongRouteMeters: Double,
        val lateralMeters: Double,
        val bestSegmentIndex: Int
    )

    private val eventMemo = LinkedHashMap<String, MemoizedProjection>(16, 0.75f, true)

    init {
        for (i in 1 until route.size) {
            cumulativeMeters[i] =
                cumulativeMeters[i - 1] + AheadFilter.haversineMeters(route[i - 1], route[i])
        }
    }

    fun projectEventCached(eventKey: String, pt: LatLngPoint): Pair<Double, Double>? {
        if (route.size < 2) return null
        val latBits = pt.lat.toRawBits()
        val lngBits = pt.lng.toRawBits()
        return synchronized(this) {
            if (effectiveMaxMemoEntries > 0) {
                val cached = eventMemo[eventKey]
                if (cached != null && cached.latBits == latBits && cached.lngBits == lngBits) {
                    return@synchronized cached.result
                }
            }
            val scanned = scanSegments(pt, 0, route.size - 2)
            val result = scanned.alongRouteMeters to scanned.lateralMeters
            if (effectiveMaxMemoEntries > 0) {
                eventMemo[eventKey] = MemoizedProjection(
                    latBits = latBits,
                    lngBits = lngBits,
                    result = result
                )
                while (eventMemo.size > effectiveMaxMemoEntries) {
                    val eldestKey = eventMemo.entries.iterator().next().key
                    eventMemo.remove(eldestKey)
                }
            }
            result
        }
    }

    fun projectCarWindowed(
        pt: LatLngPoint,
        windowSegments: Int = 60,
        fullScanLateralFallbackMeters: Double = 50.0
    ): Pair<Double, Double>? {
        if (route.size < 2) return null
        val maxSegmentIndex = route.size - 2
        return synchronized(this) {
            if (lastBestSegmentIndex < 0) {
                val full = scanSegments(pt, 0, maxSegmentIndex)
                lastBestSegmentIndex = full.bestSegmentIndex
                return@synchronized full.alongRouteMeters to full.lateralMeters
            }
            val safeWindow = windowSegments.coerceAtLeast(0)
            val startIdx = (lastBestSegmentIndex - safeWindow).coerceAtLeast(0)
            val endIdx = (lastBestSegmentIndex + safeWindow).coerceAtMost(maxSegmentIndex)
            val windowed = scanSegments(pt, startIdx, endIdx)
            if (windowed.lateralMeters > fullScanLateralFallbackMeters) {
                val full = scanSegments(pt, 0, maxSegmentIndex)
                lastBestSegmentIndex = full.bestSegmentIndex
                return@synchronized full.alongRouteMeters to full.lateralMeters
            }
            lastBestSegmentIndex = windowed.bestSegmentIndex
            windowed.alongRouteMeters to windowed.lateralMeters
        }
    }

    fun projectUncached(pt: LatLngPoint): Pair<Double, Double>? {
        if (route.size < 2) return null
        return synchronized(this) {
            val scanned = scanSegments(pt, 0, route.size - 2)
            scanned.alongRouteMeters to scanned.lateralMeters
        }
    }

    private fun scanSegments(
        pt: LatLngPoint,
        startSegmentIndex: Int,
        endSegmentIndexInclusive: Int
    ): SegmentScanResult {
        projectionCount += 1
        var bestLateral = Double.MAX_VALUE
        var bestProgress = 0.0
        var bestIndex = startSegmentIndex
        for (i in startSegmentIndex..endSegmentIndexInclusive) {
            val segLen = cumulativeMeters[i + 1] - cumulativeMeters[i]
            val (perpDist, t) = AheadFilter.pointToSegmentMeters(pt, route[i], route[i + 1])
            if (perpDist < bestLateral) {
                bestLateral = perpDist
                bestProgress = cumulativeMeters[i] + t * segLen
                bestIndex = i
            }
        }
        return SegmentScanResult(
            alongRouteMeters = bestProgress,
            lateralMeters = bestLateral,
            bestSegmentIndex = bestIndex
        )
    }

    companion object {
        fun computeRouteSignature(route: List<LatLngPoint>): Long {
            val n = route.size
            if (n == 0) return 0L
            val lastIdx = n - 1
            var h = mix64(0x517cc1b727220a95L, n.toLong())
            h = foldPoint(h, route[0])
            h = foldPoint(h, route[lastIdx / 4])
            h = foldPoint(h, route[lastIdx / 2])
            h = foldPoint(h, route[((lastIdx.toLong() * 3L) / 4L).toInt()])
            h = foldPoint(h, route[lastIdx])
            return h
        }

        private fun foldPoint(acc: Long, pt: LatLngPoint): Long {
            val h1 = mix64(acc, pt.lat.toRawBits())
            return mix64(h1, pt.lng.toRawBits())
        }

        private fun mix64(acc: Long, value: Long): Long {
            var z = (acc xor value) * 0x517cc1b727220a95L
            z = (z xor (z ushr 30)) * 0x2545f4914f6cdd1dL
            z = (z xor (z ushr 27)) * 0x4cf5ad432745937fL
            return z xor (z ushr 31)
        }
    }
}
