package com.example.heatmap

import android.graphics.Bitmap
import android.graphics.Color
import com.example.state.AlertEncounter
import com.google.android.gms.maps.model.Tile
import com.google.android.gms.maps.model.TileProvider
import java.io.ByteArrayOutputStream
import java.util.Arrays
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * High-performance Google Maps SDK [TileProvider] rendering weighted Gaussian
 * radar-alert density heat maps onto 256x256 PNG tiles for `GoogleMap.addTileOverlay`.
 *
 * Optimizations:
 * 1. Encounters are pre-projected to Web Mercator world fractions and sorted by `wx`
 *    once per dataset update, allowing `O(log N + K)` binary-search spatial slicing
 *    instead of scanning every historical hit on every tile request.
 * 2. Symmetric 2D Gaussian kernels are precomputed per discrete tile zoom radius
 *    (18, 24, 30 px), eliminating inner-loop `exp()` calls during rasterization.
 * 3. A 512-entry ARGB thermal gradient LUT eliminates `Float.pow` & color branching
 *    across tile pixels, and dirty-bounding-box tracking limits colorization & clearing
 *    strictly to touched pixels.
 * 4. [ThreadLocal] scratch buffers reuse `FloatArray`, `IntArray`, and
 *    [ByteArrayOutputStream] safely across Google Maps tile worker threads.
 */
