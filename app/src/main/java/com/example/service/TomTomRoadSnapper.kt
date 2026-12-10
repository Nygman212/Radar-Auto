package com.example.service

import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Two-tier TomTom road-network snapping helper for both planned cyan routes and driven orange
 * breadcrumb trails:
 *
 * 1. **Active Navigation (Local Route-Curve Snap — zero API cost)**:
 *    Projects consecutive GPS points onto the active TomTom route polyline. When both endpoints
 *    lie within [MAX_ACTIVE_ROUTE_SNAP_METERS] (`45m`), extracts the exact intermediate vertices
 *    of the TomTom route curve so driven breadcrumbs follow highway ramps and curves cleanly.
 * 2. **Free-Driving (TomTom Snap to Roads REST API `/snapToRoads/1`)**:
 *    Batches buffered raw GPS fixes (`points`, `headings`, ISO-8601 `timestamps`) and posts to
 *    TomTom's Snap to Roads endpoint, returning road-aligned GeoJSON `LineString` coordinates
 *    with graceful fallback when offline or API key unconfigured.
 */
object TomTomRoadSnapper {

    const val SNAP_TO_ROADS_BASE_URL: String = "https://api.tomtom.com/snapToRoads/1"
    const val MAX_ACTIVE_ROUTE_SNAP_METERS: Double = 45.0
    const val MIN_FREE_DRIVE_BATCH_POINTS: Int = 4
    const val MAX_FREE_DRIVE_BATCH_POINTS: Int = 24
    private const val MIN_VERTEX_SPACING_METERS: Double = 1.5

    // Off-road 90-degree spur/hook filter thresholds (strips short detours into buildings/parking lots)
    private const val SPUR_SHARP_TURN_MIN_DEG: Double = 68.0
    private const val SPUR_MAX_EXCURSION_METERS: Double = 75.0
    private const val SPUR_CORRIDOR_REJOIN_MAX_ANGLE_DEG: Double = 38.0
    private const val SPUR_MAX_SPAN_VERTICES: Int = 5

    // Lateral & bearing spike rejection thresholds for snapped breadcrumb coordinates
    const val MAX_LATERAL_SPIKE_METERS: Double = 18.0
    const val MAX_BEARING_JUMP_DEG: Double = 45.0

    // Overpass & parallel-road snap hysteresis weights (equivalent lateral-meter penalties)
    private const val HEADING_PENALTY_PER_DEG_METERS: Double = 0.65
    private const val OPPOSITE_HEADING_REJECT_DEG: Double = 115.0
    private const val OVERPASS_MOTORWAY_HYSTERESIS_PENALTY_METERS: Double = 85.0
    private const val OVERPASS_SURFACE_HYSTERESIS_PENALTY_METERS: Double = 55.0
    private const val GRADE_ELEVATION_MISMATCH_PENALTY_METERS: Double = 45.0

    data class RawGpsFix(
        val lat: Double,
        val lng: Double,
        val headingDeg: Double?,
        val timestampMs: Long
    )

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    data class RouteProjection(
        val segmentIndex: Int,
        val t: Double,
        val snappedPoint: LatLngPoint,
        val progressMeters: Double,
        val lateralMeters: Double,
        val segmentBearingDeg: Double = 0.0,
        val compositeCostMeters: Double = lateralMeters,
        val isMotorwaySegment: Boolean = false
    )

    /**
     * Cleans redundant jitter vertices (`< 1.5m`) AND strips sharp 90-degree off-road polyline
     * spurs/hooks into adjacent buildings or parking lots while preserving legitimate highway
     * curves, intersections, ramps, and endpoints.
     */
    fun cleanPlannedRouteGeometry(points: List<LatLngPoint>): List<LatLngPoint> {
        if (points.size <= 2) return points
        val despaced = ArrayList<LatLngPoint>(points.size)
        despaced.add(points.first())
        var lastKept = points.first()
        for (i in 1 until points.lastIndex) {
            val pt = points[i]
            if (!pt.lat.isFinite() || !pt.lng.isFinite()) continue
            if (AheadFilter.haversineMeters(lastKept, pt) >= MIN_VERTEX_SPACING_METERS) {
                despaced.add(pt)
                lastKept = pt
            }
        }
        val end = points.last()
        if (AheadFilter.haversineMeters(lastKept, end) >= 0.25 || despaced.size == 1) {
            despaced.add(end)
        }
        return filterOffRoadSpurs(despaced)
    }

