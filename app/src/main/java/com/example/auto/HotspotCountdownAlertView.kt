package com.example.auto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.state.ThreatDistanceFormatter
import com.example.state.UpcomingHotspotAlert
import com.example.state.sanitizeFrequencyGhzForBand
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Placement coordination mode for [HotspotCountdownAlertView] in the right-side alert column
 * below `DrivingSessionPanelView` (`SESSION`), strictly constrained to `right <= actionRail.left - 8.dp`.
 */
enum class HotspotRightSidePlacement {
    /** No live radar alert active: render full Hotspot Countdown card directly below `SESSION`. */
    FULL_BELOW_SESSION,
    /** Live radar alert active & vertical clearance permits: render compact single-row silent strip beneath the Radar Card. */
    COMPACT_BELOW_RADAR,
    /** Live radar alert active & vertical space above bottom telemetry pod is too tight: defer to Radar Card. */
    DEFERRED_HIDDEN
}

/**
 * Silent visual flashing hotspot proximity alert view rendered on the right side directly below
 * the Driving Session panel (or as a compact single-row strip beneath the Multi-Bogey Radar Card
 * when vertical clearance permits) when approaching a recorded heatmap hotspot within 0.5 miles.
 *
 * - Strictly silent (zero audio/TTS)
 * - Live countdown using unified distance formatting (`< 1,000 ft` -> `ft`, `>= 1,000 ft` -> `0.1 mi`)
 * - Flashing high-visibility pulse animation automatically managed with visibility/lifecycle
 * - Automatically hidden once the vehicle passes the hotspot or defers to a live Radar Card on tight screens
 */
class HotspotCountdownAlertView(context: Context) : LinearLayout(context) {

