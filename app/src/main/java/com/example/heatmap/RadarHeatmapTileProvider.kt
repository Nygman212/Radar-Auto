package com.example.heatmap

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import com.example.state.AlertEncounter
import com.example.state.SabreHistoricalAlert
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import java.io.ByteArrayOutputStream
import java.util.Arrays
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh

data class HeatmapTileData(
    val width: Int,
    val height: Int,
    val data: ByteArray
)

enum class HeatmapColorScheme {
    RADAR_RF,
    SABRE_TRAP
}

/**
 * High-performance OpenMaps/osmdroid Gaussian density heatmap renderer generating
 * 256x256 PNG/ARGB tiles in memory without any external API keys or disk storage permissions.
 *
 * Optimizations:
 * 1. Encounters / historical SABRE alerts are pre-projected to Web Mercator world fractions
 *    and sorted by `wx` once per dataset update, allowing `O(log N + K)` binary-search spatial slicing.
 * 2. Symmetric 2D Gaussian kernels are precomputed per discrete tile zoom radius (18, 24, 30 px).
 * 3. Direct 1024-entry raw-density-to-ARGB LUT eliminates inner-loop `exp()`/`pow()`.
 * 4. [ThreadLocal] scratch buffers reuse `FloatArray`, `IntArray`, and [ByteArrayOutputStream].
 */
