package com.example.auto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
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
        const val COMPACT_STRIP_MIN_CLEARANCE_DP: Float = 52f

        fun formatFeetCountdown(distanceFeet: Int): String =
            ThreatDistanceFormatter.formatDistanceFeet(distanceFeet)

        /**
         * Pure placement coordinator resolving whether the Hotspot Countdown should appear full-size
         * directly below `SESSION`, stack as a compact silent strip beneath the active Radar Card,
         * or defer cleanly to the Radar Card so nothing overlaps the bottom-right telemetry pod.
         */
        fun resolveRightSidePlacement(
            hasActiveHotspot: Boolean,
            radarCardVisible: Boolean,
            radarCardBottomPx: Int,
            bottomPodTopPx: Int,
            density: Float
        ): HotspotRightSidePlacement {
            if (!hasActiveHotspot) return HotspotRightSidePlacement.DEFERRED_HIDDEN
            if (!radarCardVisible) return HotspotRightSidePlacement.FULL_BELOW_SESSION
            val safeDensity = density.coerceAtLeast(1f)
            val minNeededPx = (COMPACT_STRIP_MIN_CLEARANCE_DP * safeDensity).roundToInt()
            // If layout has not measured bottomPodTopPx yet, allow compact strip unless explicitly tight.
            if (bottomPodTopPx <= 0 || radarCardBottomPx <= 0) {
                return HotspotRightSidePlacement.COMPACT_BELOW_RADAR
            }
            val verticalClearancePx = bottomPodTopPx - radarCardBottomPx
            return if (verticalClearancePx >= minNeededPx) {
                HotspotRightSidePlacement.COMPACT_BELOW_RADAR
            } else {
                HotspotRightSidePlacement.DEFERRED_HIDDEN
            }
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val cardDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }
    private val countdownPillDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }

    private val textCol: LinearLayout
    private val headerView: TextView
    private val subtitleView: TextView
    private val countdownView: TextView

    private var isNight: Boolean = true
    private var isCompactStripMode: Boolean = false
    private var isCompactLowDpiMode: Boolean = false
    private var flashFraction: Float = 1f
    private var pulseAnimator: ValueAnimator? = null

    val headerText: String get() = headerView.text.toString()
    val subtitleText: String get() = subtitleView.text.toString()
    val countdownText: String get() = countdownView.text.toString()
    val isFlashingActive: Boolean get() = pulseAnimator?.isRunning == true
    val isCompactStrip: Boolean get() = isCompactStripMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        elevation = dp(7f).toFloat()
        background = cardDrawable

        textCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            }
        }

        headerView = TextView(context).apply {
            text = "HOTSPOT AHEAD"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            letterSpacing = 0.05f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        subtitleView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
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

    private fun applyDensityStyling() {
        val compact = isCompactStripMode
        val lowDpi = isCompactLowDpiMode
        if (compact) {
            cardDrawable.cornerRadius = dp(10f).toFloat()
            countdownPillDrawable.cornerRadius = dp(7f).toFloat()
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            subtitleView.visibility = View.GONE
            AutoHudTextFit.applyScaledSingleLineText(headerView, 11.5f, isCompactLowDpi = lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(countdownView, 13f, isCompactLowDpi = lowDpi)
            countdownView.setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
        } else {
            cardDrawable.cornerRadius = dp(14f).toFloat()
            countdownPillDrawable.cornerRadius = dp(10f).toFloat()
            val hPad = if (lowDpi) dp(9f) else dp(12f)
            val vPad = if (lowDpi) dp(6f) else dp(8f)
            setPadding(hPad, vPad, hPad, vPad)
            subtitleView.visibility = View.VISIBLE
            AutoHudTextFit.applyScaledSingleLineText(headerView, 13.5f, isCompactLowDpi = lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(subtitleView, 12f, isCompactLowDpi = lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(countdownView, 17f, isCompactLowDpi = lowDpi)
            countdownView.setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
        }
        requestLayout()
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
        val freqPart = c.dominantFrequencyGhz?.let { String.format(Locale.US, " %.1f", it) }.orEmpty()
        val roadPart = c.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        val subtitle = "${c.dominantBand.displayName}$freqPart (${c.encounterCount} prior)$roadPart"
        val feetText = formatFeetCountdown(alert.distanceFeet)

        val desiredHeader = if (isCompactStripMode) {
            "HOTSPOT • ${c.dominantBand.displayName}$freqPart"
        } else {
            "HOTSPOT AHEAD"
        }
        if (headerView.text != desiredHeader) headerView.text = desiredHeader
        if (subtitleView.text != subtitle) subtitleView.text = subtitle
        if (countdownView.text != feetText) countdownView.text = feetText
        contentDescription = "Hotspot ahead in $feetText, $subtitle"
        applyFlashFrame(flashFraction)
        startFlashingIfVisible()
    }

    fun startFlashingIfVisible() {
        if (visibility != View.VISIBLE) {
            stopFlashing()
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
