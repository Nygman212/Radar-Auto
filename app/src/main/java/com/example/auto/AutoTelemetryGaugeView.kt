package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.example.state.ActiveTelemetryGauge
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetryRenderDataHub
import com.example.state.TelemetrySlotMode
import kotlin.math.roundToInt

/**
 * Presentation decision for the single Android Auto telemetry gauge slot beside the speedometer.
 */
enum class AutoTelemetrySlotPresentation {
    HIDDEN,
    COMPACT,
    STANDARD
}

/**
 * Pure layout solver guaranteeing the extra telemetry gauge slot on Android Auto scales down or
 * automatically hides whenever horizontal space is tight on compact/low-DPI displays (such as
 * 800x480 Ford Flex SYNC 3) so the speedometer and bottom HUD bar never crowd or clip.
 */
object AutoTelemetrySlotLayoutPolicy {

    private const val COMPACT_MIN_REMAINING_DP = 76f
    private const val STANDARD_MIN_REMAINING_DP = 98f
    private const val SAFE_HORIZONTAL_BUFFER_DP = 28f

    fun resolvePresentation(
        slotMode: TelemetrySlotMode,
        showOnAndroidAuto: Boolean,
        isCompactLowDpi: Boolean,
        availableBottomRowWidthPx: Int,
        bottomLeftWidthPx: Int,
        speedRadarWidthPx: Int,
        density: Float
    ): AutoTelemetrySlotPresentation {
        if (!slotMode.isEnabled || !showOnAndroidAuto) {
            return AutoTelemetrySlotPresentation.HIDDEN
        }
        val safeDensity = density.coerceAtLeast(1f)
        if (availableBottomRowWidthPx <= 0 || speedRadarWidthPx <= 0) {
            return if (isCompactLowDpi) {
                AutoTelemetrySlotPresentation.COMPACT
            } else {
                AutoTelemetrySlotPresentation.STANDARD
            }
        }

        val bufferPx = (SAFE_HORIZONTAL_BUFFER_DP * safeDensity).roundToInt()
        val remainingPx = availableBottomRowWidthPx - bottomLeftWidthPx - speedRadarWidthPx - bufferPx
        val compactMinPx = (COMPACT_MIN_REMAINING_DP * safeDensity).roundToInt()
        val standardMinPx = (STANDARD_MIN_REMAINING_DP * safeDensity).roundToInt()

        return if (isCompactLowDpi) {
            if (remainingPx >= compactMinPx) {
                AutoTelemetrySlotPresentation.COMPACT
            } else {
                AutoTelemetrySlotPresentation.HIDDEN
            }
        } else {
            when {
                remainingPx >= standardMinPx -> AutoTelemetrySlotPresentation.STANDARD
                remainingPx >= compactMinPx -> AutoTelemetrySlotPresentation.COMPACT
                else -> AutoTelemetrySlotPresentation.HIDDEN
            }
        }
    }
}

/**
 * Live-only hardware-accelerated Android Auto single-slot telemetry gauge view rendered directly
 * beside the speedometer inside the VirtualDisplay HUD card.
 *
 * Performance & SYNC 3 Safety Guarantees:
 * - Offscreen static bitmap caching + zero-allocation dynamic draw loop via [TelemetryGaugeCanvasRenderer].
 * - Strict local-bounds frame invalidation (`postInvalidateOnAnimation`) without disturbing Android Auto's map surface.
 * - Live readout only (zero settings menus, zero `L / 1 / 2` touch buttons, zero long-press gestures).
 * - Single-purpose hit target (`hitTest`) strictly wired in `RadarNavScreen.onClick(x, y)` to swap
 *   between G-Force and Altimeter when `slotMode == TelemetrySlotMode.BOTH` (no-op otherwise).
 */
class AutoTelemetryGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var state: TelemetryGaugeState = TelemetryGaugeState()
    private var useMetricUnits: Boolean = false
    private var isNightTheme: Boolean = true
    private var isCompactScaledMode: Boolean = false
    private var cachedPrimaryText: String = state.formatPrimaryValue(false)
    private var cachedSecondaryText: String = state.formatSecondarySummary(false)

    val isCompactScaled: Boolean get() = isCompactScaledMode

    private val density = context.resources.displayMetrics.density
    private val renderer = TelemetryGaugeCanvasRenderer(
        density = density,
        densityDpi = context.resources.displayMetrics.densityDpi
    )

    private val boxRect = RectF()
    private val pillRect = RectF()
    private val locScratch = IntArray(2)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val centerLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val monoBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val monoSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    @Volatile private var frameScheduled: Boolean = false
    private val frameInvalidator = Runnable {
        frameScheduled = false
        if (visibility == VISIBLE && isAttachedToWindow) {
            postInvalidateOnAnimation()
        }
    }
    private val hubListener = TelemetryRenderDataHub.FrameInvalidationListener {
        scheduleTightGaugeRedraw()
    }

    init {
        // Prefer hardware-accelerated Canvas drawing when supported
        setLayerType(LAYER_TYPE_NONE, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        TelemetryRenderDataHub.addFrameListener(hubListener)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameInvalidator)
        frameScheduled = false
        TelemetryRenderDataHub.removeFrameListener(hubListener)
        renderer.release()
        super.onDetachedFromWindow()
    }

    private fun scheduleTightGaugeRedraw() {
        if (visibility != VISIBLE || !isAttachedToWindow || frameScheduled) return
        frameScheduled = true
        postOnAnimation(frameInvalidator)
    }

    fun setCompactScaledMode(enabled: Boolean) {
        if (isCompactScaledMode == enabled) return
        isCompactScaledMode = enabled
        requestLayout()
        postInvalidateOnAnimation()
    }

    fun updateState(
        nextState: TelemetryGaugeState,
        useMetricUnits: Boolean,
        isNight: Boolean
    ) {
        if (nextState == state &&
            useMetricUnits == this.useMetricUnits &&
            isNight == this.isNightTheme
        ) {
            return
        }
        this.state = nextState
        this.useMetricUnits = useMetricUnits
        this.isNightTheme = isNight
        this.cachedPrimaryText = nextState.formatPrimaryValue(useMetricUnits)
        this.cachedSecondaryText = nextState.formatSecondarySummary(useMetricUnits)
        postInvalidateOnAnimation()
    }

    fun hitTest(screenX: Float, screenY: Float): Boolean {
        if (visibility != VISIBLE || width <= 0 || height <= 0) return false
        getLocationInWindow(locScratch)
        val pad = 6f * density
        val left = locScratch[0] - pad
        val top = locScratch[1] - pad
        val right = locScratch[0] + width + pad
        val bottom = locScratch[1] + height + pad
        return screenX in left..right && screenY in top..bottom
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredW = ((if (isCompactScaledMode) 76f else 98f) * density).roundToInt()
        val desiredH = ((if (isCompactScaledMode) 76f else 86f) * density).roundToInt()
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
        val visibleFace = state.visibleGauge ?: return
        val isGForce = visibleFace == ActiveTelemetryGauge.G_FORCE
        val scale = if (isCompactScaledMode) {
            AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE
        } else {
            AutoHudTextFit.STANDARD_TEXT_SCALE
        }

        val pad = 1.5f * density
        val corner = 9f * density
        boxRect.set(pad, pad, w - pad, h - pad)

        val bgColor = if (isNightTheme) Color.argb(236, 15, 23, 42) else Color.argb(242, 255, 255, 255)
        val accentColor = if (isGForce) {
            if (isNightTheme) Color.rgb(56, 189, 248) else Color.rgb(2, 132, 199)
        } else {
            if (isNightTheme) Color.rgb(16, 185, 129) else Color.rgb(5, 150, 105)
        }
        val primaryTextColor = if (isNightTheme) Color.WHITE else Color.rgb(15, 23, 42)
        val secondaryTextColor = if (isNightTheme) Color.rgb(148, 163, 184) else Color.rgb(71, 85, 105)

        fillPaint.color = bgColor
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)
        strokePaint.strokeWidth = 1.5f * density
        strokePaint.color = accentColor
        canvas.drawRoundRect(boxRect, corner, corner, strokePaint)

        val innerPad = (if (isCompactScaledMode) 4f else 5.5f) * density
        val maxTextW = (w - innerPad * 2f).coerceAtLeast(16f * density)

        // Header row: gauge title left, non-interactive L / 1 / 2 trip badge right
        val badgeW = (if (isCompactScaledMode) 13.5f else 15.5f) * density
        val badgeH = (if (isCompactScaledMode) 11f else 12f) * density
        val badgeRight = w - innerPad
        val badgeTop = innerPad * 0.72f
        pillRect.set(badgeRight - badgeW, badgeTop, badgeRight, badgeTop + badgeH)
        fillPaint.color = accentColor
        canvas.drawRoundRect(pillRect, 3.5f * density, 3.5f * density, fillPaint)

        centerLabelPaint.color = if (isNightTheme) Color.rgb(11, 17, 30) else Color.WHITE
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = centerLabelPaint,
            text = state.tripMode.code,
            desiredSizePx = 7.8f * density * scale,
            minSizePx = 6.2f * density,
            maxWidthPx = badgeW - 2f * density
        )
        canvas.drawText(
            state.tripMode.code,
            pillRect.centerX(),
            pillRect.top + badgeH * 0.77f,
            centerLabelPaint
        )

        val headerLabel = if (isGForce) {
            if (state.slotMode == TelemetrySlotMode.BOTH) "G ⇄" else "G-FORCE"
        } else {
            if (state.slotMode == TelemetrySlotMode.BOTH) "ALT ⇄" else "ALT"
        }
        labelPaint.color = accentColor
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = headerLabel,
            desiredSizePx = 8f * density * scale,
            minSizePx = 6f * density,
            maxWidthPx = (w - innerPad * 2.5f - badgeW).coerceAtLeast(14f * density)
        )
        canvas.drawText(headerLabel, innerPad, badgeTop + badgeH * 0.80f, labelPaint)

        val cx = w * 0.5f
        val nowMs = System.currentTimeMillis()
        val contentTop = badgeTop + badgeH + 2f * density

        if (isGForce) {
            val dialSize = (if (isCompactScaledMode) 36f else 44f) * density
            val dialLeft = cx - dialSize * 0.5f
            renderer.drawGForceDial(
                canvas = canvas,
                left = dialLeft,
                top = contentTop,
                width = dialSize,
                height = dialSize,
                state = state,
                isNight = isNightTheme,
                nowMs = nowMs
            )

            val primaryText = cachedPrimaryText
            monoBoldPaint.color = primaryTextColor
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoBoldPaint,
                text = primaryText,
                desiredSizePx = (if (isCompactScaledMode) 11f else 12.5f) * density * scale,
                minSizePx = 8.5f * density,
                maxWidthPx = maxTextW
            )
            canvas.drawText(primaryText, cx, h - innerPad * 0.65f - 8.5f * density, monoBoldPaint)

            val secondaryText = cachedSecondaryText
            monoSubPaint.color = secondaryTextColor
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoSubPaint,
                text = secondaryText,
                desiredSizePx = (if (isCompactScaledMode) 7.5f else 8.2f) * density * scale,
                minSizePx = 6f * density,
                maxWidthPx = maxTextW
            )
            canvas.drawText(secondaryText, cx, h - innerPad * 0.55f, monoSubPaint)

            // Keep comet tail decaying smoothly at 60 fps ONLY while recent trail points exist
            val tailWindowMs = (state.cometTailSeconds * 1000f).roundToInt().toLong()
            if (tailWindowMs > 0L &&
                TelemetryRenderDataHub.cometTrail.size() > 0 &&
                (nowMs - TelemetryRenderDataHub.lastGUpdateMs) <= tailWindowMs + 80L
            ) {
                scheduleTightGaugeRedraw()
            }
        } else {
            val primaryText = cachedPrimaryText
            monoBoldPaint.color = primaryTextColor
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoBoldPaint,
                text = primaryText,
                desiredSizePx = (if (isCompactScaledMode) 11.5f else 13f) * density * scale,
                minSizePx = 8.5f * density,
                maxWidthPx = maxTextW
            )
            val valBaseline = contentTop + 10.5f * density
            canvas.drawText(primaryText, cx, valBaseline, monoBoldPaint)

            val graphTop = valBaseline + 2.5f * density
            val bottomLabelReserve = 10.5f * density + innerPad * 0.6f
            val graphH = (h - graphTop - bottomLabelReserve).coerceAtLeast(18f * density)
            renderer.drawAltimeterGraph(
                canvas = canvas,
                left = innerPad,
                top = graphTop,
                width = w - innerPad * 2f,
                height = graphH,
                state = state,
                useMetricUnits = useMetricUnits,
                isNight = isNightTheme
            )

            val secondaryText = cachedSecondaryText
            monoSubPaint.color = secondaryTextColor
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoSubPaint,
                text = secondaryText,
                desiredSizePx = (if (isCompactScaledMode) 7.5f else 8.2f) * density * scale,
                minSizePx = 6f * density,
                maxWidthPx = maxTextW
            )
            canvas.drawText(secondaryText, cx, h - innerPad * 0.55f, monoSubPaint)
        }
    }
}