    /**
     * Removes sharp ~90-degree off-road polyline spurs/hooks into adjacent buildings or parking lots
     * where a short lateral excursion (`<= 75 m`) juts perpendicularly off the road axis and then
     * snaps back onto the original corridor heading.
     */
    fun filterOffRoadSpurs(points: List<LatLngPoint>): List<LatLngPoint> {
        if (points.size < 4) return points
        val out = ArrayList<LatLngPoint>(points.size)
        out.add(points[0])

        var i = 1
        while (i < points.lastIndex) {
            val prev = out.last()
            val cur = points[i]
            val segInLen = AheadFilter.haversineMeters(prev, cur)
            var skippedSpur = false

            // Only evaluate potential short lateral hooks when we have an incoming corridor axis
            if (out.size >= 2 && segInLen in 2.0..SPUR_MAX_EXCURSION_METERS) {
                val approachBearing = AheadFilter.bearingDegrees(out[out.size - 2], prev)
                val hookBearing = AheadFilter.bearingDegrees(prev, cur)
                val entryTurnDeg = AheadFilter.shortestCircularAngleDiffDeg(approachBearing, hookBearing)

                if (entryTurnDeg >= SPUR_SHARP_TURN_MIN_DEG) {
                    val maxLookahead = minOf(points.lastIndex, i + SPUR_MAX_SPAN_VERTICES)
                    var excursionLen = segInLen
                    for (j in (i + 1)..maxLookahead) {
                        excursionLen += AheadFilter.haversineMeters(points[j - 1], points[j])
                        if (excursionLen > SPUR_MAX_EXCURSION_METERS * 2.2) break

                        val rejoinPt = points[j]
                        val chordLen = AheadFilter.haversineMeters(prev, rejoinPt)
                        if (chordLen < 1.0) {
                            // Exact out-and-back spike into a building/driveway
                            i = j + 1
                            skippedSpur = true
                            break
                        }
                        val chordBearing = AheadFilter.bearingDegrees(prev, rejoinPt)
                        val corridorAlignDeg = AheadFilter.shortestCircularAngleDiffDeg(approachBearing, chordBearing)
                        val exitTurnDeg = AheadFilter.shortestCircularAngleDiffDeg(
                            AheadFilter.bearingDegrees(points[j - 1], rejoinPt),
                            if (j < points.lastIndex) AheadFilter.bearingDegrees(rejoinPt, points[j + 1]) else approachBearing
                        )
                        val returnsToAxis = corridorAlignDeg <= SPUR_CORRIDOR_REJOIN_MAX_ANGLE_DEG &&
                            (exitTurnDeg >= SPUR_SHARP_TURN_MIN_DEG * 0.75 || excursionLen > chordLen * 1.45)

                        if (returnsToAxis) {
                            // Verify every intermediate vertex between prev and rejoinPt is a short lateral spur
                            var maxPerp = 0.0
                            for (k in i until j) {
                                val (perp, _) = AheadFilter.pointToSegmentMeters(points[k], prev, rejoinPt)
                                if (perp > maxPerp) maxPerp = perp
                            }
                            if (maxPerp in 4.0..SPUR_MAX_EXCURSION_METERS) {
                                i = j
                                skippedSpur = true
                                break
                            }
                        }
                    }
                }
            }

            if (!skippedSpur) {
                out.add(cur)
                i++
            }
        }

        val lastPt = points.last()
        if (out.isEmpty() || AheadFilter.haversineMeters(out.last(), lastPt) >= 0.25) {
            out.add(lastPt)
        }
        return if (out.size >= 2) out else points
    }

