package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.example.state.HudGaugeSnapshot
import com.example.state.RadarDirection
import com.example.state.SpeedLimitEvaluator
import com.example.state.SpeedZone
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import java.util.Locale

/**
 * Custom Android View rendered inside Android Auto's VirtualDisplay HUD overlay.
 * Visualizes live vehicle speed alongside Uniden R8 radar alert intensity using dual arc gauges,
 * with a white actual Speed box (Normal=Dark, 1mph..+8% rounded up=Orange, >8%=Red)
 * positioned directly beside a black Speed Limit box, plus directional arrow & bogey count.
 */
class HudSpeedRadarGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var snapshot: HudGaugeSnapshot = SpeedLimitEvaluator.computeGaugeSnapshot(
        speedMph = 0.0,
        speedLimitMph = null,
        activeRadar = null,
        unidenState = UnidenConnectionState.Disconnected,
        isMuted = false
    )
    private var activeRadar: UnidenAlert? = null
    private var bogeyCount: Int = 0
    private var isNightTheme: Boolean = true
    private var isCompactLowDpiMode: Boolean = false

    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val effectiveTextScale: Float
        get() = if (isCompactLowDpiMode) {
            AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE
        } else {
            AutoHudTextFit.STANDARD_TEXT_SCALE
        }
    internal var lastFittedSpeedTextSizePx: Float = 0f
        private set
    internal var lastFittedLimitTextSizePx: Float = 0f
        private set

    private val density = context.resources.displayMetrics.density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val segmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val monoBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val r8SubLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.04f
    }

    private val arcBounds = RectF()
    private val boxRect = RectF()

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        requestLayout()
        invalidate()
    }

    fun updateTelemetry(
        speedMph: Double,
        speedLimitMph: Int?,
        activeRadar: UnidenAlert?,
        unidenState: UnidenConnectionState,
        isMuted: Boolean,
        isNight: Boolean,
        bogeyCount: Int = 0
    ) {
        val nextSnapshot = SpeedLimitEvaluator.computeGaugeSnapshot(
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            activeRadar = activeRadar,
            unidenState = unidenState,
            isMuted = isMuted
        )
        if (nextSnapshot == snapshot &&
            activeRadar == this.activeRadar &&
            isNight == this.isNightTheme &&
            bogeyCount == this.bogeyCount
        ) {
            return
        }
        this.activeRadar = activeRadar
        this.bogeyCount = bogeyCount
        this.isNightTheme = isNight
        this.snapshot = nextSnapshot
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredW = ((if (isCompactLowDpiMode) 212f else 206f) * density).toInt()
        val desiredH = (88 * density).toInt()
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gaugeDiameter = minOf(h - 4f * density, 82f * density)
        val gap = (if (isCompactLowDpiMode) 5.5f else 8f) * density
        val boxWidth = (if (isCompactLowDpiMode) 60f else 56f) * density
        val boxHeight = minOf(h - (if (isCompactLowDpiMode) 5f else 8f) * density, 74f * density)
        val topGauge = (h - gaugeDiameter) / 2f
        val topBox = (h - boxHeight) / 2f

        val totalContentW = boxWidth * 2f + gaugeDiameter + gap * 2f
        val startX = ((w - totalContentW) / 2f).coerceAtLeast(0f)

        // 1. White Actual Speed Box (left analog speedometer dial removed to reclaim HUD space)
        val speedBoxLeft = startX
        drawSpeedBox(
            canvas = canvas,
            left = speedBoxLeft,
            top = topBox,
            width = boxWidth,
            height = boxHeight
        )

        // 2. Black Speed Limit Box right next to White Actual Speed Box
        val limitBoxLeft = speedBoxLeft + boxWidth + gap
        drawLimitBox(
            canvas = canvas,
            left = limitBoxLeft,
            top = topBox,
            width = boxWidth,
            height = boxHeight
        )

        // 3. Right Gauge: Radar Alert Intensity & High-Contrast Uniden R8 Status Badge
        val radarGaugeLeft = limitBoxLeft + boxWidth + gap
        drawRadarGauge(
            canvas = canvas,
            left = radarGaugeLeft,
            top = topGauge,
            diameter = gaugeDiameter
        )
    }

    private fun drawSpeedBox(canvas: Canvas, left: Float, top: Float, width: Float, height: Float) {
        val corner = 9f * density
        val scale = effectiveTextScale
        val innerPad = (if (isCompactLowDpiMode) 5f else 6f) * density
        val maxTextW = (width - innerPad * 2f).coerceAtLeast(12f * density)
        boxRect.set(left, top, left + width, top + height)

        // White Speed Box fill
        fillPaint.color = Color.WHITE
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)

        val (textColor, borderColor) = when (snapshot.speedZone) {
            SpeedZone.NORMAL -> Color.rgb(15, 23, 42) to Color.rgb(203, 213, 225)
            SpeedZone.WARNING_ORANGE -> Color.rgb(230, 81, 0) to Color.rgb(251, 140, 0)
            SpeedZone.DANGER_RED -> Color.rgb(213, 0, 0) to Color.rgb(255, 59, 92)
        }
        borderPaint.strokeWidth = 2f * density
        borderPaint.color = borderColor
        canvas.drawRoundRect(boxRect, corner, corner, borderPaint)

        val cx = left + width / 2f
        labelPaint.color = Color.rgb(71, 85, 105)
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = "SPEED",
            desiredSizePx = 8f * density * scale,
            minSizePx = 6.5f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText("SPEED", cx, top + 13.5f * density, labelPaint)

        val speedStr = String.format(Locale.US, "%02d", snapshot.actualSpeedMph)
        monoBoldPaint.color = textColor
        lastFittedSpeedTextSizePx = AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = monoBoldPaint,
            text = speedStr,
            desiredSizePx = 23f * density * scale,
            minSizePx = 15f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText(
            speedStr,
            cx,
            top + height * 0.69f,
            monoBoldPaint
        )

        labelPaint.color = Color.rgb(100, 116, 139)
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = "MPH",
            desiredSizePx = 7.5f * density * scale,
            minSizePx = 6f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText("MPH", cx, top + height - 5.5f * density, labelPaint)
    }

    private fun drawLimitBox(canvas: Canvas, left: Float, top: Float, width: Float, height: Float) {
        val corner = 9f * density
        val scale = effectiveTextScale
        val innerPad = (if (isCompactLowDpiMode) 5f else 6f) * density
        val maxTextW = (width - innerPad * 2f).coerceAtLeast(12f * density)
        boxRect.set(left, top, left + width, top + height)

        // Black Speed Limit Box fill
        fillPaint.color = Color.BLACK
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)

        borderPaint.strokeWidth = 1.5f * density
        borderPaint.color = Color.rgb(226, 232, 240)
        canvas.drawRoundRect(boxRect, corner, corner, borderPaint)

        val cx = left + width / 2f
        labelPaint.color = Color.rgb(203, 213, 225)
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = "LIMIT",
            desiredSizePx = 8f * density * scale,
            minSizePx = 6.5f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText("LIMIT", cx, top + 13.5f * density, labelPaint)

        val limitStr = snapshot.speedLimitMph?.toString() ?: "--"
        monoBoldPaint.color = Color.WHITE
        lastFittedLimitTextSizePx = AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = monoBoldPaint,
            text = limitStr,
            desiredSizePx = 23f * density * scale,
            minSizePx = 15f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText(
            limitStr,
            cx,
            top + height * 0.69f,
            monoBoldPaint
        )

        val unitStr = if (snapshot.speedLimitMph != null) "MPH" else "N/A"
        labelPaint.color = Color.rgb(148, 163, 184)
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = unitStr,
            desiredSizePx = 7.5f * density * scale,
            minSizePx = 6f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText(
            unitStr,
            cx,
            top + height - 5.5f * density,
            labelPaint
        )
    }

    private fun drawRadarGauge(canvas: Canvas, left: Float, top: Float, diameter: Float) {
        val scale = effectiveTextScale
        val strokeW = 6.0f * density
        val inset = strokeW / 2f + 1.5f * density
        // Shift radar dial arc slightly upward to open a clean gap above the ARMED pill & R8 LIVE label
        val arcDiameter = diameter * 0.80f
        val arcLeft = left + (diameter - arcDiameter) / 2f
        val arcTop = top - 1f * density
        arcBounds.set(
            arcLeft + inset,
            arcTop + inset,
            arcLeft + arcDiameter - inset,
            arcTop + arcDiameter - inset
        )

        val startAngle = 155f
        val totalSweep = 230f
        val segments = snapshot.radarMaxBars.coerceAtLeast(1)
        val gapDeg = 5f
        val segSweep = (totalSweep - gapDeg * (segments - 1)) / segments

        val disconnectRed = Color.rgb(239, 68, 68)   // #EF4444
        val pairedEmerald = Color.rgb(16, 185, 129)  // #10B981
        val mutedAmber = Color.rgb(245, 158, 11)     // #F59E0B

        val accent = when {
            snapshot.isLaserAlert || snapshot.radarBars >= 6 -> disconnectRed
            snapshot.isRadarAlertActive -> mutedAmber
            snapshot.isR8Connected && snapshot.isR8Muted -> mutedAmber
            snapshot.isR8Connected -> pairedEmerald
            else -> disconnectRed
        }

        segmentPaint.strokeWidth = strokeW
        for (i in 0 until segments) {
            val active = snapshot.isLaserAlert || i < snapshot.radarBars
            segmentPaint.color = when {
                !active -> if (isNightTheme) Color.rgb(30, 41, 61) else Color.rgb(203, 213, 225)
                i >= segments - 2 || snapshot.isLaserAlert -> disconnectRed
                i >= segments / 2 -> mutedAmber
                else -> pairedEmerald
            }
            canvas.drawArc(
                arcBounds,
                startAngle + i * (segSweep + gapDeg),
                segSweep,
                false,
                segmentPaint
            )
        }

        val cx = left + diameter / 2f
        val cy = arcTop + arcDiameter / 2f
        val radius = (arcDiameter / 2f) - inset
        val needleRad = (startAngle + totalSweep * snapshot.radarIntensity) * (PI / 180.0)
        val needleLen = (radius - strokeW).coerceAtLeast(6f * density)
        needlePaint.color = if (snapshot.isRadarAlertActive) accent else Color.rgb(148, 163, 184)
        needlePaint.strokeWidth = 2f * density
        canvas.drawLine(
            cx,
            cy,
            cx + (needleLen * cos(needleRad)).toFloat(),
            cy + (needleLen * sin(needleRad)).toFloat(),
            needlePaint
        )
        fillPaint.color = accent
        canvas.drawCircle(cx, cy, 3.5f * density, fillPaint)

        activeRadar?.let { hit ->
            val arrowGlyph = when (hit.direction) {
                RadarDirection.FRONT -> "▲"
                RadarDirection.SIDE -> "◀▶"
                RadarDirection.REAR -> "▼"
                RadarDirection.UNKNOWN -> "•"
            }
            monoBoldPaint.color = if (isNightTheme) Color.WHITE else Color.rgb(15, 23, 42)
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoBoldPaint,
                text = arrowGlyph,
                desiredSizePx = 9.5f * density * scale,
                minSizePx = 7.5f * density,
                maxWidthPx = arcDiameter * 0.45f
            )
            canvas.drawText(arrowGlyph, cx, cy - 7f * density, monoBoldPaint)

            if (bogeyCount > 1) {
                val badgeW = 21f * density
                val badgeH = 12f * density
                val badgeLeft = left + diameter - badgeW
                val badgeTop = top
                boxRect.set(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)
                fillPaint.color = Color.rgb(198, 40, 40)
                canvas.drawRoundRect(boxRect, 4f * density, 4f * density, fillPaint)
                val bogeyStr = "${bogeyCount}x"
                monoBoldPaint.color = Color.WHITE
                AutoHudTextFit.fitSingleLinePaintTextSize(
                    paint = monoBoldPaint,
                    text = bogeyStr,
                    desiredSizePx = 7.5f * density * scale,
                    minSizePx = 6f * density,
                    maxWidthPx = badgeW - 3f * density
                )
                canvas.drawText(bogeyStr, badgeLeft + badgeW / 2f, badgeTop + 9f * density, monoBoldPaint)
            }
        }

        if (snapshot.isRadarAlertActive) {
            val pillW = (if (isCompactLowDpiMode) 50f else 44f) * density
            val pillH = (if (isCompactLowDpiMode) 15.5f else 14f) * density
            val pillLeft = cx - pillW / 2f
            val pillTop = top + diameter - 30.5f * density
            boxRect.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
            fillPaint.color = if (snapshot.isLaserAlert || snapshot.radarBars >= 6) {
                Color.rgb(198, 40, 40)
            } else {
                Color.rgb(194, 94, 0)
            }
            canvas.drawRoundRect(boxRect, 4.5f * density, 4.5f * density, fillPaint)
            monoBoldPaint.color = Color.WHITE
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoBoldPaint,
                text = snapshot.radarTitle,
                desiredSizePx = 9f * density * scale,
                minSizePx = 6.5f * density,
                maxWidthPx = pillW - 4f * density
            )
            canvas.drawText(snapshot.radarTitle, cx, pillTop + pillH * 0.76f, monoBoldPaint)

            r8SubLabelPaint.color = if (isNightTheme) Color.rgb(226, 232, 240) else Color.rgb(30, 41, 59)
            val sub = activeRadar?.frequencyGhz?.takeIf { it > 0.0 }?.let {
                String.format(Locale.US, "%.2fG", it)
            } ?: snapshot.radarSubtitle
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = r8SubLabelPaint,
                text = sub,
                desiredSizePx = 9.5f * density * scale,
                minSizePx = 7f * density,
                maxWidthPx = diameter - 2f * density
            )
            canvas.drawText(sub, cx, top + diameter - 1.5f * density, r8SubLabelPaint)
        } else {
            // High-contrast hardware connection status badge (#EF4444 disconnected, #10B981 paired)
            val statusBorder = when {
                !snapshot.isR8Connected -> disconnectRed
                snapshot.isR8Muted -> mutedAmber
                else -> pairedEmerald
            }
            val statusBg = when {
                !snapshot.isR8Connected -> Color.argb(236, 69, 10, 10)
                snapshot.isR8Muted -> Color.argb(232, 69, 26, 3)
                else -> Color.argb(232, 6, 78, 59)
            }
            val statusText = when {
                !snapshot.isR8Connected -> Color.rgb(254, 202, 202)
                snapshot.isR8Muted -> Color.rgb(254, 243, 199)
                else -> Color.rgb(209, 250, 229)
            }
            val badgeLabel = if (snapshot.isR8Connected) snapshot.radarTitle else "NO R8"
            val badgeW = (if (isCompactLowDpiMode) 58f else 54f) * density
            val badgeH = (if (isCompactLowDpiMode) 16.5f else 15f) * density
            val badgeLeft = cx - badgeW / 2f
            // Positioned cleanly below the lifted dial arc with distinct gap above R8 LIVE
            val badgeTop = top + diameter - 31.5f * density
            boxRect.set(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)
            fillPaint.color = statusBg
            canvas.drawRoundRect(boxRect, 5f * density, 5f * density, fillPaint)
            borderPaint.strokeWidth = 1.4f * density
            borderPaint.color = statusBorder
            canvas.drawRoundRect(boxRect, 5f * density, 5f * density, borderPaint)

            monoBoldPaint.color = Color.WHITE
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoBoldPaint,
                text = badgeLabel,
                desiredSizePx = 8.5f * density * scale,
                minSizePx = 6.5f * density,
                maxWidthPx = badgeW - 5f * density
            )
            canvas.drawText(badgeLabel, cx, badgeTop + badgeH * 0.74f, monoBoldPaint)

            r8SubLabelPaint.color = statusText
            val subText = if (snapshot.isR8Connected) snapshot.radarSubtitle else snapshot.radarTitle
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = r8SubLabelPaint,
                text = subText,
                desiredSizePx = 9.5f * density * scale,
                minSizePx = 7f * density,
                maxWidthPx = diameter - 2f * density
            )
            canvas.drawText(subText, cx, top + diameter - 1.5f * density, r8SubLabelPaint)
        }
    }
}
