package com.example.auto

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
import com.example.state.FasterRouteOffer
import kotlin.math.roundToInt

/**
 * Silent lower-left Android Auto notification card displayed directly above the Report button
 * when the 5-minute background route poll discovers a faster route saving >= 3 minutes.
 *
 * - Strictly silent (zero audio chime or TTS)
 * - Tapping immediately switches to the faster route and dismisses
 * - Auto-dismisses after 30 seconds if untouched
 */
class AutoFasterRoutePromptView(context: Context) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val cardDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(15f).toFloat()
    }
    private val savingsPillDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(9f).toFloat()
    }

    private val titleView: TextView
    private val savingsPillView: TextView
    private var lastIsNight: Boolean? = null
    private var isCompactLowDpiMode: Boolean = false

    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val promptText: String get() = titleView.text.toString()
    val savingsText: String get() = savingsPillView.text.toString()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56f)
        setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        elevation = dp(9f).toFloat()
        background = cardDrawable

        titleView = TextView(context).apply {
            text = "Faster route found - press to switch"
            textSize = 14.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10f)
            }
        }

        savingsPillView = TextView(context).apply {
            text = "(-3 min)"
            textSize = 14f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            background = savingsPillDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        addView(titleView)
        addView(savingsPillView)
        applyTheme(isNight = true)
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        if (enabled) {
            setPadding(
                dp(AutoHudTextFit.COMPACT_CARD_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_VERTICAL_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_VERTICAL_PADDING_DP)
            )
            savingsPillView.setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
        } else {
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            savingsPillView.setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
        }
        AutoHudTextFit.applyScaledSingleLineText(titleView, 14.5f, isCompactLowDpi = enabled)
        AutoHudTextFit.applyScaledSingleLineText(savingsPillView, 14f, isCompactLowDpi = enabled)
        requestLayout()
    }

    fun updateOffer(offer: FasterRouteOffer, isNight: Boolean) {
        val savingsLabel = "(-${offer.savedMinutes} min)"
        val prompt = "Faster route found - press to switch"
        if (titleView.text != prompt) titleView.text = prompt
        if (savingsPillView.text != savingsLabel) savingsPillView.text = savingsLabel
        contentDescription = "$prompt $savingsLabel"
        applyTheme(isNight)
    }

    fun applyTheme(isNight: Boolean) {
        if (lastIsNight == isNight) return
        lastIsNight = isNight
        if (isNight) {
            cardDrawable.setColor(Color.argb(242, 10, 26, 36))
            cardDrawable.setStroke(dp(1.8f).coerceAtLeast(1), Color.rgb(16, 185, 129))
            titleView.setTextColor(Color.WHITE)
            savingsPillDrawable.setColor(Color.rgb(4, 120, 87))
            savingsPillView.setTextColor(Color.WHITE)
        } else {
            cardDrawable.setColor(Color.argb(248, 240, 253, 244))
            cardDrawable.setStroke(dp(1.8f).coerceAtLeast(1), Color.rgb(5, 150, 105))
            titleView.setTextColor(Color.rgb(15, 23, 42))
            savingsPillDrawable.setColor(Color.rgb(5, 150, 105))
            savingsPillView.setTextColor(Color.WHITE)
        }
    }

    fun hitTest(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val pad = 10f * density
        return screenX in (loc[0] - pad)..(loc[0] + width + pad) &&
            screenY in (loc[1] - pad)..(loc[1] + height + pad)
    }

    internal fun hitTestLocal(localX: Float, localY: Float): Boolean {
        if (visibility != View.VISIBLE) return false
        return localX in left.toFloat()..right.toFloat() &&
            localY in top.toFloat()..bottom.toFloat()
    }
}
