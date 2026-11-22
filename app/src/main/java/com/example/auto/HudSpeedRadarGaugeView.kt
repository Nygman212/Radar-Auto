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

    private val arcBounds = RectF()
    private val boxRect = RectF()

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
        val desiredW = (284 * density).toInt()
        val desiredH = (84 * density).toInt()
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

        val gaugeDiameter = minOf(h - 4f * density, 76f * density)
        val gap = 8f * density
        val boxWidth = 54f * density
        val boxHeight = minOf(h - 8f * density, 70f * density)
        val topGauge = (h - gaugeDiameter) / 2f
        val topBox = (h - boxHeight) / 2f

        val totalContentW = gaugeDiameter * 2f + boxWidth * 2f + gap * 3f
        val startX = ((w - totalContentW) / 2f).coerceAtLeast(0f)

        // 1. Left Gauge: Vehicle Speedometer
        drawSpeedGauge(
            canvas = canvas,
            left = startX,
            top = topGauge,
            diameter = gaugeDiameter
        )

        // 2. White Actual Speed Box
        val speedBoxLeft = startX + gaugeDiameter + gap
        drawSpeedBox(
            canvas = canvas,
            left = speedBoxLeft,
            top = topBox,
            width = boxWidth,
            height = boxHeight
        )

        // 3. Black Speed Limit Box right next to White Actual Speed Box
        val limitBoxLeft = speedBoxLeft + boxWidth + gap
        drawLimitBox(
            canvas = canvas,
            left = limitBoxLeft,
            top = topBox,
            width = boxWidth,
            height = boxHeight
        )

        // 4. Right Gauge: Radar Alert Intensity
        val radarGaugeLeft = limitBoxLeft + boxWidth + gap
        drawRadarGauge(
            canvas = canvas,
            left = radarGaugeLeft,
            top = topGauge,
            diameter = gaugeDiameter
        )
    }

    private fun drawSpeedGauge(canvas: Canvas, left: Float, top: Float, diameter: Float) {
        val strokeW = 6.5f * density
        val inset = strokeW / 2f + 2f * density
        arcBounds.set(left + inset, top + inset, left + diameter - inset, top + diameter - inset)

        val startAngle = 155f
        val totalSweep = 230f

        val zoneColor = when (snapshot.speedZone) {
            SpeedZone.NORMAL -> if (isNightTheme) Color.rgb(0, 229, 255) else Color.rgb(2, 132, 199)
            SpeedZone.WARNING_ORANGE -> Color.rgb(251, 140, 0)
            SpeedZone.DANGER_RED -> Color.rgb(255, 59, 92)
        }

        trackPaint.strokeWidth = strokeW
        trackPaint.color = if (isNightTheme) Color.rgb(30, 41, 61) else Color.rgb(203, 213, 225)
        canvas.drawArc(arcBounds, startAngle, totalSweep, false, trackPaint)

        // Draw Orange & Red zone hints on dial when speed limit exists
        val limit = snapshot.speedLimitMph
        val orangeMax = snapshot.orangeMaxMph
        if (limit != null && orangeMax != null) {
            val maxScale = snapshot.maxGaugeSpeedMph.toFloat()
            val orangeStart = (limit.toFloat() / maxScale).coerceIn(0f, 1f)
            val orangeEnd = (orangeMax.toFloat() / maxScale).coerceIn(orangeStart, 1f)
            segmentPaint.strokeWidth = strokeW * 0.65f
            if (orangeEnd > orangeStart) {
                segmentPaint.color = Color.argb(120, 251, 140, 0)
                canvas.drawArc(
                    arcBounds,
                    startAngle + totalSweep * orangeStart,
                    totalSweep * (orangeEnd - orangeStart),
                    false,
                    segmentPaint
                )
            }
            if (orangeEnd < 1f) {
                segmentPaint.color = Color.argb(110, 255, 59, 92)
                canvas.drawArc(
                    arcBounds,
                    startAngle + totalSweep * orangeEnd,
                    totalSweep * (1f - orangeEnd),
                    false,
                    segmentPaint
                )
            }
        }

        if (snapshot.speedGaugeProgress > 0.005f) {
            trackPaint.color = zoneColor
            canvas.drawArc(arcBounds, startAngle, totalSweep * snapshot.speedGaugeProgress, false, trackPaint)
        }

        val cx = left + diameter / 2f
        val cy = top + diameter / 2f
        val radius = (diameter / 2f) - inset

        // Limit notch
        snapshot.speedLimitGaugeProgress?.let { frac ->
            val rad = (startAngle + totalSweep * frac) * (PI / 180.0)
            needlePaint.color = if (isNightTheme) Color.WHITE else Color.rgb(15, 23, 42)
            needlePaint.strokeWidth = 2f * density
            canvas.drawLine(
                cx + ((radius - strokeW) * cos(rad)).toFloat(),
                cy + ((radius - strokeW) * sin(rad)).toFloat(),
                cx + ((radius + strokeW * 0.45f) * cos(rad)).toFloat(),
                cy + ((radius + strokeW * 0.45f) * sin(rad)).toFloat(),
                needlePaint
            )
        }

        // Needle
        val needleRad = (startAngle + totalSweep * snapshot.speedGaugeProgress) * (PI / 180.0)
        val needleLen = radius - strokeW
        needlePaint.color = if (isNightTheme) Color.WHITE else Color.rgb(15, 23, 42)
        needlePaint.strokeWidth = 2.2f * density
        canvas.drawLine(
            cx,
            cy,
            cx + (needleLen * cos(needleRad)).toFloat(),
            cy + (needleLen * sin(needleRad)).toFloat(),
            needlePaint
        )
        fillPaint.color = zoneColor
        canvas.drawCircle(cx, cy, 3.8f * density, fillPaint)

        labelPaint.textSize = 8.5f * density
        labelPaint.color = if (isNightTheme) Color.rgb(159, 176, 201) else Color.rgb(71, 85, 105)
        canvas.drawText("MPH", cx, top + diameter - 5f * density, labelPaint)
    }

    private fun drawSpeedBox(canvas: Canvas, left: Float, top: Float, width: Float, height: Float) {
        val corner = 9f * density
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
        labelPaint.textSize = 8f * density
        labelPaint.color = Color.rgb(71, 85, 105)
        canvas.drawText("SPEED", cx, top + 13f * density, labelPaint)

        monoBoldPaint.textSize = 23f * density
        monoBoldPaint.color = textColor
        canvas.drawText(
            String.format(Locale.US, "%02d", snapshot.actualSpeedMph),
            cx,
            top + height * 0.68f,
            monoBoldPaint
        )

        labelPaint.textSize = 7.5f * density
        labelPaint.color = Color.rgb(100, 116, 139)
        canvas.drawText("MPH", cx, top + height - 6f * density, labelPaint)
    }

    private fun drawLimitBox(canvas: Canvas, left: Float, top: Float, width: Float, height: Float) {
        val corner = 9f * density
        boxRect.set(left, top, left + width, top + height)

        // Black Speed Limit Box fill
        fillPaint.color = Color.BLACK
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)

        borderPaint.strokeWidth = 1.5f * density
        borderPaint.color = Color.rgb(226, 232, 240)
        canvas.drawRoundRect(boxRect, corner, corner, borderPaint)

        val cx = left + width / 2f
        labelPaint.textSize = 8f * density
        labelPaint.color = Color.rgb(203, 213, 225)
        canvas.drawText("LIMIT", cx, top + 13f * density, labelPaint)

        monoBoldPaint.textSize = 23f * density
        monoBoldPaint.color = Color.WHITE
        canvas.drawText(
            snapshot.speedLimitMph?.toString() ?: "--",
            cx,
            top + height * 0.68f,
            monoBoldPaint
        )

        labelPaint.textSize = 7.5f * density
        labelPaint.color = Color.rgb(148, 163, 184)
        canvas.drawText(
            if (snapshot.speedLimitMph != null) "MPH" else "N/A",
            cx,
            top + height - 6f * density,
            labelPaint
        )
    }

    private fun drawRadarGauge(canvas: Canvas, left: Float, top: Float, diameter: Float) {
        val strokeW = 6.5f * density
        val inset = strokeW / 2f + 2f * density
        arcBounds.set(left + inset, top + inset, left + diameter - inset, top + diameter - inset)

        val startAngle = 155f
        val totalSweep = 230f
        val segments = snapshot.radarMaxBars.coerceAtLeast(1)
        val gapDeg = 5f
        val segSweep = (totalSweep - gapDeg * (segments - 1)) / segments

        val accent = when {
            snapshot.isLaserAlert || snapshot.radarBars >= 6 -> Color.rgb(255, 59, 92)
            snapshot.isRadarAlertActive -> Color.rgb(251, 140, 0)
            snapshot.isR8Connected && snapshot.isR8Muted -> Color.rgb(255, 179, 0)
            snapshot.isR8Connected -> Color.rgb(16, 185, 129)
            else -> Color.rgb(107, 125, 153)
        }

        segmentPaint.strokeWidth = strokeW
        for (i in 0 until segments) {
            val active = snapshot.isLaserAlert || i < snapshot.radarBars
            segmentPaint.color = when {
                !active -> if (isNightTheme) Color.rgb(30, 41, 61) else Color.rgb(203, 213, 225)
                i >= segments - 2 || snapshot.isLaserAlert -> Color.rgb(255, 59, 92)
                i >= segments / 2 -> Color.rgb(251, 140, 0)
                else -> Color.rgb(16, 185, 129)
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
        val cy = top + diameter / 2f
        val radius = (diameter / 2f) - inset
        val needleRad = (startAngle + totalSweep * snapshot.radarIntensity) * (PI / 180.0)
        val needleLen = radius - strokeW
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
        canvas.drawCircle(cx, cy, 3.8f * density, fillPaint)

        activeRadar?.let { hit ->
            val arrowGlyph = when (hit.direction) {
                RadarDirection.FRONT -> "▲"
                RadarDirection.SIDE -> "◀▶"
                RadarDirection.REAR -> "▼"
                RadarDirection.UNKNOWN -> "•"
            }
            monoBoldPaint.textSize = 9.5f * density
            monoBoldPaint.color = if (isNightTheme) Color.WHITE else Color.rgb(15, 23, 42)
            canvas.drawText(arrowGlyph, cx, cy - 8f * density, monoBoldPaint)

            if (bogeyCount > 1) {
                val badgeW = 19f * density
                val badgeH = 11f * density
                val badgeLeft = left + diameter - badgeW
                val badgeTop = top + 1f * density
                boxRect.set(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)
                fillPaint.color = Color.rgb(198, 40, 40)
                canvas.drawRoundRect(boxRect, 4f * density, 4f * density, fillPaint)
                monoBoldPaint.textSize = 7.5f * density
                monoBoldPaint.color = Color.WHITE
                canvas.drawText("${bogeyCount}x", badgeLeft + badgeW / 2f, badgeTop + 8.5f * density, monoBoldPaint)
            }
        }

        if (snapshot.isRadarAlertActive) {
            val pillW = 36f * density
            val pillH = 12f * density
            val pillLeft = cx - pillW / 2f
            val pillTop = top + diameter - 21f * density
            boxRect.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
            fillPaint.color = if (snapshot.isLaserAlert || snapshot.radarBars >= 6) {
                Color.rgb(198, 40, 40)
            } else {
                Color.rgb(194, 94, 0)
            }
            canvas.drawRoundRect(boxRect, 4f * density, 4f * density, fillPaint)
            monoBoldPaint.textSize = 9f * density
            monoBoldPaint.color = Color.WHITE
            canvas.drawText(snapshot.radarTitle, cx, pillTop + 9f * density, monoBoldPaint)
        } else {
            monoBoldPaint.textSize = 9.5f * density
            monoBoldPaint.color = accent
            canvas.drawText(snapshot.radarTitle, cx, top + diameter - 12f * density, monoBoldPaint)
        }

        labelPaint.textSize = 7.5f * density
        labelPaint.color = if (isNightTheme) Color.rgb(226, 232, 240) else Color.rgb(30, 41, 59)
        val sub = activeRadar?.frequencyGhz?.takeIf { it > 0.0 }?.let {
            String.format(Locale.US, "%.2fG", it)
        } ?: snapshot.radarSubtitle
        canvas.drawText(sub, cx, top + diameter - 2.5f * density, labelPaint)
    }
}
