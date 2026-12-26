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
import com.example.theme.RuntimeThemeResolver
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
    private const val TIER1_DUAL_MIN_VISIBLE_HEIGHT_DP = 332f
    const val COMPACT_HEIGHT_POD_COLLAPSE_THRESHOLD_DP = 420f
    const val POD_RECLAIMED_FOOTER_HEIGHT_DP = 28f
    const val POD_INTER_TILE_GAP_DP = 8f
    private const val ALTIMETER_ROW_PILL_AND_GAP_DP = 54f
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
        density: Float,
        isCompactHeightViewport: Boolean = isCompactLowDpi,
        maxRightClusterWidthPx: Int = 0
    ): AutoTelemetryPodTier {
        if (!slotMode.isEnabled || !showOnAndroidAuto) {
            return AutoTelemetryPodTier.TIER_3_HIDDEN
        }
        val safeDensity = density.coerceAtLeast(1f)
        if (isCompactHeightViewport) {
            val minCompactVisibleHeightPx = (COMPACT_HEIGHT_POD_COLLAPSE_THRESHOLD_DP * safeDensity).roundToInt()
            if (availableVisibleHeightPx <= 0 || availableVisibleHeightPx < minCompactVisibleHeightPx) {
                return AutoTelemetryPodTier.TIER_3_HIDDEN
            }
        }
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

        val baseTier = when (slotMode) {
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
                        ((AutoTelemetryGaugeView.TIER1_WIDE_ALTIMETER_COMPACT_WIDTH_DP + ALTIMETER_ROW_PILL_AND_GAP_DP) *
                            safeDensity).roundToInt()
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

        if (maxRightClusterWidthPx <= 0 || baseTier == AutoTelemetryPodTier.TIER_3_HIDDEN) {
            return baseTier
        }

        val effSpeedLimitWidthPx = if (speedLimitWidthPx > 0) {
            speedLimitWidthPx
        } else {
            val tileW = if (isCompactLowDpi) {
                HudSpeedRadarGaugeView.COMPACT_TILE_WIDTH_DP
            } else {
                HudSpeedRadarGaugeView.STANDARD_TILE_WIDTH_DP
            }
            val gap = if (isCompactLowDpi) {
                HudSpeedRadarGaugeView.COMPACT_TILE_GAP_DP
            } else {
                HudSpeedRadarGaugeView.STANDARD_TILE_GAP_DP
            }
            ((tileW * 2f + gap) * safeDensity).roundToInt()
        }
        val interTileGapPx = (POD_INTER_TILE_GAP_DP * safeDensity).roundToInt()
        val singleGaugeTileWidthPx = ((if (isCompactLowDpi) {
            AutoTelemetryGaugeView.TIER1_CIRCULAR_G_FORCE_COMPACT_SIZE_DP
        } else {
            AutoTelemetryGaugeView.TIER1_CIRCULAR_G_FORCE_SIZE_DP
        }) * safeDensity).roundToInt()
        val tier2RightPodWidthPx = effSpeedLimitWidthPx + singleGaugeTileWidthPx + interTileGapPx

        val tier1GForceTileWidthPx =
            (AutoTelemetryGaugeView.TIER1_CIRCULAR_G_FORCE_SIZE_DP * safeDensity).roundToInt()
        val tier1TopRowWidthPx = effSpeedLimitWidthPx + tier1GForceTileWidthPx + interTileGapPx
        val tier1BottomRowWidthPx =
            ((AutoTelemetryGaugeView.TIER1_WIDE_ALTIMETER_MIN_WIDTH_DP + ALTIMETER_ROW_PILL_AND_GAP_DP) *
                safeDensity).roundToInt()
        val tier1MaxRowWidthPx = maxOf(tier1TopRowWidthPx, tier1BottomRowWidthPx)

        return when (baseTier) {
            AutoTelemetryPodTier.TIER_3_HIDDEN -> AutoTelemetryPodTier.TIER_3_HIDDEN
            AutoTelemetryPodTier.TIER_1_DUAL -> when {
                tier1MaxRowWidthPx <= maxRightClusterWidthPx -> AutoTelemetryPodTier.TIER_1_DUAL
                singleFits && !isCompactLowDpi && tier2RightPodWidthPx <= maxRightClusterWidthPx ->
                    AutoTelemetryPodTier.TIER_2_SINGLE_SWAP
                else -> AutoTelemetryPodTier.TIER_3_HIDDEN
            }
            AutoTelemetryPodTier.TIER_2_SINGLE_SWAP,
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_G_FORCE -> {
                if (tier2RightPodWidthPx <= maxRightClusterWidthPx) {
                    baseTier
                } else {
                    AutoTelemetryPodTier.TIER_3_HIDDEN
                }
            }
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_ALTIMETER -> {
                val requiredAltPodWidthPx = if (isCompactLowDpi) {
                    val minCompactAltRowPx =
                        ((AutoTelemetryGaugeView.TIER1_WIDE_ALTIMETER_COMPACT_WIDTH_DP + ALTIMETER_ROW_PILL_AND_GAP_DP) *
                            safeDensity).roundToInt()
                    maxOf(tier2RightPodWidthPx, minCompactAltRowPx)
                } else {
                    tier2RightPodWidthPx
                }
                if (requiredAltPodWidthPx <= maxRightClusterWidthPx) {
                    baseTier
                } else {
                    AutoTelemetryPodTier.TIER_3_HIDDEN
                }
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
        density: Float,
        isCompactHeightViewport: Boolean = isCompactLowDpi,
        maxRightClusterWidthPx: Int = 0
    ): AutoTelemetrySlotPresentation {
        val tier = resolvePodTier(
            slotMode = slotMode,
            showOnAndroidAuto = showOnAndroidAuto,
            isCompactLowDpi = isCompactLowDpi,
            availableBottomRowWidthPx = availableBottomRowWidthPx,
            bottomLeftWidthPx = bottomLeftWidthPx,
            speedLimitWidthPx = speedRadarWidthPx,
            availableVisibleHeightPx = if (isCompactLowDpi) 320 else 720,
            density = density,
            isCompactHeightViewport = isCompactHeightViewport,
            maxRightClusterWidthPx = maxRightClusterWidthPx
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
    private var isBanditMode: Boolean = false
    private var lastThemeSignature: String = ""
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
    internal val canvasRenderer: TelemetryGaugeCanvasRenderer get() = renderer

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
        val runtime = RuntimeThemeResolver.current()
        val nextBandit = runtime.isBanditOverride
        val nextThemeSig = runtime.signature
        if (nextState == state &&
            useMetricUnits == this.useMetricUnits &&
            isNight == this.isNightTheme &&
            nextBandit == this.isBanditMode &&
            nextThemeSig == this.lastThemeSignature
        ) {
            return
        }
        this.state = nextState
        this.useMetricUnits = useMetricUnits
        this.isNightTheme = isNight
        this.isBanditMode = nextBandit
        this.lastThemeSignature = nextThemeSig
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
        var absLeft = left.toFloat()
        var absTop = top.toFloat()
        var p = parent
        while (p is View) {
            if (p.visibility != VISIBLE) return false
            absLeft += p.left - p.scrollX + p.translationX
            absTop += p.top - p.scrollY + p.translationY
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

    private fun adaptDayAccent(argb: Int): Int {
        val r = Color.red(argb)
        val g = Color.green(argb)
        val b = Color.blue(argb)
        val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        return if (luma > 0.6f) {
            Color.rgb((r * 0.54f).roundToInt(), (g * 0.54f).roundToInt(), (b * 0.54f).roundToInt())
        } else {
            Color.rgb(r, g, b)
        }
    }

    private fun drawWideAltimeterBar(canvas: Canvas, w: Float, h: Float) {
        val runtimeTheme = RuntimeThemeResolver.current()
        val isBandit = runtimeTheme.isBanditOverride
        val isCustom = !isBandit && runtimeTheme.isCustomOrNonDefaultActive
        val effectiveNight = isNightTheme || isBandit
        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(244, 9, 9, 11) // #09090B

        val scale = if (isCompactScaledMode) {
            AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE
        } else {
            AutoHudTextFit.STANDARD_TEXT_SCALE
        }
        val pad = 1.2f * density
        val corner = (if (isCustom) runtimeTheme.cornerRadiusDp.toFloat().coerceAtMost(14f) else 9f) * density
        boxRect.set(pad, pad, w - pad, h - pad)

        val bgColor = when {
            isBandit -> banditGlossBlack
            isCustom && isNightTheme -> Color.argb(
                238,
                Color.red(runtimeTheme.cardSurfaceArgb),
                Color.green(runtimeTheme.cardSurfaceArgb),
                Color.blue(runtimeTheme.cardSurfaceArgb)
            )
            isNightTheme -> Color.argb(236, 15, 23, 42)
            else -> Color.argb(242, 255, 255, 255)
        }
        val accentColor = when {
            isBandit -> banditGold
            isCustom -> if (isNightTheme) runtimeTheme.altimeterLineArgb else adaptDayAccent(runtimeTheme.altimeterLineArgb)
            isNightTheme -> Color.rgb(16, 185, 129)
            else -> Color.rgb(5, 150, 105)
        }
        val borderColor = when {
            isBandit -> banditGold
            isCustom && isNightTheme -> runtimeTheme.borderArgb
            else -> accentColor
        }
        val primaryTextColor = if (effectiveNight) Color.WHITE else Color.rgb(15, 23, 42)
        val secondaryTextColor = when {
            isBandit -> Color.rgb(245, 226, 168)
            isNightTheme -> Color.rgb(226, 232, 240)
            else -> Color.rgb(15, 23, 42)
        }

        fillPaint.color = bgColor
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)
        strokePaint.strokeWidth = when {
            isBandit -> 2.5f * density
            isCustom -> runtimeTheme.borderWidthDp * density
            else -> 1.4f * density
        }
        strokePaint.color = borderColor
        canvas.drawRoundRect(boxRect, corner, corner, strokePaint)

        val innerPad = 5.5f * density
        val headerBaseline = innerPad + 8.5f * density
        val altHeader = if (cachedPrimaryText.startsWith("ALT")) {
            cachedPrimaryText
        } else {
            "ALT $cachedPrimaryText"
        }

        labelPaint.color = if (isBandit) banditGold else primaryTextColor
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = altHeader,
            desiredSizePx = 9.8f * density * scale,
            minSizePx = 7.5f * density,
            maxWidthPx = (w * 0.60f - innerPad).coerceAtLeast(24f * density)
        )
        canvas.drawText(altHeader, innerPad, headerBaseline, labelPaint)

        rightLabelPaint.color = secondaryTextColor
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = rightLabelPaint,
            text = cachedSecondaryText,
            desiredSizePx = 8.6f * density * scale,
            minSizePx = 6.8f * density,
            maxWidthPx = (w * 0.38f - innerPad).coerceAtLeast(18f * density)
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
            isNight = effectiveNight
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
        val runtimeTheme = RuntimeThemeResolver.current()
        val isBandit = runtimeTheme.isBanditOverride
        val isCustom = !isBandit && runtimeTheme.isCustomOrNonDefaultActive
        val effectiveNight = isNightTheme || isBandit
        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(244, 9, 9, 11) // #09090B

        val scale = if (isCompactScaledMode) {
            AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE
        } else {
            AutoHudTextFit.STANDARD_TEXT_SCALE
        }

        val pad = 1.5f * density
        val corner = (if (isCustom) runtimeTheme.cornerRadiusDp.toFloat().coerceAtMost(14f) else 9f) * density
        boxRect.set(pad, pad, w - pad, h - pad)

        val bgColor = when {
            isBandit -> banditGlossBlack
            isCustom && isNightTheme -> Color.argb(
                238,
                Color.red(runtimeTheme.cardSurfaceArgb),
                Color.green(runtimeTheme.cardSurfaceArgb),
                Color.blue(runtimeTheme.cardSurfaceArgb)
            )
            isNightTheme -> Color.argb(236, 15, 23, 42)
            else -> Color.argb(242, 255, 255, 255)
        }
        val accentColor = when {
            isBandit -> banditGold
            isCustom && isGForce -> if (isNightTheme) runtimeTheme.gForceTrailArgb else adaptDayAccent(runtimeTheme.gForceTrailArgb)
            isCustom -> if (isNightTheme) runtimeTheme.altimeterLineArgb else adaptDayAccent(runtimeTheme.altimeterLineArgb)
            isGForce -> if (isNightTheme) Color.rgb(56, 189, 248) else Color.rgb(2, 132, 199)
            else -> if (isNightTheme) Color.rgb(16, 185, 129) else Color.rgb(5, 150, 105)
        }
        val borderColor = when {
            isBandit -> banditGold
            isCustom && isNightTheme -> runtimeTheme.borderArgb
            else -> accentColor
        }
        val primaryTextColor = if (effectiveNight) Color.WHITE else Color.rgb(15, 23, 42)
        val secondaryTextColor = when {
            isBandit -> Color.rgb(245, 226, 168)
            isNightTheme -> Color.rgb(226, 232, 240)
            else -> Color.rgb(15, 23, 42)
        }

        fillPaint.color = bgColor
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)
        strokePaint.strokeWidth = when {
            isBandit -> 2.5f * density
            isCustom -> runtimeTheme.borderWidthDp * density
            else -> 1.5f * density
        }
        strokePaint.color = borderColor
        canvas.drawRoundRect(boxRect, corner, corner, strokePaint)

        val cx = w * 0.5f
        val nowMs = System.currentTimeMillis()

        if (isGForce) {
            val fullBleedW = (w - pad * 2f).coerceAtLeast(16f * density)
            val fullBleedH = (h - pad * 2f).coerceAtLeast(16f * density)
            renderer.drawGForceDial(
                canvas = canvas,
                left = pad,
                top = pad,
                width = fullBleedW,
                height = fullBleedH,
                state = state,
                isNight = effectiveNight,
                nowMs = nowMs,
                showCornerOverlays = true,
                showSwapGlyph = showSwapGlyph,
                liveGTextOverride = cachedPrimaryText
            )
            strokePaint.strokeWidth = when {
                isBandit -> 2.5f * density
                isCustom -> runtimeTheme.borderWidthDp * density
                else -> 1.5f * density
            }
            strokePaint.color = borderColor
            canvas.drawRoundRect(boxRect, corner, corner, strokePaint)

            val tailWindowMs = (state.cometTailSeconds * 1000f).roundToInt().toLong()
            if (tailWindowMs > 0L &&
                TelemetryRenderDataHub.cometTrail.size() > 0 &&
                (nowMs - TelemetryRenderDataHub.lastGUpdateMs) <= tailWindowMs + 80L
            ) {
                scheduleTightGaugeRedraw()
            }
            return
        }

        val innerPad = (if (isCompactScaledMode) 3.8f else 4.5f) * density
        val maxTextW = (w - innerPad * 2f).coerceAtLeast(16f * density)

        val badgeW = 13.5f * density
        val badgeH = 10.5f * density
        val badgeRight = w - innerPad
        val badgeTop = innerPad * 0.72f
        pillRect.set(badgeRight - badgeW, badgeTop, badgeRight, badgeTop + badgeH)
        fillPaint.color = accentColor
        canvas.drawRoundRect(pillRect, 3.2f * density, 3.2f * density, fillPaint)

        centerLabelPaint.color = if (effectiveNight) Color.rgb(9, 9, 11) else Color.WHITE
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

        val headerLabel = if (showSwapGlyph) "ALT ⇄" else "ALT"
        labelPaint.color = accentColor
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = headerLabel,
            desiredSizePx = 7.6f * density * scale,
            minSizePx = 5.8f * density,
            maxWidthPx = (w - innerPad * 2.5f - badgeW).coerceAtLeast(14f * density)
        )
        canvas.drawText(headerLabel, innerPad, badgeTop + badgeH * 0.80f, labelPaint)

        val contentTop = badgeTop + badgeH + 1.5f * density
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
            isNight = effectiveNight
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
