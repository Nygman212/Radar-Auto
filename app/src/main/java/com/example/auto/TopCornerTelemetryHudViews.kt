package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Compact top-corner circular Enforcement Risk badge displaying the numeric risk score (0–100)
 * inside a circle whose hue, saturation, and fill opacity ramp dynamically with current risk level.
 */
class RiskCircleBadgeView(context: Context) : View(context) {

    data class RiskVisualStyle(
        val clampedScore: Int,
        val fillColor: Int,
        val ringColor: Int,
        val textColor: Int,
        val fillAlpha: Int,
        val ringWidthDp: Float
    )

    companion object {
        /**
         * Maps enforcement risk score [0..100] to discrete high-contrast color thresholds:
         * - 0–39:   Green (#10B981)
         * - 40–69:  Amber (#F59E0B)
         * - 70–100: Red (#EF4444)
         */
        fun computeVisualStyle(score: Int, isNight: Boolean): RiskVisualStyle {
            val s = score.coerceIn(0, 100)
            val fillColor: Int
            val ringColor: Int
            val textColor: Int
            val ringWidthDp: Float
            when {
                s >= 70 -> {
                    fillColor = Color.rgb(239, 68, 68)   // #EF4444 Red
                    ringColor = Color.rgb(252, 165, 165) // #FCA5A5
                    textColor = Color.WHITE
                    ringWidthDp = 2.6f
                }
                s >= 40 -> {
                    fillColor = Color.rgb(245, 158, 11)  // #F59E0B Amber
                    ringColor = Color.rgb(253, 230, 138) // #FDE68A
                    textColor = Color.rgb(15, 23, 42)
                    ringWidthDp = 2.2f
                }
                else -> {
                    fillColor = Color.rgb(16, 185, 129)  // #10B981 Green
                    ringColor = Color.rgb(167, 243, 208) // #A7F3D0
                    textColor = Color.WHITE
                    ringWidthDp = 2.0f
                }
            }

            return RiskVisualStyle(
                clampedScore = s,
                fillColor = fillColor,
                ringColor = ringColor,
                textColor = textColor,
                fillAlpha = 255,
                ringWidthDp = ringWidthDp
            )
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private var currentScore: Int = 0
    private var currentIsNight: Boolean = true
    private var currentMuted: Boolean = false
    private var currentStyle: RiskVisualStyle = computeVisualStyle(0, true)
    private var bottomBarCompactMode: Boolean = false
    private var isCompactLowDpiMode: Boolean = false

    val displayedScore: Int get() = currentScore
    val activeStyle: RiskVisualStyle get() = currentStyle
    val isBottomBarCompactMode: Boolean get() = bottomBarCompactMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val isMutedState: Boolean get() = currentMuted

    private val basePlatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val scorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val muteBadgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(220, 38, 38)
    }
    private val muteBadgeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(254, 226, 226)
        strokeWidth = 1.6f * density
    }
    private val muteIconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val muteSlashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.8f * density
    }
    private val speakerPath = android.graphics.Path()
    private val scratchHitRect = RectF()
    private val scratchLocation = IntArray(2)

    init {
        elevation = dp(6f).toFloat()
        isClickable = true
        minimumWidth = dp(48f)
        minimumHeight = dp(48f)
        contentDescription = "Enforcement Risk 0. Tap to mute alerts"
    }

    fun setBottomBarCompactMode(compact: Boolean) {
        if (bottomBarCompactMode == compact) return
        bottomBarCompactMode = compact
        val minPx = dp(if (compact) 48f else 60f)
        minimumWidth = minPx
        minimumHeight = minPx
        requestLayout()
        invalidate()
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        invalidate()
    }

    fun updateRisk(score: Int, isNight: Boolean, isMuted: Boolean = currentMuted) {
        val clamped = score.coerceIn(0, 100)
        if (currentScore == clamped && currentIsNight == isNight && currentMuted == isMuted) return
        currentScore = clamped
        currentIsNight = isNight
        currentMuted = isMuted
        currentStyle = computeVisualStyle(clamped, isNight)
        contentDescription = if (isMuted) {
            "Enforcement Risk $clamped, muted. Tap to unmute alerts"
        } else {
            "Enforcement Risk $clamped. Tap to mute alerts"
        }
        invalidate()
    }

    fun updateMuted(isMuted: Boolean) {
        if (currentMuted == isMuted) return
        updateRisk(currentScore, currentIsNight, isMuted)
    }

    /**
     * Computes the aligned screen-space hit-test [RectF] identically in both Risk-score and
     * Muted-icon visual states, with balanced 4dp horizontal padding (respecting the 8dp gap
     * between REPORT and +N min) and 12dp vertical driving-ergonomics padding.
     */
    fun computeHitRect(outRect: RectF, horizontalPadDp: Float = 4f, verticalPadDp: Float = 12f): Boolean {
        if (visibility != View.VISIBLE || width <= 0 || height <= 0) {
            outRect.setEmpty()
            return false
        }
        var p = parent
        while (p is View) {
            if (p.visibility != View.VISIBLE) {
                outRect.setEmpty()
                return false
            }
            p = p.parent
        }
        getLocationInWindow(scratchLocation)
        var absLeft = scratchLocation[0].toFloat()
        var absTop = scratchLocation[1].toFloat()
        if (absLeft == 0f && absTop == 0f && (left != 0 || top != 0 || parent is View)) {
            var cur: View? = this
            var accX = 0f
            var accY = 0f
            while (cur != null) {
                accX += cur.left - cur.scrollX + cur.translationX
                accY += cur.top - cur.scrollY + cur.translationY
                cur = cur.parent as? View
            }
            absLeft = accX
            absTop = accY
        }
        val hPad = horizontalPadDp * density
        val vPad = verticalPadDp * density
        outRect.set(
            absLeft - hPad,
            absTop - vPad,
            absLeft + width + hPad,
            absTop + height + vPad
        )
        return true
    }

    /**
     * Driving-ergonomics touch hit test using [computeHitRect], identical in Risk-score and
     * Muted-icon states and compatible with both attached windows and offscreen AA surfaces.
     */
    fun hitTest(screenX: Float, screenY: Float): Boolean {
        if (!computeHitRect(scratchHitRect)) return false
        return screenX in scratchHitRect.left..scratchHitRect.right &&
            screenY in scratchHitRect.top..scratchHitRect.bottom
    }

    internal fun hitTestLocal(localX: Float, localY: Float, padDp: Float = 12f): Boolean {
        if (visibility != View.VISIBLE) return false
        val pad = padDp * density
        return localX in (left - pad)..(right + pad) &&
            localY in (top - pad)..(bottom + pad)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sizePx = dp(if (bottomBarCompactMode) 48f else 60f)
        val measuredW = maxOf(sizePx, suggestedMinimumWidth)
        val measuredH = maxOf(sizePx, suggestedMinimumHeight)
        setMeasuredDimension(
            if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
                maxOf(MeasureSpec.getSize(widthMeasureSpec), dp(48f))
            } else {
                measuredW
            },
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                maxOf(MeasureSpec.getSize(heightMeasureSpec), dp(48f))
            } else {
                measuredH
            }
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val strokePx = (if (currentMuted) 2.4f else currentStyle.ringWidthDp) * density
        val inset = dp(if (bottomBarCompactMode) 1.5f else 3f).toFloat()
        val radius = (minOf(w, h) * 0.5f - strokePx * 0.6f - inset).coerceAtLeast(4f)

        // Opaque backing plate ensures readability over bright or detailed map tiles
        basePlatePaint.color = if (currentIsNight) Color.argb(235, 11, 17, 30) else Color.argb(238, 30, 41, 59)
        canvas.drawCircle(cx, cy, radius, basePlatePaint)

        // Dim risk fill slightly when muted while keeping numeric score sharp & legible
        fillPaint.color = if (currentMuted) {
            Color.argb(
                (currentStyle.fillAlpha * 0.55f).roundToInt().coerceIn(48, 160),
                Color.red(currentStyle.fillColor),
                Color.green(currentStyle.fillColor),
                Color.blue(currentStyle.fillColor)
            )
        } else {
            currentStyle.fillColor
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        ringPaint.color = if (currentMuted) Color.rgb(239, 68, 68) else currentStyle.ringColor
        ringPaint.strokeWidth = strokePx
        canvas.drawCircle(cx, cy, radius, ringPaint)

        val effectiveTextColor = if (currentMuted) Color.WHITE else currentStyle.textColor
        val textScale = if (isCompactLowDpiMode) AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE else AutoHudTextFit.STANDARD_TEXT_SCALE
        val maxScoreWidthPx = (radius * 1.55f).coerceAtLeast(14f * density)
        val maxCaptionWidthPx = (radius * 1.38f).coerceAtLeast(12f * density)

        scorePaint.color = effectiveTextColor
        val baseScoreSp = if (bottomBarCompactMode) {
            if (currentScore >= 100) 13.5f else 15.5f
        } else {
            if (currentScore >= 100) 16.5f else 19f
        }
        val scoreStr = currentScore.toString()
        if (isCompactLowDpiMode) {
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = scorePaint,
                text = scoreStr,
                desiredSizePx = baseScoreSp * density * textScale,
                minSizePx = 11f * density,
                maxWidthPx = maxScoreWidthPx
            )
        } else {
            scorePaint.textSize = baseScoreSp * density
        }
        val scoreBaseline = cy + scorePaint.textSize * 0.10f
        canvas.drawText(scoreStr, cx, scoreBaseline, scorePaint)

        captionPaint.color = if (currentMuted) {
            Color.rgb(254, 202, 202)
        } else {
            Color.argb(
                235,
                Color.red(effectiveTextColor),
                Color.green(effectiveTextColor),
                Color.blue(effectiveTextColor)
            )
        }
        val captionStr = if (currentMuted) "MUTED" else "RISK"
        val baseCaptionSp = if (bottomBarCompactMode) 7f else 8f
        if (isCompactLowDpiMode) {
            AutoHudTextFit.fitSingleLinePaintTextSize(
                paint = captionPaint,
                text = captionStr,
                desiredSizePx = baseCaptionSp * density * textScale,
                minSizePx = 6f * density,
                maxWidthPx = maxCaptionWidthPx
            )
        } else {
            captionPaint.textSize = baseCaptionSp * density
        }
        canvas.drawText(captionStr, cx, cy + radius * 0.68f, captionPaint)

        // Distinct top-right muted-speaker badge when muted
        if (currentMuted) {
            val badgeR = (if (bottomBarCompactMode) 8.5f else 10.5f) * density
            val bx = (cx + radius * 0.68f).coerceAtMost(w - badgeR - 1f)
            val by = (cy - radius * 0.68f).coerceAtLeast(badgeR + 1f)
            canvas.drawCircle(bx, by, badgeR, muteBadgeFillPaint)
            canvas.drawCircle(bx, by, badgeR, muteBadgeRingPaint)

            // Crisp mini speaker cone + diagonal mute slash inside badge
            val s = badgeR * 0.58f
            speakerPath.reset()
            speakerPath.moveTo(bx - s * 0.72f, by - s * 0.34f)
            speakerPath.lineTo(bx - s * 0.30f, by - s * 0.34f)
            speakerPath.lineTo(bx + s * 0.24f, by - s * 0.78f)
            speakerPath.lineTo(bx + s * 0.24f, by + s * 0.78f)
            speakerPath.lineTo(bx - s * 0.30f, by + s * 0.34f)
            speakerPath.lineTo(bx - s * 0.72f, by + s * 0.34f)
            speakerPath.close()
            canvas.drawPath(speakerPath, muteIconFillPaint)

            canvas.drawLine(
                bx - s * 0.85f,
                by - s * 0.85f,
                bx + s * 0.85f,
                by + s * 0.85f,
                muteSlashPaint
            )
        }
    }
}

