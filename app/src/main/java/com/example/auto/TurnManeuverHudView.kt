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
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Top-right Android Auto turn-by-turn maneuver countdown HUD card stacked cleanly
 * ABOVE DrivingSessionPanelView so neither box overlaps or clips side-by-side.
 *
 * Includes:
 * - Crisp directional maneuver arrow + countdown distance (mi -> ft) + stabilized ETA chip
 * - Live "Now traveling <Cardinal> on <Road>" status row
 * - Animated horizontal direction progress bar (Cyan -> Amber within 500 ft)
 */
class TurnManeuverHudView(context: Context) : LinearLayout(context) {

    companion object {
        const val VISIBILITY_THRESHOLD_METERS: Int = 2414 // 1.5 miles
        const val FEET_SWITCH_THRESHOLD_METERS: Int = 322 // ~0.20 miles (1,056 ft)
        const val IMMINENT_TURN_FEET: Int = 500
        private const val METERS_PER_MILE = 1609.344
        private const val FEET_PER_METER = 3.2808399

        fun shouldShowForStep(step: NavStepPreview?): Boolean {
            if (step == null) return false
            if (step.isRecalculating) return true
            if (!step.maneuverDirection.isActionableTurn) return false
            return step.distanceMeters in 0..VISIBILITY_THRESHOLD_METERS
        }

        fun shouldShowForActiveRoute(step: NavStepPreview?): Boolean = step != null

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
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val arrowView: ManeuverArrowView
    private val distanceView: TextView
    private val actionView: TextView
    private val etaDividerView: View
    private val etaContainer: LinearLayout
    private val etaView: TextView
    private val etaRemainingDistanceView: TextView
    private val roadView: TextView
    private val nowTravelingView: TextView
    private val directionProgressBar: DirectionProgressBarView

    private val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16f).toFloat()
    }
    private val actionBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val etaBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }

    private var lastIsNight: Boolean? = null
    private var lastIsImminent: Boolean = false
    private var lastRecalculating: Boolean = false
    private var lastDirection: ManeuverDirection = ManeuverDirection.STRAIGHT

    val distanceText: String get() = distanceView.text.toString()
    val actionText: String get() = actionView.text.toString()
    val roadText: String get() = roadView.text.toString()
    val etaText: String get() = etaView.text.toString()
    val etaRemainingDistanceText: String get() = etaRemainingDistanceView.text.toString()
    val etaTextSizeSp: Float get() = etaView.textSize / context.resources.displayMetrics.scaledDensity
    val isEtaBlockVisible: Boolean get() = etaContainer.visibility == View.VISIBLE
    val nowTravelingText: String get() = nowTravelingView.text.toString()
    val progressFraction: Float get() = directionProgressBar.progress

    init {
        orientation = VERTICAL
        setPadding(dp(12f), dp(9f), dp(14f), dp(9f))
        elevation = dp(6f).toFloat()

        val mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        arrowView = ManeuverArrowView(context).apply {
            layoutParams = LayoutParams(dp(42f), dp(42f)).apply {
                marginEnd = dp(10f)
            }
        }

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
            textSize = 20f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }

        actionView = TextView(context).apply {
            text = "TURN RIGHT"
            textSize = 9.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        etaDividerView = View(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(dp(1f).coerceAtLeast(1), dp(38f)).apply {
                marginStart = dp(8f)
                marginEnd = dp(8f)
            }
        }

        etaView = TextView(context).apply {
            text = ""
            textSize = 20f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.END
            includeFontPadding = false
        }

        etaRemainingDistanceView = TextView(context).apply {
            text = ""
            textSize = 11.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.END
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
            textSize = 13f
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

        nowTravelingView = TextView(context).apply {
            text = "Now traveling on route"
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        directionProgressBar = DirectionProgressBarView(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(6f)
            ).apply {
                topMargin = dp(4f)
            }
        }

        topRow.addView(distanceView)
        topRow.addView(actionView)
        textColumn.addView(topRow)
        textColumn.addView(roadView)

        mainRow.addView(arrowView)
        mainRow.addView(textColumn)
        mainRow.addView(etaDividerView)
        mainRow.addView(etaContainer)

        background = cardBackgroundDrawable
        actionView.background = actionBadgeDrawable
        actionView.setTextColor(Color.WHITE)
        etaContainer.background = etaBadgeDrawable

        addView(mainRow)
        addView(nowTravelingView)
        addView(directionProgressBar)

        applyStyling(isNight = true, imminent = false, recalculating = false)
    }

    fun updateManeuver(
        step: NavStepPreview,
        isNight: Boolean,
        bearingDeg: Double? = null,
        currentRoadName: String? = null
    ) {
        val imminent = !step.isRecalculating && isImminent(step.distanceMeters)
        lastDirection = step.maneuverDirection
        arrowView.setDirection(step.maneuverDirection)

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
            nextRoad = step.roadName.ifBlank { step.instruction }
        }
        if (distanceView.text != nextDistance) distanceView.text = nextDistance
        if (actionView.text != nextAction) actionView.text = nextAction
        if (roadView.text != nextRoad) roadView.text = nextRoad

        val nextEta = if (!step.isRecalculating && (step.remainingMeters > 0 || step.remainingSeconds > 0)) {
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
        if (nextEta.isNotBlank()) {
            if (etaView.text != nextEta) etaView.text = nextEta
            if (etaContainer.visibility != View.VISIBLE) etaContainer.visibility = View.VISIBLE
            if (etaDividerView.visibility != View.VISIBLE) etaDividerView.visibility = View.VISIBLE
            if (nextRemainingDist.isNotBlank()) {
                if (etaRemainingDistanceView.text != nextRemainingDist) {
                    etaRemainingDistanceView.text = nextRemainingDist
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

        val roadForNowTraveling = currentRoadName?.takeIf { it.isNotBlank() }
            ?: step.roadName.takeIf { it.isNotBlank() }
        val nextNowTraveling = DirectionProgressFormatter.formatNowTraveling(
            bearingDeg = bearingDeg,
            roadName = roadForNowTraveling
        )
        if (nowTravelingView.text != nextNowTraveling) {
            nowTravelingView.text = nextNowTraveling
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
            recalculating || imminent -> Color.rgb(194, 94, 0) // Solid high-contrast Amber #C25E00
            isNight -> Color.rgb(3, 105, 161)                 // Solid Deep Ocean #0369A1
            else -> Color.rgb(15, 23, 42)                     // Deep Slate #0F172A
        }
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
        nowTravelingView.setTextColor(
            if (isNight) Color.rgb(125, 211, 252) else Color.rgb(3, 105, 161)
        )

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
            trackPaint.color = if (isNight) Color.argb(95, 71, 85, 105) else Color.argb(95, 148, 163, 184)
            canvas.drawRoundRect(0f, 0f, w, h, radius, radius, trackPaint)
            fillPaint.color = when {
                imminent -> Color.rgb(245, 158, 11)
                isNight -> Color.rgb(0, 229, 255)
                else -> Color.rgb(3, 105, 161)
            }
            val fillWidth = (w * progress).coerceIn(h, w)
            canvas.drawRoundRect(0f, 0f, fillWidth, h, radius, radius, fillPaint)
        }
    }

    /**
     * Crisp vector-style Canvas directional arrow supporting turns, merges, ramps, forks,
     * roundabouts, u-turns, and arrival icons.
     */
    internal class ManeuverArrowView(context: Context) : View(context) {
        private var direction: ManeuverDirection = ManeuverDirection.STRAIGHT
        private var arrowColor: Int = Color.CYAN
        private var bgColor: Int = Color.DKGRAY

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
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
