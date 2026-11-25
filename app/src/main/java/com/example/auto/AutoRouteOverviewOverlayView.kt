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
import com.example.phone.RouteOverviewGeometry
import com.example.state.OpenRoutePlan
import com.example.state.RouteDestination
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Hit-test result for interactive touches on [AutoRouteOverviewOverlayView].
 */
sealed class RouteOverviewOverlayHit {
    data class SelectRoute(val index: Int) : RouteOverviewOverlayHit()
    data object Go : RouteOverviewOverlayHit()
    data object Cancel : RouteOverviewOverlayHit()
}

/**
 * High-contrast Android Auto Route Overview bottom panel rendered on the live map surface
 * after choosing a destination from Search / Voice / Favorites / Recents.
 *
 * Displays:
 * - Destination header + selected route ETA & distance (e.g. `18 min • 11.4 mi`)
 * - Interactive alternative route chips showing relative `+` / `-` time deltas (synchronized with
 *   map callout pills)
 * - Clean `Cancel` button (≥ 48dp touch target)
 * - Bottom-right Emerald `"Go"` CTA displaying live motion auto-start countdown (`"Go (24s)"`)
 */
class AutoRouteOverviewOverlayView(context: Context) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val cardBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18f).toFloat()
    }
    private val cancelBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }
    private val goBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }

    private val destinationTitleView: TextView
    private val summarySubtitleView: TextView
    private val routeChipsRow: LinearLayout
    private val cancelButtonView: TextView
    private val goButtonView: TextView

    private val routeChipViews = mutableListOf<Pair<Int, TextView>>()
    private var lastIsNight: Boolean = true

    val goButtonText: String get() = goButtonView.text.toString()
    val destinationText: String get() = destinationTitleView.text.toString()
    val subtitleText: String get() = summarySubtitleView.text.toString()
    val routeChipCount: Int get() = routeChipViews.size

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        elevation = dp(8f).toFloat()
        background = cardBg

        // Left info & alternative-route selector column
        val leftColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12f)
            }
        }

        destinationTitleView = TextView(context).apply {
            text = "Route Overview"
            textSize = 16.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        summarySubtitleView = TextView(context).apply {
            text = "Calculating routes..."
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        routeChipsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
            }
        }

        leftColumn.addView(destinationTitleView)
        leftColumn.addView(summarySubtitleView)
        leftColumn.addView(routeChipsRow)

        // Right action cluster: Cancel + Bottom-Corner Emerald "Go" / "Go (Xs)" button
        val actionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        cancelButtonView = TextView(context).apply {
            text = "Cancel"
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = dp(76f)
            minHeight = dp(48f)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = cancelBg
            contentDescription = "Cancel route preview"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(50f)
            ).apply {
                marginEnd = dp(10f)
            }
        }

        goButtonView = TextView(context).apply {
            text = "Go"
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = dp(108f)
            minHeight = dp(48f)
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            background = goBg
            setTextColor(Color.WHITE)
            contentDescription = "Start navigation"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(50f)
            )
        }

        actionRow.addView(cancelButtonView)
        actionRow.addView(goButtonView)

        addView(leftColumn)
        addView(actionRow)

        applyTheme(isNight = true)
    }

    fun updateState(
        destination: RouteDestination,
        alternatives: List<OpenRoutePlan>,
        selectedIndex: Int,
        autoStartSnapshot: RouteOverviewAutoStartController.Snapshot,
        isNight: Boolean
    ) {
        lastIsNight = isNight
        destinationTitleView.text = destination.name.ifBlank { destination.address.ifBlank { "Selected Destination" } }

        val clampedIdx = if (alternatives.isNotEmpty()) {
            selectedIndex.coerceIn(0, alternatives.lastIndex)
        } else {
            0
        }
        val selectedPlan = alternatives.getOrNull(clampedIdx)
        summarySubtitleView.text = if (selectedPlan != null) {
            val mins = (selectedPlan.totalDurationSeconds / 60.0).roundToInt().coerceAtLeast(1)
            val miles = selectedPlan.totalDistanceMeters / 1_609.344
            val distStr = String.format(Locale.US, "%.1f mi", miles.coerceAtLeast(0.1))
            val altPart = if (alternatives.size > 1) " • Tap route or tag to switch" else ""
            "$mins min • $distStr$altPart"
        } else {
            "Calculating route alternatives..."
        }

        goButtonView.text = autoStartSnapshot.formatGoButtonLabel()
        goButtonView.contentDescription = if (autoStartSnapshot.isCountingDown) {
            "Start navigation in ${autoStartSnapshot.remainingSeconds} seconds"
        } else {
            "Start navigation"
        }

        rebuildRouteChips(alternatives, clampedIdx, isNight)
        applyTheme(isNight)
    }

    private fun rebuildRouteChips(
        alternatives: List<OpenRoutePlan>,
        selectedIdx: Int,
        isNight: Boolean
    ) {
        routeChipsRow.removeAllViews()
        routeChipViews.clear()

        if (alternatives.isEmpty()) {
            routeChipsRow.visibility = View.GONE
            return
        }
        routeChipsRow.visibility = View.VISIBLE
        val activePlan = alternatives[selectedIdx]

        alternatives.take(3).forEachIndexed { idx, plan ->
            val isSelected = idx == selectedIdx
            val mins = (plan.totalDurationSeconds / 60.0).roundToInt().coerceAtLeast(1)
            val label = if (isSelected) {
                "Route ${idx + 1} • ${mins}m"
            } else {
                val pill = RouteOverviewGeometry.formatAlternativeDeltaPill(
                    altDurationSeconds = plan.totalDurationSeconds,
                    activeDurationSeconds = activePlan.totalDurationSeconds
                )
                "Alt ${idx + 1} • ${pill.text}"
            }

            val chipBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12f).toFloat()
                if (isSelected) {
                    setColor(if (isNight) Color.rgb(2, 132, 199) else Color.rgb(3, 105, 161))
                    setStroke(dp(1.8f).coerceAtLeast(2), Color.rgb(0, 229, 255))
                } else {
                    setColor(Color.argb(235, 15, 23, 42))
                    setStroke(dp(1.5f).coerceAtLeast(2), Color.argb(225, 148, 163, 184))
                }
            }

            val chip = TextView(context).apply {
                text = label
                textSize = 14f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minHeight = dp(48f)
                setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
                background = chipBg
                setTextColor(Color.WHITE)
                contentDescription = "Select $label"
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(48f)
                ).apply {
                    if (idx > 0) marginStart = dp(8f)
                }
            }
            routeChipViews.add(idx to chip)
            routeChipsRow.addView(chip)
        }
    }

    fun applyTheme(isNight: Boolean) {
        lastIsNight = isNight
        if (isNight) {
            cardBg.setColor(Color.argb(242, 11, 17, 30))
            cardBg.setStroke(dp(1.5f), Color.argb(200, 0, 229, 255))
            destinationTitleView.setTextColor(Color.WHITE)
            summarySubtitleView.setTextColor(Color.rgb(148, 163, 184))
            cancelBg.setColor(Color.rgb(30, 41, 59))
            cancelBg.setStroke(dp(1f), Color.rgb(100, 116, 139))
            cancelButtonView.setTextColor(Color.rgb(226, 232, 240))
        } else {
            cardBg.setColor(Color.argb(248, 248, 250, 252))
            cardBg.setStroke(dp(1.5f), Color.argb(200, 15, 23, 42))
            destinationTitleView.setTextColor(Color.rgb(15, 23, 42))
            summarySubtitleView.setTextColor(Color.rgb(51, 65, 85))
            cancelBg.setColor(Color.rgb(226, 232, 240))
            cancelBg.setStroke(dp(1f), Color.rgb(148, 163, 184))
            cancelButtonView.setTextColor(Color.rgb(15, 23, 42))
        }

        // Solid Emerald Go button with high-contrast bright border
        goBg.setColor(Color.rgb(4, 120, 87)) // #047857
        goBg.setStroke(dp(1.5f), Color.rgb(52, 211, 153))
        goButtonView.setTextColor(Color.WHITE)
    }

    fun hitTest(screenX: Float, screenY: Float): RouteOverviewOverlayHit? {
        if (visibility != View.VISIBLE) return null
        val pad = 6f * density
        if (hitView(goButtonView, screenX, screenY, pad)) {
            return RouteOverviewOverlayHit.Go
        }
        if (hitView(cancelButtonView, screenX, screenY, pad)) {
            return RouteOverviewOverlayHit.Cancel
        }
        for ((idx, chip) in routeChipViews) {
            if (chip.visibility == View.VISIBLE && hitView(chip, screenX, screenY, pad)) {
                return RouteOverviewOverlayHit.SelectRoute(idx)
            }
        }
        return null
    }

    private fun hitView(view: View, screenX: Float, screenY: Float, pad: Float): Boolean {
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val left = loc[0] - pad
        val top = loc[1] - pad
        val right = loc[0] + view.width + pad
        val bottom = loc[1] + view.height + pad
        return screenX in left..right && screenY in top..bottom
    }
}