    /**
     * Validates a road-snapped breadcrumb polyline against the vehicle's current travel vector
     * ([travelStart] -> [travelEnd]) and measured heading/yaw:
     * - Rejects any snapped vertex whose perpendicular offset from the vehicle's travel vector
     *   exceeds [maxLateralOffsetMeters] (`18 m`), preventing off-ramp snaps and 35m+ sideways cliffs.
     * - Rejects any snapped segment whose bearing jumps `> [maxBearingJumpDeg]` (`45°`) without
     *   matching vehicle yaw.
     *
     * Returns `null` when a spike is detected so callers fall back cleanly to smoothed GNSS.
     */
    fun filterSnappedPathSpikes(
        snappedPath: List<LatLngPoint>,
        travelStart: LatLngPoint,
        travelEnd: LatLngPoint,
        previousHeadingDeg: Double? = null,
        currentHeadingDeg: Double? = null,
        maxLateralOffsetMeters: Double = MAX_LATERAL_SPIKE_METERS,
        maxBearingJumpDeg: Double = MAX_BEARING_JUMP_DEG
    ): List<LatLngPoint>? {
        if (snappedPath.size < 2) return null
        val travelSpanMeters = AheadFilter.haversineMeters(travelStart, travelEnd)
        val travelBearingDeg = if (travelSpanMeters >= 2.0) {
            AheadFilter.bearingDegrees(travelStart, travelEnd)
        } else {
            currentHeadingDeg ?: previousHeadingDeg
        }
        val vehicleYawDeg = if (previousHeadingDeg != null && previousHeadingDeg.isFinite() &&
            currentHeadingDeg != null && currentHeadingDeg.isFinite()
        ) {
            AheadFilter.shortestCircularAngleDiffDeg(previousHeadingDeg, currentHeadingDeg)
        } else {
            0.0
        }

        // 1. Reject any snapped vertex displaced > 18m perpendicularly from the vehicle travel vector
        for (pt in snappedPath) {
            if (!pt.lat.isFinite() || !pt.lng.isFinite()) return null
            val perpOffset = if (travelSpanMeters >= 2.0) {
                AheadFilter.pointToSegmentMeters(pt, travelStart, travelEnd).first
            } else {
                AheadFilter.haversineMeters(pt, travelEnd)
            }
            if (!perpOffset.isFinite() || perpOffset > maxLateralOffsetMeters) {
                return null
            }
        }

        // 2. Reject any snapped segment bearing jump > 45° that is not explained by vehicle yaw
        val refBearings = buildList {
            if (travelBearingDeg != null && travelBearingDeg.isFinite()) add(travelBearingDeg)
            if (previousHeadingDeg != null && previousHeadingDeg.isFinite()) add(previousHeadingDeg)
            if (currentHeadingDeg != null && currentHeadingDeg.isFinite()) add(currentHeadingDeg)
        }
        if (refBearings.isNotEmpty()) {
            var prevSegBearing: Double? = null
            for (i in 0 until snappedPath.lastIndex) {
                val a = snappedPath[i]
                val b = snappedPath[i + 1]
                if (AheadFilter.haversineMeters(a, b) < 2.0) continue
                val segBearing = AheadFilter.bearingDegrees(a, b)
                val minDiffToVehicle = refBearings.minOf { ref ->
                    AheadFilter.shortestCircularAngleDiffDeg(segBearing, ref)
                }
                if (minDiffToVehicle > maxBearingJumpDeg) {
                    return null
                }
                if (prevSegBearing != null) {
                    val internalTurn = AheadFilter.shortestCircularAngleDiffDeg(prevSegBearing, segBearing)
                    if (internalTurn > maxBearingJumpDeg && internalTurn > (vehicleYawDeg + 20.0)) {
                        return null
                    }
                }
                prevSegBearing = segBearing
            }
        }

        return snappedPath
    }

