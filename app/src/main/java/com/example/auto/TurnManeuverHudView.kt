package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.service.DirectionProgressFormatter
import com.example.service.EtaStabilizer
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Top-right Android Auto turn-by-turn maneuver countdown HUD card stacked cleanly
 * ABOVE DrivingSessionPanelView and flush-aligned to the right edge of the viewport.
 *
 * Includes:
 * - Road-class-aware Lane Choice Indicators rendered directly ABOVE the main turn directional arrow
 *   (1.5 miles / 2,414 m on Highways & Controlled-Access roads; 750 ft / 229 m on surface streets).
 * - Crisp directional maneuver arrow + enlarged countdown distance (mi -> ft) + Highway Exit badge
 *   (e.g. "EXIT 14B") + stabilized traffic-aware ETA chip.
 * - Animated horizontal direction progress bar (Cyan -> Amber within 500 ft).
 * - Prominent high-contrast Current Road Name directly underneath the turn instruction & progress bar,
 *   paired with a one-tap >=48dp "END TRIP" quick-action button.
 */
class TurnManeuverHudView(context: Context) : LinearLayout(context) {

    companion object {
        const val VISIBILITY_THRESHOLD_METERS: Int = 2414 // 1.5 miles
        const val FEET_SWITCH_THRESHOLD_METERS: Int = 322 // ~0.20 miles (1,056 ft)
        const val IMMINENT_TURN_FEET: Int = 500
        const val HIGHWAY_LANE_GUIDANCE_MAX_METERS: Int = 2_414 // 1.5 miles (7,920 ft)
        const val SURFACE_LANE_GUIDANCE_MAX_METERS: Int = 229 // 750 ft
        const val LANE_GUIDANCE_MAX_METERS: Int = SURFACE_LANE_GUIDANCE_MAX_METERS
        private const val METERS_PER_MILE = 1609.344
        private const val FEET_PER_METER = 3.2808399

        fun shouldShowForStep(step: NavStepPreview?): Boolean {
            if (step == null) return false
            if (step.isRecalculating) return true
            if (!step.maneuverDirection.isActionableTurn) return false
            return step.distanceMeters in 0..VISIBILITY_THRESHOLD_METERS
        }

        fun shouldShowForActiveRoute(step: NavStepPreview?): Boolean = step != null

        fun laneGuidanceThresholdMeters(
            isHighwayRoad: Boolean,
            highwayAdvanceMiles: Float = 1.5f,
            surfaceAdvanceFeet: Int = 750
        ): Int {
            return if (isHighwayRoad) {
                (highwayAdvanceMiles.coerceIn(0.5f, 3.0f) * METERS_PER_MILE).roundToInt()
            } else {
                (surfaceAdvanceFeet.coerceIn(300, 1500) / FEET_PER_METER).roundToInt()
            }
        }

        fun shouldShowLaneGuidance(
            step: NavStepPreview?,
            highwayAdvanceMiles: Float = 1.5f,
            surfaceAdvanceFeet: Int = 750
        ): Boolean {
            if (step == null || step.isRecalculating) return false
            if (step.laneGuidance.isEmpty()) return false
            val maxMeters = laneGuidanceThresholdMeters(
                isHighwayRoad = step.isHighwayRoad,
                highwayAdvanceMiles = highwayAdvanceMiles,
                surfaceAdvanceFeet = surfaceAdvanceFeet
            )
            return step.distanceMeters in 0..maxMeters
        }

        fun formatCountdownDistance(distanceMeters: Int): String {
            val meters = distanceMeters.coerceAtLeast(0)
            return if (meters >= FEET_SWITCH_THRESHOLD_METERS) {
                val miles = meters / METERS_PER_MILE
                String.format(Locale.US, "%.1f mi", miles)
            } else {
                val rawFeet = (meters * FEET_PER_METER).roundToInt()
                when {
                    rawFeet < 40 -> "NOW"
                    rawFeet < 150 -> "${((rawFeet + 5) / 10) * 10} ft"
                    rawFeet < 500 -> "${((rawFeet + 12) / 25) * 25} ft"
                    else -> "${((rawFeet + 25) / 50) * 50} ft"
                }
            }
        }

        fun formatRemainingTripDistance(remainingMeters: Int): String {
            if (remainingMeters <= 0) return ""
            return if (remainingMeters < FEET_SWITCH_THRESHOLD_METERS) {
                formatCountdownDistance(remainingMeters)
            } else {
                val miles = remainingMeters / METERS_PER_MILE
                if (miles >= 100.0) {
                    String.format(Locale.US, "%.0f mi", miles)
                } else {
                    String.format(Locale.US, "%.1f mi", miles)
                }
            }
        }

        fun isImminent(distanceMeters: Int): Boolean {
            val feet = (distanceMeters.coerceAtLeast(0) * FEET_PER_METER).roundToInt()
            return feet <= IMMINENT_TURN_FEET
        }

        private val MANEUVER_PREFIX_REGEX = Regex(
            """^(?:continue|stay|keep|follow|proceed|head\s+(?:north|south|east|west|northeast|northwest|southeast|southwest)|turn\s+(?:slight\s+|sharp\s+)?(?:left|right)|bear\s+(?:left|right)|merge|take\s+exit\s+\S+)\s+(?:on|onto|toward|towards|via)\s+""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Normalizes road strings so identical or redundant primary/current road labels
         * (e.g. "I-287 E • Cross Westchester Expy E" repeated on two consecutive lines)
         * are detected reliably regardless of punctuation, bullets, maneuver prefixes, or casing.
         */
        internal fun normalizeRoadKey(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val stripped = raw.trim().replace(MANEUVER_PREFIX_REGEX, "")
            return stripped
                .lowercase(Locale.US)
                .replace(Regex("""[^a-z0-9]+"""), " ")
                .trim()
        }

        /**
         * Deduplicates repeated compound road segments separated by bullets/slashes
         * (e.g., "I-287 E • I-287 E" -> "I-287 E").
         */
        fun deduplicateRoadDisplay(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            if (!trimmed.contains('•') && !trimmed.contains('/') && !trimmed.contains('|')) {
                return trimmed
            }
            val delimiter = when {
                trimmed.contains('•') -> " • "
                trimmed.contains('|') -> " | "
                else -> " / "
            }
            val seen = LinkedHashSet<String>()
            val unique = mutableListOf<String>()
            trimmed.split('•', '/', '|').forEach { part ->
                val clean = part.trim()
                val key = normalizeRoadKey(clean)
                if (clean.isNotEmpty() && key.isNotEmpty() && seen.add(key)) {
                    unique.add(clean)
                }
            }
            return if (unique.isEmpty()) trimmed else unique.joinToString(delimiter)
        }

        fun isDuplicateRoadName(primaryRoad: String?, secondaryRoad: String?): Boolean {
            val p = normalizeRoadKey(primaryRoad)
            val s = normalizeRoadKey(secondaryRoad)
            if (p.isEmpty() || s.isEmpty()) return false
            if (p == s) return true
            // Suppress redundant secondary label when the primary road already contains it cleanly
            if (s.length >= 4 && p.contains(s)) return true
            if (p.length >= 4 && s.contains(p)) return true
            // Handle reordered multi-part aliases (e.g., "I-287 E • Cross Westchester Expy E" vs "Cross Westchester Expy E • I-287 E")
            val pParts = primaryRoad.orEmpty()
                .split('•', '/', '|')
                .map { normalizeRoadKey(it) }
                .filter { it.length >= 3 }
                .toSet()
            val sParts = secondaryRoad.orEmpty()
                .split('•', '/', '|')
                .map { normalizeRoadKey(it) }
                .filter { it.length >= 3 }
                .toSet()
            if (pParts.isNotEmpty() && sParts.isNotEmpty()) {
                if (sParts.all { it in pParts } || pParts.all { it in sParts }) return true
            }
            return false
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val arrowColumn: LinearLayout
    private val laneGuidanceStripView: LaneGuidanceStripView
    private val arrowView: ManeuverArrowView
    private val distanceView: TextView
    private val exitBadgeView: TextView
    private val actionView: TextView
    private val etaDividerView: View
    private val etaContainer: LinearLayout
    private val etaView: TextView
    private val etaRemainingDistanceView: TextView
    private val roadView: TextView
    private val nowTravelingView: TextView
    private val directionProgressBar: DirectionProgressBarView
    private val footerRow: LinearLayout
    private val footerLeftColumn: LinearLayout
    private val currentRoadNameView: TextView
    private val endTripButtonView: TextView
    private var compactTopBarMode: Boolean = false
    private var isCompactLowDpiMode: Boolean = false
    val isCompactTopBarMode: Boolean get() = compactTopBarMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode

    private val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16f).toFloat()
    }
    private val exitBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val actionBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val etaBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }
    private val endTripButtonDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }

    private var lastIsNight: Boolean? = null
    private var lastIsImminent: Boolean = false
    private var lastRecalculating: Boolean = false
    private var lastDirection: ManeuverDirection = ManeuverDirection.STRAIGHT

    val distanceText: String get() = distanceView.text.toString()
    val exitBadgeText: String get() = exitBadgeView.text.toString()
    val isExitBadgeVisible: Boolean get() = exitBadgeView.visibility == View.VISIBLE
    val actionText: String get() = actionView.text.toString()
    val roadText: String get() = roadView.text.toString()
    val currentRoadText: String get() = currentRoadNameView.text.toString()
    val isCurrentRoadVisible: Boolean get() = currentRoadNameView.visibility == View.VISIBLE
    val currentRoadTextSizeSp: Float
        get() {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f)
            return currentRoadNameView.textSize / (dm.density * fontScale)
        }
    val endTripButtonText: String get() = endTripButtonView.text.toString()
    val endTripButtonTextColor: Int get() = endTripButtonView.currentTextColor
    val isEndTripButtonVisible: Boolean get() = endTripButtonView.visibility == View.VISIBLE

    /**
     * Verifies after measure/layout that the horizontal maneuver progress bar terminates strictly
     * to the left of the END TRIP button without clipping or overlapping behind it.
     */
    fun isProgressBarLeftOfEndTrip(): Boolean {
        if (directionProgressBar.width <= 0 || endTripButtonView.width <= 0) return false
        val progressRightInFooter = footerLeftColumn.left + directionProgressBar.right
        return progressRightInFooter <= endTripButtonView.left
    }
    val etaText: String get() = etaView.text.toString()
    val etaClockText: String get() = etaView.text.toString()
    val etaRemainingDistanceText: String get() = etaRemainingDistanceView.text.toString()
    val etaTextSizeSp: Float
        get() {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f)
            return etaView.textSize / (dm.density * fontScale)
        }
    val isEtaBlockVisible: Boolean get() = etaContainer.visibility == View.VISIBLE
    val isLaneGuidanceVisible: Boolean get() = laneGuidanceStripView.visibility == View.VISIBLE
    val renderedLaneCount: Int get() = laneGuidanceStripView.laneCount
    val nowTravelingText: String get() = nowTravelingView.text.toString()
    val progressFraction: Float get() = directionProgressBar.progress

    init {
        orientation = VERTICAL
        setPadding(dp(13f), dp(10f), dp(14f), dp(10f))
        elevation = dp(6f).toFloat()

        val mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Left column: Lane-Choice Indicator strip directly ABOVE the main directional turn arrow
        arrowColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(10f)
            }
        }

        laneGuidanceStripView = LaneGuidanceStripView(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(26f)
            ).apply {
                bottomMargin = dp(4f)
            }
        }

        arrowView = ManeuverArrowView(context).apply {
            layoutParams = LayoutParams(dp(46f), dp(46f))
        }

        arrowColumn.addView(laneGuidanceStripView)
        arrowColumn.addView(arrowView)

        val textColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        distanceView = TextView(context).apply {
            text = "1.5 mi"
            textSize = 22f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }

        exitBadgeView = TextView(context).apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        actionView = TextView(context).apply {
            text = "TURN RIGHT"
            textSize = 11.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        etaDividerView = View(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(dp(1f).coerceAtLeast(1), dp(40f)).apply {
                marginStart = dp(8f)
                marginEnd = dp(8f)
            }
        }

        etaView = TextView(context).apply {
            text = ""
            textSize = 19.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
            includeFontPadding = false
        }

        etaRemainingDistanceView = TextView(context).apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        etaContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(etaView)
            addView(etaRemainingDistanceView)
        }

        roadView = TextView(context).apply {
            text = ""
            textSize = 15f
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

        // Kept updated for telemetry queries while current road is rendered prominently below
        // the turn instruction and progress bar in currentRoadNameView.
        nowTravelingView = TextView(context).apply {
            text = "Now traveling on route"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }

        directionProgressBar = DirectionProgressBarView(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(4f)
            ).apply {
                marginStart = dp(4f)
                marginEnd = dp(4f)
            }
        }

        // Footer directly beneath next-turn instruction:
        // Left (weight=1): Constrained progress bar + optional distinct Current Road Name,
        //   guaranteed to terminate cleanly to the left of END TRIP without clipping behind it.
        // Right: One-tap >=48dp "END TRIP" quick-action button with crisp white (#FFFFFF) label.
        footerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        footerLeftColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10f)
            }
        }

        currentRoadNameView = TextView(context).apply {
            text = ""
            textSize = 18.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(5f)
            }
        }

        footerLeftColumn.addView(directionProgressBar)
        footerLeftColumn.addView(currentRoadNameView)

        endTripButtonView = TextView(context).apply {
            text = "END TRIP"
            textSize = 13f
            letterSpacing = 0.04f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            minHeight = dp(48f)
            minWidth = dp(88f)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            contentDescription = "End trip early"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        footerRow.addView(footerLeftColumn)
        footerRow.addView(endTripButtonView)

        topRow.addView(distanceView)
        topRow.addView(exitBadgeView)
        topRow.addView(actionView)
        textColumn.addView(topRow)
        textColumn.addView(roadView)

        mainRow.addView(arrowColumn)
        mainRow.addView(textColumn)
        mainRow.addView(etaDividerView)
        mainRow.addView(etaContainer)

        background = cardBackgroundDrawable
        exitBadgeView.background = exitBadgeDrawable
        exitBadgeView.setTextColor(Color.WHITE)
        actionView.background = actionBadgeDrawable
        actionView.setTextColor(Color.WHITE)
        etaContainer.background = etaBadgeDrawable
        endTripButtonView.background = endTripButtonDrawable
        endTripButtonView.setTextColor(Color.WHITE)

        addView(mainRow)
        addView(nowTravelingView)
        addView(footerRow)

        applyStyling(isNight = true, imminent = false, recalculating = false)
    }

    /**
     * Enables compact/low-DPI 1.2x text enlargement with tightened 5-6dp card padding and
     * single-line auto-fit sizing so turn telemetry never clips on 800x480 SYNC 3 displays.
     */
    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        applyDensityTypographyAndPadding()
    }

    /**
     * Switches between the standalone vertical card layout and the slim side-by-side horizontal
     * top bar layout so Navigation and Driving Session share one compact top row without
     * obstructing the center of the portrait map.
     */
    fun setCompactTopBarMode(compact: Boolean) {
        if (compactTopBarMode == compact) return
        compactTopBarMode = compact
        applyDensityTypographyAndPadding()
    }

    private fun applyDensityTypographyAndPadding() {
        val compact = compactTopBarMode
        val lowDpi = isCompactLowDpiMode
        if (compact) {
            if (lowDpi) {
                setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
            } else {
                setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
            }
            (arrowColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 5f else 7f)
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(36f)
                height = dp(36f)
            }
            (laneGuidanceStripView.layoutParams as? LayoutParams)?.apply {
                height = dp(20f)
                bottomMargin = dp(2f)
            }
            AutoHudTextFit.applyScaledSingleLineText(distanceView, 17.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(exitBadgeView, 11f, lowDpi)
            exitBadgeView.setPadding(dp(5f), dp(2f), dp(5f), dp(2f))
            AutoHudTextFit.applyScaledSingleLineText(actionView, 10.5f, lowDpi)
            actionView.setPadding(dp(5f), dp(2f), dp(5f), dp(2f))
            (etaDividerView.layoutParams as? LayoutParams)?.apply {
                height = dp(28f)
                marginStart = dp(5f)
                marginEnd = dp(5f)
            }
            etaContainer.setPadding(dp(if (lowDpi) 5f else 6f), dp(3f), dp(if (lowDpi) 5f else 6f), dp(3f))
            AutoHudTextFit.applyScaledSingleLineText(etaView, 15f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(etaRemainingDistanceView, 10.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(roadView, 13.5f, lowDpi)
            (directionProgressBar.layoutParams as? LayoutParams)?.apply {
                height = dp(4f)
                topMargin = 0
                marginStart = dp(4f)
                marginEnd = dp(4f)
            }
            (footerRow.layoutParams as? LayoutParams)?.topMargin = dp(4f)
            (footerLeftColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 6f else 8f)
            (currentRoadNameView.layoutParams as? LayoutParams)?.topMargin = dp(3f)
            AutoHudTextFit.applyScaledSingleLineText(currentRoadNameView, 14.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(endTripButtonView, 11.5f, lowDpi)
            endTripButtonView.minHeight = dp(48f)
            endTripButtonView.minWidth = dp(74f)
            endTripButtonView.setPadding(dp(if (lowDpi) 7f else 9f), dp(5f), dp(if (lowDpi) 7f else 9f), dp(5f))
        } else {
            if (lowDpi) {
                setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
            } else {
                setPadding(dp(13f), dp(10f), dp(14f), dp(10f))
            }
            (arrowColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 6f else 10f)
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(46f)
                height = dp(46f)
            }
            (laneGuidanceStripView.layoutParams as? LayoutParams)?.apply {
                height = dp(26f)
                bottomMargin = dp(4f)
            }
            AutoHudTextFit.applyScaledSingleLineText(distanceView, 22f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(exitBadgeView, 12.5f, lowDpi)
            exitBadgeView.setPadding(dp(if (lowDpi) 5f else 7f), dp(2.5f), dp(if (lowDpi) 5f else 7f), dp(2.5f))
            AutoHudTextFit.applyScaledSingleLineText(actionView, 11.5f, lowDpi)
            actionView.setPadding(dp(if (lowDpi) 5f else 7f), dp(2.5f), dp(if (lowDpi) 5f else 7f), dp(2.5f))
            (etaDividerView.layoutParams as? LayoutParams)?.apply {
                height = dp(40f)
                marginStart = dp(if (lowDpi) 5f else 8f)
                marginEnd = dp(if (lowDpi) 5f else 8f)
            }
            etaContainer.setPadding(dp(if (lowDpi) 6f else 9f), dp(4f), dp(if (lowDpi) 6f else 9f), dp(4f))
            AutoHudTextFit.applyScaledSingleLineText(etaView, 19.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(etaRemainingDistanceView, 12.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(roadView, 15f, lowDpi)
            (directionProgressBar.layoutParams as? LayoutParams)?.apply {
                height = dp(4f)
                topMargin = 0
                marginStart = dp(4f)
                marginEnd = dp(4f)
            }
            (footerRow.layoutParams as? LayoutParams)?.topMargin = dp(if (lowDpi) 4f else 6f)
            (footerLeftColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 6f else 10f)
            (currentRoadNameView.layoutParams as? LayoutParams)?.topMargin = dp(if (lowDpi) 3f else 5f)
            AutoHudTextFit.applyScaledSingleLineText(currentRoadNameView, 18.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(endTripButtonView, 13f, lowDpi)
            endTripButtonView.minHeight = dp(48f)
            endTripButtonView.minWidth = dp(88f)
            endTripButtonView.setPadding(dp(if (lowDpi) 8f else 12f), dp(6f), dp(if (lowDpi) 8f else 12f), dp(6f))
        }
        requestLayout()
    }

    fun updateManeuver(
        step: NavStepPreview,
        isNight: Boolean,
        bearingDeg: Double? = null,
        currentRoadName: String? = null,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750
    ) {
        val imminent = !step.isRecalculating && isImminent(step.distanceMeters)
        lastDirection = step.maneuverDirection
        arrowView.setDirection(step.maneuverDirection)

        val showLanes = shouldShowLaneGuidance(
            step = step,
            highwayAdvanceMiles = highwayAdvanceMiles,
            surfaceAdvanceFeet = surfaceAdvanceFeet
        )
        if (showLanes) {
            laneGuidanceStripView.updateLanes(
                lanes = step.laneGuidance,
                isNight = isNight,
                imminent = imminent
            )
            if (laneGuidanceStripView.visibility != View.VISIBLE) {
                laneGuidanceStripView.visibility = View.VISIBLE
            }
        } else if (laneGuidanceStripView.visibility != View.GONE) {
            laneGuidanceStripView.updateLanes(emptyList(), isNight = isNight, imminent = imminent)
            laneGuidanceStripView.visibility = View.GONE
        }

        val nextExitNumber = if (!step.isRecalculating) {
            step.exitNumber?.trim()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        if (nextExitNumber != null) {
            val badgeText = "EXIT ${nextExitNumber.uppercase(Locale.US)}"
            if (exitBadgeView.text != badgeText) exitBadgeView.text = badgeText
            if (exitBadgeView.visibility != View.VISIBLE) exitBadgeView.visibility = View.VISIBLE
        } else {
            if (exitBadgeView.text.isNotEmpty()) exitBadgeView.text = ""
            if (exitBadgeView.visibility != View.GONE) exitBadgeView.visibility = View.GONE
        }

        val nextDistance: String
        val nextAction: String
        val nextRoad: String
        if (step.isRecalculating) {
            nextDistance = "REROUTE"
            nextAction = "UPDATING"
            nextRoad = "Calculating new route..."
        } else {
            nextDistance = formatCountdownDistance(step.distanceMeters)
            nextAction = step.maneuverDirection.shortLabel.uppercase(Locale.US)
            nextRoad = deduplicateRoadDisplay(step.roadName.ifBlank { step.instruction })
        }
        if (distanceView.text != nextDistance) distanceView.text = nextDistance
        if (actionView.text != nextAction) actionView.text = nextAction
        if (roadView.text != nextRoad) roadView.text = nextRoad

        val hasRemainingTrip = !step.isRecalculating && (step.remainingMeters > 0 || step.remainingSeconds > 0)
        val nextArrivalClock = if (hasRemainingTrip) {
            EtaStabilizer.formatArrivalClockTime(
                remainingSeconds = step.remainingSeconds,
                remainingMeters = step.remainingMeters,
                is24Hour = android.text.format.DateFormat.is24HourFormat(context)
            )
        } else {
            ""
        }
        val nextRemainingDuration = if (hasRemainingTrip) {
            EtaStabilizer.formatRemainingMinutes(
                remainingSeconds = step.remainingSeconds,
                remainingMeters = step.remainingMeters
            )
        } else {
            ""
        }
        val nextRemainingDist = if (!step.isRecalculating && step.remainingMeters > 0) {
            formatRemainingTripDistance(step.remainingMeters)
        } else {
            ""
        }
        val nextRemainingSummary = listOf(nextRemainingDuration, nextRemainingDist)
            .filter { it.isNotBlank() }
            .joinToString(" • ")

        if (nextArrivalClock.isNotBlank()) {
            if (etaView.text != nextArrivalClock) etaView.text = nextArrivalClock
            if (etaContainer.visibility != View.VISIBLE) etaContainer.visibility = View.VISIBLE
            if (etaDividerView.visibility != View.VISIBLE) etaDividerView.visibility = View.VISIBLE
            if (nextRemainingSummary.isNotBlank()) {
                if (etaRemainingDistanceView.text != nextRemainingSummary) {
                    etaRemainingDistanceView.text = nextRemainingSummary
                }
                if (etaRemainingDistanceView.visibility != View.VISIBLE) {
                    etaRemainingDistanceView.visibility = View.VISIBLE
                }
            } else {
                if (etaRemainingDistanceView.text.isNotEmpty()) etaRemainingDistanceView.text = ""
                if (etaRemainingDistanceView.visibility != View.GONE) {
                    etaRemainingDistanceView.visibility = View.GONE
                }
            }
        } else {
            if (etaView.text.isNotEmpty()) etaView.text = ""
            if (etaRemainingDistanceView.text.isNotEmpty()) etaRemainingDistanceView.text = ""
            if (etaContainer.visibility != View.GONE) etaContainer.visibility = View.GONE
            if (etaDividerView.visibility != View.GONE) etaDividerView.visibility = View.GONE
        }

        val roadForNowTraveling = currentRoadName?.trim()?.takeIf { it.isNotBlank() }
            ?: step.roadName.trim().takeIf { it.isNotBlank() }
        val nextNowTraveling = DirectionProgressFormatter.formatNowTraveling(
            bearingDeg = bearingDeg,
            roadName = roadForNowTraveling
        )
        if (nowTravelingView.text != nextNowTraveling) {
            nowTravelingView.text = nextNowTraveling
        }

        // Deduplicate road name: only show secondary currentRoadNameView when it differs from both
        // the primary maneuver road line and instruction so identical street copy never repeats.
        val distinctCurrentRoad = deduplicateRoadDisplay(currentRoadName)
            .takeIf {
                it.isNotBlank() &&
                    !isDuplicateRoadName(nextRoad, it) &&
                    !isDuplicateRoadName(step.instruction, it)
            }

        if (distinctCurrentRoad != null) {
            if (currentRoadNameView.text != distinctCurrentRoad) {
                currentRoadNameView.text = distinctCurrentRoad
            }
            if (currentRoadNameView.visibility != View.VISIBLE) {
                currentRoadNameView.visibility = View.VISIBLE
            }
        } else {
            if (currentRoadNameView.text.isNotEmpty()) currentRoadNameView.text = ""
            if (currentRoadNameView.visibility != View.GONE) {
                currentRoadNameView.visibility = View.GONE
            }
        }

        val nextProgress = if (step.isRecalculating) {
            0.25f
        } else {
            DirectionProgressFormatter.computeStepProgress(
                remainingMeters = step.distanceMeters,
                initialStepMeters = step.stepInitialDistanceMeters
            )
        }
        directionProgressBar.updateProgress(
            progress = nextProgress,
            imminent = imminent || step.isRecalculating,
            isNight = isNight
        )

        applyStyling(isNight = isNight, imminent = imminent, recalculating = step.isRecalculating)
    }

    fun hitTestEndTripButton(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE || endTripButtonView.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        endTripButtonView.getLocationInWindow(loc)
        val pad = 10f * density
        return screenX in (loc[0] - pad)..(loc[0] + endTripButtonView.width + pad) &&
            screenY in (loc[1] - pad)..(loc[1] + endTripButtonView.height + pad)
    }

    internal fun hitTestEndTripButtonLocal(localX: Float, localY: Float): Boolean {
        if (visibility != View.VISIBLE || endTripButtonView.visibility != View.VISIBLE) return false
        val parentRow = endTripButtonView.parent as? View ?: return false
        val left = parentRow.left + endTripButtonView.left
        val top = parentRow.top + endTripButtonView.top
        val right = left + endTripButtonView.width
        val bottom = top + endTripButtonView.height
        return localX in left.toFloat()..right.toFloat() &&
            localY in top.toFloat()..bottom.toFloat()
    }

    fun refreshTheme(isNight: Boolean) {
        if (lastIsNight == isNight) return
        applyStyling(isNight = isNight, imminent = lastIsImminent, recalculating = lastRecalculating)
    }

    private fun applyStyling(isNight: Boolean, imminent: Boolean, recalculating: Boolean) {
        if (lastIsNight == isNight && lastIsImminent == imminent && lastRecalculating == recalculating) {
            return
        }
        lastIsNight = isNight
        lastIsImminent = imminent
        lastRecalculating = recalculating

        val accentBorder = when {
            recalculating -> Color.rgb(245, 158, 11)
            imminent -> Color.rgb(245, 158, 11)
            isNight -> Color.rgb(0, 229, 255)
            else -> Color.rgb(3, 105, 161)
        }

        if (isNight) {
            cardBackgroundDrawable.setColor(Color.argb(238, 11, 17, 30))
        } else {
            cardBackgroundDrawable.setColor(Color.argb(246, 248, 250, 252))
        }
        cardBackgroundDrawable.setStroke(dp(if (imminent || recalculating) 2.2f else 1.4f), accentBorder)

        val badgeColor = when {
            recalculating || imminent -> Color.rgb(194, 94, 0)
            isNight -> Color.rgb(3, 105, 161)
            else -> Color.rgb(15, 23, 42)
        }
        exitBadgeDrawable.setColor(if (isNight) Color.rgb(4, 120, 87) else Color.rgb(6, 95, 70))
        exitBadgeDrawable.setStroke(dp(1.2f).coerceAtLeast(1), Color.rgb(167, 243, 208))
        actionBadgeDrawable.setColor(badgeColor)
        etaBadgeDrawable.setColor(if (isNight) Color.argb(215, 18, 32, 50) else Color.rgb(226, 238, 235))
        etaBadgeDrawable.setStroke(
            dp(1f).coerceAtLeast(1),
            if (isNight) Color.argb(120, 110, 231, 183) else Color.argb(120, 4, 120, 87)
        )
        etaDividerView.setBackgroundColor(
            if (isNight) Color.argb(85, 148, 163, 184) else Color.argb(95, 100, 116, 139)
        )
        etaView.setTextColor(if (isNight) Color.rgb(110, 231, 183) else Color.rgb(4, 120, 87))
        etaRemainingDistanceView.setTextColor(if (isNight) Color.rgb(203, 213, 225) else Color.rgb(51, 65, 85))

        distanceView.setTextColor(
            when {
                imminent && isNight -> Color.rgb(253, 224, 71)
                imminent && !isNight -> Color.rgb(180, 83, 9)
                isNight -> Color.WHITE
                else -> Color.rgb(15, 23, 42)
            }
        )
        roadView.setTextColor(if (isNight) Color.rgb(203, 213, 225) else Color.rgb(51, 65, 85))
        currentRoadNameView.setTextColor(if (isNight) Color.WHITE else Color.rgb(15, 23, 42))
        nowTravelingView.setTextColor(
            if (isNight) Color.rgb(125, 211, 252) else Color.rgb(3, 105, 161)
        )

        if (isNight) {
            endTripButtonDrawable.setColor(Color.argb(232, 153, 27, 27))
            endTripButtonDrawable.setStroke(dp(1.4f).coerceAtLeast(1), Color.rgb(248, 113, 113))
            endTripButtonView.setTextColor(Color.WHITE)
        } else {
            endTripButtonDrawable.setColor(Color.rgb(185, 28, 28))
            endTripButtonDrawable.setStroke(dp(1.4f).coerceAtLeast(1), Color.rgb(127, 29, 29))
            endTripButtonView.setTextColor(Color.WHITE)
        }

        val arrowTint = when {
            recalculating || imminent -> Color.WHITE
            isNight -> Color.rgb(0, 229, 255)
            else -> Color.rgb(3, 105, 161)
        }
        val arrowBg = when {
            recalculating || imminent -> Color.rgb(194, 94, 0)
            isNight -> Color.rgb(22, 33, 52)
            else -> Color.rgb(226, 232, 240)
        }
        arrowView.setColors(arrowColor = arrowTint, bgColor = arrowBg)
        directionProgressBar.updateProgress(
            progress = directionProgressBar.progress,
            imminent = imminent || recalculating,
            isNight = isNight
        )
    }

    /**
     * Multi-lane choice arrow strip drawn directly above the main turn arrow when within ~500 ft.
     * Recommended lanes glow in high-contrast Amber/Cyan; non-recommended lanes render dimmed.
     */
    internal class LaneGuidanceStripView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var lanes: List<LaneGuidanceOption> = emptyList()
        private var isNight: Boolean = true
        private var imminent: Boolean = false

        val laneCount: Int get() = lanes.size

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()
        private val headPath = Path()

        fun updateLanes(lanes: List<LaneGuidanceOption>, isNight: Boolean, imminent: Boolean) {
            val capped = lanes.take(6)
            if (this.lanes == capped && this.isNight == isNight && this.imminent == imminent) return
            val countChanged = this.lanes.size != capped.size
            this.lanes = capped
            this.isNight = isNight
            this.imminent = imminent
            if (countChanged) requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val count = lanes.size.coerceIn(1, 6)
            val laneSlotW = (18f * density).roundToInt()
            val padH = (6f * density).roundToInt()
            val desiredW = count * laneSlotW + padH * 2
            val desiredH = (26f * density).roundToInt()
            setMeasuredDimension(
                resolveSize(desiredW, widthMeasureSpec),
                resolveSize(desiredH, heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (lanes.isEmpty()) return
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val padH = 4f * density

            bgPaint.color = if (isNight) Color.argb(215, 18, 29, 48) else Color.argb(235, 226, 232, 240)
            canvas.drawRoundRect(0f, 0f, w, h, 7f * density, 7f * density, bgPaint)

            val slotW = (w - padH * 2f) / lanes.size
            dividerPaint.color = if (isNight) Color.argb(80, 148, 163, 184) else Color.argb(95, 100, 116, 139)

            val activeColor = when {
                imminent && isNight -> Color.rgb(253, 224, 71)
                imminent && !isNight -> Color.rgb(194, 94, 0)
                isNight -> Color.rgb(0, 229, 255)
                else -> Color.rgb(3, 105, 161)
            }
            val dimColor = if (isNight) Color.argb(95, 148, 163, 184) else Color.argb(115, 100, 116, 139)

            lanes.forEachIndexed { idx, lane ->
                val left = padH + idx * slotW
                if (idx > 0) {
                    canvas.drawLine(left, h * 0.22f, left, h * 0.78f, dividerPaint)
                }
                val cx = left + slotW * 0.5f
                val recommended = lane.isRecommended
                val chosenColor = if (recommended) activeColor else dimColor
                arrowPaint.strokeWidth = (if (recommended) 2.2f else 1.5f) * density

                val dirsToDraw = lane.directions.ifEmpty { listOf(LaneDirection.STRAIGHT) }
                dirsToDraw.forEach { dir ->
                    arrowPaint.color = chosenColor
                    headPaint.color = chosenColor
                    drawMiniLaneArrow(canvas, cx, h, slotW, dir)
                }
            }
        }

        private fun drawMiniLaneArrow(canvas: Canvas, cx: Float, h: Float, slotW: Float, dir: LaneDirection) {
            val baseY = h * 0.80f
            val midY = h * 0.48f
            val topY = h * 0.24f
            val dx = (slotW * 0.30f).coerceAtLeast(3.5f * density)
            val headSize = 3.8f * density

            path.reset()
            when (dir) {
                LaneDirection.LEFT, LaneDirection.SHARP_LEFT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, midY)
                    path.lineTo(cx - dx, midY)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx - dx - 1f, midY, -1f, 0f, headSize)
                }
                LaneDirection.SLIGHT_LEFT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, midY + 1f)
                    path.lineTo(cx - dx * 0.85f, topY + 1f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx - dx * 0.9f, topY, -0.707f, -0.707f, headSize)
                }
                LaneDirection.RIGHT, LaneDirection.SHARP_RIGHT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, midY)
                    path.lineTo(cx + dx, midY)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx + dx + 1f, midY, 1f, 0f, headSize)
                }
                LaneDirection.SLIGHT_RIGHT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, midY + 1f)
                    path.lineTo(cx + dx * 0.85f, topY + 1f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx + dx * 0.9f, topY, 0.707f, -0.707f, headSize)
                }
                LaneDirection.LEFT_U_TURN -> {
                    path.moveTo(cx + dx * 0.45f, baseY)
                    path.lineTo(cx + dx * 0.45f, topY + 2f)
                    path.lineTo(cx - dx * 0.45f, topY + 2f)
                    path.lineTo(cx - dx * 0.45f, midY + 2f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx - dx * 0.45f, midY + 4f, 0f, 1f, headSize * 0.9f)
                }
                LaneDirection.RIGHT_U_TURN -> {
                    path.moveTo(cx - dx * 0.45f, baseY)
                    path.lineTo(cx - dx * 0.45f, topY + 2f)
                    path.lineTo(cx + dx * 0.45f, topY + 2f)
                    path.lineTo(cx + dx * 0.45f, midY + 2f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx + dx * 0.45f, midY + 4f, 0f, 1f, headSize * 0.9f)
                }
                LaneDirection.STRAIGHT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, topY + 2f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx, topY, 0f, -1f, headSize)
                }
            }
        }

        private fun drawMiniHead(canvas: Canvas, tipX: Float, tipY: Float, dirX: Float, dirY: Float, size: Float) {
            val baseX = tipX - dirX * size
            val baseY = tipY - dirY * size
            val perpX = -dirY * (size * 0.72f)
            val perpY = dirX * (size * 0.72f)
            headPath.reset()
            headPath.moveTo(tipX, tipY)
            headPath.lineTo(baseX + perpX, baseY + perpY)
            headPath.lineTo(baseX - perpX, baseY - perpY)
            headPath.close()
            canvas.drawPath(headPath, headPaint)
        }
    }

    internal class DirectionProgressBarView(context: Context) : View(context) {
        var progress: Float = 0.08f
            private set
        private var imminent: Boolean = false
        private var isNight: Boolean = true

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        fun updateProgress(progress: Float, imminent: Boolean, isNight: Boolean) {
            val clamped = progress.coerceIn(0.05f, 1.0f)
            if (this.progress == clamped && this.imminent == imminent && this.isNight == isNight) return
            this.progress = clamped
            this.imminent = imminent
            this.isNight = isNight
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val radius = h * 0.5f
            trackPaint.color = if (isNight) Color.rgb(51, 65, 85) else Color.rgb(203, 213, 225) // #334155 track
            canvas.drawRoundRect(0f, 0f, w, h, radius, radius, trackPaint)
            fillPaint.color = when {
                imminent -> Color.rgb(245, 158, 11) // #F59E0B imminent accent
                else -> Color.rgb(56, 189, 248)     // #38BDF8 sky fill
            }
            val fillWidth = (w * progress).coerceIn(h, w)
            canvas.drawRoundRect(0f, 0f, fillWidth, h, radius, radius, fillPaint)
        }
    }

    internal class ManeuverArrowView(context: Context) : View(context) {
        private var direction: ManeuverDirection = ManeuverDirection.STRAIGHT
        private var arrowColor: Int = Color.CYAN
        private var bgColor: Int = Color.DKGRAY

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePath = Path()
        private val headPath = Path()

        fun setDirection(dir: ManeuverDirection) {
            if (direction != dir) {
                direction = dir
                invalidate()
            }
        }

        fun setColors(arrowColor: Int, bgColor: Int) {
            if (this.arrowColor != arrowColor || this.bgColor != bgColor) {
                this.arrowColor = arrowColor
                this.bgColor = bgColor
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val r = minOf(w, h) * 0.24f

            bgPaint.color = bgColor
            canvas.drawRoundRect(0f, 0f, w, h, r, r, bgPaint)

            strokePaint.color = arrowColor
            strokePaint.strokeWidth = minOf(w, h) * 0.11f
            headPaint.color = arrowColor

            val cx = w * 0.5f
            val cy = h * 0.5f
            val path = strokePath
            path.reset()

            when (direction) {
                ManeuverDirection.LEFT, ManeuverDirection.SHARP_LEFT -> {
                    path.moveTo(cx + w * 0.12f, h * 0.80f)
                    path.lineTo(cx + w * 0.12f, cy - h * 0.04f)
                    path.lineTo(w * 0.28f, cy - h * 0.04f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, w * 0.22f, cy - h * 0.04f, -1f, 0f, w * 0.17f)
                }
                ManeuverDirection.RIGHT, ManeuverDirection.SHARP_RIGHT -> {
                    path.moveTo(cx - w * 0.12f, h * 0.80f)
                    path.lineTo(cx - w * 0.12f, cy - h * 0.04f)
                    path.lineTo(w * 0.72f, cy - h * 0.04f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, w * 0.78f, cy - h * 0.04f, 1f, 0f, w * 0.17f)
                }
                ManeuverDirection.SLIGHT_LEFT, ManeuverDirection.RAMP_LEFT,
                ManeuverDirection.FORK_LEFT, ManeuverDirection.MERGE_LEFT -> {
                    path.moveTo(cx + w * 0.12f, h * 0.80f)
                    path.lineTo(cx + w * 0.12f, cy + h * 0.08f)
                    path.lineTo(w * 0.30f, h * 0.28f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, w * 0.24f, h * 0.22f, -0.707f, -0.707f, w * 0.17f)
                }
                ManeuverDirection.SLIGHT_RIGHT, ManeuverDirection.RAMP_RIGHT,
                ManeuverDirection.FORK_RIGHT, ManeuverDirection.MERGE_RIGHT -> {
                    path.moveTo(cx - w * 0.12f, h * 0.80f)
                    path.lineTo(cx - w * 0.12f, cy + h * 0.08f)
                    path.lineTo(w * 0.70f, h * 0.28f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, w * 0.76f, h * 0.22f, 0.707f, -0.707f, w * 0.17f)
                }
                ManeuverDirection.MERGE -> {
                    path.moveTo(w * 0.28f, h * 0.80f)
                    path.lineTo(cx, cy)
                    path.moveTo(w * 0.72f, h * 0.80f)
                    path.lineTo(cx, cy)
                    path.lineTo(cx, h * 0.28f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, cx, h * 0.20f, 0f, -1f, w * 0.17f)
                }
                ManeuverDirection.U_TURN -> {
                    path.moveTo(cx + w * 0.18f, h * 0.80f)
                    path.lineTo(cx + w * 0.18f, h * 0.36f)
                    path.cubicTo(
                        cx + w * 0.18f, h * 0.16f,
                        cx - w * 0.18f, h * 0.16f,
                        cx - w * 0.18f, h * 0.36f
                    )
                    path.lineTo(cx - w * 0.18f, h * 0.66f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, cx - w * 0.18f, h * 0.74f, 0f, 1f, w * 0.16f)
                }
                ManeuverDirection.ROUNDABOUT -> {
                    canvas.drawCircle(cx, cy + h * 0.05f, minOf(w, h) * 0.22f, strokePaint)
                    canvas.drawLine(cx, cy - h * 0.17f, cx, h * 0.22f, strokePaint)
                    drawArrowHead(canvas, cx, h * 0.16f, 0f, -1f, w * 0.15f)
                }
                ManeuverDirection.ARRIVE -> {
                    canvas.drawCircle(cx, cy - h * 0.06f, minOf(w, h) * 0.18f, strokePaint)
                    canvas.drawCircle(cx, cy - h * 0.06f, minOf(w, h) * 0.07f, headPaint)
                    canvas.drawLine(cx, cy + h * 0.12f, cx, h * 0.80f, strokePaint)
                }
                ManeuverDirection.DEPART, ManeuverDirection.STRAIGHT -> {
                    path.moveTo(cx, h * 0.80f)
                    path.lineTo(cx, h * 0.28f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, cx, h * 0.20f, 0f, -1f, w * 0.17f)
                }
            }
        }

        private fun drawArrowHead(
            canvas: Canvas,
            tipX: Float,
            tipY: Float,
            dirX: Float,
            dirY: Float,
            size: Float
        ) {
            val baseX = tipX - dirX * size
            val baseY = tipY - dirY * size
            val perpX = -dirY * (size * 0.68f)
            val perpY = dirX * (size * 0.68f)
            headPath.reset()
            headPath.moveTo(tipX, tipY)
            headPath.lineTo(baseX + perpX, baseY + perpY)
            headPath.lineTo(baseX - perpX, baseY - perpY)
            headPath.close()
            canvas.drawPath(headPath, headPaint)
        }
    }
}
