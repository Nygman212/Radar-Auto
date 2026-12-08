package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.phone.RouteOverviewGeometry
import com.example.phone.RouteOverviewSnapshot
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
 * - Destination header + canonical selected route ETA & distance (bound to the exact same
 *   [RouteOverviewSnapshot] calculation as the on-map route pills)
 * - Horizontally scrollable row of compact numbered buttons (`1`, `2`, `3`, `4`...) covering
 *   ALL available route alternatives without truncating at three
 * - Symmetric rounded corners clipped cleanly to outline inside `stableArea`
 * - Clean `Cancel` button (≥ 48dp touch target) & Emerald `"Go"` CTA with auto-start countdown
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
    private val routeChipsScrollView: HorizontalScrollView
    private val routeChipsRow: LinearLayout
    private val cancelButtonView: TextView
    private val goButtonView: TextView

    private val routeChipViews = mutableListOf<Pair<Int, TextView>>()
    private var lastIsNight: Boolean = true
    private var isCompactLowDpiMode: Boolean = false
    private var lastSelectedIndex: Int = 0
    private var lastSelectedDurationMinutes: Int? = null
    private var lastSnapshot: RouteOverviewSnapshot? = null
    private var lastAlternatives: List<OpenRoutePlan> = emptyList()

    val goButtonText: String get() = goButtonView.text.toString()
    val destinationText: String get() = destinationTitleView.text.toString()
    val subtitleText: String get() = summarySubtitleView.text.toString()
    val routeChipCount: Int get() = routeChipViews.size
    val routeButtonLabels: List<String> get() = routeChipViews.map { it.second.text.toString() }
    val selectedRouteIndex: Int get() = lastSelectedIndex
    val displayedDurationMinutes: Int? get() = lastSelectedDurationMinutes
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val isRouteRowScrollable: Boolean get() = routeChipsScrollView.parent != null
    val cardCornerRadiusPx: Float get() = cardBg.cornerRadius

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        elevation = dp(8f).toFloat()
        background = cardBg
        clipToOutline = true

        // Left info & compact scrollable numbered route selector column
        val leftColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10f)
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
            textSize = 13.5f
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
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        routeChipsScrollView = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
            addView(routeChipsRow)
        }

        leftColumn.addView(destinationTitleView)
        leftColumn.addView(summarySubtitleView)
        leftColumn.addView(routeChipsScrollView)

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
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = dp(74f)
            minHeight = dp(48f)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            background = cancelBg
            contentDescription = "Cancel route preview"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48f)
            ).apply {
                marginEnd = dp(8f)
            }
        }

        goButtonView = TextView(context).apply {
            text = "Go"
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = dp(96f)
            minHeight = dp(48f)
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            background = goBg
            setTextColor(Color.WHITE)
            contentDescription = "Start navigation"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48f)
            )
        }

        actionRow.addView(cancelButtonView)
        actionRow.addView(goButtonView)

        addView(leftColumn)
        addView(actionRow)

        applyTheme(isNight = true)
    }

    /**
     * Enables compact/low-DPI 1.2x text enlargement with tightened internal card padding (5-6dp)
     * and single-line auto-fit step-down so labels never clip on 800x480 SYNC 3 displays.
     */
    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        applyDensityTypographyAndPadding()
        lastSnapshot?.let { rebuildRouteChips(it, lastAlternatives, lastIsNight) }
        requestLayout()
    }

    private fun applyDensityTypographyAndPadding() {
        if (isCompactLowDpiMode) {
            setPadding(
                dp(AutoHudTextFit.COMPACT_CARD_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_VERTICAL_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_VERTICAL_PADDING_DP)
            )
            cancelButtonView.setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
            goButtonView.setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
            AutoHudTextFit.applyScaledSingleLineText(destinationTitleView, 16.5f, isCompactLowDpi = true)
            AutoHudTextFit.applyScaledSingleLineText(summarySubtitleView, 13.5f, isCompactLowDpi = true)
            AutoHudTextFit.applyScaledSingleLineText(cancelButtonView, 14f, isCompactLowDpi = true)
            AutoHudTextFit.applyScaledSingleLineText(goButtonView, 16f, isCompactLowDpi = true)
        } else {
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            cancelButtonView.setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            goButtonView.setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            AutoHudTextFit.applyScaledSingleLineText(destinationTitleView, 16.5f, isCompactLowDpi = false)
            AutoHudTextFit.applyScaledSingleLineText(summarySubtitleView, 13.5f, isCompactLowDpi = false)
            AutoHudTextFit.applyScaledSingleLineText(cancelButtonView, 14f, isCompactLowDpi = false)
            AutoHudTextFit.applyScaledSingleLineText(goButtonView, 16f, isCompactLowDpi = false)
        }
    }

    fun updateState(
        destination: RouteDestination,
        alternatives: List<OpenRoutePlan>,
        selectedIndex: Int,
        autoStartSnapshot: RouteOverviewAutoStartController.Snapshot,
        isNight: Boolean,
        precomputedSnapshot: RouteOverviewSnapshot? = null
    ) {
        lastIsNight = isNight
        lastAlternatives = alternatives
        destinationTitleView.text = destination.name.ifBlank { destination.address.ifBlank { "Selected Destination" } }

        val snapshot = precomputedSnapshot
            ?: RouteOverviewGeometry.computeRouteOverviewSnapshot(alternatives, selectedIndex)
        lastSnapshot = snapshot
        lastSelectedIndex = snapshot.selectedIndex

        val selectedEntry = snapshot.selectedEntry
        val selectedPlan = alternatives.getOrNull(snapshot.selectedIndex)
        val viaRoad = formatViaRoadLabel(selectedPlan?.routeSummary)
        lastSelectedDurationMinutes = selectedEntry?.canonicalMinutes
        summarySubtitleView.text = if (selectedEntry != null) {
            val distMiles = selectedEntry.distanceMeters.coerceAtLeast(0) / 1609.344
            val distStr = String.format(Locale.US, "%.1f mi", distMiles)
            val viaTag = viaRoad?.let { " • via $it" }.orEmpty()
            val routeCountTag = if (snapshot.entries.size > 1) {
                " • Route ${selectedEntry.routeNumber}/${snapshot.entries.size}"
            } else {
                ""
            }
            "${selectedEntry.canonicalMinutes} min • $distStr$viaTag$routeCountTag"
        } else {
            "Calculating route alternatives..."
        }

        goButtonView.text = autoStartSnapshot.formatGoButtonLabel()
        goButtonView.contentDescription = if (autoStartSnapshot.isCountingDown) {
            "Start navigation in ${autoStartSnapshot.remainingSeconds} seconds"
        } else {
            "Start navigation"
        }

        rebuildRouteChips(snapshot, alternatives, isNight)
        applyTheme(isNight)
    }

    internal fun formatViaRoadLabel(routeSummary: String?): String? {
        if (routeSummary.isNullOrBlank()) return null
        val cleaned = routeSummary
            .split("•")
            .map { it.trim() }
            .filter { segment ->
                segment.isNotBlank() &&
                    !segment.contains("traffic", ignoreCase = true)
            }
            .joinToString(" / ")
            .trim()
        return cleaned.takeIf { it.isNotBlank() }
    }

    private fun rebuildRouteChips(
        snapshot: RouteOverviewSnapshot,
        alternatives: List<OpenRoutePlan>,
        isNight: Boolean
    ) {
        routeChipsRow.removeAllViews()
        routeChipViews.clear()

        if (snapshot.entries.isEmpty()) {
            routeChipsScrollView.visibility = View.GONE
            return
        }
        routeChipsScrollView.visibility = View.VISIBLE
        if (snapshot.entries.size <= 1 && routeChipsScrollView.scrollX != 0) {
            routeChipsScrollView.scrollTo(0, 0)
        }

        val buttonSizePx = dp(48f)
        val buttonGapPx = dp(if (isCompactLowDpiMode) 6f else 8f)

        snapshot.entries.forEach { entry ->
            val idx = entry.routeIndex
            val isSelected = entry.isSelected
            val numberLabel = entry.routeNumber.toString()
            val distMiles = entry.distanceMeters.coerceAtLeast(0) / 1609.344
            val distStr = String.format(Locale.US, "%.1f mi", distMiles)
            val viaRoad = formatViaRoadLabel(alternatives.getOrNull(idx)?.routeSummary)
            val viaDesc = viaRoad?.let { " via $it" }.orEmpty()

            val chipBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12f).toFloat()
                if (isSelected) {
                    setColor(if (isNight) Color.rgb(2, 132, 199) else Color.rgb(3, 105, 161))
                    setStroke(dp(2.0f).coerceAtLeast(2), Color.rgb(0, 229, 255))
                } else {
                    if (isNight) {
                        setColor(Color.argb(235, 15, 23, 42))
                        setStroke(dp(1.5f).coerceAtLeast(2), Color.argb(225, 148, 163, 184))
                    } else {
                        setColor(Color.rgb(226, 232, 240))
                        setStroke(dp(1.5f).coerceAtLeast(2), Color.rgb(100, 116, 139))
                    }
                }
            }

            val chip = TextView(context).apply {
                text = numberLabel
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                includeFontPadding = false
                minWidth = buttonSizePx
                minHeight = buttonSizePx
                setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                background = chipBg
                setTextColor(if (isSelected || isNight) Color.WHITE else Color.rgb(15, 23, 42))
                contentDescription = if (isSelected) {
                    "Route $numberLabel selected, ${entry.canonicalMinutes} minutes, $distStr$viaDesc"
                } else {
                    "Select route $numberLabel, ${entry.mapPill.text}, $distStr$viaDesc"
                }
                layoutParams = LayoutParams(buttonSizePx, buttonSizePx).apply {
                    if (idx > 0) marginStart = buttonGapPx
                }
            }
            AutoHudTextFit.applyScaledSingleLineText(chip, 16f, isCompactLowDpi = isCompactLowDpiMode)
            routeChipViews.add(idx to chip)
            routeChipsRow.addView(chip)
        }
    }

    fun scrollRouteChipsBy(dxPx: Int) {
        if (routeChipsScrollView.visibility == View.VISIBLE) {
            routeChipsScrollView.scrollBy(dxPx, 0)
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
        if (routeChipsScrollView.visibility == View.VISIBLE &&
            hitView(routeChipsScrollView, screenX, screenY, pad)
        ) {
            for ((idx, chip) in routeChipViews) {
                if (chip.visibility == View.VISIBLE && hitView(chip, screenX, screenY, pad)) {
                    return RouteOverviewOverlayHit.SelectRoute(idx)
                }
            }
        }
        return null
    }

    private fun hitView(view: View, screenX: Float, screenY: Float, pad: Float): Boolean {
        val loc = IntArray(2)
        if (view.isAttachedToWindow) {
            view.getLocationInWindow(loc)
        } else {
            var x = 0
            var y = 0
            var curr: View? = view
            while (curr != null && curr !== this) {
                x += curr.left - curr.scrollX
                y += curr.top - curr.scrollY
                curr = curr.parent as? View
            }
            loc[0] = x
            loc[1] = y
        }
        val left = loc[0] - pad
        val top = loc[1] - pad
        val right = loc[0] + view.width + pad
        val bottom = loc[1] + view.height + pad
        return screenX in left..right && screenY in top..bottom
    }
}