/**
 * NY-calibrated traffic delay classification:
 * - GREEN  (Normal):             0 to 3 minutes
 * - YELLOW (Slight to Moderate): 4 to 10 minutes
 * - RED    (Heavy):              11+ minutes
 */
enum class NyTrafficDelayLevel(val label: String) {
    GREEN("Normal"),
    YELLOW("Moderate"),
    RED("Heavy")
}

/**
 * Compact top-corner Traffic Status Box rendering a color-coded 3-lens traffic light icon
 * with the rounded `+X min` delay counter directly beneath it using exact NY-calibrated thresholds.
 */
class TrafficStatusBoxView(context: Context) : LinearLayout(context) {

    companion object {
        const val BOTTOM_LEFT_SAFE_MARGIN_DP: Float = AutoViewportMetrics.LEFT_SAFE_MARGIN_DP
        const val PLAY_COMPLIANT_NATIVE_ETA_CLEARANCE_DP: Float = 68f

        fun shouldShowTrafficPill(
            playCompliantModeEnabled: Boolean,
            isActiveNavigation: Boolean
        ): Boolean = !(playCompliantModeEnabled && isActiveNavigation)

        fun computeRoundedDelayMinutes(delaySeconds: Int): Int {
            return ((delaySeconds.coerceAtLeast(0) + 30) / 60).coerceAtLeast(0)
        }

        fun classifyDelayMinutes(delayMinutes: Int): NyTrafficDelayLevel {
            val mins = delayMinutes.coerceAtLeast(0)
            return when {
                mins >= 11 -> NyTrafficDelayLevel.RED
                mins >= 4 -> NyTrafficDelayLevel.YELLOW
                else -> NyTrafficDelayLevel.GREEN
            }
        }

        fun classifyDelaySeconds(delaySeconds: Int): NyTrafficDelayLevel {
            return classifyDelayMinutes(computeRoundedDelayMinutes(delaySeconds))
        }

        fun formatDelayCounter(delayMinutes: Int): String {
            return "+${delayMinutes.coerceAtLeast(0)} min"
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val cardDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(13f).toFloat()
    }
    private val trafficLightIcon: TrafficLightIconView
    private val delayTextView: TextView

    private var lastDelayMinutes: Int = -1
    private var lastIsNight: Boolean? = null
    private var bottomBarCompactMode: Boolean = false
    private var isCompactLowDpiMode: Boolean = false

    val displayedDelayText: String get() = delayTextView.text.toString()
    val currentLevel: NyTrafficDelayLevel get() = trafficLightIcon.level
    val isBottomBarCompactMode: Boolean get() = bottomBarCompactMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        minimumWidth = dp(64f)
        setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
        elevation = dp(6f).toFloat()
        background = cardDrawable

        trafficLightIcon = TrafficLightIconView(context).apply {
            layoutParams = LayoutParams(dp(22f), dp(38f))
        }

        delayTextView = TextView(context).apply {
            text = "+0 min"
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }

        addView(trafficLightIcon)
        addView(delayTextView)
        updateTrafficDelay(delaySeconds = 0, isNight = true)
    }

