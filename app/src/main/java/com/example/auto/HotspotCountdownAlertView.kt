package com.example.auto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.state.UpcomingHotspotAlert
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Silent visual flashing hotspot proximity alert box rendered directly below the Driving Session
 * panel when approaching a recorded heatmap hotspot within 0.5 miles (2,640 ft).
 *
 * - Strictly silent (zero audio/TTS)
 * - Live countdown in feet updated continuously from GPS
 * - Flashing high-visibility pulse animation automatically managed with visibility/lifecycle
 * - Automatically hidden once the vehicle passes the hotspot
 */
class HotspotCountdownAlertView(context: Context) : LinearLayout(context) {

    companion object {
        const val APPROACH_THRESHOLD_FEET: Int = 2_640 // 0.5 miles

        fun formatFeetCountdown(distanceFeet: Int): String {
            val safe = distanceFeet.coerceAtLeast(0)
            val formatted = NumberFormat.getIntegerInstance(Locale.US).format(safe)
            return "$formatted ft"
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

    private val headerView: TextView
    private val subtitleView: TextView
    private val countdownView: TextView

    private var isNight: Boolean = true
    private var flashFraction: Float = 1f
    private var pulseAnimator: ValueAnimator? = null

    val headerText: String get() = headerView.text.toString()
    val subtitleText: String get() = subtitleView.text.toString()
    val countdownText: String get() = countdownView.text.toString()
    val isFlashingActive: Boolean get() = pulseAnimator?.isRunning == true

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(13f), dp(9f), dp(13f), dp(9f))
        elevation = dp(7f).toFloat()
        background = cardDrawable

        val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10f)
            }
        }

        headerView = TextView(context).apply {
            text = "HOTSPOT AHEAD"
            textSize = 14f
            letterSpacing = 0.05f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        subtitleView = TextView(context).apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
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
            textSize = 18.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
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

    fun updateAlert(alert: UpcomingHotspotAlert, isNight: Boolean) {
        this.isNight = isNight
        val c = alert.cluster
        val freqPart = c.dominantFrequencyGhz?.let { String.format(Locale.US, " %.1f", it) }.orEmpty()
        val roadPart = c.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        val subtitle = "${c.dominantBand.displayName}$freqPart (${c.encounterCount} prior)$roadPart"
        val feetText = formatFeetCountdown(alert.distanceFeet)

        if (headerView.text != "HOTSPOT AHEAD") headerView.text = "HOTSPOT AHEAD"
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
        val strokeWidthPx = dp(1.8f + 1.2f * flashFraction).coerceAtLeast(1)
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
            val r = (254)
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
