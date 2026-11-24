package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.ThreatBanner
import java.util.Locale
import kotlin.math.roundToInt

/**
 * High-contrast Android Auto HUD alert card pinned inside the top-right vertical stack
 * directly underneath the Driving Session summary panel (never overlapping it).
 *
 * Radar alerts render in an enlarged, glanceable cockpit layout with oversized band/frequency
 * typography, explicit gun-family identification, directional arrow pill, and an 8-segment
 * visual signal strength bar meter so updates stay unmistakably legible without repeating audio.
 */
class TopRightAlertHudView(context: Context) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val badgeView: TextView
    private val confirmedThreatBadgeView: TextView
    private val directionPillView: TextView
    private val muteHintView: TextView
    private val titleView: TextView
    private val subtitleView: TextView
    private val signalBarStripView: SignalBarStripView

    private val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16f).toFloat()
    }
    private val badgeBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
    }
    private val confirmedThreatDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
        setColor(Color.rgb(220, 38, 38))
        setStroke(dp(1.2f), Color.rgb(254, 205, 211))
    }
    private val directionPillDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
    }
    private val muteHintDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
    }

    private var lastIsNight: Boolean? = null
    private var lastIsCritical: Boolean = false
    private var lastIsSilent: Boolean = false
    private var lastIsRadar: Boolean = false
    private var lastIsCorrelatedThreat: Boolean = false
    private var lastMutedSeconds: Int = 0

    val badgeText: String get() = badgeView.text.toString()
    val confirmedThreatBadgeText: String get() = confirmedThreatBadgeView.text.toString()
    val isShowingConfirmedThreat: Boolean get() = lastIsCorrelatedThreat && confirmedThreatBadgeView.visibility == View.VISIBLE
    val titleText: String get() = titleView.text.toString()
    val subtitleText: String get() = subtitleView.text.toString()
    val directionText: String get() = directionPillView.text.toString()
    val muteHintText: String get() = muteHintView.text.toString()
    val isShowingSilent: Boolean get() = lastIsSilent
    val isExpandedRadarLayout: Boolean get() = lastIsRadar
    val renderedSignalBars: Int get() = signalBarStripView.activeBars

    init {
        orientation = VERTICAL
        setPadding(dp(12f), dp(8f), dp(14f), dp(8f))
        elevation = dp(8f).toFloat()
        minimumWidth = dp(220f)

        val topTagRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        badgeView = TextView(context).apply {
            text = "ALERT"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.06f
            setTextColor(Color.WHITE)
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            background = badgeBackgroundDrawable
            maxLines = 1
        }

        directionPillView = TextView(context).apply {
            text = ""
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.04f
            setTextColor(Color.WHITE)
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            background = directionPillDrawable
            maxLines = 1
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8f)
            }
        }

        muteHintView = TextView(context).apply {
            text = "TAP TO MUTE"
            textSize = 11.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.04f
            setTextColor(Color.WHITE)
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
            background = muteHintDrawable
            maxLines = 1
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8f)
            }
        }

        topTagRow.addView(badgeView)
        topTagRow.addView(directionPillView)
        topTagRow.addView(muteHintView)

        titleView = TextView(context).apply {
            text = ""
            textSize = 16f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }

        subtitleView = TextView(context).apply {
            text = ""
            textSize = 13.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3f)
            }
        }

        signalBarStripView = SignalBarStripView(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(16f)
            ).apply {
                topMargin = dp(8f)
            }
        }

        confirmedThreatBadgeView = TextView(context).apply {
            text = "CONFIRMED THREAT"
            textSize = 12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(Color.WHITE)
            setPadding(dp(9f), dp(3f), dp(9f), dp(3f))
            background = confirmedThreatDrawable
            maxLines = 1
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(5f)
            }
        }

        background = cardBackgroundDrawable
        addView(topTagRow)
        addView(confirmedThreatBadgeView)
        addView(titleView)
        addView(subtitleView)
        addView(signalBarStripView)

        applyStyling(isNight = true, isCritical = false, isSilent = false, isRadar = false)
    }

    fun updateBanner(
        banner: ThreatBanner,
        isNight: Boolean,
        mutedRemainingSeconds: Int = 0
    ) {
        lastMutedSeconds = mutedRemainingSeconds.coerceAtLeast(0)
        val nextMuteHint = if (lastMutedSeconds > 0) {
            "MUTED ${lastMutedSeconds}s"
        } else {
            "TAP TO MUTE"
        }
        if (muteHintView.text != nextMuteHint) {
            muteHintView.text = nextMuteHint
        }
        muteHintDrawable.setColor(
            if (lastMutedSeconds > 0) {
                Color.rgb(185, 28, 28) // High-contrast Red muted badge
            } else if (isNight) {
                Color.rgb(30, 41, 59)
            } else {
                Color.rgb(51, 65, 85)
            }
        )

        val nextBadge = when {
            banner.isSilent -> "SILENT"
            banner.isRadar && banner.radarBand != null -> when (banner.radarBand) {
                RadarBand.KA -> "KA RADAR"
                RadarBand.K -> "K RADAR"
                RadarBand.X -> "X RADAR"
                RadarBand.LASER -> "LASER"
                RadarBand.MRCD -> "MRCD"
                RadarBand.POP -> "POP RADAR"
                RadarBand.UNKNOWN -> "RADAR"
            }
            banner.isCritical && banner.isRadar -> "RADAR"
            banner.isCritical -> "CRITICAL"
            banner.isRadar -> "RADAR"
            else -> "ALERT"
        }
        if (badgeView.text != nextBadge) badgeView.text = nextBadge

        if (banner.isRadar) {
            val primaryTitle = when {
                banner.radarBand == RadarBand.LASER -> "LASER DETECTED"
                banner.radarFrequencyGhz != null && banner.radarFrequencyGhz > 0.0 -> {
                    val bandPrefix = banner.radarBand?.displayName?.uppercase(Locale.US) ?: "RADAR"
                    "$bandPrefix  ${String.format(Locale.US, "%.3f GHz", banner.radarFrequencyGhz)}"
                }
                else -> banner.title
            }
            if (titleView.text != primaryTitle) titleView.text = primaryTitle

            val dirText = when (banner.radarDirection) {
                RadarDirection.FRONT -> "▲ FRONT"
                RadarDirection.REAR -> "▼ REAR"
                RadarDirection.SIDE -> "◀▶ SIDE"
                else -> ""
            }
            if (dirText.isNotBlank()) {
                directionPillView.text = dirText
                directionPillView.visibility = View.VISIBLE
            } else {
                directionPillView.visibility = View.GONE
            }

            val barsText = if (banner.radarSignalBars > 0) {
                "Signal ${banner.radarSignalBars}/${banner.radarMaxBars}"
            } else {
                ""
            }
            val radarSubtitle = buildString {
                if (!banner.radarGunFamily.isNullOrBlank()) {
                    append(banner.radarGunFamily)
                }
                if (barsText.isNotBlank()) {
                    if (isNotEmpty()) append(" • ")
                    append(barsText)
                }
                if (isEmpty()) {
                    append(banner.subtitle)
                }
            }
            if (subtitleView.text != radarSubtitle) subtitleView.text = radarSubtitle

            signalBarStripView.updateBars(
                bars = banner.radarSignalBars,
                maxBars = banner.radarMaxBars.coerceAtLeast(1),
                isCritical = banner.isCritical,
                isSilent = banner.isSilent,
                isNight = isNight
            )
            signalBarStripView.visibility = if (banner.radarSignalBars > 0 || banner.radarBand != null) {
                View.VISIBLE
            } else {
                View.GONE
            }
        } else {
            directionPillView.visibility = View.GONE
            signalBarStripView.visibility = View.GONE
            if (titleView.text != banner.title) titleView.text = banner.title
            if (subtitleView.text != banner.subtitle) subtitleView.text = banner.subtitle
        }

        lastIsCorrelatedThreat = banner.isCorrelatedThreat
        confirmedThreatBadgeView.visibility = if (banner.isCorrelatedThreat) View.VISIBLE else View.GONE

        applyStyling(
            isNight = isNight,
            isCritical = banner.isCritical || banner.isCorrelatedThreat,
            isSilent = banner.isSilent || lastMutedSeconds > 0,
            isRadar = banner.isRadar
        )
    }

    fun refreshTheme(isNight: Boolean) {
        if (lastIsNight == isNight) return
        applyStyling(
            isNight = isNight,
            isCritical = lastIsCritical,
            isSilent = lastIsSilent,
            isRadar = lastIsRadar
        )
    }

    private fun applyStyling(
        isNight: Boolean,
        isCritical: Boolean,
        isSilent: Boolean,
        isRadar: Boolean
    ) {
        if (lastIsNight == isNight &&
            lastIsCritical == isCritical &&
            lastIsSilent == isSilent &&
            lastIsRadar == isRadar
        ) {
            return
        }
        lastIsNight = isNight
        lastIsCritical = isCritical
        lastIsSilent = isSilent
        lastIsRadar = isRadar

        if (isRadar) {
            minimumWidth = dp(296f)
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            badgeView.textSize = 13f
            titleView.textSize = 22f
            subtitleView.textSize = 15f
            subtitleView.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        } else {
            minimumWidth = dp(228f)
            setPadding(dp(13f), dp(9f), dp(14f), dp(9f))
            badgeView.textSize = 12f
            titleView.textSize = 16f
            subtitleView.textSize = 13.5f
            subtitleView.typeface = Typeface.DEFAULT
        }

        val borderColor = when {
            isSilent -> if (isNight) Color.rgb(100, 116, 139) else Color.rgb(71, 85, 105)
            isCritical -> Color.rgb(239, 68, 68)
            isRadar -> Color.rgb(245, 158, 11)
            else -> if (isNight) Color.rgb(0, 229, 255) else Color.rgb(3, 105, 161)
        }

        val badgeColor = when {
            isSilent -> Color.rgb(51, 65, 85)
            isCritical -> Color.rgb(220, 38, 38)
            else -> Color.rgb(194, 94, 0)
        }

        if (isNight) {
            val bg = if (isRadar && isCritical && !isSilent) {
                Color.argb(244, 34, 10, 16)
            } else {
                Color.argb(242, 11, 17, 30)
            }
            cardBackgroundDrawable.setColor(bg)
        } else {
            cardBackgroundDrawable.setColor(Color.argb(248, 248, 250, 252))
        }
        val strokeDp = when {
            isRadar && isCritical && !isSilent -> 2.8f
            isRadar -> 2.2f
            isCritical && !isSilent -> 2.0f
            else -> 1.3f
        }
        cardBackgroundDrawable.setStroke(dp(strokeDp), borderColor)
        badgeBackgroundDrawable.setColor(badgeColor)
        directionPillDrawable.setColor(
            if (isNight) Color.rgb(30, 41, 59) else Color.rgb(15, 23, 42)
        )

        titleView.setTextColor(if (isNight) Color.WHITE else Color.rgb(15, 23, 42))
        subtitleView.setTextColor(
            when {
                isRadar && isCritical && !isSilent && isNight -> Color.rgb(254, 202, 202)
                isNight -> Color.rgb(203, 213, 225)
                else -> Color.rgb(51, 65, 85)
            }
        )
    }

    private class SignalBarStripView(context: Context) : View(context) {
        var activeBars: Int = 0
            private set
        private var maxBars: Int = 8
        private var isCritical: Boolean = false
        private var isSilent: Boolean = false
        private var isNight: Boolean = true

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()
        private val density = context.resources.displayMetrics.density

        fun updateBars(
            bars: Int,
            maxBars: Int,
            isCritical: Boolean,
            isSilent: Boolean,
            isNight: Boolean
        ) {
            this.activeBars = bars.coerceIn(0, maxBars)
            this.maxBars = maxBars.coerceAtLeast(1)
            this.isCritical = isCritical
            this.isSilent = isSilent
            this.isNight = isNight
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val count = maxBars.coerceAtLeast(1)
            val gap = 4f * density
            val totalGap = gap * (count - 1)
            val segWidth = ((width - totalGap) / count).coerceAtLeast(4f)
            val corner = 3.5f * density
            val h = height.toFloat()

            for (i in 0 until count) {
                val left = i * (segWidth + gap)
                rect.set(left, 0f, left + segWidth, h)
                val lit = i < activeBars
                fillPaint.color = when {
                    !lit -> if (isNight) Color.argb(95, 71, 85, 105) else Color.argb(75, 148, 163, 184)
                    isSilent -> Color.rgb(148, 163, 184)
                    i >= 5 || isCritical -> Color.rgb(239, 68, 68)
                    i >= 3 -> Color.rgb(245, 158, 11)
                    else -> Color.rgb(0, 230, 118)
                }
                canvas.drawRoundRect(rect, corner, corner, fillPaint)
            }
        }
    }
}
