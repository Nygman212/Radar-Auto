package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.phone.RouteOverviewGeometry
import com.example.phone.RouteOverviewSnapshot
import com.example.state.EvRangeAlertTier
import com.example.state.EvRangeEstimator
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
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
 * - Destination header
 * - Prominent `>= 18sp` bold `#FFFFFF` primary ETA & distance line (`5 min • 1.2 mi`) paired with
 *   a compact EV route usage & arrival chip (`⚡ -6% • 74%`) tinted by vehicle range thresholds
 *   (strictly hidden for ICE/hybrid vehicles)
 * - Clean secondary metadata line (`via <road> • Route X/N`) underneath
 * - Horizontally scrollable row of compact numbered buttons (`1`, `2`, `3`, `4`...) covering
 *   ALL available route alternatives without truncating at three
 * - Symmetric rounded corners clipped cleanly to outline inside `stableArea`
 * - Clean `Cancel` button (>= 48dp touch target) & Emerald `"Go"` CTA with auto-start countdown
 */
class AutoRouteOverviewOverlayView(context: Context) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val cardBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18f).toFloat()
    }
    private val evChipBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(999f).toFloat()
    }
    private val driversRouteChipBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(999f).toFloat()
    }
    private val driversRouteChipIcon = SteeringWheelIconDrawable(
        sizePx = dp(13.5f),
        tintColor = Color.rgb(56, 189, 248)
    )
    private val cancelBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }
    private val goBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }

    private val destinationTitleView: TextView
    private val primaryEtaRow: LinearLayout
    private val primaryEtaDistanceView: TextView
    private val driversRouteChipView: TextView
    private val evUsageChipView: TextView
    private val summarySubtitleView: TextView
    private val routeChipsScrollView: HorizontalScrollView
    private val routeChipsRow: LinearLayout
    private val cancelButtonView: TextView
    private val goButtonView: TextView

    private val routeChipViews = mutableListOf<Pair<Int, TextView>>()
    private var lastIsNight: Boolean = true
    private var lastUseMetricUnits: Boolean = false
    private var isCompactLowDpiMode: Boolean = false
    private var lastSelectedIndex: Int = 0
    private var lastSelectedDurationMinutes: Int? = null
    private var lastSnapshot: RouteOverviewSnapshot? = null
    private var lastAlternatives: List<OpenRoutePlan> = emptyList()
    private var lastEvAlertTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL
    private var lastHasEvChip: Boolean = false
    private var lastIsSelectedDriversRoute: Boolean = false
    private var lastDriversRouteChipIndices: List<Int> = emptyList()
    private val etaRowFitPaint = Paint()

    val goButtonText: String get() = goButtonView.text.toString()
    val destinationText: String get() = destinationTitleView.text.toString()
    val primaryEtaText: String get() = primaryEtaDistanceView.text.toString()
    val secondarySummaryText: String get() = summarySubtitleView.text.toString()
    val evChipText: String get() = evUsageChipView.text.toString()
    val evChipVisibility: Int get() = evUsageChipView.visibility
    val evChipAlertTier: EvRangeAlertTier get() = lastEvAlertTier
    val driversRouteChipText: String get() = driversRouteChipView.text.toString()
    val driversRouteChipVisibility: Int get() = driversRouteChipView.visibility
    val isSelectedRouteDriversRoute: Boolean get() = lastIsSelectedDriversRoute
    val driversRouteChipIndices: List<Int> get() = lastDriversRouteChipIndices
    val subtitleText: String
        get() {
            val primary = primaryEtaDistanceView.text.toString().trim()
            val secondary = summarySubtitleView.text.toString().trim()
            return listOf(primary, secondary)
                .filter { it.isNotEmpty() }
                .joinToString(" • ")
        }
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        primaryEtaRow = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                if (mode != MeasureSpec.UNSPECIFIED &&
                    availW > 0 &&
                    (evUsageChipView.visibility == View.VISIBLE || driversRouteChipView.visibility == View.VISIBLE)
                ) {
                    fitPrimaryEtaAndEvChip(availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2.5f)
            }
        }

        primaryEtaDistanceView = TextView(context).apply {
            text = "Calculating routes..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, PRIMARY_ETA_TEXT_SIZE_SP)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        driversRouteChipView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, EV_CHIP_TEXT_SIZE_SP)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            compoundDrawablePadding = dp(5f)
            setCompoundDrawablesRelative(driversRouteChipIcon, null, null, null)
            background = driversRouteChipBg
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8f)
            }
        }

        evUsageChipView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, EV_CHIP_TEXT_SIZE_SP)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            background = evChipBg
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8f)
            }
        }

        primaryEtaRow.addView(primaryEtaDistanceView)
        primaryEtaRow.addView(driversRouteChipView)
        primaryEtaRow.addView(evUsageChipView)

        summarySubtitleView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, SECONDARY_SUMMARY_TEXT_SIZE_SP)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = View.GONE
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
        leftColumn.addView(primaryEtaRow)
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
        lastSnapshot?.let { rebuildRouteChips(it, lastAlternatives, lastIsNight, lastUseMetricUnits) }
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
            driversRouteChipView.setPadding(dp(6.5f), dp(2.5f), dp(6.5f), dp(2.5f))
            driversRouteChipIcon.updateSizePx(dp(12.5f))
            driversRouteChipView.setCompoundDrawablesRelative(driversRouteChipIcon, null, null, null)
            evUsageChipView.setPadding(dp(6.5f), dp(2.5f), dp(6.5f), dp(2.5f))
            AutoHudTextFit.applyScaledSingleLineText(destinationTitleView, 15.5f, isCompactLowDpi = true)
            AutoHudTextFit.applyScaledSingleLineText(primaryEtaDistanceView, PRIMARY_ETA_COMPACT_TEXT_SIZE_SP, isCompactLowDpi = true)
            AutoHudTextFit.applyScaledSingleLineText(driversRouteChipView, EV_CHIP_TEXT_SIZE_SP, isCompactLowDpi = true)
            driversRouteChipView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(evUsageChipView, EV_CHIP_TEXT_SIZE_SP, isCompactLowDpi = true)
            evUsageChipView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(summarySubtitleView, SECONDARY_SUMMARY_TEXT_SIZE_SP, isCompactLowDpi = true)
            AutoHudTextFit.applyScaledSingleLineText(cancelButtonView, 14f, isCompactLowDpi = true)
            AutoHudTextFit.applyScaledSingleLineText(goButtonView, 16f, isCompactLowDpi = true)
        } else {
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            cancelButtonView.setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            goButtonView.setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            driversRouteChipView.setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            driversRouteChipIcon.updateSizePx(dp(13.5f))
            driversRouteChipView.setCompoundDrawablesRelative(driversRouteChipIcon, null, null, null)
            evUsageChipView.setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            AutoHudTextFit.applyScaledSingleLineText(destinationTitleView, 15.5f, isCompactLowDpi = false)
            AutoHudTextFit.applyScaledSingleLineText(primaryEtaDistanceView, PRIMARY_ETA_TEXT_SIZE_SP, isCompactLowDpi = false)
            AutoHudTextFit.applyScaledSingleLineText(driversRouteChipView, EV_CHIP_TEXT_SIZE_SP, isCompactLowDpi = false)
            driversRouteChipView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(evUsageChipView, EV_CHIP_TEXT_SIZE_SP, isCompactLowDpi = false)
            evUsageChipView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(summarySubtitleView, SECONDARY_SUMMARY_TEXT_SIZE_SP, isCompactLowDpi = false)
            AutoHudTextFit.applyScaledSingleLineText(cancelButtonView, 14f, isCompactLowDpi = false)
            AutoHudTextFit.applyScaledSingleLineText(goButtonView, 16f, isCompactLowDpi = false)
        }
    }

    private fun fitPrimaryEtaAndEvChip(availWidthPx: Int) {
        val etaTextStr = primaryEtaDistanceView.text?.toString().orEmpty()
        val hasDriversChip = driversRouteChipView.visibility == View.VISIBLE &&
            driversRouteChipView.text?.isNotEmpty() == true
        val hasEvChip = evUsageChipView.visibility == View.VISIBLE &&
            evUsageChipView.text?.isNotEmpty() == true
        if (etaTextStr.isEmpty() || (!hasDriversChip && !hasEvChip) || availWidthPx <= 0) return

        val effectiveScale = AutoHudTextFit.resolveEffectiveTopHudFontScale(
            topHudFontScale = AutoHudTextFit.STANDARD_TEXT_SCALE,
            isCompactLowDpi = isCompactLowDpiMode
        )
        val baseEtaSp = if (isCompactLowDpiMode) PRIMARY_ETA_COMPACT_TEXT_SIZE_SP else PRIMARY_ETA_TEXT_SIZE_SP
        val desiredEtaPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            baseEtaSp * effectiveScale,
            resources.displayMetrics
        )
        val desiredChipPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            EV_CHIP_TEXT_SIZE_SP * effectiveScale,
            resources.displayMetrics
        )

        var totalExtrasPx = 0
        var totalDesiredTextW = 0f

        etaRowFitPaint.set(primaryEtaDistanceView.paint)
        etaRowFitPaint.textSize = desiredEtaPx
        totalDesiredTextW += etaRowFitPaint.measureText(etaTextStr)

        if (hasDriversChip) {
            val lp = driversRouteChipView.layoutParams as? LayoutParams
            totalExtrasPx += driversRouteChipView.paddingLeft + driversRouteChipView.paddingRight +
                driversRouteChipIcon.intrinsicWidth + driversRouteChipView.compoundDrawablePadding +
                (lp?.marginStart ?: 0) + (lp?.marginEnd ?: 0) + dp(2f)
            etaRowFitPaint.set(driversRouteChipView.paint)
            etaRowFitPaint.textSize = desiredChipPx
            totalDesiredTextW += etaRowFitPaint.measureText(driversRouteChipView.text.toString())
        }

        if (hasEvChip) {
            val lp = evUsageChipView.layoutParams as? LayoutParams
            totalExtrasPx += evUsageChipView.paddingLeft + evUsageChipView.paddingRight +
                (lp?.marginStart ?: 0) + (lp?.marginEnd ?: 0) + dp(2f)
            etaRowFitPaint.set(evUsageChipView.paint)
            etaRowFitPaint.textSize = desiredChipPx
            totalDesiredTextW += etaRowFitPaint.measureText(evUsageChipView.text.toString())
        }

        val totalDesiredPx = totalDesiredTextW + totalExtrasPx
        var targetEtaPx = desiredEtaPx
        var targetChipPx = desiredChipPx
        if (totalDesiredPx > availWidthPx && totalDesiredPx > 0f) {
            val minEtaPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics)
            val minChipPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9.5f, resources.displayMetrics)
            val usableTextPx = (availWidthPx - totalExtrasPx).coerceAtLeast(1).toFloat()
            val desiredTextSum = totalDesiredTextW.coerceAtLeast(1f)
            val scale = (usableTextPx / desiredTextSum * 0.97f).coerceIn(0.65f, 1f)
            targetEtaPx = (desiredEtaPx * scale).coerceIn(minEtaPx.coerceAtMost(desiredEtaPx), desiredEtaPx)
            targetChipPx = (desiredChipPx * scale).coerceIn(minChipPx.coerceAtMost(desiredChipPx), desiredChipPx)
        }
        if (kotlin.math.abs(primaryEtaDistanceView.textSize - targetEtaPx) > 0.4f) {
            primaryEtaDistanceView.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetEtaPx)
        }
        if (hasDriversChip && kotlin.math.abs(driversRouteChipView.textSize - targetChipPx) > 0.4f) {
            driversRouteChipView.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetChipPx)
        }
        if (hasEvChip && kotlin.math.abs(evUsageChipView.textSize - targetChipPx) > 0.4f) {
            evUsageChipView.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetChipPx)
        }
    }

    fun updateState(
        destination: RouteDestination,
        alternatives: List<OpenRoutePlan>,
        selectedIndex: Int,
        autoStartSnapshot: RouteOverviewAutoStartController.Snapshot,
        isNight: Boolean,
        precomputedSnapshot: RouteOverviewSnapshot? = null,
        evUsageEstimate: EvRangeEstimator.RouteEvUsageEstimate? = null,
        evAlertTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL,
        useMetricUnits: Boolean = false
    ) {
        lastIsNight = isNight
        lastUseMetricUnits = useMetricUnits
        lastAlternatives = alternatives
        destinationTitleView.text = destination.name.ifBlank { destination.address.ifBlank { "Selected Destination" } }

        val snapshot = precomputedSnapshot
            ?: RouteOverviewGeometry.computeRouteOverviewSnapshot(alternatives, selectedIndex)
        lastSnapshot = snapshot
        lastSelectedIndex = snapshot.selectedIndex

        val selectedEntry = snapshot.selectedEntry
        val selectedPlan = alternatives.getOrNull(snapshot.selectedIndex)
        val viaRoad = formatViaRoadLabel(selectedPlan?.routeSummary)
        val fastestMinutes = snapshot.entries.minOfOrNull { it.canonicalMinutes } ?: selectedEntry?.canonicalMinutes ?: 0
        lastSelectedDurationMinutes = selectedEntry?.canonicalMinutes

        if (selectedEntry != null) {
            val distStr = formatRouteDistance(selectedEntry.distanceMeters, useMetricUnits)
            primaryEtaDistanceView.text = "${selectedEntry.canonicalMinutes} min • $distStr"

            val secondaryParts = ArrayList<String>(2)
            viaRoad?.let { secondaryParts.add("via $it") }
            if (snapshot.entries.size > 1) {
                secondaryParts.add("Route ${selectedEntry.routeNumber}/${snapshot.entries.size}")
            }
            val secondaryLine = secondaryParts.joinToString(" • ")
            if (secondaryLine.isNotEmpty()) {
                summarySubtitleView.text = secondaryLine
                summarySubtitleView.visibility = View.VISIBLE
            } else {
                summarySubtitleView.text = ""
                summarySubtitleView.visibility = View.GONE
            }
        } else {
            primaryEtaDistanceView.text = "Calculating routes..."
            summarySubtitleView.text = ""
            summarySubtitleView.visibility = View.GONE
        }

        if (selectedEntry != null && selectedPlan?.isDriversRoute == true) {
            lastIsSelectedDriversRoute = true
            val deltaFromFastest = if (snapshot.entries.size > 1) {
                selectedEntry.canonicalMinutes - fastestMinutes
            } else {
                0
            }
            val driversLabel = formatDriversRouteBadgeLabel(deltaFromFastest)
            if (driversRouteChipView.text != driversLabel) {
                driversRouteChipView.text = driversLabel
            }
            driversRouteChipView.contentDescription = driversLabel
            if (driversRouteChipView.visibility != View.VISIBLE) {
                driversRouteChipView.visibility = View.VISIBLE
            }
        } else {
            lastIsSelectedDriversRoute = false
            if (driversRouteChipView.text.isNotEmpty()) {
                driversRouteChipView.text = ""
            }
            driversRouteChipView.contentDescription = null
            if (driversRouteChipView.visibility != View.GONE) {
                driversRouteChipView.visibility = View.GONE
            }
        }

        val resolvedEvEstimate = evUsageEstimate ?: selectedPlan?.let { plan ->
            RadarAppState.estimateRouteEvUsage(
                distanceMeters = plan.totalDistanceMeters,
                useMetricUnits = useMetricUnits
            )
        }
        val resolvedEvTier = if (resolvedEvEstimate != null) {
            if (evUsageEstimate != null) {
                evAlertTier
            } else {
                val normEvConfig = RadarAppState.activeVehicleProfile.value.toEvConfig().normalized()
                EvRangeEstimator.classifyRangeTier(
                    rangeMiles = resolvedEvEstimate.estimatedArrivalRangeMiles,
                    amberMiles = normEvConfig.evAmberRangeMiles,
                    redMiles = normEvConfig.evRedRangeMiles
                )
            }
        } else {
            EvRangeAlertTier.NORMAL
        }

        if (selectedEntry != null && resolvedEvEstimate != null) {
            lastHasEvChip = true
            lastEvAlertTier = resolvedEvTier
            val chipLabel = formatRouteEvArrivalChip(
                estimate = resolvedEvEstimate,
                useMetricUnits = useMetricUnits
            )
            if (evUsageChipView.text != chipLabel) {
                evUsageChipView.text = chipLabel
            }
            evUsageChipView.contentDescription =
                "Estimated EV arrival ${resolvedEvEstimate.estimatedArrivalPercent} percent, ${resolvedEvEstimate.estimatedArrivalRangeDisplay} remaining"
            if (evUsageChipView.visibility != View.VISIBLE) {
                evUsageChipView.visibility = View.VISIBLE
            }
        } else {
            lastHasEvChip = false
            lastEvAlertTier = EvRangeAlertTier.NORMAL
            if (evUsageChipView.text.isNotEmpty()) {
                evUsageChipView.text = ""
            }
            evUsageChipView.contentDescription = null
            if (evUsageChipView.visibility != View.GONE) {
                evUsageChipView.visibility = View.GONE
            }
        }

        goButtonView.text = autoStartSnapshot.formatGoButtonLabel()
        goButtonView.contentDescription = if (autoStartSnapshot.isCountingDown) {
            "Start navigation in ${autoStartSnapshot.remainingSeconds} seconds"
        } else {
            "Start navigation"
        }

        rebuildRouteChips(snapshot, alternatives, isNight, useMetricUnits)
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

    private fun formatRouteDistance(distanceMeters: Int, useMetricUnits: Boolean): String {
        val safeMeters = distanceMeters.coerceAtLeast(0)
        return if (useMetricUnits) {
            val km = (safeMeters / 1000.0).coerceAtLeast(0.1)
            String.format(Locale.US, "%.1f km", km)
        } else {
            val miles = (safeMeters / 1609.344).coerceAtLeast(0.1)
            String.format(Locale.US, "%.1f mi", miles)
        }
    }

    private fun rebuildRouteChips(
        snapshot: RouteOverviewSnapshot,
        alternatives: List<OpenRoutePlan>,
        isNight: Boolean,
        useMetricUnits: Boolean = false
    ) {
        routeChipsRow.removeAllViews()
        routeChipViews.clear()
        val driversIndices = mutableListOf<Int>()

        if (snapshot.entries.isEmpty()) {
            lastDriversRouteChipIndices = emptyList()
            routeChipsScrollView.visibility = View.GONE
            return
        }
        routeChipsScrollView.visibility = View.VISIBLE
        if (snapshot.entries.size <= 1 && routeChipsScrollView.scrollX != 0) {
            routeChipsScrollView.scrollTo(0, 0)
        }

        val buttonSizePx = dp(48f)
        val buttonGapPx = dp(if (isCompactLowDpiMode) 6f else 8f)
        val fastestMinutes = snapshot.entries.minOfOrNull { it.canonicalMinutes } ?: 0

        snapshot.entries.forEach { entry ->
            val idx = entry.routeIndex
            val isSelected = entry.isSelected
            val numberLabel = entry.routeNumber.toString()
            val plan = alternatives.getOrNull(idx)
            val isDriversRoute = plan?.isDriversRoute == true
            if (isDriversRoute) {
                driversIndices.add(idx)
            }
            val distStr = formatRouteDistance(entry.distanceMeters, useMetricUnits)
            val viaRoad = formatViaRoadLabel(plan?.routeSummary)
            val viaDesc = viaRoad?.let { " via $it" }.orEmpty()
            val deltaFromFastest = if (snapshot.entries.size > 1) {
                entry.canonicalMinutes - fastestMinutes
            } else {
                0
            }

            val chipBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12f).toFloat()
                if (isSelected) {
                    setColor(if (isNight) Color.rgb(2, 132, 199) else Color.rgb(3, 105, 161))
                    setStroke(dp(2.0f).coerceAtLeast(2), Color.rgb(0, 229, 255))
                } else if (isDriversRoute) {
                    if (isNight) {
                        setColor(Color.argb(238, 12, 34, 58))
                        setStroke(dp(1.6f).coerceAtLeast(2), Color.rgb(56, 189, 248))
                    } else {
                        setColor(Color.rgb(224, 242, 254))
                        setStroke(dp(1.6f).coerceAtLeast(2), Color.rgb(2, 132, 199))
                    }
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

            val chipTextColor = when {
                isSelected || isNight -> Color.WHITE
                isDriversRoute -> Color.rgb(3, 105, 161)
                else -> Color.rgb(15, 23, 42)
            }

            val chip = TextView(context).apply {
                if (isDriversRoute) {
                    val pillLabel = formatDriversRouteBadgeLabel(deltaFromFastest)
                    val iconDrawable = SteeringWheelIconDrawable(
                        sizePx = dp(if (isCompactLowDpiMode) 14f else 15f),
                        tintColor = if (isSelected) Color.WHITE else if (isNight) Color.rgb(56, 189, 248) else Color.rgb(2, 132, 199)
                    )
                    text = pillLabel
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 1
                    includeFontPadding = false
                    minWidth = buttonSizePx
                    minHeight = buttonSizePx
                    setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                    compoundDrawablePadding = dp(5f)
                    setCompoundDrawablesRelative(iconDrawable, null, null, null)
                    background = chipBg
                    setTextColor(chipTextColor)
                    contentDescription = if (isSelected) {
                        "Route $numberLabel, $DRIVERS_ROUTE_LABEL selected, ${entry.canonicalMinutes} minutes, $distStr$viaDesc"
                    } else {
                        "Select route $numberLabel, $DRIVERS_ROUTE_LABEL, ${entry.mapPill.text}, $distStr$viaDesc"
                    }
                    layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, buttonSizePx).apply {
                        if (idx > 0) marginStart = buttonGapPx
                    }
                } else {
                    text = numberLabel
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    includeFontPadding = false
                    minWidth = buttonSizePx
                    minHeight = buttonSizePx
                    setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                    background = chipBg
                    setTextColor(chipTextColor)
                    contentDescription = if (isSelected) {
                        "Route $numberLabel selected, ${entry.canonicalMinutes} minutes, $distStr$viaDesc"
                    } else {
                        "Select route $numberLabel, ${entry.mapPill.text}, $distStr$viaDesc"
                    }
                    layoutParams = LayoutParams(buttonSizePx, buttonSizePx).apply {
                        if (idx > 0) marginStart = buttonGapPx
                    }
                }
            }
            AutoHudTextFit.applyScaledSingleLineText(
                chip,
                if (isDriversRoute) 13.5f else 16f,
                isCompactLowDpi = isCompactLowDpiMode
            )
            routeChipViews.add(idx to chip)
            routeChipsRow.addView(chip)
        }
        lastDriversRouteChipIndices = driversIndices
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
            destinationTitleView.setTextColor(Color.rgb(226, 232, 240))
            primaryEtaDistanceView.setTextColor(Color.WHITE)
            summarySubtitleView.setTextColor(Color.rgb(186, 200, 220))
            cancelBg.setColor(Color.rgb(30, 41, 59))
            cancelBg.setStroke(dp(1f), Color.rgb(100, 116, 139))
            cancelButtonView.setTextColor(Color.rgb(226, 232, 240))
        } else {
            cardBg.setColor(Color.argb(248, 248, 250, 252))
            cardBg.setStroke(dp(1.5f), Color.argb(200, 15, 23, 42))
            destinationTitleView.setTextColor(Color.rgb(51, 65, 85))
            primaryEtaDistanceView.setTextColor(Color.rgb(15, 23, 42))
            summarySubtitleView.setTextColor(Color.rgb(71, 85, 105))
            cancelBg.setColor(Color.rgb(226, 232, 240))
            cancelBg.setStroke(dp(1f), Color.rgb(148, 163, 184))
            cancelButtonView.setTextColor(Color.rgb(15, 23, 42))
        }

        applyDriversRouteChipTheme(isNight = isNight)
        applyEvChipTheme(isNight = isNight, tier = lastEvAlertTier)

        // Solid Emerald Go button with high-contrast bright border
        goBg.setColor(Color.rgb(4, 120, 87)) // #047857
        goBg.setStroke(dp(1.5f), Color.rgb(52, 211, 153))
        goButtonView.setTextColor(Color.WHITE)
    }

    private fun applyDriversRouteChipTheme(isNight: Boolean) {
        val strokePx = dp(1.5f).coerceAtLeast(2)
        if (isNight) {
            driversRouteChipBg.setColor(Color.argb(238, 12, 34, 58))
            driversRouteChipBg.setStroke(strokePx, Color.rgb(56, 189, 248))
            val fg = Color.rgb(186, 230, 253)
            driversRouteChipView.setTextColor(fg)
            driversRouteChipIcon.setTintColor(Color.rgb(56, 189, 248))
        } else {
            driversRouteChipBg.setColor(Color.rgb(224, 242, 254))
            driversRouteChipBg.setStroke(strokePx, Color.rgb(2, 132, 199))
            val fg = Color.rgb(3, 105, 161)
            driversRouteChipView.setTextColor(fg)
            driversRouteChipIcon.setTintColor(fg)
        }
    }

    private fun applyEvChipTheme(isNight: Boolean, tier: EvRangeAlertTier) {
        if (!lastHasEvChip) return
        val strokePx = dp(if (tier == EvRangeAlertTier.NORMAL) 1.4f else 1.8f).coerceAtLeast(2)
        when (tier) {
            EvRangeAlertTier.RED -> {
                if (isNight) {
                    evChipBg.setColor(Color.argb(240, 69, 10, 10))
                    evChipBg.setStroke(strokePx, Color.rgb(239, 68, 68)) // #EF4444
                    evUsageChipView.setTextColor(Color.rgb(254, 202, 202))
                } else {
                    evChipBg.setColor(Color.rgb(254, 226, 226))
                    evChipBg.setStroke(strokePx, Color.rgb(220, 38, 38))
                    evUsageChipView.setTextColor(Color.rgb(153, 27, 27))
                }
            }
            EvRangeAlertTier.AMBER -> {
                if (isNight) {
                    evChipBg.setColor(Color.argb(240, 69, 26, 3))
                    evChipBg.setStroke(strokePx, Color.rgb(245, 158, 11)) // #F59E0B
                    evUsageChipView.setTextColor(Color.rgb(253, 224, 71))
                } else {
                    evChipBg.setColor(Color.rgb(254, 243, 199))
                    evChipBg.setStroke(strokePx, Color.rgb(217, 119, 6))
                    evUsageChipView.setTextColor(Color.rgb(146, 64, 14))
                }
            }
            EvRangeAlertTier.NORMAL -> {
                if (isNight) {
                    evChipBg.setColor(Color.argb(235, 4, 47, 46))
                    evChipBg.setStroke(strokePx, Color.rgb(16, 185, 129)) // #10B981
                    evUsageChipView.setTextColor(Color.rgb(110, 231, 183))
                } else {
                    evChipBg.setColor(Color.rgb(209, 250, 229))
                    evChipBg.setStroke(strokePx, Color.rgb(5, 150, 105))
                    evUsageChipView.setTextColor(Color.rgb(6, 95, 70))
                }
            }
        }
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

    private class SteeringWheelIconDrawable(
        private var sizePx: Int,
        tintColor: Int
    ) : Drawable() {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = tintColor
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = tintColor
        }

        init {
            setBounds(0, 0, sizePx, sizePx)
        }

        fun setTintColor(color: Int) {
            strokePaint.color = color
            fillPaint.color = color
            invalidateSelf()
        }

        fun updateSizePx(newSizePx: Int) {
            sizePx = newSizePx.coerceAtLeast(1)
            setBounds(0, 0, sizePx, sizePx)
            invalidateSelf()
        }

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx

        override fun draw(canvas: Canvas) {
            val b = bounds
            val dim = minOf(b.width(), b.height()).toFloat().coerceAtLeast(1f)
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val rimStroke = (dim * 0.14f).coerceAtLeast(1.5f)
            val rimRadius = (dim / 2f) - (rimStroke / 2f)
            val hubRadius = rimRadius * 0.25f

            strokePaint.strokeWidth = rimStroke
            canvas.drawCircle(cx, cy, rimRadius, strokePaint)
            canvas.drawCircle(cx, cy, hubRadius, fillPaint)

            strokePaint.strokeWidth = (rimStroke * 0.92f).coerceAtLeast(1.3f)
            // Left spoke (9 o'clock)
            canvas.drawLine(
                cx - hubRadius * 0.7f,
                cy,
                cx - rimRadius * 0.92f,
                cy - rimRadius * 0.12f,
                strokePaint
            )
            // Right spoke (3 o'clock)
            canvas.drawLine(
                cx + hubRadius * 0.7f,
                cy,
                cx + rimRadius * 0.92f,
                cy - rimRadius * 0.12f,
                strokePaint
            )
            // Bottom spoke (6 o'clock)
            canvas.drawLine(
                cx,
                cy + hubRadius * 0.7f,
                cx,
                cy + rimRadius * 0.92f,
                strokePaint
            )
        }

        override fun setAlpha(alpha: Int) {
            strokePaint.alpha = alpha
            fillPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            strokePaint.colorFilter = colorFilter
            fillPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        const val PRIMARY_ETA_TEXT_SIZE_SP: Float = 19.5f
        const val PRIMARY_ETA_COMPACT_TEXT_SIZE_SP: Float = 18.5f
        const val EV_CHIP_TEXT_SIZE_SP: Float = 13f
        const val SECONDARY_SUMMARY_TEXT_SIZE_SP: Float = 13f
        const val DRIVERS_ROUTE_LABEL: String = "Driver's Route"

        /**
         * Pure-JVM formatter for Android Auto Driver's Route pills and header badges,
         * pairing `"Driver's Route"` with an optional `+X min` / `-X min` delta when non-zero.
         */
        fun formatDriversRouteBadgeLabel(deltaFromFastest: Int = 0): String = when {
            deltaFromFastest > 0 -> "$DRIVERS_ROUTE_LABEL • +$deltaFromFastest min"
            deltaFromFastest < 0 -> "$DRIVERS_ROUTE_LABEL • $deltaFromFastest min"
            else -> DRIVERS_ROUTE_LABEL
        }

        /**
         * Formats the Android Auto Route Overview EV chip with both estimated arrival battery %
         * and arrival remaining range (e.g. `"⚡ 78% • 192 mi"` or `"⚡ 78% • 309 km"` in Metric).
         */
        fun formatRouteEvArrivalChip(
            estimate: EvRangeEstimator.RouteEvUsageEstimate,
            useMetricUnits: Boolean = false
        ): String {
            val cleanDisplay = estimate.estimatedArrivalRangeDisplay.trim()
            val expectedSuffix = if (useMetricUnits) "km" else "mi"
            val rangeText = if (
                cleanDisplay.isNotEmpty() &&
                cleanDisplay.endsWith(expectedSuffix, ignoreCase = true)
            ) {
                cleanDisplay
            } else if (estimate.estimatedArrivalRangeMiles.isFinite() && estimate.estimatedArrivalRangeMiles >= 0.0) {
                if (useMetricUnits) {
                    val km = (estimate.estimatedArrivalRangeMiles * EvRangeEstimator.KM_PER_MILE)
                        .roundToInt()
                        .coerceAtLeast(0)
                    "$km km"
                } else {
                    val mi = estimate.estimatedArrivalRangeMiles.roundToInt().coerceAtLeast(0)
                    "$mi mi"
                }
            } else {
                cleanDisplay
            }
            return if (rangeText.isNotEmpty()) {
                "⚡ ${estimate.estimatedArrivalPercent}% • $rangeText"
            } else {
                "⚡ ${estimate.estimatedArrivalPercent}%"
            }
        }
    }
}
