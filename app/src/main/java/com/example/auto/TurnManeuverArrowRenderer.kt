package com.example.auto

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.widget.LinearLayout
import android.widget.TextView
import com.example.service.AddressDisplayFormatter
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import java.util.Locale

/**
 * Custom Canvas vector renderer for primary/secondary turn maneuver arrows, multi-lane
 * guidance strips, remaining-leg progress bars, and Tri-State route shield / exit badge
 * normalization and styling for [TurnManeuverHudView].
 */
internal object TurnManeuverArrowRenderer {

    private val MANEUVER_PREFIX_REGEX = Regex(
        """^(?:continue|stay|keep|follow|proceed|head\s+(?:north|south|east|west|northeast|northwest|southeast|southwest)|turn\s+(?:slight\s+|sharp\s+)?(?:left|right)|bear\s+(?:left|right)|merge|take\s+exit\s+\S+)\s+(?:on|onto|toward|towards|via)\s+""",
        RegexOption.IGNORE_CASE
    )
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
    private val DEFAULT_STRAIGHT_DIRECTIONS = listOf(LaneDirection.STRAIGHT)

    // Pre-allocated lazy scratch drawing primitives for zero per-frame onDraw allocations and pure-JVM safety
    private val scratchBgPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    }
    private val scratchDividerPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    }
    private val scratchArrowPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }
    private val scratchHeadPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    }
    private val scratchTrackPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    }
    private val scratchFillPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    }
    private val scratchStrokePaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }
    private val scratchPath by lazy(LazyThreadSafetyMode.NONE) { Path() }
    private val scratchHeadPath by lazy(LazyThreadSafetyMode.NONE) { Path() }
    private val scratchRect by lazy(LazyThreadSafetyMode.NONE) { RectF() }
    private val scratchMatrix by lazy(LazyThreadSafetyMode.NONE) { Matrix() }

    // Cached shader/urgency state so gradients are only rebuilt when dimensions or urgency state change
    private var cachedShaderWidthPx: Int = -1
    private var cachedShaderHeightPx: Int = -1
    private var cachedShaderColorArgb: Int = 0
    private var cachedShader: Shader? = null

    /**
     * Normalizes road strings so identical or redundant primary/current road labels
     * (e.g. "I-287 E • Cross Westchester Expy E" repeated on two consecutive lines)
     * are detected reliably regardless of punctuation, bullets, maneuver prefixes, or casing.
     */
    fun normalizeRoadKey(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val normalizedTriState = AddressDisplayFormatter.normalizeTriStateRoadName(raw)
        val stripped = normalizedTriState.trim().replace(MANEUVER_PREFIX_REGEX, "")
        return stripped
            .lowercase(Locale.US)
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
    }

    /**
     * Deduplicates repeated compound road segments separated by bullets/slashes
     * (e.g., "I-287 E • I-287 E" -> "I-287 E") and normalizes verbose Tri-State strings.
     */
    fun deduplicateRoadDisplay(raw: String?): String {
        val trimmed = AddressDisplayFormatter.normalizeTriStateRoadName(raw).trim()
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
            val clean = AddressDisplayFormatter.normalizeTriStateRoadName(part).trim()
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
        if (s.length >= 4 && p.contains(s)) return true
        if (p.length >= 4 && s.contains(p)) return true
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

    /**
     * Applies non-crushing Tri-State route shield / highway exit badge sizing and text.
     */
    fun bindExitShieldBadge(
        exitBadgeView: TextView,
        rawExitNumber: String?,
        isRecalculating: Boolean,
        compactTopBarMode: Boolean,
        isCompactLowDpiMode: Boolean,
        density: Float,
        topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE
    ) {
        val nextExitNumber = if (!isRecalculating) {
            rawExitNumber?.trim()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        if (nextExitNumber != null) {
            val badgeText = "EXIT ${nextExitNumber.uppercase(Locale.US)}"
            if (exitBadgeView.text != badgeText) exitBadgeView.text = badgeText
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = exitBadgeView,
                badgeText = badgeText,
                baseSp = if (compactTopBarMode) 11f else 12.5f,
                isCompactLowDpi = isCompactLowDpiMode,
                density = density,
                minBadgeDp = if (compactTopBarMode) 52f else 56f,
                topHudFontScale = topHudFontScale
            )
            if (exitBadgeView.visibility != android.view.View.VISIBLE) {
                exitBadgeView.visibility = android.view.View.VISIBLE
            }
        } else {
            if (exitBadgeView.text.isNotEmpty()) exitBadgeView.text = ""
            if (exitBadgeView.visibility != android.view.View.GONE) {
                exitBadgeView.visibility = android.view.View.GONE
            }
        }
    }

    /**
     * Applies compact/low-DPI and Top HUD Text Size typography, padding, arrow dimensions, and
     * Tri-State shield sizing to [host].
     */
    fun applyDensityTypographyAndPadding(host: TurnManeuverHudView) {
        val compact = host.compactTopBarMode
        val lowDpi = host.isCompactLowDpiMode
        val fontScale = host.topHudFontScale
        val multiLaneTight = host.isMultiLaneTightPaddingActive
        if (compact) {
            if (lowDpi) {
                val hPad = if (multiLaneTight) 4.5f else 5.5f
                host.setPadding(host.dp(hPad), host.dp(4f), host.dp(hPad), host.dp(4f))
            } else {
                val hPad = if (multiLaneTight) 6f else 7.5f
                host.setPadding(host.dp(hPad), host.dp(4.5f), host.dp(hPad), host.dp(4.5f))
            }
            (host.arrowColumn.layoutParams as? LinearLayout.LayoutParams)?.marginEnd =
                host.dp(
                    when {
                        lowDpi && multiLaneTight -> 3.5f
                        lowDpi -> 4.5f
                        multiLaneTight -> 4.5f
                        else -> 6f
                    }
                )
            val scaledArrowDp = (if (lowDpi) 34f else 36f) * (1f + (fontScale - 1f) * 0.25f)
            (host.arrowView.layoutParams as? LinearLayout.LayoutParams)?.apply {
                width = host.dp(scaledArrowDp)
                height = host.dp(scaledArrowDp)
            }
            (host.laneGuidanceStripView.layoutParams as? LinearLayout.LayoutParams)?.apply {
                height = host.dp(21.5f)
                topMargin = host.dp(2.5f)
                bottomMargin = host.dp(2f)
            }
            AutoHudTextFit.applyScaledSingleLineText(host.distanceView, 17.5f, lowDpi, topHudFontScale = fontScale)
            host.distanceView.ellipsize = null
            host.exitBadgeView.setPadding(host.dp(5f), host.dp(1.5f), host.dp(5f), host.dp(1.5f))
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = host.exitBadgeView,
                badgeText = host.exitBadgeView.text.toString().ifBlank { "EXIT 8E" },
                baseSp = 11f,
                isCompactLowDpi = lowDpi,
                density = host.density,
                minBadgeDp = 50f,
                topHudFontScale = fontScale
            )
            AutoHudTextFit.applyScaledSingleLineText(host.actionView, 10.5f, lowDpi, topHudFontScale = fontScale)
            host.actionView.ellipsize = null
            host.actionView.setPadding(host.dp(4.5f), host.dp(1.5f), host.dp(4.5f), host.dp(1.5f))
            (host.etaDividerView.layoutParams as? LinearLayout.LayoutParams)?.apply {
                height = host.dp(26f)
                val divMargin = if (multiLaneTight) 3.5f else 4.5f
                marginStart = host.dp(divMargin)
                marginEnd = host.dp(divMargin)
            }
            host.etaContainer.minimumWidth = host.dp(TurnManeuverHudView.ETA_COLUMN_COMPACT_MIN_WIDTH_DP)
            host.etaContainer.setPadding(
                host.dp(if (lowDpi || multiLaneTight) 4.5f else 5.5f),
                host.dp(2.5f),
                host.dp(if (lowDpi || multiLaneTight) 4.5f else 5.5f),
                host.dp(2.5f)
            )
            AutoHudTextFit.applyScaledSingleLineText(host.etaView, 15f, lowDpi, topHudFontScale = fontScale)
            host.etaView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(host.etaRemainingDistanceView, 10.5f, lowDpi, topHudFontScale = fontScale)
            host.etaRemainingDistanceView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(host.roadView, 13.5f, lowDpi, topHudFontScale = fontScale)
            (host.directionProgressBar.layoutParams as? LinearLayout.LayoutParams)?.apply {
                height = host.dp(3.5f)
                topMargin = 0
                marginStart = host.dp(3f)
                marginEnd = 0
            }
            (host.footerRow.layoutParams as? LinearLayout.LayoutParams)?.topMargin = host.dp(3f)
            (host.footerLeftColumn.layoutParams as? LinearLayout.LayoutParams)?.marginEnd =
                host.dp(TurnManeuverHudView.END_TRIP_PROGRESS_CLEARANCE_DP)
            (host.currentRoadNameView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = host.dp(2f)
            host.currentRoadNameView.setPadding(host.dp(7f), host.dp(2f), host.dp(7f), host.dp(2f))
            AutoHudTextFit.applyScaledSingleLineText(host.currentRoadNameView, 15.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(host.endTripButtonView, 11.5f, lowDpi, topHudFontScale = fontScale)
            host.endTripButtonView.ellipsize = null
            host.endTripButtonView.minHeight = host.dp(48f)
            host.endTripButtonView.minWidth = host.dp(76f)
            host.endTripButtonView.setPadding(
                host.dp(if (lowDpi) 6f else 8f),
                host.dp(4f),
                host.dp(if (lowDpi) 6f else 8f),
                host.dp(4f)
            )

            AutoHudTextFit.applyScaledSingleLineText(host.freeDriveStreetView, 16.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(host.freeDriveHeadingBadgeView, 12f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(host.freeDriveCityStateView, 13f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(host.freeDriveAltitudeWeatherView, 11.5f, lowDpi, topHudFontScale = fontScale)
        } else {
            if (lowDpi) {
                val hPad = if (multiLaneTight) 5f else 6f
                host.setPadding(host.dp(hPad), host.dp(5f), host.dp(hPad), host.dp(5f))
            } else if (multiLaneTight) {
                host.setPadding(host.dp(10f), host.dp(10f), host.dp(10f), host.dp(10f))
            } else {
                host.setPadding(host.dp(13f), host.dp(10f), host.dp(14f), host.dp(10f))
            }
            (host.arrowColumn.layoutParams as? LinearLayout.LayoutParams)?.marginEnd =
                host.dp(
                    when {
                        lowDpi && multiLaneTight -> 5f
                        lowDpi -> 6f
                        multiLaneTight -> 7f
                        else -> 10f
                    }
                )
            (host.arrowView.layoutParams as? LinearLayout.LayoutParams)?.apply {
                width = host.dp(50f)
                height = host.dp(50f)
            }
            (host.laneGuidanceStripView.layoutParams as? LinearLayout.LayoutParams)?.apply {
                height = host.dp(28.5f)
                topMargin = host.dp(2.5f)
                bottomMargin = host.dp(4f)
            }
            AutoHudTextFit.applyScaledSingleLineText(host.distanceView, 22f, lowDpi, topHudFontScale = fontScale)
            host.distanceView.ellipsize = null
            host.exitBadgeView.setPadding(host.dp(7f), host.dp(2.5f), host.dp(7f), host.dp(2.5f))
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = host.exitBadgeView,
                badgeText = host.exitBadgeView.text.toString().ifBlank { "EXIT 8E" },
                baseSp = 12.5f,
                isCompactLowDpi = lowDpi,
                density = host.density,
                minBadgeDp = 56f,
                topHudFontScale = fontScale
            )
            AutoHudTextFit.applyScaledSingleLineText(host.actionView, 11f, lowDpi, topHudFontScale = fontScale)
            host.actionView.ellipsize = null
            host.actionView.setPadding(
                host.dp(if (lowDpi) 5f else 6f),
                host.dp(2.5f),
                host.dp(if (lowDpi) 5f else 6f),
                host.dp(2.5f)
            )
            (host.etaDividerView.layoutParams as? LinearLayout.LayoutParams)?.apply {
                height = host.dp(40f)
                val divMargin = when {
                    lowDpi && multiLaneTight -> 4f
                    lowDpi -> 5f
                    multiLaneTight -> 5f
                    else -> 8f
                }
                marginStart = host.dp(divMargin)
                marginEnd = host.dp(divMargin)
            }
            host.etaContainer.minimumWidth = host.dp(TurnManeuverHudView.ETA_COLUMN_MIN_WIDTH_DP)
            host.etaContainer.setPadding(
                host.dp(if (lowDpi || multiLaneTight) 6f else 9f),
                host.dp(4f),
                host.dp(if (lowDpi || multiLaneTight) 6f else 9f),
                host.dp(4f)
            )
            AutoHudTextFit.applyScaledSingleLineText(host.etaView, 19.5f, lowDpi, topHudFontScale = fontScale)
            host.etaView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(host.etaRemainingDistanceView, 12.5f, lowDpi, topHudFontScale = fontScale)
            host.etaRemainingDistanceView.ellipsize = null
            AutoHudTextFit.applyScaledSingleLineText(host.roadView, 15f, lowDpi, topHudFontScale = fontScale)
            (host.directionProgressBar.layoutParams as? LinearLayout.LayoutParams)?.apply {
                height = host.dp(4f)
                topMargin = 0
                marginStart = host.dp(4f)
                marginEnd = 0
            }
            (host.footerRow.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
                host.dp(if (lowDpi) 4f else 6f)
            (host.footerLeftColumn.layoutParams as? LinearLayout.LayoutParams)?.marginEnd =
                host.dp(if (lowDpi) TurnManeuverHudView.END_TRIP_PROGRESS_CLEARANCE_DP else 10f)
            (host.currentRoadNameView.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
                host.dp(if (lowDpi) 3f else 5f)
            host.currentRoadNameView.setPadding(host.dp(7f), host.dp(2f), host.dp(7f), host.dp(2f))
            AutoHudTextFit.applyScaledSingleLineText(host.currentRoadNameView, 18.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(host.endTripButtonView, 13f, lowDpi, topHudFontScale = fontScale)
            host.endTripButtonView.ellipsize = null
            host.endTripButtonView.minHeight = host.dp(48f)
            host.endTripButtonView.minWidth = host.dp(88f)
            host.endTripButtonView.setPadding(
                host.dp(if (lowDpi) 8f else 12f),
                host.dp(6f),
                host.dp(if (lowDpi) 8f else 12f),
                host.dp(6f)
            )

            AutoHudTextFit.applyScaledSingleLineText(host.freeDriveStreetView, 18.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(host.freeDriveHeadingBadgeView, 13f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(host.freeDriveCityStateView, 14f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(host.freeDriveAltitudeWeatherView, 12.5f, lowDpi, topHudFontScale = fontScale)
        }
        host.requestLayout()
    }

    /**
     * Applies Day/Night, Bandit Mode (gloss-black #09090B + 2.5dp metallic gold #D4AF37 border),
     * close-approach urgency, exit shield, and arrow colors to [host].
     */
    fun applyTurnCardStyling(
        host: TurnManeuverHudView,
        isNight: Boolean,
        imminent: Boolean,
        recalculating: Boolean,
        forceRefresh: Boolean = false
    ) {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        val effectiveNight = isNight || isBandit
        if (!forceRefresh &&
            host.lastIsNight == isNight &&
            host.lastIsBanditMode == isBandit &&
            host.lastIsImminent == imminent &&
            host.lastRecalculating == recalculating
        ) {
            return
        }
        host.lastIsNight = isNight
        host.lastIsBanditMode = isBandit
        host.lastIsImminent = imminent
        host.lastRecalculating = recalculating

        val banditGold = Color.rgb(212, 175, 55)     // #D4AF37
        val banditGlossBlack = Color.argb(244, 9, 9, 11) // #09090B

        val accentBorder = when {
            recalculating || imminent -> TurnManeuverHudView.CLOSE_APPROACH_AMBER_ARGB // #F59E0B
            isBandit -> banditGold                                                     // #D4AF37
            isNight -> TurnManeuverHudView.NORMAL_TURN_CYAN_ARGB                       // #00E5FF
            else -> Color.rgb(3, 105, 161)
        }

        when {
            isBandit -> host.cardBackgroundDrawable.setColor(banditGlossBlack)
            isNight -> host.cardBackgroundDrawable.setColor(Color.argb(238, 11, 17, 30))
            else -> host.cardBackgroundDrawable.setColor(Color.argb(246, 248, 250, 252))
        }
        val strokeDp = when {
            isBandit -> 2.5f
            imminent || recalculating -> 2.2f
            else -> 1.4f
        }
        host.cardBackgroundDrawable.setStroke(
            host.dp(strokeDp).coerceAtLeast(1),
            accentBorder
        )

        val badgeColor = when {
            recalculating || imminent -> Color.rgb(194, 94, 0)
            isBandit -> Color.rgb(66, 52, 14)
            isNight -> Color.rgb(3, 105, 161)
            else -> Color.rgb(15, 23, 42)
        }
        host.exitBadgeDrawable.setColor(if (effectiveNight) Color.rgb(4, 120, 87) else Color.rgb(6, 95, 70))
        host.exitBadgeDrawable.setStroke(host.dp(1.2f).coerceAtLeast(1), Color.rgb(167, 243, 208))
        host.actionBadgeDrawable.setColor(badgeColor)
        if (isBandit && !(recalculating || imminent)) {
            host.actionBadgeDrawable.setStroke(host.dp(1f).coerceAtLeast(1), banditGold)
            host.actionView.setTextColor(banditGold)
        } else {
            host.actionBadgeDrawable.setStroke(0, Color.TRANSPARENT)
            host.actionView.setTextColor(Color.WHITE)
        }
        host.etaBadgeDrawable.setColor(
            when {
                isBandit -> Color.argb(230, 20, 20, 23)
                isNight -> Color.argb(215, 18, 32, 50)
                else -> Color.rgb(226, 238, 235)
            }
        )
        host.etaBadgeDrawable.setStroke(
            host.dp(1f).coerceAtLeast(1),
            when {
                isBandit -> Color.argb(175, 212, 175, 55)
                isNight -> Color.argb(120, 110, 231, 183)
                else -> Color.argb(120, 4, 120, 87)
            }
        )
        host.etaDividerView.setBackgroundColor(
            when {
                isBandit -> Color.argb(120, 212, 175, 55)
                isNight -> Color.argb(85, 148, 163, 184)
                else -> Color.argb(95, 100, 116, 139)
            }
        )
        host.etaView.setTextColor(
            when {
                isBandit -> banditGold
                isNight -> Color.rgb(110, 231, 183)
                else -> Color.rgb(4, 120, 87)
            }
        )
        host.etaRemainingDistanceView.setTextColor(
            when {
                isBandit -> Color.rgb(229, 216, 176)
                isNight -> Color.rgb(203, 213, 225)
                else -> Color.rgb(51, 65, 85)
            }
        )

        host.distanceView.setTextColor(
            when {
                imminent && effectiveNight -> TurnManeuverHudView.CLOSE_APPROACH_AMBER_ARGB
                imminent && !effectiveNight -> Color.rgb(180, 83, 9)
                isBandit -> banditGold
                isNight -> Color.WHITE
                else -> Color.rgb(15, 23, 42)
            }
        )
        host.roadView.setTextColor(
            when {
                isBandit -> Color.rgb(229, 216, 176)
                isNight -> Color.rgb(203, 213, 225)
                else -> Color.rgb(51, 65, 85)
            }
        )
        host.currentRoadNameView.setTextColor(if (effectiveNight) Color.WHITE else Color.rgb(15, 23, 42))
        host.nowTravelingView.setTextColor(
            when {
                isBandit -> banditGold
                isNight -> Color.rgb(125, 211, 252)
                else -> Color.rgb(3, 105, 161)
            }
        )

        // Free-Drive Status Card colors
        host.freeDriveStreetView.setTextColor(if (effectiveNight) Color.WHITE else Color.rgb(15, 23, 42))
        host.freeDriveCityStateView.setTextColor(
            when {
                isBandit -> Color.rgb(229, 216, 176)
                isNight -> Color.rgb(148, 163, 184)
                else -> Color.rgb(71, 85, 105)
            }
        )
        host.freeDriveAltitudeWeatherView.setTextColor(
            when {
                isBandit -> banditGold
                isNight -> Color.rgb(125, 211, 252)
                else -> Color.rgb(3, 105, 161)
            }
        )
        host.freeDriveHeadingBadgeDrawable.setColor(
            when {
                isBandit -> Color.rgb(43, 34, 10)
                isNight -> Color.rgb(18, 33, 54)
                else -> Color.rgb(224, 242, 254)
            }
        )
        host.freeDriveHeadingBadgeDrawable.setStroke(
            host.dp(1.2f).coerceAtLeast(1),
            when {
                isBandit -> banditGold
                isNight -> TurnManeuverHudView.NORMAL_TURN_CYAN_ARGB
                else -> Color.rgb(2, 132, 199)
            }
        )
        host.freeDriveHeadingBadgeView.setTextColor(
            when {
                isBandit -> banditGold
                isNight -> TurnManeuverHudView.NORMAL_TURN_CYAN_ARGB
                else -> Color.rgb(3, 105, 161)
            }
        )

        // Tactical safety invariant: always keep END TRIP red regardless of Bandit Mode
        if (effectiveNight) {
            host.endTripButtonDrawable.setColor(Color.argb(232, 153, 27, 27))
            host.endTripButtonDrawable.setStroke(
                host.dp(1.4f).coerceAtLeast(1),
                Color.rgb(248, 113, 113)
            )
            host.endTripButtonView.setTextColor(Color.WHITE)
        } else {
            host.endTripButtonDrawable.setColor(Color.rgb(185, 28, 28))
            host.endTripButtonDrawable.setStroke(
                host.dp(1.4f).coerceAtLeast(1),
                Color.rgb(127, 29, 29)
            )
            host.endTripButtonView.setTextColor(Color.WHITE)
        }

        // Shift enlarged primary turn arrow from cyan (#00E5FF) / gold (#D4AF37) to high-urgency amber-orange (#F59E0B)
        // inside close-approach threshold (<= 500 ft surface / <= 0.25 mi highway).
        val arrowTint = when {
            recalculating || imminent -> TurnManeuverHudView.CLOSE_APPROACH_AMBER_ARGB // #F59E0B
            isBandit -> banditGold                                                     // #D4AF37
            else -> TurnManeuverHudView.NORMAL_TURN_CYAN_ARGB                          // #00E5FF
        }
        val arrowBg = when {
            recalculating || imminent -> if (effectiveNight) Color.rgb(48, 28, 8) else Color.rgb(36, 22, 8)
            isBandit -> Color.rgb(20, 20, 23)
            isNight -> Color.rgb(22, 33, 52)
            else -> Color.rgb(15, 23, 42)
        }
        host.arrowView.setColors(arrowColor = arrowTint, bgColor = arrowBg)
        host.directionProgressBar.updateProgress(
            progress = host.directionProgressBar.progress,
            imminent = imminent || recalculating,
            isNight = effectiveNight
        )
    }

    /**
     * Draws the multi-lane choice arrow strip directly above the main turn arrow.
     */
    fun drawLaneGuidanceStrip(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        lanes: List<LaneGuidanceOption>,
        isNight: Boolean,
        imminent: Boolean,
        bgPaint: Paint = scratchBgPaint,
        dividerPaint: Paint = scratchDividerPaint,
        arrowPaint: Paint = scratchArrowPaint,
        headPaint: Paint = scratchHeadPaint,
        path: Path = scratchPath,
        headPath: Path = scratchHeadPath
    ) {
        if (lanes.isEmpty()) return
        val w = widthPx.toFloat().coerceAtLeast(1f)
        val h = heightPx.toFloat().coerceAtLeast(1f)
        val padH = (if (lanes.size >= 4) 3f else 4f) * density
        val cornerRadius = 7f * density

        bgPaint.color = if (isNight) Color.argb(215, 18, 29, 48) else Color.argb(235, 226, 232, 240)
        scratchRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(scratchRect, cornerRadius, cornerRadius, bgPaint)

        val slotW = (w - padH * 2f) / lanes.size
        dividerPaint.color = if (isNight) Color.argb(80, 148, 163, 184) else Color.argb(95, 100, 116, 139)

        val activeColor = when {
            imminent -> TurnManeuverHudView.CLOSE_APPROACH_AMBER_ARGB
            isNight -> TurnManeuverHudView.NORMAL_TURN_CYAN_ARGB
            else -> Color.rgb(3, 105, 161)
        }
        val dimColor = if (isNight) Color.argb(185, 186, 200, 220) else Color.argb(180, 71, 85, 105)

        for (idx in 0 until lanes.size) {
            val lane = lanes[idx]
            val left = padH + idx * slotW
            if (idx > 0) {
                canvas.drawLine(left, h * 0.24f, left, h * 0.80f, dividerPaint)
            }
            val cx = left + slotW * 0.5f
            val recommended = lane.isRecommended
            val chosenColor = if (recommended) activeColor else dimColor
            arrowPaint.strokeWidth = (if (recommended) 2.2f else 1.75f) * density

            val dirsToDraw = if (lane.directions.isEmpty()) DEFAULT_STRAIGHT_DIRECTIONS else lane.directions
            for (dirIdx in 0 until dirsToDraw.size) {
                val dir = dirsToDraw[dirIdx]
                arrowPaint.color = chosenColor
                headPaint.color = chosenColor
                drawMiniLaneArrow(canvas, cx, h, slotW, density, dir, arrowPaint, headPaint, path, headPath)
            }
        }
    }

    private fun drawMiniLaneArrow(
        canvas: Canvas,
        cx: Float,
        h: Float,
        slotW: Float,
        density: Float,
        dir: LaneDirection,
        arrowPaint: Paint,
        headPaint: Paint,
        path: Path,
        headPath: Path
    ) {
        val topPadPx = (2.5f * density).coerceAtMost(h * 0.16f)
        val usableH = (h - topPadPx).coerceAtLeast(1f)
        val baseY = topPadPx + usableH * 0.81f
        val midY = topPadPx + usableH * 0.49f
        val topY = topPadPx + usableH * 0.24f
        val dx = (slotW * 0.30f).coerceAtLeast(3.5f * density)
        val headSize = 3.8f * density

        path.rewind()
        when (dir) {
            LaneDirection.LEFT, LaneDirection.SHARP_LEFT -> {
                path.moveTo(cx, baseY)
                path.lineTo(cx, midY)
                path.lineTo(cx - dx, midY)
                canvas.drawPath(path, arrowPaint)
                drawArrowHead(canvas, cx - dx - 1f, midY, -1f, 0f, headSize, 0.72f, headPaint, headPath)
            }
            LaneDirection.SLIGHT_LEFT -> {
                path.moveTo(cx, baseY)
                path.lineTo(cx, midY + 1f)
                path.lineTo(cx - dx * 0.85f, topY + 1f)
                canvas.drawPath(path, arrowPaint)
                drawArrowHead(canvas, cx - dx * 0.9f, topY, -0.707f, -0.707f, headSize, 0.72f, headPaint, headPath)
            }
            LaneDirection.RIGHT, LaneDirection.SHARP_RIGHT -> {
                path.moveTo(cx, baseY)
                path.lineTo(cx, midY)
                path.lineTo(cx + dx, midY)
                canvas.drawPath(path, arrowPaint)
                drawArrowHead(canvas, cx + dx + 1f, midY, 1f, 0f, headSize, 0.72f, headPaint, headPath)
            }
            LaneDirection.SLIGHT_RIGHT -> {
                path.moveTo(cx, baseY)
                path.lineTo(cx, midY + 1f)
                path.lineTo(cx + dx * 0.85f, topY + 1f)
                canvas.drawPath(path, arrowPaint)
                drawArrowHead(canvas, cx + dx * 0.9f, topY, 0.707f, -0.707f, headSize, 0.72f, headPaint, headPath)
            }
            LaneDirection.LEFT_U_TURN -> {
                path.moveTo(cx + dx * 0.45f, baseY)
                path.lineTo(cx + dx * 0.45f, topY + 2f)
                path.lineTo(cx - dx * 0.45f, topY + 2f)
                path.lineTo(cx - dx * 0.45f, midY + 2f)
                canvas.drawPath(path, arrowPaint)
                drawArrowHead(canvas, cx - dx * 0.45f, midY + 4f, 0f, 1f, headSize * 0.9f, 0.72f, headPaint, headPath)
            }
            LaneDirection.RIGHT_U_TURN -> {
                path.moveTo(cx - dx * 0.45f, baseY)
                path.lineTo(cx - dx * 0.45f, topY + 2f)
                path.lineTo(cx + dx * 0.45f, topY + 2f)
                path.lineTo(cx + dx * 0.45f, midY + 2f)
                canvas.drawPath(path, arrowPaint)
                drawArrowHead(canvas, cx + dx * 0.45f, midY + 4f, 0f, 1f, headSize * 0.9f, 0.72f, headPaint, headPath)
            }
            LaneDirection.STRAIGHT -> {
                path.moveTo(cx, baseY)
                path.lineTo(cx, topY + 2f)
                canvas.drawPath(path, arrowPaint)
                drawArrowHead(canvas, cx, topY, 0f, -1f, headSize, 0.72f, headPaint, headPath)
            }
        }
    }

    /**
     * Draws the horizontal leg-progress bar shrinking proportionally toward the maneuver.
     */
    fun drawDirectionProgressBar(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        progress: Float,
        isNight: Boolean,
        fillColorArgb: Int,
        trackPaint: Paint = scratchTrackPaint,
        fillPaint: Paint = scratchFillPaint
    ) {
        val w = widthPx.toFloat().coerceAtLeast(1f)
        val h = heightPx.toFloat().coerceAtLeast(1f)
        val radius = h * 0.5f
        trackPaint.color = if (isNight) Color.rgb(51, 65, 85) else Color.rgb(203, 213, 225) // #334155 track
        scratchRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(scratchRect, radius, radius, trackPaint)
        if (cachedShaderWidthPx != widthPx || cachedShaderHeightPx != heightPx || cachedShaderColorArgb != fillColorArgb) {
            cachedShaderWidthPx = widthPx
            cachedShaderHeightPx = heightPx
            cachedShaderColorArgb = fillColorArgb
            cachedShader = null
            scratchMatrix.reset()
        }
        fillPaint.shader = cachedShader
        fillPaint.color = fillColorArgb
        if (progress > 0f) {
            val fillWidth = (w * progress).coerceIn(minOf(h, w * progress), w)
            scratchRect.set(0f, 0f, fillWidth, h)
            canvas.drawRoundRect(scratchRect, radius, radius, fillPaint)
        }
    }

    /**
     * Draws the primary or secondary directional maneuver vector arrow inside its rounded container.
     */
    fun drawManeuverArrow(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        direction: ManeuverDirection,
        arrowColor: Int,
        bgColor: Int,
        bgPaint: Paint = scratchBgPaint,
        strokePaint: Paint = scratchStrokePaint,
        headPaint: Paint = scratchHeadPaint,
        strokePath: Path = scratchPath,
        headPath: Path = scratchHeadPath
    ) {
        val w = widthPx.toFloat().coerceAtLeast(1f)
        val h = heightPx.toFloat().coerceAtLeast(1f)
        val r = minOf(w, h) * 0.24f

        bgPaint.color = bgColor
        scratchRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(scratchRect, r, r, bgPaint)

        strokePaint.color = arrowColor
        strokePaint.strokeWidth = minOf(w, h) * 0.11f
        headPaint.color = arrowColor

        val cx = w * 0.5f
        val cy = h * 0.5f
        strokePath.rewind()

        when (direction) {
            ManeuverDirection.LEFT, ManeuverDirection.SHARP_LEFT -> {
                strokePath.moveTo(cx + w * 0.12f, h * 0.80f)
                strokePath.lineTo(cx + w * 0.12f, cy - h * 0.04f)
                strokePath.lineTo(w * 0.28f, cy - h * 0.04f)
                canvas.drawPath(strokePath, strokePaint)
                drawArrowHead(canvas, w * 0.22f, cy - h * 0.04f, -1f, 0f, w * 0.17f, 0.68f, headPaint, headPath)
            }
            ManeuverDirection.RIGHT, ManeuverDirection.SHARP_RIGHT -> {
                strokePath.moveTo(cx - w * 0.12f, h * 0.80f)
                strokePath.lineTo(cx - w * 0.12f, cy - h * 0.04f)
                strokePath.lineTo(w * 0.72f, cy - h * 0.04f)
                canvas.drawPath(strokePath, strokePaint)
                drawArrowHead(canvas, w * 0.78f, cy - h * 0.04f, 1f, 0f, w * 0.17f, 0.68f, headPaint, headPath)
            }
            ManeuverDirection.SLIGHT_LEFT, ManeuverDirection.RAMP_LEFT,
            ManeuverDirection.FORK_LEFT, ManeuverDirection.MERGE_LEFT -> {
                strokePath.moveTo(cx + w * 0.12f, h * 0.80f)
                strokePath.lineTo(cx + w * 0.12f, cy + h * 0.08f)
                strokePath.lineTo(w * 0.30f, h * 0.28f)
                canvas.drawPath(strokePath, strokePaint)
                drawArrowHead(canvas, w * 0.24f, h * 0.22f, -0.707f, -0.707f, w * 0.17f, 0.68f, headPaint, headPath)
            }
            ManeuverDirection.SLIGHT_RIGHT, ManeuverDirection.RAMP_RIGHT,
            ManeuverDirection.FORK_RIGHT, ManeuverDirection.MERGE_RIGHT -> {
                strokePath.moveTo(cx - w * 0.12f, h * 0.80f)
                strokePath.lineTo(cx - w * 0.12f, cy + h * 0.08f)
                strokePath.lineTo(w * 0.70f, h * 0.28f)
                canvas.drawPath(strokePath, strokePaint)
                drawArrowHead(canvas, w * 0.76f, h * 0.22f, 0.707f, -0.707f, w * 0.17f, 0.68f, headPaint, headPath)
            }
            ManeuverDirection.MERGE -> {
                strokePath.moveTo(w * 0.28f, h * 0.80f)
                strokePath.lineTo(cx, cy)
                strokePath.moveTo(w * 0.72f, h * 0.80f)
                strokePath.lineTo(cx, cy)
                strokePath.lineTo(cx, h * 0.28f)
                canvas.drawPath(strokePath, strokePaint)
                drawArrowHead(canvas, cx, h * 0.20f, 0f, -1f, w * 0.17f, 0.68f, headPaint, headPath)
            }
            ManeuverDirection.U_TURN -> {
                strokePath.moveTo(cx + w * 0.18f, h * 0.80f)
                strokePath.lineTo(cx + w * 0.18f, h * 0.36f)
                strokePath.cubicTo(
                    cx + w * 0.18f, h * 0.16f,
                    cx - w * 0.18f, h * 0.16f,
                    cx - w * 0.18f, h * 0.36f
                )
                strokePath.lineTo(cx - w * 0.18f, h * 0.66f)
                canvas.drawPath(strokePath, strokePaint)
                drawArrowHead(canvas, cx - w * 0.18f, h * 0.74f, 0f, 1f, w * 0.16f, 0.68f, headPaint, headPath)
            }
            ManeuverDirection.ROUNDABOUT -> {
                canvas.drawCircle(cx, cy + h * 0.05f, minOf(w, h) * 0.22f, strokePaint)
                canvas.drawLine(cx, cy - h * 0.17f, cx, h * 0.22f, strokePaint)
                drawArrowHead(canvas, cx, h * 0.16f, 0f, -1f, w * 0.15f, 0.68f, headPaint, headPath)
            }
            ManeuverDirection.ARRIVE -> {
                canvas.drawCircle(cx, cy - h * 0.06f, minOf(w, h) * 0.18f, strokePaint)
                canvas.drawCircle(cx, cy - h * 0.06f, minOf(w, h) * 0.07f, headPaint)
                canvas.drawLine(cx, cy + h * 0.12f, cx, h * 0.80f, strokePaint)
            }
            ManeuverDirection.DEPART, ManeuverDirection.STRAIGHT -> {
                strokePath.moveTo(cx, h * 0.80f)
                strokePath.lineTo(cx, h * 0.28f)
                canvas.drawPath(strokePath, strokePaint)
                drawArrowHead(canvas, cx, h * 0.20f, 0f, -1f, w * 0.17f, 0.68f, headPaint, headPath)
            }
        }
    }

    private fun drawArrowHead(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        dirX: Float,
        dirY: Float,
        size: Float,
        wingRatio: Float,
        headPaint: Paint,
        headPath: Path
    ) {
        val baseX = tipX - dirX * size
        val baseY = tipY - dirY * size
        val perpX = -dirY * (size * wingRatio)
        val perpY = dirX * (size * wingRatio)
        headPath.rewind()
        headPath.moveTo(tipX, tipY)
        headPath.lineTo(baseX + perpX, baseY + perpY)
        headPath.lineTo(baseX - perpX, baseY - perpY)
        headPath.close()
        canvas.drawPath(headPath, headPaint)
    }
}
