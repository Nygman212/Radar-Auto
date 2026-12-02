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
 * Legacy presentation enum retained for compatibility alongside [AutoTelemetryPodTier].
 */
enum class AutoTelemetrySlotPresentation {
    HIDDEN,
    COMPACT,
    STANDARD
}

/**
 * 3-Tier cascading telemetry gauge layout resolution for the bottom-right pod, honoring all
 * 4 [TelemetrySlotMode] states (`Both`, `G-force only`, `Altimeter only`, `None`) and available
 * horizontal + vertical real estate inside `visibleArea`:
 *
 * - [TIER_1_DUAL]: Wide / SYNC 4A when setting is `Both` and both fit -> Two-row pod:
 *   Top row `[SPEED | LIMIT | Circular G-Force]`, bottom row `[Wide Altimeter Graph | Status Pill]`.
 *   Tap-to-swap is DISABLED (both gauges visible simultaneously).
 * - [TIER_2_SINGLE_SWAP]: Medium screen when setting is `Both` and only 1 gauge fits ->
 *   1 shared gauge slot beside `SPEED`/`LIMIT`; tapping swaps between G-Force and Altimeter.
 * - [TIER_2_SINGLE_FIXED_G_FORCE]: Setting is `G-force only` and 1 gauge fits -> G-Force only (no-op tap).
 * - [TIER_2_SINGLE_FIXED_ALTIMETER]: Setting is `Altimeter only` and 1 gauge fits -> Altimeter only (no-op tap).
 * - [TIER_3_HIDDEN]: Tight / SYNC 3 Flex or setting is `None` / disabled on Auto ->
 *   Neither gauge rendered (strict no-op tap).
 */
enum class AutoTelemetryPodTier(
    val showsGForce: Boolean,
    val showsAltimeter: Boolean,
    val isDualDisplay: Boolean,
    val supportsTapSwap: Boolean
) {
    TIER_1_DUAL(showsGForce = true, showsAltimeter = true, isDualDisplay = true, supportsTapSwap = false),
    TIER_2_SINGLE_SWAP(showsGForce = true, showsAltimeter = true, isDualDisplay = false, supportsTapSwap = true),
    TIER_2_SINGLE_FIXED_G_FORCE(showsGForce = true, showsAltimeter = false, isDualDisplay = false, supportsTapSwap = false),
    TIER_2_SINGLE_FIXED_ALTIMETER(showsGForce = false, showsAltimeter = true, isDualDisplay = false, supportsTapSwap = false),
    TIER_3_HIDDEN(showsGForce = false, showsAltimeter = false, isDualDisplay = false, supportsTapSwap = false)
}

/**
 * Render geometry mode for an [AutoTelemetryGaugeView] instance inside the bottom-right pod.
 */
enum class AutoTelemetryGaugeRenderMode {
    /** Single-slot tile beside SPEED/LIMIT (Tier 2 swap or single-gauge mode). */
    COMPACT_TILE,
    /** Circular G-Force meter tile matching SPEED/LIMIT height on Tier 1's top row. */
    TIER1_CIRCULAR_G_FORCE,
    /** Wide horizontal Altimeter elevation graph bar on Tier 1's bottom row left of the detector pill. */
    TIER1_WIDE_ALTIMETER_BAR
}

/**
 * Pure 3-tier layout solver measuring available horizontal & vertical space inside `visibleArea`
 * for the bottom-right telemetry pod so SPEED, LIMIT, G-Force, Altimeter, and the detector pill
 * cascade cleanly from SYNC 4A portrait/wide down to compact 800x480 SYNC 3 with zero clipping.
 */
object AutoTelemetrySlotLayoutPolicy {

    private const val TIER2_SINGLE_MIN_REMAINING_DP = 76f
    private const val TIER1_DUAL_MIN_REMAINING_DP = 84f
    private const val TIER1_DUAL_MIN_VISIBLE_HEIGHT_DP = 360f
    private const val STANDARD_MIN_REMAINING_DP = 96f
    private const val SAFE_HORIZONTAL_BUFFER_DP = 24f

