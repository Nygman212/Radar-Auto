package com.example.heatmap

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.LruCache
import com.example.state.AlertEncounter
import com.example.state.SabreHistoricalAlert
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import java.io.ByteArrayOutputStream
import java.util.Arrays
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt

data class HeatmapTileData(
    val width: Int,
    val height: Int,
    val data: ByteArray
)

enum class HeatmapColorScheme {
    RADAR_RF,
    SABRE_TRAP
}

data class DirtyPixelTransferWindow(
    val offset: Int,
    val width: Int,
    val height: Int
)

/**
 * High-performance OpenMaps/osmdroid Gaussian density heatmap renderer generating
 * 256x256 PNG/ARGB tiles in memory without any external API keys or disk storage permissions.
 *
 * Persistence & Performance guarantees:
 * 1. Encounters / historical SABRE alerts are pre-projected to Web Mercator world fractions
 *    and sorted by `wx` once per dataset update, allowing `O(log N + K)` binary-search spatial slicing.
 * 2. Zero minZoom/maxZoom drop-off or zoom-based opacity/radius fade-out: uses a consistent
 *    30px Gaussian kernel across all valid Mercator zoom levels (`0..22`).
 * 3. Last-known-good state preservation: transient empty refreshes never wipe active heatmap data.
 * 4. Live telemetry ticks append to retained historical datasets rather than overwriting history.
 */