    /**
     * Configures the Traffic Light indicator as a sleek horizontal 48dp-tall pill aligned
     * seamlessly alongside REPORT and the circular Risk badge on a shared baseline.
     */
    fun setBottomBarCompactMode(compact: Boolean) {
        if (bottomBarCompactMode == compact) return
        bottomBarCompactMode = compact
        applyLayoutDensity()
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        applyLayoutDensity()
    }

    private fun applyLayoutDensity() {
        val compact = bottomBarCompactMode
        val lowDpi = isCompactLowDpiMode
        if (compact) {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48f)
            minimumWidth = dp(if (lowDpi) 82f else 84f)
            if (lowDpi) {
                setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
            } else {
                setPadding(dp(9f), dp(4f), dp(11f), dp(4f))
            }
            cardDrawable.cornerRadius = dp(14f).toFloat()
            trafficLightIcon.layoutParams = LayoutParams(dp(16f), dp(32f)).apply {
                marginEnd = dp(if (lowDpi) 5f else 7f)
            }
            AutoHudTextFit.applyScaledSingleLineText(delayTextView, 14.5f, isCompactLowDpi = lowDpi)
            delayTextView.layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 0
            }
        } else {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumHeight = 0
            minimumWidth = dp(64f)
            if (lowDpi) {
                setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
            } else {
                setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
            }
            cardDrawable.cornerRadius = dp(13f).toFloat()
            trafficLightIcon.layoutParams = LayoutParams(dp(22f), dp(38f))
            AutoHudTextFit.applyScaledSingleLineText(delayTextView, 14f, isCompactLowDpi = lowDpi)
            delayTextView.layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (bottomBarCompactMode) {
            val fixedHeightSpec = MeasureSpec.makeMeasureSpec(dp(48f), MeasureSpec.EXACTLY)
            super.onMeasure(widthMeasureSpec, fixedHeightSpec)
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    fun updateTrafficDelay(delaySeconds: Int, isNight: Boolean) {
        val delayMin = computeRoundedDelayMinutes(delaySeconds)
        if (lastDelayMinutes == delayMin && lastIsNight == isNight) return
        lastDelayMinutes = delayMin
        lastIsNight = isNight

        val level = classifyDelayMinutes(delayMin)
        val formatted = formatDelayCounter(delayMin)
        delayTextView.text = formatted
        trafficLightIcon.setState(level = level, isNight = isNight)
        contentDescription = String.format(Locale.US, "Traffic %s %s delay", level.label, formatted)

        val accentColor = when (level) {
            NyTrafficDelayLevel.GREEN -> if (isNight) Color.rgb(167, 243, 208) else Color.rgb(4, 120, 87)
            NyTrafficDelayLevel.YELLOW -> if (isNight) Color.rgb(254, 240, 138) else Color.rgb(146, 64, 14)
            NyTrafficDelayLevel.RED -> if (isNight) Color.rgb(255, 228, 230) else Color.rgb(153, 27, 27)
        }
        val strokeColor = when (level) {
            NyTrafficDelayLevel.GREEN -> if (isNight) Color.rgb(52, 211, 153) else Color.rgb(22, 163, 74)
            NyTrafficDelayLevel.YELLOW -> if (isNight) Color.rgb(250, 204, 21) else Color.rgb(217, 119, 6)
            NyTrafficDelayLevel.RED -> if (isNight) Color.rgb(255, 77, 109) else Color.rgb(220, 38, 38)
        }
        val surfaceColor = when {
            !isNight -> Color.argb(252, 255, 255, 255)
            level == NyTrafficDelayLevel.RED -> Color.argb(248, 28, 14, 26)
            level == NyTrafficDelayLevel.YELLOW -> Color.argb(248, 26, 21, 14)
            else -> Color.argb(248, 12, 22, 36)
        }

        cardDrawable.setColor(surfaceColor)
        cardDrawable.setStroke(dp(2.0f).coerceAtLeast(2), strokeColor)
        delayTextView.setTextColor(accentColor)
        if (isNight) {
            delayTextView.setShadowLayer(dp(2f).toFloat(), 0f, 0f, Color.argb(210, 0, 0, 0))
        } else {
            delayTextView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }
    }

    internal class TrafficLightIconView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        var level: NyTrafficDelayLevel = NyTrafficDelayLevel.GREEN
            private set
        private var isNight: Boolean = true

        private val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * density
        }
        private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        fun setState(level: NyTrafficDelayLevel, isNight: Boolean) {
            if (this.level == level && this.isNight == isNight) return
            this.level = level
            this.isNight = isNight
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val pad = 1.5f * density
            val corner = 6f * density

            housingPaint.color = if (isNight) Color.rgb(18, 27, 44) else Color.rgb(30, 41, 59)
            borderPaint.color = if (isNight) Color.argb(195, 186, 200, 220) else Color.argb(200, 71, 85, 105)
            canvas.drawRoundRect(pad, pad, w - pad, h - pad, corner, corner, housingPaint)
            canvas.drawRoundRect(pad, pad, w - pad, h - pad, corner, corner, borderPaint)

            val cx = w * 0.5f
            val r = (minOf(w - pad * 4f, (h - pad * 4f) / 3.4f) * 0.46f).coerceAtLeast(2.6f * density)
            val redY = h * 0.22f
            val yellowY = h * 0.50f
            val greenY = h * 0.78f

            drawLens(canvas, cx, redY, r, active = level == NyTrafficDelayLevel.RED, activeColor = Color.rgb(255, 77, 109))
            drawLens(canvas, cx, yellowY, r, active = level == NyTrafficDelayLevel.YELLOW, activeColor = Color.rgb(250, 204, 21))
            drawLens(canvas, cx, greenY, r, active = level == NyTrafficDelayLevel.GREEN, activeColor = Color.rgb(52, 211, 153))
        }

        private fun drawLens(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean, activeColor: Int) {
            if (active) {
                glowPaint.color = Color.argb(130, Color.red(activeColor), Color.green(activeColor), Color.blue(activeColor))
                canvas.drawCircle(cx, cy, r * 1.52f, glowPaint)
                lensPaint.color = activeColor
            } else {
                lensPaint.color = Color.argb(72, 148, 163, 184)
            }
            canvas.drawCircle(cx, cy, r, lensPaint)
        }
    }
}
