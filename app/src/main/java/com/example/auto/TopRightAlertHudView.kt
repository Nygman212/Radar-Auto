package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatUiState
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.ThreatDistanceFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Unified Priority Alert Card pinned directly underneath the top-right Driving Session bar.
 *
 * Replaces stacked HOTSPOT AHEAD, POLICE, and ROAD HAZARD cards with a single compact container
 * strictly capped at [MAX_CARD_HEIGHT_DP] (84dp):
 * - Top row: Colored category pill (`RADAR`, `POLICE`, `HAZARD`, `HOTSPOT`) + optional radar
 *   direction / `CONFIRMED` pill + top-right `+N MORE` overflow badge when additional threats
 *   are simultaneously active.
 * - Middle line: Primary distance/frequency header (e.g., `"Police • 1.4 mi"`, `"Ka 34.702 GHz"`).
 * - Bottom line: Deduplicated directional/source context (e.g., `"Same Direction • Confirmed by Waze"`).
 * - Active radar lock also renders a slim 6dp 8-segment inline signal strip inside the 84dp budget.
 */
class TopRightAlertHudView(context: Context) : LinearLayout(context) {

    companion object {
        const val MAX_CARD_HEIGHT_DP: Float = 84f
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val badgeView: TextView
    private val ioHitBadgeView: TextView
    private val confirmedThreatBadgeView: TextView
    private val directionPillView: TextView
    private val muteHintView: TextView
    private val moreBadgeView: TextView
    private val titleView: TextView
    private val subtitleView: TextView
    private val signalBarStripView: SignalBarStripView

    private val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }
    private val badgeBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val ioHitBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
        setColor(Color.rgb(185, 28, 28))
        setStroke(dp(1f).coerceAtLeast(1), Color.rgb(251, 191, 36))
    }
    private val confirmedThreatDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
        setColor(Color.rgb(220, 38, 38))
        setStroke(dp(1f).coerceAtLeast(1), Color.rgb(254, 205, 211))
    }
    private val directionPillDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val muteHintDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
        setColor(Color.rgb(185, 28, 28))
    }
    private val moreBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }

    private var lastIsNight: Boolean? = null
    private var lastCategory: ActiveThreatCategory = ActiveThreatCategory.HAZARD
    private var lastIsCritical: Boolean = false
    private var lastIsSilent: Boolean = false
    private var lastIsRadar: Boolean = false
    private var lastIsCorrelatedThreat: Boolean = false
    private var lastIsGhostTail: Boolean = false
    private var lastIsInstantOnHit: Boolean = false
    private var lastGhostRemainingSec: Int = 0
    private var lastMutedSeconds: Int = 0
    private var isCompactLowDpiMode: Boolean = false

    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val maxCardHeightPx: Int get() = dp(MAX_CARD_HEIGHT_DP)
    val badgeText: String get() = badgeView.text.toString()
    val ioHitBadgeText: String get() = ioHitBadgeView.text.toString()
    val isShowingIoHitBadge: Boolean get() = ioHitBadgeView.visibility == View.VISIBLE
    val isShowingGhostTail: Boolean get() = lastIsGhostTail
    val isShowingDashedGhostBorder: Boolean get() = lastIsGhostTail
    val moreBadgeText: String get() = moreBadgeView.text.toString()
    val isShowingMoreBadge: Boolean get() = moreBadgeView.visibility == View.VISIBLE
    val confirmedThreatBadgeText: String get() = confirmedThreatBadgeView.text.toString()
    val isShowingConfirmedThreat: Boolean get() = lastIsCorrelatedThreat && confirmedThreatBadgeView.visibility == View.VISIBLE
    val titleText: String get() = titleView.text.toString()
    val subtitleText: String get() = subtitleView.text.toString()
    val directionText: String get() = directionPillView.text.toString()
    val muteHintText: String get() = muteHintView.text.toString()
    val isShowingSilent: Boolean get() = lastIsSilent
    val isExpandedRadarLayout: Boolean get() = lastIsRadar
    val renderedSignalBars: Int get() = signalBarStripView.activeBars

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        if (enabled) {
            setPadding(
                dp(AutoHudTextFit.COMPACT_CARD_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_VERTICAL_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_PADDING_DP),
                dp(AutoHudTextFit.COMPACT_CARD_VERTICAL_PADDING_DP)
            )
            minimumWidth = dp(200f)
        } else {
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            minimumWidth = dp(236f)
        }
        AutoHudTextFit.applyScaledSingleLineText(badgeView, 11f, isCompactLowDpi = enabled)
        AutoHudTextFit.applyScaledSingleLineText(ioHitBadgeView, 10.5f, isCompactLowDpi = enabled)
        AutoHudTextFit.applyScaledSingleLineText(directionPillView, 10.5f, isCompactLowDpi = enabled)
        AutoHudTextFit.applyScaledSingleLineText(confirmedThreatBadgeView, 10.5f, isCompactLowDpi = enabled)
        AutoHudTextFit.applyScaledSingleLineText(muteHintView, 10.5f, isCompactLowDpi = enabled)
        AutoHudTextFit.applyScaledSingleLineText(moreBadgeView, 10.5f, isCompactLowDpi = enabled)
        AutoHudTextFit.applyScaledSingleLineText(titleView, 15.5f, isCompactLowDpi = enabled)
        AutoHudTextFit.applyScaledSingleLineText(subtitleView, 12f, isCompactLowDpi = enabled)
        requestLayout()
    }

    init {
        orientation = VERTICAL
        setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        elevation = dp(8f).toFloat()
        minimumWidth = dp(236f)
        clipToPadding = false

        val topTagRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        badgeView = TextView(context).apply {
            text = "HAZARD"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.06f
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
            background = badgeBackgroundDrawable
            maxLines = 1
        }

        ioHitBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            letterSpacing = 0.04f
            includeFontPadding = false
            setTextColor(Color.rgb(254, 243, 199))
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = ioHitBadgeDrawable
            maxLines = 1
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        directionPillView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.04f
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = directionPillDrawable
            maxLines = 1
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        confirmedThreatBadgeView = TextView(context).apply {
            text = "CONFIRMED"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.06f
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = confirmedThreatDrawable
            maxLines = 1
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        val spacer = View(context).apply {
            layoutParams = LayoutParams(0, 1, 1f)
        }

        muteHintView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.04f
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = muteHintDrawable
            maxLines = 1
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6f)
            }
        }

        moreBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.04f
            includeFontPadding = false
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = moreBadgeDrawable
            maxLines = 1
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        topTagRow.addView(badgeView)
        topTagRow.addView(ioHitBadgeView)
        topTagRow.addView(directionPillView)
        topTagRow.addView(confirmedThreatBadgeView)
        topTagRow.addView(spacer)
        topTagRow.addView(muteHintView)
        topTagRow.addView(moreBadgeView)

        titleView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3f)
            }
        }

        subtitleView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        signalBarStripView = SignalBarStripView(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(6f)
            ).apply {
                topMargin = dp(4f)
            }
        }

        background = cardBackgroundDrawable
        addView(topTagRow)
        addView(titleView)
        addView(subtitleView)
        addView(signalBarStripView)

        applyStyling(
            isNight = true,
            category = ActiveThreatCategory.HAZARD,
            isCritical = false,
            isSilent = false,
            isRadar = false
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxHeightPx = dp(MAX_CARD_HEIGHT_DP)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)
        val cappedHeightSpec = when (heightMode) {
            MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(minOf(heightSize, maxHeightPx), MeasureSpec.EXACTLY)
            MeasureSpec.AT_MOST -> MeasureSpec.makeMeasureSpec(minOf(heightSize, maxHeightPx), MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
        }
        super.onMeasure(widthMeasureSpec, cappedHeightSpec)
        if (measuredHeight > maxHeightPx) {
            setMeasuredDimension(measuredWidth, maxHeightPx)
        }
    }

    /**
     * Primary binding API driven directly by the single [ActiveThreatUiState] source of truth.
     */
    fun updateThreat(
        state: ActiveThreatUiState,
        isNight: Boolean,
        driverMode: DriverMode = DriverMode.ENTHUSIAST
    ) {
        val primary = state.primaryThreat ?: return
        lastMutedSeconds = primary.mutedRemainingSeconds.coerceAtLeast(0)

        val effectiveBadgeLabel = if (primary.isGhostTail) "IO HIT" else primary.badgeLabel
        if (badgeView.text != effectiveBadgeLabel) {
            badgeView.text = effectiveBadgeLabel
        }

        val ioBadgeLabel = when {
            primary.isGhostTail -> "IO • ${primary.ghostTailRemainingSec.coerceIn(1, 6)}s"
            primary.isInstantOnHit && primary.isRadar -> "IO HIT"
            else -> ""
        }
        if (ioBadgeLabel.isNotEmpty()) {
            if (ioHitBadgeView.text != ioBadgeLabel) ioHitBadgeView.text = ioBadgeLabel
            if (ioHitBadgeView.visibility != View.VISIBLE) ioHitBadgeView.visibility = View.VISIBLE
        } else {
            if (ioHitBadgeView.text.isNotEmpty()) ioHitBadgeView.text = ""
            if (ioHitBadgeView.visibility != View.GONE) ioHitBadgeView.visibility = View.GONE
        }

        if (lastMutedSeconds > 0) {
            val mutedLabel = "MUTED ${lastMutedSeconds}s"
            if (muteHintView.text != mutedLabel) muteHintView.text = mutedLabel
            if (muteHintView.visibility != View.VISIBLE) muteHintView.visibility = View.VISIBLE
        } else {
            if (muteHintView.text.isNotEmpty()) muteHintView.text = ""
            if (muteHintView.visibility != View.GONE) muteHintView.visibility = View.GONE
        }

        val extraCount = state.additionalThreatsCount.coerceAtLeast(0)
        if (extraCount > 0) {
            val moreLabel = "+$extraCount MORE"
            if (moreBadgeView.text != moreLabel) moreBadgeView.text = moreLabel
            if (moreBadgeView.visibility != View.VISIBLE) moreBadgeView.visibility = View.VISIBLE
        } else {
            if (moreBadgeView.text.isNotEmpty()) moreBadgeView.text = ""
            if (moreBadgeView.visibility != View.GONE) moreBadgeView.visibility = View.GONE
        }

        if (primary.isRadar) {
            val dirText = when (primary.radarDirection) {
                RadarDirection.FRONT -> "▲ FRONT"
                RadarDirection.REAR -> "▼ REAR"
                RadarDirection.SIDE -> "◀▶ SIDE"
                else -> ""
            }
            if (dirText.isNotBlank()) {
                if (directionPillView.text != dirText) directionPillView.text = dirText
                if (directionPillView.visibility != View.VISIBLE) directionPillView.visibility = View.VISIBLE
            } else if (directionPillView.visibility != View.GONE) {
                directionPillView.visibility = View.GONE
            }

            signalBarStripView.updateBars(
                bars = primary.radarSignalBars,
                maxBars = primary.radarMaxBars.coerceAtLeast(1),
                isCritical = primary.isCritical || primary.isGhostTail,
                isSilent = if (primary.isGhostTail) false else primary.isSilent,
                isNight = isNight
            )
            val showBars = primary.radarSignalBars > 0 || primary.radarBand != null
            signalBarStripView.visibility = if (showBars) View.VISIBLE else View.GONE
        } else {
            if (directionPillView.visibility != View.GONE) directionPillView.visibility = View.GONE
            if (signalBarStripView.visibility != View.GONE) signalBarStripView.visibility = View.GONE
        }

        val formattedHeader = DriverModeSilo.formatThreatHeaderForMode(driverMode, primary)
        val formattedSubtitle = DriverModeSilo.formatThreatSubtitleForMode(driverMode, primary)
        if (titleView.text != formattedHeader) {
            titleView.text = formattedHeader
        }
        if (subtitleView.text != formattedSubtitle) {
            subtitleView.text = formattedSubtitle
        }

        lastIsCorrelatedThreat = primary.isCorrelatedThreat
        confirmedThreatBadgeView.visibility = if (primary.isCorrelatedThreat) View.VISIBLE else View.GONE

        contentDescription = buildString {
            append(effectiveBadgeLabel)
            if (ioBadgeLabel.isNotEmpty()) {
                append(", ")
                append(ioBadgeLabel)
            }
            append(", ")
            append(formattedHeader)
            append(", ")
            append(formattedSubtitle)
            if (extraCount > 0) {
                append(", plus ")
                append(extraCount)
                append(" more")
            }
        }

        applyStyling(
            isNight = isNight,
            category = primary.category,
            isCritical = primary.isCritical || primary.isCorrelatedThreat || primary.isGhostTail,
            isSilent = if (primary.isGhostTail) false else (primary.isSilent || lastMutedSeconds > 0),
            isRadar = primary.isRadar,
            isGhostTail = primary.isGhostTail,
            isInstantOnHit = primary.isInstantOnHit,
            ghostRemainingSec = primary.ghostTailRemainingSec
        )
    }

    /**
     * Backwards-compatible binding API for legacy [ThreatBanner] callers.
     */
    fun updateBanner(
        banner: ThreatBanner,
        isNight: Boolean,
        mutedRemainingSeconds: Int = 0,
        driverMode: DriverMode = DriverMode.ENTHUSIAST
    ) {
        val category = when {
            banner.isRadar -> ActiveThreatCategory.RADAR
            banner.isSabreAlert && (
                banner.sabreAlertType == SabreAlertType.POLICE ||
                    banner.sabreAlertType == SabreAlertType.SPEED_TRAP ||
                    banner.sabreAlertType == SabreAlertType.CAMERA
                ) -> ActiveThreatCategory.POLICE
            else -> ActiveThreatCategory.HAZARD
        }
        val primaryHeader = if (banner.isRadar) {
            when {
                banner.radarBand == RadarBand.LASER -> "LASER DETECTED"
                banner.radarFrequencyGhz != null && banner.radarFrequencyGhz > 0.0 -> {
                    val bandPrefix = banner.radarBand?.displayName?.uppercase(Locale.US) ?: "RADAR"
                    "$bandPrefix ${String.format(Locale.US, "%.3f GHz", banner.radarFrequencyGhz)}"
                }
                else -> banner.title
            }
        } else {
            val hasUnit = banner.title.contains(" ft") || banner.title.contains(" mi")
            if (banner.isSabreAlert && banner.distanceFeet != null && !hasUnit) {
                "${banner.title} • ${ThreatDistanceFormatter.formatDistanceFeet(banner.distanceFeet)}"
            } else {
                banner.title
            }
        }
        val subtitle = if (banner.isRadar) {
            buildList {
                if (!banner.radarGunFamily.isNullOrBlank()) add(banner.radarGunFamily)
                if (banner.radarSignalBars > 0) add("Signal ${banner.radarSignalBars}/${banner.radarMaxBars}")
            }.joinToString(" • ").ifBlank { banner.subtitle }
        } else {
            banner.subtitle
        }

        val synthItem = com.example.state.ActiveThreatItem(
            id = banner.id,
            category = category,
            badgeLabel = category.badgeLabel,
            shortLabel = banner.title,
            primaryHeader = primaryHeader,
            contextSubtitle = subtitle,
            source = if (banner.isRadar) com.example.state.ActiveThreatSource.UNIDEN_R8 else com.example.state.ActiveThreatSource.WAZE,
            distanceFeet = banner.distanceFeet,
            formattedDistance = banner.distanceFeet?.let { ThreatDistanceFormatter.formatDistanceFeet(it) },
            isRadar = banner.isRadar,
            isSabreAlert = banner.isSabreAlert,
            isSilent = banner.isSilent,
            isCritical = banner.isCritical,
            isCorrelatedThreat = banner.isCorrelatedThreat,
            sabreAlertType = banner.sabreAlertType,
            radarBand = banner.radarBand,
            radarFrequencyGhz = banner.radarFrequencyGhz,
            radarSignalBars = banner.radarSignalBars,
            radarMaxBars = banner.radarMaxBars,
            radarDirection = banner.radarDirection,
            radarGunFamily = banner.radarGunFamily,
            mutedRemainingSeconds = mutedRemainingSeconds,
            isInstantOnHit = banner.isInstantOnHit,
            isGhostTail = banner.isGhostTail,
            ghostTailRemainingSec = banner.ghostTailRemainingSec
        )
        updateThreat(
            state = ActiveThreatUiState(
                primaryThreat = synthItem,
                rankedThreats = listOf(synthItem),
                additionalThreatsCount = banner.queuedAlertsCount.coerceAtLeast(0),
                hasActiveRadarLock = banner.isRadar
            ),
            isNight = isNight,
            driverMode = driverMode
        )
    }

    fun refreshTheme(isNight: Boolean) {
        if (lastIsNight == isNight) return
        applyStyling(
            isNight = isNight,
            category = lastCategory,
            isCritical = lastIsCritical,
            isSilent = lastIsSilent,
            isRadar = lastIsRadar,
            isGhostTail = lastIsGhostTail,
            isInstantOnHit = lastIsInstantOnHit,
            ghostRemainingSec = lastGhostRemainingSec
        )
    }

    private fun applyStyling(
        isNight: Boolean,
        category: ActiveThreatCategory,
        isCritical: Boolean,
        isSilent: Boolean,
        isRadar: Boolean,
        isGhostTail: Boolean = false,
        isInstantOnHit: Boolean = false,
        ghostRemainingSec: Int = 0
    ) {
        if (lastIsNight == isNight &&
            lastCategory == category &&
            lastIsCritical == isCritical &&
            lastIsSilent == isSilent &&
            lastIsRadar == isRadar &&
            lastIsGhostTail == isGhostTail &&
            lastIsInstantOnHit == isInstantOnHit &&
            lastGhostRemainingSec == ghostRemainingSec
        ) {
            return
        }
        lastIsNight = isNight
        lastCategory = category
        lastIsCritical = isCritical
        lastIsSilent = isSilent
        lastIsRadar = isRadar
        lastIsGhostTail = isGhostTail
        lastIsInstantOnHit = isInstantOnHit
        lastGhostRemainingSec = ghostRemainingSec

        val pulseAmberPhase = isGhostTail && (ghostRemainingSec % 2 == 1)

        val badgeColor = when {
            isGhostTail -> if (pulseAmberPhase) Color.rgb(217, 119, 6) else Color.rgb(220, 38, 38)
            category == ActiveThreatCategory.RADAR -> if (isSilent) Color.rgb(71, 85, 105) else Color.rgb(220, 38, 38)
            category == ActiveThreatCategory.POLICE -> if (isSilent) Color.rgb(71, 85, 105) else Color.rgb(220, 38, 38)
            category == ActiveThreatCategory.HAZARD -> if (isSilent) Color.rgb(71, 85, 105) else Color.rgb(217, 119, 6)
            else -> Color.rgb(180, 83, 9)
        }

        val borderColor = when {
            isGhostTail -> if (pulseAmberPhase) Color.rgb(245, 158, 11) else Color.rgb(239, 68, 68)
            isSilent && category != ActiveThreatCategory.HOTSPOT ->
                if (isNight) Color.rgb(100, 116, 139) else Color.rgb(71, 85, 105)
            category == ActiveThreatCategory.RADAR || category == ActiveThreatCategory.POLICE || isCritical ->
                Color.rgb(239, 68, 68)
            category == ActiveThreatCategory.HAZARD || category == ActiveThreatCategory.HOTSPOT ->
                Color.rgb(245, 158, 11)
            else -> if (isNight) Color.rgb(56, 189, 248) else Color.rgb(3, 105, 161)
        }

        if (isNight) {
            val bg = when {
                isGhostTail -> Color.argb(244, 42, 16, 14)
                isRadar && isCritical && !isSilent -> Color.argb(244, 34, 10, 16)
                else -> Color.argb(242, 11, 17, 30)
            }
            cardBackgroundDrawable.setColor(bg)
            moreBadgeDrawable.setColor(Color.rgb(30, 41, 59))
            moreBadgeDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(71, 85, 105))
            moreBadgeView.setTextColor(Color.rgb(226, 232, 240))
        } else {
            val bg = if (isGhostTail) Color.argb(250, 255, 247, 237) else Color.argb(248, 248, 250, 252)
            cardBackgroundDrawable.setColor(bg)
            moreBadgeDrawable.setColor(Color.rgb(226, 232, 240))
            moreBadgeDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(100, 116, 139))
            moreBadgeView.setTextColor(Color.rgb(15, 23, 42))
        }

        val strokeDp = when {
            isGhostTail -> 2.2f
            isRadar && isCritical && !isSilent -> 2.2f
            isCritical && !isSilent -> 1.8f
            else -> 1.3f
        }
        if (isGhostTail) {
            // Pulsed dashed crimson-amber border for the 6-second IO Ghost Tail visual hold
            cardBackgroundDrawable.setStroke(
                dp(strokeDp).coerceAtLeast(2),
                borderColor,
                dp(7f).toFloat(),
                dp(4f).toFloat()
            )
            ioHitBadgeDrawable.setColor(if (pulseAmberPhase) Color.rgb(180, 83, 9) else Color.rgb(185, 28, 28))
            ioHitBadgeDrawable.setStroke(
                dp(1f).coerceAtLeast(1),
                if (pulseAmberPhase) Color.rgb(254, 202, 202) else Color.rgb(251, 191, 36)
            )
        } else {
            cardBackgroundDrawable.setStroke(dp(strokeDp).coerceAtLeast(1), borderColor)
            ioHitBadgeDrawable.setColor(Color.rgb(185, 28, 28))
            ioHitBadgeDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(251, 191, 36))
        }

        badgeBackgroundDrawable.setColor(badgeColor)
        directionPillDrawable.setColor(
            if (isNight) Color.rgb(30, 41, 59) else Color.rgb(15, 23, 42)
        )

        titleView.setTextColor(if (isNight) Color.WHITE else Color.rgb(15, 23, 42))
        subtitleView.setTextColor(
            when {
                isGhostTail && isNight -> Color.rgb(254, 215, 170)
                isGhostTail -> Color.rgb(154, 52, 18)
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
            val gap = 3.5f * density
            val totalGap = gap * (count - 1)
            val segWidth = ((width - totalGap) / count).coerceAtLeast(4f)
            val corner = 2.5f * density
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
                    else -> Color.rgb(16, 185, 129)
                }
                canvas.drawRoundRect(rect, corner, corner, fillPaint)
            }
        }
    }
}