class RadarHeatmapTileProvider(
    initialEncounters: List<AlertEncounter> = emptyList(),
    private val colorScheme: HeatmapColorScheme = HeatmapColorScheme.RADAR_RF
) {

    private class BoundedInsertionOrderMap<K, V>(
        private val maxEntries: Int
    ) : LinkedHashMap<K, V>(32, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
            size > maxEntries
    }

    private class TileScratchBuffers {
        val grid = FloatArray(TILE_PIXEL_COUNT)
        val pixels = IntArray(TILE_PIXEL_COUNT)
        val stream = ByteArrayOutputStream(8_192)
        var dirtyMinX: Int = TILE_SIZE
        var dirtyMaxX: Int = -1
        var dirtyMinY: Int = TILE_SIZE
        var dirtyMaxY: Int = -1

        fun resetDirtyRegion(minX: Int, maxX: Int, minY: Int, maxY: Int) {
            if (maxX < minX || maxY < minY) return
            for (py in minY..maxY) {
                val rowStart = py * TILE_SIZE
                Arrays.fill(grid, rowStart + minX, rowStart + maxX + 1, 0f)
                Arrays.fill(pixels, rowStart + minX, rowStart + maxX + 1, Color.TRANSPARENT)
            }
        }

        fun resetDirtyState() {
            if (dirtyMaxX >= dirtyMinX && dirtyMaxY >= dirtyMinY) {
                resetDirtyRegion(dirtyMinX, dirtyMaxX, dirtyMinY, dirtyMaxY)
            }
            dirtyMinX = TILE_SIZE
            dirtyMaxX = -1
            dirtyMinY = TILE_SIZE
            dirtyMaxY = -1
        }
    }

    private val dataLock = Any()
    private var mutationSeq: Long = 0L
    private val historicalEncounters = LinkedHashMap<String, AlertEncounter>()
    private val liveAppendedEncounters =
        BoundedInsertionOrderMap<String, AlertEncounter>(MAX_LIVE_APPENDED_ENTRIES)
    private val historicalSabreAlerts = LinkedHashMap<String, SabreHistoricalAlert>()
    private val liveAppendedSabreAlerts =
        BoundedInsertionOrderMap<String, SabreHistoricalAlert>(MAX_LIVE_APPENDED_ENTRIES)

    private val datasetGeneration = AtomicInteger(0)

    @Volatile
    private var projectedPoints: ProjectedHeatPointsSoA

    @Volatile
    private var lastDatasetSignature: Int

    @Volatile
    private var lastInputCount: Int

    init {
        for (i in initialEncounters.indices) {
            val enc = initialEncounters[i]
            if (isRenderableEncounter(enc)) {
                historicalEncounters[enc.id] = enc
            }
        }
        val initialFiltered = ArrayList(historicalEncounters.values)
        projectedPoints = projectAndSort(initialFiltered, inputsAreUniqueById = true)
        lastDatasetSignature = computeSignature(initialFiltered)
        lastInputCount = initialFiltered.size
    }

    val pointCount: Int
        get() = projectedPoints.size

    val cacheGeneration: Int
        get() = datasetGeneration.get()

    fun bumpCacheGeneration(): Int = datasetGeneration.incrementAndGet()

    fun hasData(): Boolean = projectedPoints.isNotEmpty()

    companion object {
        val NO_TILE: HeatmapTileData? = null
        internal const val TILE_BITMAP_CACHE_CAPACITY: Int = 128
        internal const val EMPTY_TILE_KEYS_MAX_CAPACITY: Int = 512
        internal const val MAX_LIVE_APPENDED_ENTRIES: Int = 256
        private const val TILE_SIZE = 256
        private const val TILE_PIXEL_COUNT = TILE_SIZE * TILE_SIZE
        private const val COLOR_LUT_SIZE = 512
        private const val RAW_LUT_SIZE = 1024
        private const val MAX_TRACKED_RAW_DENSITY = 5.0f
        private const val RAW_TO_LUT_SCALE = (RAW_LUT_SIZE - 1).toFloat() / MAX_TRACKED_RAW_DENSITY
        private const val REFERENCE_PEAK_DENSITY = 2.8f
        private const val MIN_TILE_ZOOM = 0
        private const val MAX_TILE_ZOOM = 22
        internal const val PERSISTENT_KERNEL_RADIUS_PX = 30
        internal const val NEIGHBOR_MARGIN_RADIUS_MULTIPLIER = 2.0
        internal const val MIN_KERNEL_RADIUS_PX = 16
        internal const val MAX_KERNEL_RADIUS_PX = 40

        internal enum class TileRenderOutcome {
            RENDERED,
            EMPTY,
            FAILED_TRANSIENT
        }

        internal inline fun <T : Any> runTileRenderSafely(
            block: () -> T?
        ): Pair<TileRenderOutcome, T?> {
            return try {
                val result = block()
                if (result != null) {
                    TileRenderOutcome.RENDERED to result
                } else {
                    TileRenderOutcome.EMPTY to null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                TileRenderOutcome.FAILED_TRANSIENT to null
            }
        }

        internal fun shouldCommitWorkerTile(
            isCoroutineActive: Boolean,
            isOverlayDetached: Boolean,
            workerGen: Int,
            currentOverlayGen: Int,
            workerProviderGen: Int,
            currentProviderGen: Int
        ): Boolean {
            return isCoroutineActive &&
                !isOverlayDetached &&
                workerGen == currentOverlayGen &&
                workerProviderGen == currentProviderGen
        }

        internal fun computeDirtyPixelTransferWindow(
            dirtyMinX: Int,
            dirtyMaxX: Int,
            dirtyMinY: Int,
            dirtyMaxY: Int,
            stride: Int = TILE_SIZE
        ): DirtyPixelTransferWindow {
            if (dirtyMaxX < dirtyMinX || dirtyMaxY < dirtyMinY) {
                return DirtyPixelTransferWindow(offset = 0, width = 0, height = 0)
            }
            return DirtyPixelTransferWindow(
                offset = dirtyMinY * stride + dirtyMinX,
                width = dirtyMaxX - dirtyMinX + 1,
                height = dirtyMaxY - dirtyMinY + 1
            )
        }

        internal class ProjectedHeatPointsSoA(
            val wx: DoubleArray,
            val wy: DoubleArray,
            val weight: FloatArray
        ) {
            init {
                require(wx.size == wy.size && wx.size == weight.size) {
                    "ProjectedHeatPointsSoA array lengths must match: wx=${wx.size}, wy=${wy.size}, weight=${weight.size}"
                }
            }

            val size: Int
                get() = wx.size

            fun isEmpty(): Boolean = wx.isEmpty()

            fun isNotEmpty(): Boolean = wx.isNotEmpty()

            companion object {
                val EMPTY = ProjectedHeatPointsSoA(
                    wx = DoubleArray(0),
                    wy = DoubleArray(0),
                    weight = FloatArray(0)
                )
            }
        }

        internal fun stableMergeSortIndicesByWx(
            wx: DoubleArray,
            count: Int = wx.size
        ): IntArray {
            val n = count.coerceIn(0, wx.size)
            if (n == 0) return IntArray(0)
            var src = IntArray(n) { it }
            if (n == 1) return src
            var alreadySorted = true
            for (i in 1 until n) {
                if (wx[i - 1].compareTo(wx[i]) > 0) {
                    alreadySorted = false
                    break
                }
            }
            if (alreadySorted) return src

            var dst = IntArray(n)
            var width = 1
            while (width < n) {
                var leftStart = 0
                while (leftStart < n) {
                    val mid = min(leftStart + width, n)
                    val rightEnd = min(mid + width, n)
                    if (mid >= rightEnd) {
                        System.arraycopy(src, leftStart, dst, leftStart, rightEnd - leftStart)
                    } else if (wx[src[mid - 1]].compareTo(wx[src[mid]]) <= 0) {
                        System.arraycopy(src, leftStart, dst, leftStart, rightEnd - leftStart)
                    } else {
                        var l = leftStart
                        var r = mid
                        var out = leftStart
                        while (l < mid && r < rightEnd) {
                            val leftIdx = src[l]
                            val rightIdx = src[r]
                            if (wx[leftIdx].compareTo(wx[rightIdx]) <= 0) {
                                dst[out++] = leftIdx
                                l++
                            } else {
                                dst[out++] = rightIdx
                                r++
                            }
                        }
                        if (l < mid) {
                            System.arraycopy(src, l, dst, out, mid - l)
                        } else if (r < rightEnd) {
                            System.arraycopy(src, r, dst, out, rightEnd - r)
                        }
                    }
                    leftStart = rightEnd
                }
                val tmp = src
                src = dst
                dst = tmp
                if (width > (Int.MAX_VALUE ushr 1)) break
                width = width shl 1
            }
            return src
        }

        internal fun lowerBoundX(sortedWx: DoubleArray, targetX: Double): Int {
            var lo = 0
            var hi = sortedWx.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sortedWx[mid] < targetX) {
                    lo = mid + 1
                } else {
                    hi = mid
                }
            }
            return lo
        }

        private val DISCRETE_RADII = intArrayOf(16, 17, 18, 20, 21, 22, 24, 26, 30, 34, 38, 40)

        /**
         * Balanced thermal kernel radius curve with zero minZoom/maxZoom drop-off across `z0..z22`:
         * - Highway zoom (`z13..z15`): `22..26px` for crisp, high-speed legibility.
         * - Street zoom (`z17..z18`): `34..38px` for smooth, organic urban contours without hard spots.
         */
        internal fun resolveKernelRadiusPx(zoom: Int): Int = when {
            zoom <= 8 -> 16
            zoom == 9 -> 17
            zoom == 10 -> 18
            zoom == 11 -> 20
            zoom == 12 -> 21
            zoom == 13 -> 22
            zoom == 14 -> 24
            zoom == 15 -> 26
            zoom == 16 -> 30
            zoom == 17 -> 34
            zoom == 18 -> 38
            else -> 40
        }

        /**
         * Zoom-normalized density gain maintaining full street-level legibility across `z16..z22`
         * with zero high-zoom density drop-off while keeping highway (`z13..z15`) hotspots crisp.
         */
        internal fun resolveZoomDensityScale(zoom: Int): Float = when {
            zoom <= 10 -> 0.92f
            zoom == 11 -> 0.96f
            zoom == 12 -> 1.02f
            zoom == 13 -> 1.08f
            else -> 1.05f
        }

        /**
         * Persistent opacity multiplier with zero high-zoom fade-out so thermal hotspot zones
         * remain clearly visible at tight street-level zoom (`z16..z22`) whether stopped or moving.
         */
        internal fun resolveZoomAlphaScale(zoom: Int): Float = when {
            zoom <= 10 -> 0.90f
            zoom == 11 -> 0.94f
            zoom == 12 -> 0.98f
            else -> 1.00f
        }

        /**
         * Computes the Web Mercator world-fraction query margin around each 256x256 tile by
         * expanding by `2.0x` the active max kernel pixel radius so neighboring encounters bleed
         * cleanly across tile edges with zero horizontal or vertical seams.
         */
        internal fun computeTileQueryMarginFraction(activeRadiusPx: Int, zoom: Int): Double {
            val n = (1 shl zoom.coerceIn(MIN_TILE_ZOOM, MAX_TILE_ZOOM)).toDouble()
            val paddedPixels = max(activeRadiusPx, PERSISTENT_KERNEL_RADIUS_PX).toDouble() *
                NEIGHBOR_MARGIN_RADIUS_MULTIPLIER
            return (paddedPixels / TILE_SIZE.toDouble()) / n
        }

        private fun buildKernelForRadius(radius: Int): FloatArray {
            val diameter = radius * 2 + 1
            val kernel = FloatArray(diameter * diameter)
            val radiusSq = radius * radius
            val sigma = radius * 0.40f
            val invTwoSigmaSq = 1f / (2f * sigma * sigma)
            val edgeVal = exp((-radiusSq * invTwoSigmaSq).toDouble()).toFloat()
            val invNorm = 1f / (1f - edgeVal).coerceAtLeast(1e-4f)
            for (dy in -radius..radius) {
                val dySq = dy * dy
                val kRow = (dy + radius) * diameter
                for (dx in -radius..radius) {
                    val dSq = dx * dx + dySq
                    if (dSq <= radiusSq) {
                        val rawG = exp((-dSq * invTwoSigmaSq).toDouble()).toFloat()
                        kernel[kRow + (dx + radius)] = ((rawG - edgeVal) * invNorm).coerceIn(0f, 1f)
                    }
                }
            }
            return kernel
        }

        private fun buildRowHalfChordsForRadius(radius: Int): IntArray {
            val diameter = radius * 2 + 1
            val radiusSq = radius * radius
            return IntArray(diameter) { rowIdx ->
                val dy = rowIdx - radius
                floor(sqrt((radiusSq - dy * dy).toDouble())).toInt()
            }
        }

        private val KERNELS_BY_RADIUS: Map<Int, FloatArray> = DISCRETE_RADII.associateWith { radius ->
            buildKernelForRadius(radius)
        }

        private val KERNELS_BY_RADIUS_ARRAY: Array<FloatArray?> = Array(MAX_KERNEL_RADIUS_PX + 1) { r ->
            KERNELS_BY_RADIUS[r]
        }

        private val KERNEL_ROW_HALF_CHORD_BY_RADIUS: Array<IntArray?> = Array(MAX_KERNEL_RADIUS_PX + 1) { r ->
            if (KERNELS_BY_RADIUS.containsKey(r)) buildRowHalfChordsForRadius(r) else null
        }

        internal fun verifyCircularChordCoversAllPositiveKernelWeights(radiusPx: Int): Boolean {
            if (radiusPx <= 0) return false
            val diameter = radiusPx * 2 + 1
            val kernel = KERNELS_BY_RADIUS_ARRAY.getOrNull(radiusPx)
                ?: KERNELS_BY_RADIUS[radiusPx]
                ?: buildKernelForRadius(radiusPx)
            val rowHalfChords = KERNEL_ROW_HALF_CHORD_BY_RADIUS.getOrNull(radiusPx)
                ?: buildRowHalfChordsForRadius(radiusPx)
            if (rowHalfChords.size != diameter || kernel.size != diameter * diameter) {
                return false
            }
            var sawPositive = false
            for (dy in -radiusPx..radiusPx) {
                val rowIdx = dy + radiusPx
                val chord = rowHalfChords[rowIdx]
                if (chord < 0 || chord > radiusPx) return false
                val kRow = rowIdx * diameter
                for (dx in -radiusPx..radiusPx) {
                    val weight = kernel[kRow + (dx + radiusPx)]
                    if (weight > 0f) {
                        sawPositive = true
                        if (abs(dx) > chord) {
                            return false
                        }
                    }
                }
            }
            return sawPositive
        }

        private val COLOR_LUT: IntArray = IntArray(COLOR_LUT_SIZE) { idx ->
            val t = idx.toFloat() / (COLOR_LUT_SIZE - 1).toFloat()
            computeGradientColor(t)
        }

        private val RAW_DENSITY_COLOR_LUT: IntArray = IntArray(RAW_LUT_SIZE) { idx ->
            val raw = (idx.toFloat() / (RAW_LUT_SIZE - 1).toFloat()) * MAX_TRACKED_RAW_DENSITY
            if (raw <= 0.04f) {
                Color.TRANSPARENT
            } else {
                colorizeIntensity(normalizeDensity(raw))
            }
        }

        private val SABRE_RAW_DENSITY_COLOR_LUT: IntArray = IntArray(RAW_LUT_SIZE) { idx ->
            val raw = (idx.toFloat() / (RAW_LUT_SIZE - 1).toFloat()) * MAX_TRACKED_RAW_DENSITY
            if (raw <= 0.04f) {
                Color.TRANSPARENT
            } else {
                computeSabreTrapColor(normalizeDensity(raw))
            }
        }

        private val scratchLocal = ThreadLocal.withInitial { TileScratchBuffers() }

        internal fun lngToWorldX(lng: Double): Double {
            val safeLng = if (lng.isFinite()) lng.coerceIn(-180.0, 180.0) else 0.0
            return (0.5 + safeLng / 360.0).coerceIn(0.0, 1.0)
        }

        internal fun latToWorldY(lat: Double): Double {
            val safeLat = if (lat.isFinite()) lat.coerceIn(-85.0511, 85.0511) else 0.0
            val siny = sin(Math.toRadians(safeLat)).coerceIn(-0.9999, 0.9999)
            return (0.5 - ln((1.0 + siny) / (1.0 - siny)) / (4.0 * PI)).coerceIn(0.0, 1.0)
        }

        fun latLngToWorldFraction(lat: Double, lng: Double): Pair<Double, Double> {
            return lngToWorldX(lng) to latToWorldY(lat)
        }

        fun normalizeDensity(rawDensity: Float): Float {
            if (rawDensity <= 0f) return 0f
            val linear = rawDensity / REFERENCE_PEAK_DENSITY
            return (1f - exp((-rawDensity * 0.95f).toDouble()).toFloat())
                .coerceAtLeast(linear.coerceAtMost(0.65f))
                .coerceIn(0f, 1f)
        }

        fun colorizeIntensity(intensity: Float): Int {
            val t = intensity.coerceIn(0f, 1f)
            if (t < 0.04f) return Color.TRANSPARENT
            val lutIdx = (t * (COLOR_LUT_SIZE - 1)).roundToInt().coerceIn(0, COLOR_LUT_SIZE - 1)
            return COLOR_LUT[lutIdx]
        }

        private fun packArgb(alpha: Int, red: Int, green: Int, blue: Int): Int =
            ((alpha and 0xFF) shl 24) or
                ((red and 0xFF) shl 16) or
                ((green and 0xFF) shl 8) or
                (blue and 0xFF)

        private fun computeGradientColor(t: Float): Int {
            if (t < 0.04f) return Color.TRANSPARENT
            val alpha = (t.pow(0.68f) * 212f).toInt().coerceIn(0, 224)
            return when {
                t < 0.33f -> {
                    val local = t / 0.33f
                    packArgb(alpha, 0, (185 + 45 * local).toInt().coerceIn(0, 255), 255)
                }
                t < 0.66f -> {
                    val local = (t - 0.33f) / 0.33f
                    packArgb(
                        alpha,
                        (252 * local).toInt().coerceIn(0, 255),
                        220,
                        (255 * (1f - local)).toInt().coerceIn(0, 255)
                    )
                }
                else -> {
                    val local = (t - 0.66f) / 0.34f
                    packArgb(
                        alpha,
                        255,
                        (182 * (1f - local)).toInt().coerceIn(0, 255),
                        (76 * local).toInt().coerceIn(0, 255)
                    )
                }
            }
        }

        private fun computeSabreTrapColor(t: Float): Int {
            if (t < 0.04f) return Color.TRANSPARENT
            val alpha = (t.pow(0.65f) * 218f).toInt().coerceIn(0, 228)
            return when {
                t < 0.35f -> {
                    val local = t / 0.35f
                    packArgb(
                        alpha,
                        (115 + 65 * local).toInt().coerceIn(0, 255),
                        (80 * (1f - local)).toInt().coerceIn(0, 255),
                        255
                    )
                }
                t < 0.70f -> {
                    val local = (t - 0.35f) / 0.35f
                    packArgb(
                        alpha,
                        255,
                        (90 + 115 * local).toInt().coerceIn(0, 255),
                        (210 * (1f - local)).toInt().coerceIn(0, 255)
                    )
                }
                else -> {
                    val local = (t - 0.70f) / 0.30f
                    packArgb(
                        alpha,
                        255,
                        (195 * (1f - local)).toInt().coerceIn(0, 255),
                        (140 * local).toInt().coerceIn(0, 255)
                    )
                }
            }
        }

        private const val EARTH_RADIUS_METERS = 6_371_000.0

        private fun haversineDistanceMeters(
            lat1: Double,
            lng1: Double,
            lat2: Double,
            lng2: Double
        ): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val sinHalfLat = sin(dLat * 0.5)
            val sinHalfLng = sin(dLng * 0.5)
            val a = sinHalfLat * sinHalfLat +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sinHalfLng * sinHalfLng
            val clampedA = a.coerceIn(0.0, 1.0)
            return 2.0 * EARTH_RADIUS_METERS * atan2(sqrt(clampedA), sqrt(1.0 - clampedA))
        }

        internal fun shouldRefreshLiveSabreHeatmapEntry(
            previous: SabreHistoricalAlert?,
            candidate: SabreHistoricalAlert,
            positionToleranceMeters: Double = 8.0
        ): Boolean {
            if (previous == null) return true
            if (previous.type != candidate.type) return true
            if (previous.hitCount != candidate.hitCount) return true
            if (!previous.lat.isFinite() || !previous.lng.isFinite() ||
                !candidate.lat.isFinite() || !candidate.lng.isFinite()
            ) {
                return previous.lat.toBits() != candidate.lat.toBits() ||
                    previous.lng.toBits() != candidate.lng.toBits()
            }
            val tolerance = if (positionToleranceMeters.isFinite()) {
                positionToleranceMeters.coerceAtLeast(0.0)
            } else {
                0.0
            }
            if (previous.lat.toBits() == candidate.lat.toBits() &&
                previous.lng.toBits() == candidate.lng.toBits()
            ) {
                return false
            }
            return haversineDistanceMeters(
                lat1 = previous.lat,
                lng1 = previous.lng,
                lat2 = candidate.lat,
                lng2 = candidate.lng
            ) > tolerance
        }

        private fun isEncounterFilterEligible(enc: AlertEncounter): Boolean {
            return !enc.isJunked && !enc.isBsmFlagged && !enc.isMovingFollowSource
        }

        internal fun shouldRefreshLiveEncounterHeatmapEntry(
            previous: AlertEncounter?,
            candidate: AlertEncounter,
            positionToleranceMeters: Double = 8.0
        ): Boolean {
            if (previous == null) return true
            if (isEncounterFilterEligible(previous) != isEncounterFilterEligible(candidate)) return true
            if (previous.band != candidate.band) return true
            if (sessionWeightFor(previous).toBits() != sessionWeightFor(candidate).toBits()) return true
            if (!previous.lat.isFinite() || !previous.lng.isFinite() ||
                !candidate.lat.isFinite() || !candidate.lng.isFinite()
            ) {
                return previous.lat.toBits() != candidate.lat.toBits() ||
                    previous.lng.toBits() != candidate.lng.toBits()
            }
            val tolerance = if (positionToleranceMeters.isFinite()) {
                positionToleranceMeters.coerceAtLeast(0.0)
            } else {
                0.0
            }
            if (previous.lat.toBits() == candidate.lat.toBits() &&
                previous.lng.toBits() == candidate.lng.toBits()
            ) {
                return false
            }
            return haversineDistanceMeters(
                lat1 = previous.lat,
                lng1 = previous.lng,
                lat2 = candidate.lat,
                lng2 = candidate.lng
            ) > tolerance
        }

        private fun computeSabreSignature(alerts: List<SabreHistoricalAlert>): Int {
            var hash = alerts.size
            for (i in alerts.indices) {
                val a = alerts[i]
                hash = 31 * hash + a.id.hashCode()
                hash = 31 * hash + a.lat.toBits().hashCode()
                hash = 31 * hash + a.lng.toBits().hashCode()
                hash = 31 * hash + a.hitCount
                hash = 31 * hash + a.type.ordinal
            }
            return hash
        }

        internal fun projectSabreAndSort(
            alerts: List<SabreHistoricalAlert>,
            inputsAreUniqueById: Boolean = false
        ): ProjectedHeatPointsSoA {
            if (alerts.isEmpty()) return ProjectedHeatPointsSoA.EMPTY
            val cap = alerts.size
            val seenIds = if (inputsAreUniqueById) null else HashSet<String>(cap)
            val rawWx = DoubleArray(cap)
            val rawWy = DoubleArray(cap)
            val rawWeight = FloatArray(cap)
            var count = 0
            for (i in alerts.indices) {
                val alert = alerts[i]
                if (seenIds != null && !seenIds.add(alert.id)) continue
                if (!alert.lat.isFinite() || !alert.lng.isFinite() ||
                    alert.lat !in -90.0..90.0 || alert.lng !in -180.0..180.0
                ) {
                    continue
                }
                rawWx[count] = lngToWorldX(alert.lng)
                rawWy[count] = latToWorldY(alert.lat)
                rawWeight[count] = (alert.threatWeight.toFloat() / 3.5f).coerceIn(0.30f, 1.85f)
                count++
            }
            if (count == 0) return ProjectedHeatPointsSoA.EMPTY
            val order = stableMergeSortIndicesByWx(rawWx, count)
            val sortedWx = DoubleArray(count)
            val sortedWy = DoubleArray(count)
            val sortedWeight = FloatArray(count)
            for (outIdx in 0 until count) {
                val srcIdx = order[outIdx]
                sortedWx[outIdx] = rawWx[srcIdx]
                sortedWy[outIdx] = rawWy[srcIdx]
                sortedWeight[outIdx] = rawWeight[srcIdx]
            }
            return ProjectedHeatPointsSoA(
                wx = sortedWx,
                wy = sortedWy,
                weight = sortedWeight
            )
        }

        private fun computeSignature(encounters: List<AlertEncounter>): Int {
            var hash = encounters.size
            for (i in encounters.indices) {
                val e = encounters[i]
                hash = 31 * hash + e.id.hashCode()
                hash = 31 * hash + e.lat.toBits().hashCode()
                hash = 31 * hash + e.lng.toBits().hashCode()
                hash = 31 * hash + e.peakStrengthTen
                hash = 31 * hash + e.band.ordinal
                hash = 31 * hash + if (e.isInstantOn) 1 else 0
                hash = 31 * hash + if (e.sabreCorroborated) 1 else 0
                hash = 31 * hash + if (isEncounterFilterEligible(e)) 1 else 0
            }
            return hash
        }

        /**
         * Computes a normalized unique-session weight pinned at the encounter's peak-signal GPS.
         * Explicitly independent of [AlertEncounter.durationMs] and [AlertEncounter.telemetryTickCount]
         * so dwelling at a traffic light never inflates heatmap intensity over a fast drive-by.
         */
        internal fun sessionWeightFor(enc: AlertEncounter): Float {
            if (enc.isJunked || enc.isBsmFlagged || enc.isMovingFollowSource) return 0f
            val bandBase = when (enc.band) {
                com.example.state.RadarBand.LASER -> 1.25f
                com.example.state.RadarBand.KA -> 1.15f
                com.example.state.RadarBand.MRCD, com.example.state.RadarBand.GATSO, com.example.state.RadarBand.POP -> 1.00f
                com.example.state.RadarBand.K -> 0.80f
                com.example.state.RadarBand.X, com.example.state.RadarBand.UNKNOWN -> 0.65f
            }
            val peakBonus = ((enc.peakStrengthTen.coerceIn(1, 10) - 3).coerceAtLeast(0)) * 0.03f
            val threatBonus = (if (enc.isInstantOn) 0.10f else 0f) + (if (enc.sabreCorroborated) 0.10f else 0f)
            return (bandBase + peakBonus + threatBonus).coerceIn(0.55f, 1.45f)
        }

        private fun hasValidEncounterCoordinates(enc: AlertEncounter): Boolean {
            return enc.lat.isFinite() &&
                enc.lng.isFinite() &&
                enc.lat in -90.0..90.0 &&
                enc.lng in -180.0..180.0
        }

        private fun isRenderableEncounter(enc: AlertEncounter): Boolean {
            return isEncounterFilterEligible(enc) && hasValidEncounterCoordinates(enc)
        }

        internal fun projectAndSort(
            encounters: List<AlertEncounter>,
            inputsAreUniqueById: Boolean = false
        ): ProjectedHeatPointsSoA {
            if (encounters.isEmpty()) return ProjectedHeatPointsSoA.EMPTY
            val cap = encounters.size
            val seenIds = if (inputsAreUniqueById) null else HashSet<String>(cap)
            val rawWx = DoubleArray(cap)
            val rawWy = DoubleArray(cap)
            val rawWeight = FloatArray(cap)
            var count = 0
            for (i in encounters.indices) {
                val enc = encounters[i]
                if (seenIds != null && !seenIds.add(enc.id)) continue
                if (!isRenderableEncounter(enc)) continue
                rawWx[count] = lngToWorldX(enc.lng)
                rawWy[count] = latToWorldY(enc.lat)
                rawWeight[count] = sessionWeightFor(enc)
                count++
            }
            if (count == 0) return ProjectedHeatPointsSoA.EMPTY
            val order = stableMergeSortIndicesByWx(rawWx, count)
            val sortedWx = DoubleArray(count)
            val sortedWy = DoubleArray(count)
            val sortedWeight = FloatArray(count)
            for (outIdx in 0 until count) {
                val srcIdx = order[outIdx]
                sortedWx[outIdx] = rawWx[srcIdx]
                sortedWy[outIdx] = rawWy[srcIdx]
                sortedWeight[outIdx] = rawWeight[srcIdx]
            }
            return ProjectedHeatPointsSoA(
                wx = sortedWx,
                wy = sortedWy,
                weight = sortedWeight
            )
        }
    }

    /**
     * Updates the historical radar encounter dataset while preserving last-known-good state
     * when [updated] is empty (unless [allowClear] is explicitly true) and merging any live
     * telemetry encounters that were appended prior to Room persistence.
     */
    fun updateEncounters(updated: List<AlertEncounter>, allowClear: Boolean = false): Boolean {
        val merged: List<AlertEncounter>
        val newSig: Int
        val seq: Long
        synchronized(dataLock) {
            if (updated.isEmpty()) {
                if (!allowClear && (projectedPoints.isNotEmpty() || historicalEncounters.isNotEmpty() || liveAppendedEncounters.isNotEmpty())) {
                    return false
                }
                val hadData = projectedPoints.isNotEmpty() || historicalEncounters.isNotEmpty() || liveAppendedEncounters.isNotEmpty()
                mutationSeq++
                historicalEncounters.clear()
                liveAppendedEncounters.clear()
                projectedPoints = ProjectedHeatPointsSoA.EMPTY
                lastDatasetSignature = 0
                lastInputCount = 0
                if (hadData) {
                    datasetGeneration.incrementAndGet()
                }
                return hadData
            }

            historicalEncounters.clear()
            for (i in updated.indices) {
                val enc = updated[i]
                if (isRenderableEncounter(enc)) {
                    historicalEncounters[enc.id] = enc
                }
                liveAppendedEncounters.remove(enc.id)
            }
            merged = buildMergedEncountersLocked()
            newSig = computeSignature(merged)
            if (newSig == lastDatasetSignature && merged.size == lastInputCount) {
                return false
            }
            seq = ++mutationSeq
        }

        val nextProjected = projectAndSort(merged, inputsAreUniqueById = true)

        return synchronized(dataLock) {
            if (seq != mutationSeq) {
                return@synchronized false
            }
            if (nextProjected.isEmpty() && !allowClear && projectedPoints.isNotEmpty()) {
                return@synchronized false
            }
            projectedPoints = nextProjected
            lastDatasetSignature = newSig
            lastInputCount = merged.size
            datasetGeneration.incrementAndGet()
            true
        }
    }

    /**
     * Appends live Uniden R8 telemetry encounters onto the retained historical dataset without
     * overwriting or dropping previously loaded Room history.
     */
    fun appendLiveEncounters(live: List<AlertEncounter>): Boolean {
        if (live.isEmpty()) return false
        val merged: List<AlertEncounter>
        val newSig: Int
        val seq: Long
        synchronized(dataLock) {
            var anyAdded = false
            for (i in live.indices) {
                val enc = live[i]
                if (!hasValidEncounterCoordinates(enc)) continue
                val prev = liveAppendedEncounters[enc.id] ?: historicalEncounters[enc.id]
                if (!isEncounterFilterEligible(enc)) {
                    if (prev != null &&
                        isEncounterFilterEligible(prev) &&
                        shouldRefreshLiveEncounterHeatmapEntry(previous = prev, candidate = enc)
                    ) {
                        if (historicalEncounters.containsKey(enc.id)) {
                            liveAppendedEncounters[enc.id] = enc
                        } else {
                            liveAppendedEncounters.remove(enc.id)
                        }
                        anyAdded = true
                    }
                    continue
                }
                if (shouldRefreshLiveEncounterHeatmapEntry(previous = prev, candidate = enc)) {
                    liveAppendedEncounters[enc.id] = enc
                    anyAdded = true
                }
            }
            if (!anyAdded) return false
            merged = buildMergedEncountersLocked()
            newSig = computeSignature(merged)
            if (newSig == lastDatasetSignature && merged.size == lastInputCount) {
                return false
            }
            seq = ++mutationSeq
        }

        val nextProjected = projectAndSort(merged, inputsAreUniqueById = true)

        return synchronized(dataLock) {
            if (seq != mutationSeq) {
                return@synchronized false
            }
            projectedPoints = nextProjected
            lastDatasetSignature = newSig
            lastInputCount = merged.size
            datasetGeneration.incrementAndGet()
            true
        }
    }

    /**
     * Updates the historical WzSabre alert dataset while preserving last-known-good state
     * when [updated] is empty (unless [allowClear] is explicitly true) and merging any live
     * SABRE alerts appended prior to Room persistence.
     */
    fun updateSabreAlerts(updated: List<SabreHistoricalAlert>, allowClear: Boolean = false): Boolean {
        val merged: List<SabreHistoricalAlert>
        val newSig: Int
        val seq: Long
        synchronized(dataLock) {
            if (updated.isEmpty()) {
                if (!allowClear && (projectedPoints.isNotEmpty() || historicalSabreAlerts.isNotEmpty() || liveAppendedSabreAlerts.isNotEmpty())) {
                    return false
                }
                val hadData = projectedPoints.isNotEmpty() || historicalSabreAlerts.isNotEmpty() || liveAppendedSabreAlerts.isNotEmpty()
                mutationSeq++
                historicalSabreAlerts.clear()
                liveAppendedSabreAlerts.clear()
                projectedPoints = ProjectedHeatPointsSoA.EMPTY
                lastDatasetSignature = 0
                lastInputCount = 0
                if (hadData) {
                    datasetGeneration.incrementAndGet()
                }
                return hadData
            }

            historicalSabreAlerts.clear()
            for (i in updated.indices) {
                val alert = updated[i]
                historicalSabreAlerts[alert.id] = alert
                liveAppendedSabreAlerts.remove(alert.id)
            }
            merged = buildMergedSabreLocked()
            newSig = computeSabreSignature(merged)
            if (newSig == lastDatasetSignature && merged.size == lastInputCount) {
                return false
            }
            seq = ++mutationSeq
        }

        val nextProjected = projectSabreAndSort(merged, inputsAreUniqueById = true)

        return synchronized(dataLock) {
            if (seq != mutationSeq) {
                return@synchronized false
            }
            if (nextProjected.isEmpty() && !allowClear && projectedPoints.isNotEmpty()) {
                return@synchronized false
            }
            projectedPoints = nextProjected
            lastDatasetSignature = newSig
            lastInputCount = merged.size
            datasetGeneration.incrementAndGet()
            true
        }
    }

    /**
     * Appends live WzSabre trap alerts onto the retained historical dataset without overwriting
     * or wiping previously loaded historical trap zones.
     */
    fun appendLiveSabreAlerts(live: List<SabreHistoricalAlert>): Boolean {
        if (live.isEmpty()) return false
        val merged: List<SabreHistoricalAlert>
        val newSig: Int
        val seq: Long
        synchronized(dataLock) {
            var anyAdded = false
            for (i in live.indices) {
                val alert = live[i]
                if (!alert.lat.isFinite() || !alert.lng.isFinite() ||
                    alert.lat !in -90.0..90.0 || alert.lng !in -180.0..180.0
                ) {
                    continue
                }
                val prev = liveAppendedSabreAlerts[alert.id] ?: historicalSabreAlerts[alert.id]
                if (shouldRefreshLiveSabreHeatmapEntry(previous = prev, candidate = alert)) {
                    liveAppendedSabreAlerts[alert.id] = alert
                    anyAdded = true
                }
            }
            if (!anyAdded) return false
            merged = buildMergedSabreLocked()
            newSig = computeSabreSignature(merged)
            if (newSig == lastDatasetSignature && merged.size == lastInputCount) {
                return false
            }
            seq = ++mutationSeq
        }

        val nextProjected = projectSabreAndSort(merged, inputsAreUniqueById = true)

        return synchronized(dataLock) {
            if (seq != mutationSeq) {
                return@synchronized false
            }
            projectedPoints = nextProjected
            lastDatasetSignature = newSig
            lastInputCount = merged.size
            datasetGeneration.incrementAndGet()
            true
        }
    }

    fun clearData(): Boolean = synchronized(dataLock) {
        mutationSeq++
        val hadData = projectedPoints.isNotEmpty() ||
            historicalEncounters.isNotEmpty() ||
            liveAppendedEncounters.isNotEmpty() ||
            historicalSabreAlerts.isNotEmpty() ||
            liveAppendedSabreAlerts.isNotEmpty()
        historicalEncounters.clear()
        liveAppendedEncounters.clear()
        historicalSabreAlerts.clear()
        liveAppendedSabreAlerts.clear()
        projectedPoints = ProjectedHeatPointsSoA.EMPTY
        lastDatasetSignature = 0
        lastInputCount = 0
        if (hadData) {
            datasetGeneration.incrementAndGet()
        }
        hadData
    }

    private fun buildMergedEncountersLocked(): List<AlertEncounter> {
        if (liveAppendedEncounters.isEmpty()) return ArrayList(historicalEncounters.values)
        if (historicalEncounters.isEmpty()) return ArrayList(liveAppendedEncounters.values)
        val out = ArrayList<AlertEncounter>(historicalEncounters.size + liveAppendedEncounters.size)
        for (h in historicalEncounters.values) {
            out.add(liveAppendedEncounters[h.id] ?: h)
        }
        for (live in liveAppendedEncounters.values) {
            if (!historicalEncounters.containsKey(live.id)) {
                out.add(live)
            }
        }
        return out
    }

    private fun buildMergedSabreLocked(): List<SabreHistoricalAlert> {
        if (liveAppendedSabreAlerts.isEmpty()) return ArrayList(historicalSabreAlerts.values)
        if (historicalSabreAlerts.isEmpty()) return ArrayList(liveAppendedSabreAlerts.values)
        val out = ArrayList<SabreHistoricalAlert>(historicalSabreAlerts.size + liveAppendedSabreAlerts.size)
        for (h in historicalSabreAlerts.values) {
            out.add(liveAppendedSabreAlerts[h.id] ?: h)
        }
        for (live in liveAppendedSabreAlerts.values) {
            if (!historicalSabreAlerts.containsKey(live.id)) {
                out.add(live)
            }
        }
        return out
    }

    internal fun hasAnyPointForTile(
        x: Int,
        y: Int,
        zoom: Int,
        maxScanPoints: Int = 512
    ): Boolean {
        val snapshot = projectedPoints
        if (snapshot.isEmpty() || zoom < MIN_TILE_ZOOM || zoom > MAX_TILE_ZOOM) {
            return false
        }
        val nInt = 1 shl zoom
        if (y < 0 || y >= nInt) return false
        val wrappedX = ((x % nInt) + nInt) % nInt
        val n = nInt.toDouble()
        val radiusPx = resolveKernelRadiusPx(zoom)
        val marginFrac = computeTileQueryMarginFraction(radiusPx, zoom)
        val tileMinX = wrappedX / n - marginFrac
        val tileMaxX = (wrappedX + 1) / n + marginFrac
        val tileMinY = y / n - marginFrac
        val tileMaxY = (y + 1) / n + marginFrac
        return hasAnyPointInWorldRect(
            snapshot = snapshot,
            queryMinX = tileMinX,
            queryMaxX = tileMaxX,
            queryMinY = tileMinY,
            queryMaxY = tileMaxY,
            maxScanPoints = maxScanPoints
        )
    }

    internal fun hasAnyPointForTileGrid(
        minTx: Int,
        maxTx: Int,
        minTy: Int,
        maxTy: Int,
        zoom: Int,
        maxScanPoints: Int = 512
    ): Boolean {
        val snapshot = projectedPoints
        if (snapshot.isEmpty() || zoom < MIN_TILE_ZOOM || zoom > MAX_TILE_ZOOM) {
            return false
        }
        if (minTx > maxTx || minTy > maxTy) return false
        val nInt = 1 shl zoom
        if (maxTy < 0 || minTy >= nInt) return false
        val clampedMinTy = minTy.coerceIn(0, nInt - 1)
        val clampedMaxTy = maxTy.coerceIn(0, nInt - 1)
        val n = nInt.toDouble()
        val radiusPx = resolveKernelRadiusPx(zoom)
        val marginFrac = computeTileQueryMarginFraction(radiusPx, zoom)
        val spanX = maxTx.toLong() - minTx.toLong() + 1L
        val gridMinX: Double
        val gridMaxX: Double
        if (spanX >= nInt.toLong()) {
            gridMinX = -marginFrac
            gridMaxX = 1.0 + marginFrac
        } else {
            val wrappedMinTx = ((minTx % nInt) + nInt) % nInt
            val unwrappedMaxTx = wrappedMinTx + spanX.toInt() - 1
            gridMinX = wrappedMinTx / n - marginFrac
            gridMaxX = (unwrappedMaxTx + 1) / n + marginFrac
        }
        val gridMinY = clampedMinTy / n - marginFrac
        val gridMaxY = (clampedMaxTy + 1) / n + marginFrac
        return hasAnyPointInWorldRect(
            snapshot = snapshot,
            queryMinX = gridMinX,
            queryMaxX = gridMaxX,
            queryMinY = gridMinY,
            queryMaxY = gridMaxY,
            maxScanPoints = maxScanPoints
        )
    }

    private fun hasAnyPointInWorldRect(
        snapshot: ProjectedHeatPointsSoA,
        queryMinX: Double,
        queryMaxX: Double,
        queryMinY: Double,
        queryMaxY: Double,
        maxScanPoints: Int
    ): Boolean {
        var scanned = scanWorldXBandForPoint(
            snapshot = snapshot,
            rangeMinX = queryMinX,
            rangeMaxX = queryMaxX,
            wxShift = 0.0,
            queryMinX = queryMinX,
            queryMaxX = queryMaxX,
            queryMinY = queryMinY,
            queryMaxY = queryMaxY,
            initialScanned = 0,
            maxScanPoints = maxScanPoints
        )
        if (scanned < 0) return true
        val coversFullWorldX = queryMinX <= 0.0 && queryMaxX >= 1.0
        if (!coversFullWorldX) {
            if (queryMinX < 0.0) {
                scanned = scanWorldXBandForPoint(
                    snapshot = snapshot,
                    rangeMinX = 1.0 + queryMinX,
                    rangeMaxX = 1.0,
                    wxShift = -1.0,
                    queryMinX = queryMinX,
                    queryMaxX = queryMaxX,
                    queryMinY = queryMinY,
                    queryMaxY = queryMaxY,
                    initialScanned = scanned,
                    maxScanPoints = maxScanPoints
                )
                if (scanned < 0) return true
            }
            if (queryMaxX > 1.0) {
                scanned = scanWorldXBandForPoint(
                    snapshot = snapshot,
                    rangeMinX = 0.0,
                    rangeMaxX = queryMaxX - 1.0,
                    wxShift = 1.0,
                    queryMinX = queryMinX,
                    queryMaxX = queryMaxX,
                    queryMinY = queryMinY,
                    queryMaxY = queryMaxY,
                    initialScanned = scanned,
                    maxScanPoints = maxScanPoints
                )
                if (scanned < 0) return true
            }
        }
        return false
    }

    private fun scanWorldXBandForPoint(
        snapshot: ProjectedHeatPointsSoA,
        rangeMinX: Double,
        rangeMaxX: Double,
        wxShift: Double,
        queryMinX: Double,
        queryMaxX: Double,
        queryMinY: Double,
        queryMaxY: Double,
        initialScanned: Int,
        maxScanPoints: Int
    ): Int {
        if (rangeMinX > rangeMaxX) return initialScanned
        val clampedMinX = rangeMinX.coerceIn(0.0, 1.0)
        val clampedMaxX = rangeMaxX.coerceIn(0.0, 1.0)
        if (clampedMinX > clampedMaxX) return initialScanned
        val wxArr = snapshot.wx
        val wyArr = snapshot.wy
        val size = wxArr.size
        var scanned = initialScanned
        var idx = lowerBoundX(wxArr, clampedMinX)
        while (idx < size) {
            val ptWx = wxArr[idx]
            if (ptWx > clampedMaxX) break
            scanned++
            if (scanned > maxScanPoints) {
                return -1
            }
            val shiftedWx = ptWx + wxShift
            val ptWy = wyArr[idx]
            if (
                shiftedWx >= queryMinX &&
                shiftedWx <= queryMaxX &&
                ptWy >= queryMinY &&
                ptWy <= queryMaxY
            ) {
                return -1
            }
            idx++
        }
        return scanned
    }

    /**
     * Direct ARGB-8888 bitmap path for [HeatmapOsmdroidOverlay], bypassing PNG compression/decompression
     * during real-time OpenMaps pan and zoom gestures.
     */
    fun getTileBitmap(x: Int, y: Int, zoom: Int): Bitmap? {
        return rasterizeTileBitmap(x, y, zoom)
    }

    fun getTile(x: Int, y: Int, zoom: Int): HeatmapTileData? {
        val activeBuffers = scratchLocal.get()!!
        val bitmap = rasterizeTileBitmap(x, y, zoom, activeBuffers) ?: return NO_TILE
        val pngBytes = try {
            val stream = activeBuffers.stream
            stream.reset()
            bitmap.compress(Bitmap.CompressFormat.PNG, 90, stream)
            stream.toByteArray()
        } finally {
            bitmap.recycle()
        }
        return HeatmapTileData(TILE_SIZE, TILE_SIZE, pngBytes)
    }

    private fun rasterizeTileBitmap(
        x: Int,
        y: Int,
        zoom: Int,
        providedBuffers: TileScratchBuffers? = null
    ): Bitmap? {
        val snapshot = projectedPoints
        if (snapshot.isEmpty() || zoom < MIN_TILE_ZOOM || zoom > MAX_TILE_ZOOM) {
            return null
        }

        val nInt = 1 shl zoom
        if (y < 0 || y >= nInt) return null
        val wrappedX = ((x % nInt) + nInt) % nInt
        val n = nInt.toDouble()
        val worldPixelSpan = n * TILE_SIZE.toDouble()
        val tileOriginPxX = wrappedX.toLong() * TILE_SIZE.toLong()
        val tileOriginPxY = y.toLong() * TILE_SIZE.toLong()

        val radiusPx = resolveKernelRadiusPx(zoom)
        val densityScale = resolveZoomDensityScale(zoom)
        val alphaScale = resolveZoomAlphaScale(zoom)
        val kernel = KERNELS_BY_RADIUS_ARRAY.getOrNull(radiusPx) ?: KERNELS_BY_RADIUS.getValue(radiusPx)
        val rowHalfChords = KERNEL_ROW_HALF_CHORD_BY_RADIUS.getOrNull(radiusPx)
            ?: buildRowHalfChordsForRadius(radiusPx)
        val diameter = radiusPx * 2 + 1
        val marginFrac = computeTileQueryMarginFraction(radiusPx, zoom)

        val tileMinX = wrappedX / n - marginFrac
        val tileMaxX = (wrappedX + 1) / n + marginFrac
        val tileMinY = y / n - marginFrac
        val tileMaxY = (y + 1) / n + marginFrac

        val activeBuffers = providedBuffers ?: scratchLocal.get()!!
        activeBuffers.dirtyMinX = TILE_SIZE
        activeBuffers.dirtyMaxX = -1
        activeBuffers.dirtyMinY = TILE_SIZE
        activeBuffers.dirtyMaxY = -1

        try {
            // Primary padded tile query slice (2.0x active max kernel radius)
            splatWorldXRange(
                snapshot = snapshot,
                rangeMinX = tileMinX,
                rangeMaxX = tileMaxX,
                wxShift = 0.0,
                tileMinY = tileMinY,
                tileMaxY = tileMaxY,
                worldPixelSpan = worldPixelSpan,
                tileOriginPxX = tileOriginPxX,
                tileOriginPxY = tileOriginPxY,
                radiusPx = radiusPx,
                diameter = diameter,
                kernel = kernel,
                rowHalfChords = rowHalfChords,
                buffers = activeBuffers
            )
            // Antimeridian bleed across west/east world edges
            if (tileMinX < 0.0) {
                splatWorldXRange(
                    snapshot = snapshot,
                    rangeMinX = 1.0 + tileMinX,
                    rangeMaxX = 1.0,
                    wxShift = -1.0,
                    tileMinY = tileMinY,
                    tileMaxY = tileMaxY,
                    worldPixelSpan = worldPixelSpan,
                    tileOriginPxX = tileOriginPxX,
                    tileOriginPxY = tileOriginPxY,
                    radiusPx = radiusPx,
                    diameter = diameter,
                    kernel = kernel,
                    rowHalfChords = rowHalfChords,
                    buffers = activeBuffers
                )
            }
            if (tileMaxX > 1.0) {
                splatWorldXRange(
                    snapshot = snapshot,
                    rangeMinX = 0.0,
                    rangeMaxX = tileMaxX - 1.0,
                    wxShift = 1.0,
                    tileMinY = tileMinY,
                    tileMaxY = tileMaxY,
                    worldPixelSpan = worldPixelSpan,
                    tileOriginPxX = tileOriginPxX,
                    tileOriginPxY = tileOriginPxY,
                    radiusPx = radiusPx,
                    diameter = diameter,
                    kernel = kernel,
                    rowHalfChords = rowHalfChords,
                    buffers = activeBuffers
                )
            }

            val dirtyMinX = activeBuffers.dirtyMinX
            val dirtyMaxX = activeBuffers.dirtyMaxX
            val dirtyMinY = activeBuffers.dirtyMinY
            val dirtyMaxY = activeBuffers.dirtyMaxY
            if (dirtyMaxX < dirtyMinX || dirtyMaxY < dirtyMinY) {
                return null
            }

            val grid = activeBuffers.grid
            val pixels = activeBuffers.pixels
            val rawLutMax = RAW_LUT_SIZE - 1
            val lut = if (colorScheme == HeatmapColorScheme.SABRE_TRAP) {
                SABRE_RAW_DENSITY_COLOR_LUT
            } else {
                RAW_DENSITY_COLOR_LUT
            }
            val rescaleAlpha = alphaScale < 0.999f

            var anyVisiblePixel = false
            for (py in dirtyMinY..dirtyMaxY) {
                val rowOffset = py * TILE_SIZE
                for (px in dirtyMinX..dirtyMaxX) {
                    val scaledRaw = grid[rowOffset + px] * densityScale
                    if (scaledRaw > 0.04f) {
                        val lutIdx = (scaledRaw * RAW_TO_LUT_SCALE).toInt().coerceIn(0, rawLutMax)
                        val baseColor = lut[lutIdx]
                        if (baseColor != Color.TRANSPARENT) {
                            val finalColor = if (rescaleAlpha) {
                                val baseA = (baseColor ushr 24) and 0xFF
                                val scaledA = (baseA * alphaScale).roundToInt().coerceIn(0, 224)
                                (scaledA shl 24) or (baseColor and 0x00FFFFFF)
                            } else {
                                baseColor
                            }
                            pixels[rowOffset + px] = finalColor
                            anyVisiblePixel = true
                        }
                    }
                }
            }

            if (!anyVisiblePixel) {
                return null
            }

            val win = computeDirtyPixelTransferWindow(
                dirtyMinX = dirtyMinX,
                dirtyMaxX = dirtyMaxX,
                dirtyMinY = dirtyMinY,
                dirtyMaxY = dirtyMaxY,
                stride = TILE_SIZE
            )
            if (win.width <= 0 || win.height <= 0) {
                return null
            }
            val bitmap = Bitmap.createBitmap(TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
            bitmap.setPixels(pixels, win.offset, TILE_SIZE, dirtyMinX, dirtyMinY, win.width, win.height)
            return bitmap
        } finally {
            activeBuffers.resetDirtyState()
        }
    }

    private fun splatWorldXRange(
        snapshot: ProjectedHeatPointsSoA,
        rangeMinX: Double,
        rangeMaxX: Double,
        wxShift: Double,
        tileMinY: Double,
        tileMaxY: Double,
        worldPixelSpan: Double,
        tileOriginPxX: Long,
        tileOriginPxY: Long,
        radiusPx: Int,
        diameter: Int,
        kernel: FloatArray,
        rowHalfChords: IntArray,
        buffers: TileScratchBuffers
    ) {
        if (rangeMinX > rangeMaxX) return
        val clampedMinX = rangeMinX.coerceIn(0.0, 1.0)
        val clampedMaxX = rangeMaxX.coerceIn(0.0, 1.0)
        if (clampedMinX > clampedMaxX) return
        val wxArr = snapshot.wx
        val size = wxArr.size
        val startIdx = lowerBoundX(wxArr, clampedMinX)
        if (startIdx >= size || wxArr[startIdx] > clampedMaxX) return

        val wyArr = snapshot.wy
        val weightArr = snapshot.weight
        val localGrid = buffers.grid
        var dirtyMinX = buffers.dirtyMinX
        var dirtyMaxX = buffers.dirtyMaxX
        var dirtyMinY = buffers.dirtyMinY
        var dirtyMaxY = buffers.dirtyMaxY

        var i = startIdx
        while (i < size) {
            val ptWx = wxArr[i]
            if (ptWx > clampedMaxX) break
            val ptWy = wyArr[i]
            val weight = weightArr[i]
            i++
            if (ptWy < tileMinY || ptWy > tileMaxY) continue

            // Global integer pixel coordinates guarantee mathematically identical kernel
            // placement across adjacent tiles (zero ±1px seam drift on tile borders).
            val globalPxX = kotlin.math.round((ptWx + wxShift) * worldPixelSpan).toLong()
            val globalPxY = kotlin.math.round(ptWy * worldPixelSpan).toLong()
            val cx = (globalPxX - tileOriginPxX).toInt()
            val cy = (globalPxY - tileOriginPxY).toInt()

            val xStart = max(0, cx - radiusPx)
            val xEnd = min(TILE_SIZE - 1, cx + radiusPx)
            val yStart = max(0, cy - radiusPx)
            val yEnd = min(TILE_SIZE - 1, cy + radiusPx)
            if (xStart > xEnd || yStart > yEnd) continue

            if (xStart < dirtyMinX) dirtyMinX = xStart
            if (xEnd > dirtyMaxX) dirtyMaxX = xEnd
            if (yStart < dirtyMinY) dirtyMinY = yStart
            if (yEnd > dirtyMaxY) dirtyMaxY = yEnd

            for (py in yStart..yEnd) {
                val kernelRowIdx = py - cy + radiusPx
                val chord = rowHalfChords[kernelRowIdx]
                val rowXStart = max(0, cx - chord)
                val rowXEnd = min(TILE_SIZE - 1, cx + chord)
                if (rowXStart > rowXEnd) continue
                val gridRow = py * TILE_SIZE
                val kRow = kernelRowIdx * diameter - cx + radiusPx
                for (px in rowXStart..rowXEnd) {
                    val kVal = kernel[kRow + px]
                    if (kVal > 0f) {
                        localGrid[gridRow + px] += weight * kVal
                    }
                }
            }
        }

        buffers.dirtyMinX = dirtyMinX
        buffers.dirtyMaxX = dirtyMaxX
        buffers.dirtyMinY = dirtyMinY
        buffers.dirtyMaxY = dirtyMaxY
    }
}