    companion object {
        const val APPROACH_THRESHOLD_FEET: Int = 2_640 // 0.5 miles
        const val FULL_CARD_MIN_CLEARANCE_DP: Float = 76f
        const val COMPACT_STRIP_MIN_CLEARANCE_DP: Float = 52f
        const val MAX_CARD_WIDTH_DP: Float = 224f
        const val COMPACT_MAX_CARD_WIDTH_DP: Float = 204f
        const val HOTSPOT_COUNT_DISPLAY_CAP: Int = 20
        const val HEADER_BASE_TEXT_SP: Float = 12f
        const val COMPACT_HEADER_BASE_TEXT_SP: Float = 11f
        const val HEADER_DEFAULT_LETTER_SPACING: Float = 0.03f
        const val MIN_SINGLE_LINE_TEXT_SP: Float = 8.0f

        /**
         * Pure-JVM helper that trims title letter-spacing down to `0f` whenever the natural
         * single-line header width exceeds the available text-column width so `"HOTSPOT AHEAD"`
         * fits cleanly next to the distance badge without mid-word clipping (`"HOTSPOT AHE..."`).
         */
        fun resolveHeaderLetterSpacing(
            naturalTextWidthPx: Float,
            availableWidthPx: Int
        ): Float {
            if (availableWidthPx <= 0 || !naturalTextWidthPx.isFinite()) return 0f
            return if (naturalTextWidthPx > availableWidthPx.toFloat()) 0f else HEADER_DEFAULT_LETTER_SPACING
        }

        fun formatFeetCountdown(distanceFeet: Int): String =
            ThreatDistanceFormatter.formatDistanceFeet(distanceFeet)

        /**
         * Pure-JVM formatter for the HUD hotspot encounter count badge:
         * displays `"20+"` whenever [count] > 20 and `"${count}×"` otherwise (clamped to `>= 1`),
         * leaving underlying Room and Heatmap raw encounter counts untouched.
         */
        fun formatHotspotCountBadge(count: Int): String {
            val safeCount = count.coerceAtLeast(1)
            return if (safeCount > HOTSPOT_COUNT_DISPLAY_CAP) {
                "${HOTSPOT_COUNT_DISPLAY_CAP}+"
            } else {
                "${safeCount}×"
            }
        }

        /**
         * Formats the compact, non-clipping hotspot telemetry subtitle as `<BAND> <FREQ> GHz • <BADGE>`
         * (e.g., `MRCD 24.119 GHz • 7×`, `Ka 35.074 GHz • 20+`, or `Laser • 4×` when frequency is absent)
         * matching the R8w and active radar alert card 3-decimal frequency precision.
         * Drops the redundant street name already displayed on the top-left HUD card so zero
         * mid-word clipping occurs on SYNC 4A and compact SYNC 3 displays.
         */
        fun formatCompactHotspotSubtitle(
            band: com.example.state.RadarBand,
            frequencyGhz: Double?,
            encounterCount: Int
        ): String {
            val validFreqGhz = sanitizeFrequencyGhzForBand(band, frequencyGhz)
            val freqPart = validFreqGhz?.let { String.format(Locale.US, " %.3f GHz", it) }.orEmpty()
            val countBadge = formatHotspotCountBadge(encounterCount)
            return "${band.displayName}$freqPart • $countBadge"
        }

        /**
         * Pure placement coordinator resolving whether the Hotspot Countdown should appear full-size
         * directly below `SESSION`, stack as a compact silent strip beneath the active Radar Card
         * (or below `SESSION` on short viewports), or defer cleanly so nothing overlaps the
         * bottom-right telemetry pod.
         */
        fun resolveRightSidePlacement(
            hasActiveHotspot: Boolean,
            radarCardVisible: Boolean,
            radarCardBottomPx: Int,
            bottomPodTopPx: Int,
            density: Float,
            sessionBottomPx: Int = 0
        ): HotspotRightSidePlacement {
            if (!hasActiveHotspot || radarCardVisible) return HotspotRightSidePlacement.DEFERRED_HIDDEN
            val safeDensity = density.coerceAtLeast(1f)
            val compactMinPx = (COMPACT_STRIP_MIN_CLEARANCE_DP * safeDensity).roundToInt()
            val anchorBottomPx = if (sessionBottomPx > 0) sessionBottomPx else radarCardBottomPx
            if (bottomPodTopPx > 0 && anchorBottomPx > 0) {
                val fullMinPx = (FULL_CARD_MIN_CLEARANCE_DP * safeDensity).roundToInt()
                val availablePx = bottomPodTopPx - anchorBottomPx
                return when {
                    availablePx >= fullMinPx -> HotspotRightSidePlacement.FULL_BELOW_SESSION
                    availablePx >= compactMinPx -> HotspotRightSidePlacement.COMPACT_BELOW_RADAR
                    else -> HotspotRightSidePlacement.DEFERRED_HIDDEN
                }
            }
            return HotspotRightSidePlacement.FULL_BELOW_SESSION
        }

        /**
         * Resolves the right margin in pixels from the surface right edge using [metrics] so
         * [HotspotCountdownAlertView] strictly maintains a `>= 8.dp` horizontal gap from
         * [AutoRightActionRailView] when the right rail is visible.
         */
        fun computeRightMarginFromRailPx(
            metrics: AutoViewportMetrics,
            actionRailLeftPx: Int = 0,
            actionRailWidthPx: Int = 0,
            isRailVisible: Boolean = true
        ): Int = metrics.computeRightAlertRightMarginPx(
            actionRailLeftPx = actionRailLeftPx,
            actionRailWidthPx = actionRailWidthPx,
            isRailVisible = isRailVisible
        )
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()
    private var viewportMaxWidthOverridePx: Int = 0
    val maxCardWidthPx: Int
        get() {
            val baseDp = if (isCompactLowDpiMode) COMPACT_MAX_CARD_WIDTH_DP else MAX_CARD_WIDTH_DP
            val mult = AutoHudTextFit.resolveTopBoxWidthMultiplier(topHudFontScale)
            val desiredPx = dp(baseDp * mult)
            return if (viewportMaxWidthOverridePx > 0) minOf(desiredPx, viewportMaxWidthOverridePx) else desiredPx
        }

    fun applyViewportRightClearance(
        metrics: AutoViewportMetrics,
        actionRailLeftPx: Int = 0,
        actionRailWidthPx: Int = 0,
        isRailVisible: Boolean = true,
        containerWidthPx: Int = 0
    ) {
        val nextMaxW = metrics.computeRightAlertMaxWidthPx(
            actionRailLeftPx = actionRailLeftPx,
            actionRailWidthPx = actionRailWidthPx,
            isRailVisible = isRailVisible,
            viewDensity = density,
            containerWidthPx = containerWidthPx
        )
        if (viewportMaxWidthOverridePx != nextMaxW) {
            viewportMaxWidthOverridePx = nextMaxW
            requestLayout()
        }
    }

    private val cardDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }
    private val countdownPillDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(9f).toFloat()
    }

    private val textCol: LinearLayout
    private val headerView: TextView
    private val subtitleView: TextView
    private val countdownView: TextView

    private var isNight: Boolean = true
    private var isCompactStripMode: Boolean = false
    private var isCompactLowDpiMode: Boolean = false
    private var topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE
    private var staticHighContrastMode: Boolean = false
    private var flashFraction: Float = 1f
    private var pulseAnimator: ValueAnimator? = null
    private val textFitPaint = Paint()

    val headerText: String get() = headerView.text.toString()
    val subtitleText: String get() = subtitleView.text.toString()
    val countdownText: String get() = countdownView.text.toString()
    val isFlashingActive: Boolean get() = pulseAnimator?.isRunning == true
    val isStaticHighContrastMode: Boolean get() = staticHighContrastMode
    val isCompactStrip: Boolean get() = isCompactStripMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val currentTopHudFontScale: Float get() = topHudFontScale

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
        elevation = dp(7f).toFloat()
        clipChildren = true
        clipToPadding = true
        background = cardDrawable

        textCol = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                val availW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0) {
                    if (isCompactStripMode) {
                        fitSingleLineHotspotText(
                            textView = headerView,
                            baseSp = COMPACT_HEADER_BASE_TEXT_SP,
                            availWidthPx = availW,
                            trimLetterSpacingWhenTight = true
                        )
                    } else {
                        fitSingleLineHotspotText(
                            textView = headerView,
                            baseSp = HEADER_BASE_TEXT_SP,
                            availWidthPx = availW,
                            trimLetterSpacingWhenTight = true
                        )
                        if (subtitleView.visibility == View.VISIBLE) {
                            fitSingleLineHotspotText(
                                textView = subtitleView,
                                baseSp = 11.5f,
                                availWidthPx = availW
                            )
                        }
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            }
        }

        headerView = TextView(context).apply {
            text = "HOTSPOT AHEAD"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, HEADER_BASE_TEXT_SP)
            letterSpacing = HEADER_DEFAULT_LETTER_SPACING
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            isSingleLine = true
            ellipsize = null
        }

        subtitleView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        textCol.addView(headerView)
        textCol.addView(subtitleView)

        countdownView = TextView(context).apply {
            text = "0 ft"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
            setPadding(dp(7f), dp(4f), dp(7f), dp(4f))
            background = countdownPillDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        addView(textCol)
        addView(countdownView)
        applyFlashFrame(1f)
    }

    fun setStaticHighContrastMode(enabled: Boolean) {
        if (staticHighContrastMode == enabled) return
        staticHighContrastMode = enabled
        if (enabled) {
            stopFlashing()
            applyFlashFrame(1f)
        } else if (visibility == View.VISIBLE) {
            startFlashingIfVisible()
        }
    }

    fun setCompactStripMode(compact: Boolean) {
        if (isCompactStripMode == compact) return
        isCompactStripMode = compact
        applyDensityStyling()
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        applyDensityStyling()
    }

    fun setTopHudFontScale(scale: Float) {
        val snapped = com.example.state.TopHudFontScale.snap(scale)
        if (kotlin.math.abs(topHudFontScale - snapped) < 0.001f) return
        topHudFontScale = snapped
        applyDensityStyling()
    }

    private fun applyDensityStyling() {
        val compact = isCompactStripMode
        val lowDpi = isCompactLowDpiMode
        val fontScale = topHudFontScale
        if (compact) {
            cardDrawable.cornerRadius = dp(10f).toFloat()
            countdownPillDrawable.cornerRadius = dp(7f).toFloat()
            setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
            subtitleView.visibility = View.GONE
            AutoHudTextFit.applyScaledSingleLineText(
                headerView,
                COMPACT_HEADER_BASE_TEXT_SP,
                isCompactLowDpi = lowDpi,
                topHudFontScale = fontScale
            )
            headerView.letterSpacing = HEADER_DEFAULT_LETTER_SPACING
            headerView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(countdownView, 12.5f, isCompactLowDpi = lowDpi, topHudFontScale = fontScale)
            countdownView.ellipsize = null
            countdownView.setPadding(dp(6f), dp(3f), dp(6f), dp(3f))
        } else {
            cardDrawable.cornerRadius = dp(14f).toFloat()
            countdownPillDrawable.cornerRadius = dp(9f).toFloat()
            val hPad = if (lowDpi) dp(8f) else dp(10f)
            val vPad = if (lowDpi) dp(6f) else dp(7f)
            setPadding(hPad, vPad, hPad, vPad)
            subtitleView.visibility = View.VISIBLE
            AutoHudTextFit.applyScaledSingleLineText(
                headerView,
                HEADER_BASE_TEXT_SP,
                isCompactLowDpi = lowDpi,
                topHudFontScale = fontScale
            )
            headerView.letterSpacing = HEADER_DEFAULT_LETTER_SPACING
            headerView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(subtitleView, 11.5f, isCompactLowDpi = lowDpi, topHudFontScale = fontScale)
            subtitleView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(countdownView, 14.5f, isCompactLowDpi = lowDpi, topHudFontScale = fontScale)
            countdownView.ellipsize = null
            countdownView.setPadding(dp(7f), dp(4f), dp(7f), dp(4f))
        }
        requestLayout()
    }

    private fun fitSingleLineHotspotText(
        textView: TextView,
        baseSp: Float,
        availWidthPx: Int,
        trimLetterSpacingWhenTight: Boolean = false
    ) {
        val label = textView.text?.toString().orEmpty()
        if (label.isEmpty() || availWidthPx <= 0) return
        val effectiveScale = AutoHudTextFit.resolveEffectiveTopHudFontScale(
            topHudFontScale = topHudFontScale,
            isCompactLowDpi = isCompactLowDpiMode
        )
        val desiredPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            baseSp * effectiveScale,
            resources.displayMetrics
        )
        val minPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            MIN_SINGLE_LINE_TEXT_SP,
            resources.displayMetrics
        ).coerceAtMost(desiredPx)
        textFitPaint.set(textView.paint)
        if (trimLetterSpacingWhenTight) {
            textFitPaint.textSize = desiredPx
            textFitPaint.letterSpacing = HEADER_DEFAULT_LETTER_SPACING
            val naturalWidthPx = textFitPaint.measureText(label)
            val targetSpacing = resolveHeaderLetterSpacing(
                naturalTextWidthPx = naturalWidthPx,
                availableWidthPx = availWidthPx
            )
            if (kotlin.math.abs(textView.letterSpacing - targetSpacing) > 0.001f) {
                textView.letterSpacing = targetSpacing
            }
            textFitPaint.letterSpacing = targetSpacing
        }
        val fittedPx = AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = textFitPaint,
            text = label,
            desiredSizePx = desiredPx,
            minSizePx = minPx,
            maxWidthPx = availWidthPx.toFloat()
        )
        if (kotlin.math.abs(textView.textSize - fittedPx) > 0.4f) {
            textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, fittedPx)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = maxCardWidthPx
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val constrainedWidthSpec = when (mode) {
            MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(minOf(size, maxW), MeasureSpec.EXACTLY)
            MeasureSpec.AT_MOST -> MeasureSpec.makeMeasureSpec(minOf(size, maxW), MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST)
        }
        super.onMeasure(constrainedWidthSpec, heightMeasureSpec)
    }

    fun updateAlert(
        alert: UpcomingHotspotAlert,
        isNight: Boolean,
        compactStrip: Boolean = isCompactStripMode
    ) {
        this.isNight = isNight
        if (isCompactStripMode != compactStrip) {
            isCompactStripMode = compactStrip
            applyDensityStyling()
        }
        val c = alert.cluster
        val subtitle = formatCompactHotspotSubtitle(
            band = c.dominantBand,
            frequencyGhz = c.dominantFrequencyGhz,
            encounterCount = c.encounterCount
        )
        val feetText = formatFeetCountdown(alert.distanceFeet)

        val desiredHeader = if (isCompactStripMode) {
            subtitle
        } else {
            "HOTSPOT AHEAD"
        }
        if (headerView.text != desiredHeader) headerView.text = desiredHeader
        if (subtitleView.text != subtitle) subtitleView.text = subtitle
        if (countdownView.text != feetText) countdownView.text = feetText
        contentDescription = "Hotspot ahead in $feetText, $subtitle"
        applyFlashFrame(if (staticHighContrastMode) 1f else flashFraction)
        startFlashingIfVisible()
    }

    fun startFlashingIfVisible() {
        if (visibility != View.VISIBLE || staticHighContrastMode) {
            stopFlashing()
            if (staticHighContrastMode) {
                applyFlashFrame(1f)
            }
            return
        }
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                applyFlashFrame(anim.animatedValue as Float)
            }
            start()
        }
    }

    fun stopFlashing() {
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    override fun setVisibility(visibility: Int) {
        val changed = this.visibility != visibility
        super.setVisibility(visibility)
        if (changed) {
            if (visibility == View.VISIBLE) {
                startFlashingIfVisible()
            } else {
                stopFlashing()
            }
        }
    }

    override fun onDetachedFromWindow() {
        stopFlashing()
        super.onDetachedFromWindow()
    }

    private fun applyFlashFrame(fraction: Float) {
        flashFraction = fraction.coerceIn(0f, 1f)
        val strokeWidthPx = dp(if (isCompactStripMode) 1.4f + 0.8f * flashFraction else 1.8f + 1.2f * flashFraction)
            .coerceAtLeast(1)
        if (isNight) {
            val r = (48 + 92 * flashFraction).roundToInt()
            val g = (14 + 12 * flashFraction).roundToInt()
            val b = (22 + 12 * flashFraction).roundToInt()
            cardDrawable.setColor(Color.argb(242, r, g, b))
            val borderColor = blendColor(Color.rgb(245, 158, 11), Color.rgb(255, 59, 92), flashFraction)
            cardDrawable.setStroke(strokeWidthPx, borderColor)
            headerView.setTextColor(blendColor(Color.rgb(253, 224, 71), Color.WHITE, flashFraction))
            subtitleView.setTextColor(Color.rgb(254, 202, 202))
            countdownPillDrawable.setColor(blendColor(Color.rgb(185, 28, 28), Color.rgb(239, 68, 68), flashFraction))
            countdownView.setTextColor(Color.WHITE)
        } else {
            val r = 254
            val g = (242 - 34 * flashFraction).roundToInt()
            val b = (242 - 34 * flashFraction).roundToInt()
            cardDrawable.setColor(Color.argb(248, r, g, b))
            val borderColor = blendColor(Color.rgb(217, 119, 6), Color.rgb(220, 38, 38), flashFraction)
            cardDrawable.setStroke(strokeWidthPx, borderColor)
            headerView.setTextColor(Color.rgb(153, 27, 27))
            subtitleView.setTextColor(Color.rgb(127, 29, 29))
            countdownPillDrawable.setColor(blendColor(Color.rgb(185, 28, 28), Color.rgb(220, 38, 38), flashFraction))
            countdownView.setTextColor(Color.WHITE)
        }
    }

    private fun blendColor(from: Int, to: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * f).roundToInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * f).roundToInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).roundToInt()
        return Color.rgb(r, g, b)
    }
}
