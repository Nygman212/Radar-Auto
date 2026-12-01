package com.example.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.example.state.BandIntensitySnapshot
import com.example.state.RadarBand
import com.example.state.RadarBandDashboardState
import com.example.state.RadarDirection
import com.example.state.UnidenConnectionState
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure Canvas renderer that produces high-contrast, glare-resistant graphical bar-meter bitmaps
 * for Android Auto's dedicated Radar Band Intensity Dashboard (X, K, Ka bands).
 *
 * - [renderBandRowBarBitmap]: 192x128 per-row visual 8-segment bar meter (`Row.IMAGE_TYPE_LARGE`)
 * - [renderFullDashboardSpectrumBitmap]: 560x560 unified X/K/Ka visual bar dashboard with clear
 *   frequency labels, peak hold ticks, directional arrows, and R8 link/speed footer (`Pane.setImage`)
 */
object RadarBandMeterRenderer {

    private const val ROW_WIDTH = 192
    private const val ROW_HEIGHT = 128
    private const val DASH_SIZE = 560

    fun bandAccentColor(band: RadarBand, isDark: Boolean): Int = when (band) {
        RadarBand.KA -> if (isDark) Color.rgb(255, 59, 92) else Color.rgb(220, 38, 38)
        RadarBand.K -> if (isDark) Color.rgb(255, 184, 0) else Color.rgb(217, 119, 6)
        RadarBand.X -> if (isDark) Color.rgb(56, 189, 248) else Color.rgb(2, 132, 199)
        RadarBand.LASER -> Color.rgb(255, 23, 68)
        else -> if (isDark) Color.rgb(0, 229, 255) else Color.rgb(14, 116, 144)
    }

    fun bandBadgeLabel(band: RadarBand): String = when (band) {
        RadarBand.KA -> "Ka"
        RadarBand.K -> "K"
        RadarBand.X -> "X"
        RadarBand.LASER -> "LSR"
        else -> band.displayName
    }

    fun directionGlyph(direction: RadarDirection): String = when (direction) {
        RadarDirection.FRONT -> "▲ FWD"
        RadarDirection.SIDE -> "◀▶ SIDE"
        RadarDirection.REAR -> "▼ REAR"
        RadarDirection.UNKNOWN -> "• DIR"
    }

