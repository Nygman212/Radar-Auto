package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.state.SabreAlertType
import kotlin.math.roundToInt

/**
 * Hit-test outcome for [AutoIncidentReportOverlayView].
 */
sealed class ReportOverlayHit {
    data class Option(val alertType: SabreAlertType, val label: String) : ReportOverlayHit()
    data object Cancel : ReportOverlayHit()
    data object Outside : ReportOverlayHit()
}

/**
 * Persistent lower-left Android Auto quick-report trigger pill button ("REPORT").
 * High-contrast, large-target (>= 52dp) touch area hit-tested via SurfaceCallback.onClick.
 */
class AutoQuickReportButtonView(context: Context) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val bgDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }
    private val dotView: View
    private val labelView: TextView
    private var lastIsNight: Boolean? = null
    private var lastIsBanditMode: Boolean? = null
    private var isCompactLowDpiMode: Boolean = false

    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48f)
        minimumWidth = dp(104f)
        setPadding(dp(13f), dp(8f), dp(15f), dp(8f))
        elevation = dp(8f).toFloat()
        background = bgDrawable
        contentDescription = "Report road hazard"

        dotView = View(context).apply {
            layoutParams = LayoutParams(dp(10f), dp(10f)).apply {
                marginEnd = dp(7f)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(245, 158, 11))
            }
        }

        labelView = TextView(context).apply {
            text = "REPORT"
            textSize = 14f
            letterSpacing = 0.05f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            includeFontPadding = false
        }

        addView(dotView)
        addView(labelView)
        applyTheme(isNight = true)
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        if (enabled) {
            minimumWidth = dp(96f)
            setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
            (dotView.layoutParams as? LayoutParams)?.marginEnd = dp(5f)
        } else {
            minimumWidth = dp(104f)
            setPadding(dp(13f), dp(8f), dp(15f), dp(8f))
            (dotView.layoutParams as? LayoutParams)?.marginEnd = dp(7f)
        }
        AutoHudTextFit.applyScaledSingleLineText(labelView, 14f, isCompactLowDpi = enabled)
        requestLayout()
    }

    fun applyTheme(isNight: Boolean) {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        if (lastIsNight == isNight && lastIsBanditMode == isBandit) return
        lastIsNight = isNight
        lastIsBanditMode = isBandit
        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(244, 9, 9, 11) // #09090B
        when {
            isBandit -> {
                bgDrawable.setColor(banditGlossBlack)
                bgDrawable.setStroke(dp(2.5f).coerceAtLeast(1), banditGold)
                labelView.setTextColor(banditGold)
            }
            isNight -> {
                bgDrawable.setColor(Color.argb(236, 15, 23, 42))
                bgDrawable.setStroke(dp(1.8f).coerceAtLeast(1), Color.rgb(245, 158, 11))
                labelView.setTextColor(Color.WHITE)
            }
            else -> {
                bgDrawable.setColor(Color.argb(246, 248, 250, 252))
                bgDrawable.setStroke(dp(1.8f).coerceAtLeast(1), Color.rgb(194, 94, 0))
                labelView.setTextColor(Color.rgb(15, 23, 42))
            }
        }
    }

    fun hitTest(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE || width <= 0 || height <= 0) return false
        var p = parent
        while (p is View) {
            if (p.visibility != View.VISIBLE) return false
            p = p.parent
        }
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val padLeftTopBottom = 10f * density
        val padRight = 3f * density
        return screenX in (loc[0] - padLeftTopBottom)..(loc[0] + width + padRight) &&
            screenY in (loc[1] - padLeftTopBottom)..(loc[1] + height + padLeftTopBottom)
    }
}

/**
 * Large-target Android Auto incident reporting overlay wired to the Sabre / Waze plugin.
 * Presents a clean 2x3 grid of 6 primary incident options (Police, Speed Trap, Crash, Hazard,
 * Roadwork, Weather) plus a wide Cancel button for safe, glanceable driving taps.
 */
class AutoIncidentReportOverlayView(context: Context) : LinearLayout(context) {

    data class IncidentOption(
        val alertType: SabreAlertType,
        val label: String,
        val accentColor: Int
    )

