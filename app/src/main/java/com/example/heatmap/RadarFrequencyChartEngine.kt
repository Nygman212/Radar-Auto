package com.example.heatmap

import com.example.state.AlertEncounter
import com.example.state.R8TelemetryRecord
import com.example.state.RadarBand
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

enum class ChartTimeWindow(val label: String) {
    LAST_24H("24h"),
    LAST_7D("7d"),
    SESSION("Session")
}

data class RadarFrequencyPoint(
    val bucketIndex: Int,
    val label: String,
    val totalCount: Int,
    val kaLaserCount: Int,
    val kOtherCount: Int,
    val topRoadName: String,
    val dominantBand: RadarBand?,
    val windowStartMs: Long,
    val windowEndMs: Long
)

data class RadarFrequencySeries(
    val window: ChartTimeWindow,
    val points: List<RadarFrequencyPoint>,
    val totalHits: Int,
    val kaLaserHits: Int,
    val maxBucketCount: Int,
    val peakPoint: RadarFrequencyPoint?,
    val topCorridorOverall: String?
)

/**
 * Pure-Kotlin chronological time-series aggregator for radar alert frequency over time.
 * Answers both **when** alerts peak and **where** (top road/corridor per time bucket).
 */
object RadarFrequencyChartEngine {

    private const val THREE_HOURS_MS = 3L * 60L * 60L * 1000L
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val MIN_SESSION_SPAN_MS = 6L * 60L * 1000L
    private const val MAX_SESSION_SPAN_MS = 4L * 60L * 60L * 1000L

    private data class NormalizedHit(
        val timestampMs: Long,
        val band: RadarBand,
        val roadName: String
    )

    fun buildSeries(
        encounters: List<AlertEncounter>,
        recentTelemetry: List<R8TelemetryRecord> = emptyList(),
        window: ChartTimeWindow = ChartTimeWindow.LAST_24H,
        visibleBands: Set<RadarBand> = RadarBand.entries.toSet(),
        nowMs: Long = System.currentTimeMillis()
    ): RadarFrequencySeries {
        if (visibleBands.isEmpty()) {
            return emptySeries(window, nowMs)
        }

        val combined = ArrayList<NormalizedHit>(encounters.size + recentTelemetry.size)
        for (i in encounters.indices) {
            val e = encounters[i]
            if (e.band in visibleBands) {
                combined.add(
                    NormalizedHit(
                        timestampMs = e.startedAtMs.coerceAtMost(nowMs),
                        band = e.band,
                        roadName = e.roadName.trim()
                    )
                )
            }
        }
        // Merge recent in-memory R8 hits not yet flushed into encounters
        for (i in recentTelemetry.indices) {
            val rec = recentTelemetry[i]
            val band = rec.alert.band
            if (band !in visibleBands) continue
            val ts = rec.recordedAtMs.coerceAtMost(nowMs)
            var duplicate = false
            for (j in encounters.indices) {
                val enc = encounters[j]
                if (enc.band == band && abs(enc.startedAtMs - ts) <= 5_000L) {
                    duplicate = true
                    break
                }
            }
            if (!duplicate) {
                combined.add(NormalizedHit(timestampMs = ts, band = band, roadName = ""))
            }
        }

        val bucketCount: Int
        val bucketMs: Long
        val rangeStartMs: Long

        when (window) {
            ChartTimeWindow.LAST_24H -> {
                bucketCount = 8
                bucketMs = THREE_HOURS_MS
                rangeStartMs = nowMs - bucketCount * bucketMs
            }
            ChartTimeWindow.LAST_7D -> {
                bucketCount = 7
                bucketMs = DAY_MS
                rangeStartMs = nowMs - bucketCount * bucketMs
            }
            ChartTimeWindow.SESSION -> {
                bucketCount = 6
                val cutoff = nowMs - MAX_SESSION_SPAN_MS
                var earliest = nowMs
                for (i in combined.indices) {
                    val ts = combined[i].timestampMs
                    if (ts >= cutoff && ts < earliest) {
                        earliest = ts
                    }
                }
                val span = (nowMs - earliest).coerceIn(MIN_SESSION_SPAN_MS, MAX_SESSION_SPAN_MS)
                bucketMs = (span / bucketCount).coerceAtLeast(60_000L)
                rangeStartMs = nowMs - bucketCount * bucketMs
            }
        }

        val totals = IntArray(bucketCount)
        val kaLasers = IntArray(bucketCount)
        val kOthers = IntArray(bucketCount)
        val bandPerBucket = Array(bucketCount) { IntArray(RadarBand.entries.size) }
        val roadPerBucket = Array(bucketCount) { HashMap<String, Int>(4) }
        val overallRoadCounts = HashMap<String, Int>(8)

        var totalHits = 0
        var totalKaLaserHits = 0

        for (i in combined.indices) {
            val hit = combined[i]
            if (hit.timestampMs < rangeStartMs || hit.timestampMs > nowMs) continue
            val rawIdx = ((hit.timestampMs - rangeStartMs) / bucketMs).toInt()
            val idx = rawIdx.coerceIn(0, bucketCount - 1)

            totals[idx]++
            totalHits++
            if (hit.band == RadarBand.KA || hit.band == RadarBand.LASER) {
                kaLasers[idx]++
                totalKaLaserHits++
            } else {
                kOthers[idx]++
            }
            bandPerBucket[idx][hit.band.ordinal]++
            if (hit.roadName.isNotEmpty()) {
                val bMap = roadPerBucket[idx]
                bMap[hit.roadName] = (bMap[hit.roadName] ?: 0) + 1
                overallRoadCounts[hit.roadName] = (overallRoadCounts[hit.roadName] ?: 0) + 1
            }
        }

        val cal = Calendar.getInstance()
        val points = ArrayList<RadarFrequencyPoint>(bucketCount)
        var maxCount = 0
        var peakPoint: RadarFrequencyPoint? = null

        for (idx in 0 until bucketCount) {
            val wStart = rangeStartMs + idx * bucketMs
            val wEnd = if (idx == bucketCount - 1) nowMs else wStart + bucketMs
            val label = formatBucketLabel(window, idx, bucketCount, wEnd, cal)

            var domBand: RadarBand? = null
            var domBandCount = 0
            val bCounts = bandPerBucket[idx]
            for (b in RadarBand.entries) {
                val c = bCounts[b.ordinal]
                if (c > domBandCount) {
                    domBandCount = c
                    domBand = b
                }
            }

            val topRoad = if (totals[idx] == 0) {
                ""
            } else {
                var bestRoad = "Open Road"
                var bestRoadCount = 0
                for ((road, count) in roadPerBucket[idx]) {
                    if (count > bestRoadCount) {
                        bestRoadCount = count
                        bestRoad = road
                    }
                }
                bestRoad
            }

            val point = RadarFrequencyPoint(
                bucketIndex = idx,
                label = label,
                totalCount = totals[idx],
                kaLaserCount = kaLasers[idx],
                kOtherCount = kOthers[idx],
                topRoadName = topRoad,
                dominantBand = domBand,
                windowStartMs = wStart,
                windowEndMs = wEnd
            )
            points.add(point)

            if (point.totalCount > maxCount) {
                maxCount = point.totalCount
            }
            if (point.totalCount > 0 && (
                    peakPoint == null ||
                        point.totalCount > peakPoint.totalCount ||
                        (point.totalCount == peakPoint.totalCount && point.kaLaserCount >= peakPoint.kaLaserCount)
                    )
            ) {
                peakPoint = point
            }
        }

        var topOverallRoad: String? = null
        var topOverallCount = 0
        for ((road, count) in overallRoadCounts) {
            if (count > topOverallCount) {
                topOverallCount = count
                topOverallRoad = road
            }
        }

        return RadarFrequencySeries(
            window = window,
            points = points,
            totalHits = totalHits,
            kaLaserHits = totalKaLaserHits,
            maxBucketCount = maxCount,
            peakPoint = peakPoint,
            topCorridorOverall = topOverallRoad
        )
    }