class RadarHeatmapTileProvider(
    initialEncounters: List<AlertEncounter> = emptyList()
) : TileProvider {

    private data class ProjectedHeatPoint(
        val wx: Double,
        val wy: Double,
        val weight: Float
    )

    private class TileScratchBuffers {
        val grid = FloatArray(TILE_PIXEL_COUNT)
        val pixels = IntArray(TILE_PIXEL_COUNT)
        val stream = ByteArrayOutputStream(8_192)

        fun resetDirtyRegion(minX: Int, maxX: Int, minY: Int, maxY: Int) {
            for (py in minY..maxY) {
                val rowStart = py * TILE_SIZE
                Arrays.fill(grid, rowStart + minX, rowStart + maxX + 1, 0f)
                Arrays.fill(pixels, rowStart + minX, rowStart + maxX + 1, Color.TRANSPARENT)
            }
        }
    }

    @Volatile
    private var projectedPoints: Array<ProjectedHeatPoint> = projectAndSort(initialEncounters)

    @Volatile
    private var lastDatasetSignature: Int = computeSignature(initialEncounters)

    @Volatile
    private var lastInputCount: Int = initialEncounters.size

    companion object {
        private const val TILE_SIZE = 256
        private const val TILE_PIXEL_COUNT = TILE_SIZE * TILE_SIZE
        private const val COLOR_LUT_SIZE = 512
        private const val RAW_LUT_SIZE = 1024
        private const val MAX_TRACKED_RAW_DENSITY = 5.0f
        private const val RAW_TO_LUT_SCALE = (RAW_LUT_SIZE - 1).toFloat() / MAX_TRACKED_RAW_DENSITY
        private const val REFERENCE_PEAK_DENSITY = 2.8f

        private val DISCRETE_RADII = intArrayOf(18, 24, 30)

        /**
         * Precomputed 2D Gaussian weight kernels keyed by radius (18, 24, 30 px).
         * Row-major array of side length `(2 * radius + 1)`.
         */
        private val KERNELS_BY_RADIUS: Map<Int, FloatArray> = DISCRETE_RADII.associateWith { radius ->
            val diameter = radius * 2 + 1
            val kernel = FloatArray(diameter * diameter)
            val radiusSq = radius * radius
            val sigma = radius * 0.42f
            val invTwoSigmaSq = 1f / (2f * sigma * sigma)
            for (dy in -radius..radius) {
                val dySq = dy * dy
                val kRow = (dy + radius) * diameter
                for (dx in -radius..radius) {
                    val dSq = dx * dx + dySq
                    if (dSq <= radiusSq) {
                        kernel[kRow + (dx + radius)] = exp((-dSq * invTwoSigmaSq).toDouble()).toFloat()
                    }
                }
            }
            kernel
        }

        /**
         * Precomputed 512-entry ARGB thermal palette LUT (Cyan -> Amber -> Crimson).
         */
        private val COLOR_LUT: IntArray = IntArray(COLOR_LUT_SIZE) { idx ->
            val t = idx.toFloat() / (COLOR_LUT_SIZE - 1).toFloat()
            computeGradientColor(t)
        }

        /**
         * Direct 1024-entry raw-density-to-ARGB LUT combining `normalizeDensity` and
         * `COLOR_LUT` so the hot tile pixel loop avoids all `exp()` and `pow()` calls.
         */
        private val RAW_DENSITY_COLOR_LUT: IntArray = IntArray(RAW_LUT_SIZE) { idx ->
            val raw = (idx.toFloat() / (RAW_LUT_SIZE - 1).toFloat()) * MAX_TRACKED_RAW_DENSITY
            if (raw <= 0.04f) {
                Color.TRANSPARENT
            } else {
                colorizeIntensity(normalizeDensity(raw))
            }
        }

        private val scratchLocal = ThreadLocal.withInitial { TileScratchBuffers() }

        fun latLngToWorldFraction(lat: Double, lng: Double): Pair<Double, Double> {
            val safeLat = if (lat.isFinite()) lat.coerceIn(-85.0511, 85.0511) else 0.0
            val safeLng = if (lng.isFinite()) lng.coerceIn(-180.0, 180.0) else 0.0
            val siny = sin(Math.toRadians(safeLat)).coerceIn(-0.9999, 0.9999)
            val x = (0.5 + safeLng / 360.0).coerceIn(0.0, 1.0)
            val y = (0.5 - ln((1.0 + siny) / (1.0 - siny)) / (4.0 * PI)).coerceIn(0.0, 1.0)
            return x to y
        }

        /**
         * Maps raw accumulated Gaussian density into normalized `[0f, 1f]` intensity
         * with smooth saturation so repeated multi-hit trap spots escalate clearly
         * into crimson while isolated low-weight alerts remain translucent cyan/amber.
         */
        fun normalizeDensity(rawDensity: Float): Float {
            if (rawDensity <= 0f) return 0f
            val linear = rawDensity / REFERENCE_PEAK_DENSITY
            // Smooth rational-like rolloff keeps 1 hit around 0.25..0.45 and stacked hits 0.75..1.0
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

        private fun computeGradientColor(t: Float): Int {
            if (t < 0.04f) return Color.TRANSPARENT
            val alpha = (t.pow(0.68f) * 212f).toInt().coerceIn(0, 224)
            return when {
                t < 0.33f -> {
                    val local = t / 0.33f
                    Color.argb(alpha, 0, (185 + 45 * local).toInt().coerceIn(0, 255), 255)
                }
                t < 0.66f -> {
                    val local = (t - 0.33f) / 0.33f
                    Color.argb(
                        alpha,
                        (252 * local).toInt().coerceIn(0, 255),
                        220,
                        (255 * (1f - local)).toInt().coerceIn(0, 255)
                    )
                }
                else -> {
                    val local = (t - 0.66f) / 0.34f
                    Color.argb(
                        alpha,
                        255,
                        (182 * (1f - local)).toInt().coerceIn(0, 255),
                        (76 * local).toInt().coerceIn(0, 255)
                    )
                }
            }
        }

        private fun computeSignature(encounters: List<AlertEncounter>): Int {
            var hash = encounters.size
            for (i in encounters.indices) {
                val e = encounters[i]
                hash = 31 * hash + e.id.hashCode()
                hash = 31 * hash + e.lat.toBits().hashCode()
                hash = 31 * hash + e.lng.toBits().hashCode()
                hash = 31 * hash + e.peakBars
                hash = 31 * hash + e.band.ordinal
                hash = 31 * hash + if (e.isInstantOn) 1 else 0
                hash = 31 * hash + if (e.sabreCorroborated) 1 else 0
                hash = 31 * hash + e.tags.hashCode()
            }
            return hash
        }

        private fun projectAndSort(encounters: List<AlertEncounter>): Array<ProjectedHeatPoint> {
            if (encounters.isEmpty()) return emptyArray()
            val projected = ArrayList<ProjectedHeatPoint>(encounters.size)
            for (i in encounters.indices) {
                val enc = encounters[i]
                if (!enc.lat.isFinite() || !enc.lng.isFinite() ||
                    enc.lat !in -90.0..90.0 || enc.lng !in -180.0..180.0
                ) {
                    continue
                }
                val (wx, wy) = latLngToWorldFraction(enc.lat, enc.lng)
                val weight = (enc.threatWeight.toFloat() / 3.5f).coerceIn(0.28f, 1.65f)
                projected.add(ProjectedHeatPoint(wx = wx, wy = wy, weight = weight))
            }
            projected.sortBy { it.wx }
            return projected.toTypedArray()
        }

        /**
         * Binary search for the first point index whose `wx >= targetX`.
         */
        private fun lowerBoundX(points: Array<ProjectedHeatPoint>, targetX: Double): Int {
            var lo = 0
            var hi = points.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (points[mid].wx < targetX) {
                    lo = mid + 1
                } else {
                    hi = mid
                }
            }
            return lo
        }
    }

    /**
     * Updates the projected encounter point cloud. Returns `true` if the dataset
     * actually changed (indicating tile caches should be invalidated).
     */
    fun updateEncounters(updated: List<AlertEncounter>): Boolean {
        val newSig = computeSignature(updated)
        if (newSig == lastDatasetSignature && updated.size == lastInputCount) {
            return false
        }
        projectedPoints = projectAndSort(updated)
        lastDatasetSignature = newSig
        lastInputCount = updated.size
        return true
    }

    override fun getTile(x: Int, y: Int, zoom: Int): Tile {
        val snapshot = projectedPoints
        if (snapshot.isEmpty() || zoom < 3 || zoom > 20) {
            return TileProvider.NO_TILE
        }

        val nInt = 1 shl zoom
        if (y < 0 || y >= nInt) return TileProvider.NO_TILE
        val wrappedX = ((x % nInt) + nInt) % nInt
        val n = nInt.toDouble()

        val radiusPx = when {
            zoom <= 8 -> 18
            zoom <= 12 -> 24
            else -> 30
        }
        val kernel = KERNELS_BY_RADIUS.getValue(radiusPx)
        val diameter = radiusPx * 2 + 1
        val marginFrac = (radiusPx.toDouble() / TILE_SIZE.toDouble()) / n
        val tileMinX = wrappedX / n - marginFrac
        val tileMaxX = (wrappedX + 1) / n + marginFrac
        val tileMinY = y / n - marginFrac
        val tileMaxY = (y + 1) / n + marginFrac

        val startIdx = lowerBoundX(snapshot, tileMinX)
        if (startIdx >= snapshot.size || snapshot[startIdx].wx > tileMaxX) {
            return TileProvider.NO_TILE
        }

        var buffers: TileScratchBuffers? = null
        var dirtyMinX = TILE_SIZE
        var dirtyMaxX = -1
        var dirtyMinY = TILE_SIZE
        var dirtyMaxY = -1

        var i = startIdx
        while (i < snapshot.size) {
            val pt = snapshot[i]
            if (pt.wx > tileMaxX) break
            i++
            if (pt.wy < tileMinY || pt.wy > tileMaxY) continue

            val activeBuffers = buffers ?: scratchLocal.get()!!.also { buffers = it }
            val localGrid = activeBuffers.grid
            val cx = ((pt.wx * n - wrappedX) * TILE_SIZE).roundToInt()
            val cy = ((pt.wy * n - y) * TILE_SIZE).roundToInt()
            val weight = pt.weight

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
                val gridRow = py * TILE_SIZE
                val kRow = (py - cy + radiusPx) * diameter - cx + radiusPx
                for (px in xStart..xEnd) {
                    val kVal = kernel[kRow + px]
                    if (kVal > 0f) {
                        localGrid[gridRow + px] += weight * kVal
                    }
                }
            }
        }

        val activeBuffers = buffers ?: return TileProvider.NO_TILE
        if (dirtyMaxX < dirtyMinX || dirtyMaxY < dirtyMinY) {
            return TileProvider.NO_TILE
        }

        val grid = activeBuffers.grid
        val pixels = activeBuffers.pixels
        val rawLutMax = RAW_LUT_SIZE - 1

        try {
            for (py in dirtyMinY..dirtyMaxY) {
                val rowOffset = py * TILE_SIZE
                for (px in dirtyMinX..dirtyMaxX) {
                    val raw = grid[rowOffset + px]
                    if (raw > 0.04f) {
                        val lutIdx = (raw * RAW_TO_LUT_SCALE).toInt().coerceIn(0, rawLutMax)
                        pixels[rowOffset + px] = RAW_DENSITY_COLOR_LUT[lutIdx]
                    }
                }
            }

            val bitmap = Bitmap.createBitmap(TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
            val pngBytes = try {
                bitmap.setPixels(pixels, 0, TILE_SIZE, 0, 0, TILE_SIZE, TILE_SIZE)
                val stream = activeBuffers.stream
                stream.reset()
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, stream)
                stream.toByteArray()
            } finally {
                bitmap.recycle()
            }
            return Tile(TILE_SIZE, TILE_SIZE, pngBytes)
        } finally {
            activeBuffers.resetDirtyRegion(dirtyMinX, dirtyMaxX, dirtyMinY, dirtyMaxY)
        }
    }
}