    companion object {
        val DEFAULT_OPTIONS: List<IncidentOption> = listOf(
            IncidentOption(SabreAlertType.POLICE, "Police", Color.rgb(2, 132, 199)),
            IncidentOption(SabreAlertType.SPEED_TRAP, "Speed Trap", Color.rgb(217, 45, 66)),
            IncidentOption(SabreAlertType.ACCIDENT, "Crash", Color.rgb(220, 38, 38)),
            IncidentOption(SabreAlertType.HAZARD, "Hazard", Color.rgb(217, 119, 6)),
            IncidentOption(SabreAlertType.CONSTRUCTION, "Roadwork", Color.rgb(234, 88, 12)),
            IncidentOption(SabreAlertType.WEATHER, "Weather", Color.rgb(14, 116, 144))
        )
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18f).toFloat()
    }
    private val cancelBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(12f).toFloat()
    }

    private val headerView: TextView
    private val optionViews = mutableListOf<Pair<IncidentOption, TextView>>()
    private val cancelButtonView: TextView
    private var lastIsNight: Boolean? = null
    private var lastIsBanditMode: Boolean? = null

    val optionCount: Int get() = optionViews.size

    init {
        orientation = VERTICAL
        setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        elevation = dp(12f).toFloat()
        background = cardBackgroundDrawable

        headerView = TextView(context).apply {
            text = "REPORT VIA SABRE / WAZE"
            textSize = 14f
            letterSpacing = 0.06f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10f)
            }
        }
        addView(headerView)

        // 2 rows x 3 columns of large-target incident tiles
        val rows = DEFAULT_OPTIONS.chunked(3)
        rows.forEachIndexed { rowIdx, rowItems ->
            val rowLayout = LinearLayout(context).apply {
                orientation = HORIZONTAL
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = dp(10f)
                }
            }
            rowItems.forEachIndexed { colIdx, option ->
                val tileBg = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(13f).toFloat()
                    setColor(option.accentColor)
                }
                val tile = TextView(context).apply {
                    text = option.label
                    textSize = 15f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    minimumHeight = dp(58f)
                    setPadding(dp(12f), dp(14f), dp(12f), dp(14f))
                    background = tileBg
                    layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx > 0) marginStart = dp(10f)
                    }
                }
                optionViews.add(option to tile)
                rowLayout.addView(tile)
            }
            addView(rowLayout)
        }

        cancelButtonView = TextView(context).apply {
            text = "CANCEL"
            textSize = 14.5f
            letterSpacing = 0.06f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(48f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = cancelBackgroundDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12f)
            }
        }
        addView(cancelButtonView)

        applyTheme(isNight = true)
    }

    fun applyTheme(isNight: Boolean) {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        if (lastIsNight == isNight && lastIsBanditMode == isBandit) return
        lastIsNight = isNight
        lastIsBanditMode = isBandit
        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(246, 9, 9, 11) // #09090B
        when {
            isBandit -> {
                cardBackgroundDrawable.setColor(banditGlossBlack)
                cardBackgroundDrawable.setStroke(dp(2.5f).coerceAtLeast(1), banditGold)
                headerView.setTextColor(banditGold)
                cancelBackgroundDrawable.setColor(Color.rgb(20, 20, 23))
                cancelBackgroundDrawable.setStroke(dp(1.2f).coerceAtLeast(1), banditGold)
                cancelButtonView.setTextColor(banditGold)
            }
            isNight -> {
                cardBackgroundDrawable.setColor(Color.argb(246, 11, 17, 30))
                cardBackgroundDrawable.setStroke(dp(1.8f).coerceAtLeast(1), Color.rgb(0, 229, 255))
                headerView.setTextColor(Color.rgb(0, 229, 255))
                cancelBackgroundDrawable.setColor(Color.rgb(30, 41, 59))
                cancelBackgroundDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(140, 148, 163, 184))
                cancelButtonView.setTextColor(Color.rgb(226, 232, 240))
            }
            else -> {
                cardBackgroundDrawable.setColor(Color.argb(250, 248, 250, 252))
                cardBackgroundDrawable.setStroke(dp(1.8f).coerceAtLeast(1), Color.rgb(3, 105, 161))
                headerView.setTextColor(Color.rgb(3, 105, 161))
                cancelBackgroundDrawable.setColor(Color.rgb(226, 232, 240))
                cancelBackgroundDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(140, 71, 85, 105))
                cancelButtonView.setTextColor(Color.rgb(15, 23, 42))
            }
        }
    }

    /**
     * Hit-tests screen coordinates against all 6 incident tiles and the Cancel button.
     */
    fun hitTest(screenX: Float, screenY: Float): ReportOverlayHit {
        if (visibility != View.VISIBLE) return ReportOverlayHit.Outside
        val loc = IntArray(2)
        val pad = 6f * density
        for ((option, view) in optionViews) {
            view.getLocationInWindow(loc)
            if (screenX in (loc[0] - pad)..(loc[0] + view.width + pad) &&
                screenY in (loc[1] - pad)..(loc[1] + view.height + pad)
            ) {
                return ReportOverlayHit.Option(option.alertType, option.label)
            }
        }
        cancelButtonView.getLocationInWindow(loc)
        if (screenX in (loc[0] - pad)..(loc[0] + cancelButtonView.width + pad) &&
            screenY in (loc[1] - pad)..(loc[1] + cancelButtonView.height + pad)
        ) {
            return ReportOverlayHit.Cancel
        }
        return ReportOverlayHit.Outside
    }

    /**
     * Local coordinate hit-test helper for Robolectric unit verification where views are laid out
     * directly without a window offset.
     */
    internal fun hitTestLocal(localX: Float, localY: Float): ReportOverlayHit {
        if (visibility != View.VISIBLE) return ReportOverlayHit.Outside
        for ((option, view) in optionViews) {
            val parentRow = view.parent as? View
            val left = (parentRow?.left ?: 0) + view.left
            val top = (parentRow?.top ?: 0) + view.top
            if (localX in left.toFloat()..(left + view.width).toFloat() &&
                localY in top.toFloat()..(top + view.height).toFloat()
            ) {
                return ReportOverlayHit.Option(option.alertType, option.label)
            }
        }
        if (localX in cancelButtonView.left.toFloat()..cancelButtonView.right.toFloat() &&
            localY in cancelButtonView.top.toFloat()..cancelButtonView.bottom.toFloat()
        ) {
            return ReportOverlayHit.Cancel
        }
        return ReportOverlayHit.Outside
    }
}