    fun resolvePodTier(
        slotMode: TelemetrySlotMode,
        showOnAndroidAuto: Boolean,
        isCompactLowDpi: Boolean,
        availableBottomRowWidthPx: Int,
        bottomLeftWidthPx: Int,
        speedLimitWidthPx: Int,
        availableVisibleHeightPx: Int,
        density: Float
    ): AutoTelemetryPodTier {
        if (!slotMode.isEnabled || !showOnAndroidAuto) {
            return AutoTelemetryPodTier.TIER_3_HIDDEN
        }
        val safeDensity = density.coerceAtLeast(1f)
        val singleFits: Boolean
        val dualFits: Boolean

        if (availableBottomRowWidthPx <= 0 || speedLimitWidthPx <= 0) {
            singleFits = !isCompactLowDpi
            dualFits = !isCompactLowDpi
        } else {
            val bufferPx = (SAFE_HORIZONTAL_BUFFER_DP * safeDensity).roundToInt()
            val remainingW = availableBottomRowWidthPx - bottomLeftWidthPx - speedLimitWidthPx - bufferPx
            val singleMinPx = (TIER2_SINGLE_MIN_REMAINING_DP * safeDensity).roundToInt()
            val dualMinW = (TIER1_DUAL_MIN_REMAINING_DP * safeDensity).roundToInt()
            val minDualHeightPx = (TIER1_DUAL_MIN_VISIBLE_HEIGHT_DP * safeDensity).roundToInt()
            val heightAllowsTwoRows = availableVisibleHeightPx <= 0 || availableVisibleHeightPx >= minDualHeightPx

            singleFits = remainingW >= singleMinPx
            // Tight / SYNC 3 Flex displays (isCompactLowDpi) drop to Tier 3 unless generous horizontal
            // room exists for a single gauge; Tier 1 two-row dual gauges require both width and height.
            dualFits = !isCompactLowDpi && remainingW >= dualMinW && heightAllowsTwoRows
        }

        return when (slotMode) {
            TelemetrySlotMode.NONE -> AutoTelemetryPodTier.TIER_3_HIDDEN
            TelemetrySlotMode.G_FORCE_ONLY -> {
                if (singleFits && !isCompactLowDpi) {
                    AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_G_FORCE
                } else if (singleFits && availableBottomRowWidthPx > 0) {
                    val bufferPx = (SAFE_HORIZONTAL_BUFFER_DP * safeDensity).roundToInt()
                    val remainingW = availableBottomRowWidthPx - bottomLeftWidthPx - speedLimitWidthPx - bufferPx
                    if (remainingW >= (STANDARD_MIN_REMAINING_DP * safeDensity).roundToInt()) {
                        AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_G_FORCE
                    } else {
                        AutoTelemetryPodTier.TIER_3_HIDDEN
                    }
                } else {
                    AutoTelemetryPodTier.TIER_3_HIDDEN
                }
            }
            TelemetrySlotMode.ALTIMETER_ONLY -> {
                if (singleFits && !isCompactLowDpi) {
                    AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_ALTIMETER
                } else if (singleFits && availableBottomRowWidthPx > 0) {
                    val bufferPx = (SAFE_HORIZONTAL_BUFFER_DP * safeDensity).roundToInt()
                    val remainingW = availableBottomRowWidthPx - bottomLeftWidthPx - speedLimitWidthPx - bufferPx
                    val minCompactAltRowPx =
                        ((AutoTelemetryGaugeView.TIER1_WIDE_ALTIMETER_COMPACT_WIDTH_DP + 54f) * safeDensity).roundToInt()
                    if (remainingW >= (STANDARD_MIN_REMAINING_DP * safeDensity).roundToInt() &&
                        (speedLimitWidthPx + remainingW) >= minCompactAltRowPx
                    ) {
                        AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_ALTIMETER
                    } else {
                        AutoTelemetryPodTier.TIER_3_HIDDEN
                    }
                } else {
                    AutoTelemetryPodTier.TIER_3_HIDDEN
                }
            }
            TelemetrySlotMode.BOTH -> when {
                dualFits -> AutoTelemetryPodTier.TIER_1_DUAL
                singleFits && !isCompactLowDpi -> AutoTelemetryPodTier.TIER_2_SINGLE_SWAP
                else -> AutoTelemetryPodTier.TIER_3_HIDDEN
            }
        }
    }