    /**
     * Heading-, road-class-, and elevation-weighted route projection implementing the
     * Overpass Snap Guard so driving on a surface street beneath or parallel to a motorway
     * (e.g., North State Street under I-95 S) does not prematurely snap onto the highway.
     */
    fun projectWithOverpassGuard(
        point: LatLngPoint,
        route: List<LatLngPoint>,
        headingDeg: Double? = null,
        motorwayPointRanges: List<IntRange> = emptyList(),
        currentRoadTier: OverpassRoadTier = OverpassRoadTier.UNKNOWN,
        traversedRampLink: Boolean = false,
        elevationDeltaMeters: Double? = null,
        minSegmentIndex: Int = 0
    ): RouteProjection? {
        if (route.size < 2) return null
        var bestCost = Double.MAX_VALUE
        var bestProjection: RouteProjection? = null
        var cumMeters = 0.0
        val safeMinIdx = minSegmentIndex.coerceIn(0, (route.lastIndex - 1).coerceAtLeast(0))

        for (i in 0 until route.lastIndex) {
            val a = route[i]
            val b = route[i + 1]
            val segLen = AheadFilter.haversineMeters(a, b)
            if (i >= safeMinIdx && segLen >= 0.25) {
                val (perpDist, t) = AheadFilter.pointToSegmentMeters(point, a, b)
                val segBearing = AheadFilter.bearingDegrees(a, b)
                val isMotorwaySeg = motorwayPointRanges.any { i in it || (i + 1) in it }

                var cost = perpDist

                // 1. Heading alignment weight
                if (headingDeg != null && headingDeg.isFinite()) {
                    val angleDelta = AheadFilter.shortestCircularAngleDiffDeg(headingDeg, segBearing)
                    if (angleDelta > OPPOSITE_HEADING_REJECT_DEG) {
                        cost += 220.0 + angleDelta
                    } else if (angleDelta > 25.0) {
                        cost += (angleDelta - 25.0) * HEADING_PENALTY_PER_DEG_METERS
                    }
                }

                // 2. Road-class hysteresis (surface street vs. elevated motorway without ramp traversal)
                if (!traversedRampLink) {
                    if (currentRoadTier == OverpassRoadTier.SURFACE && isMotorwaySeg) {
                        cost += OVERPASS_MOTORWAY_HYSTERESIS_PENALTY_METERS
                    } else if (currentRoadTier == OverpassRoadTier.MOTORWAY && !isMotorwaySeg) {
                        cost += OVERPASS_SURFACE_HYSTERESIS_PENALTY_METERS
                    }
                }

                // 3. Elevation/grade-separation continuity penalty
                if (elevationDeltaMeters != null && elevationDeltaMeters.isFinite()) {
                    val flatGrade = abs(elevationDeltaMeters) < TbtStepWatchdog.GRADE_SEPARATION_DELTA_METERS
                    if (flatGrade && !traversedRampLink) {
                        if (currentRoadTier == OverpassRoadTier.SURFACE && isMotorwaySeg) {
                            cost += GRADE_ELEVATION_MISMATCH_PENALTY_METERS
                        } else if (currentRoadTier == OverpassRoadTier.MOTORWAY && !isMotorwaySeg) {
                            cost += GRADE_ELEVATION_MISMATCH_PENALTY_METERS * 0.65
                        }
                    }
                }

                if (cost < bestCost) {
                    bestCost = cost
                    val snapped = LatLngPoint(
                        lat = a.lat + (b.lat - a.lat) * t,
                        lng = a.lng + (b.lng - a.lng) * t
                    )
                    bestProjection = RouteProjection(
                        segmentIndex = i,
                        t = t,
                        snappedPoint = snapped,
                        progressMeters = cumMeters + t * segLen,
                        lateralMeters = perpDist,
                        segmentBearingDeg = segBearing,
                        compositeCostMeters = cost,
                        isMotorwaySegment = isMotorwaySeg
                    )
                }
            }
            cumMeters += segLen
        }

        return bestProjection
    }

