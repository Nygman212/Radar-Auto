package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.state.TripSummary
import java.util.Locale
import kotlin.math.roundToInt

/**
 * High-contrast automotive Trip Summary overlay card rendered over the Android Auto
 * map canvas after reaching a destination.
 *
 * Displays:
 * - Destination reached header
 * - Total Distance (mi)
 * - Average Speed (mph)
 * - Alerted Speed Traps Encountered (solid high-contrast Crimson/Emerald badge with pure white text)
 * - Trip duration & alert breakdown footer
 */
class TripSummaryOverlayView(context: Context) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val arrivedBadgeView: TextView
    private val titleView: TextView
    private val destinationView: TextView

    private val distanceTile: LinearLayout
    private val distanceValueView: TextView
    private val distanceLabelView: TextView

    private val avgSpeedTile: LinearLayout
    private val avgSpeedValueView: TextView
    private val avgSpeedLabelView: TextView

    private val speedTrapsTile: LinearLayout
    private val speedTrapsValueView: TextView
    private val speedTrapsLabelView: TextView

    private val breakdownView: TextView
    private val dismissHintView: TextView

    private var lastSummary: TripSummary? = null
    private var lastIsNight: Boolean? = null

    val distanceText: String get() = distanceValueView.text.toString()
    val avgSpeedText: String get() = avgSpeedValueView.text.toString()
    val speedTrapsText: String get() = speedTrapsValueView.text.toString()
    val destinationText: String get() = destinationView.text.toString()
    val breakdownText: String get() = breakdownView.text.toString()

    init {
        orientation = VERTICAL
        setPadding(dp(20f), dp(16f), dp(20f), dp(16f))
        elevation = dp(8f).toFloat()

        // Header Row: Solid Emerald "ARRIVED" pill + "Trip Summary" + Destination name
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
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f).toFloat()
                setColor(Color.rgb(4, 120, 87)) // Solid Emerald #047857
            }
        }

        val titleCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12f)
            }
        }

        titleView = TextView(context).apply {
            text = "Trip Summary"
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        destinationView = TextView(context).apply {
            text = "Destination Reached"
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        titleCol.addView(titleView)
        titleCol.addView(destinationView)
        headerRow.addView(arrivedBadgeView)
        headerRow.addView(titleCol)
        addView(headerRow)

        // Metrics Row: 3 equal-width high-contrast tiles (Total Distance | Avg Speed | Speed Traps)
        val metricsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(14f)
            }
        }

        val distancePair = buildMetricTile(context, "TOTAL DISTANCE", "0.0 mi", marginEndPx = dp(8f))
        distanceTile = distancePair.first
        distanceValueView = distancePair.second
        distanceLabelView = distancePair.third

        val avgSpeedPair = buildMetricTile(context, "AVG SPEED", "0 mph", marginEndPx = dp(8f))
        avgSpeedTile = avgSpeedPair.first
        avgSpeedValueView = avgSpeedPair.second
        avgSpeedLabelView = avgSpeedPair.third

        val trapsPair = buildMetricTile(context, "SPEED TRAPS", "0", marginEndPx = 0)
        speedTrapsTile = trapsPair.first
        speedTrapsValueView = trapsPair.second
        speedTrapsLabelView = trapsPair.third

        metricsRow.addView(distanceTile)
        metricsRow.addView(avgSpeedTile)
        metricsRow.addView(speedTrapsTile)
        addView(metricsRow)

        // Footer Row: Breakdown + Dismiss Hint
        val footerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12f)
            }
        }

        breakdownView = TextView(context).apply {
            textSize = 12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        dismissHintView = TextView(context).apply {
            text = "Tap Dismiss to close"
            textSize = 11f
            maxLines = 1
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(12f)
            }
        }

        footerRow.addView(breakdownView)
        footerRow.addView(dismissHintView)
        addView(footerRow)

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
            textSize = 22f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val labelView = TextView(context).apply {
            text = label
            textSize = 10f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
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
            setPadding(dp(10f), dp(12f), dp(10f), dp(12f))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = marginEndPx
            }
            addView(valueView)
            addView(labelView)
        }
        return Triple(tile, valueView, labelView)
    }

    fun updateSummary(summary: TripSummary, isNight: Boolean) {
        lastSummary = summary
        val destLabel = summary.destinationName?.takeIf { it.isNotBlank() } ?: "Destination Reached"
        val trapsCount = summary.alertedSpeedTrapsEncountered
        val formattedDistance = String.format(Locale.US, "%.1f mi", summary.distanceMiles.coerceAtLeast(0.0))
        val formattedAvgSpeed = "${summary.averageSpeedMph.coerceAtLeast(0.0).roundToInt()} mph"

        destinationView.text = destLabel
        distanceValueView.text = formattedDistance
        avgSpeedValueView.text = formattedAvgSpeed
        speedTrapsValueView.text = trapsCount.toString()

        val durationLabel = if (summary.durationMinutes <= 0) "<1 min" else "${summary.durationMinutes} min"
        val trapDetail = when {
            trapsCount == 0 -> "No speed traps alerted"
            summary.radarAlertsCount > 0 && summary.speedTrapsCount > 0 ->
                "${summary.radarAlertsCount} Radar • ${summary.speedTrapsCount} Reported Trap${if (summary.speedTrapsCount == 1) "" else "s"}"
            summary.radarAlertsCount > 0 ->
                "${summary.radarAlertsCount} Radar Alert${if (summary.radarAlertsCount == 1) "" else "s"}"
            else ->
                "${summary.speedTrapsCount} Speed Trap${if (summary.speedTrapsCount == 1) "" else "s"} Alerted"
        }
        breakdownView.text = "$durationLabel • $trapDetail"

        applyTheme(isNight = isNight, trapsCount = trapsCount)
    }

    fun refreshTheme(isNight: Boolean) {
        if (lastIsNight == isNight) return
        val traps = lastSummary?.alertedSpeedTrapsEncountered ?: 0
        applyTheme(isNight = isNight, trapsCount = traps)
    }

    private fun applyTheme(isNight: Boolean, trapsCount: Int) {
        lastIsNight = isNight

        // Outer overlay card surface
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18f).toFloat()
            if (isNight) {
                setColor(Color.argb(242, 11, 17, 30))
                setStroke(dp(1.5f), Color.argb(210, 0, 229, 255))
            } else {
                setColor(Color.argb(248, 248, 250, 252))
                setStroke(dp(1.5f), Color.argb(210, 15, 23, 42))
            }
        }

        val primaryText = if (isNight) Color.WHITE else Color.rgb(15, 23, 42)
        val secondaryText = if (isNight) Color.rgb(203, 213, 225) else Color.rgb(51, 65, 85)
        val mutedText = if (isNight) Color.rgb(148, 163, 184) else Color.rgb(100, 116, 139)

        titleView.setTextColor(primaryText)
        destinationView.setTextColor(secondaryText)
        breakdownView.setTextColor(secondaryText)
        dismissHintView.setTextColor(mutedText)

        // Neutral stat tiles (Total Distance & Avg Speed)
        val tileBgColor = if (isNight) Color.rgb(22, 31, 48) else Color.rgb(226, 232, 240)
        val tileStrokeColor = if (isNight) Color.rgb(45, 62, 88) else Color.rgb(148, 163, 184)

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

        // Speed Traps tile: solid high-contrast Crimson (when > 0) or Emerald (when 0) with pure white text
        val trapsTileBg = when {
            trapsCount > 0 && isNight -> Color.rgb(198, 40, 40)   // #C62828 solid Crimson
            trapsCount > 0 && !isNight -> Color.rgb(185, 28, 28)  // #B91C1C solid Crimson
            else -> Color.rgb(4, 120, 87)                         // #047857 solid Emerald
        }
        speedTrapsTile.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f).toFloat()
            setColor(trapsTileBg)
        }
        speedTrapsValueView.setTextColor(Color.WHITE)
        speedTrapsLabelView.setTextColor(Color.WHITE)
    }

    companion object {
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