    fun resolvePresentation(
        slotMode: TelemetrySlotMode,
        showOnAndroidAuto: Boolean,
        isCompactLowDpi: Boolean,
        availableBottomRowWidthPx: Int,
        bottomLeftWidthPx: Int,
        speedRadarWidthPx: Int,
        density: Float
    ): AutoTelemetrySlotPresentation {
        val tier = resolvePodTier(
            slotMode = slotMode,
            showOnAndroidAuto = showOnAndroidAuto,
            isCompactLowDpi = isCompactLowDpi,
            availableBottomRowWidthPx = availableBottomRowWidthPx,
            bottomLeftWidthPx = bottomLeftWidthPx,
            speedLimitWidthPx = speedRadarWidthPx,
            availableVisibleHeightPx = if (isCompactLowDpi) 320 else 720,
            density = density
        )
        return when (tier) {
            AutoTelemetryPodTier.TIER_3_HIDDEN -> AutoTelemetrySlotPresentation.HIDDEN
            AutoTelemetryPodTier.TIER_1_DUAL -> AutoTelemetrySlotPresentation.STANDARD
            AutoTelemetryPodTier.TIER_2_SINGLE_SWAP,
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_G_FORCE,
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_ALTIMETER -> {
                if (isCompactLowDpi) AutoTelemetrySlotPresentation.COMPACT else AutoTelemetrySlotPresentation.STANDARD
            }
        }
    }
}