    /**
     * Snaps a single driven segment ([start] -> [end]) onto [activeRoutePoints] when both fixes
     * lie within [maxLateralMeters] of the TomTom route polyline and respect heading/overpass
     * continuity.
     */
    fun snapSegmentToActiveRoute(
        start: LatLngPoint,
        end: LatLngPoint,
        activeRoutePoints: List<LatLngPoint>,
        maxLateralMeters: Double = MAX_ACTIVE_ROUTE_SNAP_METERS,
        headingDeg: Double? = null,
        motorwayPointRanges: List<IntRange> = emptyList(),
        currentRoadTier: OverpassRoadTier = OverpassRoadTier.UNKNOWN,
        traversedRampLink: Boolean = false
    ): List<LatLngPoint>? {
        if (activeRoutePoints.size < 2) return null
        val derivedHeading = headingDeg ?: run {
            if (AheadFilter.haversineMeters(start, end) >= 4.0) {
                AheadFilter.bearingDegrees(start, end)
            } else {
                null
            }
        }
        val pStart = projectWithOverpassGuard(
            point = start,
            route = activeRoutePoints,
            headingDeg = derivedHeading,
            motorwayPointRanges = motorwayPointRanges,
            currentRoadTier = currentRoadTier,
            traversedRampLink = traversedRampLink
        ) ?: return null
        val pEnd = projectWithOverpassGuard(
            point = end,
            route = activeRoutePoints,
            headingDeg = derivedHeading,
            motorwayPointRanges = motorwayPointRanges,
            currentRoadTier = currentRoadTier,
            traversedRampLink = traversedRampLink
        ) ?: return null

        if (pStart.lateralMeters > maxLateralMeters || pEnd.lateralMeters > maxLateralMeters) {
            return null
        }

        // Guard against wildly non-contiguous jumps across a looping route or overpass
        val alongDist = abs(pEnd.progressMeters - pStart.progressMeters)
        val straightDist = AheadFilter.haversineMeters(start, end)
        if (alongDist > maxOf(250.0, straightDist * 2.5)) {
            return null
        }

        val forward = pEnd.progressMeters >= pStart.progressMeters
        val out = ArrayList<LatLngPoint>(8)
        out.add(pStart.snappedPoint)

        if (forward) {
            for (vertexIdx in (pStart.segmentIndex + 1)..pEnd.segmentIndex) {
                val v = activeRoutePoints[vertexIdx]
                if (AheadFilter.haversineMeters(out.last(), v) >= MIN_VERTEX_SPACING_METERS) {
                    out.add(v)
                }
            }
        } else {
            for (vertexIdx in pStart.segmentIndex downTo (pEnd.segmentIndex + 1)) {
                val v = activeRoutePoints[vertexIdx]
                if (AheadFilter.haversineMeters(out.last(), v) >= MIN_VERTEX_SPACING_METERS) {
                    out.add(v)
                }
            }
        }

        if (AheadFilter.haversineMeters(out.last(), pEnd.snappedPoint) >= 0.5 || out.size == 1) {
            out.add(pEnd.snappedPoint)
        }
        val cleaned = filterOffRoadSpurs(out)
        return if (cleaned.size >= 2) cleaned else null
    }

    /**
     * Builds the TomTom Snap to Roads v1 POST URL requesting matched route LineString geometry
     * and projected points.
     */
    fun buildSnapToRoadsUrl(apiKey: String): String {
        val fields = "{projectedPoints{type,geometry{type,coordinates},properties{snapResult,routeIndex}},route{type,geometry{type,coordinates}}}"
        val encodedFields = java.net.URLEncoder.encode(fields, "UTF-8")
        return "$SNAP_TO_ROADS_BASE_URL?key=$apiKey&fields=$encodedFields&vehicleType=PassengerCar&measurementSystem=metric"
    }