    /**
     * Renders a compact per-band 8-segment visual intensity bar indicator suitable for Android Auto
     * `Row.Builder.setImage(carIcon, Row.IMAGE_TYPE_LARGE)`.
     */
    fun renderBandRowBarBitmap(
        snapshot: BandIntensitySnapshot,
        isDark: Boolean = true
    ): Bitmap {
        val bmp = Bitmap.createBitmap(ROW_WIDTH, ROW_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bg = if (isDark) Color.rgb(15, 23, 42) else Color.rgb(241, 245, 249)
        val borderColor = if (snapshot.isActive) {
            bandAccentColor(snapshot.band, isDark)
        } else if (isDark) {
            Color.rgb(51, 65, 85)
        } else {
            Color.rgb(148, 163, 184)
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = if (snapshot.isActive) 4f else 2.5f
        }
        val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }

        val cardRect = RectF(3f, 3f, ROW_WIDTH - 3f, ROW_HEIGHT - 3f)
        fillPaint.color = bg
        canvas.drawRoundRect(cardRect, 18f, 18f, fillPaint)
        strokePaint.color = borderColor
        canvas.drawRoundRect(cardRect, 18f, 18f, strokePaint)

        val accent = bandAccentColor(snapshot.band, isDark)

        // Top row: Band Pill + Bar Score ("7/8" or "CLR")
        val pillRect = RectF(14f, 12f, 74f, 44f)
        fillPaint.color = if (snapshot.isActive) accent else Color.argb(65, Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawRoundRect(pillRect, 10f, 10f, fillPaint)

        boldPaint.textAlign = Paint.Align.CENTER
        boldPaint.textSize = 21f
        boldPaint.color = if (snapshot.isActive) Color.WHITE else accent
        canvas.drawText(bandBadgeLabel(snapshot.band), pillRect.centerX(), 35f, boldPaint)

        rightPaint.textSize = 20f
        rightPaint.color = if (snapshot.isActive) {
            if (isDark) Color.WHITE else Color.rgb(15, 23, 42)
        } else {
            if (isDark) Color.rgb(148, 163, 184) else Color.rgb(100, 116, 139)
        }
        val barScore = if (snapshot.isActive) "${snapshot.signalBars}/${snapshot.maxBars}" else "CLR"
        canvas.drawText(barScore, ROW_WIDTH - 14f, 35f, rightPaint)

        // Visual 8-segment ascending intensity bar graph
        val maxBars = snapshot.maxBars.coerceAtLeast(1)
        val barsLeft = 14f
        val barsRight = ROW_WIDTH - 14f
        val barsBottom = ROW_HEIGHT - 14f
        val maxBarH = 58f
        val minBarH = 18f
        val gap = 5f
        val segW = (barsRight - barsLeft - gap * (maxBars - 1)) / maxBars
        val inactiveColor = if (isDark) Color.rgb(30, 41, 59) else Color.rgb(203, 213, 225)

        for (i in 0 until maxBars) {
            val frac = (i + 1).toFloat() / maxBars.toFloat()
            val segH = minBarH + (maxBarH - minBarH) * frac
            val left = barsLeft + i * (segW + gap)
            val top = barsBottom - segH
            val isLit = snapshot.isActive && i < snapshot.signalBars
            val isPeak = !isLit && snapshot.peakBars > 0 && i == (snapshot.peakBars - 1)

            fillPaint.color = when {
                isLit && i >= maxBars - 2 -> Color.rgb(255, 59, 92)
                isLit && i >= maxBars / 2 -> Color.rgb(255, 184, 0)
                isLit -> Color.rgb(16, 185, 129)
                isPeak -> Color.argb(180, Color.red(accent), Color.green(accent), Color.blue(accent))
                else -> inactiveColor
            }
            canvas.drawRoundRect(RectF(left, top, left + segW, barsBottom), 4f, 4f, fillPaint)
        }

        return bmp
    }

    /**
     * Renders the large cockpit Radar Band Intensity Dashboard bitmap for Android Auto's
     * `Pane.Builder.setImage(CarIcon)` displaying X, K, and Ka bands as full horizontal
     * visual bar meters with crisp frequency labels, directional arrows, and peak hold.
     */
    fun renderFullDashboardSpectrumBitmap(
        dashboard: RadarBandDashboardState,
        connectionState: UnidenConnectionState,
        speedMph: Double,
        speedLimitMph: Int?,
        isMuted: Boolean,
        isDark: Boolean = true
    ): Bitmap {
        val bmp = Bitmap.createBitmap(DASH_SIZE, DASH_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                DASH_SIZE.toFloat(),
                if (isDark) Color.rgb(9, 14, 26) else Color.rgb(248, 250, 252),
                if (isDark) Color.rgb(15, 23, 42) else Color.rgb(226, 232, 240),
                Shader.TileMode.CLAMP
            )
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        val monoRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }

        // Outer cockpit card
        val outer = RectF(6f, 6f, DASH_SIZE - 6f, DASH_SIZE - 6f)
        canvas.drawRoundRect(outer, 28f, 28f, bgPaint)
        strokePaint.color = when {
            dashboard.laserActive -> Color.rgb(255, 23, 68)
            dashboard.kaBand.isActive -> Color.rgb(255, 59, 92)
            dashboard.kBand.isActive -> Color.rgb(255, 184, 0)
            dashboard.xBand.isActive -> Color.rgb(56, 189, 248)
            isDark -> Color.rgb(30, 58, 95)
            else -> Color.rgb(148, 163, 184)
        }
        strokePaint.strokeWidth = if (dashboard.hasAnyActiveBand) 4f else 2.5f
        canvas.drawRoundRect(outer, 28f, 28f, strokePaint)

        // Header bar
        val primaryText = if (isDark) Color.rgb(241, 245, 249) else Color.rgb(15, 23, 42)
        val secondaryText = if (isDark) Color.rgb(148, 163, 184) else Color.rgb(71, 85, 105)

        titlePaint.textSize = 24f
        titlePaint.color = if (isDark) Color.rgb(0, 229, 255) else Color.rgb(2, 132, 199)
        canvas.drawText("RADAR SPECTRUM", 26f, 48f, titlePaint)

        val statusLabel = when {
            dashboard.laserActive -> "LASER!"
            isMuted -> "MUTED"
            connectionState is UnidenConnectionState.Connected -> "R8 LIVE"
            connectionState is UnidenConnectionState.Scanning -> "SCANNING"
            else -> "STANDBY"
        }
        val statusPillBg = when {
            dashboard.laserActive -> Color.rgb(198, 40, 40)
            isMuted -> Color.rgb(194, 94, 0)
            connectionState is UnidenConnectionState.Connected -> Color.rgb(4, 120, 87)
            isDark -> Color.rgb(51, 65, 85)
            else -> Color.rgb(71, 85, 105)
        }
        val statusPillRect = RectF(DASH_SIZE - 156f, 20f, DASH_SIZE - 22f, 54f)
        fillPaint.color = statusPillBg
        canvas.drawRoundRect(statusPillRect, 14f, 14f, fillPaint)
        val statusCenterPaint = Paint(monoPaint).apply {
            textAlign = Paint.Align.CENTER
            textSize = 18f
            color = Color.WHITE
        }
        canvas.drawText(statusLabel, statusPillRect.centerX(), 43f, statusCenterPaint)

        // Three dedicated Band Cards: Ka, K, X
        val bands = listOf(dashboard.kaBand, dashboard.kBand, dashboard.xBand)
        val cardLeft = 22f
        val cardRight = DASH_SIZE - 22f
        val cardH = 128f
        val cardGap = 14f
        var topY = 68f

        bands.forEach { snap ->
            drawBandDashboardRow(
                canvas = canvas,
                snap = snap,
                left = cardLeft,
                top = topY,
                right = cardRight,
                bottom = topY + cardH,
                isDark = isDark,
                primaryText = primaryText,
                secondaryText = secondaryText,
                fillPaint = fillPaint,
                strokePaint = strokePaint,
                monoPaint = monoPaint,
                monoRightPaint = monoRightPaint
            )
            topY += cardH + cardGap
        }

        // Footer bar: Speed, Posted Limit, Bogeys
        val footerTop = DASH_SIZE - 58f
        fillPaint.color = if (isDark) Color.rgb(20, 30, 50) else Color.rgb(226, 232, 240)
        canvas.drawRoundRect(RectF(22f, footerTop, DASH_SIZE - 22f, DASH_SIZE - 18f), 14f, 14f, fillPaint)

        monoPaint.textSize = 21f
        monoPaint.color = primaryText
        val limitText = speedLimitMph?.let { " / LIM $it" } ?: ""
        canvas.drawText("${speedMph.roundToInt()} MPH$limitText", 38f, footerTop + 28f, monoPaint)

        monoRightPaint.textSize = 19f
        monoRightPaint.color = if (dashboard.bogeyCount > 1) Color.rgb(255, 59, 92) else secondaryText
        val bogeyText = when {
            dashboard.laserActive -> "LASER DETECTED"
            dashboard.bogeyCount > 0 -> "BOGEYS: ${dashboard.bogeyCount}"
            else -> "NO ACTIVE THREATS"
        }
        canvas.drawText(bogeyText, DASH_SIZE - 38f, footerTop + 28f, monoRightPaint)

        return bmp
    }

