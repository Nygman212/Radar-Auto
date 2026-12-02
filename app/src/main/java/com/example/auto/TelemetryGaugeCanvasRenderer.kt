package com.example.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetryRenderDataHub
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared hardware-accelerated, zero-allocation telemetry instrument renderer powering BOTH
 * Android Auto ([AutoTelemetryGaugeView]) and Phone Cockpit ([com.example.phone.PhoneTelemetryGaugeCanvasView]).
 *
 * Key performance guarantees:
 * 1. **Offscreen Static Bitmap Caching**: Static circular G-force reference rings, crosshairs,
 *    and scale markings (plus static altimeter grid/axis lines) are rendered once into offscreen
 *    [Bitmap]s on size/DPI/theme/scale-tier changes, blitted via `canvas.drawBitmap()`, and
 *    recycled cleanly on resize or release.
 * 2. **Zero-Allocation Dynamic Draw Loop**: All [Paint], [Path], [RectF], and primitive scratch
 *    arrays are pre-allocated at construction so 60 fps comet tail, peak-hold marker, G-dot,
 *    and dynamic elevation curve rendering allocate zero heap objects per frame.
 */
class TelemetryGaugeCanvasRenderer(
    private var density: Float,
    private var densityDpi: Int
) {

    // Cached offscreen static bitmaps & cache keys
    private var gDialBitmap: Bitmap? = null
    private var gDialCacheW: Int = -1
    private var gDialCacheH: Int = -1
    private var gDialCacheDpi: Int = -1
    private var gDialCacheNight: Boolean = true
    private var gDialCacheScaleMax: Float = -1f
    internal var gDialRebuildCount: Int = 0
        private set

    private var altGridBitmap: Bitmap? = null
    private var altGridCacheW: Int = -1
    private var altGridCacheH: Int = -1
    private var altGridCacheDpi: Int = -1
    private var altGridCacheNight: Boolean = true
    internal var altGridRebuildCount: Int = 0
        private set

    internal fun hasLiveGDialBitmap(): Boolean = gDialBitmap?.let { !it.isRecycled } == true
    internal fun hasLiveAltGridBitmap(): Boolean = altGridBitmap?.let { !it.isRecycled } == true
    internal fun currentGDialBitmap(): Bitmap? = gDialBitmap
    internal fun currentAltGridBitmap(): Bitmap? = altGridBitmap

    fun updateDisplayMetrics(newDensity: Float, newDensityDpi: Int) {
        if (newDensity == density && newDensityDpi == densityDpi) return
        density = newDensity.coerceAtLeast(0.75f)
        densityDpi = newDensityDpi
        staticGridDashPaint.pathEffect = DashPathEffect(floatArrayOf(3f * density, 3f * density), 0f)
    }

    // Pre-allocated Paints (zero allocations in draw loop)
    private val bitmapBlitPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val staticFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val staticRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val staticAxisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val staticGridDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(3f * density, 3f * density), 0f)
    }
    private val staticLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val cometLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val cometDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val peakMarkerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val elevLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val elevFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val elevDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val elevEmptyLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    // Pre-allocated geometry & primitive scratch buffers (zero per-frame heap churn)
    private val tempRect = RectF()
    private val elevLinePath = Path()
    private val elevFillPath = Path()
    private val trailLatBuf = FloatArray(256)
    private val trailLongBuf = FloatArray(256)
    private val trailAgeBuf = FloatArray(256)
    private val elevPointsBuf = FloatArray(96)

    // Pre-allocated offscreen canvas reused when rebuilding cached static bitmaps
    private val offscreenCanvas = Canvas()

    /**
     * Renders the circular G-Force dial (cached static rings/crosshairs + zero-alloc dynamic
     * fading comet tail, 4-way peak-hold markers, and live moving G-dot) inside `[left, top, right, bottom]`.
     */
    fun drawGForceDial(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        state: TelemetryGaugeState,
        isNight: Boolean,
        nowMs: Long
    ) {
        val wPx = width.roundToInt().coerceAtLeast(1)
        val hPx = height.roundToInt().coerceAtLeast(1)
        val bucket = state.activeBucket
        val hasLiveHubSample = TelemetryRenderDataHub.lastGUpdateMs > 0L
        val rawLat = if (hasLiveHubSample) TelemetryRenderDataHub.liveLatG else state.currentLateralG.toFloat()
        val rawLong = if (hasLiveHubSample) TelemetryRenderDataHub.liveLongG else state.currentLongitudinalG.toFloat()
        val rawCombined = if (hasLiveHubSample) TelemetryRenderDataHub.liveCombinedG else state.currentCombinedG.toFloat()
        val liveLat = TelemetryRenderDataHub.sanitizeAxisG(rawLat)
        val liveLong = TelemetryRenderDataHub.sanitizeAxisG(rawLong)
        val liveCombined = TelemetryRenderDataHub.sanitizeCombinedG(
            liveLat,
            liveLong,
            rawCombined
        )
        val scaleMaxG = TelemetryRenderDataHub.resolveAutoScaleMaxG(liveCombined, bucket)

        // 1. Blit pre-rendered static dial bitmap (rebuilt strictly on size/DPI/theme/scale change)
        val staticBmp = ensureGDialStaticBitmap(wPx, hPx, isNight, scaleMaxG)
        if (staticBmp != null && !staticBmp.isRecycled) {
            canvas.drawBitmap(staticBmp, left, top, bitmapBlitPaint)
        }

        val cx = left + width * 0.5f
        val cy = top + height * 0.5f
        val radius = (min(width, height) * 0.5f - 2.5f * density).coerceAtLeast(8f * density)
        val invScale = 1f / scaleMaxG

        val accentR = if (isNight) 56 else 2
        val accentG = if (isNight) 189 else 132
        val accentB = if (isNight) 248 else 199

        // 2. Draw fading comet tail from zero-alloc circular buffer (configurable 0.0s .. 5.0s)
        val tailWindowMs = (state.cometTailSeconds * 1000f).roundToInt().toLong()
        if (tailWindowMs > 0L) {
            val count = TelemetryRenderDataHub.cometTrail.copyVisibleInto(
                outLatG = trailLatBuf,
                outLongG = trailLongBuf,
                outAgeFraction = trailAgeBuf,
                nowMs = nowMs,
                windowMs = tailWindowMs
            )
            if (count >= 2) {
                var prevX = mapGX(cx, radius, TelemetryRenderDataHub.sanitizeAxisG(trailLatBuf[0]), TelemetryRenderDataHub.sanitizeAxisG(trailLongBuf[0]), invScale)
                var prevY = mapGY(cy, radius, TelemetryRenderDataHub.sanitizeAxisG(trailLatBuf[0]), TelemetryRenderDataHub.sanitizeAxisG(trailLongBuf[0]), invScale)
                for (i in 1 until count) {
                    val curX = mapGX(cx, radius, TelemetryRenderDataHub.sanitizeAxisG(trailLatBuf[i]), TelemetryRenderDataHub.sanitizeAxisG(trailLongBuf[i]), invScale)
                    val curY = mapGY(cy, radius, TelemetryRenderDataHub.sanitizeAxisG(trailLatBuf[i]), TelemetryRenderDataHub.sanitizeAxisG(trailLongBuf[i]), invScale)
                    val freshness = (1f - trailAgeBuf[i]).coerceIn(0f, 1f)
                    val decay = freshness.toDouble().pow(1.55).toFloat()
                    val alpha = (decay * 205f).roundToInt().coerceIn(0, 220)
                    if (alpha > 4) {
                        cometLinePaint.color = Color.argb(alpha, accentR, accentG, accentB)
                        cometLinePaint.strokeWidth = (1.0f + 2.4f * freshness) * density
                        canvas.drawLine(prevX, prevY, curX, curY, cometLinePaint)
                    }
                    prevX = curX
                    prevY = curY
                }
            } else if (count == 1) {
                val freshness = (1f - trailAgeBuf[0]).coerceIn(0f, 1f)
                val alpha = (freshness * 160f).roundToInt().coerceIn(0, 180)
                if (alpha > 4) {
                    val px = mapGX(cx, radius, TelemetryRenderDataHub.sanitizeAxisG(trailLatBuf[0]), TelemetryRenderDataHub.sanitizeAxisG(trailLongBuf[0]), invScale)
                    val py = mapGY(cy, radius, TelemetryRenderDataHub.sanitizeAxisG(trailLatBuf[0]), TelemetryRenderDataHub.sanitizeAxisG(trailLongBuf[0]), invScale)
                    cometDotPaint.color = Color.argb(alpha, accentR, accentG, accentB)
                    canvas.drawCircle(px, py, 2.0f * density, cometDotPaint)
                }
            }
        }

        // 3. Draw 4-way directional peak-hold markers for the active L / 1 / 2 bucket
        drawPeakHoldTicks(canvas, cx, cy, radius, invScale, bucket)

        // 4. Draw live moving G-dot (halo + bright core)
        val dotX = mapGX(cx, radius, liveLat, liveLong, invScale)
        val dotY = mapGY(cy, radius, liveLat, liveLong, invScale)
        val isHighG = liveCombined >= 0.65f
        val dotColor = if (isHighG) {
            Color.rgb(255, 82, 82)
        } else {
            Color.rgb(accentR, accentG, accentB)
        }
        dotHaloPaint.color = Color.argb(
            if (isNight) 96 else 72,
            Color.red(dotColor),
            Color.green(dotColor),
            Color.blue(dotColor)
        )
        val coreR = (if (radius < 22f * density) 2.6f else 3.4f) * density
        canvas.drawCircle(dotX, dotY, coreR * 1.95f, dotHaloPaint)
        dotCorePaint.color = dotColor
        canvas.drawCircle(dotX, dotY, coreR, dotCorePaint)
        dotCorePaint.color = Color.WHITE
        canvas.drawCircle(dotX, dotY, coreR * 0.42f, dotCorePaint)
    }

    private fun drawPeakHoldTicks(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        invScale: Float,
        bucket: TelemetryGaugeBucket
    ) {
        val tickHalf = (if (radius < 22f * density) 2.5f else 3.5f) * density
        peakMarkerPaint.strokeWidth = 1.8f * density
        val maxPlausible = TelemetryRenderDataHub.MAX_PLAUSIBLE_VEHICLE_G.toDouble()

        // Left peak (-X)
        if (bucket.peakLeftG in 0.05..maxPlausible) {
            val frac = (bucket.peakLeftG.toFloat() * invScale).coerceIn(0f, 1f)
            val x = cx - frac * radius
            peakMarkerPaint.color = peakColorFor(bucket.peakLeftG)
            canvas.drawLine(x, cy - tickHalf, x, cy + tickHalf, peakMarkerPaint)
        }
        // Right peak (+X)
        if (bucket.peakRightG in 0.05..maxPlausible) {
            val frac = (bucket.peakRightG.toFloat() * invScale).coerceIn(0f, 1f)
            val x = cx + frac * radius
            peakMarkerPaint.color = peakColorFor(bucket.peakRightG)
            canvas.drawLine(x, cy - tickHalf, x, cy + tickHalf, peakMarkerPaint)
        }
        // Acceleration peak (forward/up -> -Y on screen)
        if (bucket.peakAccelG in 0.05..maxPlausible) {
            val frac = (bucket.peakAccelG.toFloat() * invScale).coerceIn(0f, 1f)
            val y = cy - frac * radius
            peakMarkerPaint.color = peakColorFor(bucket.peakAccelG)
            canvas.drawLine(cx - tickHalf, y, cx + tickHalf, y, peakMarkerPaint)
        }
        // Braking peak (rear/down -> +Y on screen)
        if (bucket.peakBrakeG in 0.05..maxPlausible) {
            val frac = (bucket.peakBrakeG.toFloat() * invScale).coerceIn(0f, 1f)
            val y = cy + frac * radius
            peakMarkerPaint.color = peakColorFor(bucket.peakBrakeG)
            canvas.drawLine(cx - tickHalf, y, cx + tickHalf, y, peakMarkerPaint)
        }
    }

    private fun peakColorFor(g: Double): Int = when {
        g >= 0.80 -> Color.rgb(239, 68, 68)
        g >= 0.45 -> Color.rgb(245, 158, 11)
        else -> Color.rgb(16, 185, 129)
    }

    private fun mapGX(cx: Float, radius: Float, latG: Float, longG: Float, invScale: Float): Float {
        var nx = latG * invScale
        val ny = -longG * invScale
        val mag = sqrt(nx * nx + ny * ny)
        if (mag > 1f) {
            nx /= mag
        }
        return cx + nx * radius
    }

    private fun mapGY(cy: Float, radius: Float, latG: Float, longG: Float, invScale: Float): Float {
        val nx = latG * invScale
        var ny = -longG * invScale
        val mag = sqrt(nx * nx + ny * ny)
        if (mag > 1f) {
            ny /= mag
        }
        return cy + ny * radius
    }

    /**
     * Renders the dynamically scaling elevation line graph inside `[left, top, width, height]`:
     * - Blits cached static grid/axis bitmap
     * - Holds off plotting until `< 15m` GPS accuracy lock (`ALT --`)
     * - Compresses horizontally across the full plot width as trip duration grows
     * - Enforces the confirmed minimum vertical floor (`100 ft` Imperial / `30 m` Metric)
     */
    fun drawAltimeterGraph(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        state: TelemetryGaugeState,
        useMetricUnits: Boolean,
        isNight: Boolean
    ) {
        val wPx = width.roundToInt().coerceAtLeast(1)
        val hPx = height.roundToInt().coerceAtLeast(1)

        // 1. Blit pre-rendered static grid/axis bitmap
        val staticBmp = ensureAltGridStaticBitmap(wPx, hPx, isNight)
        if (staticBmp != null && !staticBmp.isRecycled) {
            canvas.drawBitmap(staticBmp, left, top, bitmapBlitPaint)
        }

        val isWidePlot = width >= 110f * density
        val padX = (if (isWidePlot) 5f else 4f) * density
        val padY = (if (height < 32f * density) 3f else 4f) * density
        val plotL = left + padX
        val plotR = left + width - padX
        val plotT = top + padY
        val plotB = top + height - padY
        val plotW = (plotR - plotL).coerceAtLeast(4f * density)
        val plotH = (plotB - plotT).coerceAtLeast(4f * density)

        val lineColor = if (isNight) Color.rgb(16, 185, 129) else Color.rgb(5, 150, 105)
        val fillColor = if (isNight) Color.argb(62, 16, 185, 129) else Color.argb(46, 5, 150, 105)

        // Cold-start gate: hold off plotting until horizontal GPS accuracy settles < 15m
        if (!state.isAltitudeLocked || state.currentAltitudeMeters == null) {
            elevEmptyLabelPaint.color = if (isNight) Color.rgb(148, 163, 184) else Color.rgb(100, 116, 139)
            elevEmptyLabelPaint.textSize = (if (height < 26f * density) 7f else 8.2f) * density
            canvas.drawText(
                "GPS <15m",
                left + width * 0.5f,
                top + height * 0.62f,
                elevEmptyLabelPaint
            )
            return
        }

        val count = TelemetryRenderDataHub
            .elevationBufferFor(state.tripMode)
            .copyInto(elevPointsBuf)

        if (count == 0) {
            // Draw single locked baseline dot at center until second sample arrives
            val midY = plotT + plotH * 0.5f
            elevLinePaint.color = lineColor
            elevLinePaint.strokeWidth = (if (isWidePlot) 2.0f else 1.6f) * density
            canvas.drawLine(plotL, midY, plotR, midY, elevLinePaint)
            elevDotPaint.color = lineColor
            canvas.drawCircle(plotR, midY, 2.4f * density, elevDotPaint)
            return
        }

        // Compute dynamic vertical range with minimum floor (100 ft Imperial / 30 m Metric)
        var minM = elevPointsBuf[0]
        var maxM = elevPointsBuf[0]
        for (i in 1 until count) {
            val v = elevPointsBuf[i]
            if (v < minM) minM = v
            if (v > maxM) maxM = v
        }
        val minFloorMeters = if (useMetricUnits) {
            TelemetryGaugeState.ALTIMETER_MIN_SPAN_METERS.toFloat()
        } else {
            (TelemetryGaugeState.ALTIMETER_MIN_SPAN_FEET / TelemetryGaugeState.METERS_TO_FEET).toFloat()
        }
        val rawSpan = maxM - minM
        val effectiveSpan = max(rawSpan * 1.18f, minFloorMeters)
        val midM = (minM + maxM) * 0.5f
        val plotMinM = midM - effectiveSpan * 0.5f
        val invSpan = 1f / effectiveSpan

        elevLinePath.rewind()
        elevFillPath.rewind()

        if (count == 1) {
            val y = plotB - ((elevPointsBuf[0] - plotMinM) * invSpan).coerceIn(0f, 1f) * plotH
            elevLinePath.moveTo(plotL, y)
            elevLinePath.lineTo(plotR, y)
            elevFillPath.moveTo(plotL, plotB)
            elevFillPath.lineTo(plotL, y)
            elevFillPath.lineTo(plotR, y)
            elevFillPath.lineTo(plotR, plotB)
            elevFillPath.close()
        } else {
            val stepX = plotW / (count - 1).toFloat()
            var lastX = plotL
            var lastY = plotB
            for (i in 0 until count) {
                val x = plotL + i * stepX
                val normY = ((elevPointsBuf[i] - plotMinM) * invSpan).coerceIn(0f, 1f)
                val y = plotB - normY * plotH
                if (i == 0) {
                    elevLinePath.moveTo(x, y)
                    elevFillPath.moveTo(x, plotB)
                    elevFillPath.lineTo(x, y)
                } else {
                    elevLinePath.lineTo(x, y)
                    elevFillPath.lineTo(x, y)
                }
                lastX = x
                lastY = y
            }
            elevFillPath.lineTo(lastX, plotB)
            elevFillPath.close()

            elevFillPaint.color = fillColor
            canvas.drawPath(elevFillPath, elevFillPaint)

            elevLinePaint.color = lineColor
            elevLinePaint.strokeWidth = 1.8f * density
            canvas.drawPath(elevLinePath, elevLinePaint)

            elevDotPaint.color = lineColor
            canvas.drawCircle(lastX, lastY, 2.5f * density, elevDotPaint)
            elevDotPaint.color = Color.WHITE
            canvas.drawCircle(lastX, lastY, 1.0f * density, elevDotPaint)
            return
        }

        elevFillPaint.color = fillColor
        canvas.drawPath(elevFillPath, elevFillPaint)
        elevLinePaint.color = lineColor
        elevLinePaint.strokeWidth = 1.8f * density
        canvas.drawPath(elevLinePath, elevLinePaint)
        elevDotPaint.color = lineColor
        canvas.drawCircle(plotR, plotT + plotH * 0.5f, 2.4f * density, elevDotPaint)
    }

    private fun ensureGDialStaticBitmap(
        widthPx: Int,
        heightPx: Int,
        isNight: Boolean,
        scaleMaxG: Float
    ): Bitmap? {
        val existing = gDialBitmap
        if (existing != null &&
            !existing.isRecycled &&
            gDialCacheW == widthPx &&
            gDialCacheH == heightPx &&
            gDialCacheDpi == densityDpi &&
            gDialCacheNight == isNight &&
            gDialCacheScaleMax == scaleMaxG
        ) {
            return existing
        }

        existing?.recycle()
        gDialBitmap = null

        val bmp = runCatching {
            Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null

        offscreenCanvas.setBitmap(bmp)
        bmp.eraseColor(Color.TRANSPARENT)

        val w = widthPx.toFloat()
        val h = heightPx.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        val outerR = (min(w, h) * 0.5f - 2.5f * density).coerceAtLeast(8f * density)

        // Subtle dial recess background
        staticFillPaint.color = if (isNight) Color.argb(175, 8, 13, 24) else Color.argb(175, 241, 245, 249)
        offscreenCanvas.drawCircle(cx, cy, outerR, staticFillPaint)

        // Concentric G rings: 0.5G + 1.0G (base 1.0G mode) or 0.5G + 1.0G + 1.5G (expanded 1.5G mode)
        val ringMajorColor = if (isNight) Color.argb(145, 148, 163, 184) else Color.argb(165, 71, 85, 105)
        val ringMinorColor = if (isNight) Color.argb(90, 148, 163, 184) else Color.argb(110, 100, 116, 139)

        staticRingPaint.strokeWidth = 1.2f * density
        staticRingPaint.color = ringMajorColor
        offscreenCanvas.drawCircle(cx, cy, outerR, staticRingPaint)

        staticRingPaint.strokeWidth = 0.9f * density
        staticRingPaint.color = ringMinorColor
        val ring05Frac = 0.5f / scaleMaxG
        offscreenCanvas.drawCircle(cx, cy, outerR * ring05Frac, staticRingPaint)
        if (scaleMaxG > 1.05f) {
            val ring10Frac = 1.0f / scaleMaxG
            offscreenCanvas.drawCircle(cx, cy, outerR * ring10Frac, staticRingPaint)
        }

        // Cardinal crosshairs
        staticAxisPaint.strokeWidth = 0.9f * density
        staticAxisPaint.color = ringMinorColor
        offscreenCanvas.drawLine(cx - outerR, cy, cx + outerR, cy, staticAxisPaint)
        offscreenCanvas.drawLine(cx, cy - outerR, cx, cy + outerR, staticAxisPaint)

        // Subtle 45-degree outer dial tick marks
        val tickLen = (if (outerR < 20f * density) 2.2f else 3.2f) * density
        for (i in DIAGONAL_TICK_DEGREES.indices) {
            val rad = Math.toRadians(DIAGONAL_TICK_DEGREES[i].toDouble())
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            offscreenCanvas.drawLine(
                cx + (outerR - tickLen) * cosA,
                cy + (outerR - tickLen) * sinA,
                cx + outerR * cosA,
                cy + outerR * sinA,
                staticAxisPaint
            )
        }

        // Crisp outer scale marking (1.0G or 1.5G) when dial is large enough to stay legible
        if (outerR >= 16f * density) {
            staticLabelPaint.color = if (isNight) Color.argb(190, 203, 213, 225) else Color.argb(195, 51, 65, 85)
            staticLabelPaint.textSize = (if (outerR < 22f * density) 6.2f else 7.2f) * density
            val scaleTag = if (scaleMaxG > 1.05f) "1.5" else "1.0"
            offscreenCanvas.drawText(scaleTag, cx + outerR * 0.54f, cy - outerR * 0.52f, staticLabelPaint)
        }

        offscreenCanvas.setBitmap(null)
        gDialBitmap = bmp
        gDialCacheW = widthPx
        gDialCacheH = heightPx
        gDialCacheDpi = densityDpi
        gDialCacheNight = isNight
        gDialCacheScaleMax = scaleMaxG
        gDialRebuildCount++
        return bmp
    }

    private fun ensureAltGridStaticBitmap(
        widthPx: Int,
        heightPx: Int,
        isNight: Boolean
    ): Bitmap? {
        val existing = altGridBitmap
        if (existing != null &&
            !existing.isRecycled &&
            altGridCacheW == widthPx &&
            altGridCacheH == heightPx &&
            altGridCacheDpi == densityDpi &&
            altGridCacheNight == isNight
        ) {
            return existing
        }

        existing?.recycle()
        altGridBitmap = null

        val bmp = runCatching {
            Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null

        offscreenCanvas.setBitmap(bmp)
        bmp.eraseColor(Color.TRANSPARENT)

        val w = widthPx.toFloat()
        val h = heightPx.toFloat()
        tempRect.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density)

        staticFillPaint.color = if (isNight) Color.argb(165, 8, 13, 24) else Color.argb(175, 241, 245, 249)
        offscreenCanvas.drawRoundRect(tempRect, 5f * density, 5f * density, staticFillPaint)

        staticRingPaint.strokeWidth = 0.8f * density
        staticRingPaint.color = if (isNight) Color.argb(80, 148, 163, 184) else Color.argb(95, 100, 116, 139)
        offscreenCanvas.drawRoundRect(tempRect, 5f * density, 5f * density, staticRingPaint)

        val padX = 4f * density
        val padY = 4f * density
        val plotL = padX
        val plotR = w - padX
        val plotT = padY
        val plotB = h - padY
        val midY = (plotT + plotB) * 0.5f

        staticGridDashPaint.strokeWidth = 0.8f * density
        staticGridDashPaint.color = if (isNight) Color.argb(72, 148, 163, 184) else Color.argb(85, 100, 116, 139)
        offscreenCanvas.drawLine(plotL, plotT, plotR, plotT, staticGridDashPaint)
        offscreenCanvas.drawLine(plotL, midY, plotR, midY, staticGridDashPaint)
        offscreenCanvas.drawLine(plotL, plotB, plotR, plotB, staticGridDashPaint)

        offscreenCanvas.setBitmap(null)
        altGridBitmap = bmp
        altGridCacheW = widthPx
        altGridCacheH = heightPx
        altGridCacheDpi = densityDpi
        altGridCacheNight = isNight
        altGridRebuildCount++
        return bmp
    }

    /**
     * Releases all cached offscreen bitmaps cleanly on resize/detach/surface destroy.
     */
    fun release() {
        gDialBitmap?.recycle()
        gDialBitmap = null
        gDialCacheW = -1
        gDialCacheH = -1
        gDialCacheDpi = -1

        altGridBitmap?.recycle()
        altGridBitmap = null
        altGridCacheW = -1
        altGridCacheH = -1
        altGridCacheDpi = -1
    }

    companion object {
        private val DIAGONAL_TICK_DEGREES = intArrayOf(45, 135, 225, 315)
        /**
         * Pure helper exposing the resolved vertical scale bounds (`minMeters`, `maxMeters`)
         * for verification and UI labels, respecting the 100 ft / 30 m vertical floor.
         */
        fun computeAltimeterVerticalBounds(
            samplesMeters: FloatArray,
            count: Int,
            useMetricUnits: Boolean
        ): Pair<Float, Float> {
            val minFloorMeters = if (useMetricUnits) {
                TelemetryGaugeState.ALTIMETER_MIN_SPAN_METERS.toFloat()
            } else {
                (TelemetryGaugeState.ALTIMETER_MIN_SPAN_FEET / TelemetryGaugeState.METERS_TO_FEET).toFloat()
            }
            if (count <= 0) return 0f to minFloorMeters
            var minM = samplesMeters[0]
            var maxM = samplesMeters[0]
            for (i in 1 until count) {
                val v = samplesMeters[i]
                if (v < minM) minM = v
                if (v > maxM) maxM = v
            }
            val span = max((maxM - minM) * 1.18f, minFloorMeters)
            val mid = (minM + maxM) * 0.5f
            return (mid - span * 0.5f) to (mid + span * 0.5f)
        }
    }
}