/**
 * Custom hardware-friendly [Overlay] rendering in-memory heatmap ARGB tiles directly onto an
 * osmdroid [MapView] canvas with LRU bitmap caching, adaptive zoom step-down (never blanking
 * above 48 tiles during >33 mph auto-zoom or rotated heading-up viewports), lifecycle-safe
 * coroutine scope recovery across surface redraws, and throttled movement refreshes.
 */
class HeatmapOsmdroidOverlay(
    private val tileProvider: RadarHeatmapTileProvider,
    val layerId: String = LAYER_ID_RADAR_RF
) : Overlay() {

    companion object {
        const val LAYER_ID_RADAR_RF = "radar_rf_heatmap_layer"
        const val LAYER_ID_SABRE_TRAP = "sabre_trap_heatmap_layer"
        const val MAX_TILES_PER_FRAME = 96
        const val VIEWPORT_REFRESH_THROTTLE_MS = 350L
        /** Dimmed opacity (~28% = 71/255) during Android Auto route-selection overview. */
        const val ROUTE_OVERVIEW_DIMMED_ALPHA: Int = 71
        private const val MAX_PARENT_FALLBACK_ZOOM_DELTA = 3
        private const val TRANSITION_ZOOM_JUMP_THRESHOLD = 2

        internal data class TileGridBounds(
            val zoom: Int,
            val minTx: Int,
            val maxTx: Int,
            val minTy: Int,
            val maxTy: Int
        ) {
            val tileCount: Int get() = (maxTx - minTx + 1).coerceAtLeast(0) * (maxTy - minTy + 1).coerceAtLeast(0)
        }

        /**
         * Resolves a bounded tile grid for any zoom level and viewport without ever aborting blank.
         * When a rotated heading-up or zoomed-out highway (>33 mph) viewport spans more than
         * [MAX_TILES_PER_FRAME] tiles at the raw zoom, steps `tileZoom` down until bounded.
         */
        internal fun resolveEffectiveTileGrid(rawZoom: Double, bbox: BoundingBox): TileGridBounds {
            var zoom = rawZoom.roundToInt().coerceIn(0, 22)
            while (true) {
                val n = 1 shl zoom
                val west = bbox.lonWest.coerceIn(-180.0, 180.0)
                val east = bbox.lonEast.coerceIn(-180.0, 180.0)
                val minTx: Int
                val maxTx: Int
                if (west <= east) {
                    minTx = floor(((west + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
                    maxTx = floor(((east + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
                } else {
                    // Viewport crosses antimeridian; draw full horizontal span at reduced zoom
                    minTx = 0
                    maxTx = n - 1
                }
                val minTy = latToTileYStatic(bbox.latNorth, n)
                val maxTy = latToTileYStatic(bbox.latSouth, n)
                val count = (maxTx - minTx + 1).coerceAtLeast(0) * (maxTy - minTy + 1).coerceAtLeast(0)
                if (count <= MAX_TILES_PER_FRAME || zoom == 0) {
                    return TileGridBounds(
                        zoom = zoom,
                        minTx = minTx,
                        maxTx = maxTx,
                        minTy = minTy,
                        maxTy = maxTy
                    )
                }
                zoom--
            }
        }

        private fun latToTileYStatic(latDeg: Double, n: Int): Int {
            val safeLat = latDeg.coerceIn(-85.0511, 85.0511)
            val latRad = Math.toRadians(safeLat)
            val raw = floor((1.0 - ln(kotlin.math.tan(latRad) + 1.0 / kotlin.math.cos(latRad)) / PI) / 2.0 * n).toInt()
            return raw.coerceIn(0, n - 1)
        }
    }

    private class MutableTileGridBounds {
        var zoom: Int = 0
        var minTx: Int = 0
        var maxTx: Int = 0
        var minTy: Int = 0
        var maxTy: Int = 0
    }

    private val scopeLock = Any()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val tileRasterDispatcher = Dispatchers.Default.limitedParallelism(2)
    private val tileRenderExceptionHandler = CoroutineExceptionHandler { _, _ -> }
    @Volatile
    private var renderParentJob: CompletableJob = SupervisorJob()
    @Volatile
    private var generationJob: CompletableJob = SupervisorJob(renderParentJob)
    @Volatile
    private var renderScope: CoroutineScope =
        CoroutineScope(generationJob + tileRasterDispatcher + tileRenderExceptionHandler)
    internal val activeGenerationJob: Job
        get() = generationJob
    private val generation = AtomicInteger(0)
    private val lastObservedProviderGeneration = AtomicInteger(tileProvider.cacheGeneration)
    private val bitmapCache = LruCache<Long, Bitmap>(RadarHeatmapTileProvider.TILE_BITMAP_CACHE_CAPACITY)
    private val emptyKeys = Collections.synchronizedSet(HashSet<Long>())
    private val inFlightKeys = Collections.synchronizedSet(HashSet<Long>())
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 255 }
    private val effectiveDrawPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 255 }
    @Volatile
    private var routeOverviewDimmed: Boolean = false
    @Volatile
    private var isOverlayDetached: Boolean = false
    private val nwPoint = android.graphics.Point()
    private val sePoint = android.graphics.Point()
    private val nwGeo = GeoPoint(0.0, 0.0)
    private val seGeo = GeoPoint(0.0, 0.0)
    private val srcRect = Rect()
    private val destRect = Rect()
    private val gridBoundsScratch = MutableTileGridBounds()
    @Volatile
    private var lastThrottleRefreshAtMs: Long = Long.MIN_VALUE
    @Volatile
    private var lastDrawnZoom: Int = -1
    private var memoGridProviderGen: Int = Int.MIN_VALUE
    private var memoGridZoom: Int = Int.MIN_VALUE
    private var memoGridMinTx: Int = Int.MIN_VALUE
    private var memoGridMaxTx: Int = Int.MIN_VALUE
    private var memoGridMinTy: Int = Int.MIN_VALUE
    private var memoGridMaxTy: Int = Int.MIN_VALUE
    private var memoGridHasAnyPoint: Boolean = true

    private fun packTileKey(gen: Int, providerGen: Int, zoom: Int, tx: Int, ty: Int): Long {
        val genBits = (((gen.toLong() and 0x7FL) shl 8) or (providerGen.toLong() and 0xFFL)) shl 49
        val zoomBits = (zoom.toLong() and 0x1FL) shl 44
        val txBits = (tx.toLong() and 0x3F_FFFFL) shl 22
        val tyBits = ty.toLong() and 0x3F_FFFFL
        return genBits or zoomBits or txBits or tyBits
    }

    private fun resolveEffectiveTileGridInto(rawZoom: Double, bbox: BoundingBox, out: MutableTileGridBounds) {
        var zoom = rawZoom.roundToInt().coerceIn(0, 22)
        while (true) {
            val n = 1 shl zoom
            val west = bbox.lonWest.coerceIn(-180.0, 180.0)
            val east = bbox.lonEast.coerceIn(-180.0, 180.0)
            val minTx: Int
            val maxTx: Int
            if (west <= east) {
                minTx = floor(((west + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
                maxTx = floor(((east + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
            } else {
                minTx = 0
                maxTx = n - 1
            }
            val minTy = latToTileYStatic(bbox.latNorth, n)
            val maxTy = latToTileYStatic(bbox.latSouth, n)
            val count = (maxTx - minTx + 1).coerceAtLeast(0) * (maxTy - minTy + 1).coerceAtLeast(0)
            if (count <= MAX_TILES_PER_FRAME || zoom == 0) {
                out.zoom = zoom
                out.minTx = minTx
                out.maxTx = maxTx
                out.minTy = minTy
                out.maxTy = maxTy
                return
            }
            zoom--
        }
    }

    private fun rotateGenerationScopeLocked(): CoroutineScope {
        generationJob.cancelChildren()
        generationJob.cancel()
        val parent = if (renderParentJob.isActive) {
            renderParentJob
        } else {
            SupervisorJob().also { renderParentJob = it }
        }
        val nextGenJob = SupervisorJob(parent)
        generationJob = nextGenJob
        return CoroutineScope(nextGenJob + tileRasterDispatcher + tileRenderExceptionHandler)
            .also { renderScope = it }
    }

    internal fun ensureRenderScope(): CoroutineScope {
        val current = renderScope
        if (current.isActive) return current
        return synchronized(scopeLock) {
            val recheck = renderScope
            if (recheck.isActive) {
                recheck
            } else {
                rotateGenerationScopeLocked()
            }
        }
    }

    fun hasDataset(): Boolean = tileProvider.hasData()

    val isRouteOverviewDimmed: Boolean
        get() = routeOverviewDimmed

    /**
     * Returns the effective canvas draw alpha (`0..255`), pinning to [ROUTE_OVERVIEW_DIMMED_ALPHA]
     * (~28%) while route-selection overview is active and immediately restoring normal Active-Nav /
     * Free-Drive opacity ([bitmapPaint.alpha]) otherwise.
     */
    fun currentEffectiveDrawAlpha(): Int {
        return if (routeOverviewDimmed) {
            ROUTE_OVERVIEW_DIMMED_ALPHA
        } else {
            bitmapPaint.alpha.coerceIn(0, 255)
        }
    }

    /**
     * Toggles ~28% route-selection dimming without evicting cached tiles or fighting external
     * Active-Nav / Free-Drive [bitmapPaint] alpha updates. Returns `true` when state changed.
     */
    fun setRouteOverviewDimmed(dimmed: Boolean, mapView: MapView? = null): Boolean {
        if (routeOverviewDimmed == dimmed) return false
        routeOverviewDimmed = dimmed
        mapView?.postInvalidate()
        return true
    }

    private fun addEmptyTileKey(key: Long) {
        synchronized(emptyKeys) {
            if (emptyKeys.size >= RadarHeatmapTileProvider.EMPTY_TILE_KEYS_MAX_CAPACITY) {
                emptyKeys.clear()
            }
            emptyKeys.add(key)
        }
    }

    private fun resetMemoizedGridCheck() {
        memoGridProviderGen = Int.MIN_VALUE
        memoGridZoom = Int.MIN_VALUE
        memoGridMinTx = Int.MIN_VALUE
        memoGridMaxTx = Int.MIN_VALUE
        memoGridMinTy = Int.MIN_VALUE
        memoGridMaxTy = Int.MIN_VALUE
        memoGridHasAnyPoint = true
    }

    /**
     * Synchronizes this overlay's in-memory tile cache with [RadarHeatmapTileProvider.cacheGeneration]
     * so any dataset commit or filter update automatically evicts all visible and neighboring tiles.
     */
    internal fun syncProviderGenerationIfChanged(
        mapView: MapView?,
        postRedraw: Boolean = true
    ): Boolean {
        val providerGen = tileProvider.cacheGeneration
        val prev = lastObservedProviderGeneration.getAndSet(providerGen)
        if (prev != providerGen) {
            invalidateTilesInternal(mapView, postRedraw = postRedraw)
            return true
        }
        return false
    }

    fun invalidateTiles(mapView: MapView?) {
        invalidateTilesInternal(mapView, postRedraw = true)
    }

    private fun invalidateTilesInternal(mapView: MapView?, postRedraw: Boolean) {
        lastObservedProviderGeneration.set(tileProvider.cacheGeneration)
        synchronized(scopeLock) {
            generation.incrementAndGet()
            rotateGenerationScopeLocked()
            bitmapCache.evictAll()
            emptyKeys.clear()
            inFlightKeys.clear()
        }
        lastThrottleRefreshAtMs = Long.MIN_VALUE
        lastDrawnZoom = -1
        resetMemoizedGridCheck()
        if (postRedraw) {
            mapView?.postInvalidate()
        }
    }

    /**
     * Bumps the underlying provider cache generation and flushes all visible and neighboring
     * cached tiles so abrupt destination-zoom and recenter camera transitions re-rasterize
     * seamlessly with full `2.0x` kernel neighbor margin padding.
     */
    fun invalidateForViewportTransition(mapView: MapView?) {
        tileProvider.bumpCacheGeneration()
        invalidateTiles(mapView)
    }

    /**
     * Throttles (never debounces or cancels) heatmap viewport/location redraws during continuous
     * GPS movement so tile rasterization continues smoothly while moving without resetting timers.
     */
    fun notifyViewportOrLocationMoved(
        mapView: MapView?,
        nowMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        if (!isEnabled || !tileProvider.hasData()) return false
        if (syncProviderGenerationIfChanged(mapView)) {
            lastThrottleRefreshAtMs = nowMs
            return true
        }
        val prev = lastThrottleRefreshAtMs
        if (prev != Long.MIN_VALUE && nowMs - prev in 0 until VIEWPORT_REFRESH_THROTTLE_MS) {
            return false
        }
        lastThrottleRefreshAtMs = nowMs
        mapView?.postInvalidate()
        return true
    }

    override fun onDetach(mapView: MapView?) {
        synchronized(scopeLock) {
            isOverlayDetached = true
            generation.incrementAndGet()
            generationJob.cancelChildren()
            generationJob.cancel()
            renderParentJob.cancelChildren()
            renderParentJob.cancel()
            renderScope.cancel()
            bitmapCache.evictAll()
            emptyKeys.clear()
            inFlightKeys.clear()
        }
        lastDrawnZoom = -1
        resetMemoizedGridCheck()
        super.onDetach(mapView)
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || !isEnabled || !tileProvider.hasData()) return
        if (isOverlayDetached) {
            synchronized(scopeLock) {
                isOverlayDetached = false
            }
        }
        // Always flush stale visible + neighbor tiles if tileProvider committed a new generation
        syncProviderGenerationIfChanged(mapView, postRedraw = false)
        val bbox = mapView.boundingBox ?: return
        resolveEffectiveTileGridInto(mapView.zoomLevelDouble, bbox, gridBoundsScratch)
        val zoom = gridBoundsScratch.zoom
        val prevZoom = lastDrawnZoom
        if (prevZoom >= 0 && abs(zoom - prevZoom) >= TRANSITION_ZOOM_JUMP_THRESHOLD) {
            // Abrupt multi-level zoom jump (e.g., Route Overview -> active street zoom): clear
            // stale zoomed-out tiles locally one-shot without bumping shared provider generation.
            invalidateTilesInternal(mapView, postRedraw = false)
        }
        lastDrawnZoom = zoom
        val activeScope = ensureRenderScope()
        val minTx = gridBoundsScratch.minTx
        val maxTx = gridBoundsScratch.maxTx
        val minTy = gridBoundsScratch.minTy
        val maxTy = gridBoundsScratch.maxTy
        if (minTx > maxTx || minTy > maxTy) return
        val providerGen = tileProvider.cacheGeneration
        val gridHasAnyPoint = if (
            providerGen == memoGridProviderGen &&
            zoom == memoGridZoom &&
            minTx == memoGridMinTx &&
            maxTx == memoGridMaxTx &&
            minTy == memoGridMinTy &&
            maxTy == memoGridMaxTy
        ) {
            memoGridHasAnyPoint
        } else {
            val computed = tileProvider.hasAnyPointForTileGrid(
                minTx = minTx,
                maxTx = maxTx,
                minTy = minTy,
                maxTy = maxTy,
                zoom = zoom
            )
            memoGridProviderGen = providerGen
            memoGridZoom = zoom
            memoGridMinTx = minTx
            memoGridMaxTx = maxTx
            memoGridMinTy = minTy
            memoGridMaxTy = maxTy
            memoGridHasAnyPoint = computed
            computed
        }
        if (!gridHasAnyPoint) return

        val n = 1 shl zoom
        val gen = generation.get()
        val projection = mapView.projection
        val drawAlpha = currentEffectiveDrawAlpha()
        if (effectiveDrawPaint.alpha != drawAlpha) {
            effectiveDrawPaint.alpha = drawAlpha
        }

        var latN = tileYToLat(minTy, n)
        for (ty in minTy..maxTy) {
            val latS = tileYToLat(ty + 1, n)
            for (tx in minTx..maxTx) {
                val key = packTileKey(gen, providerGen, zoom, tx, ty)
                val cached = bitmapCache.get(key)
                if (cached != null && !cached.isRecycled) {
                    drawTileBitmap(canvas, projection, cached, null, latN, latS, tx, n)
                } else if (!emptyKeys.contains(key)) {
                    if (!tileProvider.hasAnyPointForTile(tx, ty, zoom)) {
                        addEmptyTileKey(key)
                    } else {
                        // Draw scaled parent tile from the SAME generation ONLY while exact zoom tile
                        // is still pending (never over a tile already confirmed empty at this zoom).
                        val drewParentFallback = drawParentFallbackIfCached(
                            canvas, projection, gen, providerGen, zoom, tx, ty, latN, latS, n
                        )

                        if (inFlightKeys.add(key)) {
                            activeScope.launch {
                                try {
                                    if (
                                        !RadarHeatmapTileProvider.shouldCommitWorkerTile(
                                            isCoroutineActive = isActive,
                                            isOverlayDetached = isOverlayDetached,
                                            workerGen = gen,
                                            currentOverlayGen = generation.get(),
                                            workerProviderGen = providerGen,
                                            currentProviderGen = tileProvider.cacheGeneration
                                        )
                                    ) {
                                        return@launch
                                    }
                                    val (outcome, bmp) = RadarHeatmapTileProvider.runTileRenderSafely {
                                        tileProvider.getTileBitmap(tx, ty, zoom)
                                    }
                                    var shouldPostInvalidate = false
                                    synchronized(scopeLock) {
                                        val canCommit = RadarHeatmapTileProvider.shouldCommitWorkerTile(
                                            isCoroutineActive = isActive,
                                            isOverlayDetached = isOverlayDetached,
                                            workerGen = gen,
                                            currentOverlayGen = generation.get(),
                                            workerProviderGen = providerGen,
                                            currentProviderGen = tileProvider.cacheGeneration
                                        )
                                        if (!canCommit) {
                                            bmp?.recycle()
                                        } else {
                                            when (outcome) {
                                                RadarHeatmapTileProvider.Companion.TileRenderOutcome.RENDERED -> {
                                                    if (bmp != null) {
                                                        bitmapCache.put(key, bmp)
                                                        shouldPostInvalidate = true
                                                    }
                                                }
                                                RadarHeatmapTileProvider.Companion.TileRenderOutcome.EMPTY -> {
                                                    addEmptyTileKey(key)
                                                    if (drewParentFallback) {
                                                        shouldPostInvalidate = true
                                                    }
                                                }
                                                RadarHeatmapTileProvider.Companion.TileRenderOutcome.FAILED_TRANSIENT -> {
                                                    bmp?.recycle()
                                                }
                                            }
                                        }
                                    }
                                    if (shouldPostInvalidate) {
                                        mapView.postInvalidate()
                                    }
                                } finally {
                                    inFlightKeys.remove(key)
                                }
                            }
                        }
                    }
                }
            }
            latN = latS
        }
    }

    private fun drawParentFallbackIfCached(
        canvas: Canvas,
        projection: org.osmdroid.views.Projection,
        gen: Int,
        providerGen: Int,
        zoom: Int,
        tx: Int,
        ty: Int,
        latN: Double,
        latS: Double,
        n: Int
    ): Boolean {
        for (delta in 1..MAX_PARENT_FALLBACK_ZOOM_DELTA) {
            val parentZoom = zoom - delta
            if (parentZoom < 0) break
            val ptx = tx shr delta
            val pty = ty shr delta
            val parentBmp = bitmapCache.get(packTileKey(gen, providerGen, parentZoom, ptx, pty)) ?: continue
            if (parentBmp.isRecycled) continue
            val subDiv = 1 shl delta
            val subW = parentBmp.width / subDiv
            val subH = parentBmp.height / subDiv
            if (subW <= 0 || subH <= 0) continue
            val subX = (tx and (subDiv - 1)) * subW
            val subY = (ty and (subDiv - 1)) * subH
            srcRect.set(subX, subY, subX + subW, subY + subH)
            drawTileBitmap(canvas, projection, parentBmp, srcRect, latN, latS, tx, n)
            return true
        }
        return false
    }

    private fun drawTileBitmap(
        canvas: Canvas,
        projection: org.osmdroid.views.Projection,
        bitmap: Bitmap,
        sourceRect: Rect?,
        latN: Double,
        latS: Double,
        tx: Int,
        n: Int
    ) {
        val lonW = tileXToLon(tx, n)
        val lonE = tileXToLon(tx + 1, n)
        nwGeo.setCoords(latN, lonW)
        seGeo.setCoords(latS, lonE)
        projection.toPixels(nwGeo, nwPoint)
        projection.toPixels(seGeo, sePoint)
        destRect.set(
            min(nwPoint.x, sePoint.x),
            min(nwPoint.y, sePoint.y),
            max(nwPoint.x, sePoint.x),
            max(nwPoint.y, sePoint.y)
        )
        if (!destRect.isEmpty) {
            canvas.drawBitmap(bitmap, sourceRect, destRect, effectiveDrawPaint)
        }
    }

    private fun tileXToLon(x: Int, n: Int): Double = (x.toDouble() / n.toDouble()) * 360.0 - 180.0

    private fun tileYToLat(y: Int, n: Int): Double {
        val rad = atan(sinh(PI * (1.0 - 2.0 * y.toDouble() / n.toDouble())))
        return Math.toDegrees(rad)
    }
}
