package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView
import com.example.state.DetectorCapabilities
import com.example.state.HudGaugeSnapshot
import com.example.state.SpeedLimitEvaluator
import com.example.state.SpeedZone
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Custom Android View rendered inside Android Auto's bottom-right telemetry pod.
 *
 * Step 7.9.3 Overhaul:
 * - Old right-hand radar alert arc gauge column is completely removed so the pod never clips
 *   on the right edge.
 * - Fixed 3-digit km/h-safe `SPEED` and `LIMIT` tiles (`>= 58.dp` each) with matched numeric
 *   font scaling so 3-digit km/h (`105` / `100`) and MPH (`62` / `55`) align cleanly with zero clipping.
 */
class HudSpeedRadarGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        const val MIN_TILE_WIDTH_DP: Float = 58f
        const val STANDARD_TILE_WIDTH_DP: Float = 76f
        const val COMPACT_TILE_WIDTH_DP: Float = 58f
        const val TILE_HEIGHT_DP: Float = 84f
        const val COMPACT_TILE_HEIGHT_DP: Float = 72f
        const val STANDARD_TILE_GAP_DP: Float = 8f
        const val COMPACT_TILE_GAP_DP: Float = 6f
        const val POD_ESTIMATED_HEIGHT_DP: Float = 116f
        const val COMPACT_POD_ESTIMATED_HEIGHT_DP: Float = 96f
        private const val MPH_TO_KMH: Double = 1.609344
    }

    private var snapshot: HudGaugeSnapshot = SpeedLimitEvaluator.computeGaugeSnapshot(
        speedMph = 0.0,
        speedLimitMph = null,
        activeRadar = null,
        unidenState = UnidenConnectionState.Disconnected,
        isMuted = false
    )
    private var useMetricUnits: Boolean = false
    private var isNightTheme: Boolean = true
    private var isCompactLowDpiMode: Boolean = false
    internal var lastObservedBogeyCount: Int = 0
        private set

    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val tileWidthDp: Float
        get() = (if (isCompactLowDpiMode) COMPACT_TILE_WIDTH_DP else STANDARD_TILE_WIDTH_DP)
            .coerceAtLeast(MIN_TILE_WIDTH_DP)
    val tileHeightDp: Float
        get() = if (isCompactLowDpiMode) COMPACT_TILE_HEIGHT_DP else TILE_HEIGHT_DP
    val effectiveTextScale: Float
        get() = if (isCompactLowDpiMode) {
            AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE
        } else {
            AutoHudTextFit.STANDARD_TEXT_SCALE
        }
    internal var lastFittedSpeedTextSizePx: Float = 0f
        private set
    internal var lastFittedLimitTextSizePx: Float = 0f
        private set
    internal var lastDisplayedSpeedText: String = "00"
        private set
    internal var lastDisplayedLimitText: String = "--"
        private set
    internal var lastDisplayedUnitText: String = "MPH"
        private set

    private val density = context.resources.displayMetrics.density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val monoBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val boxRect = RectF()

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        requestLayout()
        invalidate()
    }

    fun updateTelemetry(
        speedMph: Double,
        speedLimitMph: Int?,
        activeRadar: UnidenAlert? = null,
        unidenState: UnidenConnectionState,
        isMuted: Boolean,
        isNight: Boolean,
        bogeyCount: Int = 0,
        useMetricUnits: Boolean = this.useMetricUnits
    ) {
        // Single source of truth for active radar frequencies is TopRightAlertHudView below SESSION;
        // bottom-right pod gauge strictly renders SPEED and LIMIT tiles alongside the detector status badge.
        val normalizedBogeyCount = if (unidenState is UnidenConnectionState.Connected && (activeRadar != null || bogeyCount > 0)) {
            bogeyCount.coerceAtLeast(if (activeRadar != null) 1 else 0)
        } else {
            0
        }
        val suppressedRadar: UnidenAlert? = if (normalizedBogeyCount >= 0 && activeRadar == null) null else null
        val nextSnapshot = SpeedLimitEvaluator.computeGaugeSnapshot(
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            activeRadar = suppressedRadar,
            unidenState = unidenState,
            isMuted = isMuted
        )
        if (nextSnapshot == snapshot &&
            normalizedBogeyCount == lastObservedBogeyCount &&
            isNight == this.isNightTheme &&
            useMetricUnits == this.useMetricUnits
        ) {
            return
        }
        this.lastObservedBogeyCount = normalizedBogeyCount
        this.useMetricUnits = useMetricUnits
        this.isNightTheme = isNight
        this.snapshot = nextSnapshot
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val tileW = tileWidthDp
        val tileH = tileHeightDp
        val gap = if (isCompactLowDpiMode) COMPACT_TILE_GAP_DP else STANDARD_TILE_GAP_DP
        val desiredW = ((tileW * 2f + gap) * density).roundToInt()
        val desiredH = (tileH * density).roundToInt()
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gap = (if (isCompactLowDpiMode) COMPACT_TILE_GAP_DP else STANDARD_TILE_GAP_DP) * density
        val minBoxW = MIN_TILE_WIDTH_DP * density
        val boxWidth = maxOf(minBoxW, tileWidthDp * density).coerceAtMost(((w - gap) / 2f).coerceAtLeast(minBoxW))
        val boxHeight = minOf(h - 2f * density, tileHeightDp * density).coerceAtLeast(48f * density)
        val topBox = ((h - boxHeight) / 2f).coerceAtLeast(0f)

        val totalContentW = boxWidth * 2f + gap
        val startX = ((w - totalContentW) / 2f).coerceAtLeast(0f)

        val displayedSpeed = if (useMetricUnits) {
            (snapshot.actualSpeedMph * MPH_TO_KMH).roundToInt().coerceAtLeast(0)
        } else {
            snapshot.actualSpeedMph.coerceAtLeast(0)
        }
        val displayedLimit = snapshot.speedLimitMph?.let { lim ->
            if (useMetricUnits) {
                (((lim * MPH_TO_KMH) / 5.0).roundToInt() * 5).coerceAtLeast(5)
            } else {
                lim
            }
        }
        val speedStr = if (displayedSpeed >= 100) {
            displayedSpeed.toString()
        } else {
            String.format(Locale.US, "%02d", displayedSpeed)
        }
        val limitStr = displayedLimit?.toString() ?: "--"
        val unitStr = if (useMetricUnits) "KM/H" else "MPH"

        lastDisplayedSpeedText = speedStr
        lastDisplayedLimitText = limitStr
        lastDisplayedUnitText = unitStr

        // Compute one matched numeric font size across BOTH tiles so 3-digit km/h (105 / 100)
        // and 2-digit MPH (62 / 55) share identical baseline scale and never clip horizontally.
        val scale = effectiveTextScale
        val innerPad = (if (isCompactLowDpiMode) 4.5f else 5f) * density
        val maxTextW = (boxWidth - innerPad * 2f).coerceAtLeast(16f * density)
        val desiredNumPx = 25f * density * scale
        val minNumPx = 13.5f * density

        val fittedSpeedPx = AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = monoBoldPaint,
            text = speedStr,
            desiredSizePx = desiredNumPx,
            minSizePx = minNumPx,
            maxWidthPx = maxTextW
        )
        val fittedLimitPx = AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = monoBoldPaint,
            text = limitStr,
            desiredSizePx = desiredNumPx,
            minSizePx = minNumPx,
            maxWidthPx = maxTextW
        )
        val matchedNumPx = minOf(fittedSpeedPx, fittedLimitPx)
        lastFittedSpeedTextSizePx = matchedNumPx
        lastFittedLimitTextSizePx = matchedNumPx

        // 1. White Actual Speed Box
        drawSpeedBox(
            canvas = canvas,
            left = startX,
            top = topBox,
            width = boxWidth,
            height = boxHeight,
            speedStr = speedStr,
            unitStr = unitStr,
            numericTextSizePx = matchedNumPx,
            maxTextW = maxTextW
        )

        // 2. Black Speed Limit Box
        drawLimitBox(
            canvas = canvas,
            left = startX + boxWidth + gap,
            top = topBox,
            width = boxWidth,
            height = boxHeight,
            limitStr = limitStr,
            unitStr = if (displayedLimit != null) unitStr else "N/A",
            numericTextSizePx = matchedNumPx,
            maxTextW = maxTextW
        )
    }

    private fun drawSpeedBox(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        speedStr: String,
        unitStr: String,
        numericTextSizePx: Float,
        maxTextW: Float
    ) {
        val corner = 9f * density
        val scale = effectiveTextScale
        boxRect.set(left, top, left + width, top + height)

        fillPaint.color = Color.WHITE
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)

        val (textColor, borderColor) = when (snapshot.speedZone) {
            SpeedZone.NORMAL -> Color.rgb(15, 23, 42) to Color.rgb(203, 213, 225)
            SpeedZone.WARNING_ORANGE -> Color.rgb(230, 81, 0) to Color.rgb(251, 140, 0)
            SpeedZone.DANGER_RED -> Color.rgb(213, 0, 0) to Color.rgb(255, 59, 92)
        }
        borderPaint.strokeWidth = 2f * density
        borderPaint.color = borderColor
        canvas.drawRoundRect(boxRect, corner, corner, borderPaint)

        val cx = left + width / 2f
        labelPaint.color = Color.rgb(15, 23, 42)
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = "SPEED",
            desiredSizePx = 8.5f * density * scale,
            minSizePx = 6.5f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText("SPEED", cx, top + 14.5f * density, labelPaint)

        monoBoldPaint.color = textColor
        monoBoldPaint.textSize = numericTextSizePx
        canvas.drawText(speedStr, cx, top + height * 0.67f, monoBoldPaint)

        labelPaint.color = Color.rgb(15, 23, 42)
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = unitStr,
            desiredSizePx = 8f * density * scale,
            minSizePx = 6f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText(unitStr, cx, top + height - 6.5f * density, labelPaint)
    }

    private fun drawLimitBox(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        limitStr: String,
        unitStr: String,
        numericTextSizePx: Float,
        maxTextW: Float
    ) {
        val corner = 9f * density
        val scale = effectiveTextScale
        boxRect.set(left, top, left + width, top + height)

        fillPaint.color = Color.BLACK
        canvas.drawRoundRect(boxRect, corner, corner, fillPaint)

        borderPaint.strokeWidth = 1.5f * density
        borderPaint.color = Color.rgb(226, 232, 240)
        canvas.drawRoundRect(boxRect, corner, corner, borderPaint)

        val cx = left + width / 2f
        labelPaint.color = Color.rgb(203, 213, 225)
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = "LIMIT",
            desiredSizePx = 8.5f * density * scale,
            minSizePx = 6.5f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText("LIMIT", cx, top + 14.5f * density, labelPaint)

        monoBoldPaint.color = Color.WHITE
        monoBoldPaint.textSize = numericTextSizePx
        canvas.drawText(limitStr, cx, top + height * 0.67f, monoBoldPaint)

        labelPaint.color = Color.rgb(148, 163, 184)
        AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = labelPaint,
            text = unitStr,
            desiredSizePx = 8f * density * scale,
            minSizePx = 6f * density,
            maxWidthPx = maxTextW
        )
        canvas.drawText(unitStr, cx, top + height - 6.5f * density, labelPaint)
    }
}