    private fun drawBandDashboardRow(
        canvas: Canvas,
        snap: BandIntensitySnapshot,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        isDark: Boolean,
        primaryText: Int,
        secondaryText: Int,
        fillPaint: Paint,
        strokePaint: Paint,
        monoPaint: Paint,
        monoRightPaint: Paint
    ) {
        val accent = bandAccentColor(snap.band, isDark)
        val rowCard = RectF(left, top, right, bottom)
        fillPaint.color = if (snap.isActive) {
            if (isDark) Color.argb(235, 22, 33, 56) else Color.WHITE
        } else {
            if (isDark) Color.argb(180, 15, 23, 42) else Color.rgb(241, 245, 249)
        }
        canvas.drawRoundRect(rowCard, 18f, 18f, fillPaint)

        strokePaint.color = if (snap.isActive) accent else if (isDark) Color.rgb(38, 52, 74) else Color.rgb(203, 213, 225)
        strokePaint.strokeWidth = if (snap.isActive) 3f else 1.5f
        canvas.drawRoundRect(rowCard, 18f, 18f, strokePaint)

        // Band Pill (left)
        val pill = RectF(left + 14f, top + 14f, left + 84f, top + 54f)
        fillPaint.color = if (snap.isActive) accent else Color.argb(55, Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawRoundRect(pill, 12f, 12f, fillPaint)

        val centerPaint = Paint(monoPaint).apply {
            textAlign = Paint.Align.CENTER
            textSize = 26f
            color = if (snap.isActive) Color.WHITE else accent
        }
        canvas.drawText(bandBadgeLabel(snap.band), pill.centerX(), top + 43f, centerPaint)

        // Clear Frequency Label
        monoPaint.textSize = 26f
        monoPaint.color = if (snap.isActive) primaryText else secondaryText
        canvas.drawText(snap.formattedFrequencyLabel(), left + 98f, top + 43f, monoPaint)

        // Right-aligned Direction + Signal readout (crisp white on solid pill when active)
        if (snap.isActive) {
            val muteSuffix = if (snap.isMuted) " MUTE" else ""
            val rightLabel = "${directionGlyph(snap.direction)} ${snap.signalBars}/${snap.maxBars}$muteSuffix"
            val pillW = (monoRightPaint.measureText(rightLabel) + 22f).coerceAtLeast(124f)
            val badgeRect = RectF(right - pillW - 10f, top + 16f, right - 10f, top + 50f)
            fillPaint.color = when {
                snap.band == RadarBand.KA || snap.band == RadarBand.LASER -> Color.rgb(198, 40, 40)
                snap.band == RadarBand.K -> Color.rgb(194, 94, 0)
                else -> Color.rgb(3, 105, 161)
            }
            canvas.drawRoundRect(badgeRect, 10f, 10f, fillPaint)
            val badgeTextPaint = Paint(monoPaint).apply {
                textAlign = Paint.Align.CENTER
                textSize = 18f
                color = Color.WHITE
            }
            canvas.drawText(rightLabel, badgeRect.centerX(), top + 40f, badgeTextPaint)
        } else {
            monoRightPaint.textSize = 20f
            monoRightPaint.color = secondaryText
            canvas.drawText("0/${snap.maxBars} CLEAR", right - 14f, top + 41f, monoRightPaint)
        }

        // 8-Segment Visual Bar Meter across full row width
        val maxBars = snap.maxBars.coerceAtLeast(1)
        val barLeft = left + 14f
        val barRight = right - 14f
        val barTop = top + 68f
        val barBottom = bottom - 14f
        val gap = 8f
        val segW = (barRight - barLeft - gap * (maxBars - 1)) / maxBars
        val inactiveColor = if (isDark) Color.rgb(30, 41, 59) else Color.rgb(203, 213, 225)

        for (i in 0 until maxBars) {
            val segLeft = barLeft + i * (segW + gap)
            val isLit = snap.isActive && i < snap.signalBars
            val isPeak = !isLit && snap.peakBars > 0 && i == (snap.peakBars - 1)
            fillPaint.color = when {
                isLit && i >= maxBars - 2 -> Color.rgb(255, 59, 92)
                isLit && i >= maxBars / 2 -> Color.rgb(255, 184, 0)
                isLit -> Color.rgb(16, 185, 129)
                isPeak -> Color.argb(175, Color.red(accent), Color.green(accent), Color.blue(accent))
                else -> inactiveColor
            }
            canvas.drawRoundRect(RectF(segLeft, barTop, segLeft + segW, barBottom), 7f, 7f, fillPaint)
        }
    }

    /**
     * Deterministic Uniden/V1 threat priority order:
     * Laser (5) > Ka (4) > K (3) > MRCD/POP (2) > X (1) > Unknown (0).
     */
    fun radarPriorityRank(band: RadarBand): Int = when (band) {
        RadarBand.LASER -> 5
        RadarBand.KA -> 4
        RadarBand.K -> 3
        RadarBand.MRCD, RadarBand.POP -> 2
        RadarBand.X -> 1
        RadarBand.UNKNOWN -> 0
    }

    /**
     * Sorts live tracked bogeys strictly by threat priority (`Laser > Ka > K > MRCD > X`),
     * then live signal strength descending, then instant-on priority, then frequency/key.
     */
    fun sortBogeysByPriority(bogeys: List<com.example.state.TrackedBogey>): List<com.example.state.TrackedBogey> {
        if (bogeys.size <= 1) return bogeys
        return bogeys.sortedWith(
            compareByDescending<com.example.state.TrackedBogey> { radarPriorityRank(it.band) }
                .thenByDescending { it.signalBars }
                .thenByDescending { if (it.isInstantOn) 1 else 0 }
                .thenByDescending { it.frequencyGhz ?: 0.0 }
                .thenBy { it.key }
        )
    }

    /**
     * Compact single-glyph directional arrow for stacked R8 secondary bogey rows.
     */
    fun compactDirectionArrow(direction: RadarDirection): String = when (direction) {
        RadarDirection.FRONT -> "↑"
        RadarDirection.SIDE -> "↔"
        RadarDirection.REAR -> "↓"
        RadarDirection.UNKNOWN -> "•"
    }

    /**
     * Formats Band + exact GHz frequency for the primary threat and stacked multi-bogey rows
     * (e.g., `"Ka 34.712 GHz"`, `"K 24.150 GHz"`, `"LASER DETECTED"`).
     */
    fun formatBogeyBandAndFrequency(
        band: RadarBand,
        frequencyGhz: Double?,
        isPrimaryHeader: Boolean = false
    ): String = when {
        band == RadarBand.LASER -> if (isPrimaryHeader) "LASER DETECTED" else "LASER 904 nm"
        frequencyGhz != null && frequencyGhz > 0.0 -> {
            val prefix = when (band) {
                RadarBand.KA -> "Ka"
                RadarBand.K -> "K"
                RadarBand.X -> "X"
                RadarBand.MRCD -> "MRCD"
                RadarBand.POP -> "POP"
                else -> bandBadgeLabel(band)
            }
            "$prefix ${String.format(Locale.US, "%.3f GHz", frequencyGhz)}"
        }
        else -> "${bandBadgeLabel(band)} BAND"
    }

    /**
     * Zero-allocation horizontal segmented signal strength meter shared between the primary
     * threat full-width bar and mini secondary bogey rows.
     */
    fun drawSegmentedSignalMeter(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        activeBars: Int,
        maxBars: Int,
        band: RadarBand?,
        isCritical: Boolean,
        isSilent: Boolean,
        isNight: Boolean,
        density: Float,
        fillPaint: Paint,
        scratchRect: RectF
    ) {
        val count = maxBars.coerceAtLeast(1)
        val clampedActive = if (band == RadarBand.LASER) count else activeBars.coerceIn(0, count)
        val gap = (if (width < 70f * density) 2.0f else 3.2f) * density
        val totalGap = gap * (count - 1)
        val segWidth = ((width - totalGap) / count).coerceAtLeast(2.5f * density)
        val corner = (height * 0.35f).coerceIn(1.5f * density, 3f * density)
        val unlitColor = if (isNight) Color.argb(105, 71, 85, 105) else Color.argb(85, 148, 163, 184)

        for (i in 0 until count) {
            val segLeft = left + i * (segWidth + gap)
            scratchRect.set(segLeft, top, (segLeft + segWidth).coerceAtMost(left + width), top + height)
            val lit = i < clampedActive
            fillPaint.color = when {
                !lit -> unlitColor
                isSilent -> Color.rgb(148, 163, 184)
                band == RadarBand.LASER || isCritical && i >= count - 3 -> Color.rgb(239, 68, 68)
                i >= count - 2 -> Color.rgb(239, 68, 68)
                i >= count / 2 -> Color.rgb(245, 158, 11)
                band == RadarBand.KA -> Color.rgb(249, 115, 22)
                else -> Color.rgb(16, 185, 129)
            }
            canvas.drawRoundRect(scratchRect, corner, corner, fillPaint)
        }
    }

    /**
     * Draws a bold Valentine One–style 3-way directional arrow pod (**Front ↑**, **Side ↔**,
     * **Rear ↓**) illuminating all simultaneously active bogey directions:
     * - Primary active direction: bright crimson `#EF4444` (critical/Ka/Laser) or amber `#F59E0B`
     * - Secondary active directions: illuminated amber `#F59E0B`
     * - Inactive directions: dim slate (`#334155` night / `#CBD5E1` day)
     */
    fun drawV1DirectionalArrowPod(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        primaryDirection: RadarDirection,
        activeDirections: Set<RadarDirection>,
        isPrimaryCritical: Boolean,
        isSilent: Boolean,
        isNight: Boolean,
        fillPaint: Paint,
        scratchPath: android.graphics.Path
    ) {
        val cx = left + width * 0.5f
        val dimColor = if (isNight) Color.argb(120, 71, 85, 105) else Color.argb(135, 148, 163, 184)
        val primaryColor = when {
            isSilent -> Color.rgb(148, 163, 184)
            isPrimaryCritical -> Color.rgb(239, 68, 68)
            else -> Color.rgb(245, 158, 11)
        }
        val secondaryColor = if (isSilent) Color.rgb(148, 163, 184) else Color.rgb(245, 158, 11)

        fun colorFor(dir: RadarDirection): Int = when {
            primaryDirection == dir && dir in activeDirections -> primaryColor
            dir in activeDirections -> secondaryColor
            else -> dimColor
        }

        val bandH = height / 3f
        val arrowW = width * 0.68f
        val halfW = arrowW * 0.5f

        // 1. FRONT (↑) — top chevron triangle
        val frontTop = top + bandH * 0.08f
        val frontBottom = top + bandH * 0.90f
        scratchPath.rewind()
        scratchPath.moveTo(cx, frontTop)
        scratchPath.lineTo(cx + halfW, frontBottom)
        scratchPath.lineTo(cx + halfW * 0.36f, frontBottom)
        scratchPath.lineTo(cx + halfW * 0.36f, frontBottom + bandH * 0.04f)
        scratchPath.lineTo(cx - halfW * 0.36f, frontBottom + bandH * 0.04f)
        scratchPath.lineTo(cx - halfW * 0.36f, frontBottom)
        scratchPath.lineTo(cx - halfW, frontBottom)
        scratchPath.close()
        fillPaint.color = colorFor(RadarDirection.FRONT)
        canvas.drawPath(scratchPath, fillPaint)

        // 2. SIDE (◀ ▶) — dual opposing horizontal chevrons in middle row
        val sideCy = top + height * 0.5f
        val sideHalfH = bandH * 0.34f
        val sideOuterX = width * 0.46f
        val sideInnerX = width * 0.10f
        fillPaint.color = colorFor(RadarDirection.SIDE)
        // Left-pointing triangle
        scratchPath.rewind()
        scratchPath.moveTo(cx - sideOuterX, sideCy)
        scratchPath.lineTo(cx - sideInnerX, sideCy - sideHalfH)
        scratchPath.lineTo(cx - sideInnerX, sideCy + sideHalfH)
        scratchPath.close()
        canvas.drawPath(scratchPath, fillPaint)
        // Right-pointing triangle
        scratchPath.rewind()
        scratchPath.moveTo(cx + sideOuterX, sideCy)
        scratchPath.lineTo(cx + sideInnerX, sideCy - sideHalfH)
        scratchPath.lineTo(cx + sideInnerX, sideCy + sideHalfH)
        scratchPath.close()
        canvas.drawPath(scratchPath, fillPaint)

        // 3. REAR (↓) — bottom inverted triangle
        val rearTop = top + bandH * 2.10f
        val rearBottom = top + height - bandH * 0.08f
        scratchPath.rewind()
        scratchPath.moveTo(cx, rearBottom)
        scratchPath.lineTo(cx + halfW, rearTop)
        scratchPath.lineTo(cx - halfW, rearTop)
        scratchPath.close()
        fillPaint.color = colorFor(RadarDirection.REAR)
        canvas.drawPath(scratchPath, fillPaint)
    }
}

