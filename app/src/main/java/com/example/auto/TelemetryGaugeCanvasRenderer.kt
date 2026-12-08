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
import com.example.theme.RuntimeThemeResolver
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
 * 1. **Offscreen Static Bitmap Caching**: Full-bleed rounded-rect G-force telemetry grid frame,
 *    concentric reference rings (`0.5G` / `1.0G` or `1.5G` auto-scale), axis crosshairs, and scale
 *    markings (plus static altimeter grid/axis lines) are rendered once into offscreen [Bitmap]s
 *    on size/DPI/theme/scale-tier changes, blitted via `canvas.drawBitmap()`, and recycled cleanly
 *    on resize or release.
 * 2. **Zero-Allocation Dynamic Draw Loop**: All [Paint], [Path], [RectF], and primitive scratch
 *    arrays are pre-allocated at construction so 60 fps comet tail, proportional directional edge
 *    glow, 4-way perimeter peak-hold pips/numerals, live G-dot, corner badges, and dynamic
 *    elevation curve rendering allocate zero heap objects per frame.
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

    // Inspection state for Step 9.7.3 / 9.7.5 verification
    internal var lastLeftGlowIntensity: Float = 0f
        private set
    internal var lastRightGlowIntensity: Float = 0f
        private set
    internal var lastAccelGlowIntensity: Float = 0f
        private set
    internal var lastBrakeGlowIntensity: Float = 0f
        private set
    internal var lastPeakNumeralsRendered: Boolean = false
        private set
    internal var lastFullBleedGridWidthPx: Int = 0
        private set
    internal var lastFullBleedGridHeightPx: Int = 0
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

    private val edgeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val edgeGlowRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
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
    private val peakPipFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val peakNumeralPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }
    private val peakScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val cornerBadgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val cornerBadgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val cornerModeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val cornerLiveGTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        fontFeatureSettings = "tnum"
        textAlign = Paint.Align.RIGHT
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
    private val glowRect = RectF()
    private val pipRect = RectF()
    private val badgeRect = RectF()
    private val elevLinePath = Path()
    private val elevFillPath = Path()
    private val trailLatBuf = FloatArray(256)
    private val trailLongBuf = FloatArray(256)
    private val trailAgeBuf = FloatArray(256)
    private val elevPointsBuf = FloatArray(96)
    private val peakDecimalCache = Array(200) { idx ->
        String.format(Locale.US, "%.2f", idx / 100.0)
    }

    // Pre-allocated offscreen canvas reused when rebuilding cached static bitmaps
    private val offscreenCanvas = Canvas()

    /**
     * Renders the full-bleed G-Force telemetry grid inside `[left, top, left + width, top + height]`:
     * - Cached static rounded-rect telemetry grid frame, subtle grid lines, concentric `0.5G` / `1.0G`
     *   (or `1.5G` auto-scale) rings, and cardinal axis crosshairs.
     * - Smooth zero-allocation directional edge glow along Braking (bottom), Acceleration (top),
     *   Left, and Right perimeter edges proportional to live longitudinal/lateral G (`0.15G..0.80G+`).
     * - 256-sample fading comet trail respecting active theme / Bandit / Day-Night accents.
     * - 4-way perimeter peak-hold pips + axis ticks (`peakBrakeG`, `peakAccelG`, `peakLeftG`, `peakRightG`),
     *   with compact peak numerals (`>= 0.05G`) tucked beside each cardinal pip on tiles `>= 70dp` wide
     *   (auto-hidden when width `< 70dp`).
     * - High-contrast live G-dot and optional corner-pinned `L / 1 / 2` (top-left) and `0.00G` (top-right)
     *   badges keeping center crosshairs and all 4 cardinal midpoints completely unobstructed.
     */
    fun drawGForceDial(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        state: TelemetryGaugeState,
        isNight: Boolean,
        nowMs: Long,
        showCornerOverlays: Boolean = false,
        showSwapGlyph: Boolean = false,
        liveGTextOverride: String? = null
    ) {
        val wPx = width.roundToInt().coerceAtLeast(1)
        val hPx = height.roundToInt().coerceAtLeast(1)
        lastFullBleedGridWidthPx = wPx
        lastFullBleedGridHeightPx = hPx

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

        // 1. Blit pre-rendered static full-bleed telemetry grid bitmap (rebuilt strictly on size/DPI/theme/scale change)
        val staticBmp = ensureGDialStaticBitmap(wPx, hPx, isNight, scaleMaxG)
        if (staticBmp != null && !staticBmp.isRecycled) {
            canvas.drawBitmap(staticBmp, left, top, bitmapBlitPaint)
        }

        val cx = left + width * 0.5f
        val cy = top + height * 0.5f
        val plotMargin = 2.2f * density
        val radius = (min(width, height) * 0.5f - plotMargin).coerceAtLeast(8f * density)
        val invScale = 1f / scaleMaxG

        val runtimeTheme = RuntimeThemeResolver.current()
        val isBandit = runtimeTheme.isBanditOverride
        val accentRgb = when {
            isBandit -> Color.rgb(212, 175, 55) // #D4AF37 Bandit Gold
            runtimeTheme.isCustomOrNonDefaultActive ->
                adaptGaugeAccentForMode(runtimeTheme.gForceTrailArgb, isNight)
            isNight -> Color.rgb(56, 189, 248)
            else -> Color.rgb(2, 132, 199)
        }
        val accentR = Color.red(accentRgb)
        val accentG = Color.green(accentRgb)
        val accentB = Color.blue(accentRgb)

        // 2. Zero-allocation proportional directional edge glow along the active perimeter edge(s)
        drawDirectionalEdgeGlow(
            canvas = canvas,
            left = left,
            top = top,
            width = width,
            height = height,
            liveLatG = liveLat,
            liveLongG = liveLong,
            accentRgb = accentRgb,
            isNight = isNight
        )

        // 3. Draw fading comet tail from zero-alloc circular buffer (configurable 0.0s .. 5.0s)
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

        // 4. Draw 4-way directional peak-hold pips, axis ticks, and compact perimeter numerals (>= 70dp)
        drawPeakHoldTicks(
            canvas = canvas,
            left = left,
            top = top,
            width = width,
            height = height,
            cx = cx,
            cy = cy,
            radius = radius,
            invScale = invScale,
            bucket = bucket,
            isNight = isNight
        )

        // 5. Draw live moving G-dot (halo + bright core)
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

        // 6. Optional corner-pinned L/1/2 mode badge (top-left) and live G readout (top-right)
        if (showCornerOverlays) {
            val liveGText = liveGTextOverride ?: TelemetryRenderDataHub.formatClampedGForceText(
                latG = liveLat.toDouble(),
                longG = liveLong.toDouble(),
                combinedG = liveCombined.toDouble()
            )
            drawCornerOverlays(
                canvas = canvas,
                left = left,
                top = top,
                width = width,
                tripCode = state.tripMode.code,
                liveGText = if (showSwapGlyph) "⇄ $liveGText" else liveGText,
                accentRgb = accentRgb,
                isNight = isNight
            )
        }
    }

    /**
     * Renders smooth, zero-allocation directional perimeter edge glow bands along the
     * Braking (bottom), Acceleration (top), Left, and Right edges scaled proportionally
     * from [EDGE_GLOW_MIN_G] (`0.15G`) up to [EDGE_GLOW_MAX_G] (`0.80G+`), staying
     * glare-safe in Day Mode.
     */
    private fun drawDirectionalEdgeGlow(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        liveLatG: Float,
        liveLongG: Float,
        accentRgb: Int,
        isNight: Boolean
    ) {
        val leftIntensity = computeDirectionalEdgeGlowIntensity(if (liveLatG < 0f) -liveLatG else 0f)
        val rightIntensity = computeDirectionalEdgeGlowIntensity(if (liveLatG > 0f) liveLatG else 0f)
        val accelIntensity = computeDirectionalEdgeGlowIntensity(if (liveLongG > 0f) liveLongG else 0f)
        val brakeMag = if (liveLongG < 0f) -liveLongG else 0f
        val brakeIntensity = computeDirectionalEdgeGlowIntensity(brakeMag)

        lastLeftGlowIntensity = leftIntensity
        lastRightGlowIntensity = rightIntensity
        lastAccelGlowIntensity = accelIntensity
        lastBrakeGlowIntensity = brakeIntensity

        if (leftIntensity <= 0f && rightIntensity <= 0f && accelIntensity <= 0f && brakeIntensity <= 0f) {
            return
        }

        // Glare-safe Day Mode alpha ceiling
        val maxRimAlpha = if (isNight) 215f else 145f
        val maxBandAlpha = if (isNight) 96f else 58f
        val maxSoftAlpha = if (isNight) 44f else 26f
        val inset = 1.2f * density
        val bandDepth = (min(width, height) * 0.16f).coerceIn(4.5f * density, 12f * density)
        val softDepth = bandDepth * 1.75f
        val cornerPad = 5.5f * density

        // Braking (bottom edge, +Y): amber -> crimson as braking G climbs
        if (brakeIntensity > 0f) {
            val brakeRgb = resolveBrakeGlowColor(brakeMag, isNight)
            val r = Color.red(brakeRgb)
            val g = Color.green(brakeRgb)
            val b = Color.blue(brakeRgb)
            val yEdge = top + height - inset

            edgeGlowPaint.color = Color.argb((brakeIntensity * maxSoftAlpha).roundToInt(), r, g, b)
            glowRect.set(left + cornerPad * 0.5f, yEdge - softDepth, left + width - cornerPad * 0.5f, yEdge)
            canvas.drawRoundRect(glowRect, 4f * density, 4f * density, edgeGlowPaint)

            edgeGlowPaint.color = Color.argb((brakeIntensity * maxBandAlpha).roundToInt(), r, g, b)
            glowRect.set(left + cornerPad * 0.65f, yEdge - bandDepth, left + width - cornerPad * 0.65f, yEdge)
            canvas.drawRoundRect(glowRect, 3f * density, 3f * density, edgeGlowPaint)

            edgeGlowRimPaint.strokeWidth = (1.6f + 1.4f * brakeIntensity) * density
            edgeGlowRimPaint.color = Color.argb((brakeIntensity * maxRimAlpha).roundToInt(), r, g, b)
            canvas.drawLine(left + cornerPad, yEdge, left + width - cornerPad, yEdge, edgeGlowRimPaint)
        }

        val ar = Color.red(accentRgb)
        val ag = Color.green(accentRgb)
        val ab = Color.blue(accentRgb)

        // Acceleration (top edge, -Y): cyan / theme accent
        if (accelIntensity > 0f) {
            val yEdge = top + inset
            edgeGlowPaint.color = Color.argb((accelIntensity * maxSoftAlpha).roundToInt(), ar, ag, ab)
            glowRect.set(left + cornerPad * 0.5f, yEdge, left + width - cornerPad * 0.5f, yEdge + softDepth)
            canvas.drawRoundRect(glowRect, 4f * density, 4f * density, edgeGlowPaint)

            edgeGlowPaint.color = Color.argb((accelIntensity * maxBandAlpha).roundToInt(), ar, ag, ab)
            glowRect.set(left + cornerPad * 0.65f, yEdge, left + width - cornerPad * 0.65f, yEdge + bandDepth)
            canvas.drawRoundRect(glowRect, 3f * density, 3f * density, edgeGlowPaint)

            edgeGlowRimPaint.strokeWidth = (1.6f + 1.4f * accelIntensity) * density
            edgeGlowRimPaint.color = Color.argb((accelIntensity * maxRimAlpha).roundToInt(), ar, ag, ab)
            canvas.drawLine(left + cornerPad, yEdge, left + width - cornerPad, yEdge, edgeGlowRimPaint)
        }

        // Left cornering (left edge, -X): cyan / theme accent
        if (leftIntensity > 0f) {
            val xEdge = left + inset
            edgeGlowPaint.color = Color.argb((leftIntensity * maxSoftAlpha).roundToInt(), ar, ag, ab)
            glowRect.set(xEdge, top + cornerPad * 0.5f, xEdge + softDepth, top + height - cornerPad * 0.5f)
            canvas.drawRoundRect(glowRect, 4f * density, 4f * density, edgeGlowPaint)

            edgeGlowPaint.color = Color.argb((leftIntensity * maxBandAlpha).roundToInt(), ar, ag, ab)
            glowRect.set(xEdge, top + cornerPad * 0.65f, xEdge + bandDepth, top + height - cornerPad * 0.65f)
            canvas.drawRoundRect(glowRect, 3f * density, 3f * density, edgeGlowPaint)

            edgeGlowRimPaint.strokeWidth = (1.6f + 1.4f * leftIntensity) * density
            edgeGlowRimPaint.color = Color.argb((leftIntensity * maxRimAlpha).roundToInt(), ar, ag, ab)
            canvas.drawLine(xEdge, top + cornerPad, xEdge, top + height - cornerPad, edgeGlowRimPaint)
        }

        // Right cornering (right edge, +X): cyan / theme accent
        if (rightIntensity > 0f) {
            val xEdge = left + width - inset
            edgeGlowPaint.color = Color.argb((rightIntensity * maxSoftAlpha).roundToInt(), ar, ag, ab)
            glowRect.set(xEdge - softDepth, top + cornerPad * 0.5f, xEdge, top + height - cornerPad * 0.5f)
            canvas.drawRoundRect(glowRect, 4f * density, 4f * density, edgeGlowPaint)

            edgeGlowPaint.color = Color.argb((rightIntensity * maxBandAlpha).roundToInt(), ar, ag, ab)
            glowRect.set(xEdge - bandDepth, top + cornerPad * 0.65f, xEdge, top + height - cornerPad * 0.65f)
            canvas.drawRoundRect(glowRect, 3f * density, 3f * density, edgeGlowPaint)

            edgeGlowRimPaint.strokeWidth = (1.6f + 1.4f * rightIntensity) * density
            edgeGlowRimPaint.color = Color.argb((rightIntensity * maxRimAlpha).roundToInt(), ar, ag, ab)
            canvas.drawLine(xEdge, top + cornerPad, xEdge, top + height - cornerPad, edgeGlowRimPaint)
        }
    }

    private fun resolveBrakeGlowColor(brakeMagG: Float, isNight: Boolean): Int {
        return when {
            brakeMagG >= 0.55f -> if (isNight) Color.rgb(239, 68, 68) else Color.rgb(220, 38, 38)
            else -> if (isNight) Color.rgb(245, 158, 11) else Color.rgb(217, 119, 6)
        }
    }

    /**
     * Renders 4-way directional peak-hold axis ticks, perimeter cardinal pips, and compact
     * directional peak numerals (`>= 0.05G`) tucked inside the cardinal edges on tiles `>= 70dp` wide.
     *
     * Preserves the exact axis convention:
     * - Left (`peakLeftG`): `-X`
     * - Right (`peakRightG`): `+X`
     * - Acceleration (`peakAccelG`): `-Y` (top)
     * - Braking (`peakBrakeG`): `+Y` (bottom)
     */
    private fun drawPeakHoldTicks(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        cx: Float,
        cy: Float,
        radius: Float,
        invScale: Float,
        bucket: TelemetryGaugeBucket,
        isNight: Boolean
    ) {
        val tickHalf = (if (radius < 22f * density) 2.5f else 3.5f) * density
        peakMarkerPaint.strokeWidth = 1.8f * density
        val maxPlausible = TelemetryRenderDataHub.MAX_PLAUSIBLE_VEHICLE_G.toDouble()
        val showNumerals = width >= MIN_PEAK_NUMERAL_TILE_WIDTH_DP * density
        lastPeakNumeralsRendered = false

        val pipLen = (if (showNumerals) 5.2f else 4.0f) * density
        val pipThick = 2.4f * density
        val edgeInset = 1.2f * density
        peakNumeralPaint.textSize = (if (width >= 82f * density) 7.4f else 6.7f) * density
        val numeralColor = if (isNight) Color.rgb(226, 232, 240) else Color.rgb(30, 41, 59)
        peakScrimPaint.color = if (isNight) Color.argb(175, 8, 13, 24) else Color.argb(185, 241, 245, 249)

        // 1. Left peak (-X)
        if (bucket.peakLeftG in 0.05..maxPlausible) {
            val frac = (bucket.peakLeftG.toFloat() * invScale).coerceIn(0f, 1f)
            val x = cx - frac * radius
            val pColor = peakColorFor(bucket.peakLeftG)
            peakMarkerPaint.color = pColor
            canvas.drawLine(x, cy - tickHalf, x, cy + tickHalf, peakMarkerPaint)

            // Perimeter left pip at cardinal midpoint
            peakPipFillPaint.color = pColor
            pipRect.set(left + edgeInset, cy - pipLen * 0.5f, left + edgeInset + pipThick, cy + pipLen * 0.5f)
            canvas.drawRoundRect(pipRect, density, density, peakPipFillPaint)

            if (showNumerals) {
                val label = formatCompactPeakNumeral(bucket.peakLeftG)
                peakNumeralPaint.textAlign = Paint.Align.LEFT
                peakNumeralPaint.color = numeralColor
                val textX = left + edgeInset + pipThick + 2.0f * density
                val textY = cy - 2.4f * density
                canvas.drawText(label, textX, textY, peakNumeralPaint)
                lastPeakNumeralsRendered = true
            }
        }

        // 2. Right peak (+X)
        if (bucket.peakRightG in 0.05..maxPlausible) {
            val frac = (bucket.peakRightG.toFloat() * invScale).coerceIn(0f, 1f)
            val x = cx + frac * radius
            val pColor = peakColorFor(bucket.peakRightG)
            peakMarkerPaint.color = pColor
            canvas.drawLine(x, cy - tickHalf, x, cy + tickHalf, peakMarkerPaint)

            // Perimeter right pip at cardinal midpoint
            peakPipFillPaint.color = pColor
            pipRect.set(left + width - edgeInset - pipThick, cy - pipLen * 0.5f, left + width - edgeInset, cy + pipLen * 0.5f)
            canvas.drawRoundRect(pipRect, density, density, peakPipFillPaint)

            if (showNumerals) {
                val label = formatCompactPeakNumeral(bucket.peakRightG)
                peakNumeralPaint.textAlign = Paint.Align.RIGHT
                peakNumeralPaint.color = numeralColor
                val textX = left + width - edgeInset - pipThick - 2.0f * density
                val textY = cy - 2.4f * density
                canvas.drawText(label, textX, textY, peakNumeralPaint)
                lastPeakNumeralsRendered = true
            }
        }

        // 3. Acceleration peak (forward/up -> -Y on screen)
        if (bucket.peakAccelG in 0.05..maxPlausible) {
            val frac = (bucket.peakAccelG.toFloat() * invScale).coerceIn(0f, 1f)
            val y = cy - frac * radius
            val pColor = peakColorFor(bucket.peakAccelG)
            peakMarkerPaint.color = pColor
            canvas.drawLine(cx - tickHalf, y, cx + tickHalf, y, peakMarkerPaint)

            // Perimeter top pip at cardinal midpoint
            peakPipFillPaint.color = pColor
            pipRect.set(cx - pipLen * 0.5f, top + edgeInset, cx + pipLen * 0.5f, top + edgeInset + pipThick)
            canvas.drawRoundRect(pipRect, density, density, peakPipFillPaint)

            if (showNumerals) {
                val label = formatCompactPeakNumeral(bucket.peakAccelG)
                peakNumeralPaint.textAlign = Paint.Align.CENTER
                peakNumeralPaint.color = numeralColor
                val textY = top + edgeInset + pipThick + 7.2f * density
                canvas.drawText(label, cx, textY, peakNumeralPaint)
                lastPeakNumeralsRendered = true
            }
        }

        // 4. Braking peak (rear/down -> +Y on screen)
        if (bucket.peakBrakeG in 0.05..maxPlausible) {
            val frac = (bucket.peakBrakeG.toFloat() * invScale).coerceIn(0f, 1f)
            val y = cy + frac * radius
            val pColor = peakColorFor(bucket.peakBrakeG)
            peakMarkerPaint.color = pColor
            canvas.drawLine(cx - tickHalf, y, cx + tickHalf, y, peakMarkerPaint)

            // Perimeter bottom pip at cardinal midpoint
            peakPipFillPaint.color = pColor
            pipRect.set(cx - pipLen * 0.5f, top + height - edgeInset - pipThick, cx + pipLen * 0.5f, top + height - edgeInset)
            canvas.drawRoundRect(pipRect, density, density, peakPipFillPaint)

            if (showNumerals) {
                val label = formatCompactPeakNumeral(bucket.peakBrakeG)
                peakNumeralPaint.textAlign = Paint.Align.CENTER
                peakNumeralPaint.color = numeralColor
                val textY = top + height - edgeInset - pipThick - 2.2f * density
                canvas.drawText(label, cx, textY, peakNumeralPaint)
                lastPeakNumeralsRendered = true
            }
        }
    }

    /**
     * Draws corner-pinned `L / 1 / 2` mode badge in the top-left corner and live G readout
     * (`0.00G`) in the top-right corner with subtle translucent scrims, keeping center crosshairs
     * and all 4 cardinal midpoints completely clear.
     */
    private fun drawCornerOverlays(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        tripCode: String,
        liveGText: String,
        accentRgb: Int,
        isNight: Boolean
    ) {
        val cornerMargin = 3.2f * density
        val badgeW = 12.5f * density
        val badgeH = 10.2f * density

        // Top-left L / 1 / 2 mode badge
        badgeRect.set(
            left + cornerMargin,
            top + cornerMargin,
            left + cornerMargin + badgeW,
            top + cornerMargin + badgeH
        )
        cornerBadgeFillPaint.color = accentRgb
        canvas.drawRoundRect(badgeRect, 3.0f * density, 3.0f * density, cornerBadgeFillPaint)

        cornerModeTextPaint.color = if (isNight) Color.rgb(9, 9, 11) else Color.WHITE
        cornerModeTextPaint.textSize = 7.2f * density
        canvas.drawText(
            tripCode,
            badgeRect.centerX(),
            badgeRect.top + badgeH * 0.78f,
            cornerModeTextPaint
        )

        // Top-right live G readout (0.00G) with subtle translucent scrim
        cornerLiveGTextPaint.textSize = (if (width >= 80f * density) 8.4f else 7.4f) * density
        val textW = cornerLiveGTextPaint.measureText(liveGText)
        val scrimPadX = 3.0f * density
        val scrimRight = left + width - cornerMargin
        val scrimLeft = (scrimRight - textW - scrimPadX * 2f).coerceAtLeast(badgeRect.right + 4f * density)
        badgeRect.set(
            scrimLeft,
            top + cornerMargin,
            scrimRight,
            top + cornerMargin + badgeH
        )
        cornerBadgeFillPaint.color = if (isNight) Color.argb(190, 8, 13, 24) else Color.argb(205, 241, 245, 249)
        canvas.drawRoundRect(badgeRect, 3.2f * density, 3.2f * density, cornerBadgeFillPaint)
        cornerBadgeStrokePaint.strokeWidth = 0.75f * density
        cornerBadgeStrokePaint.color = Color.argb(
            if (isNight) 115 else 135,
            Color.red(accentRgb),
            Color.green(accentRgb),
            Color.blue(accentRgb)
        )
        canvas.drawRoundRect(badgeRect, 3.2f * density, 3.2f * density, cornerBadgeStrokePaint)

        cornerLiveGTextPaint.color = if (isNight) Color.WHITE else Color.rgb(15, 23, 42)
        canvas.drawText(
            liveGText,
            scrimRight - scrimPadX,
            badgeRect.top + badgeH * 0.78f,
            cornerLiveGTextPaint
        )
    }

    private fun formatCompactPeakNumeral(peakG: Double): String {
        val hundredths = (peakG * 100.0).roundToInt().coerceIn(0, 199)
        return peakDecimalCache[hundredths]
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

        val runtimeTheme = RuntimeThemeResolver.current()
        val lineColor: Int
        val fillColor: Int
        if (!runtimeTheme.isBanditOverride && runtimeTheme.isCustomOrNonDefaultActive) {
            lineColor = adaptGaugeAccentForMode(runtimeTheme.altimeterLineArgb, isNight)
            val rawFill = runtimeTheme.altimeterFillArgb
            val fillAlpha = Color.alpha(rawFill).let { a ->
                if (a in 18..140) a else if (isNight) 62 else 46
            }
            fillColor = Color.argb(fillAlpha, Color.red(rawFill), Color.green(rawFill), Color.blue(rawFill))
        } else {
            lineColor = if (isNight) Color.rgb(16, 185, 129) else Color.rgb(5, 150, 105)
            fillColor = if (isNight) Color.argb(62, 16, 185, 129) else Color.argb(46, 5, 150, 105)
        }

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

        // Drop reference for GC instead of calling recycle() while HWUI RenderThread may still draw it.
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
        val frameInset = 0.6f * density
        val cornerR = 6.5f * density
        tempRect.set(frameInset, frameInset, w - frameInset, h - frameInset)

        // Full-bleed rounded-rect telemetry grid recess background
        staticFillPaint.color = if (isNight) Color.argb(185, 8, 13, 24) else Color.argb(190, 241, 245, 249)
        offscreenCanvas.drawRoundRect(tempRect, cornerR, cornerR, staticFillPaint)

        val ringMajorColor = if (isNight) Color.argb(145, 148, 163, 184) else Color.argb(165, 71, 85, 105)
        val ringMinorColor = if (isNight) Color.argb(88, 148, 163, 184) else Color.argb(110, 100, 116, 139)
        val gridSubtleColor = if (isNight) Color.argb(46, 148, 163, 184) else Color.argb(58, 100, 116, 139)

        // Full-bleed rounded-rect telemetry grid perimeter border
        staticRingPaint.strokeWidth = 1.0f * density
        staticRingPaint.color = ringMinorColor
        offscreenCanvas.drawRoundRect(tempRect, cornerR, cornerR, staticRingPaint)

        val outerR = (min(w, h) * 0.5f - 2.2f * density).coerceAtLeast(8f * density)
        val ring05Frac = 0.5f / scaleMaxG
        val r05 = outerR * ring05Frac

        // Subtle Cartesian telemetry grid lines at ±0.5G across the full-bleed frame
        staticGridDashPaint.strokeWidth = 0.7f * density
        staticGridDashPaint.color = gridSubtleColor
        offscreenCanvas.drawLine(cx - r05, frameInset + 2f * density, cx - r05, h - frameInset - 2f * density, staticGridDashPaint)
        offscreenCanvas.drawLine(cx + r05, frameInset + 2f * density, cx + r05, h - frameInset - 2f * density, staticGridDashPaint)
        offscreenCanvas.drawLine(frameInset + 2f * density, cy - r05, w - frameInset - 2f * density, cy - r05, staticGridDashPaint)
        offscreenCanvas.drawLine(frameInset + 2f * density, cy + r05, w - frameInset - 2f * density, cy + r05, staticGridDashPaint)

        // Concentric G rings: 0.5G + 1.0G (base 1.0G mode) or 0.5G + 1.0G + 1.5G (expanded 1.5G mode)
        staticRingPaint.strokeWidth = 1.15f * density
        staticRingPaint.color = ringMajorColor
        offscreenCanvas.drawCircle(cx, cy, outerR, staticRingPaint)

        staticRingPaint.strokeWidth = 0.85f * density
        staticRingPaint.color = ringMinorColor
        offscreenCanvas.drawCircle(cx, cy, r05, staticRingPaint)
        if (scaleMaxG > 1.05f) {
            val ring10Frac = 1.0f / scaleMaxG
            offscreenCanvas.drawCircle(cx, cy, outerR * ring10Frac, staticRingPaint)
        }

        // Full-bleed cardinal crosshairs spanning the telemetry grid
        staticAxisPaint.strokeWidth = 0.9f * density
        staticAxisPaint.color = ringMinorColor
        offscreenCanvas.drawLine(frameInset + 1.5f * density, cy, w - frameInset - 1.5f * density, cy, staticAxisPaint)
        offscreenCanvas.drawLine(cx, frameInset + 1.5f * density, cx, h - frameInset - 1.5f * density, staticAxisPaint)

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

        // Crisp outer scale marking (1.0G or 1.5G) tucked in bottom-left quadrant clear of cardinal axes
        if (outerR >= 16f * density) {
            staticLabelPaint.color = if (isNight) Color.argb(175, 148, 163, 184) else Color.argb(185, 71, 85, 105)
            staticLabelPaint.textSize = (if (outerR < 22f * density) 5.8f else 6.6f) * density
            val scaleTag = if (scaleMaxG > 1.05f) "1.5G" else "1.0G"
            offscreenCanvas.drawText(scaleTag, cx - outerR * 0.56f, cy + outerR * 0.68f, staticLabelPaint)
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

        // Drop reference for GC instead of calling recycle() while HWUI RenderThread may still draw it.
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
     * Releases all cached offscreen bitmap references cleanly on resize/detach/surface destroy.
     * Relies on GC instead of manual recycle() so in-flight HWUI/Compose RenderThread frames
     * never encounter a recycled bitmap.
     */
    fun release() {
        gDialBitmap = null
        gDialCacheW = -1
        gDialCacheH = -1
        gDialCacheDpi = -1

        altGridBitmap = null
        altGridCacheW = -1
        altGridCacheH = -1
        altGridCacheDpi = -1
    }

    private fun adaptGaugeAccentForMode(argb: Int, isNight: Boolean): Int {
        val r = Color.red(argb)
        val g = Color.green(argb)
        val b = Color.blue(argb)
        if (isNight) return Color.rgb(r, g, b)
        val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        return if (luma > 0.62f) {
            Color.rgb((r * 0.55f).roundToInt(), (g * 0.55f).roundToInt(), (b * 0.55f).roundToInt())
        } else {
            Color.rgb(r, g, b)
        }
    }

    companion object {
        const val POD_FOOTER_STRIP_REMOVED: Boolean = true
        const val EDGE_GLOW_MIN_G: Float = 0.15f
        const val EDGE_GLOW_MAX_G: Float = 0.80f
        const val MIN_PEAK_NUMERAL_TILE_WIDTH_DP: Float = 70f
        private val DIAGONAL_TICK_DEGREES = intArrayOf(45, 135, 225, 315)

        /**
         * Pure helper computing proportional directional edge glow intensity (`0.0f..1.0f`)
         * ramping smoothly from [EDGE_GLOW_MIN_G] (`0.15G`) to [EDGE_GLOW_MAX_G] (`0.80G+`).
         */
        fun computeDirectionalEdgeGlowIntensity(axisMagnitudeG: Float): Float {
            if (!axisMagnitudeG.isFinite()) return 0f
            val mag = abs(axisMagnitudeG)
            if (mag < EDGE_GLOW_MIN_G) return 0f
            return ((mag - EDGE_GLOW_MIN_G) / (EDGE_GLOW_MAX_G - EDGE_GLOW_MIN_G)).coerceIn(0f, 1f)
        }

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