/**
 * Compact parameterized 2–3 character detector status badge (`R8` / `R4` / `R9` / `V1` / `DET`)
 * rendered inside Row 2 of the bottom-right telemetry pod:
 * - Connected/live: Emerald `#10B981`
 * - Disconnected/scanning: **ALWAYS high-contrast red `#EF4444`**
 * - Compact padding (`8.dp` horizontal, `6.dp` vertical, `minWidth = 42.dp`, `maxLines = 1`, `softWrap = false`),
 *   clickable via [hitTest] to trigger BLE scan/reconnect.
 */
class DetectorStatusPillView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : TextView(context, attrs, defStyleAttr) {

    companion object {
        val CONNECTED_EMERALD_COLOR: Int = Color.rgb(16, 185, 129) // #10B981
        val DISCONNECTED_RED_COLOR: Int = Color.rgb(239, 68, 68)   // #EF4444
        const val MIN_PILL_WIDTH_DP: Float = 42f
        const val HORIZONTAL_PADDING_DP: Float = 8f
        const val VERTICAL_PADDING_DP: Float = 6f

        fun normalizeDetectorShortName(raw: String?): String {
            val cleaned = raw?.trim()?.uppercase(Locale.US).orEmpty()
            return when {
                cleaned.isBlank() -> "R8"
                cleaned.contains("R4") -> "R4"
                cleaned.contains("R8") -> "R8"
                cleaned.contains("R9") -> "R9"
                cleaned.contains("V1") || cleaned.contains("VALENTINE") -> "V1"
                cleaned.length in 2..3 -> cleaned
                else -> "DET"
            }
        }

        fun resolveLabel(
            unidenState: UnidenConnectionState,
            detectorShortName: String,
            isManualScanFeedbackActive: Boolean = false
        ): String {
            val preferred = detectorShortName.trim()
            val activeCapShortName = com.example.state.RadarAppState.activeDetectorCapabilities.value.shortName.trim()
            val fallbackShortName = activeCapShortName.ifEmpty { TopRightAlertHudView.DEFAULT_DETECTOR_SHORT_NAME }
            val candidate = when {
                preferred.isNotEmpty() -> preferred
                unidenState is UnidenConnectionState.Connected && unidenState.deviceName.isNotBlank() ->
                    unidenState.deviceName
                isManualScanFeedbackActive || unidenState is UnidenConnectionState.Scanning ->
                    fallbackShortName
                else -> fallbackShortName
            }
            return normalizeDetectorShortName(candidate)
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val pillBackground = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(9f).toFloat()
    }

    private var isConnectedState: Boolean = false
    private var isScanningState: Boolean = false
    private var currentBorderColor: Int = DISCONNECTED_RED_COLOR
    private var isCompactLowDpiMode: Boolean = false

    val isDetectorConnected: Boolean get() = isConnectedState
    val isDetectorScanning: Boolean get() = isScanningState
    val activeBorderColor: Int get() = currentBorderColor

    init {
        maxLines = 1
        setSingleLine(true)
        ellipsize = null
        includeFontPadding = false
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        letterSpacing = 0.03f
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(Color.WHITE)
        minHeight = dp(36f)
        minWidth = dp(MIN_PILL_WIDTH_DP)
        setPadding(dp(HORIZONTAL_PADDING_DP), dp(VERTICAL_PADDING_DP), dp(HORIZONTAL_PADDING_DP), dp(VERTICAL_PADDING_DP))
        background = pillBackground
        updateStatus(
            unidenState = UnidenConnectionState.Disconnected,
            capabilities = com.example.state.RadarAppState.activeDetectorCapabilities.value,
            isManualScanFeedbackActive = false
        )
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        minHeight = dp(if (enabled) 34f else 36f)
        minWidth = dp(MIN_PILL_WIDTH_DP)
        setPadding(dp(HORIZONTAL_PADDING_DP), dp(VERTICAL_PADDING_DP), dp(HORIZONTAL_PADDING_DP), dp(VERTICAL_PADDING_DP))
        AutoHudTextFit.applyScaledSingleLineText(this, 12f, isCompactLowDpi = enabled)
        requestLayout()
    }

    fun updateStatus(
        unidenState: UnidenConnectionState,
        capabilities: DetectorCapabilities,
        isManualScanFeedbackActive: Boolean = false
    ) {
        updateStatus(
            unidenState = unidenState,
            detectorShortName = capabilities.shortName,
            isManualScanFeedbackActive = isManualScanFeedbackActive
        )
    }

    fun updateStatus(
        unidenState: UnidenConnectionState,
        detectorShortName: String = TopRightAlertHudView.DEFAULT_DETECTOR_SHORT_NAME,
        isManualScanFeedbackActive: Boolean = false
    ) {
        val connected = unidenState is UnidenConnectionState.Connected
        val scanning = !connected && (isManualScanFeedbackActive || unidenState is UnidenConnectionState.Scanning)
        val label = resolveLabel(
            unidenState = unidenState,
            detectorShortName = detectorShortName,
            isManualScanFeedbackActive = isManualScanFeedbackActive
        )

        isConnectedState = connected
        isScanningState = scanning

        if (text != label) {
            text = label
        }

        if (connected) {
            currentBorderColor = CONNECTED_EMERALD_COLOR
            pillBackground.setColor(CONNECTED_EMERALD_COLOR)
            pillBackground.setStroke(dp(1.5f).coerceAtLeast(1), Color.rgb(167, 243, 208))
            setTextColor(Color.WHITE)
            contentDescription = "$label, radar detector connected"
        } else {
            // Disconnected & Scanning states remain ALWAYS high-contrast red (#EF4444)
            currentBorderColor = DISCONNECTED_RED_COLOR
            pillBackground.setColor(DISCONNECTED_RED_COLOR)
            pillBackground.setStroke(
                dp(1.6f).coerceAtLeast(1),
                if (scanning) Color.rgb(254, 240, 138) else Color.rgb(254, 202, 202)
            )
            setTextColor(Color.WHITE)
            contentDescription = if (scanning) {
                "$label, scanning for radar detector"
            } else {
                "$label disconnected. Tap to scan and reconnect radar detector"
            }
        }
    }

    /**
     * Exact screen-space hit-test matching the live rendered bounds of the detector status pill
     * with a comfortable 8dp driving touch cushion. Works both attached and in offscreen Auto surfaces.
     */
    fun hitTest(screenX: Float, screenY: Float): Boolean {
        if (visibility != VISIBLE || width <= 0 || height <= 0) return false
        var absLeft = left.toFloat()
        var absTop = top.toFloat()
        var p = parent
        while (p is View) {
            if (p.visibility != VISIBLE) return false
            absLeft += p.left - p.scrollX + p.translationX
            absTop += p.top - p.scrollY + p.translationY
            p = p.parent
        }
        val pad = 8f * density
        return screenX in (absLeft - pad)..(absLeft + width + pad) &&
            screenY in (absTop - pad)..(absTop + height + pad)
    }
}