class RadarHeatmapTileProvider(
    initialEncounters: List<AlertEncounter> = emptyList(),
    private val colorScheme: HeatmapColorScheme = HeatmapColorScheme.RADAR_RF
) {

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
        val NO_TILE: HeatmapTileData? = null
        private const val TILE_SIZE = 256
        private const val TILE_PIXEL_COUNT = TILE_SIZE * TILE_SIZE
        private const val COLOR_LUT_SIZE = 512
        private const val RAW_LUT_SIZE = 1024
        private const val MAX_TRACKED_RAW_DENSITY = 5.0f
        private const val RAW_TO_LUT_SCALE = (RAW_LUT_SIZE - 1).toFloat() / MAX_TRACKED_RAW_DENSITY
        private const val REFERENCE_PEAK_DENSITY = 2.8f

        private val DISCRETE_RADII = intArrayOf(18, 24, 30)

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

        fun latLngToWorldFraction(lat: Double, lng: Double): Pair<Double, Double> {
            val safeLat = if (lat.isFinite()) lat.coerceIn(-85.0511, 85.0511) else 0.0
            val safeLng = if (lng.isFinite()) lng.coerceIn(-180.0, 180.0) else 0.0
            val siny = sin(Math.toRadians(safeLat)).coerceIn(-0.9999, 0.9999)
            val x = (0.5 + safeLng / 360.0).coerceIn(0.0, 1.0)
            val y = (0.5 - ln((1.0 + siny) / (1.0 - siny)) / (4.0 * PI)).coerceIn(0.0, 1.0)
            return x to y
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

        private fun computeSabreTrapColor(t: Float): Int {
            if (t < 0.04f) return Color.TRANSPARENT
            val alpha = (t.pow(0.65f) * 218f).toInt().coerceIn(0, 228)
            return when {
                t < 0.35f -> {
                    val local = t / 0.35f
                    Color.argb(
                        alpha,
                        (115 + 65 * local).toInt().coerceIn(0, 255),
                        (80 * (1f - local)).toInt().coerceIn(0, 255),
                        255
                    )
                }
                t < 0.70f -> {
                    val local = (t - 0.35f) / 0.35f
                    Color.argb(
                        alpha,
                        255,
                        (90 + 115 * local).toInt().coerceIn(0, 255),
                        (210 * (1f - local)).toInt().coerceIn(0, 255)
                    )
                }
                else -> {
                    val local = (t - 0.70f) / 0.30f
                    Color.argb(
                        alpha,
                        255,
                        (195 * (1f - local)).toInt().coerceIn(0, 255),
                        (140 * local).toInt().coerceIn(0, 255)
                    )
                }
            }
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
                hash = 31 * hash + a.lastSeenMs.hashCode()
            }
            return hash
        }

        private fun projectSabreAndSort(alerts: List<SabreHistoricalAlert>): Array<ProjectedHeatPoint> {
            if (alerts.isEmpty()) return emptyArray()
            val projected = ArrayList<ProjectedHeatPoint>(alerts.size)
            for (i in alerts.indices) {
                val alert = alerts[i]
                if (!alert.lat.isFinite() || !alert.lng.isFinite() ||
                    alert.lat !in -90.0..90.0 || alert.lng !in -180.0..180.0
                ) {
                    continue
                }
                val (wx, wy) = latLngToWorldFraction(alert.lat, alert.lng)
                val weight = (alert.threatWeight.toFloat() / 3.5f).coerceIn(0.30f, 1.85f)
                projected.add(ProjectedHeatPoint(wx = wx, wy = wy, weight = weight))
            }
            projected.sortBy { it.wx }
            return projected.toTypedArray()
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
                hash = 31 * hash + e.tags.hashCode()
            }
            return hash
        }

        /**
         * Computes a normalized unique-session weight pinned at the encounter's peak-signal GPS.
         * Explicitly independent of [AlertEncounter.durationMs] and [AlertEncounter.telemetryTickCount]
         * so dwelling at a traffic light never inflates heatmap intensity over a fast drive-by.
         */
        internal fun sessionWeightFor(enc: AlertEncounter): Float {
            if (enc.isBsmFlagged || enc.isMovingFollowSource) return 0f
            val bandBase = when (enc.band) {
                com.example.state.RadarBand.LASER -> 1.25f
                com.example.state.RadarBand.KA -> 1.15f
                com.example.state.RadarBand.MRCD, com.example.state.RadarBand.POP -> 1.00f
                com.example.state.RadarBand.K -> 0.80f
                com.example.state.RadarBand.X, com.example.state.RadarBand.UNKNOWN -> 0.65f
            }
            val peakBonus = ((enc.peakStrengthTen.coerceIn(1, 10) - 3).coerceAtLeast(0)) * 0.03f
            val threatBonus = (if (enc.isInstantOn) 0.10f else 0f) + (if (enc.sabreCorroborated) 0.10f else 0f)
            return (bandBase + peakBonus + threatBonus).coerceIn(0.55f, 1.45f)
        }

        private fun projectAndSort(encounters: List<AlertEncounter>): Array<ProjectedHeatPoint> {
            if (encounters.isEmpty()) return emptyArray()
            val seenIds = HashSet<String>(encounters.size)
            val projected = ArrayList<ProjectedHeatPoint>(encounters.size)
            for (i in encounters.indices) {
                val enc = encounters[i]
                if (!seenIds.add(enc.id)) continue
                if (enc.isBsmFlagged || enc.isMovingFollowSource) continue
                if (!enc.lat.isFinite() || !enc.lng.isFinite() ||
                    enc.lat !in -90.0..90.0 || enc.lng !in -180.0..180.0
                ) {
                    continue
                }
                val (wx, wy) = latLngToWorldFraction(enc.lat, enc.lng)
                projected.add(ProjectedHeatPoint(wx = wx, wy = wy, weight = sessionWeightFor(enc)))
            }
            projected.sortBy { it.wx }
            return projected.toTypedArray()
        }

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

    fun updateSabreAlerts(updated: List<SabreHistoricalAlert>): Boolean {
        val newSig = computeSabreSignature(updated)
        if (newSig == lastDatasetSignature && updated.size == lastInputCount) {
            return false
        }
        projectedPoints = projectSabreAndSort(updated)
        lastDatasetSignature = newSig
        lastInputCount = updated.size
        return true
    }

    /**
     * Direct ARGB-8888 bitmap path for [HeatmapOsmdroidOverlay], bypassing PNG compression/decompression
     * during real-time OpenMaps pan and zoom gestures.
     */
    fun getTileBitmap(x: Int, y: Int, zoom: Int): Bitmap? {
        return rasterizeTileBitmap(x, y, zoom)
    }

    fun getTile(x: Int, y: Int, zoom: Int): HeatmapTileData? {
        val bitmap = rasterizeTileBitmap(x, y, zoom) ?: return NO_TILE
        val activeBuffers = scratchLocal.get()!!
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

    private fun rasterizeTileBitmap(x: Int, y: Int, zoom: Int): Bitmap? {
        val snapshot = projectedPoints
        if (snapshot.isEmpty() || zoom < 3 || zoom > 20) {
            return null
        }

        val nInt = 1 shl zoom
        if (y < 0 || y >= nInt) return null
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
            return null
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

        val activeBuffers = buffers ?: return null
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

        try {
            for (py in dirtyMinY..dirtyMaxY) {
                val rowOffset = py * TILE_SIZE
                for (px in dirtyMinX..dirtyMaxX) {
                    val raw = grid[rowOffset + px]
                    if (raw > 0.04f) {
                        val lutIdx = (raw * RAW_TO_LUT_SCALE).toInt().coerceIn(0, rawLutMax)
                        pixels[rowOffset + px] = lut[lutIdx]
                    }
                }
            }

            val bitmap = Bitmap.createBitmap(TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
            bitmap.setPixels(pixels, 0, TILE_SIZE, 0, 0, TILE_SIZE, TILE_SIZE)
            return bitmap
        } finally {
            activeBuffers.resetDirtyRegion(dirtyMinX, dirtyMaxX, dirtyMinY, dirtyMaxY)
        }
    }
}

/**
 * Custom hardware-friendly [Overlay] rendering in-memory heatmap PNG tiles directly onto an
 * osmdroid [MapView] canvas with LRU bitmap caching and background rasterization.
 */
class HeatmapOsmdroidOverlay(
    private val tileProvider: RadarHeatmapTileProvider
) : Overlay() {

    private val renderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val generation = AtomicInteger(0)
    private val bitmapCache = LruCache<String, Bitmap>(64)
    private val emptyKeys = Collections.synchronizedSet(HashSet<String>())
    private val inFlightKeys = Collections.synchronizedSet(HashSet<String>())
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val nwPoint = android.graphics.Point()
    private val sePoint = android.graphics.Point()
    private val destRect = Rect()

    fun invalidateTiles(mapView: MapView?) {
        generation.incrementAndGet()
        bitmapCache.evictAll()
        emptyKeys.clear()
        inFlightKeys.clear()
        mapView?.postInvalidate()
    }

    override fun onDetach(mapView: MapView?) {
        bitmapCache.evictAll()
        emptyKeys.clear()
        inFlightKeys.clear()
        renderScope.cancel()
        super.onDetach(mapView)
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || !isEnabled) return
        val zoom = mapView.zoomLevelDouble.roundToInt().coerceIn(3, 19)
        val n = 1 shl zoom
        val bbox = mapView.boundingBox ?: return
        val minTx = floor(((bbox.lonWest + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
        val maxTx = floor(((bbox.lonEast + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
        val minTy = latToTileY(bbox.latNorth, zoom, n)
        val maxTy = latToTileY(bbox.latSouth, zoom, n)

        // Guard against extreme low-zoom tile explosion
        if ((maxTx - minTx + 1) * (maxTy - minTy + 1) > 48) return

        val gen = generation.get()
        val projection = mapView.projection

        for (ty in minTy..maxTy) {
            val latN = tileYToLat(ty, n)
            val latS = tileYToLat(ty + 1, n)
            for (tx in minTx..maxTx) {
                val key = "$gen:$zoom:$tx:$ty"
                val cached = bitmapCache.get(key)
                if (cached != null) {
                    val lonW = tileXToLon(tx, n)
                    val lonE = tileXToLon(tx + 1, n)
                    projection.toPixels(GeoPoint(latN, lonW), nwPoint)
                    projection.toPixels(GeoPoint(latS, lonE), sePoint)
                    destRect.set(
                        min(nwPoint.x, sePoint.x),
                        min(nwPoint.y, sePoint.y),
                        max(nwPoint.x, sePoint.x),
                        max(nwPoint.y, sePoint.y)
                    )
                    if (!destRect.isEmpty) {
                        canvas.drawBitmap(cached, null, destRect, bitmapPaint)
                    }
                } else if (!emptyKeys.contains(key) && inFlightKeys.add(key)) {
                    renderScope.launch {
                        try {
                            val bmp = tileProvider.getTileBitmap(tx, ty, zoom)
                            if (gen != generation.get()) {
                                bmp?.recycle()
                                return@launch
                            }
                            if (bmp == null) {
                                emptyKeys.add(key)
                            } else {
                                bitmapCache.put(key, bmp)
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

    private fun latToTileY(latDeg: Double, zoom: Int, n: Int): Int {
        val safeLat = latDeg.coerceIn(-85.0511, 85.0511)
        val latRad = Math.toRadians(safeLat)
        val raw = floor((1.0 - ln(kotlin.math.tan(latRad) + 1.0 / kotlin.math.cos(latRad)) / PI) / 2.0 * n).toInt()
        return raw.coerceIn(0, n - 1)
    }

    private fun tileXToLon(x: Int, n: Int): Double = (x.toDouble() / n.toDouble()) * 360.0 - 180.0

    private fun tileYToLat(y: Int, n: Int): Double {
        val rad = atan(sinh(PI * (1.0 - 2.0 * y.toDouble() / n.toDouble())))
        return Math.toDegrees(rad)
    }
}
