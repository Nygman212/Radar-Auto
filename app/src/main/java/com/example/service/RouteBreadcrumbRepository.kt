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
        const val MAX_SEGMENT_METERS: Double = 350.0
        const val MIN_RECORD_SPEED_MPH: Double = 5.0
        private const val CELL_DEGREES: Double = 0.00032 // ~35m latitude quantization
        private const val MAX_RENDERED_SEGMENTS: Int = 900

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
    private var lastPrunedAtMs: Long = 0L

    fun resetAnchor() {
        lastAnchor = null
    }

    suspend fun recordLocation(
        location: Location,
        speedMph: Double,
        tripSessionId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = withContext(Dispatchers.IO) {
        if (location.hasAccuracy() && location.accuracy > 55f) return@withContext false
        if (speedMph < MIN_RECORD_SPEED_MPH) return@withContext false

        val current = LatLngPoint(location.latitude, location.longitude)
        val prev = lastAnchor
        if (prev == null) {
            lastAnchor = current
            return@withContext false
        }

        val distMeters = AheadFilter.haversineMeters(prev, current)
        if (distMeters < MIN_SEGMENT_METERS) return@withContext false
        if (distMeters > MAX_SEGMENT_METERS) {
            // GPS jump/tunnel recovery: reset anchor without drawing a false straight line
            lastAnchor = current
            return@withContext false
        }

        val key = buildCorridorKey(prev.lat, prev.lng, current.lat, current.lng)
        dao.insertSegment(
            RouteBreadcrumbEntity(
                startLat = prev.lat,
                startLng = prev.lng,
                endLat = current.lat,
                endLng = current.lng,
                corridorKey = key,
                recordedAtMs = nowMs,
                tripSessionId = tripSessionId
            )
        )
        lastAnchor = current

        if (nowMs - lastPrunedAtMs > 6L * 60L * 60L * 1_000L) {
            lastPrunedAtMs = nowMs
            dao.pruneBefore(nowMs - RETENTION_MS)
        }
        true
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
        lastAnchor = null
        dao.deleteAll()
    }
}
