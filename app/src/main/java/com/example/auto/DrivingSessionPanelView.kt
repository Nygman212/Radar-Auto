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
import com.example.service.DrivingEnvironmentMode
import com.example.state.ActiveTripTelemetry
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Compact Android Auto 'Driving Session' dashboard panel displayed on the main map screen.
 *
 * Shows live cumulative telemetry for the current drive:
 * - Total elapsed drive time (MM:SS or Xh YYm)
 * - Max speed reached (mph) & total distance (mi)
 * - Per-band radar alert frequency badges (Ka, K, Laser, X, and MRCD/POP when encountered)
 *   styled with solid high-contrast badges and pure white text when active.
 */
class DrivingSessionPanelView(context: Context) : LinearLayout(context) {

    companion object {
        fun formatSessionDuration(elapsedMs: Long): String {
            val totalSeconds = (elapsedMs.coerceAtLeast(0L) / 1_000L)
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0L) {
                String.format(Locale.US, "%dh %02dm", hours, minutes)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }

        fun formatMaxSpeed(maxSpeedMph: Double): String {
            val rounded = maxSpeedMph.roundToInt()
            return if (rounded > 0) "$rounded mph" else "-- mph"
        }

        fun formatDistance(distanceMiles: Double): String {
            return String.format(Locale.US, "%.1f mi", distanceMiles.coerceAtLeast(0.0))
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val headerDotView: View
    private val headerTitleView: TextView
    private val drivingModeBadgeView: TextView
    private val distanceView: TextView

    private val timeLabelView: TextView
    private val timeValueView: TextView
    private val maxLabelView: TextView
    private val maxValueView: TextView
    private val dividerView: View

    private val kaBadgeView: TextView
    private val kBadgeView: TextView
    private val laserBadgeView: TextView
    private val xBadgeView: TextView
    private val mrcdBadgeView: TextView

    private val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }
    private val drivingModeBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val kaBadgeDrawable = createBadgeDrawable()
    private val kBadgeDrawable = createBadgeDrawable()
    private val laserBadgeDrawable = createBadgeDrawable()
    private val xBadgeDrawable = createBadgeDrawable()
    private val mrcdBadgeDrawable = createBadgeDrawable()

    private fun createBadgeDrawable(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
    }

    private var lastTrip: ActiveTripTelemetry = ActiveTripTelemetry()
    private var lastIsNight: Boolean = true
    private var lastStyledIsNight: Boolean? = null
    private var lastMaxSpeedHigh: Boolean? = null
    private var lastDrivingMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY
    private var lastNowMs: Long = System.currentTimeMillis()

    val durationText: String get() = timeValueView.text.toString()
    val maxSpeedText: String get() = maxValueView.text.toString()
    val distanceText: String get() = distanceView.text.toString()
    val drivingModeText: String get() = drivingModeBadgeView.text.toString()
    val kaBadgeText: String get() = kaBadgeView.text.toString()
    val kBadgeText: String get() = kBadgeView.text.toString()
    val laserBadgeText: String get() = laserBadgeView.text.toString()
    val xBadgeText: String get() = xBadgeView.text.toString()
    val mrcdBadgeText: String get() = mrcdBadgeView.text.toString()

    init {
        orientation = VERTICAL
        setPadding(dp(12f), dp(9f), dp(12f), dp(10f))
        elevation = dp(6f).toFloat()

        // ── Header Row: live status dot + DRIVING SESSION + distance ──
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        headerDotView = View(context).apply {
            layoutParams = LayoutParams(dp(7f), dp(7f)).apply {
                marginEnd = dp(6f)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(16, 185, 129))
            }
        }

        headerTitleView = TextView(context).apply {
            text = "DRIVING SESSION"
            textSize = 10f
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        drivingModeBadgeView = TextView(context).apply {
            text = "CITY"
            textSize = 9.5f
            letterSpacing = 0.06f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            setTextColor(Color.WHITE)
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = drivingModeBadgeDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        distanceView = TextView(context).apply {
            text = "0.0 mi"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8f)
            }
        }

        headerRow.addView(headerDotView)
        headerRow.addView(headerTitleView)
        headerRow.addView(drivingModeBadgeView)
        headerRow.addView(distanceView)

        // ── Core Cumulative Stats Row: TIME | MAX SPEED ──
        val statsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        timeLabelView = createStatLabel(context, "TIME")
        timeValueView = createStatValue(context, "00:00")
        val timeCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(16f)
            }
            addView(timeLabelView)
            addView(timeValueView)
        }

        maxLabelView = createStatLabel(context, "MAX SPEED")
        maxValueView = createStatValue(context, "-- mph")
        val maxCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(maxLabelView)
            addView(maxValueView)
        }

        statsRow.addView(timeCol)
        statsRow.addView(maxCol)

        dividerView = View(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1f).coerceAtLeast(1)
            ).apply {
                topMargin = dp(7f)
                bottomMargin = dp(7f)
            }
        }

        // ── Radar Band Frequency Row: Ka, K, LSR, X, (+ MRCD when active) ──
        val bandsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        kaBadgeView = createBandBadge(context, "Ka 0", endMarginDp = 5f)
        kBadgeView = createBandBadge(context, "K 0", endMarginDp = 5f)
        laserBadgeView = createBandBadge(context, "LSR 0", endMarginDp = 5f)
        xBadgeView = createBandBadge(context, "X 0", endMarginDp = 0f)
        mrcdBadgeView = createBandBadge(context, "MRCD 0", endMarginDp = 0f).apply {
            visibility = View.GONE
            (layoutParams as LayoutParams).marginStart = dp(5f)
        }

        bandsRow.addView(kaBadgeView)
        bandsRow.addView(kBadgeView)
        bandsRow.addView(laserBadgeView)
        bandsRow.addView(xBadgeView)
        bandsRow.addView(mrcdBadgeView)

        kaBadgeView.background = kaBadgeDrawable
        kBadgeView.background = kBadgeDrawable
        laserBadgeView.background = laserBadgeDrawable
        xBadgeView.background = xBadgeDrawable
        mrcdBadgeView.background = mrcdBadgeDrawable
        background = cardBackgroundDrawable

        addView(headerRow)
        addView(statsRow)
        addView(dividerView)
        addView(bandsRow)

        applyThemeAndValues(ActiveTripTelemetry(), isNight = true, nowMs = lastNowMs)
    }

    private fun createStatLabel(context: Context, title: String): TextView {
        return TextView(context).apply {
            text = title
            textSize = 9.5f
            letterSpacing = 0.06f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
        }
    }

    private fun createStatValue(context: Context, initial: String): TextView {
        return TextView(context).apply {
            text = initial
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }
    }

    private fun createBandBadge(context: Context, initial: String, endMarginDp: Float): TextView {
        return TextView(context).apply {
            text = initial
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (endMarginDp > 0f) {
                    marginEnd = dp(endMarginDp)
                }
            }
        }
    }

    fun updateSession(
        trip: ActiveTripTelemetry,
        isNight: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        drivingMode: DrivingEnvironmentMode = lastDrivingMode
    ) {
        lastTrip = trip
        lastIsNight = isNight
        lastNowMs = nowMs
        lastDrivingMode = drivingMode
        applyThemeAndValues(trip, isNight, nowMs, drivingMode)
    }

    fun refreshTheme(isNight: Boolean) {
        if (lastIsNight == isNight) return
        lastIsNight = isNight
        applyThemeAndValues(lastTrip, isNight, lastNowMs, lastDrivingMode)
    }

    private fun applyThemeAndValues(
        trip: ActiveTripTelemetry,
        isNight: Boolean,
        nowMs: Long,
        drivingMode: DrivingEnvironmentMode = lastDrivingMode
    ) {
        val modeCode = drivingMode.shortCode
        if (drivingModeBadgeView.text != modeCode) {
            drivingModeBadgeView.text = modeCode
        }
        drivingModeBadgeDrawable.setColor(
            if (drivingMode == DrivingEnvironmentMode.HIGHWAY) {
                Color.rgb(3, 105, 161) // Deep Highway Blue
            } else {
                Color.rgb(6, 95, 70) // Deep City Emerald
            }
        )

        val themeChanged = lastStyledIsNight != isNight
        if (themeChanged) {
            lastStyledIsNight = isNight
            if (isNight) {
                cardBackgroundDrawable.setColor(Color.argb(224, 11, 17, 30))
                cardBackgroundDrawable.setStroke(dp(1.2f).coerceAtLeast(1), Color.argb(175, 0, 229, 255))
            } else {
                cardBackgroundDrawable.setColor(Color.argb(238, 241, 245, 249))
                cardBackgroundDrawable.setStroke(dp(1.2f).coerceAtLeast(1), Color.argb(185, 15, 23, 42))
            }

            headerTitleView.setTextColor(
                if (isNight) Color.rgb(0, 229, 255) else Color.rgb(3, 105, 161)
            )
            distanceView.setTextColor(
                if (isNight) Color.rgb(203, 213, 225) else Color.rgb(51, 65, 85)
            )
            val labelColor = if (isNight) Color.rgb(148, 163, 184) else Color.rgb(71, 85, 105)
            val primaryValueColor = if (isNight) Color.WHITE else Color.rgb(15, 23, 42)
            timeLabelView.setTextColor(labelColor)
            maxLabelView.setTextColor(labelColor)
            timeValueView.setTextColor(primaryValueColor)
            dividerView.setBackgroundColor(
                if (isNight) Color.argb(60, 148, 163, 184) else Color.argb(55, 15, 23, 42)
            )
        }

        val isHighSpeed = trip.maxSpeedMph >= 85.0
        if (themeChanged || lastMaxSpeedHigh != isHighSpeed) {
            lastMaxSpeedHigh = isHighSpeed
            val primaryValueColor = if (isNight) Color.WHITE else Color.rgb(15, 23, 42)
            maxValueView.setTextColor(
                if (isHighSpeed) {
                    if (isNight) Color.rgb(255, 128, 145) else Color.rgb(185, 28, 28)
                } else {
                    primaryValueColor
                }
            )
        }

        val nextDist = formatDistance(trip.distanceMiles)
        if (distanceView.text != nextDist) distanceView.text = nextDist
        val nextDuration = formatSessionDuration(trip.elapsedMs(nowMs))
        if (timeValueView.text != nextDuration) timeValueView.text = nextDuration
        val nextMax = formatMaxSpeed(trip.maxSpeedMph)
        if (maxValueView.text != nextMax) maxValueView.text = nextMax

        val ka = trip.kaBandCount
        val k = trip.kBandCount
        val laser = trip.laserBandCount
        val x = trip.xBandCount
        val mrcd = trip.mrcdPopCount

        styleBandBadge(
            view = kaBadgeView,
            drawable = kaBadgeDrawable,
            text = "Ka $ka",
            count = ka,
            activeBgColor = Color.rgb(217, 45, 66), // Solid Crimson
            isNight = isNight
        )
        styleBandBadge(
            view = kBadgeView,
            drawable = kBadgeDrawable,
            text = "K $k",
            count = k,
            activeBgColor = Color.rgb(194, 94, 0), // Solid High-Contrast Amber
            isNight = isNight
        )
        styleBandBadge(
            view = laserBadgeView,
            drawable = laserBadgeDrawable,
            text = "LSR $laser",
            count = laser,
            activeBgColor = Color.rgb(185, 28, 28), // Solid Deep Red
            isNight = isNight
        )
        styleBandBadge(
            view = xBadgeView,
            drawable = xBadgeDrawable,
            text = "X $x",
            count = x,
            activeBgColor = Color.rgb(3, 105, 161), // Solid Deep Blue
            isNight = isNight
        )

        if (mrcd > 0) {
            if (mrcdBadgeView.visibility != View.VISIBLE) {
                mrcdBadgeView.visibility = View.VISIBLE
            }
            styleBandBadge(
                view = mrcdBadgeView,
                drawable = mrcdBadgeDrawable,
                text = "MRCD $mrcd",
                count = mrcd,
                activeBgColor = Color.rgb(180, 83, 9), // Solid Amber
                isNight = isNight
            )
        } else {
            if (mrcdBadgeView.visibility != View.GONE) {
                mrcdBadgeView.visibility = View.GONE
            }
            if (mrcdBadgeView.text != "MRCD 0") {
                mrcdBadgeView.text = "MRCD 0"
            }
        }
    }

    private fun styleBandBadge(
        view: TextView,
        drawable: GradientDrawable,
        text: String,
        count: Int,
        activeBgColor: Int,
        isNight: Boolean
    ) {
        if (view.text != text) {
            view.text = text
        }
        val stateTag = (if (count > 0) 2 else 0) or (if (isNight) 1 else 0)
        if (view.tag == stateTag) return
        view.tag = stateTag
        if (count > 0) {
            view.setTextColor(Color.WHITE)
            drawable.setColor(activeBgColor)
        } else {
            view.setTextColor(
                if (isNight) Color.rgb(148, 163, 184) else Color.rgb(71, 85, 105)
            )
            drawable.setColor(
                if (isNight) Color.argb(120, 30, 41, 59) else Color.argb(160, 226, 232, 240)
            )
        }
    }
}
