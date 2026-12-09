package com.example.service

import android.content.Context
import android.location.Location
import com.example.db.RadarAlertDatabase
import com.example.db.RouteBreadcrumbDao
import com.example.db.RouteBreadcrumbEntity
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.RenderedBreadcrumbSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.floor

/**
 * Records driven route segments to local Room storage (`route_breadcrumbs`), enforces a strict
 * 7-day rolling retention window, and spatially aggregates repeated passes over the same ~35m
 * road corridor so frequent routes visually thicken and shift from muted slate-blue (1x) to
 * slate-teal/gold (2-3x) to warm amber (4x+) on the Android Auto map.
 */
class RouteBreadcrumbRepository(
    private val dao: RouteBreadcrumbDao
) {
    constructor(context: Context) : this(RadarAlertDatabase.getInstance(context).routeBreadcrumbDao())

    companion object {
        const val RETENTION_MS: Long = 7L * 24L * 60L * 60L * 1_000L
        const val MAX_STORAGE_BYTES: Long = 20L * 1_048_576L // 20 MB FIFO cap for breadcrumb/export history
        const val ESTIMATED_BYTES_PER_SEGMENT: Long = 160L
        const val MIN_SEGMENT_METERS: Double = 25.0
        const val MAX_GAP_DURATION_MS: Long = 30_000L // 30-second time gap split threshold
        const val MAX_GAP_DISTANCE_METERS: Double = 150.0 // 150-meter distance jump split threshold
        const val MAX_VALID_ACCURACY_METERS: Float = 35f // 35-meter horizontal GNSS accuracy threshold
        const val MAX_SEGMENT_METERS: Double = MAX_GAP_DISTANCE_METERS
        const val SUBDIVIDE_STEP_METERS: Double = 75.0
        const val MAX_STITCH_GAP_METERS: Double = 150.0
        const val MIN_RECORD_SPEED_MPH: Double = 5.0
        const val DEFAULT_SIMPLIFY_TOLERANCE_METERS: Double = 5.5
        const val ARCHIVED_SESSION_CUTOFF_AGE_MS: Long = 20L * 60L * 1_000L
        const val ACTIVE_ROUTE_MASK_RADIUS_METERS: Double = 20.0
        private const val CELL_DEGREES: Double = 0.00032 // ~35m latitude quantization
        private const val MAX_RENDERED_SEGMENTS: Int = 900
        private const val FREE_DRIVE_SNAP_MIN_INTERVAL_MS: Long = 5_000L

        /**
         * Prepends [anchor] onto [snappedPath] when the road-snapped batch starts 2–150 m away
         * from the preceding anchor so free-drive road-snap transitions never leave gaps in Room.
         */
        fun stitchPathFromAnchor(
            anchor: LatLngPoint,
            snappedPath: List<LatLngPoint>
        ): List<LatLngPoint> {
            val first = snappedPath.firstOrNull() ?: return snappedPath
            val leadGap = AheadFilter.haversineMeters(anchor, first)
            return if (leadGap in 2.0..MAX_STITCH_GAP_METERS) {
                buildList(snappedPath.size + 1) {
                    add(anchor)
                    addAll(snappedPath)
                }
            } else {
                snappedPath
            }
        }

        /**
         * Determines whether two consecutive points within a trip should be connected
         * continuously ("connect the dots") or broken into a discrete polyline segment.
         * Splits whenever:
         * - Trip session ID changes
         * - Consecutive points exceed a 30-second time gap ([MAX_GAP_DURATION_MS])
         * - Consecutive points exceed a 150-meter distance jump ([MAX_GAP_DISTANCE_METERS])
         * - GNSS horizontal accuracy is worse than 35 meters ([MAX_VALID_ACCURACY_METERS])
         */
        fun shouldConnectGap(
            previousTripSessionId: String?,
            currentTripSessionId: String,
            elapsedMs: Long,
            distanceMeters: Double,
            horizontalAccuracyMeters: Float? = null
        ): Boolean {
            if (previousTripSessionId != null &&
                previousTripSessionId.isNotBlank() &&
                currentTripSessionId.isNotBlank() &&
                previousTripSessionId != currentTripSessionId
            ) {
                return false
            }
            if (horizontalAccuracyMeters != null &&
                (!horizontalAccuracyMeters.isFinite() || horizontalAccuracyMeters > MAX_VALID_ACCURACY_METERS)
            ) {
                return false
            }
            if (elapsedMs < 0L || elapsedMs >= MAX_GAP_DURATION_MS) return false
            if (!distanceMeters.isFinite() || distanceMeters >= MAX_GAP_DISTANCE_METERS) return false
            return true
        }

        /**
         * Ramer-Douglas-Peucker polyline simplification for archived 7-day breadcrumb chains
         * older than the active driving session so a full 7-day history renders at 60 fps on SYNC 4A.
         */
        fun simplifyDouglasPeucker(
            points: List<LatLngPoint>,
            toleranceMeters: Double = DEFAULT_SIMPLIFY_TOLERANCE_METERS
        ): List<LatLngPoint> {
            if (points.size <= 2 || toleranceMeters <= 0.0) return points
            val keep = BooleanArray(points.size)
            keep[0] = true
            keep[points.lastIndex] = true

            val stack = ArrayDeque<IntRange>()
            stack.addLast(0..points.lastIndex)

            while (stack.isNotEmpty()) {
                val range = stack.removeLast()
                val startIdx = range.first
                val endIdx = range.last
                if (endIdx - startIdx <= 1) continue

                val startPt = points[startIdx]
                val endPt = points[endIdx]
                var maxDist = -1.0
                var splitIdx = -1

                for (i in (startIdx + 1) until endIdx) {
                    val d = perpendicularDistanceMeters(points[i], startPt, endPt)
                    if (d > maxDist) {
                        maxDist = d
                        splitIdx = i
                    }
                }

                if (maxDist > toleranceMeters && splitIdx > startIdx && splitIdx < endIdx) {
                    keep[splitIdx] = true
                    stack.addLast(startIdx..splitIdx)
                    stack.addLast(splitIdx..endIdx)
                }
            }

            val simplified = ArrayList<LatLngPoint>(points.size)
            for (i in points.indices) {
                if (keep[i]) simplified.add(points[i])
            }
            return if (simplified.size >= 2) simplified else listOf(points.first(), points.last())
        }

        internal fun perpendicularDistanceMeters(
            point: LatLngPoint,
            lineStart: LatLngPoint,
            lineEnd: LatLngPoint
        ): Double {
            val midLatRad = Math.toRadians((lineStart.lat + lineEnd.lat) * 0.5)
            val metersPerDegLat = 111_320.0
            val metersPerDegLng = (111_320.0 * kotlin.math.cos(midLatRad)).coerceAtLeast(1.0)

            val dx = (lineEnd.lng - lineStart.lng) * metersPerDegLng
            val dy = (lineEnd.lat - lineStart.lat) * metersPerDegLat
            val px = (point.lng - lineStart.lng) * metersPerDegLng
            val py = (point.lat - lineStart.lat) * metersPerDegLat

            val lenSq = dx * dx + dy * dy
            if (lenSq <= 1e-6) {
                return kotlin.math.hypot(px, py)
            }
            val t = ((px * dx + py * dy) / lenSq).coerceIn(0.0, 1.0)
            val projX = t * dx
            val projY = t * dy
            return kotlin.math.hypot(px - projX, py - projY)
        }

        /**
         * Returns the minimum perpendicular distance in meters from [point] to any segment of
         * [routePoints]. Returns [Double.POSITIVE_INFINITY] if [routePoints] has fewer than 2 vertices.
         */
        fun distanceToPolylineMeters(
            point: LatLngPoint,
            routePoints: List<LatLngPoint>
        ): Double {
            if (routePoints.size < 2) return Double.POSITIVE_INFINITY
            var minDist = Double.POSITIVE_INFINITY
            for (i in 0 until routePoints.lastIndex) {
                val d = perpendicularDistanceMeters(point, routePoints[i], routePoints[i + 1])
                if (d < minDist) {
                    minDist = d
                }
            }
            return minDist
        }

        /**
         * Returns true when any sample point (start, quarter, midpoint, three-quarter, or end)
         * of [segment] lies within [maskRadiusMeters] (default 20m) of [activeRoutePoints].
         */
        fun isSegmentWithinRouteCorridor(
            segment: RenderedBreadcrumbSegment,
            activeRoutePoints: List<LatLngPoint>,
            maskRadiusMeters: Double = ACTIVE_ROUTE_MASK_RADIUS_METERS
        ): Boolean {
            if (activeRoutePoints.size < 2 || maskRadiusMeters <= 0.0) return false
            val startPt = LatLngPoint(segment.startLat, segment.startLng)
            if (distanceToPolylineMeters(startPt, activeRoutePoints) <= maskRadiusMeters) return true
            val endPt = LatLngPoint(segment.endLat, segment.endLng)
            if (distanceToPolylineMeters(endPt, activeRoutePoints) <= maskRadiusMeters) return true
            val midPt = LatLngPoint(
                (segment.startLat + segment.endLat) * 0.5,
                (segment.startLng + segment.endLng) * 0.5
            )
            if (distanceToPolylineMeters(midPt, activeRoutePoints) <= maskRadiusMeters) return true
            val q1Pt = LatLngPoint(
                segment.startLat + (segment.endLat - segment.startLat) * 0.25,
                segment.startLng + (segment.endLng - segment.startLng) * 0.25
            )
            if (distanceToPolylineMeters(q1Pt, activeRoutePoints) <= maskRadiusMeters) return true
            val q3Pt = LatLngPoint(
                segment.startLat + (segment.endLat - segment.startLat) * 0.75,
                segment.startLng + (segment.endLng - segment.startLng) * 0.75
            )
            return distanceToPolylineMeters(q3Pt, activeRoutePoints) <= maskRadiusMeters
        }

        /**
         * Produces an undirected spatial corridor key for two endpoints quantized to ~35m cells
         * so repeated trips in either direction aggregate into the same corridor weight.
         */
        fun buildCorridorKey(
            startLat: Double,
            startLng: Double,
            endLat: Double,
            endLng: Double
        ): String {
            val a = "${floor(startLat / CELL_DEGREES).toLong()}_${floor(startLng / CELL_DEGREES).toLong()}"
            val b = "${floor(endLat / CELL_DEGREES).toLong()}_${floor(endLng / CELL_DEGREES).toLong()}"
            return if (a <= b) "$a|$b" else "$b|$a"
        }

        /**
         * Aggregates raw 7-day segments by corridor key, preserving representative geometry and
         * computing repeat trip density (capped to [MAX_RENDERED_SEGMENTS] newest/heaviest segments).
         */
        fun aggregateSegments(
            entities: List<RouteBreadcrumbEntity>,
            nowMs: Long = System.currentTimeMillis()
        ): List<RenderedBreadcrumbSegment> {
            val cutoff = nowMs - RETENTION_MS
            val valid = entities.filter { it.recordedAtMs >= cutoff }
            if (valid.isEmpty()) return emptyList()

            val grouped = valid.groupBy { it.corridorKey }
            return grouped.values.map { bucket ->
                val newest = bucket.maxBy { it.recordedAtMs }
                val distinctTrips = bucket.map { it.tripSessionId.ifBlank { it.recordedAtMs.toString() } }
                    .distinct()
                    .size
                // Count both distinct trips and repeat passes (at least 1)
                val effectiveCount = maxOf(distinctTrips, bucket.size)
                RenderedBreadcrumbSegment(
                    startLat = newest.startLat,
                    startLng = newest.startLng,
                    endLat = newest.endLat,
                    endLng = newest.endLng,
                    tripCount = effectiveCount,
                    lastRecordedAtMs = newest.recordedAtMs
                )
            }
                .sortedWith(
                    compareByDescending<RenderedBreadcrumbSegment> { it.tripCount }
                        .thenByDescending { it.lastRecordedAtMs }
                )
                .take(MAX_RENDERED_SEGMENTS)
        }
    }

    private var lastAnchor: LatLngPoint? = null
    private var lastAnchorTimestampMs: Long? = null
    private var lastAnchorTripSessionId: String? = null
    private var lastPrunedAtMs: Long = 0L
    private val freeDriveSnapWindow = ArrayDeque<TomTomRoadSnapper.RawGpsFix>()
    private var lastFreeDriveSnapMs: Long = 0L

    fun resetAnchor() {
        lastAnchor = null
        lastAnchorTimestampMs = null
        lastAnchorTripSessionId = null
        freeDriveSnapWindow.clear()
        lastFreeDriveSnapMs = 0L
    }

    suspend fun recordLocation(
        location: Location,
        speedMph: Double,
        tripSessionId: String,
        nowMs: Long = System.currentTimeMillis(),
        isDeadReckoned: Boolean = false,
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        enableFreeDriveRoadSnap: Boolean = true,
        freeDriveSnapFn: ((List<TomTomRoadSnapper.RawGpsFix>) -> List<LatLngPoint>?)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        // Never persist simulated loop or synthetic replay coordinates to the 7-day Room store.
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            resetAnchor()
            return@withContext false
        }
        // Keep tunnel dead-reckoning strictly ephemeral: never persist dead-reckoned coordinates
        // to the 7-day Room store, and break the anchor so recovery starts a fresh segment.
        if (isDeadReckoned || location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) {
            resetAnchor()
            return@withContext false
        }
        val accuracyMeters = if (location.hasAccuracy()) location.accuracy else null
        if (accuracyMeters != null && (!accuracyMeters.isFinite() || accuracyMeters > MAX_VALID_ACCURACY_METERS)) {
            resetAnchor()
            return@withContext false
        }
        if (speedMph < MIN_RECORD_SPEED_MPH) return@withContext false

        val current = LatLngPoint(location.latitude, location.longitude)
        val currentHeading = if (location.hasBearing()) location.bearing.toDouble() else null
        val prev = lastAnchor
        val prevTs = lastAnchorTimestampMs
        if (prev == null || prevTs == null) {
            lastAnchor = current
            lastAnchorTimestampMs = nowMs
            lastAnchorTripSessionId = tripSessionId
            freeDriveSnapWindow.clear()
            freeDriveSnapWindow.addLast(TomTomRoadSnapper.RawGpsFix(current.lat, current.lng, currentHeading, nowMs))
            return@withContext false
        }

        if (nowMs <= prevTs) return@withContext false
        val elapsedMs = nowMs - prevTs
        val distMeters = AheadFilter.haversineMeters(prev, current)

        // Start a fresh polyline anchor across separate trips or gaps >= 30s / >= 150m / accuracy > 35m
        if (!shouldConnectGap(lastAnchorTripSessionId, tripSessionId, elapsedMs, distMeters, accuracyMeters)) {
            lastAnchor = current
            lastAnchorTimestampMs = nowMs
            lastAnchorTripSessionId = tripSessionId
            freeDriveSnapWindow.clear()
            freeDriveSnapWindow.addLast(TomTomRoadSnapper.RawGpsFix(current.lat, current.lng, currentHeading, nowMs))
            return@withContext false
        }

        if (distMeters < MIN_SEGMENT_METERS) return@withContext false

        // Tier 1: Active Navigation — locally snap segment onto TomTom active route curve (zero API cost)
        val routeSnappedPath = if (activeRoutePoints.size >= 2) {
            TomTomRoadSnapper.snapSegmentToActiveRoute(
                start = prev,
                end = current,
                activeRoutePoints = activeRoutePoints,
                headingDeg = currentHeading
            )
        } else {
            null
        }

        // Tier 2: Free-Driving — snap sliding GPS window via TomTom Snap to Roads v1
        val snappedPath: List<LatLngPoint>? = if (routeSnappedPath != null) {
            freeDriveSnapWindow.clear()
            routeSnappedPath
        } else if (enableFreeDriveRoadSnap) {
            freeDriveSnapWindow.addLast(TomTomRoadSnapper.RawGpsFix(current.lat, current.lng, currentHeading, nowMs))
            while (freeDriveSnapWindow.size > TomTomRoadSnapper.MAX_FREE_DRIVE_BATCH_POINTS) {
                freeDriveSnapWindow.removeFirst()
            }
            val shouldQuerySnapApi = freeDriveSnapFn != null ||
                (MapsConfig.tomTomApiKey() != null &&
                    freeDriveSnapWindow.size >= 2 &&
                    (nowMs - lastFreeDriveSnapMs >= FREE_DRIVE_SNAP_MIN_INTERVAL_MS || distMeters >= 90.0))
            if (shouldQuerySnapApi) {
                lastFreeDriveSnapMs = nowMs
                val batch = freeDriveSnapWindow.toList()
                val snapped = if (freeDriveSnapFn != null) {
                    runCatching { freeDriveSnapFn(batch) }.getOrNull()
                } else {
                    TomTomRoadSnapper.snapFreeDriveBatch(batch)
                }
                if (snapped != null && snapped.size >= 2) {
                    // Retain only the tail fix to anchor the next consecutive batch cleanly
                    val tail = freeDriveSnapWindow.lastOrNull()
                    freeDriveSnapWindow.clear()
                    if (tail != null) {
                        freeDriveSnapWindow.addLast(
                            tail.copy(lat = snapped.last().lat, lng = snapped.last().lng)
                        )
                    }
                    snapped
                } else {
                    null
                }
            } else {
                null
            }
        } else {
            null
        }

        if (snappedPath != null && snappedPath.size >= 2) {
            val continuousPath = stitchPathFromAnchor(prev, snappedPath)
            insertPolylineSegments(continuousPath, prevTs, nowMs, tripSessionId)
            lastAnchor = continuousPath.last()
        } else {
            // Subdivide larger bridged gaps into connected subsegments with shared endpoints and
            // strictly monotonically increasing millisecond timestamps (never repeating identical ms).
            val rawHops = kotlin.math.ceil(distMeters / SUBDIVIDE_STEP_METERS).toInt().coerceIn(1, 16)
            val spanMs = (nowMs - prevTs).coerceAtLeast(1L)
            val hops = minOf(rawHops.toLong(), spanMs).toInt().coerceAtLeast(1)
            var segStart: LatLngPoint = prev
            var lastSegTs: Long = prevTs
            for (i in 1..hops) {
                val fraction = i.toDouble() / hops.toDouble()
                val segEnd = if (i == hops) {
                    current
                } else {
                    LatLngPoint(
                        lat = prev.lat + (current.lat - prev.lat) * fraction,
                        lng = prev.lng + (current.lng - prev.lng) * fraction
                    )
                }
                val segTs = if (i == hops) {
                    nowMs
                } else {
                    val interpolated = prevTs + ((i.toLong() * spanMs) / hops.toLong())
                    interpolated.coerceIn(lastSegTs + 1L, (nowMs - (hops - i).toLong()).coerceAtLeast(lastSegTs + 1L))
                }
                lastSegTs = segTs
                val key = buildCorridorKey(segStart.lat, segStart.lng, segEnd.lat, segEnd.lng)
                dao.insertSegment(
                    RouteBreadcrumbEntity(
                        startLat = segStart.lat,
                        startLng = segStart.lng,
                        endLat = segEnd.lat,
                        endLng = segEnd.lng,
                        corridorKey = key,
                        recordedAtMs = segTs,
                        tripSessionId = tripSessionId
                    )
                )
                segStart = segEnd
            }
            lastAnchor = current
        }

        lastAnchorTimestampMs = nowMs
        lastAnchorTripSessionId = tripSessionId

        if (nowMs - lastPrunedAtMs > 6L * 60L * 60L * 1_000L) {
            lastPrunedAtMs = nowMs
            dao.pruneBefore(nowMs - RETENTION_MS)
            enforceFifoStorageCap()
        }
        true
    }

    private suspend fun insertPolylineSegments(
        path: List<LatLngPoint>,
        prevTs: Long,
        nowMs: Long,
        tripSessionId: String
    ) {
        val deduped = ArrayList<LatLngPoint>(path.size)
        for (pt in path) {
            val prev = deduped.lastOrNull()
            if (prev != null &&
                kotlin.math.abs(prev.lat - pt.lat) < 1e-7 &&
                kotlin.math.abs(prev.lng - pt.lng) < 1e-7
            ) {
                continue
            }
            deduped.add(pt)
        }
        val validPairs = ArrayList<Pair<LatLngPoint, LatLngPoint>>(deduped.size)
        for (i in 0 until deduped.lastIndex) {
            val a = deduped[i]
            val b = deduped[i + 1]
            if (AheadFilter.haversineMeters(a, b) < 1.5) continue
            validPairs.add(a to b)
        }
        if (validPairs.isEmpty()) return

        val spanMs = (nowMs - prevTs).coerceAtLeast(1L)
        if (validPairs.size.toLong() > spanMs) {
            // Collapse into a single segment at nowMs when millisecond span cannot fit every sub-vertex uniquely
            val a = validPairs.first().first
            val b = validPairs.last().second
            val key = buildCorridorKey(a.lat, a.lng, b.lat, b.lng)
            dao.insertSegment(
                RouteBreadcrumbEntity(
                    startLat = a.lat,
                    startLng = a.lng,
                    endLat = b.lat,
                    endLng = b.lng,
                    corridorKey = key,
                    recordedAtMs = nowMs,
                    tripSessionId = tripSessionId
                )
            )
            return
        }

        var lastSegTs = prevTs
        val total = validPairs.size
        for (idx in validPairs.indices) {
            val (a, b) = validPairs[idx]
            val stepNum = idx + 1
            val segTs = if (idx == validPairs.lastIndex) {
                nowMs
            } else {
                val interpolated = prevTs + ((stepNum.toLong() * spanMs) / total.toLong())
                val maxAllowed = (nowMs - (total - stepNum).toLong()).coerceAtLeast(lastSegTs + 1L)
                interpolated.coerceIn(lastSegTs + 1L, maxAllowed)
            }
            lastSegTs = segTs
            val key = buildCorridorKey(a.lat, a.lng, b.lat, b.lng)
            dao.insertSegment(
                RouteBreadcrumbEntity(
                    startLat = a.lat,
                    startLng = a.lng,
                    endLat = b.lat,
                    endLng = b.lng,
                    corridorKey = key,
                    recordedAtMs = segTs,
                    tripSessionId = tripSessionId
                )
            )
        }
    }

    /**
     * Enforces the 20 MB FIFO (oldest-first) storage cap on stored route breadcrumbs,
     * accounting for any cached `.gpx` / `.geojson` export files occupying [existingExportBytes].
     */
    suspend fun enforceFifoStorageCap(
        maxBytes: Long = MAX_STORAGE_BYTES,
        existingExportBytes: Long = 0L
    ): Int = withContext(Dispatchers.IO) {
        val budgetBytes = (maxBytes - existingExportBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
        val maxAllowedSegments = (budgetBytes / ESTIMATED_BYTES_PER_SEGMENT).toInt().coerceAtLeast(0)
        val totalSegments = dao.countAll()
        val excess = totalSegments - maxAllowedSegments
        if (excess > 0) {
            dao.deleteOldestSegments(excess)
        } else {
            0
        }
    }

    suspend fun estimateStorageFootprint(): Pair<Int, Long> =
        withContext(Dispatchers.IO) {
            val count = dao.countAll()
            count to (count.toLong() * ESTIMATED_BYTES_PER_SEGMENT)
        }

    suspend fun loadAggregated7DayTrail(nowMs: Long = System.currentTimeMillis()): List<RenderedBreadcrumbSegment> =
        withContext(Dispatchers.IO) {
            val cutoff = nowMs - RETENTION_MS
            dao.pruneBefore(cutoff)
            enforceFifoStorageCap()
            val rows = dao.getRecentSince(cutoff)
            aggregateSegments(rows, nowMs)
        }

    suspend fun getBreadcrumbsSince(cutoffMs: Long): List<RouteBreadcrumbEntity> =
        withContext(Dispatchers.IO) {
            SessionGeospatialExporter.orderBreadcrumbsForward(dao.getRecentSince(cutoffMs))
        }

    suspend fun countActiveSegments(nowMs: Long = System.currentTimeMillis()): Int =
        withContext(Dispatchers.IO) {
            dao.countSince(nowMs - RETENTION_MS)
        }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        resetAnchor()
        dao.deleteAll()
    }
}
