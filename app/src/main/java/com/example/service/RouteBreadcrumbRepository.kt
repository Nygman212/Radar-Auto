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
        const val CURVE_MIN_SEGMENT_METERS: Double = 10.0
        const val TURN_CORNER_MIN_SEGMENT_METERS: Double = 8.0
        const val SHARP_TURN_HEADING_DELTA_DEG: Double = 25.0
        const val SHARP_TURN_MIN_SEGMENT_METERS: Double = 6.0
        const val CURVE_HEADING_DELTA_DEG: Double = 12.0
        const val MIN_CRAWL_DISPLACEMENT_METERS: Double = 10.0
        const val MAX_GAP_DURATION_MS: Long = 120_000L // 120-second time gap split threshold
        const val MAX_CHAIN_DISTANCE_METERS: Double = 40.0 // Road-snap anchor stitch threshold
        const val MAX_CHAIN_HEADING_DELTA_DEG: Double = 45.0 // Road-snap anchor stitch heading threshold
        const val UNBRIDGED_JUMP_SPLIT_MIN_DISTANCE_METERS: Double = MAX_CHAIN_DISTANCE_METERS
        const val UNBRIDGED_JUMP_SPLIT_HEADING_DELTA_DEG: Double = MAX_CHAIN_HEADING_DELTA_DEG
        const val MIN_CHAIN_POINTS: Int = 3 // Discard orphan stub chains with < 3 points
        const val MAX_GAP_DISTANCE_METERS: Double = 250.0 // > 250.0-meter spatial teleport jump split threshold
        const val MAX_VALID_ACCURACY_METERS: Float = 35.0f // 35.0-meter horizontal GNSS accuracy threshold for persistent breadcrumbs
        const val MAX_SEGMENT_METERS: Double = MAX_GAP_DISTANCE_METERS
        const val SUBDIVIDE_STEP_METERS: Double = 75.0
        const val MAX_STITCH_GAP_METERS: Double = MAX_CHAIN_DISTANCE_METERS
        const val MIN_RECORD_SPEED_MPH: Double = 2.5
        const val STATIONARY_DRIFT_SPEED_MPH: Double = 1.5
        const val SLOW_VERIFIED_MAX_ACCURACY_METERS: Float = 15.0f
        const val SLOW_VERIFIED_MIN_DISPLACEMENT_METERS: Double = 12.0
        const val SYNTHETIC_LEAP_MAX_DT_MS: Long = 10L
        const val SYNTHETIC_LEAP_MIN_DIST_METERS: Double = 2.0
        const val STRAIGHT_SPEED_THRESHOLD_MPH: Double = 5.0
        const val ARRIVAL_STATIONARY_SPEED_MPH: Double = 2.0
        const val ARRIVAL_STATIONARY_DURATION_MS: Long = 15_000L
        const val STATIONARY_SESSION_BRIDGE_MAX_DIST_METERS: Double = 25.0
        const val ARRIVAL_TAIL_MAX_DURATION_MS: Long = 15_000L
        const val ARRIVAL_TAIL_MAX_DISTANCE_METERS: Double = 30.0
        const val DEFAULT_SIMPLIFY_TOLERANCE_METERS: Double = 5.5
        const val ARCHIVED_SESSION_CUTOFF_AGE_MS: Long = 20L * 60L * 1_000L
        const val ACTIVE_ROUTE_MASK_RADIUS_METERS: Double = 20.0
        private const val CELL_DEGREES: Double = 0.00032 // ~35m latitude quantization
        private const val MAX_RENDERED_SEGMENTS: Int = 2_400
        internal const val MAX_ACTIVE_SESSION_RENDERED_SEGMENTS: Int = 1_500
        internal const val RECENT_BREADCRUMB_QUERY_LIMIT: Int = 12_000
        private const val FREE_DRIVE_SNAP_MIN_INTERVAL_MS: Long = 5_000L

        /**
         * Post-Stop Free-Drive Auto-Resume Predicate (Slice 117.11.21.8f):
         * Returns `true` once a latched post-trip / post-arrival stationary cutoff should clear
         * because the vehicle has resumed driving within the same service process at or above
         * [resumeMinSpeedMph] (`5.0 mph` = [STRAIGHT_SPEED_THRESHOLD_MPH]).
         */
        internal fun shouldAutoResumeBreadcrumbsAfterCutoff(
            isCutoffOrEndedLatched: Boolean,
            speedMph: Double,
            resumeMinSpeedMph: Double = STRAIGHT_SPEED_THRESHOLD_MPH
        ): Boolean {
            if (!isCutoffOrEndedLatched) return false
            val threshold = if (resumeMinSpeedMph.isFinite() && resumeMinSpeedMph >= 0.0) {
                resumeMinSpeedMph
            } else {
                STRAIGHT_SPEED_THRESHOLD_MPH
            }
            return speedMph.isFinite() && speedMph >= threshold
        }

        /**
         * Stationary Red-Light Drift Gate:
         * When arbitrated vehicle speed is `< 1.5 mph` (stopped at a red light or parked),
         * blocks GNSS wander from flushing/committing snapped drift jumps unless verified
         * non-degraded movement is observed (`speedMph > 0.0`, `accuracy <= 15 m`, and
         * `displacement >= 12 m`).
         */
        internal fun shouldAllowSlowOrStationaryRecord(
            speedMph: Double,
            accuracyMeters: Float?,
            displacementMeters: Double?
        ): Boolean {
            if (!speedMph.isFinite() || speedMph < 0.0) return false
            if (speedMph >= STATIONARY_DRIFT_SPEED_MPH) return true
            if (speedMph <= 0.0) return false
            val accValid = accuracyMeters != null &&
                accuracyMeters.isFinite() &&
                accuracyMeters > 0f &&
                accuracyMeters <= SLOW_VERIFIED_MAX_ACCURACY_METERS
            val movedEnough = displacementMeters != null &&
                displacementMeters.isFinite() &&
                displacementMeters >= SLOW_VERIFIED_MIN_DISPLACEMENT_METERS
            return accValid && movedEnough
        }

        /**
         * Projects [snappedPath] vertices onto the forward travel axis ([anchor] -> [rawEnd]) and
         * trims any leading backtrack behind [anchor], trailing overshoot past [rawEnd], or
         * interior spatial reversals so snapped TomTom vertices and raw GNSS fixes never interleave
         * out of spatial order or produce 0.5s sawtooth speed spikes.
         */
        internal fun alignSnappedPathForward(
            anchor: LatLngPoint,
            rawEnd: LatLngPoint,
            snappedPath: List<LatLngPoint>
        ): List<LatLngPoint> {
            if (snappedPath.size < 2) return snappedPath
            val spanMeters = AheadFilter.haversineMeters(anchor, rawEnd)
            if (!spanMeters.isFinite() || spanMeters < 2.0) return snappedPath

            val midLatRad = Math.toRadians((anchor.lat + rawEnd.lat) * 0.5)
            val mPerDegLat = 111_320.0
            val mPerDegLng = (111_320.0 * kotlin.math.cos(midLatRad)).coerceAtLeast(1.0)
            val axisX = (rawEnd.lng - anchor.lng) * mPerDegLng
            val axisY = (rawEnd.lat - anchor.lat) * mPerDegLat
            val axisLen = kotlin.math.hypot(axisX, axisY)
            if (!axisLen.isFinite() || axisLen < 2.0) return snappedPath
            val ux = axisX / axisLen
            val uy = axisY / axisLen

            fun alongMeters(pt: LatLngPoint): Double {
                val px = (pt.lng - anchor.lng) * mPerDegLng
                val py = (pt.lat - anchor.lat) * mPerDegLat
                return px * ux + py * uy
            }

            val aligned = ArrayList<LatLngPoint>(snappedPath.size)
            var maxAlong = -2.0
            for (i in snappedPath.indices) {
                val pt = snappedPath[i]
                if (!pt.lat.isFinite() || !pt.lng.isFinite()) continue
                val along = alongMeters(pt)
                if (!along.isFinite()) continue
                // Trim leading vertices lying behind the previous anchor
                if (aligned.isEmpty() && along < -2.0) continue
                // Trim trailing overshoot significantly beyond rawEnd
                if (along > axisLen + 6.0 && aligned.isNotEmpty()) break
                // Drop interior spatial reversals relative to forward travel axis
                if (aligned.isNotEmpty() && along < maxAlong - 1.5) continue
                aligned.add(pt)
                if (along > maxAlong) maxAlong = along
            }
            return if (aligned.size >= 2) aligned else snappedPath
        }

        /**
         * Collapses short spatial backtracks/zigzags (`A -> B -> C` where `B` reverses or bows out
         * unnecessarily on a short hop) so cumulative arc-length timestamping stays smooth.
         */
        internal fun collapseMicroZigzags(points: List<LatLngPoint>): List<LatLngPoint> {
            if (points.size < 3) return points
            val out = ArrayList<LatLngPoint>(points.size)
            out.add(points.first())
            for (i in 1 until points.lastIndex) {
                val a = out.last()
                val b = points[i]
                val c = points[i + 1]
                val dAB = AheadFilter.haversineMeters(a, b)
                val dBC = AheadFilter.haversineMeters(b, c)
                val dAC = AheadFilter.haversineMeters(a, c)
                val isShortHop = dAC.isFinite() && dAC < 50.0 && dAB.isFinite() && dBC.isFinite()
                if (isShortHop && dAB >= 0.5 && dBC >= 0.5) {
                    val b1 = AheadFilter.bearingDegrees(a, b)
                    val b2 = AheadFilter.bearingDegrees(b, c)
                    val turnDeg = AheadFilter.shortestCircularAngleDiffDeg(b1, b2)
                    val detourRatio = if (dAC > 1.0) (dAB + dBC) / dAC else 2.0
                    if (turnDeg >= 100.0 || (turnDeg >= 55.0 && detourRatio > 1.25)) {
                        continue
                    }
                }
                out.add(b)
            }
            out.add(points.last())
            return if (out.size >= 2) out else points
        }

        /**
         * Converts a polyline path spanning `[prevTs, nowMs]` into strictly monotonic directed
         * segments whose intermediate vertex timestamps are strictly proportional to cumulative
         * haversine arc length, dropping overcrowded sub-vertices instead of emitting synthetic
         * `1 ms` bumps or `<= 10 ms` jumps spanning `> 2 m`.
         */
        internal fun buildTimedPolylineSegments(
            path: List<LatLngPoint>,
            prevTs: Long,
            nowMs: Long
        ): List<Triple<LatLngPoint, LatLngPoint, Long>> {
            val spanMs = nowMs - prevTs
            if (spanMs <= 0L || path.size < 2) return emptyList()

            val despaced = ArrayList<LatLngPoint>(path.size)
            for (idx in path.indices) {
                val pt = path[idx]
                val prev = despaced.lastOrNull()
                if (prev == null) {
                    despaced.add(pt)
                } else {
                    val stepMeters = AheadFilter.haversineMeters(prev, pt)
                    if (!stepMeters.isFinite()) continue
                    if (stepMeters >= 1.5) {
                        despaced.add(pt)
                    } else if (idx == path.lastIndex && despaced.size >= 2) {
                        // Preserve exact final endpoint when the penultimate intermediate vertex was < 1.5m away
                        despaced[despaced.lastIndex] = pt
                    }
                }
            }
            val cleaned = collapseMicroZigzags(despaced)
            if (cleaned.size < 2) return emptyList()

            val cumDist = DoubleArray(cleaned.size)
            for (i in 1 until cleaned.size) {
                val segDist = AheadFilter.haversineMeters(cleaned[i - 1], cleaned[i])
                cumDist[i] = cumDist[i - 1] + if (segDist.isFinite() && segDist > 0.0) segDist else 0.0
            }
            val totalArcMeters = cumDist.last()
            if (!totalArcMeters.isFinite() || totalArcMeters < 1.5) return emptyList()
            if (spanMs <= SYNTHETIC_LEAP_MAX_DT_MS && totalArcMeters > SYNTHETIC_LEAP_MIN_DIST_METERS) {
                return emptyList()
            }

            val result = ArrayList<Triple<LatLngPoint, LatLngPoint, Long>>(cleaned.size - 1)
            val endPt = cleaned.last()
            var keptStartPt = cleaned.first()
            var keptStartTs = prevTs

            for (i in 1 until cleaned.lastIndex) {
                val candPt = cleaned[i]
                val fraction = (cumDist[i] / totalArcMeters).coerceIn(0.0, 1.0)
                val candTs = prevTs + kotlin.math.round(fraction * spanMs.toDouble()).toLong()
                val dtFromPrev = candTs - keptStartTs
                val dtToEnd = nowMs - candTs
                if (dtFromPrev <= 0L || dtToEnd <= 0L) continue

                val distFromPrev = AheadFilter.haversineMeters(keptStartPt, candPt)
                val distToEnd = AheadFilter.haversineMeters(candPt, endPt)
                if (!distFromPrev.isFinite() || distFromPrev < 1.5) continue
                if (dtFromPrev <= SYNTHETIC_LEAP_MAX_DT_MS && distFromPrev > SYNTHETIC_LEAP_MIN_DIST_METERS) continue
                if (distToEnd.isFinite() &&
                    dtToEnd <= SYNTHETIC_LEAP_MAX_DT_MS &&
                    distToEnd > SYNTHETIC_LEAP_MIN_DIST_METERS
                ) {
                    continue
                }

                result.add(Triple(keptStartPt, candPt, candTs))
                keptStartPt = candPt
                keptStartTs = candTs
            }

            val closingDt = nowMs - keptStartTs
            val closingDist = AheadFilter.haversineMeters(keptStartPt, endPt)
            if (closingDt > 0L &&
                closingDist.isFinite() &&
                closingDist >= 1.5 &&
                !(closingDt <= SYNTHETIC_LEAP_MAX_DT_MS && closingDist > SYNTHETIC_LEAP_MIN_DIST_METERS)
            ) {
                result.add(Triple(keptStartPt, endPt, nowMs))
            }
            return result
        }

        /**
         * Prepends [anchor] onto [snappedPath] ONLY when the road-snapped batch starts strictly
         * `< 40 m` (`[2.0, MAX_CHAIN_DISTANCE_METERS)`) away from the preceding anchor AND
         * preserves forward heading (`< 45°` delta) so opposing passes or distant segments never crisscross.
         */
        fun stitchPathFromAnchor(
            anchor: LatLngPoint,
            snappedPath: List<LatLngPoint>,
            previousHeadingDeg: Double? = null
        ): List<LatLngPoint> {
            val first = snappedPath.firstOrNull() ?: return snappedPath
            val leadGap = AheadFilter.haversineMeters(anchor, first)
            if (leadGap < 2.0 || leadGap >= MAX_CHAIN_DISTANCE_METERS) {
                return snappedPath
            }
            val leadBearing = AheadFilter.bearingDegrees(anchor, first)
            if (previousHeadingDeg != null && previousHeadingDeg.isFinite()) {
                val delta = AheadFilter.shortestCircularAngleDiffDeg(previousHeadingDeg, leadBearing)
                if (delta >= MAX_CHAIN_HEADING_DELTA_DEG) {
                    return snappedPath
                }
            }
            if (snappedPath.size >= 2) {
                val second = snappedPath[1]
                if (AheadFilter.haversineMeters(first, second) >= 2.0) {
                    val pathBearing = AheadFilter.bearingDegrees(first, second)
                    val turnDelta = AheadFilter.shortestCircularAngleDiffDeg(leadBearing, pathBearing)
                    if (turnDelta >= MAX_CHAIN_HEADING_DELTA_DEG) {
                        return snappedPath
                    }
                }
                val last = snappedPath.last()
                if (AheadFilter.haversineMeters(anchor, last) >= 2.0) {
                    val overallBearing = AheadFilter.bearingDegrees(anchor, last)
                    val overallDelta = AheadFilter.shortestCircularAngleDiffDeg(leadBearing, overallBearing)
                    if (overallDelta >= 90.0) {
                        return snappedPath
                    }
                }
            }
            return buildList(snappedPath.size + 1) {
                add(anchor)
                addAll(snappedPath)
            }
        }

        /**
         * Segment continuity predicate used across recording and GPX 1.1 `<trkseg>` export:
         * keeps active driving breadcrumbs continuous across traffic-light stops, turns, stationary
         * Route Overview reselections (`< 120 s` and `<= 25 m` even if `tripSessionId` changed), and
         * brief GPS gaps under 120 seconds, splitting only on a genuine non-stationary session
         * restart, time gap `>= 120` seconds ([MAX_GAP_DURATION_MS]), or spatial teleport jump
         * `> 250.0` meters ([MAX_GAP_DISTANCE_METERS]).
         */
        fun canChainSegments(
            previousTripSessionId: String?,
            currentTripSessionId: String,
            elapsedMs: Long,
            distanceMeters: Double,
            previousHeadingDeg: Double? = null,
            currentHeadingDeg: Double? = null
        ): Boolean {
            if (elapsedMs < 0L || elapsedMs >= MAX_GAP_DURATION_MS) return false
            if (!distanceMeters.isFinite() || distanceMeters > MAX_GAP_DISTANCE_METERS) return false
            val sessionChanged = previousTripSessionId != null &&
                previousTripSessionId.isNotBlank() &&
                currentTripSessionId.isNotBlank() &&
                previousTripSessionId != currentTripSessionId
            if (sessionChanged) {
                // Do NOT force a <trkseg> split on tripSessionId change during an in-progress drive
                // when time gap < 120s and displacement <= 25m (e.g., red-light Route Overview).
                return distanceMeters <= STATIONARY_SESSION_BRIDGE_MAX_DIST_METERS
            }
            return true
        }

        /**
         * Determines whether two consecutive points within a trip should be connected
         * continuously ("connect the dots") or broken into a new track segment.
         * Splits only when:
         * - Trip session ID changes with `elapsedMs >= 120s` or `distanceMeters > 25m`
         * - Consecutive points reach a `>= 120`-second time gap ([MAX_GAP_DURATION_MS])
         * - Consecutive points exceed a `> 250.0`-meter spatial teleport jump ([MAX_GAP_DISTANCE_METERS])
         * - GNSS horizontal accuracy is worse than `35.0` meters ([MAX_VALID_ACCURACY_METERS])
         */
        fun shouldConnectGap(
            previousTripSessionId: String?,
            currentTripSessionId: String,
            elapsedMs: Long,
            distanceMeters: Double,
            horizontalAccuracyMeters: Float? = null,
            previousHeadingDeg: Double? = null,
            currentHeadingDeg: Double? = null,
            allowDeadReckoningPose: Boolean = false
        ): Boolean {
            if (!allowDeadReckoningPose &&
                horizontalAccuracyMeters != null &&
                (!horizontalAccuracyMeters.isFinite() || horizontalAccuracyMeters > MAX_VALID_ACCURACY_METERS)
            ) {
                return false
            }
            if (elapsedMs < 0L || elapsedMs >= MAX_GAP_DURATION_MS) return false
            if (!distanceMeters.isFinite() || distanceMeters > MAX_GAP_DISTANCE_METERS) return false
            val sessionChanged = previousTripSessionId != null &&
                previousTripSessionId.isNotBlank() &&
                currentTripSessionId.isNotBlank() &&
                previousTripSessionId != currentTripSessionId
            if (sessionChanged) {
                return distanceMeters <= STATIONARY_SESSION_BRIDGE_MAX_DIST_METERS
            }
            return true
        }

        /**
         * Pure-JVM adaptive capture spacing calculator for turn-aware breadcrumb recording:
         * - Sharp turns (`>= 25°` heading shift): emit sample at `6.0 m`
         * - Curves / turns (`>= 12°` heading shift): emit sample at `8.0 m`
         * - Slow crawl (`< 5.0 mph`, straight): emit sample at `10.0 m`
         * - Straightaways (`>= 5.0 mph`, `< 12°` shift): emit sample at `25.0 m`
         */
        fun computeRequiredSegmentSpacingMeters(
            speedMph: Double,
            previousHeadingDeg: Double?,
            currentHeadingDeg: Double?
        ): Double {
            val headingShiftDeg = if (previousHeadingDeg != null && previousHeadingDeg.isFinite() &&
                currentHeadingDeg != null && currentHeadingDeg.isFinite()
            ) {
                AheadFilter.shortestCircularAngleDiffDeg(previousHeadingDeg, currentHeadingDeg)
            } else {
                0.0
            }
            return when {
                headingShiftDeg >= SHARP_TURN_HEADING_DELTA_DEG -> SHARP_TURN_MIN_SEGMENT_METERS
                headingShiftDeg >= CURVE_HEADING_DELTA_DEG -> TURN_CORNER_MIN_SEGMENT_METERS
                speedMph < STRAIGHT_SPEED_THRESHOLD_MPH -> MIN_CRAWL_DISPLACEMENT_METERS
                else -> MIN_SEGMENT_METERS
            }
        }

        /**
         * Pure-JVM gap/jump polyline split guard preventing straight diagonal chords across blocks.
         * Returns `true` when consecutive points must split into separate polylines because of:
         * - A time gap `< 0` or `>= MAX_GAP_DURATION_MS` (`120_000L ms`),
         * - A spatial jump `> MAX_GAP_DISTANCE_METERS` (`250.0 m`) or non-finite distance,
         * - Degraded horizontal accuracy `> MAX_VALID_ACCURACY_METERS` (`35.0f m`),
         * - A non-stationary session restart (`distanceMeters > 25.0 m`), OR
         * - An unbridged sharp jump (`distanceMeters > 40.0 m`) without intermediate turn samples
         *   where heading or chord bearing shifts by `>= 45.0°`.
         */
        fun shouldSplitPolylineSegment(
            previousTripSessionId: String?,
            currentTripSessionId: String,
            elapsedMs: Long,
            distanceMeters: Double,
            horizontalAccuracyMeters: Float? = null,
            previousHeadingDeg: Double? = null,
            currentHeadingDeg: Double? = null,
            chordBearingDeg: Double? = null,
            allowDeadReckoningPose: Boolean = false
        ): Boolean {
            if (!shouldConnectGap(
                    previousTripSessionId = previousTripSessionId,
                    currentTripSessionId = currentTripSessionId,
                    elapsedMs = elapsedMs,
                    distanceMeters = distanceMeters,
                    horizontalAccuracyMeters = horizontalAccuracyMeters,
                    previousHeadingDeg = previousHeadingDeg,
                    currentHeadingDeg = currentHeadingDeg,
                    allowDeadReckoningPose = allowDeadReckoningPose
                )
            ) {
                return true
            }
            if (distanceMeters > UNBRIDGED_JUMP_SPLIT_MIN_DISTANCE_METERS) {
                if (previousHeadingDeg != null && previousHeadingDeg.isFinite() &&
                    currentHeadingDeg != null && currentHeadingDeg.isFinite() &&
                    AheadFilter.shortestCircularAngleDiffDeg(previousHeadingDeg, currentHeadingDeg) >=
                    UNBRIDGED_JUMP_SPLIT_HEADING_DELTA_DEG
                ) {
                    return true
                }
                if (previousHeadingDeg != null && previousHeadingDeg.isFinite() &&
                    chordBearingDeg != null && chordBearingDeg.isFinite() &&
                    AheadFilter.shortestCircularAngleDiffDeg(previousHeadingDeg, chordBearingDeg) >=
                    UNBRIDGED_JUMP_SPLIT_HEADING_DELTA_DEG
                ) {
                    return true
                }
            }
            return false
        }

        /**
         * Turn-preserving Ramer-Douglas-Peucker polyline simplification for archived 7-day
         * breadcrumb chains older than the active driving session so a full 7-day history renders
         * at 60 fps on SYNC 4A without flattening genuine turns (`>= 12°`) into diagonal chords.
         */
        fun simplifyDouglasPeucker(
            points: List<LatLngPoint>,
            toleranceMeters: Double = DEFAULT_SIMPLIFY_TOLERANCE_METERS
        ): List<LatLngPoint> {
            if (points.size <= 2 || toleranceMeters <= 0.0) return points
            val keep = BooleanArray(points.size)
            keep[0] = true
            keep[points.lastIndex] = true

            // Pin genuine interior turn vertices so Douglas-Peucker never cuts diagonal chords across corners.
            for (i in 1 until points.lastIndex) {
                val dPrev = AheadFilter.haversineMeters(points[i - 1], points[i])
                val dNext = AheadFilter.haversineMeters(points[i], points[i + 1])
                if (dPrev.isFinite() && dNext.isFinite() && dPrev >= 4.0 && dNext >= 4.0) {
                    val b1 = AheadFilter.bearingDegrees(points[i - 1], points[i])
                    val b2 = AheadFilter.bearingDegrees(points[i], points[i + 1])
                    val turnDeg = AheadFilter.shortestCircularAngleDiffDeg(b1, b2)
                    if (turnDeg >= CURVE_HEADING_DELTA_DEG &&
                        perpendicularDistanceMeters(points[i], points[i - 1], points[i + 1]) >= 1.5
                    ) {
                        keep[i] = true
                    }
                }
            }

            val stack = ArrayDeque<IntRange>()
            var spanStart = 0
            for (i in 1 until points.size) {
                if (keep[i]) {
                    if (i - spanStart > 1) {
                        stack.addLast(spanStart..i)
                    }
                    spanStart = i
                }
            }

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
         * Produces a **directional** spatial corridor key for two endpoints quantized to ~35m cells
         * plus an 8-sector heading octant so opposing sides of a two-lane or divided road remain
         * distinct instead of collapsing onto a single centerline.
         */
        fun buildCorridorKey(
            startLat: Double,
            startLng: Double,
            endLat: Double,
            endLng: Double
        ): String {
            val a = "${floor(startLat / CELL_DEGREES).toLong()}_${floor(startLng / CELL_DEGREES).toLong()}"
            val b = "${floor(endLat / CELL_DEGREES).toLong()}_${floor(endLng / CELL_DEGREES).toLong()}"
            val bearing = AheadFilter.bearingDegrees(LatLngPoint(startLat, startLng), LatLngPoint(endLat, endLng))
            val octant = (((bearing + 22.5) % 360.0) / 45.0).toInt().coerceIn(0, 7)
            return "$a>$b|h$octant"
        }

        /**
         * Aggregates raw 7-day segments by corridor key while reserving dedicated continuous
         * capacity for the active driving session so earlier segments of an in-progress drive
         * never disappear behind historical repeat corridors and tight corner sub-segments inside
         * a ~35 m corridor cell are never collapsed away mid-drive.
         */
        fun aggregateSegments(
            entities: List<RouteBreadcrumbEntity>,
            nowMs: Long = System.currentTimeMillis(),
            activeTripSessionId: String? = null
        ): List<RenderedBreadcrumbSegment> {
            if (entities.isEmpty()) return emptyList()
            val cutoff = nowMs - RETENTION_MS
            var allWithinCutoff = true
            for (i in entities.indices) {
                if (entities[i].recordedAtMs < cutoff) {
                    allWithinCutoff = false
                    break
                }
            }
            val valid = if (allWithinCutoff) {
                entities
            } else {
                entities.filter { it.recordedAtMs >= cutoff }
            }
            if (valid.isEmpty()) return emptyList()

            val grouped = valid.groupBy { it.corridorKey }
            val corridorTripCounts = HashMap<String, Int>(grouped.size)
            val seenTripIds = HashSet<String>()
            grouped.forEach { (key, bucket) ->
                seenTripIds.clear()
                for (i in bucket.indices) {
                    val entity = bucket[i]
                    seenTripIds.add(entity.tripSessionId.ifBlank { entity.recordedAtMs.toString() })
                }
                val distinctTrips = seenTripIds.size
                // Count both distinct trips and repeat passes (at least 1)
                corridorTripCounts[key] = maxOf(distinctTrips, bucket.size)
            }
            seenTripIds.clear()

            val resolvedActiveSessionId = activeTripSessionId?.trim()?.takeIf { it.isNotEmpty() }
                ?: valid.maxByOrNull { it.recordedAtMs }
                    ?.takeIf { (nowMs - it.recordedAtMs) in 0L..ARCHIVED_SESSION_CUTOFF_AGE_MS }
                    ?.tripSessionId
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }

            val activeSessionSegments = if (resolvedActiveSessionId != null) {
                valid.asSequence()
                    .filter { it.tripSessionId == resolvedActiveSessionId }
                    .sortedWith(compareBy<RouteBreadcrumbEntity> { it.recordedAtMs }.thenBy { it.id })
                    .toList()
                    .takeLast(MAX_ACTIVE_SESSION_RENDERED_SEGMENTS)
            } else {
                emptyList()
            }

            val activeRendered = ArrayList<RenderedBreadcrumbSegment>(activeSessionSegments.size)
            val activeCorridorKeys = HashSet<String>(activeSessionSegments.size)
            for (entity in activeSessionSegments) {
                activeCorridorKeys.add(entity.corridorKey)
                activeRendered.add(
                    RenderedBreadcrumbSegment(
                        startLat = entity.startLat,
                        startLng = entity.startLng,
                        endLat = entity.endLat,
                        endLng = entity.endLng,
                        tripCount = corridorTripCounts[entity.corridorKey] ?: 1,
                        lastRecordedAtMs = entity.recordedAtMs
                    )
                )
            }

            val remainingBudget = (MAX_RENDERED_SEGMENTS - activeRendered.size).coerceAtLeast(0)
            if (remainingBudget == 0) {
                return activeRendered
            }

            val historicalRendered = grouped.entries
                .asSequence()
                .filter { (key, _) -> key !in activeCorridorKeys }
                .map { (key, bucket) ->
                    val newest = bucket.maxBy { it.recordedAtMs }
                    RenderedBreadcrumbSegment(
                        startLat = newest.startLat,
                        startLng = newest.startLng,
                        endLat = newest.endLat,
                        endLng = newest.endLng,
                        tripCount = corridorTripCounts[key] ?: 1,
                        lastRecordedAtMs = newest.recordedAtMs
                    )
                }
                .sortedWith(
                    compareByDescending<RenderedBreadcrumbSegment> { it.tripCount }
                        .thenByDescending { it.lastRecordedAtMs }
                )
                .take(remainingBudget)
                .toList()

            return if (activeRendered.isEmpty()) {
                historicalRendered
            } else {
                ArrayList<RenderedBreadcrumbSegment>(activeRendered.size + historicalRendered.size).apply {
                    addAll(activeRendered)
                    addAll(historicalRendered)
                }
            }
        }
    }

    private var lastAnchor: LatLngPoint? = null
    private var lastAnchorTimestampMs: Long? = null
    private var lastAnchorTripSessionId: String? = null
    private var lastAnchorHeadingDeg: Double? = null
    private var lastSmoothedGnss: LatLngPoint? = null
    private var pendingStubSegment: RouteBreadcrumbEntity? = null
    private var activeChainHasPersistedSegment: Boolean = false
    private var lastPrunedAtMs: Long = 0L
    private val freeDriveSnapWindow = ArrayDeque<TomTomRoadSnapper.RawGpsFix>()
    private var lastFreeDriveSnapMs: Long = 0L
    private val arrivalStateLock = Any()
    @Volatile private var arrivalApproachActive: Boolean = false
    @Volatile private var arrivalStationarySinceMs: Long? = null
    @Volatile private var arrivalCutoffLatched: Boolean = false
    @Volatile private var tripExplicitlyEnded: Boolean = false

    /**
     * Marks that the vehicle has approached a destination so breadcrumb recording stays open
     * while rolling (e.g. 8–9 mph into a driveway or garage) until either explicitly ended via
     * [markTripExplicitlyEnded] or stationary (`< 2.0 mph`) for 15 continuous seconds.
     */
    fun markDestinationApproached(nowMs: Long = System.currentTimeMillis()) {
        synchronized(arrivalStateLock) {
            arrivalApproachActive = true
            arrivalStationarySinceMs = null
            arrivalCutoffLatched = false
            tripExplicitlyEnded = false
        }
    }

    fun isAwaitingArrivalCutoff(): Boolean = arrivalApproachActive

    internal fun isCutoffOrEndedLatched(): Boolean = arrivalCutoffLatched || tripExplicitlyEnded

    /**
     * Immediately ends post-arrival continuation, latches the post-trip cutoff until driving
     * resumes (`>= 5.0 mph`), and resets the polyline anchor for an explicit trip stop, new
     * navigation session, or service teardown.
     */
    fun markTripExplicitlyEnded() {
        synchronized(arrivalStateLock) {
            arrivalApproachActive = false
            arrivalStationarySinceMs = null
            arrivalCutoffLatched = false
            tripExplicitlyEnded = true
        }
        resetAnchor()
    }

    /**
     * Evaluates whether post-arrival / post-trip recording should stay cut off. Latches once the
     * vehicle has remained continuously below [ARRIVAL_STATIONARY_SPEED_MPH] (`2.0 mph`) for at
     * least [ARRIVAL_STATIONARY_DURATION_MS] (`15 s`) after approaching a destination, and
     * automatically clears the cutoff/ended latch (resetting the previous anchor/stub) once
     * Free-Drive travel resumes at `>= 5.0 mph` ([STRAIGHT_SPEED_THRESHOLD_MPH]).
     */
    fun evaluateArrivalCutoff(
        speedMph: Double,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        var shouldResetAnchor = false
        val isCutOff = synchronized(arrivalStateLock) {
            val latched = arrivalCutoffLatched || tripExplicitlyEnded
            if (latched) {
                if (shouldAutoResumeBreadcrumbsAfterCutoff(
                        isCutoffOrEndedLatched = true,
                        speedMph = speedMph
                    )
                ) {
                    arrivalCutoffLatched = false
                    tripExplicitlyEnded = false
                    arrivalApproachActive = false
                    arrivalStationarySinceMs = null
                    shouldResetAnchor = true
                    return@synchronized false
                }
                return@synchronized true
            }
            if (!arrivalApproachActive) return@synchronized false
            if (speedMph.isFinite() && speedMph >= ARRIVAL_STATIONARY_SPEED_MPH) {
                arrivalStationarySinceMs = null
                return@synchronized false
            }
            val stationarySince = arrivalStationarySinceMs
            if (stationarySince == null) {
                arrivalStationarySinceMs = nowMs
                return@synchronized false
            }
            if ((nowMs - stationarySince) >= ARRIVAL_STATIONARY_DURATION_MS) {
                arrivalApproachActive = false
                arrivalStationarySinceMs = null
                arrivalCutoffLatched = true
                shouldResetAnchor = true
                true
            } else {
                false
            }
        }
        if (shouldResetAnchor) {
            resetAnchor()
        }
        return isCutOff
    }

    fun resetAnchor() {
        lastAnchor = null
        lastAnchorTimestampMs = null
        lastAnchorTripSessionId = null
        lastAnchorHeadingDeg = null
        lastSmoothedGnss = null
        pendingStubSegment = null
        activeChainHasPersistedSegment = false
        freeDriveSnapWindow.clear()
        lastFreeDriveSnapMs = 0L
    }

    private fun smoothGnssCoordinate(raw: LatLngPoint, speedMph: Double): LatLngPoint {
        val prev = lastSmoothedGnss
        val smoothed = if (prev == null || AheadFilter.haversineMeters(prev, raw) > MAX_CHAIN_DISTANCE_METERS) {
            raw
        } else {
            val alpha = if (speedMph < STRAIGHT_SPEED_THRESHOLD_MPH) 0.55 else 0.78
            LatLngPoint(
                lat = prev.lat + (raw.lat - prev.lat) * alpha,
                lng = prev.lng + (raw.lng - prev.lng) * alpha
            )
        }
        lastSmoothedGnss = smoothed
        return smoothed
    }

    private suspend fun persistSegmentWithStubGuard(segment: RouteBreadcrumbEntity): Boolean {
        if (activeChainHasPersistedSegment) {
            dao.insertSegment(segment)
            return true
        }
        val pending = pendingStubSegment
        if (pending == null) {
            // Hold a 2-point stub until a 3rd vertex confirms a real chain (discarding orphan <3-pt stubs)
            pendingStubSegment = segment
            return false
        }
        val pendingHeading = AheadFilter.bearingDegrees(
            LatLngPoint(pending.startLat, pending.startLng),
            LatLngPoint(pending.endLat, pending.endLng)
        )
        val segHeading = AheadFilter.bearingDegrees(
            LatLngPoint(segment.startLat, segment.startLng),
            LatLngPoint(segment.endLat, segment.endLng)
        )
        val gapMeters = AheadFilter.haversineMeters(
            LatLngPoint(pending.endLat, pending.endLng),
            LatLngPoint(segment.startLat, segment.startLng)
        )
        val elapsedMs = segment.recordedAtMs - pending.recordedAtMs
        return if (canChainSegments(
                previousTripSessionId = pending.tripSessionId,
                currentTripSessionId = segment.tripSessionId,
                elapsedMs = elapsedMs,
                distanceMeters = gapMeters,
                previousHeadingDeg = pendingHeading,
                currentHeadingDeg = segHeading
            )
        ) {
            dao.insertSegment(pending)
            dao.insertSegment(segment)
            pendingStubSegment = null
            activeChainHasPersistedSegment = true
            true
        } else {
            // Discard disconnected orphan stub and start buffering from the new segment
            pendingStubSegment = segment
            false
        }
    }

    suspend fun recordLocation(
        location: Location,
        speedMph: Double,
        tripSessionId: String,
        nowMs: Long = System.currentTimeMillis(),
        isDeadReckoned: Boolean = false,
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        enableFreeDriveRoadSnap: Boolean = true,
        freeDriveSnapFn: ((List<TomTomRoadSnapper.RawGpsFix>) -> List<LatLngPoint>?)? = null,
        allowDeadReckoningPose: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        // Never persist simulated loop or synthetic replay coordinates to the 7-day Room store.
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            markTripExplicitlyEnded()
            return@withContext false
        }
        // Keep mid-drive tunnel dead-reckoning strictly ephemeral unless the caller explicitly
        // opts in a bounded NO_GPS_GARAGE_EXIT_DR pose via [allowDeadReckoningPose].
        if (!allowDeadReckoningPose &&
            (isDeadReckoned || location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING)
        ) {
            return@withContext false
        }
        // Evaluate post-arrival stationary cutoff before speed-gating so rolling into a driveway
        // or garage continues appending until < 2.0 mph holds for 15 continuous seconds.
        if (evaluateArrivalCutoff(speedMph, nowMs)) {
            return@withContext false
        }
        val accuracyMeters = if (location.hasAccuracy()) location.accuracy else null
        if (!allowDeadReckoningPose &&
            accuracyMeters != null &&
            (!accuracyMeters.isFinite() || accuracyMeters > MAX_VALID_ACCURACY_METERS)
        ) {
            // Skip momentary noisy fixes (> 35m) without resetting anchor so brief GPS blips <120s do not split <trkseg>
            return@withContext false
        }

        val rawCurrent = LatLngPoint(location.latitude, location.longitude)
        val prev = lastAnchor
        val prevTs = lastAnchorTimestampMs
        val prevHeading = lastAnchorHeadingDeg
        val distFromPrev = prev?.let { AheadFilter.haversineMeters(it, rawCurrent) }

        // Stationary Red-Light Drift Gate (< 1.5 mph): never flush/commit 0 mph GPS wander
        // (and for bounded indoor DR poses, strictly require moving speed > 1.5 mph).
        if (allowDeadReckoningPose) {
            if (!speedMph.isFinite() || speedMph <= STATIONARY_DRIFT_SPEED_MPH) {
                return@withContext false
            }
        } else if (!shouldAllowSlowOrStationaryRecord(speedMph, accuracyMeters, distFromPrev)) {
            return@withContext false
        }

        val smoothedCurrent = smoothGnssCoordinate(rawCurrent, speedMph)
        val currentHeading = if (location.hasBearing()) location.bearing.toDouble() else null
        if (prev == null || prevTs == null) {
            lastAnchor = rawCurrent
            lastAnchorTimestampMs = nowMs
            lastAnchorTripSessionId = tripSessionId
            lastAnchorHeadingDeg = currentHeading
            lastSmoothedGnss = rawCurrent
            pendingStubSegment = null
            activeChainHasPersistedSegment = false
            freeDriveSnapWindow.clear()
            freeDriveSnapWindow.addLast(TomTomRoadSnapper.RawGpsFix(rawCurrent.lat, rawCurrent.lng, currentHeading, nowMs))
            return@withContext false
        }

        if (nowMs <= prevTs) return@withContext false
        val elapsedMs = nowMs - prevTs
        val distMeters = distFromPrev ?: AheadFilter.haversineMeters(prev, rawCurrent)
        val effectiveHeading = currentHeading ?: if (distMeters >= 5.0) {
            AheadFilter.bearingDegrees(prev, rawCurrent)
        } else {
            prevHeading
        }

        // Start a fresh track segment on genuine session restart, time gap >= 120s, teleport jump > 250m,
        // or an unbridged sharp jump (> 40m with >= 45° heading/chord shift) without intermediate samples.
        val chordBearing = if (distMeters >= 2.0) {
            AheadFilter.bearingDegrees(prev, rawCurrent)
        } else {
            null
        }
        if (shouldSplitPolylineSegment(
                previousTripSessionId = lastAnchorTripSessionId,
                currentTripSessionId = tripSessionId,
                elapsedMs = elapsedMs,
                distanceMeters = distMeters,
                horizontalAccuracyMeters = accuracyMeters,
                previousHeadingDeg = prevHeading,
                currentHeadingDeg = effectiveHeading,
                chordBearingDeg = chordBearing,
                allowDeadReckoningPose = allowDeadReckoningPose
            )
        ) {
            lastAnchor = rawCurrent
            lastAnchorTimestampMs = nowMs
            lastAnchorTripSessionId = tripSessionId
            lastAnchorHeadingDeg = effectiveHeading
            lastSmoothedGnss = rawCurrent
            pendingStubSegment = null
            activeChainHasPersistedSegment = false
            freeDriveSnapWindow.clear()
            freeDriveSnapWindow.addLast(TomTomRoadSnapper.RawGpsFix(rawCurrent.lat, rawCurrent.lng, effectiveHeading, nowMs))
            return@withContext false
        }

        // Adaptive turn-aware curve & crawl spacing:
        // - Sharp turns (heading shift >= 25°): emit vertex at 6m
        // - Curves / turns (heading shift >= 12°): emit vertex at 8m
        // - Bounded indoor garage-exit DR poses: cap spacing to 6-8m so short decks capture cleanly
        // - Slow crawl (2.5–5.0 mph): gate by >= 10m displacement to eliminate crawl gaps without parked jitter
        // - Straightaways (>= 5.0 mph, heading shift < 12°): keep 25m spacing
        val headingShiftDeg = if (prevHeading != null && prevHeading.isFinite() &&
            effectiveHeading != null && effectiveHeading.isFinite()
        ) {
            AheadFilter.shortestCircularAngleDiffDeg(prevHeading, effectiveHeading)
        } else {
            0.0
        }
        val baseRequiredSpacingMeters = computeRequiredSegmentSpacingMeters(
            speedMph = speedMph,
            previousHeadingDeg = prevHeading,
            currentHeadingDeg = effectiveHeading
        )
        val requiredSpacingMeters = if (allowDeadReckoningPose) {
            minOf(baseRequiredSpacingMeters, TURN_CORNER_MIN_SEGMENT_METERS)
        } else {
            baseRequiredSpacingMeters
        }
        if (distMeters < requiredSpacingMeters) return@withContext false

        // Tier 1: Active Navigation — locally snap segment onto TomTom active route curve (zero API cost)
        val routeSnappedPath = if (activeRoutePoints.size >= 2) {
            TomTomRoadSnapper.snapSegmentToActiveRoute(
                start = prev,
                end = rawCurrent,
                activeRoutePoints = activeRoutePoints,
                headingDeg = effectiveHeading
            )?.let { candidate ->
                TomTomRoadSnapper.filterSnappedPathSpikes(
                    snappedPath = candidate,
                    travelStart = prev,
                    travelEnd = rawCurrent,
                    previousHeadingDeg = prevHeading,
                    currentHeadingDeg = effectiveHeading
                )
            }
        } else {
            null
        }

        // Tier 2: Free-Driving — opportunistic road-snap via TomTom Snap to Roads v1.
        // The 5s throttle only rate-limits external snap API queries and NEVER blocks point commits:
        // when throttled, offline, rejected by spike filtering, or recording bounded indoor DR poses,
        // we immediately commit the trajectory point and advance the snap window tail.
        val snappedPath: List<LatLngPoint>? = if (routeSnappedPath != null) {
            freeDriveSnapWindow.clear()
            routeSnappedPath
        } else if (enableFreeDriveRoadSnap && !allowDeadReckoningPose) {
            freeDriveSnapWindow.addLast(TomTomRoadSnapper.RawGpsFix(rawCurrent.lat, rawCurrent.lng, effectiveHeading, nowMs))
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
                val rawSnapped = if (freeDriveSnapFn != null) {
                    runCatching { freeDriveSnapFn(batch) }.getOrNull()
                } else {
                    TomTomRoadSnapper.snapFreeDriveBatch(batch)
                }
                val validatedSnapped = rawSnapped?.takeIf { it.size >= 2 }?.let { candidate ->
                    val batchStart = batch.first().let { LatLngPoint(it.lat, it.lng) }
                    val batchEnd = batch.last().let { LatLngPoint(it.lat, it.lng) }
                    TomTomRoadSnapper.filterSnappedPathSpikes(
                        snappedPath = candidate,
                        travelStart = batchStart,
                        travelEnd = batchEnd,
                        previousHeadingDeg = batch.first().headingDeg ?: prevHeading,
                        currentHeadingDeg = batch.last().headingDeg ?: effectiveHeading
                    )
                }
                if (validatedSnapped != null && validatedSnapped.size >= 2) {
                    // Retain only the tail fix to anchor the next consecutive batch cleanly
                    val tail = freeDriveSnapWindow.lastOrNull()
                    freeDriveSnapWindow.clear()
                    if (tail != null) {
                        freeDriveSnapWindow.addLast(
                            tail.copy(lat = validatedSnapped.last().lat, lng = validatedSnapped.last().lng)
                        )
                    }
                    validatedSnapped
                } else {
                    null
                }
            } else {
                null
            }
        } else {
            null
        }

        val persistedAny: Boolean
        if (snappedPath != null && snappedPath.size >= 2) {
            val forwardAligned = alignSnappedPathForward(
                anchor = prev,
                rawEnd = rawCurrent,
                snappedPath = snappedPath
            )
            val continuousPath = stitchPathFromAnchor(prev, forwardAligned, prevHeading)
            persistedAny = insertPolylineSegments(continuousPath, prevTs, nowMs, tripSessionId)
            lastAnchor = continuousPath.last()
        } else {
            // Immediately commit the live GNSS segment when Free-Drive road-snapping is
            // throttled, offline, disabled, or spike-filtered so no segment is ever dropped.
            // On turns (>= 12°), pin the exact raw corner coordinate to avoid cutting corners inward.
            val targetEnd = if (headingShiftDeg >= CURVE_HEADING_DELTA_DEG) {
                lastSmoothedGnss = rawCurrent
                rawCurrent
            } else {
                smoothedCurrent
            }
            val safeDistMeters = AheadFilter.haversineMeters(prev, targetEnd)
            val hops = kotlin.math.ceil(safeDistMeters / SUBDIVIDE_STEP_METERS).toInt().coerceIn(1, 16)
            val subdividedPath = buildList(hops + 1) {
                add(prev)
                for (i in 1..hops) {
                    if (i == hops) {
                        add(targetEnd)
                    } else {
                        val fraction = i.toDouble() / hops.toDouble()
                        add(
                            LatLngPoint(
                                lat = prev.lat + (targetEnd.lat - prev.lat) * fraction,
                                lng = prev.lng + (targetEnd.lng - prev.lng) * fraction
                            )
                        )
                    }
                }
            }
            persistedAny = insertPolylineSegments(subdividedPath, prevTs, nowMs, tripSessionId)
            lastAnchor = targetEnd
            // Advance snap window tail to the committed point so subsequent unthrottled snaps
            // never backtrack over or duplicate already-committed smoothed GNSS segments.
            freeDriveSnapWindow.clear()
            freeDriveSnapWindow.addLast(
                TomTomRoadSnapper.RawGpsFix(targetEnd.lat, targetEnd.lng, effectiveHeading, nowMs)
            )
        }

        lastAnchorTimestampMs = nowMs
        lastAnchorTripSessionId = tripSessionId
        lastAnchorHeadingDeg = effectiveHeading

        if (nowMs - lastPrunedAtMs > 6L * 60L * 60L * 1_000L) {
            lastPrunedAtMs = nowMs
            dao.pruneBefore(nowMs - RETENTION_MS)
            enforceFifoStorageCap()
        }
        persistedAny
    }

    private suspend fun insertPolylineSegments(
        path: List<LatLngPoint>,
        prevTs: Long,
        nowMs: Long,
        tripSessionId: String
    ): Boolean {
        val timedSegments = buildTimedPolylineSegments(path = path, prevTs = prevTs, nowMs = nowMs)
        if (timedSegments.isEmpty()) return false

        var persistedAny = false
        for ((a, b, segTs) in timedSegments) {
            val key = buildCorridorKey(a.lat, a.lng, b.lat, b.lng)
            if (persistSegmentWithStubGuard(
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
            ) {
                persistedAny = true
            }
        }
        return persistedAny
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
            aggregateSegments(rows, nowMs, activeTripSessionId = lastAnchorTripSessionId)
        }

    /**
     * Loads and aggregates the 7-day rolling breadcrumb trail alongside the active raw segment
     * count, eliding the secondary SQLite count query whenever [RouteBreadcrumbDao.getRecentSince]
     * returns fewer than [RECENT_BREADCRUMB_QUERY_LIMIT] (`12,000`) rows (`C2-OPT-15`).
     */
    suspend fun loadAggregated7DayTrailWithCount(
        nowMs: Long = System.currentTimeMillis(),
        activeTripSessionId: String? = null
    ): Pair<List<RenderedBreadcrumbSegment>, Int> =
        withContext(Dispatchers.IO) {
            val cutoff = nowMs - RETENTION_MS
            dao.pruneBefore(cutoff)
            enforceFifoStorageCap()
            val rows = dao.getRecentSince(cutoff)
            val rawCount = if (rows.size >= RECENT_BREADCRUMB_QUERY_LIMIT) {
                dao.countSince(cutoff)
            } else {
                rows.size
            }
            val trail = aggregateSegments(
                entities = rows,
                nowMs = nowMs,
                activeTripSessionId = activeTripSessionId ?: lastAnchorTripSessionId
            )
            trail to rawCount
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