/**
 * Live-only hardware-accelerated Android Auto telemetry gauge view supporting:
 * - Tier 1 Circular G-Force meter with fading comet tail (top row beside `SPEED`/`LIMIT`)
 * - Tier 1 Wide Altimeter elevation line graph (`ALT 245 ft` / `m` on bottom row left of status pill)
 * - Tier 2 Single tap-to-swap gauge tile (`G ⇄` / `ALT ⇄`) when only 1 gauge fits in `Both` mode
 * - Strict no-op hit testing whenever `tapToSwapEnabled == false` (Tier 1 dual, Tier 3 hidden,
 *   single-gauge modes, or `None`)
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
    private var renderMode: AutoTelemetryGaugeRenderMode = AutoTelemetryGaugeRenderMode.COMPACT_TILE
    private var forcedFace: ActiveTelemetryGauge? = null
    private var tapSwapEnabled: Boolean = false

    private var cachedPrimaryText: String = state.formatPrimaryValue(false)
    private var cachedSecondaryText: String = state.formatSecondarySummary(false)

    val isCompactScaled: Boolean get() = isCompactScaledMode
    val currentRenderMode: AutoTelemetryGaugeRenderMode get() = renderMode
    val isTapToSwapEnabled: Boolean get() = tapSwapEnabled

    private val density = context.resources.displayMetrics.density
    private val renderer = TelemetryGaugeCanvasRenderer(
        density = density,
        densityDpi = context.resources.displayMetrics.densityDpi
    )

    private val boxRect = RectF()
    private val pillRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val rightLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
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

    fun configureDisplayRole(
        mode: AutoTelemetryGaugeRenderMode,
        forcedGaugeFace: ActiveTelemetryGauge?,
        tapToSwapEnabled: Boolean
    ) {
        val layoutChanged = this.renderMode != mode
        val faceChanged = this.forcedFace != forcedGaugeFace
        this.renderMode = mode
        this.forcedFace = forcedGaugeFace
        this.tapSwapEnabled = tapToSwapEnabled
        if (faceChanged) {
            refreshCachedLabels()
        }
        if (layoutChanged) {
            requestLayout()
        }
        postInvalidateOnAnimation()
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
        refreshCachedLabels()
        postInvalidateOnAnimation()
    }

    private fun resolveEffectiveFace(): ActiveTelemetryGauge? = forcedFace ?: state.visibleGauge

    private fun refreshCachedLabels() {
        val face = resolveEffectiveFace()
        val effectiveState = if (face != null && face != state.visibleGauge) {
            state.copy(slotMode = TelemetrySlotMode.BOTH, activeGauge = face)
        } else {
            state
        }
        cachedPrimaryText = if (face == ActiveTelemetryGauge.G_FORCE) {
            TelemetryRenderDataHub.formatClampedGForceText(
                latG = effectiveState.currentLateralG,
                longG = effectiveState.currentLongitudinalG,
                combinedG = effectiveState.currentCombinedG
            )
        } else {
            effectiveState.formatPrimaryValue(useMetricUnits)
        }
        cachedSecondaryText = effectiveState.formatSecondarySummary(useMetricUnits)
    }

    /**
     * Exact screen-space hit-test strictly enabled ONLY when [tapToSwapEnabled] is true (Tier 2
     * single shared gauge slot in `Both` mode). Returns `false` in Tier 1 dual display, Tier 3
     * hidden state, single-gauge modes, or `None`.
     */
    fun hitTest(screenX: Float, screenY: Float): Boolean {
        if (!tapSwapEnabled || visibility != VISIBLE || width <= 0 || height <= 0) return false
        var absLeft = left
        var absTop = top
        var p = parent
        while (p is View) {
            if (p.visibility != VISIBLE) return false
            absLeft += p.left - p.scrollX
            absTop += p.top - p.scrollY
            p = p.parent
        }
        val pad = 6f * density
        return screenX in (absLeft - pad)..(absLeft + width + pad) &&
            screenY in (absTop - pad)..(absTop + height + pad)
    }

    companion object {
        const val TIER1_CIRCULAR_G_FORCE_SIZE_DP: Float = 84f
        const val TIER1_CIRCULAR_G_FORCE_COMPACT_SIZE_DP: Float = 72f
        const val TIER1_WIDE_ALTIMETER_MIN_WIDTH_DP: Float = 204f
        const val TIER1_WIDE_ALTIMETER_COMPACT_WIDTH_DP: Float = 152f
        const val TIER1_WIDE_ALTIMETER_HEIGHT_DP: Float = 48f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val (desiredW, desiredH) = when (renderMode) {
            AutoTelemetryGaugeRenderMode.TIER1_CIRCULAR_G_FORCE -> {
                val sizeDp = if (isCompactScaledMode) {
                    TIER1_CIRCULAR_G_FORCE_COMPACT_SIZE_DP
                } else {
                    TIER1_CIRCULAR_G_FORCE_SIZE_DP
                }
                val size = (sizeDp * density).roundToInt()
                size to size
            }
            AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR -> {
                val minWidthDp = if (isCompactScaledMode) {
                    TIER1_WIDE_ALTIMETER_COMPACT_WIDTH_DP
                } else {
                    TIER1_WIDE_ALTIMETER_MIN_WIDTH_DP
                }
                val w = (minWidthDp * density).roundToInt()
                val h = (TIER1_WIDE_ALTIMETER_HEIGHT_DP * density).roundToInt()
                w to h
            }
            AutoTelemetryGaugeRenderMode.COMPACT_TILE -> {
                val sizeDp = if (isCompactScaledMode) {
                    TIER1_CIRCULAR_G_FORCE_COMPACT_SIZE_DP
                } else {
                    TIER1_CIRCULAR_G_FORCE_SIZE_DP
                }
                val w = (sizeDp * density).roundToInt()
                val h = (sizeDp * density).roundToInt()
                w to h
            }
        }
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
        val visibleFace = resolveEffectiveFace() ?: return

        when (renderMode) {
            AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR -> drawWideAltimeterBar(canvas, w, h)
            AutoTelemetryGaugeRenderMode.TIER1_CIRCULAR_G_FORCE -> drawCompactGaugeTile(
                canvas = canvas,
                w = w,
                h = h,
                visibleFace = ActiveTelemetryGauge.G_FORCE,
                showSwapGlyph = false
            )
            AutoTelemetryGaugeRenderMode.COMPACT_TILE -> drawCompactGaugeTile(
                canvas = canvas,
                w = w,
                h = h,
                visibleFace = visibleFace,
                showSwapGlyph = tapSwapEnabled
            )
        }
    }

    private fun drawWideAltimeterBar(canvas: Canvas, w: Float, h: Float) {
        val scale = if (isCompactScaledMode) {
            AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE
        } else {
            AutoHudTextFit.STANDARD_TEXT_SCALE
        }
        val pad = 1.2f * density
        val corner = 9f * density
        boxRect.set(pad, pad, w - pad, h - pad)

        val bgColor = if (isNightTheme) Color.argb(236, 15, 23, 42) else Color.argb(242, 255, 255, 255)
        val accentColor = if (isNightTheme) Color.rgb(16, 185, 129) else Color.rgb(5, 150, 105)
        val primaryTextColor = if (isNightTheme) Color.WHITE else Color.rgb(15, 23, 42)
        val secondaryTextColor = if (isNightTheme) Color.rgb(148, 163, 184) else Color.rgb(71, 85, 105)

        fillPaint.color = bgColor
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)
        strokePaint.strokeWidth = 1.4f * density
        strokePaint.color = accentColor
        canvas.drawRoundRect(boxRect, corner, corner, strokePaint)

        val innerPad = 5.5f * density
        val headerBaseline = innerPad + 8.5f * density
        val altHeader = if (cachedPrimaryText.startsWith("ALT")) {
            cachedPrimaryText
        } else {
            "ALT $cachedPrimaryText"
        }

        labelPaint.color = primaryTextColor
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = altHeader,
            desiredSizePx = 9.8f * density * scale,
            minSizePx = 7.5f * density,
            maxWidthPx = (w * 0.62f - innerPad).coerceAtLeast(24f * density)
        )
        canvas.drawText(altHeader, innerPad, headerBaseline, labelPaint)

        rightLabelPaint.color = secondaryTextColor
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = rightLabelPaint,
            text = cachedSecondaryText,
            desiredSizePx = 8f * density * scale,
            minSizePx = 6.5f * density,
            maxWidthPx = (w * 0.36f - innerPad).coerceAtLeast(18f * density)
        )
        canvas.drawText(cachedSecondaryText, w - innerPad, headerBaseline, rightLabelPaint)

        val graphTop = headerBaseline + 3f * density
        val graphH = (h - graphTop - innerPad * 0.75f).coerceAtLeast(16f * density)
        renderer.drawAltimeterGraph(
            canvas = canvas,
            left = innerPad,
            top = graphTop,
            width = (w - innerPad * 2f).coerceAtLeast(24f * density),
            height = graphH,
            state = state,
            useMetricUnits = useMetricUnits,
            isNight = isNightTheme
        )
    }

    private fun drawCompactGaugeTile(
        canvas: Canvas,
        w: Float,
        h: Float,
        visibleFace: ActiveTelemetryGauge,
        showSwapGlyph: Boolean
    ) {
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

        val innerPad = (if (isCompactScaledMode) 3.8f else 4.5f) * density
        val maxTextW = (w - innerPad * 2f).coerceAtLeast(16f * density)

        val badgeW = 13.5f * density
        val badgeH = 10.5f * density
        val badgeRight = w - innerPad
        val badgeTop = innerPad * 0.72f
        pillRect.set(badgeRight - badgeW, badgeTop, badgeRight, badgeTop + badgeH)
        fillPaint.color = accentColor
        canvas.drawRoundRect(pillRect, 3.2f * density, 3.2f * density, fillPaint)

        centerLabelPaint.color = if (isNightTheme) Color.rgb(11, 17, 30) else Color.WHITE
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = centerLabelPaint,
            text = state.tripMode.code,
            desiredSizePx = 7.4f * density * scale,
            minSizePx = 6f * density,
            maxWidthPx = badgeW - 2f * density
        )
        canvas.drawText(
            state.tripMode.code,
            pillRect.centerX(),
            pillRect.top + badgeH * 0.78f,
            centerLabelPaint
        )

        val headerLabel = if (isGForce) {
            if (showSwapGlyph) "G ⇄" else "G-FORCE"
        } else {
            if (showSwapGlyph) "ALT ⇄" else "ALT"
        }
        labelPaint.color = accentColor
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = headerLabel,
            desiredSizePx = 7.6f * density * scale,
            minSizePx = 5.8f * density,
            maxWidthPx = (w - innerPad * 2.5f - badgeW).coerceAtLeast(14f * density)
        )
        canvas.drawText(headerLabel, innerPad, badgeTop + badgeH * 0.80f, labelPaint)

        val cx = w * 0.5f
        val nowMs = System.currentTimeMillis()
        val contentTop = badgeTop + badgeH + 1.5f * density

        if (isGForce) {
            val availDialH = (h - contentTop - innerPad - 13.5f * density).coerceAtLeast(24f * density)
            val dialSize = minOf(availDialH, w - innerPad * 2f)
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

            monoBoldPaint.color = primaryTextColor
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoBoldPaint,
                text = cachedPrimaryText,
                desiredSizePx = 10.5f * density * scale,
                minSizePx = 8f * density,
                maxWidthPx = maxTextW
            )
            canvas.drawText(cachedPrimaryText, cx, h - innerPad * 0.65f, monoBoldPaint)

            val tailWindowMs = (state.cometTailSeconds * 1000f).roundToInt().toLong()
            if (tailWindowMs > 0L &&
                TelemetryRenderDataHub.cometTrail.size() > 0 &&
                (nowMs - TelemetryRenderDataHub.lastGUpdateMs) <= tailWindowMs + 80L
            ) {
                scheduleTightGaugeRedraw()
            }
        } else {
            monoBoldPaint.color = primaryTextColor
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoBoldPaint,
                text = cachedPrimaryText,
                desiredSizePx = 10.5f * density * scale,
                minSizePx = 8f * density,
                maxWidthPx = maxTextW
            )
            val valBaseline = contentTop + 9.5f * density
            canvas.drawText(cachedPrimaryText, cx, valBaseline, monoBoldPaint)

            val graphTop = valBaseline + 2f * density
            val bottomLabelReserve = 9.5f * density + innerPad * 0.55f
            val graphH = (h - graphTop - bottomLabelReserve).coerceAtLeast(16f * density)
            renderer.drawAltimeterGraph(
                canvas = canvas,
                left = innerPad,
                top = graphTop,
                width = (w - innerPad * 2f).coerceAtLeast(16f * density),
                height = graphH,
                state = state,
                useMetricUnits = useMetricUnits,
                isNight = isNightTheme
            )

            monoSubPaint.color = secondaryTextColor
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = monoSubPaint,
                text = cachedSecondaryText,
                desiredSizePx = 7.2f * density * scale,
                minSizePx = 5.8f * density,
                maxWidthPx = maxTextW
            )
            canvas.drawText(cachedSecondaryText, cx, h - innerPad * 0.5f, monoSubPaint)
        }
    }
}
