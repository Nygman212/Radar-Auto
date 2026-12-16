package com.example.service

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.db.RouteBreadcrumbEntity
import com.example.state.AlertEncounter
import com.example.state.RoadAlert
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

enum class GeospatialExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String
) {
    GPX(extension = "txt", mimeType = "text/plain", label = "GPX 1.1"),
    GEOJSON(extension = "geojson", mimeType = "application/geo+json", label = "GeoJSON")
}

/**
 * Pure, zero-storage-permission geospatial session exporter producing standards-compliant
 * GPX 1.1 XML and GeoJSON FeatureCollection files under `cacheDir/exports/`, shared via
 * Android [FileProvider] and `Intent.ACTION_SEND`.
 *
 * Includes the last 24 hours of route breadcrumbs, recorded Uniden R8 radar encounters,
 * and currently active WzSabre alerts.
 */
object SessionGeospatialExporter {

    const val DEFAULT_EXPORT_WINDOW_MS: Long = 24L * 60L * 60L * 1_000L
    private const val EXPORTS_SUBDIR = "exports"

    private val FILE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneOffset.UTC)

    fun formatIsoUtc(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs.coerceAtLeast(0L)).toString()

    fun escapeXml(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length + 12)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private const val VERTEX_EPSILON_DEG = 1e-7
    private const val CHAIN_LINK_EPSILON_DEG = 1e-5
    private const val GPX_DEDUP_MIN_DISTANCE_METERS = 0.5
    private const val GPX_LEAP_MAX_DT_MS = 5L
    private const val GPX_LEAP_MIN_DIST_METERS = 5.0
    private const val MIN_ESTIMATED_SPEED_MPS = 2.0
    private const val MAX_ESTIMATED_SPEED_MPS = 40.0
    private const val DEFAULT_ESTIMATED_SPEED_MPS = 13.4112 // ~30 mph
    private const val SAWTOOTH_SPIKE_SPEED_MPS = 38.0 // ~85 mph implied sub-second spike threshold
    private const val SAWTOOTH_BURST_MAX_DT_MS = 1_600L
    private const val SAWTOOTH_SUBSECOND_DT_MS = 950L
    private const val SAWTOOTH_SPEED_RATIO_THRESHOLD = 1.65

    private fun coordsMatch(lat1: Double, lng1: Double, lat2: Double, lng2: Double, epsilon: Double): Boolean {
        return abs(lat1 - lat2) <= epsilon && abs(lng1 - lng2) <= epsilon
    }

    private fun sameFormattedGpxVertex(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Boolean {
        if (coordsMatch(lat1, lng1, lat2, lng2, VERTEX_EPSILON_DEG)) return true
        return String.format(Locale.US, "%.6f", lat1) == String.format(Locale.US, "%.6f", lat2) &&
            String.format(Locale.US, "%.6f", lng1) == String.format(Locale.US, "%.6f", lng2)
    }

    private fun isNearDuplicateVertex(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Boolean {
        if (sameFormattedGpxVertex(lat1, lng1, lat2, lng2)) return true
        val distMeters = com.example.sabre.AheadFilter.haversineMeters(
            com.example.state.LatLngPoint(lat1, lng1),
            com.example.state.LatLngPoint(lat2, lng2)
        )
        return distMeters.isFinite() && distMeters < GPX_DEDUP_MIN_DISTANCE_METERS
    }

    private fun isArtificialMicroLeap(distMeters: Double, dtMs: Long): Boolean =
        dtMs <= GPX_LEAP_MAX_DT_MS && distMeters.isFinite() && distMeters > GPX_LEAP_MIN_DIST_METERS

    private fun estimateNeighborPaceMps(
        chainCrumbs: List<RouteBreadcrumbEntity>,
        targetIdx: Int
    ): Double {
        val probeOffsets = intArrayOf(1, -1, 2, -2, 3, -3)
        for (offset in probeOffsets) {
            val idx = targetIdx + offset
            if (idx !in 1 until chainCrumbs.size) continue
            val prevSeg = chainCrumbs[idx - 1]
            val seg = chainCrumbs[idx]
            val dtMs = seg.recordedAtMs - prevSeg.recordedAtMs
            if (dtMs <= 50L) continue
            val distMeters = com.example.sabre.AheadFilter.haversineMeters(
                com.example.state.LatLngPoint(seg.startLat, seg.startLng),
                com.example.state.LatLngPoint(seg.endLat, seg.endLng)
            )
            if (distMeters.isFinite() && distMeters >= 1.5) {
                val speedMps = distMeters / (dtMs.toDouble() / 1_000.0)
                if (speedMps.isFinite() && speedMps > 0.0) {
                    return speedMps.coerceIn(MIN_ESTIMATED_SPEED_MPS, MAX_ESTIMATED_SPEED_MPS)
                }
            }
        }
        return DEFAULT_ESTIMATED_SPEED_MPS
    }

    private fun isInteriorVertexOutOfSpatialOrder(
        prevLat: Double,
        prevLng: Double,
        midLat: Double,
        midLng: Double,
        nextLat: Double,
        nextLng: Double
    ): Boolean {
        val prevPt = com.example.state.LatLngPoint(prevLat, prevLng)
        val midPt = com.example.state.LatLngPoint(midLat, midLng)
        val nextPt = com.example.state.LatLngPoint(nextLat, nextLng)
        val chordDist = com.example.sabre.AheadFilter.haversineMeters(prevPt, nextPt)
        val d1 = com.example.sabre.AheadFilter.haversineMeters(prevPt, midPt)
        val d2 = com.example.sabre.AheadFilter.haversineMeters(midPt, nextPt)
        if (!chordDist.isFinite() || !d1.isFinite() || !d2.isFinite()) return false
        if (chordDist < 1.0) return true

        val midLatRad = Math.toRadians((prevLat + nextLat) * 0.5)
        val mPerDegLat = 111_320.0
        val mPerDegLng = (111_320.0 * kotlin.math.cos(midLatRad)).coerceAtLeast(1.0)
        val ax = (nextLng - prevLng) * mPerDegLng
        val ay = (nextLat - prevLat) * mPerDegLat
        val axisLen = kotlin.math.hypot(ax, ay)
        if (axisLen >= 1.0) {
            val px = (midLng - prevLng) * mPerDegLng
            val py = (midLat - prevLat) * mPerDegLat
            val projAlong = (px * ax + py * ay) / axisLen
            // Backtrack behind prevPt or overshoot past nextPt
            if (projAlong < -0.5 || projAlong > axisLen + 0.5) {
                return true
            }
        }
        // Short lateral sawtooth bounce (snapped vs. raw offset)
        if (chordDist < 45.0 && (d1 + d2) > chordDist * 1.15) {
            return true
        }
        return false
    }

    /**
     * Removes oscillating snapped-vs-raw interior sawtooth vertices and smoothly redistributes
     * timestamps by cumulative haversine arc length across sub-second / uneven speed bursts so
     * GPX tracks never exhibit half-second fast/slow oscillations or >85 mph implied spikes.
     */
    internal fun sanitizeSawtoothAndRedistributeTimestamps(
        rawPts: List<Triple<Double, Double, Long>>
    ): List<Triple<Double, Double, Long>> {
        if (rawPts.size < 3) return rawPts
        var pts = rawPts.toMutableList()

        // Pass 1: Collapse interior spatial reversals and alternating snapped/raw sawtooth spikes
        repeat(3) {
            if (pts.size < 3) return@repeat
            val filtered = ArrayList<Triple<Double, Double, Long>>(pts.size)
            filtered.add(pts.first())
            var droppedAny = false
            for (i in 1 until pts.lastIndex) {
                val a = filtered.last()
                val b = pts[i]
                val c = pts[i + 1]
                val dtAB = b.third - a.third
                val dtBC = c.third - b.third
                val dtAC = c.third - a.third
                val dAB = com.example.sabre.AheadFilter.haversineMeters(
                    com.example.state.LatLngPoint(a.first, a.second),
                    com.example.state.LatLngPoint(b.first, b.second)
                ).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val dBC = com.example.sabre.AheadFilter.haversineMeters(
                    com.example.state.LatLngPoint(b.first, b.second),
                    com.example.state.LatLngPoint(c.first, c.second)
                ).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val dAC = com.example.sabre.AheadFilter.haversineMeters(
                    com.example.state.LatLngPoint(a.first, a.second),
                    com.example.state.LatLngPoint(c.first, c.second)
                ).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0

                val speedAB = if (dtAB > 0L) dAB / (dtAB / 1_000.0) else Double.POSITIVE_INFINITY
                val speedBC = if (dtBC > 0L) dBC / (dtBC / 1_000.0) else Double.POSITIVE_INFINITY
                val speedAC = if (dtAC > 0L) dAC / (dtAC / 1_000.0) else 0.0

                val outOfOrder = dtAC <= 5_000L && isInteriorVertexOutOfSpatialOrder(
                    a.first, a.second, b.first, b.second, c.first, c.second
                )
                val shortStepSpike = (dtAB <= SAWTOOTH_BURST_MAX_DT_MS || dtBC <= SAWTOOTH_BURST_MAX_DT_MS) &&
                    maxOf(speedAB, speedBC) > SAWTOOTH_SPIKE_SPEED_MPS &&
                    speedAC <= SAWTOOTH_SPIKE_SPEED_MPS &&
                    maxOf(speedAB, speedBC) > maxOf(speedAC * 1.35, SAWTOOTH_SPIKE_SPEED_MPS)

                if (outOfOrder || shortStepSpike) {
                    droppedAny = true
                    continue
                }
                filtered.add(b)
            }
            filtered.add(pts.last())
            pts = filtered
            if (!droppedAny) return@repeat
        }

        if (pts.size < 3) return pts

        // Pass 2: Smoothly redistribute timestamps by cumulative arc length across contiguous
        // sub-second or oscillating-speed runs (anchoring on outer endpoints of each burst).
        val n = pts.size
        val stepDist = DoubleArray(n - 1)
        val stepDtMs = LongArray(n - 1)
        val stepSpeedMps = DoubleArray(n - 1)
        for (i in 0 until n - 1) {
            val d = com.example.sabre.AheadFilter.haversineMeters(
                com.example.state.LatLngPoint(pts[i].first, pts[i].second),
                com.example.state.LatLngPoint(pts[i + 1].first, pts[i + 1].second)
            ).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val dt = (pts[i + 1].third - pts[i].third).coerceAtLeast(1L)
            stepDist[i] = d
            stepDtMs[i] = dt
            stepSpeedMps[i] = d / (dt / 1_000.0)
        }

        val needsSmoothStep = BooleanArray(n - 1)
        for (i in 0 until n - 1) {
            if (stepDtMs[i] <= SAWTOOTH_SUBSECOND_DT_MS ||
                (stepDtMs[i] <= SAWTOOTH_BURST_MAX_DT_MS && stepSpeedMps[i] > SAWTOOTH_SPIKE_SPEED_MPS)
            ) {
                needsSmoothStep[i] = true
            }
            if (i > 0 &&
                stepDtMs[i] <= SAWTOOTH_BURST_MAX_DT_MS &&
                stepDtMs[i - 1] <= SAWTOOTH_BURST_MAX_DT_MS
            ) {
                val hi = maxOf(stepSpeedMps[i], stepSpeedMps[i - 1])
                val lo = minOf(stepSpeedMps[i], stepSpeedMps[i - 1]).coerceAtLeast(0.5)
                if (hi > 28.0 && (hi / lo) >= SAWTOOTH_SPEED_RATIO_THRESHOLD) {
                    needsSmoothStep[i - 1] = true
                    needsSmoothStep[i] = true
                }
            }
        }

        var idx = 0
        while (idx < n - 1) {
            if (!needsSmoothStep[idx]) {
                idx++
                continue
            }
            val startNode = idx
            var endNode = idx + 1
            while (endNode < n - 1 && needsSmoothStep[endNode]) {
                endNode++
            }
            // Include one trailing neighbor step when only a single sub-second spike step exists
            if (endNode - startNode == 1 && endNode < n - 1 && stepDtMs[endNode] <= 3_000L) {
                endNode++
            }
            if (endNode - startNode >= 2) {
                val tStart = pts[startNode].third
                val tEnd = pts[endNode].third
                val totalDt = tEnd - tStart
                val segCount = endNode - startNode
                if (totalDt > segCount.toLong()) {
                    val cum = DoubleArray(segCount + 1)
                    for (k in 0 until segCount) {
                        cum[k + 1] = cum[k] + stepDist[startNode + k]
                    }
                    val totalArc = cum.last()
                    if (totalArc > 0.0) {
                        var lastTs = tStart
                        for (k in 1 until segCount) {
                            val node = startNode + k
                            val frac = (cum[k] / totalArc).coerceIn(0.0, 1.0)
                            val minAllowed = lastTs + 1L
                            val maxAllowed = tEnd - (segCount - k).toLong()
                            val targetTs = (tStart + kotlin.math.round(frac * totalDt.toDouble()).toLong())
                                .coerceIn(minAllowed, maxAllowed)
                            val cur = pts[node]
                            pts[node] = Triple(cur.first, cur.second, targetTs)
                            lastTs = targetTs
                        }
                    }
                }
            }
            idx = endNode
        }
        return pts
    }

    /**
     * Materializes a continuous breadcrumb chain into deduplicated (`>= 0.5 m`), strictly increasing
     * `(lat, lng, epochMs)` trackpoints with pace-estimated opening/post-gap start timestamps
     * (never emitting synthetic `1 ms` leaps `> 5 m` in `<= 5 ms` or alternating snapped/raw
     * sub-second sawtooth spikes).
     */
    internal fun materializeSanitizedTrackpoints(
        chainCrumbs: List<RouteBreadcrumbEntity>
    ): List<Triple<Double, Double, Long>> {
        if (chainCrumbs.isEmpty()) return emptyList()
        val trkPts = ArrayList<Triple<Double, Double, Long>>(chainCrumbs.size + 1)

        for (idx in chainCrumbs.indices) {
            val seg = chainCrumbs[idx]
            val segTsMs = seg.recordedAtMs
            val segDistMeters = com.example.sabre.AheadFilter.haversineMeters(
                com.example.state.LatLngPoint(seg.startLat, seg.startLng),
                com.example.state.LatLngPoint(seg.endLat, seg.endLng)
            ).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val willAlsoEmitEnd = !isNearDuplicateVertex(seg.startLat, seg.startLng, seg.endLat, seg.endLng)

            val prevPt = trkPts.lastOrNull()
            val needStartVertex = prevPt == null ||
                !isNearDuplicateVertex(prevPt.first, prevPt.second, seg.startLat, seg.startLng)

            if (needStartVertex) {
                if (prevPt == null) {
                    // Opening vertex of a <trkseg>: estimate start time from segment distance & neighbor pace
                    if (willAlsoEmitEnd) {
                        val paceMps = estimateNeighborPaceMps(chainCrumbs, idx)
                        val minOpeningDtMs = if (segDistMeters > GPX_LEAP_MIN_DIST_METERS) 500L else 100L
                        val estDurationMs = kotlin.math.round((segDistMeters / paceMps) * 1_000.0)
                            .toLong()
                            .coerceAtLeast(minOpeningDtMs)
                        val startTsMs = (segTsMs - estDurationMs).coerceAtLeast(0L)
                        if (startTsMs < segTsMs && !isArtificialMicroLeap(segDistMeters, segTsMs - startTsMs)) {
                            trkPts.add(Triple(seg.startLat, seg.startLng, startTsMs))
                        }
                    } else {
                        trkPts.add(Triple(seg.startLat, seg.startLng, segTsMs))
                    }
                } else if (willAlsoEmitEnd && segTsMs > prevPt.third + 1L) {
                    // Suppress interior seg.start if it backtracks or introduces a raw-vs-snapped sawtooth
                    val startOutOfOrder = isInteriorVertexOutOfSpatialOrder(
                        prevLat = prevPt.first,
                        prevLng = prevPt.second,
                        midLat = seg.startLat,
                        midLng = seg.startLng,
                        nextLat = seg.endLat,
                        nextLng = seg.endLng
                    )
                    if (!startOutOfOrder) {
                        // Post-gap interior start vertex: interpolate proportionally inside (prevTs, segTs)
                        val gapDistMeters = com.example.sabre.AheadFilter.haversineMeters(
                            com.example.state.LatLngPoint(prevPt.first, prevPt.second),
                            com.example.state.LatLngPoint(seg.startLat, seg.startLng)
                        ).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                        val availDtMs = segTsMs - prevPt.third
                        val totalDist = (gapDistMeters + segDistMeters).coerceAtLeast(0.001)
                        val rawStartTsMs = prevPt.third + kotlin.math.round((gapDistMeters / totalDist) * availDtMs.toDouble()).toLong()
                        val dt1 = rawStartTsMs - prevPt.third
                        val dt2 = segTsMs - rawStartTsMs
                        if (dt1 > 0L &&
                            dt2 > 0L &&
                            !isArtificialMicroLeap(gapDistMeters, dt1) &&
                            !isArtificialMicroLeap(segDistMeters, dt2)
                        ) {
                            trkPts.add(Triple(seg.startLat, seg.startLng, rawStartTsMs))
                        }
                    }
                }
            }

            val latestPt = trkPts.lastOrNull()
            if (latestPt == null) {
                trkPts.add(Triple(seg.endLat, seg.endLng, segTsMs))
            } else if (!isNearDuplicateVertex(latestPt.first, latestPt.second, seg.endLat, seg.endLng) &&
                segTsMs > latestPt.third
            ) {
                val distFromLatest = com.example.sabre.AheadFilter.haversineMeters(
                    com.example.state.LatLngPoint(latestPt.first, latestPt.second),
                    com.example.state.LatLngPoint(seg.endLat, seg.endLng)
                ).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val dtFromLatest = segTsMs - latestPt.third
                if (!isArtificialMicroLeap(distFromLatest, dtFromLatest)) {
                    trkPts.add(Triple(seg.endLat, seg.endLng, segTsMs))
                } else if (trkPts.size >= 2) {
                    // Replace an overcrowded preceding intermediate vertex instead of creating a >5m leap in <=5ms
                    val anchorBefore = trkPts[trkPts.lastIndex - 1]
                    val combinedDist = com.example.sabre.AheadFilter.haversineMeters(
                        com.example.state.LatLngPoint(anchorBefore.first, anchorBefore.second),
                        com.example.state.LatLngPoint(seg.endLat, seg.endLng)
                    ).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                    val combinedDt = segTsMs - anchorBefore.third
                    if (combinedDt > 0L && !isArtificialMicroLeap(combinedDist, combinedDt)) {
                        trkPts[trkPts.lastIndex] = Triple(seg.endLat, seg.endLng, segTsMs)
                    }
                }
            }
        }
        return sanitizeSawtoothAndRedistributeTimestamps(trkPts)
    }

    /**
     * Sorts breadcrumb segments chronologically while preserving true forward traversal order
     * for multi-segment batches sharing identical [RouteBreadcrumbEntity.recordedAtMs] timestamps
     * (never reversed by `ORDER BY recordedAtMs DESC` + stable sort), without artificially
     * segregating stationary session-ID transitions that belong to one continuous drive.
     */
    fun orderBreadcrumbsForward(breadcrumbs: List<RouteBreadcrumbEntity>): List<RouteBreadcrumbEntity> {
        if (breadcrumbs.size <= 1) return breadcrumbs

        val groupedByTime = breadcrumbs.groupBy { it.recordedAtMs }.toSortedMap()
        val result = ArrayList<RouteBreadcrumbEntity>(breadcrumbs.size)
        var prevEndLat: Double? = null
        var prevEndLng: Double? = null

        for ((_, batch) in groupedByTime) {
            val orderedBatch = if (batch.size == 1) {
                batch
            } else {
                orderEqualTimestampBatchForward(batch, prevEndLat, prevEndLng)
            }
            result.addAll(orderedBatch)
            orderedBatch.lastOrNull()?.let { tail ->
                prevEndLat = tail.endLat
                prevEndLng = tail.endLng
            }
        }
        return result
    }

    private fun isContinuousForwardChain(segments: List<RouteBreadcrumbEntity>): Boolean {
        for (i in 0 until segments.lastIndex) {
            val curr = segments[i]
            val next = segments[i + 1]
            if (!coordsMatch(curr.endLat, curr.endLng, next.startLat, next.startLng, CHAIN_LINK_EPSILON_DEG)) {
                return false
            }
        }
        return true
    }

    private fun orderEqualTimestampBatchForward(
        batch: List<RouteBreadcrumbEntity>,
        prevEndLat: Double?,
        prevEndLng: Double?
    ): List<RouteBreadcrumbEntity> {
        val hasDistinctRoomIds = batch.all { it.id > 0L } && batch.map { it.id }.distinct().size == batch.size
        val base = if (hasDistinctRoomIds) batch.sortedBy { it.id } else batch
        if (isContinuousForwardChain(base)) {
            return base
        }

        // Reconstruct forward directed traversal chain (seg.end -> next.start) so equal-timestamp
        // road-snapped segments never backtrack even when input rows arrived reversed or without IDs.
        val n = base.size
        val used = BooleanArray(n)
        val ordered = ArrayList<RouteBreadcrumbEntity>(n)
        var anchorLat = prevEndLat
        var anchorLng = prevEndLng

        while (ordered.size < n) {
            var headIdx = -1

            // 1. Prefer an unused segment whose start continues from the previous emitted end vertex
            if (anchorLat != null && anchorLng != null) {
                for (i in 0 until n) {
                    if (!used[i] && coordsMatch(anchorLat, anchorLng, base[i].startLat, base[i].startLng, CHAIN_LINK_EPSILON_DEG)) {
                        headIdx = i
                        break
                    }
                }
            }

            // 2. Otherwise prefer a true chain head (in-degree 0 among remaining segments)
            if (headIdx == -1) {
                for (i in 0 until n) {
                    if (used[i]) continue
                    val startLat = base[i].startLat
                    val startLng = base[i].startLng
                    var hasPredecessor = false
                    for (j in 0 until n) {
                        if (j == i || used[j]) continue
                        if (coordsMatch(base[j].endLat, base[j].endLng, startLat, startLng, CHAIN_LINK_EPSILON_DEG)) {
                            hasPredecessor = true
                            break
                        }
                    }
                    if (!hasPredecessor) {
                        headIdx = i
                        break
                    }
                }
            }

            // 3. Fallback: earliest remaining segment in deterministic base order
            if (headIdx == -1) {
                for (i in 0 until n) {
                    if (!used[i]) {
                        headIdx = i
                        break
                    }
                }
            }

            if (headIdx == -1) break

            var currIdx = headIdx
            while (currIdx != -1) {
                used[currIdx] = true
                val curr = base[currIdx]
                ordered.add(curr)
                anchorLat = curr.endLat
                anchorLng = curr.endLng

                var nextIdx = -1
                for (j in 0 until n) {
                    if (!used[j] && coordsMatch(curr.endLat, curr.endLng, base[j].startLat, base[j].startLng, CHAIN_LINK_EPSILON_DEG)) {
                        nextIdx = j
                        break
                    }
                }
                currIdx = nextIdx
            }
        }
        return ordered
    }

    private fun computeChainArcLengthMeters(chain: List<RouteBreadcrumbEntity>): Double {
        var total = 0.0
        for (seg in chain) {
            val d = com.example.sabre.AheadFilter.haversineMeters(
                com.example.state.LatLngPoint(seg.startLat, seg.startLng),
                com.example.state.LatLngPoint(seg.endLat, seg.endLng)
            )
            if (d.isFinite() && d > 0.0) total += d
        }
        return total
    }

    private fun isTinyArrivalTailChain(chain: List<RouteBreadcrumbEntity>): Boolean {
        if (chain.isEmpty()) return true
        val durationMs = (chain.last().recordedAtMs - chain.first().recordedAtMs).coerceAtLeast(0L)
        val arcMeters = computeChainArcLengthMeters(chain)
        return durationMs < RouteBreadcrumbRepository.ARRIVAL_TAIL_MAX_DURATION_MS &&
            arcMeters < RouteBreadcrumbRepository.ARRIVAL_TAIL_MAX_DISTANCE_METERS
    }

    private fun isTinyArrivalTailTrackpoints(pts: List<Triple<Double, Double, Long>>): Boolean {
        if (pts.size < RouteBreadcrumbRepository.MIN_CHAIN_POINTS) return true
        val durationMs = (pts.last().third - pts.first().third).coerceAtLeast(0L)
        if (durationMs >= RouteBreadcrumbRepository.ARRIVAL_TAIL_MAX_DURATION_MS) return false
        var arcMeters = 0.0
        for (i in 1 until pts.size) {
            val d = com.example.sabre.AheadFilter.haversineMeters(
                com.example.state.LatLngPoint(pts[i - 1].first, pts[i - 1].second),
                com.example.state.LatLngPoint(pts[i].first, pts[i].second)
            )
            if (d.isFinite() && d > 0.0) arcMeters += d
        }
        return arcMeters < RouteBreadcrumbRepository.ARRIVAL_TAIL_MAX_DISTANCE_METERS
    }

    /**
     * Splits ordered breadcrumbs into continuous driving chains (`< 120 s`, `<= 250 m`, bridging
     * stationary `< 120 s` / `<= 25 m` session-ID reselections such as red-light Route Overview),
     * merging adjacent tiny arrival tails and discarding orphan stub chains with `< 3` vertices
     * or standalone tiny `< 15 s` / `< 30 m` arrival tail stubs.
     */
    internal fun splitIntoContinuousChains(
        orderedBreadcrumbs: List<RouteBreadcrumbEntity>
    ): List<List<RouteBreadcrumbEntity>> {
        if (orderedBreadcrumbs.isEmpty()) return emptyList()
        val rawChains = ArrayList<MutableList<RouteBreadcrumbEntity>>()
        var current = ArrayList<RouteBreadcrumbEntity>()
        var prevSeg: RouteBreadcrumbEntity? = null
        var prevHeading: Double? = null

        fun flushCurrent() {
            if (current.isNotEmpty()) {
                rawChains.add(current)
            }
            current = ArrayList()
        }

        for (seg in orderedBreadcrumbs) {
            val segHeading = com.example.sabre.AheadFilter.bearingDegrees(
                com.example.state.LatLngPoint(seg.startLat, seg.startLng),
                com.example.state.LatLngPoint(seg.endLat, seg.endLng)
            )
            val prev = prevSeg
            if (prev != null) {
                val gapMeters = com.example.sabre.AheadFilter.haversineMeters(
                    com.example.state.LatLngPoint(prev.endLat, prev.endLng),
                    com.example.state.LatLngPoint(seg.startLat, seg.startLng)
                )
                val elapsedMs = seg.recordedAtMs - prev.recordedAtMs
                val canChain = RouteBreadcrumbRepository.canChainSegments(
                    previousTripSessionId = prev.tripSessionId,
                    currentTripSessionId = seg.tripSessionId,
                    elapsedMs = elapsedMs,
                    distanceMeters = gapMeters,
                    previousHeadingDeg = prevHeading,
                    currentHeadingDeg = segHeading
                )
                if (!canChain) {
                    flushCurrent()
                }
            }
            current.add(seg)
            prevSeg = seg
            prevHeading = segHeading
        }
        flushCurrent()

        // Merge tiny arrival tail chains into an adjacent prior chain when within < 120s and <= 25m,
        // and suppress standalone orphan stubs (< 2 segments) or tiny < 15s / < 30m arrival tails.
        val mergedChains = ArrayList<MutableList<RouteBreadcrumbEntity>>(rawChains.size)
        for (chain in rawChains) {
            val prevChain = mergedChains.lastOrNull()
            if (prevChain != null && isTinyArrivalTailChain(chain)) {
                val tailPrev = prevChain.last()
                val headCur = chain.first()
                val gapMs = headCur.recordedAtMs - tailPrev.recordedAtMs
                val gapMeters = com.example.sabre.AheadFilter.haversineMeters(
                    com.example.state.LatLngPoint(tailPrev.endLat, tailPrev.endLng),
                    com.example.state.LatLngPoint(headCur.startLat, headCur.startLng)
                )
                if (gapMs in 0L until RouteBreadcrumbRepository.MAX_GAP_DURATION_MS &&
                    gapMeters.isFinite() &&
                    gapMeters <= RouteBreadcrumbRepository.STATIONARY_SESSION_BRIDGE_MAX_DIST_METERS
                ) {
                    prevChain.addAll(chain)
                    continue
                }
            }
            if (chain.size >= 2 && !(mergedChains.isNotEmpty() && isTinyArrivalTailChain(chain))) {
                mergedChains.add(chain)
            }
        }
        return mergedChains
    }

    /**
     * Generates a valid GPX 1.1 XML document containing:
     * - `<wpt>` entries for recorded Uniden R8 encounters and active WzSabre alerts
     * - `<trk><trkseg><trkpt>` track segments built from chronological route breadcrumbs
     */
    fun buildGpx11Xml(
        breadcrumbs: List<RouteBreadcrumbEntity>,
        encounters: List<AlertEncounter>,
        sabreAlerts: List<RoadAlert>,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        // Materialize sanitized continuous track segments first so <metadata><desc> reports the exact
        // count of emitted <trkpt> vertices.
        val sortedCrumbs = orderBreadcrumbsForward(breadcrumbs)
        val continuousChains = splitIntoContinuousChains(sortedCrumbs)
        val materialized = continuousChains
            .map { materializeSanitizedTrackpoints(it) }
            .filter { it.size >= RouteBreadcrumbRepository.MIN_CHAIN_POINTS }
        val validTrackSegments = if (materialized.size > 1) {
            materialized.filterIndexed { index, pts ->
                index == 0 || !isTinyArrivalTailTrackpoints(pts)
            }
        } else {
            materialized
        }
        val emittedTrackpointCount = validTrackSegments.sumOf { it.size }

        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append(
            "<gpx version=\"1.1\" creator=\"RadarHUD\" " +
                "xmlns=\"http://www.topografix.com/GPX/1/1\" " +
                "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" " +
                "xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n"
        )
        sb.append("  <metadata>\n")
        sb.append("    <name>RadarHUD Session Export (Last 24h)</name>\n")
        sb.append("    <desc>Breadcrumbs: $emittedTrackpointCount, R8 Encounters: ${encounters.size}, Active WzSabre: ${sabreAlerts.size}</desc>\n")
        sb.append("    <time>${formatIsoUtc(generatedAtMs)}</time>\n")
        sb.append("  </metadata>\n")

        // Waypoints: Recorded Uniden R8 Encounters
        encounters.sortedBy { it.startedAtMs }.forEach { enc ->
            val freqText = enc.frequencyGhz?.takeIf { it > 0.0 }
                ?.let { String.format(Locale.US, "%.3f GHz", it) } ?: "N/A"
            val name = "${enc.band.displayName} ${if (freqText != "N/A") freqText else ""}".trim()
            val desc = buildString {
                append("Band=${enc.band.name}; Freq=$freqText; PeakBars=${enc.peakBars}/${enc.maxBars}; ")
                append("Dir=${enc.direction.name}->${enc.endDirection.name}; ")
                enc.bearingDeg?.let { append("Heading=${String.format(Locale.US, "%.1f", it)}deg; ") }
                append("Speed=${String.format(Locale.US, "%.1f", enc.speedMph)}mph; ")
                if (enc.sabreCorroborated) append("WzSabreCorroborated=true; ")
                val cleanRoad = AddressDisplayFormatter.stripHouseNumber(enc.roadName)
                if (cleanRoad.isNotBlank()) append("Road=$cleanRoad")
            }.trimEnd(';', ' ')

            sb.append(
                String.format(
                    Locale.US,
                    "  <wpt lat=\"%.6f\" lon=\"%.6f\">\n",
                    enc.lat,
                    enc.lng
                )
            )
            sb.append("    <time>${formatIsoUtc(enc.endedAtMs.takeIf { it > 0L } ?: enc.startedAtMs)}</time>\n")
            sb.append("    <name>${escapeXml(name)}</name>\n")
            sb.append("    <desc>${escapeXml(desc)}</desc>\n")
            sb.append("    <type>uniden_r8_encounter</type>\n")
            sb.append("  </wpt>\n")
        }

        // Waypoints: Active WzSabre Alerts
        sabreAlerts.forEach { alert ->
            val tsMs = if (alert.timestampSec > 0L) alert.timestampSec * 1_000L else generatedAtMs
            val desc = buildString {
                append("Type=${alert.type.name}; Source=${alert.source}; Thumbs=${alert.confidenceThumbs}")
                if (alert.roadName.isNotBlank()) append("; Road=${alert.roadName}")
                if (alert.description.isNotBlank()) append("; ${alert.description}")
            }
            sb.append(
                String.format(
                    Locale.US,
                    "  <wpt lat=\"%.6f\" lon=\"%.6f\">\n",
                    alert.lat,
                    alert.lng
                )
            )
            sb.append("    <time>${formatIsoUtc(tsMs)}</time>\n")
            sb.append("    <name>${escapeXml(alert.label)}</name>\n")
            sb.append("    <desc>${escapeXml(desc)}</desc>\n")
            sb.append("    <type>wzsabre_${escapeXml(alert.type.name.lowercase(Locale.US))}</type>\n")
            sb.append("  </wpt>\n")
        }

        // Track: Chronological route breadcrumbs split into continuous same-trip chains (< 120s, <= 250m)
        // discarding orphan stub segments with < 3 vertices
        if (validTrackSegments.isNotEmpty()) {
            sb.append("  <trk>\n")
            sb.append("    <name>RadarHUD Driven Breadcrumbs (Last 24h)</name>\n")
            validTrackSegments.forEach { trkPts ->
                sb.append("    <trkseg>\n")
                trkPts.forEach { (lat, lng, tsMs) ->
                    sb.append(
                        String.format(
                            Locale.US,
                            "      <trkpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time></trkpt>\n",
                            lat,
                            lng,
                            formatIsoUtc(tsMs)
                        )
                    )
                }
                sb.append("    </trkseg>\n")
            }
            sb.append("  </trk>\n")
        }

        sb.append("</gpx>\n")
        return sb.toString()
    }

    /**
     * Generates a standards-compliant GeoJSON FeatureCollection containing:
     * - `LineString` feature(s) for chronological 24h route breadcrumb tracks
     * - `Point` features for recorded Uniden R8 encounters (band, frequency, peak bars, heading)
     * - `Point` features for active WzSabre alerts
     */
    fun buildGeoJsonFeatureCollection(
        breadcrumbs: List<RouteBreadcrumbEntity>,
        encounters: List<AlertEncounter>,
        sabreAlerts: List<RoadAlert>,
        generatedAtMs: Long = System.currentTimeMillis()
    ): String {
        val features = JSONArray()

        // 1. LineString feature per continuous driving chain (>= 3 sanitized vertices, suppressing trailing tiny arrival tails)
        val sortedCrumbs = orderBreadcrumbsForward(breadcrumbs)
        val continuousChains = splitIntoContinuousChains(sortedCrumbs)
        val materializedChains = continuousChains
            .map { chainCrumbs -> chainCrumbs to materializeSanitizedTrackpoints(chainCrumbs) }
            .filter { (_, pts) -> pts.size >= RouteBreadcrumbRepository.MIN_CHAIN_POINTS }
        val emittedChains = if (materializedChains.size > 1) {
            materializedChains.filterIndexed { index, (_, pts) ->
                index == 0 || !isTinyArrivalTailTrackpoints(pts)
            }
        } else {
            materializedChains
        }
        var emittedVertexCount = 0
        emittedChains.forEach { (chainCrumbs, sanitizedPts) ->
            val sessionId = chainCrumbs.first().tripSessionId.ifBlank { "default" }
            val coords = JSONArray()
            sanitizedPts.forEach { (lat, lng, _) ->
                coords.put(JSONArray().put(lng).put(lat))
            }
            emittedVertexCount += sanitizedPts.size
            val feature = JSONObject().apply {
                put("type", "Feature")
                put(
                    "geometry",
                    JSONObject().apply {
                        put("type", "LineString")
                        put("coordinates", coords)
                    }
                )
                put(
                    "properties",
                    JSONObject().apply {
                        put("feature_type", "route_breadcrumbs")
                        put("trip_session_id", sessionId)
                        put("segment_count", chainCrumbs.size)
                        put("started_at", formatIsoUtc(sanitizedPts.first().third))
                        put("ended_at", formatIsoUtc(sanitizedPts.last().third))
                    }
                )
            }
            features.put(feature)
        }

        // 2. Point features: Recorded Uniden R8 Encounters
        encounters.sortedBy { it.startedAtMs }.forEach { enc ->
            val feature = JSONObject().apply {
                put("type", "Feature")
                put(
                    "geometry",
                    JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(enc.lng).put(enc.lat))
                    }
                )
                put(
                    "properties",
                    JSONObject().apply {
                        put("feature_type", "uniden_r8_encounter")
                        put("id", enc.id)
                        put("band", enc.band.name)
                        if (enc.frequencyGhz != null && enc.frequencyGhz > 0.0) {
                            put("frequency_ghz", enc.frequencyGhz)
                        }
                        put("peak_bars", enc.peakBars)
                        put("max_bars", enc.maxBars)
                        put("direction", enc.direction.name)
                        put("end_direction", enc.endDirection.name)
                        if (enc.bearingDeg != null) put("heading_deg", enc.bearingDeg)
                        put("speed_mph", enc.speedMph)
                        put("is_instant_on", enc.isInstantOn)
                        put("sabre_corroborated", enc.sabreCorroborated)
                        put("road_name", AddressDisplayFormatter.stripHouseNumber(enc.roadName))
                        put("timestamp", formatIsoUtc(enc.endedAtMs.takeIf { it > 0L } ?: enc.startedAtMs))
                    }
                )
            }
            features.put(feature)
        }

        // 3. Point features: Active WzSabre Alerts
        sabreAlerts.forEach { alert ->
            val tsMs = if (alert.timestampSec > 0L) alert.timestampSec * 1_000L else generatedAtMs
            val feature = JSONObject().apply {
                put("type", "Feature")
                put(
                    "geometry",
                    JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(alert.lng).put(alert.lat))
                    }
                )
                put(
                    "properties",
                    JSONObject().apply {
                        put("feature_type", "wzsabre_alert")
                        put("id", alert.id)
                        put("alert_type", alert.type.name)
                        put("label", alert.label)
                        put("description", alert.description)
                        put("source", alert.source)
                        put("confidence_thumbs", alert.confidenceThumbs)
                        put("road_name", alert.roadName)
                        put("timestamp", formatIsoUtc(tsMs))
                    }
                )
            }
            features.put(feature)
        }

        return JSONObject().apply {
            put("type", "FeatureCollection")
            put(
                "metadata",
                JSONObject().apply {
                    put("generator", "RadarHUD")
                    put("window_hours", 24)
                    put("generated_at", formatIsoUtc(generatedAtMs))
                    put("breadcrumbs_count", emittedVertexCount)
                    put("encounters_count", encounters.size)
                    put("active_sabre_count", sabreAlerts.size)
                }
            )
            put("features", features)
        }.toString(2)
    }

    const val MAX_STORAGE_BYTES: Long = RouteBreadcrumbRepository.MAX_STORAGE_BYTES // 20 MB FIFO cap

    data class SessionExportStorageStats(
        val exportFilesBytes: Long = 0L,
        val exportFileCount: Int = 0,
        val breadcrumbSegmentCount: Int = 0,
        val breadcrumbEstimatedBytes: Long = 0L,
        val maxBytes: Long = MAX_STORAGE_BYTES
    ) {
        val usedBytes: Long
            get() = (exportFilesBytes + breadcrumbEstimatedBytes).coerceAtLeast(0L)

        val usageFraction: Float
            get() = if (maxBytes <= 0L) 0f else (usedBytes.toFloat() / maxBytes.toFloat()).coerceIn(0f, 1f)

        fun formatUsedSpace(): String = formatByteCount(usedBytes)

        fun formatMaxSpace(): String = String.format(Locale.US, "%.0f MB", maxBytes / 1_048_576.0)

        fun formatCompactSummary(): String =
            "${formatUsedSpace()} / ${formatMaxSpace()} FIFO • $exportFileCount export(s) • $breadcrumbSegmentCount crumb(s)"
    }

    fun formatByteCount(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1_048_576L -> String.format(Locale.US, "%.2f MB", safe / 1_048_576.0)
            safe >= 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
            else -> "$safe B"
        }
    }

    private fun isSessionGeospatialExportFile(file: File): Boolean {
        if (!file.isFile) return false
        val lower = file.name.lowercase(Locale.US)
        return lower.endsWith(".gpx") ||
            lower.endsWith(".geojson") ||
            (lower.startsWith("radarhud_session_") && lower.endsWith(".txt"))
    }

    /**
     * Enforces oldest-first FIFO eviction on cached GPX (`.txt` / legacy `.gpx`) and `.geojson`
     * session export files so total retained bytes never exceed [maxBytes] (default 20 MB).
     */
    fun enforceExportFilesFifoCap(
        dir: File,
        maxBytes: Long = MAX_STORAGE_BYTES
    ): Pair<Int, Long> {
        if (!dir.exists() || !dir.isDirectory) return 0 to 0L
        val files = dir.listFiles()
            ?.filter { isSessionGeospatialExportFile(it) }
            ?.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            ?.toMutableList()
            ?: return 0 to 0L

        var totalBytes = files.sumOf { it.length().coerceAtLeast(0L) }
        val budget = maxBytes.coerceAtLeast(0L)
        val iterator = files.iterator()
        while (totalBytes > budget && iterator.hasNext()) {
            val oldest = iterator.next()
            val len = oldest.length().coerceAtLeast(0L)
            if (runCatching { oldest.delete() }.getOrDefault(false)) {
                totalBytes = (totalBytes - len).coerceAtLeast(0L)
                iterator.remove()
            }
        }
        return files.size to totalBytes
    }

    fun enforceExportFilesFifoCap(
        context: Context,
        maxBytes: Long = MAX_STORAGE_BYTES
    ): Pair<Int, Long> {
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        return enforceExportFilesFifoCap(dir, maxBytes)
    }

    /**
     * Deletes all cached `.gpx` and `.geojson` session export files from `cacheDir/exports/`.
     * Returns the number of files deleted.
     */
    fun clearSessionExportFiles(context: Context): Int {
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!dir.exists() || !dir.isDirectory) return 0
        var deleted = 0
        dir.listFiles()
            ?.filter { isSessionGeospatialExportFile(it) }
            ?.forEach { file ->
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
        return deleted
    }

    suspend fun refreshStorageStats(
        context: Context,
        breadcrumbRepository: RouteBreadcrumbRepository = RouteBreadcrumbRepository(context)
    ): SessionExportStorageStats {
        val (exportCount, exportBytes) = enforceExportFilesFifoCap(context, MAX_STORAGE_BYTES)
        breadcrumbRepository.enforceFifoStorageCap(
            maxBytes = MAX_STORAGE_BYTES,
            existingExportBytes = exportBytes
        )
        val (crumbCount, crumbBytes) = breadcrumbRepository.estimateStorageFootprint()
        return SessionExportStorageStats(
            exportFilesBytes = exportBytes,
            exportFileCount = exportCount,
            breadcrumbSegmentCount = crumbCount,
            breadcrumbEstimatedBytes = crumbBytes,
            maxBytes = MAX_STORAGE_BYTES
        )
    }

    fun writeExportFile(
        context: Context,
        format: GeospatialExportFormat,
        content: String,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val stamp = FILE_TS_FORMATTER.format(Instant.ofEpochMilli(nowMs))
        val fileName = when (format) {
            GeospatialExportFormat.GPX -> "radarhud_session_${stamp}_gpx.${format.extension}"
            GeospatialExportFormat.GEOJSON -> "radarhud_session_${stamp}.${format.extension}"
        }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        enforceExportFilesFifoCap(dir, MAX_STORAGE_BYTES)
        return file
    }

    fun buildShareIntent(
        context: Context,
        file: File,
        format: GeospatialExportFormat
    ): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(format.mimeType))
            putExtra(Intent.EXTRA_SUBJECT, "RadarHUD ${format.label} Session Export (Last 24h)")
            clipData = ClipData(file.name, arrayOf(format.mimeType), ClipData.Item(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share RadarHUD ${format.label} Export").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
