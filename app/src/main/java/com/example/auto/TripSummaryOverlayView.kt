package com.example.auto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.state.TripSummary
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Expanded, high-contrast End-of-Trip Arrival Debrief card rendered bottom-centered over the
 * Android Auto map canvas above the 68dp ActionStrip / system dock safe zone.
 *
 * Phase 4 upgrades:
 * - Expanded footprint matching the top Direction/Maneuver box width with scaled-up metric
 *   numerals (`28sp`) and labels (`12sp`) for instant at-a-glance readability.
 * - Top-edge `4dp` 20-second auto-dismiss progress bar that pauses and resets on first tap
 *   (second tap dismisses immediately), while keeping "Tap card to dismiss" active at all times.
 * - Rebalanced 3rd metric tile (`SPEED TRAPS`): dark slate `#1E293B` container accented by a
 *   subtle amber/red top border stripe and status badge (`#F59E0B` / `#EF4444`, emerald `#10B981`
 *   when 0), keeping solid bright red strictly reserved for live driving alerts.
 * - Bottom metadata row rendered at `15sp` (`FontWeight.Medium`) in `#F1F5F9` with `#64748B`
 *   bullet separators and clean 2-line wrapping on narrower viewports without truncation.
 */
class TripSummaryOverlayView(context: Context) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val progressTrackContainer: FrameLayout
    private val progressFillView: View

    private val arrivedBadgeView: TextView
    private val titleView: TextView
    private val destinationView: TextView

    private val distanceTile: LinearLayout
    private val distanceValueView: TextView
    private val distanceLabelView: TextView

    private val avgSpeedTile: LinearLayout
    private val avgSpeedValueView: TextView
    private val avgSpeedLabelView: TextView

    private val speedTrapsTileContainer: LinearLayout
    private val speedTrapsTopAccentBar: View
    private val speedTrapsBadgeView: TextView
    private val speedTrapsValueView: TextView
    private val speedTrapsLabelView: TextView

    private val breakdownView: TextView
    private val dismissHintView: TextView

    private var lastSummary: TripSummary? = null
    private var lastIsNight: Boolean? = null

    private var autoDismissAnimator: ValueAnimator? = null
    private var autoDismissFraction: Float = 1f
    private var autoDismissRunning: Boolean = false
    var isAutoDismissPaused: Boolean = false
        private set

    val distanceText: String get() = distanceValueView.text.toString()
    val avgSpeedText: String get() = avgSpeedValueView.text.toString()
    val speedTrapsText: String get() = speedTrapsValueView.text.toString()
    val destinationText: String get() = destinationView.text.toString()
    val breakdownText: String get() = breakdownView.text.toString()
    val dismissHintText: String get() = dismissHintView.text.toString()

    init {
        orientation = VERTICAL
        elevation = dp(10f).toFloat()
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(18f).toFloat())
            }
        }

        // Top-edge 20-second auto-dismiss countdown progress bar (4dp height)
        progressTrackContainer = FrameLayout(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(4f)
            )
            setBackgroundColor(COLOR_PROGRESS_TRACK)
        }
        progressFillView = View(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            pivotX = 0f
            scaleX = 1f
            setBackgroundColor(COLOR_PROGRESS_ACTIVE)
        }
        progressTrackContainer.addView(progressFillView)
        addView(progressTrackContainer)

        // Inner content body with generous automotive padding
        val contentBody = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(22f), dp(16f), dp(22f), dp(18f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Header Row: Solid Emerald "ARRIVED" pill + scaled "Trip Summary" + Destination + Dismiss Hint
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        arrivedBadgeView = TextView(context).apply {
            text = "ARRIVED"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f).toFloat()
                setColor(COLOR_EMERALD_SOLID)
            }
        }

        val titleCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14f)
            }
        }

        titleView = TextView(context).apply {
            text = "Trip Summary"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        destinationView = TextView(context).apply {
            text = "Destination Reached"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        dismissHintView = TextView(context).apply {
            text = HINT_TAP_TO_DISMISS
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(12f)
            }
        }

        titleCol.addView(titleView)
        titleCol.addView(destinationView)
        headerRow.addView(arrivedBadgeView)
        headerRow.addView(titleCol)
        headerRow.addView(dismissHintView)
        contentBody.addView(headerRow)

        // Metrics Row: 3 equal-width scaled high-contrast tiles (Total Distance | Avg Speed | Speed Traps)
        val metricsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(16f)
            }
        }

        val distancePair = buildMetricTile(context, "TOTAL DISTANCE", "0.0 mi", marginEndPx = dp(10f))
        distanceTile = distancePair.first
        distanceValueView = distancePair.second
        distanceLabelView = distancePair.third

        val avgSpeedPair = buildMetricTile(context, "AVG SPEED", "0 mph", marginEndPx = dp(10f))
        avgSpeedTile = avgSpeedPair.first
        avgSpeedValueView = avgSpeedPair.second
        avgSpeedLabelView = avgSpeedPair.third

        // Rebalanced 3rd metric tile (SPEED TRAPS): dark slate container (#1E293B) with subtle
        // top border accent stripe (#F59E0B / #EF4444 / #10B981) and compact accent badge
        speedTrapsTileContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(14f).toFloat())
                }
            }
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        speedTrapsTopAccentBar = View(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(3f)
            )
            background = ColorDrawable(COLOR_EMERALD_ACCENT)
        }

        val trapsBody = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(11f), dp(12f), dp(14f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val trapsValueRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        speedTrapsValueView = TextView(context).apply {
            text = "0"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
        }

        speedTrapsBadgeView = TextView(context).apply {
            text = "CLEAR"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8f)
            }
        }

        speedTrapsLabelView = TextView(context).apply {
            text = "SPEED TRAPS"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }

        trapsValueRow.addView(speedTrapsValueView)
        trapsValueRow.addView(speedTrapsBadgeView)
        trapsBody.addView(trapsValueRow)
        trapsBody.addView(speedTrapsLabelView)
        speedTrapsTileContainer.addView(speedTrapsTopAccentBar)
        speedTrapsTileContainer.addView(trapsBody)

        metricsRow.addView(distanceTile)
        metricsRow.addView(avgSpeedTile)
        metricsRow.addView(speedTrapsTileContainer)
        contentBody.addView(metricsRow)

        // Bottom metadata row: 15sp FontWeight.Medium in #F1F5F9 with #64748B bullet separators,
        // allowing clean 2-line wrapping on narrower viewports without truncation
        breakdownView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 2
            ellipsize = null
            setLineSpacing(dp(3f).toFloat(), 1.0f)
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(14f)
            }
        }
        contentBody.addView(breakdownView)

        addView(contentBody)

        applyTheme(isNight = true, trapsCount = 0)
    }

    private fun buildMetricTile(
        context: Context,
        label: String,
        initialValue: String,
        marginEndPx: Int
    ): Triple<LinearLayout, TextView, TextView> {
        val valueView = TextView(context).apply {
            text = initialValue
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val labelView = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }
        val tile = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(14f), dp(12f), dp(14f))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = marginEndPx
            }
            addView(valueView)
            addView(labelView)
        }
        return Triple(tile, valueView, labelView)
    }

    private var lastIsElectricVehicle: Boolean = false

    fun updateSummary(
        summary: TripSummary,
        isNight: Boolean,
        isElectricVehicle: Boolean = false
    ) {
        lastSummary = summary
        lastIsElectricVehicle = isElectricVehicle
        val destLabel = summary.destinationName?.takeIf { it.isNotBlank() } ?: "Destination Reached"
        val trapsCount = summary.alertedSpeedTrapsEncountered
        val formattedDistance = String.format(Locale.US, "%.1f mi", summary.distanceMiles.coerceAtLeast(0.0))
        val formattedAvgSpeed = "${summary.averageSpeedMph.coerceAtLeast(0.0).roundToInt()} mph"

        destinationView.text = destLabel
        distanceValueView.text = formattedDistance
        avgSpeedValueView.text = formattedAvgSpeed
        speedTrapsValueView.text = trapsCount.toString()

        breakdownView.text = buildStyledMetadataLine(summary, isNight, isElectricVehicle)

        applyTheme(isNight = isNight, trapsCount = trapsCount)
    }

    /**
     * Starts or restarts the subtle 20-second auto-dismiss countdown progress bar along the top
     * edge of the card. When [AUTO_DISMISS_DURATION_MS] elapses without user interruption, invokes
     * [onAutoDismiss].
     */
    fun startAutoDismissCountdown(
        durationMs: Long = AUTO_DISMISS_DURATION_MS,
        onAutoDismiss: () -> Unit
    ) {
        cancelAutoDismiss()
        isAutoDismissPaused = false
        autoDismissRunning = true
        autoDismissFraction = 1f
        progressFillView.scaleX = 1f
        progressFillView.setBackgroundColor(COLOR_PROGRESS_ACTIVE)
        dismissHintView.text = HINT_TAP_TO_DISMISS

        val animator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = durationMs.coerceAtLeast(1_000L)
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val frac = (anim.animatedValue as? Float ?: 0f).coerceIn(0f, 1f)
                autoDismissFraction = frac
                progressFillView.scaleX = frac
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    autoDismissRunning = false
                    if (!cancelled && !isAutoDismissPaused) {
                        onAutoDismiss()
                    }
                }
            })
        }
        autoDismissAnimator = animator
        animator.start()
    }

    /**
     * Pauses and resets the 20-second auto-dismiss bar without dismissing the card so the driver
     * can read trip metrics comfortably.
     */
    fun pauseAndResetAutoDismiss(): Boolean {
        if (!autoDismissRunning && isAutoDismissPaused) return false
        autoDismissAnimator?.cancel()
        autoDismissAnimator = null
        autoDismissRunning = false
        isAutoDismissPaused = true
        autoDismissFraction = 1f
        progressFillView.scaleX = 1f
        progressFillView.setBackgroundColor(COLOR_AMBER_ACCENT)
        dismissHintView.text = HINT_PAUSED_TAP_TO_DISMISS
        return true
    }

    /**
     * Handles a user tap on the card following the confirmed two-stage UX:
     * - First tap while timer is running -> pauses & resets the 20-second bar (returns `false`).
     * - Second tap (or when already paused) -> invokes [onDismiss] immediately (returns `true`).
     */
    fun handleCardTap(onDismiss: () -> Unit): Boolean {
        if (autoDismissRunning && !isAutoDismissPaused) {
            pauseAndResetAutoDismiss()
            return false
        }
        cancelAutoDismiss()
        onDismiss()
        return true
    }

    fun cancelAutoDismiss() {
        autoDismissAnimator?.cancel()
        autoDismissAnimator = null
        autoDismissRunning = false
        isAutoDismissPaused = false
        autoDismissFraction = 1f
        progressFillView.scaleX = 1f
    }

    fun hitTest(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val pad = 8f * density
        return screenX in (loc[0] - pad)..(loc[0] + width + pad) &&
            screenY in (loc[1] - pad)..(loc[1] + height + pad)
    }

    fun refreshTheme(isNight: Boolean) {
        if (lastIsNight == isNight) return
        val summary = lastSummary
        val traps = summary?.alertedSpeedTrapsEncountered ?: 0
        if (summary != null) {
            breakdownView.text = buildStyledMetadataLine(summary, isNight, lastIsElectricVehicle)
        }
        applyTheme(isNight = isNight, trapsCount = traps)
    }

    private fun buildStyledMetadataLine(
        summary: TripSummary,
        isNight: Boolean,
        isElectricVehicle: Boolean = false
    ): CharSequence {
        val segments = formatMetadataSegments(summary, isElectricVehicle = isElectricVehicle)
        val textArgb = if (isNight) COLOR_METADATA_TEXT_DARK else COLOR_METADATA_TEXT_LIGHT
        val bulletArgb = COLOR_BULLET_SEPARATOR
        val builder = SpannableStringBuilder()
        segments.forEachIndexed { idx, segment ->
            if (idx > 0) {
                val sepStart = builder.length
                builder.append(" • ")
                builder.setSpan(
                    ForegroundColorSpan(bulletArgb),
                    sepStart,
                    builder.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val segStart = builder.length
            builder.append(segment)
            builder.setSpan(
                ForegroundColorSpan(textArgb),
                segStart,
                builder.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return builder
    }

    private fun applyTheme(isNight: Boolean, trapsCount: Int) {
        lastIsNight = isNight

        // Outer overlay card surface
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18f).toFloat()
            if (isNight) {
                setColor(Color.argb(245, 11, 17, 30)) // Deep Obsidian #0B111E
                setStroke(dp(1.5f), Color.argb(200, 56, 189, 248)) // #38BDF8 subtle border
            } else {
                setColor(Color.argb(248, 248, 250, 252))
                setStroke(dp(1.5f), Color.argb(210, 15, 23, 42))
            }
        }

        progressTrackContainer.setBackgroundColor(
            if (isNight) COLOR_PROGRESS_TRACK else Color.rgb(203, 213, 225)
        )
        progressFillView.setBackgroundColor(
            if (isAutoDismissPaused) COLOR_AMBER_ACCENT else COLOR_PROGRESS_ACTIVE
        )

        val primaryText = if (isNight) COLOR_TEXT_PRIMARY_DARK else Color.rgb(15, 23, 42)
        val secondaryText = if (isNight) Color.rgb(203, 213, 225) else Color.rgb(51, 65, 85)
        val mutedText = if (isNight) Color.rgb(148, 163, 184) else Color.rgb(71, 85, 105)

        titleView.setTextColor(primaryText)
        destinationView.setTextColor(secondaryText)
        dismissHintView.setTextColor(if (isAutoDismissPaused) COLOR_AMBER_ACCENT else mutedText)

        // Neutral stat tiles (Total Distance & Avg Speed)
        val tileBgColor = if (isNight) COLOR_SLATE_TILE_DARK else Color.rgb(226, 232, 240)
        val tileStrokeColor = if (isNight) COLOR_SLATE_BORDER_DARK else Color.rgb(148, 163, 184)

        listOf(distanceTile, avgSpeedTile).forEach { tile ->
            tile.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14f).toFloat()
                setColor(tileBgColor)
                setStroke(dp(1f), tileStrokeColor)
            }
        }

        distanceValueView.setTextColor(if (isNight) Color.rgb(56, 189, 248) else Color.rgb(3, 105, 161))
        distanceLabelView.setTextColor(mutedText)

        avgSpeedValueView.setTextColor(primaryText)
        avgSpeedLabelView.setTextColor(mutedText)

        // Rebalanced 3rd metric tile (SPEED TRAPS): dark slate (#1E293B) with subtle top accent
        // border & compact badge (#F59E0B amber / #EF4444 red, or #10B981 emerald when 0).
        // Solid bright red is strictly reserved for active driving alerts.
        val accentColor = when {
            trapsCount >= 3 -> COLOR_RED_ACCENT    // #EF4444
            trapsCount > 0 -> COLOR_AMBER_ACCENT   // #F59E0B
            else -> COLOR_EMERALD_ACCENT           // #10B981
        }
        val badgeLabel = when {
            trapsCount >= 3 -> "ALERT"
            trapsCount > 0 -> "ACTIVE"
            else -> "CLEAR"
        }
        val badgeFillArgb = when {
            trapsCount >= 3 -> Color.argb(46, 239, 68, 68)
            trapsCount > 0 -> Color.argb(46, 245, 158, 11)
            else -> Color.argb(46, 16, 185, 129)
        }

        speedTrapsTileContainer.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f).toFloat()
            setColor(tileBgColor)
            setStroke(dp(1f), if (trapsCount > 0) Color.argb(120, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)) else tileStrokeColor)
        }
        speedTrapsTopAccentBar.setBackgroundColor(accentColor)
        speedTrapsValueView.setTextColor(primaryText)
        speedTrapsLabelView.setTextColor(mutedText)
        speedTrapsBadgeView.text = badgeLabel
        speedTrapsBadgeView.setTextColor(accentColor)
        speedTrapsBadgeView.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999f).toFloat()
            setColor(badgeFillArgb)
            setStroke(dp(1f), Color.argb(150, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
        }
    }

    companion object {
        const val AUTO_DISMISS_DURATION_MS: Long = 20_000L

        private const val HINT_TAP_TO_DISMISS = "Tap card to dismiss"
        private const val HINT_PAUSED_TAP_TO_DISMISS = "Paused • Tap card to dismiss"

        private val COLOR_SLATE_TILE_DARK = Color.rgb(30, 41, 59)       // #1E293B
        private val COLOR_SLATE_BORDER_DARK = Color.rgb(51, 65, 85)     // #334155
        private val COLOR_PROGRESS_TRACK = Color.rgb(51, 65, 85)        // #334155
        private val COLOR_PROGRESS_ACTIVE = Color.rgb(56, 189, 248)     // #38BDF8
        private val COLOR_AMBER_ACCENT = Color.rgb(245, 158, 11)        // #F59E0B
        private val COLOR_RED_ACCENT = Color.rgb(239, 68, 68)           // #EF4444
        private val COLOR_EMERALD_ACCENT = Color.rgb(16, 185, 129)      // #10B981
        private val COLOR_EMERALD_SOLID = Color.rgb(4, 120, 87)         // #047857
        private val COLOR_TEXT_PRIMARY_DARK = Color.rgb(248, 250, 252)  // #F8FAFC
        private val COLOR_METADATA_TEXT_DARK = Color.rgb(241, 245, 249) // #F1F5F9
        private val COLOR_METADATA_TEXT_LIGHT = Color.rgb(15, 23, 42)   // #0F172A
        private val COLOR_BULLET_SEPARATOR = Color.rgb(100, 116, 139)   // #64748B

        /**
         * Builds the structured metadata segments for the bottom summary row:
         * e.g. `["24 min", "Max 78 mph", "13 Radar", "1 Reported Trap", "4 Hazards", "⚡ 6% used"]`.
         */
        fun formatMetadataSegments(
            summary: TripSummary,
            isElectricVehicle: Boolean = false
        ): List<String> {
            val parts = ArrayList<String>(6)
            val durationLabel = if (summary.durationMinutes <= 0) "<1 min" else "${summary.durationMinutes} min"
            parts.add(durationLabel)
            if (summary.maxSpeedMph >= 1.0) {
                parts.add("Max ${summary.maxSpeedMph.roundToInt()} mph")
            }
            val pureHazards = (summary.hazardAlertsCount - summary.speedTrapsCount).coerceAtLeast(0)
            if (summary.radarAlertsCount > 0) {
                parts.add("${summary.radarAlertsCount} Radar")
            }
            if (summary.speedTrapsCount > 0) {
                val trapWord = if (summary.speedTrapsCount == 1) "Reported Trap" else "Reported Traps"
                parts.add("${summary.speedTrapsCount} $trapWord")
            }
            if (pureHazards > 0) {
                val hazardWord = if (pureHazards == 1) "Hazard" else "Hazards"
                parts.add("$pureHazards $hazardWord")
            }
            if (summary.radarAlertsCount == 0 && summary.speedTrapsCount == 0 && pureHazards == 0) {
                parts.add("No Traps or Hazards")
            }
            val evUsedPct = summary.evBatteryUsedPercent
            if (isElectricVehicle && evUsedPct != null) {
                parts.add("⚡ ${evUsedPct.coerceAtLeast(0)}% used")
            }
            return parts
        }

        fun formatCompactHeaderText(summary: TripSummary): String {
            val dest = summary.destinationName?.takeIf { it.isNotBlank() } ?: "Destination Reached"
            val dist = String.format(Locale.US, "%.1f mi", summary.distanceMiles.coerceAtLeast(0.0))
            val avg = "${summary.averageSpeedMph.coerceAtLeast(0.0).roundToInt()} mph avg"
            val traps = summary.alertedSpeedTrapsEncountered
            val trapWord = if (traps == 1) "1 speed trap" else "$traps speed traps"
            return "$dest • $dist • $avg • $trapWord"
        }
    }
}