    private fun emptySeries(window: ChartTimeWindow, nowMs: Long): RadarFrequencySeries {
        val bucketCount = when (window) {
            ChartTimeWindow.LAST_24H -> 8
            ChartTimeWindow.LAST_7D -> 7
            ChartTimeWindow.SESSION -> 6
        }
        val bucketMs = when (window) {
            ChartTimeWindow.LAST_24H -> THREE_HOURS_MS
            ChartTimeWindow.LAST_7D -> DAY_MS
            ChartTimeWindow.SESSION -> MIN_SESSION_SPAN_MS / bucketCount
        }
        val start = nowMs - bucketCount * bucketMs
        val cal = Calendar.getInstance()
        val points = (0 until bucketCount).map { idx ->
            val wStart = start + idx * bucketMs
            val wEnd = if (idx == bucketCount - 1) nowMs else wStart + bucketMs
            RadarFrequencyPoint(
                bucketIndex = idx,
                label = formatBucketLabel(window, idx, bucketCount, wEnd, cal),
                totalCount = 0,
                kaLaserCount = 0,
                kOtherCount = 0,
                topRoadName = "",
                dominantBand = null,
                windowStartMs = wStart,
                windowEndMs = wEnd
            )
        }
        return RadarFrequencySeries(
            window = window,
            points = points,
            totalHits = 0,
            kaLaserHits = 0,
            maxBucketCount = 0,
            peakPoint = null,
            topCorridorOverall = null
        )
    }

    private fun formatBucketLabel(
        window: ChartTimeWindow,
        idx: Int,
        bucketCount: Int,
        bucketEndMs: Long,
        cal: Calendar
    ): String {
        if (idx == bucketCount - 1) {
            return if (window == ChartTimeWindow.LAST_7D) "Today" else "Now"
        }
        cal.timeInMillis = bucketEndMs
        return when (window) {
            ChartTimeWindow.LAST_24H -> {
                val h24 = cal.get(Calendar.HOUR_OF_DAY)
                val h12 = when {
                    h24 == 0 -> 12
                    h24 > 12 -> h24 - 12
                    else -> h24
                }
                val suffix = if (h24 < 12) "a" else "p"
                "$h12$suffix"
            }
            ChartTimeWindow.LAST_7D -> {
                when (cal.get(Calendar.DAY_OF_WEEK)) {
                    Calendar.SUNDAY -> "Sun"
                    Calendar.MONDAY -> "Mon"
                    Calendar.TUESDAY -> "Tue"
                    Calendar.WEDNESDAY -> "Wed"
                    Calendar.THURSDAY -> "Thu"
                    Calendar.FRIDAY -> "Fri"
                    else -> "Sat"
                }
            }
            ChartTimeWindow.SESSION -> {
                val h = cal.get(Calendar.HOUR_OF_DAY)
                val m = cal.get(Calendar.MINUTE)
                String.format(Locale.US, "%02d:%02d", h, m)
            }
        }
    }
}