    /**
     * Builds the TomTom Snap to Roads v1 JSON POST payload from raw free-driving GPS fixes.
     */
    fun buildSnapToRoadsRequestBody(fixes: List<RawGpsFix>): String {
        val pointsArray = JSONArray()
        fixes.take(MAX_FREE_DRIVE_BATCH_POINTS).forEach { fix ->
            val pointObj = JSONObject().apply {
                put("longitude", fix.lng)
                put("latitude", fix.lat)
            }
            val itemObj = JSONObject().apply {
                put("point", pointObj)
                if (fix.headingDeg != null && fix.headingDeg.isFinite()) {
                    put("heading", ((fix.headingDeg % 360.0) + 360.0) % 360.0)
                }
                put("timestamp", DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(fix.timestampMs)))
            }
            pointsArray.put(itemObj)
        }
        return JSONObject().apply {
            put("points", pointsArray)
        }.toString()
    }

    /**
     * Parses a TomTom Snap to Roads v1 JSON response into an ordered list of road-snapped
     * [LatLngPoint]s (with sharp 90° off-road spurs stripped), preferring the reconstructed
     * `route.features[].geometry.coordinates` LineString geometry and falling back to matched
     * `projectedPoints`.
     */
    fun parseSnapToRoadsResponse(rawJson: String): List<LatLngPoint> {
        if (rawJson.isBlank()) return emptyList()
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()

        val routePoints = ArrayList<LatLngPoint>()
        val routeObj = root.optJSONObject("route")
        val features = routeObj?.optJSONArray("features")
        if (features != null) {
            for (i in 0 until features.length()) {
                val feat = features.optJSONObject(i) ?: continue
                val geom = feat.optJSONObject("geometry") ?: continue
                val coords = geom.optJSONArray("coordinates") ?: continue
                for (j in 0 until coords.length()) {
                    val pair = coords.optJSONArray(j) ?: continue
                    if (pair.length() < 2) continue
                    val lng = pair.optDouble(0, Double.NaN)
                    val lat = pair.optDouble(1, Double.NaN)
                    if (lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0) {
                        val pt = LatLngPoint(lat, lng)
                        if (routePoints.isEmpty() || AheadFilter.haversineMeters(routePoints.last(), pt) >= 1.0) {
                            routePoints.add(pt)
                        }
                    }
                }
            }
        }
        if (routePoints.size >= 2) {
            return filterOffRoadSpurs(routePoints)
        }

        // Fallback: matched projectedPoints
        val projected = root.optJSONArray("projectedPoints") ?: return emptyList()
        val fallbackPoints = ArrayList<LatLngPoint>()
        for (i in 0 until projected.length()) {
            val feat = projected.optJSONObject(i) ?: continue
            val props = feat.optJSONObject("properties")
            val snapResult = props?.optString("snapResult", "").orEmpty()
            if (snapResult.isNotBlank() && !snapResult.equals("matched", ignoreCase = true)) {
                continue
            }
            val coords = feat.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            if (coords.length() < 2) continue
            val lng = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            if (lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0) {
                val pt = LatLngPoint(lat, lng)
                if (fallbackPoints.isEmpty() || AheadFilter.haversineMeters(fallbackPoints.last(), pt) >= 1.0) {
                    fallbackPoints.add(pt)
                }
            }
        }
        return if (fallbackPoints.size >= 2) filterOffRoadSpurs(fallbackPoints) else emptyList()
    }

    /**
     * Synchronously (on caller's IO dispatcher) posts a batch of free-driving GPS fixes to TomTom
     * Snap to Roads v1. Returns road-snapped points or `null` if unconfigured / offline / failed.
     */
    fun snapFreeDriveBatch(
        fixes: List<RawGpsFix>,
        apiKeyOverride: String? = null
    ): List<LatLngPoint>? {
        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown(TomTomEndpointFamily.ROAD_SNAP)) return null
        val cleanKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey()) ?: return null
        if (fixes.size < 2) return null

        val url = buildSnapToRoadsUrl(cleanKey)
        val body = buildSnapToRoadsRequestBody(fixes).toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .post(body)
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    if (apiKeyOverride == null && (response.code == 401 || response.code == 403)) {
                        MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.ROAD_SNAP)
                    }
                    return null
                }
                val raw = response.body?.string().orEmpty()
                val parsed = parseSnapToRoadsResponse(raw)
                parsed.takeIf { it.size >= 2 }
            }
        }.getOrNull()
    }
}
