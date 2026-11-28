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
 * road corridor so frequent routes visually thicken and shift from Cyan (1x) to Teal/Gold (2-3x)
 * to Warm Amber (4x+) on the Android Auto map.
 */
class RouteBreadcrumbRepository(
    private val dao: RouteBreadcrumbDao
) {
    constructor(context: Context) : this(RadarAlertDatabase.getInstance(context).routeBreadcrumbDao())

    companion object {
        const val RETENTION_MS: Long = 7L * 24L * 60L * 60L * 1_000L
        const val MIN_SEGMENT_METERS: Double = 25.0
        const val MAX_GAP_DURATION_MS: Long = 120_000L
        const val MAX_GAP_DISTANCE_METERS: Double = 2_414.016 // 1.5 miles
        const val MAX_SEGMENT_METERS: Double = MAX_GAP_DISTANCE_METERS
        const val SUBDIVIDE_STEP_METERS: Double = 220.0
        const val MAX_STITCH_GAP_METERS: Double = 150.0
        const val MIN_RECORD_SPEED_MPH: Double = 5.0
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
         * continuously ("connect the dots") or broken into a new polyline segment.
         */
        fun shouldConnectGap(
            previousTripSessionId: String?,
            currentTripSessionId: String,
            elapsedMs: Long,
            distanceMeters: Double
        ): Boolean {
            if (previousTripSessionId != null &&
                previousTripSessionId.isNotBlank() &&
                currentTripSessionId.isNotBlank() &&
                previousTripSessionId != currentTripSessionId
            ) {
                return false
            }
            if (elapsedMs < 0L || elapsedMs >= MAX_GAP_DURATION_MS) return false
            if (!distanceMeters.isFinite() || distanceMeters >= MAX_GAP_DISTANCE_METERS) return false
            return true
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
        if (!isDeadReckoned && location.hasAccuracy() && location.accuracy > 55f) return@withContext false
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

        val elapsedMs = (nowMs - prevTs).coerceAtLeast(0L)
        val distMeters = AheadFilter.haversineMeters(prev, current)

        // Start a fresh polyline anchor across separate trips or gaps >= 120s / >= 1.5 miles
        if (!shouldConnectGap(lastAnchorTripSessionId, tripSessionId, elapsedMs, distMeters)) {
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
            insertPolylineSegments(continuousPath, nowMs, tripSessionId)
            lastAnchor = continuousPath.last()
        } else {
            // Subdivide larger bridged gaps into connected subsegments with shared endpoints so
            // corridor aggregation and polyline chaining preserve a seamless continuous trail.
            val hops = kotlin.math.ceil(distMeters / SUBDIVIDE_STEP_METERS).toInt().coerceIn(1, 16)
            var segStart: LatLngPoint = prev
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
                val key = buildCorridorKey(segStart.lat, segStart.lng, segEnd.lat, segEnd.lng)
                dao.insertSegment(
                    RouteBreadcrumbEntity(
                        startLat = segStart.lat,
                        startLng = segStart.lng,
                        endLat = segEnd.lat,
                        endLng = segEnd.lng,
                        corridorKey = key,
                        recordedAtMs = nowMs,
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
        }
        true
    }

    private suspend fun insertPolylineSegments(
        path: List<LatLngPoint>,
        nowMs: Long,
        tripSessionId: String
    ) {
        for (i in 0 until path.lastIndex) {
            val a = path[i]
            val b = path[i + 1]
            if (AheadFilter.haversineMeters(a, b) < 1.5) continue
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
        }
    }

    suspend fun loadAggregated7DayTrail(nowMs: Long = System.currentTimeMillis()): List<RenderedBreadcrumbSegment> =
        withContext(Dispatchers.IO) {
            val cutoff = nowMs - RETENTION_MS
            dao.pruneBefore(cutoff)
            val rows = dao.getRecentSince(cutoff)
            aggregateSegments(rows, nowMs)
        }

    suspend fun getBreadcrumbsSince(cutoffMs: Long): List<RouteBreadcrumbEntity> =
        withContext(Dispatchers.IO) {
            dao.getRecentSince(cutoffMs)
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
