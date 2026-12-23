package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatUiState
import com.example.state.AdapterType
import com.example.state.Bogey
import com.example.state.BogeyTelemetryStatus
import com.example.state.DetectorCapabilities
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.LaserJammerState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.ThreatDistanceFormatter
import com.example.state.TrackedBogey
import com.example.uniden.UnidenPacketParser
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Redesigned Right-Side Multi-Bogey Radar Alert Card anchored directly below `DrivingSessionPanelView`
 * (`SESSION`) and constrained strictly to `right <= actionRail.left - 8.dp`.
 *
 * Strict behavioral invariants:
 * - **Hidden When Clear or Disconnected:** Visibility is strictly [View.GONE] whenever no detector is
 *   connected (`NO R8`) OR `activeBogeys.isEmpty()` so zero map space is consumed during clear driving.
 * - **Single Alert Home (Radar Only):** Never renders Waze Police or Road Hazard alerts (those live
 *   exclusively on the top-left below `THEN` via [TopLeftWazeHazardHudView]).
 * - **Left V1 Arrow Cluster + Circular Bogey Counter:** Illuminates all active bogey directions
 *   simultaneously when [supportsArrows] is `true`, paired with a circular numeric count badge whenever
 *   `activeBogeys.size > 1`. When [supportsArrows] is `false` (e.g., R4 omni), omits the arrows cleanly
 *   with zero blank padding gap while retaining the multi-bogey count badge when `> 1`.
 * - **Right Primary Threat + Stacked R8 Multi-Bogey Rows:** Highest-priority threat
 *   (`Laser > Ka > K > MRCD > Gatso > X`) shows bold Band + exact GHz above a full-width segmented bar meter,
 *   with up to 2 secondary bogey rows underneath (Band + GHz, mini arrow if [supportsArrows], mini bar
 *   meter) plus a `+N MORE` pill whenever `> 3` bogeys are simultaneously active.
 */
open class TopRightAlertHudView(context: Context) : LinearLayout(context) {

    companion object {
        const val MAX_CARD_WIDTH_DP: Float = 224f
        const val COMPACT_MAX_CARD_WIDTH_DP: Float = 204f
        const val MAX_CARD_HEIGHT_DP: Float = 84f
        const val MAX_SECONDARY_BOGEY_ROWS: Int = 2
        const val DEFAULT_DETECTOR_SHORT_NAME: String = "R8"
        const val CONFIRMED_BADGE_FULL_LABEL: String = "CONFIRMED"
        const val CONFIRMED_BADGE_COMPACT_LABEL: String = "CONF"
        const val CONFIRMED_BADGE_ICON_LABEL: String = "✓"
        const val RLC_CORROBORATED_BADGE_LABEL: String = "RLC"
        const val MAX_GHOST_TAIL_SECONDS: Int = 10
        const val JAMMER_STATUS_JAMMING: String = "JAMMING"
        const val JAMMER_STATUS_DISARMED: String = "DISARMED"
        const val JAMMER_STATUS_RECEIVE_ONLY_FULL: String = "RECEIVE ONLY"
        const val JAMMER_STATUS_RECEIVE_ONLY_COMPACT: String = "RCV ONLY"
        const val JAMMER_ACTION_DISARM: String = "DISARM"
        const val JAMMER_ACTION_MUTE: String = "MUTE"
        const val JAMMER_ACTION_UNMUTE: String = "UNMUTE"
        const val MUTE_BADGE_SHORT_LABEL: String = "MUTE"
        const val MUTE_BADGE_ICON_LABEL: String = "🔇"

        /**
         * Returns `true` strictly for Uniden detector profiles (R4/R4W/R8/R8W/R9/R9W) and `false`
         * for Valentine One V1 Gen2 (`shortName == "V1"` / `modelName` containing `"Valentine"` or
         * `"V1"`) or generic non-Uniden profiles so Uniden laser suppression never affects V1 Gen2.
         */
        fun isUnidenDetectorCapabilities(capabilities: DetectorCapabilities): Boolean {
            if (capabilities.adapterType == AdapterType.V1_GEN2) return false
            val normShort = capabilities.shortName.trim().uppercase(Locale.US)
            val normModel = capabilities.modelName.trim().uppercase(Locale.US)
            if (normShort == "V1" || normShort.startsWith("V1 ") ||
                normModel.contains("VALENTINE") || normModel.contains("V1")
            ) {
                return false
            }
            if (capabilities.adapterType == AdapterType.UNIDEN) return true
            return normModel.contains("UNIDEN") ||
                normShort == "R1" || normShort == "R3" ||
                normShort == "R4" || normShort == "R4W" ||
                normShort == "R7" ||
                normShort == "R8" || normShort == "R8W" ||
                normShort == "R9" || normShort == "R9W"
        }

        /**
         * Returns `true` when directional arrows and fixed signal-bar meters must be omitted for
         * [band] on the active detector (strictly Uniden `LASER`; never V1 Gen2 or radar bands).
         */
        fun shouldSuppressUnidenLaserMeterAndArrows(
            capabilities: DetectorCapabilities,
            band: RadarBand
        ): Boolean = band == RadarBand.LASER && isUnidenDetectorCapabilities(capabilities)

        /**
         * Pure-JVM predicate returning `true` strictly for [RadarBand.MRCD] or [RadarBand.GATSO]
         * primary radar threats when [corroboratedRlcPillActive] is `true`.
         */
        fun shouldShowCorroboratedRlcBadge(
            primaryBand: RadarBand?,
            corroboratedRlcPillActive: Boolean
        ): Boolean = corroboratedRlcPillActive &&
            (primaryBand == RadarBand.MRCD || primaryBand == RadarBand.GATSO)

        /**
         * Normalizes LIDAR Gun ID display text for compact 720p Android Auto cards:
         * resolves numeric IDs via [UnidenPacketParser.resolveLaserGunDisplayName] (`1` -> `"LTI 20/20"`,
         * `2` -> `"Stalker"`), collapses any DragonEye variant to `"DragonEye"`, and falls back cleanly
         * to `"LIDAR #<id>"`.
         */
        fun normalizeLaserGunDisplayLabel(
            laserGunName: String?,
            laserGunIdCode: Int? = null
        ): String {
            val trimmed = laserGunName?.trim().orEmpty()
            if (trimmed.isNotEmpty()) {
                val numeric = trimmed.toIntOrNull()
                if (numeric == null || numeric > 0) {
                    val resolvedFromName = UnidenPacketParser.resolveLaserGunDisplayName(trimmed)
                    if (!resolvedFromName.isNullOrBlank()) {
                        return resolvedFromName
                    }
                    return trimmed
                }
            }
            if (laserGunIdCode != null && laserGunIdCode > 0) {
                val resolvedFromId = UnidenPacketParser.resolveLaserGunDisplayName(laserGunIdCode.toString())
                if (!resolvedFromId.isNullOrBlank()) {
                    return resolvedFromId
                }
                return "LIDAR #$laserGunIdCode"
            }
            return ""
        }

        /**
         * Resolves the jammer status pill text, stepping `"RECEIVE ONLY"` down to `"RCV ONLY"`
         * when horizontal space is tight on compact 720p Android Auto cards.
         */
        fun resolveLaserJammerStatusLabel(
            state: LaserJammerState,
            compact: Boolean = false
        ): String = when (state) {
            LaserJammerState.JAMMING -> JAMMER_STATUS_JAMMING
            LaserJammerState.DISARMED -> JAMMER_STATUS_DISARMED
            LaserJammerState.RECEIVE_ONLY ->
                if (compact) JAMMER_STATUS_RECEIVE_ONLY_COMPACT else JAMMER_STATUS_RECEIVE_ONLY_FULL
            LaserJammerState.NONE -> ""
        }

        /**
         * Resolves the primary laser action label under the strict one-way disarm invariant:
         * - While `JAMMING`: `"DISARM"` (dispatches `BTreqMUTE:4`)
         * - When NOT `JAMMING` (plain laser without jammers, or `DISARMED` / `RECEIVE_ONLY`):
         *   `"UNMUTE"` when muted and `"MUTE"` when live (never Re-Arm / never `BTreqMUTE:3`).
         */
        fun resolveLaserJammerActionLabel(
            laserJammerConnected: Boolean,
            state: LaserJammerState,
            isMuted: Boolean = false,
            hasActiveLaserAlert: Boolean = false
        ): String {
            if (laserJammerConnected && state == LaserJammerState.JAMMING) {
                return JAMMER_ACTION_DISARM
            }
            val showMuteToggle = (laserJammerConnected &&
                (state == LaserJammerState.DISARMED || state == LaserJammerState.RECEIVE_ONLY)) ||
                hasActiveLaserAlert
            if (!showMuteToggle) return ""
            return if (isMuted) JAMMER_ACTION_UNMUTE else JAMMER_ACTION_MUTE
        }

        /**
         * Formats the full `IO HIT • Xs` ghost-tail countdown badge label when both
         * [ghostRemainingSec] and [configuredDurationSec] are positive (`1..10s`).
         * Returns an empty string whenever expired (`<= 0`) or disabled (`configuredDurationSec <= 0`).
         */
        fun formatIoGhostTailFullLabel(
            ghostRemainingSec: Int,
            configuredDurationSec: Int = MAX_GHOST_TAIL_SECONDS
        ): String {
            if (ghostRemainingSec <= 0 || configuredDurationSec <= 0) return ""
            return "IO HIT • ${ghostRemainingSec.coerceIn(1, MAX_GHOST_TAIL_SECONDS)}s"
        }

        /**
         * Formats the compact `IO • Xs` fallback used when horizontal width is tight on ~200 px
         * 720p Android Auto cards so neither double-digit `10s` countdowns nor `CONFIRMED` clip.
         */
        fun formatIoGhostTailCompactLabel(
            ghostRemainingSec: Int,
            configuredDurationSec: Int = MAX_GHOST_TAIL_SECONDS
        ): String {
            if (ghostRemainingSec <= 0 || configuredDurationSec <= 0) return ""
            return "IO • ${ghostRemainingSec.coerceIn(1, MAX_GHOST_TAIL_SECONDS)}s"
        }

        /**
         * Resolves default directional-arrow support from a detector short code:
         * R4/R4W/R3/R1 are omni-directional (`false`); R8, R9, and V1 support directional arrows (`true`).
         */
        fun resolveDefaultSupportsArrows(detectorShortName: String): Boolean {
            val norm = detectorShortName.trim().uppercase(Locale.US)
            return norm != "R4" && norm != "R4W" && norm != "R3" && norm != "R1"
        }

        /**
         * Returns true when [rawReason] contains an explicit radar mute / lockout / quiet-ride
         * suppression keyword (distinguishing suppression reasons from gun-family hints like
         * `"Stalker DSR 2X"` or `"Strong Front"`).
         */
        fun hasExplicitMuteReasonKeyword(rawReason: String?): Boolean {
            val norm = rawReason?.trim()?.uppercase(Locale.US).orEmpty()
            if (norm.isEmpty()) return false
            return norm.contains("MUTE") ||
                norm.contains("LOCKOUT") ||
                norm.contains("LOCKED OUT") ||
                norm.contains("LOW-SPEED") ||
                norm.contains("LOW SPEED") ||
                norm.contains("LOW SPD") ||
                norm.contains("QUIET") ||
                norm.contains("<=") ||
                norm.contains("LIMIT") ||
                norm.contains("GPS LOSS") ||
                norm.contains("GPS DEAD") ||
                norm.contains("DEAD ZONE") ||
                norm.contains("BSM") ||
                norm.contains("FILTERED")
        }

        /**
         * Resolves the explicit single-line `MUTED` badge text for an active muted or locked-out
         * radar card:
         * - Timed mute (`mutedRemainingSeconds > 0`): `"MUTED ${mutedRemainingSeconds}s"`
         * - GPS Lockout / Auto-Mute: `"MUTED · LOCKOUT"`
         * - Low-Speed Quiet: `"MUTED · LOW SPD"`
         * - Quiet `<=` Speed Limit: `"MUTED · <= LIMIT"`
         * - GPS-Loss Mute: `"MUTED · GPS LOSS"`
         * - Manual / Hardware / Instant / Other Mute: `"MUTED"`
         */
        fun resolveExplicitMuteBadgeLabel(
            mutedRemainingSeconds: Int,
            muteReason: String?,
            primaryStatus: BogeyTelemetryStatus = BogeyTelemetryStatus.LIVE_THREAT
        ): String {
            if (mutedRemainingSeconds > 0) {
                return "MUTED ${mutedRemainingSeconds}s"
            }
            val norm = muteReason?.trim()?.uppercase(Locale.US).orEmpty()
            return when {
                norm.contains("GPS LOSS") ||
                    norm.contains("GPS DEAD") ||
                    norm.contains("DEAD ZONE") ||
                    (norm.contains("TUNNEL") && norm.contains("GPS")) ->
                    "MUTED · GPS LOSS"
                norm.contains("LOCKOUT") ||
                    norm.contains("LOCKED OUT") ||
                    norm.contains("AUTO-MUTE ZONE") ||
                    norm.contains("AUTO MUTE ZONE") ->
                    "MUTED · LOCKOUT"
                norm.contains("LOW-SPEED") ||
                    norm.contains("LOW SPEED") ||
                    norm.contains("LOW SPD") ||
                    (norm.contains("QUIET") && norm.contains("<") && !norm.contains("<=")) ->
                    "MUTED · LOW SPD"
                norm.contains("<=") ||
                    norm.contains("LIMIT") ||
                    norm.contains("LIM") ||
                    norm.contains("MARGIN") ->
                    "MUTED · <= LIM"
                primaryStatus == BogeyTelemetryStatus.LOCKED_OUT ->
                    "MUTED · LOCKOUT"
                else -> "MUTED"
            }
        }

        /**
         * Pure progressive step-down chain for the top-right radar `MUTED` badge so narrow ~200 px
         * 720p Android Auto cards never ellipsize `"MUTED"` mid-word into `"MUTE..."`:
         * - Verbose suffixes step down cleanly (`MUTED · <= LIM` -> `MUTED · LIM` -> `MUTED`,
         *   `MUTED · LOCKOUT` -> `MUTED · LOCK` -> `MUTED`, `MUTED · LOW SPD` -> `MUTED · LOW` -> `MUTED`,
         *   `MUTED · GPS LOSS` -> `MUTED · GPS` -> `MUTED`).
         * - Under extreme multi-badge crowding, `"MUTED"` steps cleanly to `"MUTE"` and then `"🔇"`.
         */
        fun resolveMuteBadgeStepDownCandidates(fullLabel: String): List<String> {
            val trimmed = fullLabel.trim()
            if (trimmed.isEmpty()) return emptyList()
            val upper = trimmed.uppercase(Locale.US)
            val candidates = mutableListOf(trimmed)
            when {
                upper.contains("<= LIM") -> {
                    candidates.add("MUTED · LIM")
                    candidates.add("MUTED")
                }
                upper.contains("LOCKOUT") -> {
                    candidates.add("MUTED · LOCK")
                    candidates.add("MUTED")
                }
                upper.contains("LOW SPD") || upper.contains("LOW SPEED") -> {
                    candidates.add("MUTED · LOW")
                    candidates.add("MUTED")
                }
                upper.contains("GPS LOSS") -> {
                    candidates.add("MUTED · GPS")
                    candidates.add("MUTED")
                }
                upper.contains("·") || (upper.startsWith("MUTED ") && upper.endsWith("S")) -> {
                    candidates.add("MUTED")
                }
            }
            candidates.add("MUTED")
            candidates.add(MUTE_BADGE_SHORT_LABEL)
            candidates.add(MUTE_BADGE_ICON_LABEL)
            return candidates.distinct()
        }

        /**
         * Formats the primary header band + frequency title, omitting the trailing `" GHz"` unit
         * when a mute pill or status chip shares the top row so full frequency digits (`MRCD 24.119`)
         * never ellipsize.
         */
        fun formatPrimaryHeaderTitle(
            band: RadarBand,
            frequencyGhz: Double?,
            omitGhzUnit: Boolean
        ): String {
            if (!omitGhzUnit) {
                return RadarBandMeterRenderer.formatBogeyBandAndFrequency(
                    band = band,
                    frequencyGhz = frequencyGhz,
                    isPrimaryHeader = true
                )
            }
            return when {
                band == RadarBand.LASER -> "LASER"
                frequencyGhz != null && frequencyGhz > 0.0 -> {
                    val prefix = when (band) {
                        RadarBand.KA -> "Ka"
                        RadarBand.K -> "K"
                        RadarBand.X -> "X"
                        RadarBand.MRCD -> "MRCD"
                        RadarBand.GATSO -> "GATSO"
                        RadarBand.POP -> "POP"
                        else -> RadarBandMeterRenderer.bandBadgeLabel(band)
                    }
                    "$prefix ${String.format(Locale.US, "%.3f", frequencyGhz)}"
                }
                else -> "${RadarBandMeterRenderer.bandBadgeLabel(band)} BAND"
            }
        }

        /**
         * Resolves the right margin in pixels from the surface right edge using [metrics] so
         * [TopRightAlertHudView] strictly maintains a `>= 8.dp` horizontal gap from
         * [AutoRightActionRailView] when the right rail is visible.
         */
        fun computeRightMarginFromRailPx(
            metrics: AutoViewportMetrics,
            actionRailLeftPx: Int = 0,
            actionRailWidthPx: Int = 0,
            isRailVisible: Boolean = true
        ): Int = metrics.computeRightAlertRightMarginPx(
            actionRailLeftPx = actionRailLeftPx,
            actionRailWidthPx = actionRailWidthPx,
            isRailVisible = isRailVisible
        )
    }

    protected val density: Float = context.resources.displayMetrics.density
    protected fun dp(value: Float): Int = (value * density).roundToInt()

    // Live capability-driven state synchronized from DetectorCapabilities
    var activeCapabilities: DetectorCapabilities = DetectorCapabilities.UNIDEN_R8
        private set
    var supportsArrows: Boolean = activeCapabilities.supportsArrows
    var detectorShortName: String = activeCapabilities.shortName

    fun applyCapabilities(capabilities: DetectorCapabilities) {
        activeCapabilities = capabilities
        supportsArrows = capabilities.supportsArrows
        detectorShortName = capabilities.shortName.ifBlank { DEFAULT_DETECTOR_SHORT_NAME }
    }

    // Strict one-way disarm callback (BTreqMUTE:4 only; physical-detector re-arm only)
    var onDisarmLaserJammer: (() -> Unit)? = null
    var onMuteAlert: (() -> Unit)? = null
    var onUnmuteAlert: (() -> Unit)? = null

    private val radarRootRow: LinearLayout
    private val leftArrowPodColumn: LinearLayout
    private val v1ArrowClusterView: V1ArrowClusterView
    private val bogeyCountBadgeView: TextView
    private val rightThreatColumn: LinearLayout
    private val primaryHeaderRow: LinearLayout
    private val primaryTitleView: TextView
    private val ioHitBadgeView: TextView
    private val confirmedThreatBadgeView: TextView
    private val muteHintView: TextView
    private val moreBadgeView: TextView
    private val primarySignalMeterView: SegmentedRadarMeterView
    private val laserJammerRow: LinearLayout
    private val laserJammerStatusBadgeView: TextView
    private val laserGunLabelView: TextView
    private val laserJammerActionChipView: TextView
    private val secondaryDividerView: View
    private val secondaryBogeyRowViews: List<SecondaryBogeyRowView>
    private val headerMeasurePaint = Paint()

    protected val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14f).toFloat()
    }
    private val bogeyCountBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.rgb(220, 38, 38))
        setStroke(dp(1.2f).coerceAtLeast(1), Color.rgb(254, 202, 202))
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
    private val muteHintDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
        setColor(Color.rgb(185, 28, 28))
    }
    private val moreBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val laserJammerStatusDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val laserJammerActionDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
    }

    protected var compactLowDpiEnabled: Boolean = false
    protected var compactHeightEnabled: Boolean = false
    protected var topHudFontScaleValue: Float = AutoHudTextFit.STANDARD_TEXT_SCALE
    private var lastIsNight: Boolean = true
    private var lastIsCritical: Boolean = false
    private var lastIsSilent: Boolean = false
    private var lastIsGhostTail: Boolean = false
    private var lastIsInstantOnHit: Boolean = false
    private var lastIsCorrelatedThreat: Boolean = false
    private var lastIsCorroboratedRlcBadge: Boolean = false
    private var lastConfirmedBadgeFillColor: Int = Color.rgb(220, 38, 38)
    private var lastConfirmedBadgeStrokeColor: Int = Color.rgb(254, 205, 211)
    private var lastGhostRemainingSec: Int = 0
    private var lastIoBadgeFullLabel: String = ""
    private var lastIoBadgeCompactLabel: String = ""
    private var lastMuteBadgeFullLabel: String = ""
    private var lastMutedSeconds: Int = 0
    private var lastMuteReason: String? = null
    private var lastPrimaryBand: RadarBand = RadarBand.KA
    private var lastPrimaryAlertKey: String = ""
    private var lastBogeys: List<TrackedBogey> = emptyList()
    private var lastIlluminatedDirections: Set<RadarDirection> = emptySet()
    private var lastPrimaryDirection: RadarDirection = RadarDirection.UNKNOWN
    private var lastLaserJammerConnected: Boolean = false
    private var lastLaserJammerState: LaserJammerState = LaserJammerState.NONE
    private var lastLaserGunLabel: String = ""
    private var optimisticDisarmAlertKey: String? = null

    // Public inspection getters for layout/state coordination and Step 7.9.5 / Phase 8 / Step 9.7.3 / Step 9.8.3a verification
    val isCompactLowDpi: Boolean get() = compactLowDpiEnabled
    val isCompactHeightMode: Boolean get() = compactHeightEnabled
    val currentTopHudFontScale: Float get() = topHudFontScaleValue
    protected var viewportMaxWidthOverridePx: Int = 0
    open val maxCardWidthPx: Int
        get() {
            val baseDp = if (compactLowDpiEnabled) COMPACT_MAX_CARD_WIDTH_DP else MAX_CARD_WIDTH_DP
            val mult = AutoHudTextFit.resolveTopBoxWidthMultiplier(topHudFontScaleValue)
            val desiredPx = dp(baseDp * mult)
            return if (viewportMaxWidthOverridePx > 0) minOf(desiredPx, viewportMaxWidthOverridePx) else desiredPx
        }

    fun applyViewportRightClearance(
        metrics: AutoViewportMetrics,
        actionRailLeftPx: Int = 0,
        actionRailWidthPx: Int = 0,
        isRailVisible: Boolean = true,
        containerWidthPx: Int = 0
    ) {
        val nextMaxW = metrics.computeRightAlertMaxWidthPx(
            actionRailLeftPx = actionRailLeftPx,
            actionRailWidthPx = actionRailWidthPx,
            isRailVisible = isRailVisible,
            viewDensity = density,
            containerWidthPx = containerWidthPx
        )
        if (viewportMaxWidthOverridePx != nextMaxW) {
            viewportMaxWidthOverridePx = nextMaxW
            requestLayout()
        }
    }
    val maxCardHeightPx: Int get() = dp(MAX_CARD_HEIGHT_DP)
    open val badgeText: String get() = if (lastIsGhostTail) "IO HIT" else "RADAR"
    val ioHitBadgeText: String get() = ioHitBadgeView.text.toString()
    val isShowingIoHitBadge: Boolean get() = ioHitBadgeView.visibility == View.VISIBLE
    val isShowingGhostTail: Boolean get() = lastIsGhostTail
    val isShowingDashedGhostBorder: Boolean get() = lastIsGhostTail
    open val moreBadgeText: String get() = moreBadgeView.text.toString()
    open val isShowingMoreBadge: Boolean get() = moreBadgeView.visibility == View.VISIBLE
    open val confirmedThreatBadgeText: String get() = confirmedThreatBadgeView.text.toString()
    open val isShowingConfirmedThreat: Boolean
        get() = lastIsCorrelatedThreat && !lastIsCorroboratedRlcBadge && confirmedThreatBadgeView.visibility == View.VISIBLE
    val isShowingCorroboratedRlcBadge: Boolean
        get() = lastIsCorroboratedRlcBadge && confirmedThreatBadgeView.visibility == View.VISIBLE
    val confirmedBadgeFillColor: Int get() = lastConfirmedBadgeFillColor
    val confirmedBadgeStrokeColor: Int get() = lastConfirmedBadgeStrokeColor
    open val titleText: String get() = primaryTitleView.text.toString()
    open val subtitleText: String get() = secondaryBogeyRowViews
        .filter { it.visibility == View.VISIBLE }
        .joinToString(" • ") { it.labelText }
    val directionText: String get() = RadarBandMeterRenderer.compactDirectionArrow(lastPrimaryDirection)
    open val muteHintText: String get() = muteHintView.text.toString()
    open val isShowingMuteHint: Boolean get() = muteHintView.visibility == View.VISIBLE
    val activeMuteReason: String? get() = lastMuteReason
    open val isShowingSilent: Boolean get() = lastIsSilent
    val isExpandedRadarLayout: Boolean get() = lastBogeys.isNotEmpty()
    val renderedSignalBars: Int
        get() = if (primarySignalMeterView.visibility == View.VISIBLE) primarySignalMeterView.activeBars else 0
    val isPrimarySignalMeterVisible: Boolean get() = primarySignalMeterView.visibility == View.VISIBLE
    val isUnidenDetector: Boolean get() = isUnidenDetectorCapabilities(activeCapabilities)
    val displayedBogeyCount: Int get() = lastBogeys.size
    val displayedSecondaryRowCount: Int get() = secondaryBogeyRowViews.count { it.visibility == View.VISIBLE }
    val isArrowPodVisible: Boolean get() = v1ArrowClusterView.visibility == View.VISIBLE && leftArrowPodColumn.visibility == View.VISIBLE
    val isBogeyCountBadgeVisible: Boolean get() = bogeyCountBadgeView.visibility == View.VISIBLE && leftArrowPodColumn.visibility == View.VISIBLE
    val bogeyCountBadgeText: String get() = bogeyCountBadgeView.text.toString()
    val illuminatedDirections: Set<RadarDirection> get() = lastIlluminatedDirections
    val primaryDirection: RadarDirection get() = lastPrimaryDirection
    val primaryThreatLabel: String get() = primaryTitleView.text.toString()
    val secondaryRowLabels: List<String>
        get() = secondaryBogeyRowViews.filter { it.visibility == View.VISIBLE }.map { it.labelText }
    val isLaserJammerConnected: Boolean get() = lastLaserJammerConnected
    val activeLaserJammerState: LaserJammerState get() = resolveDisplayedLaserJammerState()
    val isLaserJammerActivelyJamming: Boolean
        get() = lastLaserJammerConnected && resolveDisplayedLaserJammerState() == LaserJammerState.JAMMING
    val isShowingLaserJammerRow: Boolean get() = laserJammerRow.visibility == View.VISIBLE
    val laserJammerStatusText: String get() = laserJammerStatusBadgeView.text.toString()
    val laserGunLabelText: String get() = laserGunLabelView.text.toString()
    val laserJammerActionText: String get() = laserJammerActionChipView.text.toString()
    val isShowingDisarmAction: Boolean
        get() = laserJammerActionChipView.visibility == View.VISIBLE &&
            laserJammerActionChipView.text.toString() == JAMMER_ACTION_DISARM
    val isShowingMuteActionChip: Boolean
        get() = laserJammerActionChipView.visibility == View.VISIBLE &&
            laserJammerActionChipView.text.toString() == JAMMER_ACTION_MUTE
    val isShowingUnmuteActionChip: Boolean
        get() = laserJammerActionChipView.visibility == View.VISIBLE &&
            laserJammerActionChipView.text.toString() == JAMMER_ACTION_UNMUTE

    private fun resolveDisplayedLaserJammerState(): LaserJammerState {
        if (lastLaserJammerState == LaserJammerState.JAMMING &&
            optimisticDisarmAlertKey != null &&
            optimisticDisarmAlertKey == lastPrimaryAlertKey
        ) {
            return LaserJammerState.DISARMED
        }
        return lastLaserJammerState
    }

    private fun shouldDisplayLaserJammerContext(): Boolean {
        val state = resolveDisplayedLaserJammerState()
        val hasLaserBogey = lastPrimaryBand == RadarBand.LASER ||
            lastBogeys.any { it.band == RadarBand.LASER }
        if (lastLaserJammerConnected && state == LaserJammerState.JAMMING) return true
        return hasLaserBogey
    }

    /**
     * Triggers immediate one-way disarm visual feedback (transitioning the UI toward `DISARMED` +
     * `MUTE`/`UNMUTE`) and invokes [onDisarmLaserJammer] (`BTreqMUTE:4` only). Returns `true` if
     * disarm was dispatched while actively jamming.
     */
    fun triggerOneWayLaserJammerDisarm(): Boolean {
        if (!isLaserJammerActivelyJamming) return false
        optimisticDisarmAlertKey = lastPrimaryAlertKey
        refreshLaserJammerRowContent()
        applyRadarCardStyling(isNight = lastIsNight)
        onDisarmLaserJammer?.invoke()
        return true
    }

    /**
     * Unified tap-anywhere handler for the alert card surface and action chip:
     * - While `JAMMING`: dispatches one-way disarm (`BTreqMUTE:4`).
     * - When muted (any band) and not `JAMMING`: dispatches [onUnmuteAlert] (`BTreqMUTE:0`),
     *   falling back to [onMuteAlert] if no dedicated unmute listener is attached.
     * - Otherwise: invokes [onMuteAlert].
     */
    fun handlePrimaryCardTap(): Boolean {
        if (radarRootRow.visibility != View.VISIBLE) return false
        if (isLaserJammerActivelyJamming) {
            return triggerOneWayLaserJammerDisarm()
        }
        if (lastIsSilent && onUnmuteAlert != null) {
            onUnmuteAlert?.invoke()
            return false
        }
        onMuteAlert?.invoke()
        return false
    }

    init {
        orientation = VERTICAL
        setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        elevation = dp(8f).toFloat()
        clipChildren = true
        clipToPadding = true
        background = cardBackgroundDrawable

        radarRootRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        leftArrowPodColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8f)
            }
        }

        v1ArrowClusterView = V1ArrowClusterView(context).apply {
            layoutParams = LayoutParams(dp(34f), dp(54f))
        }

        bogeyCountBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = bogeyCountBadgeDrawable
            maxLines = 1
            visibility = View.GONE
            layoutParams = LayoutParams(dp(22f), dp(22f)).apply {
                topMargin = dp(4f)
            }
        }

        leftArrowPodColumn.addView(v1ArrowClusterView)
        leftArrowPodColumn.addView(bogeyCountBadgeView)

        rightThreatColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        primaryHeaderRow = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availW = MeasureSpec.getSize(widthMeasureSpec)
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0) {
                    fitPrimaryHeaderRowToWidth(availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        primaryTitleView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            maxLines = 1
            isSingleLine = true
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val headerSpacerView = View(context).apply {
            layoutParams = LayoutParams(0, 1, 1f)
        }

        ioHitBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setTextColor(Color.rgb(254, 243, 199))
            setPadding(dp(4.5f), dp(1.5f), dp(4.5f), dp(1.5f))
            background = ioHitBadgeDrawable
            maxLines = 1
            isSingleLine = true
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(3f)
            }
        }

        confirmedThreatBadgeView = TextView(context).apply {
            text = CONFIRMED_BADGE_FULL_LABEL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(4.5f), dp(1.5f), dp(4.5f), dp(1.5f))
            background = confirmedThreatDrawable
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(3f)
            }
        }

        muteHintView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(4f), dp(1.5f), dp(4f), dp(1.5f))
            background = muteHintDrawable
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(3f)
            }
        }

        moreBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            includeFontPadding = false
            setPadding(dp(4.5f), dp(1.5f), dp(4.5f), dp(1.5f))
            background = moreBadgeDrawable
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(3f)
            }
        }

        primaryHeaderRow.addView(primaryTitleView)
        primaryHeaderRow.addView(headerSpacerView)
        primaryHeaderRow.addView(ioHitBadgeView)
        primaryHeaderRow.addView(confirmedThreatBadgeView)
        primaryHeaderRow.addView(muteHintView)
        primaryHeaderRow.addView(moreBadgeView)

        primarySignalMeterView = SegmentedRadarMeterView(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(8f)
            ).apply {
                topMargin = dp(5f)
            }
        }

        laserJammerRow = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availW = MeasureSpec.getSize(widthMeasureSpec)
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0 && visibility == View.VISIBLE) {
                    fitLaserJammerRowToWidth(availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }

        laserJammerStatusBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(4.5f), dp(1.5f), dp(4.5f), dp(1.5f))
            background = laserJammerStatusDrawable
            maxLines = 1
            isSingleLine = true
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        laserGunLabelView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            layoutParams = LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = dp(4f)
                marginEnd = dp(4f)
            }
        }

        laserJammerActionChipView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = laserJammerActionDrawable
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(3f)
            }
            setOnClickListener {
                handlePrimaryCardTap()
            }
        }

        laserJammerRow.addView(laserJammerStatusBadgeView)
        laserJammerRow.addView(laserGunLabelView)
        laserJammerRow.addView(laserJammerActionChipView)

        secondaryDividerView = View(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1f).coerceAtLeast(1)
            ).apply {
                topMargin = dp(6f)
                bottomMargin = dp(4f)
            }
        }

        secondaryBogeyRowViews = List(MAX_SECONDARY_BOGEY_ROWS) { idx ->
            SecondaryBogeyRowView(context).apply {
                visibility = View.GONE
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = dp(4f)
                }
            }
        }

        rightThreatColumn.addView(primaryHeaderRow)
        rightThreatColumn.addView(primarySignalMeterView)
        rightThreatColumn.addView(laserJammerRow)
        rightThreatColumn.addView(secondaryDividerView)
        secondaryBogeyRowViews.forEach { rightThreatColumn.addView(it) }

        radarRootRow.addView(leftArrowPodColumn)
        radarRootRow.addView(rightThreatColumn)
        addView(radarRootRow)

        setOnClickListener {
            if (radarRootRow.visibility == View.VISIBLE) {
                handlePrimaryCardTap()
            }
        }

        applyRadarDensityAndTypography()
        applyRadarCardStyling(isNight = true)
    }

    protected fun hideRadarRootForSubclass() {
        radarRootRow.visibility = View.GONE
    }

    open fun setCompactLowDpiMode(enabled: Boolean) {
        if (compactLowDpiEnabled == enabled) return
        compactLowDpiEnabled = enabled
        applyRadarDensityAndTypography()
    }

    open fun setCompactHeightMode(enabled: Boolean) {
        if (compactHeightEnabled == enabled) return
        compactHeightEnabled = enabled
        applyRadarDensityAndTypography()
    }

    open fun setTopHudFontScale(scale: Float) {
        val snapped = com.example.state.TopHudFontScale.snap(scale)
        topHudFontScaleValue = snapped
        applyRadarDensityAndTypography()
    }

    private fun applyRadarDensityAndTypography() {
        val enabled = compactLowDpiEnabled
        val tightVertical = compactHeightEnabled || compactLowDpiEnabled
        val fontScale = topHudFontScaleValue
        val hPad = when {
            enabled -> dp(7f)
            compactHeightEnabled -> dp(8f)
            else -> dp(9f)
        }
        val vPad = if (tightVertical) dp(4f) else dp(6f)
        setPadding(hPad, vPad, hPad, vPad)

        (v1ArrowClusterView.layoutParams as? LayoutParams)?.let { lp ->
            lp.width = dp((if (enabled) 28f else 32f) * (1f + (fontScale - 1f) * 0.2f))
            lp.height = dp((if (tightVertical) 42f else 50f) * (1f + (fontScale - 1f) * 0.2f))
            v1ArrowClusterView.layoutParams = lp
        }
        (bogeyCountBadgeView.layoutParams as? LayoutParams)?.let { lp ->
            val badgeDim = dp((if (enabled) 20f else 22f) * (1f + (fontScale - 1f) * 0.45f))
            lp.width = badgeDim
            lp.height = badgeDim
            bogeyCountBadgeView.layoutParams = lp
        }
        (primarySignalMeterView.layoutParams as? LayoutParams)?.let { lp ->
            val nextTop = dp(if (tightVertical) 3.5f else 5f)
            if (lp.topMargin != nextTop) {
                lp.topMargin = nextTop
                primarySignalMeterView.layoutParams = lp
            }
        }
        (laserJammerRow.layoutParams as? LayoutParams)?.let { lp ->
            val nextTop = dp(if (tightVertical) 2.5f else 4f)
            if (lp.topMargin != nextTop) {
                lp.topMargin = nextTop
                laserJammerRow.layoutParams = lp
            }
        }
        (secondaryDividerView.layoutParams as? LayoutParams)?.let { lp ->
            val nextTop = dp(if (tightVertical) 4f else 6f)
            val nextBottom = dp(if (tightVertical) 2.5f else 4f)
            if (lp.topMargin != nextTop || lp.bottomMargin != nextBottom) {
                lp.topMargin = nextTop
                lp.bottomMargin = nextBottom
                secondaryDividerView.layoutParams = lp
            }
        }
        secondaryBogeyRowViews.forEachIndexed { idx, row ->
            if (idx > 0) {
                (row.layoutParams as? LayoutParams)?.let { lp ->
                    val nextTop = dp(if (tightVertical) 2.5f else 4f)
                    if (lp.topMargin != nextTop) {
                        lp.topMargin = nextTop
                        row.layoutParams = lp
                    }
                }
            }
        }
        AutoHudTextFit.applyScaledSingleLineText(primaryTitleView, 15.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        primaryTitleView.ellipsize = null
        AutoHudTextFit.applyScaledSingleLineText(ioHitBadgeView, 9.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        AutoHudTextFit.applyScaledSingleLineText(confirmedThreatBadgeView, 9.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        confirmedThreatBadgeView.ellipsize = null
        AutoHudTextFit.applyScaledSingleLineText(muteHintView, 9f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        muteHintView.ellipsize = null
        AutoHudTextFit.applyScaledSingleLineText(moreBadgeView, 9.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        moreBadgeView.ellipsize = null
        AutoHudTextFit.applyScaledSingleLineText(bogeyCountBadgeView, 11.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        AutoHudTextFit.applyScaledSingleLineText(laserJammerStatusBadgeView, 9.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        AutoHudTextFit.applyScaledSingleLineText(laserGunLabelView, 10.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        AutoHudTextFit.applyScaledSingleLineText(laserJammerActionChipView, 9.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        secondaryBogeyRowViews.forEach { it.applyTypography(enabled, fontScale) }
        requestLayout()
    }

    /**
     * Ensures the primary band + frequency numerals (`primaryTitleView`) and any active mute/status
     * chips fit within [availWidthPx] without ever truncating frequency digits (`MRCD 24.119`),
     * clipping `IO • 10s` or `CONFIRMED` mid-word (`CONFIRME`), or ellipsizing `MUTED` into
     * `MUTE...` on compact ~200 px 720p Android Auto cards.
     *
     * Progression when crowded:
     * 1. Flexible primary frequency & companion badge font scaling while keeping full `IO HIT • Xs`,
     *    `CONFIRMED`, and full mute badge labels (`MUTED · <= LIM`, `MUTED · LOCKOUT`, `MUTED 24s`, `MUTED`).
     * 2. Compact `IO • Xs` fallback + progressive mute suffix step-down (`MUTED · <= LIM` -> `MUTED · LIM` -> `MUTED`,
     *    `MUTED · LOCKOUT` -> `MUTED · LOCK` -> `MUTED`, `MUTED · LOW SPD` -> `MUTED · LOW` -> `MUTED`,
     *    `MUTED · GPS LOSS` -> `MUTED · GPS` -> `MUTED`).
     * 3. Compact `CONF` -> `✓` confirmed-badge fallback under multi-bogey chip load.
     * 4. Protect `MUTED` measured intrinsic width with compact horizontal padding (never `MUTE...`);
     *    if even `MUTED` overflows a crowded row, step cleanly to `MUTE` or `🔇`.
     * 5. Final primary frequency flex guard so right-side chips never clip at card edge.
     */
    private fun fitPrimaryHeaderRowToWidth(availWidthPx: Int) {
        val enabled = compactLowDpiEnabled
        val fontScale = topHudFontScaleValue
        val effectiveScale = AutoHudTextFit.resolveEffectiveTopHudFontScale(
            topHudFontScale = fontScale,
            isCompactLowDpi = enabled
        )
        fun spToPx(baseSp: Float): Float = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            baseSp * effectiveScale,
            resources.displayMetrics
        )

        val baseTitlePx = spToPx(15.5f)
        val baseIoPx = spToPx(9.5f)
        val baseConfirmedPx = spToPx(9.5f)
        val baseMutePx = spToPx(9f)
        val baseMorePx = spToPx(9.5f)
        val defaultIoHPad = dp(4.5f)
        val compactIoHPad = dp(3.5f)
        val defaultConfirmedHPad = dp(4.5f)
        val compactConfirmedHPad = dp(3.5f)
        val rlcCompactConfirmedHPad = dp(3f)
        val iconConfirmedHPad = dp(4f)
        val defaultMuteHPad = dp(4f)
        val compactMuteHPad = dp(3f)
        val iconMuteHPad = dp(3.5f)
        val defaultMoreHPad = dp(4.5f)
        val compactMoreHPad = dp(3f)
        val defaultChipGapPx = dp(3f)
        val compactChipGapPx = dp(2f)
        val badgeVPad = dp(1.5f)
        val isRlcBadge = lastIsCorroboratedRlcBadge

        val fullIoLabel = lastIoBadgeFullLabel.ifEmpty { ioHitBadgeView.text.toString() }
        val compactIoLabel = lastIoBadgeCompactLabel.ifEmpty { fullIoLabel }
        val fullMuteLabel = lastMuteBadgeFullLabel.ifEmpty { muteHintView.text.toString() }
        val muteCandidates = if (fullMuteLabel.isNotEmpty()) {
            resolveMuteBadgeStepDownCandidates(fullMuteLabel)
        } else {
            emptyList()
        }
        val showIo = ioHitBadgeView.visibility == View.VISIBLE && fullIoLabel.isNotEmpty()
        val showConfirmed = confirmedThreatBadgeView.visibility == View.VISIBLE
        val showMute = muteHintView.visibility == View.VISIBLE && fullMuteLabel.isNotEmpty()
        val showMore = moreBadgeView.visibility == View.VISIBLE && moreBadgeView.text.isNotEmpty()

        fun measureTextWidth(view: TextView, text: String, textSizePx: Float): Float {
            if (text.isEmpty()) return 0f
            headerMeasurePaint.set(view.paint)
            headerMeasurePaint.textSize = textSizePx
            return ceil(headerMeasurePaint.measureText(text))
        }

        val titleText = primaryTitleView.text.toString()
        val moreText = moreBadgeView.text.toString()

        var targetTitlePx = baseTitlePx
        var targetIoPx = baseIoPx
        var targetConfirmedPx = baseConfirmedPx
        var targetMutePx = baseMutePx
        var targetMorePx = baseMorePx
        var targetIoLabel = fullIoLabel
        var targetIoHPad = defaultIoHPad
        var targetConfirmedLabel = if (isRlcBadge) RLC_CORROBORATED_BADGE_LABEL else CONFIRMED_BADGE_FULL_LABEL
        var targetConfirmedHPad = defaultConfirmedHPad
        var targetMuteLabel = fullMuteLabel
        var targetMuteHPad = defaultMuteHPad
        var targetMoreHPad = defaultMoreHPad
        var targetChipGapPx = defaultChipGapPx

        fun measureRowNeededPx(): Float {
            var total = measureTextWidth(primaryTitleView, titleText, targetTitlePx) +
                primaryTitleView.paddingLeft + primaryTitleView.paddingRight
            if (showIo) {
                total += measureTextWidth(ioHitBadgeView, targetIoLabel, targetIoPx) +
                    (targetIoHPad * 2) +
                    targetChipGapPx + 2f
            }
            if (showConfirmed) {
                total += measureTextWidth(confirmedThreatBadgeView, targetConfirmedLabel, targetConfirmedPx) +
                    (targetConfirmedHPad * 2) +
                    targetChipGapPx + 2f
            }
            if (showMute) {
                total += measureTextWidth(muteHintView, targetMuteLabel, targetMutePx) +
                    (targetMuteHPad * 2) +
                    targetChipGapPx + 2f
            }
            if (showMore) {
                total += measureTextWidth(moreBadgeView, moreText, targetMorePx) +
                    (targetMoreHPad * 2) +
                    targetChipGapPx + 2f
            }
            return total + dp(2f)
        }

        val hasAnyBadge = showIo || showConfirmed || showMute || showMore
        var needed = measureRowNeededPx()

        if (!hasAnyBadge) {
            if (needed > availWidthPx && needed > 0f) {
                val ratio = (availWidthPx.toFloat() / needed).coerceIn(0.68f, 0.98f)
                targetTitlePx = baseTitlePx * ratio
            }
        } else if (needed > availWidthPx) {
            // Step 1: Flex primary frequency first & gently scale companion chips while keeping full labels
            val firstRatio = (availWidthPx.toFloat() / needed).coerceIn(0.68f, 0.98f)
            targetTitlePx = baseTitlePx * firstRatio.coerceAtLeast(0.70f)
            val badgeRatio = firstRatio.coerceIn(0.82f, 0.98f)
            if (showIo) targetIoPx = baseIoPx * badgeRatio
            if (showConfirmed) targetConfirmedPx = baseConfirmedPx * badgeRatio
            if (showMute) targetMutePx = baseMutePx * badgeRatio
            if (showMore) targetMorePx = baseMorePx * badgeRatio
            needed = measureRowNeededPx()

            // Step 1b: Step `IO HIT • Xs` down to compact `IO • Xs` on narrow ~200 px cards
            if (showIo && compactIoLabel != targetIoLabel && needed > availWidthPx) {
                targetIoLabel = compactIoLabel
                targetIoHPad = compactIoHPad
                needed = measureRowNeededPx()
                if (needed > availWidthPx) {
                    val extraScale = (availWidthPx.toFloat() / needed).coerceIn(0.84f, 0.99f)
                    targetTitlePx = maxOf(baseTitlePx * 0.68f, targetTitlePx * extraScale)
                    needed = measureRowNeededPx()
                }
            }

            // Step 2: Step verbose mute suffixes down cleanly (`<= LIM` -> `LIM` -> `MUTED`,
            // `LOCKOUT` -> `LOCK` -> `MUTED`, `LOW SPD` -> `LOW` -> `MUTED`, `GPS LOSS` -> `GPS` -> `MUTED`)
            if (showMute && needed > availWidthPx) {
                val verboseToMutedCandidates = muteCandidates.filter { candidate ->
                    candidate != targetMuteLabel &&
                        candidate != MUTE_BADGE_SHORT_LABEL &&
                        candidate != MUTE_BADGE_ICON_LABEL
                }
                for (candidate in verboseToMutedCandidates) {
                    if (needed <= availWidthPx) break
                    targetMuteLabel = candidate
                    targetMuteHPad = compactMuteHPad
                    needed = measureRowNeededPx()
                }
                if (needed > availWidthPx && targetMuteHPad != compactMuteHPad) {
                    targetMuteHPad = compactMuteHPad
                    needed = measureRowNeededPx()
                }
                if (needed > availWidthPx) {
                    val extraScale = (availWidthPx.toFloat() / needed).coerceIn(0.84f, 0.99f)
                    targetTitlePx = maxOf(baseTitlePx * 0.66f, targetTitlePx * extraScale)
                    needed = measureRowNeededPx()
                }
            }

            // Step 2b: Compact `CONF` label fallback (or exact non-clipping `RLC` width protection)
            if (showConfirmed && needed > availWidthPx) {
                if (isRlcBadge) {
                    targetConfirmedLabel = RLC_CORROBORATED_BADGE_LABEL
                    targetConfirmedHPad = rlcCompactConfirmedHPad
                    if (showMore) {
                        targetMoreHPad = compactMoreHPad
                        targetMorePx = minOf(targetMorePx, baseMorePx * 0.78f)
                    }
                    targetConfirmedPx = minOf(targetConfirmedPx, baseConfirmedPx * 0.78f)
                    if (showMute) {
                        targetMuteHPad = compactMuteHPad
                        targetMutePx = minOf(targetMutePx, baseMutePx * 0.78f)
                    }
                    targetChipGapPx = compactChipGapPx
                    needed = measureRowNeededPx()
                    if (needed > availWidthPx) {
                        val titleW = measureTextWidth(primaryTitleView, titleText, targetTitlePx) +
                            primaryTitleView.paddingLeft + primaryTitleView.paddingRight
                        val nonTitleW = (needed - titleW).coerceAtLeast(0f)
                        val availForTitle = (availWidthPx - nonTitleW).coerceAtLeast(dp(44f).toFloat())
                        if (titleW > 0f && availForTitle < titleW) {
                            val shrink = (availForTitle / titleW).coerceIn(0.52f, 0.99f)
                            targetTitlePx = maxOf(baseTitlePx * 0.52f, targetTitlePx * shrink)
                            needed = measureRowNeededPx()
                        }
                    }
                } else {
                    targetConfirmedLabel = CONFIRMED_BADGE_COMPACT_LABEL
                    targetConfirmedHPad = compactConfirmedHPad
                    needed = measureRowNeededPx()
                    if (needed > availWidthPx) {
                        val extraScale = (availWidthPx.toFloat() / needed).coerceIn(0.84f, 0.99f)
                        targetTitlePx = maxOf(baseTitlePx * 0.65f, targetTitlePx * extraScale)
                        needed = measureRowNeededPx()
                    }
                }
            }

            // Step 3: Compact checkmark icon-badge fallback under heavy multi-bogey chip load (CONF mode only)
            if (showConfirmed && !isRlcBadge && needed > availWidthPx) {
                targetConfirmedLabel = CONFIRMED_BADGE_ICON_LABEL
                targetConfirmedPx = baseConfirmedPx
                targetConfirmedHPad = iconConfirmedHPad
                needed = measureRowNeededPx()
            }

            // Step 4: Protect `MUTED` measured intrinsic width (never ellipsize to `MUTE...`);
            // if even `MUTED` cannot fit alongside a crowded row, step cleanly to `MUTE` or `🔇`.
            if (showMute && needed > availWidthPx) {
                targetMuteHPad = compactMuteHPad
                targetMutePx = minOf(targetMutePx, baseMutePx * 0.78f)
                if (showMore) {
                    targetMoreHPad = compactMoreHPad
                    targetMorePx = minOf(targetMorePx, baseMorePx * 0.78f)
                }
                targetChipGapPx = compactChipGapPx
                needed = measureRowNeededPx()
                if (needed > availWidthPx) {
                    val minTitleRatio = if (isRlcBadge) 0.50f else 0.62f
                    val minTitleWidthDp = if (isRlcBadge) 42f else 48f
                    val titleW = measureTextWidth(primaryTitleView, titleText, targetTitlePx) +
                        primaryTitleView.paddingLeft + primaryTitleView.paddingRight
                    val nonTitleW = (needed - titleW).coerceAtLeast(0f)
                    val availForTitle = (availWidthPx - nonTitleW).coerceAtLeast(dp(minTitleWidthDp).toFloat())
                    if (titleW > 0f && availForTitle < titleW) {
                        val shrink = (availForTitle / titleW).coerceIn(minTitleRatio, 0.99f)
                        targetTitlePx = maxOf(baseTitlePx * minTitleRatio, targetTitlePx * shrink)
                        needed = measureRowNeededPx()
                    }
                }
                if (needed > availWidthPx && muteCandidates.contains(MUTE_BADGE_SHORT_LABEL)) {
                    targetMuteLabel = MUTE_BADGE_SHORT_LABEL
                    targetMuteHPad = compactMuteHPad
                    needed = measureRowNeededPx()
                }
                if (needed > availWidthPx && muteCandidates.contains(MUTE_BADGE_ICON_LABEL)) {
                    targetMuteLabel = MUTE_BADGE_ICON_LABEL
                    targetMutePx = baseMutePx
                    targetMuteHPad = iconMuteHPad
                    needed = measureRowNeededPx()
                }
            }

            // Step 5: Final primary frequency flex guard so right-side chips never clip at card edge
            if (needed > availWidthPx && needed > 0f) {
                if (showMore && targetMoreHPad != compactMoreHPad) {
                    targetMoreHPad = compactMoreHPad
                    targetChipGapPx = compactChipGapPx
                    needed = measureRowNeededPx()
                }
                if (needed > availWidthPx) {
                    val minTitleRatio = if (isRlcBadge) 0.50f else 0.58f
                    val minTitleWidthDp = if (isRlcBadge) 40f else 46f
                    val titleW = measureTextWidth(primaryTitleView, titleText, targetTitlePx) +
                        primaryTitleView.paddingLeft + primaryTitleView.paddingRight
                    val nonTitleW = (needed - titleW).coerceAtLeast(0f)
                    val availForTitle = (availWidthPx - nonTitleW).coerceAtLeast(dp(minTitleWidthDp).toFloat())
                    if (titleW > 0f && availForTitle < titleW) {
                        val shrink = (availForTitle / titleW).coerceIn(minTitleRatio, 0.99f)
                        targetTitlePx = maxOf(baseTitlePx * minTitleRatio, targetTitlePx * shrink)
                    }
                }
            }
        }

        fun applyTextSizeIfChanged(view: TextView, px: Float) {
            if (kotlin.math.abs(view.textSize - px) > 0.25f) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
            }
        }

        fun applyMarginStartIfChanged(view: View, marginStartPx: Int) {
            val lp = view.layoutParams as? LayoutParams ?: return
            if (lp.marginStart != marginStartPx) {
                lp.marginStart = marginStartPx
                view.layoutParams = lp
            }
        }

        applyTextSizeIfChanged(primaryTitleView, targetTitlePx)
        if (primaryTitleView.ellipsize != null) {
            primaryTitleView.ellipsize = null
        }
        if (showIo) {
            applyMarginStartIfChanged(ioHitBadgeView, targetChipGapPx)
            applyTextSizeIfChanged(ioHitBadgeView, targetIoPx)
            if (ioHitBadgeView.paddingLeft != targetIoHPad ||
                ioHitBadgeView.paddingRight != targetIoHPad
            ) {
                ioHitBadgeView.setPadding(targetIoHPad, badgeVPad, targetIoHPad, badgeVPad)
            }
            if (ioHitBadgeView.text != targetIoLabel) {
                ioHitBadgeView.text = targetIoLabel
            }
        }
        if (showConfirmed) {
            applyMarginStartIfChanged(confirmedThreatBadgeView, targetChipGapPx)
            applyTextSizeIfChanged(confirmedThreatBadgeView, targetConfirmedPx)
            if (confirmedThreatBadgeView.paddingLeft != targetConfirmedHPad ||
                confirmedThreatBadgeView.paddingRight != targetConfirmedHPad
            ) {
                confirmedThreatBadgeView.setPadding(targetConfirmedHPad, badgeVPad, targetConfirmedHPad, badgeVPad)
            }
            if (confirmedThreatBadgeView.text != targetConfirmedLabel) {
                confirmedThreatBadgeView.text = targetConfirmedLabel
            }
            val protectedConfirmedMinW = (measureTextWidth(
                confirmedThreatBadgeView,
                targetConfirmedLabel,
                targetConfirmedPx
            ) + (targetConfirmedHPad * 2) + 2f).roundToInt()
            if (confirmedThreatBadgeView.minWidth != protectedConfirmedMinW) {
                confirmedThreatBadgeView.minWidth = protectedConfirmedMinW
            }
            if (confirmedThreatBadgeView.maxWidth != Int.MAX_VALUE) {
                confirmedThreatBadgeView.maxWidth = Int.MAX_VALUE
            }
            if (confirmedThreatBadgeView.ellipsize != null) {
                confirmedThreatBadgeView.ellipsize = null
            }
        } else {
            if (confirmedThreatBadgeView.minWidth != 0) confirmedThreatBadgeView.minWidth = 0
            if (confirmedThreatBadgeView.maxWidth != Int.MAX_VALUE) {
                confirmedThreatBadgeView.maxWidth = Int.MAX_VALUE
            }
        }
        if (showMute) {
            applyMarginStartIfChanged(muteHintView, targetChipGapPx)
            applyTextSizeIfChanged(muteHintView, targetMutePx)
            if (muteHintView.paddingLeft != targetMuteHPad ||
                muteHintView.paddingRight != targetMuteHPad
            ) {
                muteHintView.setPadding(targetMuteHPad, badgeVPad, targetMuteHPad, badgeVPad)
            }
            if (muteHintView.text != targetMuteLabel) {
                muteHintView.text = targetMuteLabel
            }
            val protectedMinW = (measureTextWidth(muteHintView, targetMuteLabel, targetMutePx) +
                (targetMuteHPad * 2) + 2f).roundToInt()
            if (muteHintView.minWidth != protectedMinW) {
                muteHintView.minWidth = protectedMinW
            }
            if (muteHintView.maxWidth != Int.MAX_VALUE) {
                muteHintView.maxWidth = Int.MAX_VALUE
            }
            if (muteHintView.ellipsize != null) {
                muteHintView.ellipsize = null
            }
        } else {
            if (muteHintView.minWidth != 0) muteHintView.minWidth = 0
            if (muteHintView.maxWidth != Int.MAX_VALUE) muteHintView.maxWidth = Int.MAX_VALUE
        }
        if (showMore) {
            applyMarginStartIfChanged(moreBadgeView, targetChipGapPx)
            applyTextSizeIfChanged(moreBadgeView, targetMorePx)
            if (moreBadgeView.paddingLeft != targetMoreHPad ||
                moreBadgeView.paddingRight != targetMoreHPad
            ) {
                moreBadgeView.setPadding(targetMoreHPad, badgeVPad, targetMoreHPad, badgeVPad)
            }
            if (moreBadgeView.ellipsize != null) {
                moreBadgeView.ellipsize = null
            }
        }
    }

    /**
     * Fits the single-line laser jammer status strip (`[STATUS] [Gun ID] [DISARM/MUTE]`) inside
     * [availWidthPx] on compact 720p Android Auto cards so status/action chips never wrap or clip
     * and `"RECEIVE ONLY"` steps cleanly down to `"RCV ONLY"` whenever width is tight.
     */
    private fun fitLaserJammerRowToWidth(availWidthPx: Int) {
        val displayedState = resolveDisplayedLaserJammerState()
        val effectiveScale = AutoHudTextFit.resolveEffectiveTopHudFontScale(
            topHudFontScale = topHudFontScaleValue,
            isCompactLowDpi = compactLowDpiEnabled
        )
        fun spToPx(baseSp: Float): Float = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            baseSp * effectiveScale,
            resources.displayMetrics
        )
        fun measureTextWidth(view: TextView, text: String, textSizePx: Float): Float {
            if (text.isEmpty()) return 0f
            headerMeasurePaint.set(view.paint)
            headerMeasurePaint.textSize = textSizePx
            return ceil(headerMeasurePaint.measureText(text))
        }
        fun viewMarginsPx(view: View): Int {
            val lp = view.layoutParams as? LayoutParams ?: return 0
            return lp.marginStart + lp.marginEnd
        }

        val showStatus = laserJammerStatusBadgeView.visibility == View.VISIBLE &&
            displayedState != LaserJammerState.NONE
        val showGun = laserGunLabelView.visibility == View.VISIBLE && lastLaserGunLabel.isNotEmpty()
        val showAction = laserJammerActionChipView.visibility == View.VISIBLE &&
            laserJammerActionChipView.text.isNotEmpty()

        val baseStatusPx = spToPx(9.5f)
        val baseGunPx = spToPx(10.5f)
        val baseActionPx = spToPx(9.5f)
        val defaultStatusHPad = dp(4.5f)
        val compactStatusHPad = dp(3.5f)
        val defaultActionHPad = dp(6f)
        val compactActionHPad = dp(4.5f)
        val statusVPad = dp(1.5f)
        val actionVPad = dp(2f)

        var targetStatusLabel = resolveLaserJammerStatusLabel(displayedState, compact = false)
        var targetStatusPx = baseStatusPx
        var targetStatusHPad = defaultStatusHPad
        var targetGunPx = baseGunPx
        var targetActionPx = baseActionPx
        var targetActionHPad = defaultActionHPad
        val actionText = laserJammerActionChipView.text.toString()
        val minGunWidthPx = if (showGun) dp(42f).toFloat() else 0f

        fun neededPx(): Float {
            var total = 0f
            if (showStatus) {
                total += measureTextWidth(laserJammerStatusBadgeView, targetStatusLabel, targetStatusPx) +
                    (targetStatusHPad * 2) + viewMarginsPx(laserJammerStatusBadgeView) + 1f
            }
            if (showGun) {
                total += minGunWidthPx + viewMarginsPx(laserGunLabelView)
            }
            if (showAction) {
                total += measureTextWidth(laserJammerActionChipView, actionText, targetActionPx) +
                    (targetActionHPad * 2) + viewMarginsPx(laserJammerActionChipView) + 1f
            }
            return total + dp(2f)
        }

        var needed = neededPx()
        if (showStatus && displayedState == LaserJammerState.RECEIVE_ONLY &&
            (compactLowDpiEnabled || needed > availWidthPx)
        ) {
            targetStatusLabel = JAMMER_STATUS_RECEIVE_ONLY_COMPACT
            targetStatusHPad = compactStatusHPad
            needed = neededPx()
        }
        if (needed > availWidthPx && needed > 0f) {
            val ratio = (availWidthPx.toFloat() / needed).coerceIn(0.76f, 0.96f)
            if (showStatus) {
                targetStatusPx = baseStatusPx * ratio
                targetStatusHPad = compactStatusHPad
            }
            if (showGun) {
                targetGunPx = baseGunPx * ratio.coerceAtLeast(0.82f)
            }
            if (showAction) {
                targetActionPx = baseActionPx * ratio
                targetActionHPad = compactActionHPad
            }
        }

        if (showStatus) {
            if (kotlin.math.abs(laserJammerStatusBadgeView.textSize - targetStatusPx) > 0.25f) {
                laserJammerStatusBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetStatusPx)
            }
            if (laserJammerStatusBadgeView.paddingLeft != targetStatusHPad ||
                laserJammerStatusBadgeView.paddingRight != targetStatusHPad
            ) {
                laserJammerStatusBadgeView.setPadding(targetStatusHPad, statusVPad, targetStatusHPad, statusVPad)
            }
            if (laserJammerStatusBadgeView.text != targetStatusLabel) {
                laserJammerStatusBadgeView.text = targetStatusLabel
            }
        }
        if (showGun) {
            if (kotlin.math.abs(laserGunLabelView.textSize - targetGunPx) > 0.25f) {
                laserGunLabelView.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetGunPx)
            }
        }
        if (showAction) {
            if (kotlin.math.abs(laserJammerActionChipView.textSize - targetActionPx) > 0.25f) {
                laserJammerActionChipView.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetActionPx)
            }
            if (laserJammerActionChipView.paddingLeft != targetActionHPad ||
                laserJammerActionChipView.paddingRight != targetActionHPad
            ) {
                laserJammerActionChipView.setPadding(targetActionHPad, actionVPad, targetActionHPad, actionVPad)
            }
        }
    }

    private fun refreshLaserJammerRowContent() {
        if (!shouldDisplayLaserJammerContext()) {
            laserJammerStatusBadgeView.text = ""
            laserJammerStatusBadgeView.visibility = View.GONE
            laserGunLabelView.text = ""
            laserGunLabelView.visibility = View.GONE
            laserJammerActionChipView.text = ""
            laserJammerActionChipView.visibility = View.GONE
            laserJammerRow.visibility = View.GONE
            return
        }
        val displayedState = resolveDisplayedLaserJammerState()
        val hasLaserBogey = lastPrimaryBand == RadarBand.LASER ||
            lastBogeys.any { it.band == RadarBand.LASER }
        val statusLabel = if (lastLaserJammerConnected) {
            resolveLaserJammerStatusLabel(displayedState, compact = compactLowDpiEnabled)
        } else {
            ""
        }
        val actionLabel = resolveLaserJammerActionLabel(
            laserJammerConnected = lastLaserJammerConnected,
            state = displayedState,
            isMuted = lastIsSilent,
            hasActiveLaserAlert = hasLaserBogey
        )

        if (statusLabel.isNotEmpty()) {
            if (laserJammerStatusBadgeView.text != statusLabel) {
                laserJammerStatusBadgeView.text = statusLabel
            }
            laserJammerStatusBadgeView.visibility = View.VISIBLE
        } else {
            laserJammerStatusBadgeView.text = ""
            laserJammerStatusBadgeView.visibility = View.GONE
        }

        if (lastLaserGunLabel.isNotEmpty()) {
            if (laserGunLabelView.text != lastLaserGunLabel) {
                laserGunLabelView.text = lastLaserGunLabel
            }
            (laserGunLabelView.layoutParams as? LayoutParams)?.let { lp ->
                val startMargin = if (statusLabel.isNotEmpty()) dp(4f) else 0
                if (lp.marginStart != startMargin) {
                    lp.marginStart = startMargin
                    laserGunLabelView.layoutParams = lp
                }
            }
            laserGunLabelView.visibility = View.VISIBLE
        } else {
            laserGunLabelView.text = ""
            // Keep weighted spacer slot whenever an action chip is visible so DISARM/MUTE/UNMUTE stays right-aligned
            laserGunLabelView.visibility = if (actionLabel.isNotEmpty()) {
                View.INVISIBLE
            } else {
                View.GONE
            }
        }

        if (actionLabel.isNotEmpty()) {
            if (laserJammerActionChipView.text != actionLabel) {
                laserJammerActionChipView.text = actionLabel
            }
            laserJammerActionChipView.contentDescription = when (actionLabel) {
                JAMMER_ACTION_DISARM -> "Disarm laser jammer"
                JAMMER_ACTION_UNMUTE -> "Unmute laser alert"
                else -> "Mute laser alert"
            }
            laserJammerActionChipView.visibility = View.VISIBLE
        } else {
            laserJammerActionChipView.text = ""
            laserJammerActionChipView.visibility = View.GONE
        }

        laserJammerRow.visibility = View.VISIBLE
    }

    /**
     * Primary multi-bogey radar binding API.
     *
     * Strictly hides the card (`View.GONE`) whenever [isDetectorConnected] is `false` OR
     * both [activeBogeys] and [normalizedBogeys] are empty so zero map canvas is obscured during
     * clear/disconnected driving.
     */
    fun updateRadarBogeys(
        isDetectorConnected: Boolean,
        activeBogeys: List<TrackedBogey>,
        isNight: Boolean,
        supportsArrows: Boolean = this.supportsArrows,
        detectorShortName: String = this.detectorShortName,
        isMuted: Boolean = false,
        mutedRemainingSeconds: Int = 0,
        isGhostTail: Boolean = false,
        ghostRemainingSec: Int = 0,
        driverMode: DriverMode = DriverMode.ENTHUSIAST,
        maxSecondaryRows: Int = MAX_SECONDARY_BOGEY_ROWS,
        capabilities: DetectorCapabilities? = null,
        normalizedBogeys: List<Bogey> = emptyList(),
        muteReason: String? = null,
        ioKaGhostTailDurationSec: Int = com.example.state.RadarAppState.settings.value.ioKaGhostTailDurationSec,
        laserJammerConnected: Boolean = false,
        laserJammerState: LaserJammerState = LaserJammerState.NONE,
        laserGunIdCode: Int? = null,
        laserGunName: String? = null,
        corroboratedRlcPillActive: Boolean = false
    ) {
        if (capabilities != null) {
            activeCapabilities = capabilities
            this.supportsArrows = capabilities.supportsArrows
            this.detectorShortName = capabilities.shortName.ifBlank { DEFAULT_DETECTOR_SHORT_NAME }
        } else {
            this.supportsArrows = supportsArrows
            this.detectorShortName = detectorShortName.ifBlank { DEFAULT_DETECTOR_SHORT_NAME }
            if (!this.detectorShortName.equals(activeCapabilities.shortName, ignoreCase = true)) {
                val normShort = this.detectorShortName.trim().uppercase(Locale.US)
                activeCapabilities = when {
                    normShort == "V1" || normShort.startsWith("V1 ") -> DetectorCapabilities.VALENTINE_V1_GEN2
                    normShort == "R4" || normShort == "R4W" -> DetectorCapabilities.UNIDEN_R4
                    normShort == "R9" || normShort == "R9W" -> DetectorCapabilities.UNIDEN_R9
                    normShort == "R8" || normShort == "R8W" -> DetectorCapabilities.UNIDEN_R8
                    else -> activeCapabilities.copy(
                        shortName = this.detectorShortName,
                        supportsArrows = this.supportsArrows
                    )
                }
            }
        }
        val effectiveCapabilities = activeCapabilities
        val isUnidenDetector = isUnidenDetectorCapabilities(effectiveCapabilities)
        val effectiveSupportsArrows = this.supportsArrows
        val supportsFrequency = effectiveCapabilities.supportsFrequency

        val cleanActive = activeBogeys.filter { !it.isJunked }
        val cleanNormalized = normalizedBogeys.filter { !it.isJunked }
        val resolvedBogeys: List<TrackedBogey> = when {
            cleanActive.isNotEmpty() && cleanNormalized.isNotEmpty() -> {
                val byId = cleanNormalized.associateBy { it.id }
                cleanActive.map { tb ->
                    val tbBand = com.example.state.resolveBandForFrequencyGhz(tb.band, tb.frequencyGhz)
                    val tbMhz = Bogey.normalizeGhzToMhz(tb.frequencyGhz)
                    val idMatched = (byId[tb.key] ?: byId[tb.alertId])?.takeIf { norm ->
                        com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz) == tbBand
                    }
                    val sameBandNormalized = cleanNormalized.filter { norm ->
                        com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz) == tbBand
                    }
                    val matched = idMatched ?: when {
                        tbMhz != null -> sameBandNormalized.firstOrNull { norm ->
                            norm.frequencyMhz != null && kotlin.math.abs(norm.frequencyMhz - tbMhz) <= 10
                        }
                        sameBandNormalized.size == 1 -> sameBandNormalized.first()
                        else -> null
                    }
                    val candidateGhz = Bogey.mhzToGhz(matched?.frequencyMhz) ?: tb.frequencyGhz
                    val resolvedBand = com.example.state.resolveBandForFrequencyGhz(tbBand, candidateGhz)
                    val normalizedGhz = if (!supportsFrequency || resolvedBand == RadarBand.LASER) {
                        null
                    } else {
                        com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, candidateGhz)
                            ?: com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, tb.frequencyGhz)
                    }
                    val suppressDirForUnidenLaser = shouldSuppressUnidenLaserMeterAndArrows(effectiveCapabilities, resolvedBand)
                    val normalizedDir = if (effectiveSupportsArrows && !suppressDirForUnidenLaser) {
                        matched?.direction?.takeIf { it != RadarDirection.UNKNOWN } ?: tb.direction
                    } else {
                        RadarDirection.UNKNOWN
                    }
                    val mergedStatus = if (matched?.isMuted == true && tb.status == BogeyTelemetryStatus.LIVE_THREAT) {
                        BogeyTelemetryStatus.LOCKED_OUT
                    } else {
                        tb.status
                    }
                    tb.copy(
                        band = resolvedBand,
                        frequencyGhz = normalizedGhz,
                        direction = normalizedDir,
                        status = mergedStatus,
                        isPriority = matched?.isPriority ?: tb.isPriority
                    )
                }
            }
            cleanActive.isNotEmpty() -> {
                cleanActive.map { tb ->
                    val resolvedBand = com.example.state.resolveBandForFrequencyGhz(tb.band, tb.frequencyGhz)
                    val suppressDirForUnidenLaser = shouldSuppressUnidenLaserMeterAndArrows(effectiveCapabilities, resolvedBand)
                    tb.copy(
                        band = resolvedBand,
                        frequencyGhz = if (supportsFrequency && resolvedBand != RadarBand.LASER) {
                            com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, tb.frequencyGhz)
                        } else {
                            null
                        },
                        direction = if (effectiveSupportsArrows && !suppressDirForUnidenLaser) {
                            tb.direction
                        } else {
                            RadarDirection.UNKNOWN
                        }
                    )
                }
            }
            cleanNormalized.isNotEmpty() -> {
                cleanNormalized.map { b ->
                    val resolvedBand = com.example.state.resolveBandForFrequencyMhz(b.band, b.frequencyMhz)
                    val suppressDirForUnidenLaser = shouldSuppressUnidenLaserMeterAndArrows(effectiveCapabilities, resolvedBand)
                    TrackedBogey(
                        key = b.id,
                        alertId = b.id,
                        band = resolvedBand,
                        frequencyGhz = if (supportsFrequency && resolvedBand != RadarBand.LASER) {
                            com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, Bogey.mhzToGhz(b.frequencyMhz))
                        } else {
                            null
                        },
                        direction = if (effectiveSupportsArrows && !suppressDirForUnidenLaser) {
                            b.direction
                        } else {
                            RadarDirection.UNKNOWN
                        },
                        signalBars = b.signalStrength.coerceIn(1, 8),
                        maxBars = 8,
                        status = if (b.isMuted) BogeyTelemetryStatus.LOCKED_OUT else BogeyTelemetryStatus.LIVE_THREAT,
                        isPriority = b.isPriority
                    )
                }
            }
            else -> emptyList()
        }

        if (!isDetectorConnected || resolvedBogeys.isEmpty()) {
            lastBogeys = emptyList()
            lastIlluminatedDirections = emptySet()
            lastPrimaryDirection = RadarDirection.UNKNOWN
            lastPrimaryAlertKey = ""
            lastMuteReason = null
            lastIsCorrelatedThreat = false
            lastIsCorroboratedRlcBadge = false
            applyConfirmedBadgeVisualStyle(isCorroboratedRlc = false)
            lastLaserJammerConnected = false
            lastLaserJammerState = LaserJammerState.NONE
            lastLaserGunLabel = ""
            optimisticDisarmAlertKey = null
            refreshLaserJammerRowContent()
            if (visibility != View.GONE) {
                visibility = View.GONE
            }
            return
        }

        val cappedSecondaryRows = maxSecondaryRows.coerceIn(0, MAX_SECONDARY_BOGEY_ROWS)
        val sorted = RadarBandMeterRenderer.sortBogeysByPriority(resolvedBogeys)
        val primary = sorted.first()
        val secondaries = sorted.drop(1).take(cappedSecondaryRows)
        val overflowCount = (sorted.size - (1 + secondaries.size)).coerceAtLeast(0)

        lastBogeys = sorted
        lastPrimaryBand = primary.band
        lastPrimaryAlertKey = primary.alertId.ifBlank { primary.key }
        val arrowEligibleBogeys = if (isUnidenDetector) {
            sorted.filter { it.band != RadarBand.LASER }
        } else {
            sorted
        }
        val allUnidenLaser = isUnidenDetector && arrowEligibleBogeys.isEmpty()
        val showDirectionalArrows = effectiveSupportsArrows && !allUnidenLaser
        val effectiveArrowPrimary = arrowEligibleBogeys.firstOrNull()
        lastPrimaryDirection = if (showDirectionalArrows) {
            effectiveArrowPrimary?.direction ?: RadarDirection.UNKNOWN
        } else {
            RadarDirection.UNKNOWN
        }
        lastIlluminatedDirections = if (showDirectionalArrows) {
            arrowEligibleBogeys
                .map { it.direction }
                .filter { it != RadarDirection.UNKNOWN }
                .toSet()
        } else {
            emptySet()
        }

        // Resolve Laser Jammer & LIDAR Gun ID telemetry from explicit parameters or normalized bogeys
        val laserNormBogey = cleanNormalized.firstOrNull {
            com.example.state.resolveBandForFrequencyMhz(it.band, it.frequencyMhz) == RadarBand.LASER
        } ?: cleanNormalized.firstOrNull {
            it.laserJammerConnected ||
                it.laserJammerState != LaserJammerState.NONE ||
                !it.laserGunName.isNullOrBlank() ||
                it.laserGunIdCode != null
        }
        val resolvedJammerState = when {
            laserJammerState != LaserJammerState.NONE -> laserJammerState
            laserNormBogey != null && laserNormBogey.laserJammerState != LaserJammerState.NONE ->
                laserNormBogey.laserJammerState
            else -> LaserJammerState.NONE
        }
        val resolvedJammerConnected = laserJammerConnected ||
            laserNormBogey?.laserJammerConnected == true ||
            resolvedJammerState != LaserJammerState.NONE
        val resolvedGunLabel = normalizeLaserGunDisplayLabel(
            laserGunName = laserGunName ?: laserNormBogey?.laserGunName,
            laserGunIdCode = laserGunIdCode ?: laserNormBogey?.laserGunIdCode
        )
        if (resolvedJammerState != LaserJammerState.JAMMING || optimisticDisarmAlertKey != lastPrimaryAlertKey) {
            optimisticDisarmAlertKey = null
        }
        lastLaserJammerConnected = resolvedJammerConnected
        lastLaserJammerState = resolvedJammerState
        lastLaserGunLabel = resolvedGunLabel
        val configuredGhostTailSec = ioKaGhostTailDurationSec.coerceIn(0, MAX_GHOST_TAIL_SECONDS)
        val clampedGhostSec = ghostRemainingSec.coerceIn(0, MAX_GHOST_TAIL_SECONDS)
        val effectiveGhostTail = isGhostTail && clampedGhostSec > 0 && configuredGhostTailSec > 0
        lastMutedSeconds = mutedRemainingSeconds.coerceAtLeast(0)
        lastIsGhostTail = effectiveGhostTail
        lastGhostRemainingSec = if (effectiveGhostTail) clampedGhostSec else 0
        lastIsInstantOnHit = primary.isInstantOn && !(isGhostTail && !effectiveGhostTail)
        lastIsCorrelatedThreat = primary.isCorrelatedThreat
        val showCorroboratedRlcBadge = shouldShowCorroboratedRlcBadge(
            primaryBand = primary.band,
            corroboratedRlcPillActive = corroboratedRlcPillActive
        )
        lastIsCorroboratedRlcBadge = showCorroboratedRlcBadge
        lastIsCritical = effectiveGhostTail ||
            lastIsInstantOnHit ||
            primary.isCorrelatedThreat ||
            primary.band == RadarBand.LASER ||
            primary.band == RadarBand.KA ||
            primary.signalBars >= 5

        val primaryDetailSuppression = primary.detailLabel?.takeIf { hasExplicitMuteReasonKeyword(it) }
        val resolvedMuteReason = muteReason?.takeIf { it.isNotBlank() } ?: primaryDetailSuppression
        lastMuteReason = resolvedMuteReason
        lastIsSilent = if (effectiveGhostTail) {
            false
        } else {
            isMuted ||
                lastMutedSeconds > 0 ||
                primary.status != BogeyTelemetryStatus.LIVE_THREAT ||
                hasExplicitMuteReasonKeyword(resolvedMuteReason)
        }

        // 1. Left V1 Directional Arrow Pod + Circular Bogey Counter
        // Uniden LASER-only alerts collapse the entire left arrow pod (View.GONE) with zero dead whitespace.
        val showBogeyCount = sorted.size > 1 && !allUnidenLaser
        if (showDirectionalArrows) {
            v1ArrowClusterView.visibility = View.VISIBLE
            v1ArrowClusterView.updateDirections(
                primaryDirection = lastPrimaryDirection,
                activeDirections = lastIlluminatedDirections,
                isPrimaryCritical = lastIsCritical,
                isSilent = lastIsSilent,
                isNight = isNight
            )
            bogeyCountBadgeView.visibility = if (showBogeyCount) View.VISIBLE else View.GONE
            if (showBogeyCount) {
                val countStr = sorted.size.toString()
                if (bogeyCountBadgeView.text != countStr) bogeyCountBadgeView.text = countStr
                (bogeyCountBadgeView.layoutParams as? LayoutParams)?.let { lp ->
                    if (lp.topMargin != dp(4f)) {
                        lp.topMargin = dp(4f)
                        bogeyCountBadgeView.layoutParams = lp
                    }
                }
            }
            leftArrowPodColumn.visibility = View.VISIBLE
            (leftArrowPodColumn.layoutParams as? LayoutParams)?.let { lp ->
                val gap = dp(if (compactLowDpiEnabled) 6f else 8f)
                if (lp.marginEnd != gap) {
                    lp.marginEnd = gap
                    leftArrowPodColumn.layoutParams = lp
                }
            }
        } else {
            // R4 omni or Uniden LASER-only: omit directional arrows cleanly with ZERO blank padding gap
            v1ArrowClusterView.visibility = View.GONE
            if (showBogeyCount) {
                val countStr = sorted.size.toString()
                if (bogeyCountBadgeView.text != countStr) bogeyCountBadgeView.text = countStr
                bogeyCountBadgeView.visibility = View.VISIBLE
                (bogeyCountBadgeView.layoutParams as? LayoutParams)?.let { lp ->
                    if (lp.topMargin != 0) {
                        lp.topMargin = 0
                        bogeyCountBadgeView.layoutParams = lp
                    }
                }
                leftArrowPodColumn.visibility = View.VISIBLE
                (leftArrowPodColumn.layoutParams as? LayoutParams)?.let { lp ->
                    val gap = dp(6f)
                    if (lp.marginEnd != gap) {
                        lp.marginEnd = gap
                        leftArrowPodColumn.layoutParams = lp
                    }
                }
            } else {
                bogeyCountBadgeView.visibility = View.GONE
                leftArrowPodColumn.visibility = View.GONE
            }
        }

        // 2. Right Top: Primary Threat Band + Exact GHz + Status Chips + Full-Width Segmented Meter
        val ioFullLabel = when {
            effectiveGhostTail -> formatIoGhostTailFullLabel(lastGhostRemainingSec, configuredGhostTailSec)
            !isGhostTail && primary.isInstantOn -> "IO HIT"
            else -> ""
        }
        val ioCompactLabel = when {
            effectiveGhostTail -> formatIoGhostTailCompactLabel(lastGhostRemainingSec, configuredGhostTailSec)
            !isGhostTail && primary.isInstantOn -> "IO"
            else -> ""
        }
        lastIoBadgeFullLabel = ioFullLabel
        lastIoBadgeCompactLabel = ioCompactLabel
        val hasCompanionHeaderChip = lastIsSilent ||
            ioFullLabel.isNotEmpty() ||
            showCorroboratedRlcBadge ||
            primary.isCorrelatedThreat ||
            overflowCount > 0
        val primaryLabel = formatPrimaryHeaderTitle(
            band = primary.band,
            frequencyGhz = primary.frequencyGhz,
            omitGhzUnit = hasCompanionHeaderChip
        )
        if (primaryTitleView.text != primaryLabel) primaryTitleView.text = primaryLabel

        if (ioFullLabel.isNotEmpty()) {
            if (ioHitBadgeView.text != ioFullLabel) ioHitBadgeView.text = ioFullLabel
            ioHitBadgeView.visibility = View.VISIBLE
        } else {
            if (ioHitBadgeView.text.isNotEmpty()) ioHitBadgeView.text = ""
            ioHitBadgeView.visibility = View.GONE
        }

        when {
            showCorroboratedRlcBadge -> {
                applyConfirmedBadgeVisualStyle(isCorroboratedRlc = true)
                if (confirmedThreatBadgeView.text != RLC_CORROBORATED_BADGE_LABEL) {
                    confirmedThreatBadgeView.text = RLC_CORROBORATED_BADGE_LABEL
                }
                confirmedThreatBadgeView.visibility = View.VISIBLE
            }
            primary.isCorrelatedThreat -> {
                applyConfirmedBadgeVisualStyle(isCorroboratedRlc = false)
                if (confirmedThreatBadgeView.text != CONFIRMED_BADGE_FULL_LABEL) {
                    confirmedThreatBadgeView.text = CONFIRMED_BADGE_FULL_LABEL
                }
                confirmedThreatBadgeView.visibility = View.VISIBLE
            }
            else -> {
                applyConfirmedBadgeVisualStyle(isCorroboratedRlc = false)
                confirmedThreatBadgeView.visibility = View.GONE
            }
        }

        if (lastIsSilent) {
            val mutedStr = resolveExplicitMuteBadgeLabel(
                mutedRemainingSeconds = lastMutedSeconds,
                muteReason = resolvedMuteReason ?: primary.detailLabel,
                primaryStatus = primary.status
            )
            lastMuteBadgeFullLabel = mutedStr
            if (muteHintView.text != mutedStr) muteHintView.text = mutedStr
            muteHintView.visibility = View.VISIBLE
        } else {
            lastMuteBadgeFullLabel = ""
            if (muteHintView.text.isNotEmpty()) muteHintView.text = ""
            muteHintView.visibility = View.GONE
        }

        if (overflowCount > 0) {
            val moreStr = "+$overflowCount MORE"
            if (moreBadgeView.text != moreStr) moreBadgeView.text = moreStr
            moreBadgeView.visibility = View.VISIBLE
        } else {
            moreBadgeView.text = ""
            moreBadgeView.visibility = View.GONE
        }

        val hidePrimaryMeterForUnidenLaser = shouldSuppressUnidenLaserMeterAndArrows(
            capabilities = effectiveCapabilities,
            band = primary.band
        )
        if (hidePrimaryMeterForUnidenLaser) {
            primarySignalMeterView.visibility = View.GONE
        } else {
            primarySignalMeterView.visibility = View.VISIBLE
            primarySignalMeterView.updateBars(
                bars = primary.signalBars,
                maxBars = primary.maxBars.coerceAtLeast(1),
                band = primary.band,
                isCritical = lastIsCritical,
                isSilent = lastIsSilent,
                isNight = isNight
            )
        }

        // 2b. Compact Single-Line Laser Jammer Status / Gun ID / One-Way DISARM or MUTE/UNMUTE Strip
        refreshLaserJammerRowContent()

        // 3. Right Bottom: Up to 2 Stacked R8 Secondary Bogey Rows
        secondaryDividerView.visibility = if (secondaries.isNotEmpty()) View.VISIBLE else View.GONE
        secondaryBogeyRowViews.forEachIndexed { idx, rowView ->
            val sec = secondaries.getOrNull(idx)
            if (sec != null) {
                val suppressSecUnidenLaser = shouldSuppressUnidenLaserMeterAndArrows(
                    capabilities = effectiveCapabilities,
                    band = sec.band
                )
                rowView.visibility = View.VISIBLE
                rowView.bind(
                    bogey = sec,
                    showDirectionArrow = effectiveSupportsArrows && !suppressSecUnidenLaser,
                    isSilent = lastIsSilent || sec.status != BogeyTelemetryStatus.LIVE_THREAT,
                    isNight = isNight,
                    showSignalMeter = !suppressSecUnidenLaser
                )
            } else {
                rowView.visibility = View.GONE
            }
        }

        val displayedJammerState = resolveDisplayedLaserJammerState()
        contentDescription = buildString {
            append(primaryLabel)
            if (showDirectionalArrows && lastPrimaryDirection != RadarDirection.UNKNOWN) {
                append(", ")
                append(lastPrimaryDirection.name.lowercase(Locale.US))
            }
            if (shouldDisplayLaserJammerContext()) {
                val statusSpeech = resolveLaserJammerStatusLabel(displayedJammerState, compact = false)
                if (statusSpeech.isNotEmpty()) {
                    append(", ")
                    append(statusSpeech)
                }
                if (lastLaserGunLabel.isNotEmpty()) {
                    append(", ")
                    append(lastLaserGunLabel)
                }
                when {
                    isLaserJammerActivelyJamming -> append(", tap to disarm")
                    isShowingUnmuteActionChip -> append(", tap to unmute")
                }
            }
            if (ioFullLabel.isNotEmpty()) {
                append(", ")
                append(ioFullLabel)
            }
            if (showCorroboratedRlcBadge) {
                append(", red light camera")
            } else if (primary.isCorrelatedThreat) {
                append(", confirmed")
            }
            if (lastIsSilent && muteHintView.visibility == View.VISIBLE) {
                append(", ")
                append(muteHintView.text)
            }
            if (sorted.size > 1) {
                append(", ")
                append(sorted.size)
                append(" bogeys active")
            }
            if (overflowCount > 0) {
                append(", plus ")
                append(overflowCount)
                append(" more")
            }
        }

        applyRadarCardStyling(isNight = isNight)
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
        }
    }

    private fun applyConfirmedBadgeVisualStyle(isCorroboratedRlc: Boolean) {
        val fillColor = Color.rgb(220, 38, 38) // #DC2626
        val strokeColor = if (isCorroboratedRlc) {
            Color.rgb(252, 165, 165) // #FCA5A5 crimson RLC pill stroke
        } else {
            Color.rgb(254, 205, 211) // #FECDD3 standard CONF pill stroke
        }
        lastConfirmedBadgeFillColor = fillColor
        lastConfirmedBadgeStrokeColor = strokeColor
        confirmedThreatDrawable.setColor(fillColor)
        confirmedThreatDrawable.setStroke(dp(1f).coerceAtLeast(1), strokeColor)
        confirmedThreatBadgeView.setTextColor(Color.WHITE)
    }

    /**
     * Backwards-compatible threat binder. On the right-side [TopRightAlertHudView], strictly ignores
     * Waze Police, Road Hazard, and Hotspot threats (setting [View.GONE]) so Waze alerts live
     * exclusively on the top-left below `THEN`.
     */
    open fun updateThreat(
        state: ActiveThreatUiState,
        isNight: Boolean,
        driverMode: DriverMode = DriverMode.ENTHUSIAST
    ) {
        val radarThreats = state.rankedThreats.filter { it.isRadar }
        val primary = radarThreats.firstOrNull() ?: state.primaryThreat?.takeIf { it.isRadar }
        if (primary == null) {
            updateRadarBogeys(
                isDetectorConnected = false,
                activeBogeys = emptyList(),
                isNight = isNight,
                driverMode = driverMode
            )
            return
        }
        val synthesized = (if (radarThreats.isNotEmpty()) radarThreats else listOf(primary)).map { item ->
            val resolvedItemBand = com.example.state.resolveBandForFrequencyGhz(
                item.radarBand ?: RadarBand.UNKNOWN,
                item.radarFrequencyGhz
            ).takeIf { it != RadarBand.UNKNOWN } ?: RadarBand.KA
            TrackedBogey(
                key = item.id,
                alertId = item.id,
                band = resolvedItemBand,
                frequencyGhz = item.radarFrequencyGhz,
                direction = item.radarDirection ?: RadarDirection.FRONT,
                signalBars = item.radarSignalBars.coerceAtLeast(1),
                maxBars = item.radarMaxBars.coerceAtLeast(1),
                status = BogeyTelemetryStatus.LIVE_THREAT,
                isInstantOn = item.isInstantOnHit,
                isCorrelatedThreat = item.isCorrelatedThreat
            )
        }
        updateRadarBogeys(
            isDetectorConnected = true,
            activeBogeys = synthesized,
            isNight = isNight,
            isMuted = primary.isSilent,
            mutedRemainingSeconds = primary.mutedRemainingSeconds,
            isGhostTail = primary.isGhostTail,
            ghostRemainingSec = primary.ghostTailRemainingSec,
            driverMode = driverMode
        )
    }

    /**
     * Backwards-compatible legacy [ThreatBanner] binder. On [TopRightAlertHudView], strictly hides
     * non-radar banners so Waze Police/Hazard alerts never duplicate onto the right side.
     */
    open fun updateBanner(
        banner: ThreatBanner,
        isNight: Boolean,
        mutedRemainingSeconds: Int = 0,
        driverMode: DriverMode = DriverMode.ENTHUSIAST
    ) {
        if (!banner.isRadar) {
            updateRadarBogeys(
                isDetectorConnected = false,
                activeBogeys = emptyList(),
                isNight = isNight,
                driverMode = driverMode
            )
            return
        }
        val resolvedBannerBand = com.example.state.resolveBandForFrequencyGhz(
            banner.radarBand ?: RadarBand.UNKNOWN,
            banner.radarFrequencyGhz
        ).takeIf { it != RadarBand.UNKNOWN } ?: RadarBand.KA
        val synth = TrackedBogey(
            key = banner.id,
            alertId = banner.id,
            band = resolvedBannerBand,
            frequencyGhz = banner.radarFrequencyGhz,
            direction = banner.radarDirection ?: RadarDirection.FRONT,
            signalBars = banner.radarSignalBars.coerceAtLeast(1),
            maxBars = banner.radarMaxBars.coerceAtLeast(1),
            status = BogeyTelemetryStatus.LIVE_THREAT,
            isInstantOn = banner.isInstantOnHit,
            isCorrelatedThreat = banner.isCorrelatedThreat
        )
        updateRadarBogeys(
            isDetectorConnected = true,
            activeBogeys = listOf(synth),
            isNight = isNight,
            isMuted = banner.isSilent || mutedRemainingSeconds > 0,
            mutedRemainingSeconds = mutedRemainingSeconds,
            isGhostTail = banner.isGhostTail,
            ghostRemainingSec = banner.ghostTailRemainingSec,
            driverMode = driverMode
        )
    }

    open fun refreshTheme(isNight: Boolean) {
        if (lastIsNight == isNight) return
        applyRadarCardStyling(isNight = isNight)
        if (lastBogeys.isNotEmpty()) {
            val primary = lastBogeys.first()
            if (v1ArrowClusterView.visibility == View.VISIBLE) {
                v1ArrowClusterView.updateDirections(
                    primaryDirection = lastPrimaryDirection,
                    activeDirections = lastIlluminatedDirections,
                    isPrimaryCritical = lastIsCritical,
                    isSilent = lastIsSilent,
                    isNight = isNight
                )
            }
            if (!shouldSuppressUnidenLaserMeterAndArrows(activeCapabilities, primary.band)) {
                primarySignalMeterView.updateBars(
                    bars = primary.signalBars,
                    maxBars = primary.maxBars.coerceAtLeast(1),
                    band = primary.band,
                    isCritical = lastIsCritical,
                    isSilent = lastIsSilent,
                    isNight = isNight
                )
            }
            lastBogeys.drop(1).take(MAX_SECONDARY_BOGEY_ROWS).forEachIndexed { idx, sec ->
                val suppressSecUnidenLaser = shouldSuppressUnidenLaserMeterAndArrows(activeCapabilities, sec.band)
                secondaryBogeyRowViews.getOrNull(idx)?.bind(
                    bogey = sec,
                    showDirectionArrow = supportsArrows && !suppressSecUnidenLaser,
                    isSilent = lastIsSilent || sec.status != BogeyTelemetryStatus.LIVE_THREAT,
                    isNight = isNight,
                    showSignalMeter = !suppressSecUnidenLaser
                )
            }
        }
    }

    private var staticHighContrastWhileMoving: Boolean = false
    val isStaticHighContrastMode: Boolean get() = staticHighContrastWhileMoving

    open fun setStaticHighContrastMode(enabled: Boolean) {
        if (staticHighContrastWhileMoving == enabled) return
        staticHighContrastWhileMoving = enabled
        applyRadarCardStyling(isNight = lastIsNight)
    }

    private fun applyRadarCardStyling(isNight: Boolean) {
        lastIsNight = isNight
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        val effectiveNight = isNight || isBandit
        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(246, 9, 9, 11) // #09090B
        val pulseAmberPhase = !staticHighContrastWhileMoving && lastIsGhostTail && (lastGhostRemainingSec % 2 == 1)

        val displayedJammerState = resolveDisplayedLaserJammerState()
        val jammerContextActive = shouldDisplayLaserJammerContext() && lastLaserJammerConnected
        val isJammingActive = jammerContextActive && displayedJammerState == LaserJammerState.JAMMING
        val isJammerDisarmed = jammerContextActive && displayedJammerState == LaserJammerState.DISARMED
        val isJammerReceiveOnly = jammerContextActive && displayedJammerState == LaserJammerState.RECEIVE_ONLY

        // Tactical safety invariant (User Clarification A1 + 11.15c-1 Jammer State Color Coding):
        // - JAMMING: high-contrast tactical crimson (#EF4444) border/badge/DISARM chip
        // - DISARMED: amber/caution (#F59E0B) border/badge with MUTE control
        // - RECEIVE ONLY: calm muted slate/cool-neutral (#94A3B8 / #CBD5E1) border/text with MUTE control
        val borderColor = when {
            isJammingActive -> Color.rgb(239, 68, 68) // #EF4444
            isJammerDisarmed -> Color.rgb(245, 158, 11) // #F59E0B
            isJammerReceiveOnly -> Color.rgb(148, 163, 184) // #94A3B8
            lastIsGhostTail -> if (pulseAmberPhase) Color.rgb(245, 158, 11) else Color.rgb(239, 68, 68)
            lastIsSilent -> if (isBandit) banditGold else if (isNight) Color.rgb(100, 116, 139) else Color.rgb(71, 85, 105)
            lastPrimaryBand == RadarBand.LASER || lastPrimaryBand == RadarBand.KA || lastIsCritical ->
                Color.rgb(239, 68, 68)
            lastPrimaryBand == RadarBand.K || lastPrimaryBand == RadarBand.MRCD ->
                Color.rgb(245, 158, 11)
            isBandit -> banditGold
            else -> Color.rgb(56, 189, 248)
        }

        if (isBandit) {
            cardBackgroundDrawable.setColor(banditGlossBlack)
            primaryTitleView.setTextColor(if (isJammerReceiveOnly) Color.rgb(203, 213, 225) else Color.WHITE)
            secondaryDividerView.setBackgroundColor(Color.argb(120, 212, 175, 55))
            moreBadgeDrawable.setColor(Color.rgb(43, 34, 10))
            moreBadgeDrawable.setStroke(dp(1f).coerceAtLeast(1), banditGold)
            moreBadgeView.setTextColor(banditGold)
        } else if (isNight) {
            val bg = when {
                isJammingActive -> Color.argb(246, 48, 10, 14)
                isJammerDisarmed -> Color.argb(244, 38, 22, 10)
                isJammerReceiveOnly -> Color.argb(242, 15, 23, 42)
                lastIsGhostTail -> Color.argb(244, 42, 16, 14)
                lastIsCritical && !lastIsSilent -> Color.argb(244, 34, 10, 16)
                else -> Color.argb(242, 11, 17, 30)
            }
            cardBackgroundDrawable.setColor(bg)
            primaryTitleView.setTextColor(if (isJammerReceiveOnly) Color.rgb(203, 213, 225) else Color.WHITE)
            secondaryDividerView.setBackgroundColor(Color.argb(90, 148, 163, 184))
            moreBadgeDrawable.setColor(Color.rgb(30, 41, 59))
            moreBadgeDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(71, 85, 105))
            moreBadgeView.setTextColor(Color.rgb(226, 232, 240))
        } else {
            val bg = when {
                isJammingActive -> Color.argb(250, 254, 242, 242)
                isJammerDisarmed -> Color.argb(250, 255, 251, 235)
                isJammerReceiveOnly -> Color.argb(248, 241, 245, 249)
                lastIsGhostTail -> Color.argb(250, 255, 247, 237)
                else -> Color.argb(248, 248, 250, 252)
            }
            cardBackgroundDrawable.setColor(bg)
            primaryTitleView.setTextColor(if (isJammerReceiveOnly) Color.rgb(51, 65, 85) else Color.rgb(15, 23, 42))
            secondaryDividerView.setBackgroundColor(Color.argb(90, 71, 85, 105))
            moreBadgeDrawable.setColor(Color.rgb(226, 232, 240))
            moreBadgeDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(100, 116, 139))
            moreBadgeView.setTextColor(Color.rgb(15, 23, 42))
        }

        // Style Laser Jammer status pill, Gun ID label, and DISARM/MUTE/UNMUTE action chip
        when {
            isJammingActive -> {
                laserJammerStatusDrawable.setColor(Color.rgb(239, 68, 68)) // #EF4444
                laserJammerStatusDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(254, 202, 202))
                laserJammerStatusBadgeView.setTextColor(Color.WHITE)

                laserJammerActionDrawable.setColor(Color.rgb(220, 38, 38)) // High-contrast crimson DISARM
                laserJammerActionDrawable.setStroke(dp(1.2f).coerceAtLeast(1), Color.WHITE)
                laserJammerActionChipView.setTextColor(Color.WHITE)

                laserGunLabelView.setTextColor(if (effectiveNight) Color.WHITE else Color.rgb(127, 29, 29))
            }
            isJammerDisarmed -> {
                laserJammerStatusDrawable.setColor(Color.rgb(217, 119, 6)) // Caution amber badge
                laserJammerStatusDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(253, 230, 138))
                laserJammerStatusBadgeView.setTextColor(Color.WHITE)

                if (lastIsSilent) {
                    laserJammerActionDrawable.setColor(if (effectiveNight) Color.rgb(30, 58, 138) else Color.rgb(219, 234, 254))
                    laserJammerActionDrawable.setStroke(
                        dp(1f).coerceAtLeast(1),
                        if (isBandit) banditGold else Color.rgb(96, 165, 250)
                    )
                    laserJammerActionChipView.setTextColor(if (effectiveNight) Color.WHITE else Color.rgb(30, 58, 138))
                } else {
                    laserJammerActionDrawable.setColor(if (effectiveNight) Color.rgb(51, 65, 85) else Color.rgb(226, 232, 240))
                    laserJammerActionDrawable.setStroke(
                        dp(1f).coerceAtLeast(1),
                        if (isBandit) banditGold else Color.rgb(148, 163, 184)
                    )
                    laserJammerActionChipView.setTextColor(if (effectiveNight) Color.rgb(248, 250, 252) else Color.rgb(15, 23, 42))
                }

                laserGunLabelView.setTextColor(if (effectiveNight) Color.rgb(253, 230, 138) else Color.rgb(146, 64, 14))
            }
            isJammerReceiveOnly -> {
                laserJammerStatusDrawable.setColor(if (effectiveNight) Color.rgb(51, 65, 85) else Color.rgb(226, 232, 240))
                laserJammerStatusDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(148, 163, 184)) // #94A3B8
                laserJammerStatusBadgeView.setTextColor(if (effectiveNight) Color.rgb(203, 213, 225) else Color.rgb(51, 65, 85)) // #CBD5E1

                if (lastIsSilent) {
                    laserJammerActionDrawable.setColor(if (effectiveNight) Color.rgb(30, 58, 138) else Color.rgb(219, 234, 254))
                    laserJammerActionDrawable.setStroke(
                        dp(1f).coerceAtLeast(1),
                        if (isBandit) banditGold else Color.rgb(96, 165, 250)
                    )
                    laserJammerActionChipView.setTextColor(if (effectiveNight) Color.WHITE else Color.rgb(30, 58, 138))
                } else {
                    laserJammerActionDrawable.setColor(if (effectiveNight) Color.rgb(30, 41, 59) else Color.rgb(203, 213, 225))
                    laserJammerActionDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(148, 163, 184))
                    laserJammerActionChipView.setTextColor(if (effectiveNight) Color.rgb(203, 213, 225) else Color.rgb(15, 23, 42))
                }

                laserGunLabelView.setTextColor(if (effectiveNight) Color.rgb(203, 213, 225) else Color.rgb(71, 85, 105))
            }
            else -> {
                if (lastIsSilent) {
                    laserJammerActionDrawable.setColor(if (effectiveNight) Color.rgb(30, 58, 138) else Color.rgb(219, 234, 254))
                    laserJammerActionDrawable.setStroke(
                        dp(1f).coerceAtLeast(1),
                        if (isBandit) banditGold else Color.rgb(96, 165, 250)
                    )
                    laserJammerActionChipView.setTextColor(if (effectiveNight) Color.WHITE else Color.rgb(30, 58, 138))
                } else {
                    laserJammerActionDrawable.setColor(if (effectiveNight) Color.rgb(51, 65, 85) else Color.rgb(226, 232, 240))
                    laserJammerActionDrawable.setStroke(
                        dp(1f).coerceAtLeast(1),
                        if (isBandit) banditGold else Color.rgb(148, 163, 184)
                    )
                    laserJammerActionChipView.setTextColor(if (effectiveNight) Color.rgb(248, 250, 252) else Color.rgb(15, 23, 42))
                }
                laserGunLabelView.setTextColor(if (effectiveNight) Color.rgb(226, 232, 240) else Color.rgb(30, 41, 59))
            }
        }

        val strokeDp = when {
            isJammingActive -> 2.5f
            isJammerDisarmed -> if (isBandit) 2.5f else 2.2f
            isJammerReceiveOnly -> 1.8f
            isBandit -> 2.5f
            lastIsCritical && !lastIsSilent || lastIsGhostTail -> 2.2f
            else -> 1.5f
        }
        if (lastIsGhostTail && !staticHighContrastWhileMoving) {
            cardBackgroundDrawable.setStroke(
                dp(strokeDp).coerceAtLeast(2),
                borderColor,
                dp(7f).toFloat(),
                dp(4f).toFloat()
            )
            ioHitBadgeDrawable.setColor(if (pulseAmberPhase) Color.rgb(180, 83, 9) else Color.rgb(185, 28, 28))
        } else {
            cardBackgroundDrawable.setStroke(dp(strokeDp).coerceAtLeast(1), borderColor)
            ioHitBadgeDrawable.setColor(Color.rgb(185, 28, 28))
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = maxCardWidthPx
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val constrainedWidthSpec = when (mode) {
            MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(minOf(size, maxW), MeasureSpec.EXACTLY)
            MeasureSpec.AT_MOST -> MeasureSpec.makeMeasureSpec(minOf(size, maxW), MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST)
        }
        super.onMeasure(constrainedWidthSpec, heightMeasureSpec)
    }

    private class V1ArrowClusterView(context: Context) : View(context) {
        private var primaryDir: RadarDirection = RadarDirection.UNKNOWN
        private var activeDirs: Set<RadarDirection> = emptySet()
        private var isCritical: Boolean = false
        private var isSilent: Boolean = false
        private var isNight: Boolean = true

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val scratchPath = Path()

        fun updateDirections(
            primaryDirection: RadarDirection,
            activeDirections: Set<RadarDirection>,
            isPrimaryCritical: Boolean,
            isSilent: Boolean,
            isNight: Boolean
        ) {
            this.primaryDir = primaryDirection
            this.activeDirs = activeDirections
            this.isCritical = isPrimaryCritical
            this.isSilent = isSilent
            this.isNight = isNight
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            RadarBandMeterRenderer.drawV1DirectionalArrowPod(
                canvas = canvas,
                left = 0f,
                top = 0f,
                width = w,
                height = h,
                primaryDirection = primaryDir,
                activeDirections = activeDirs,
                isPrimaryCritical = isCritical,
                isSilent = isSilent,
                isNight = isNight,
                fillPaint = fillPaint,
                scratchPath = scratchPath
            )
        }
    }

    private class SegmentedRadarMeterView(context: Context) : View(context) {
        var activeBars: Int = 0
            private set
        private var maxBars: Int = 8
        private var band: RadarBand? = null
        private var isCritical: Boolean = false
        private var isSilent: Boolean = false
        private var isNight: Boolean = true

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val scratchRect = RectF()
        private val density = context.resources.displayMetrics.density

        fun updateBars(
            bars: Int,
            maxBars: Int,
            band: RadarBand?,
            isCritical: Boolean,
            isSilent: Boolean,
            isNight: Boolean
        ) {
            this.activeBars = bars.coerceIn(0, maxBars.coerceAtLeast(1))
            this.maxBars = maxBars.coerceAtLeast(1)
            this.band = band
            this.isCritical = isCritical
            this.isSilent = isSilent
            this.isNight = isNight
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return
            RadarBandMeterRenderer.drawSegmentedSignalMeter(
                canvas = canvas,
                left = 0f,
                top = 0f,
                width = width.toFloat(),
                height = height.toFloat(),
                activeBars = activeBars,
                maxBars = maxBars,
                band = band,
                isCritical = isCritical,
                isSilent = isSilent,
                isNight = isNight,
                density = density,
                fillPaint = fillPaint,
                scratchRect = scratchRect
            )
        }
    }

    private class SecondaryBogeyRowView(context: Context) : LinearLayout(context) {
        private val density = context.resources.displayMetrics.density
        private fun dp(v: Float): Int = (v * density).roundToInt()

        private val freqLabelView: TextView
        private val miniArrowView: TextView
        private val miniMeterView: SegmentedRadarMeterView

        val labelText: String get() = freqLabelView.text.toString()

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL

            freqLabelView = TextView(context).apply {
                text = ""
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            miniArrowView = TextView(context).apply {
                text = ""
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                includeFontPadding = false
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(5f)
                    marginEnd = dp(5f)
                }
            }

            miniMeterView = SegmentedRadarMeterView(context).apply {
                layoutParams = LayoutParams(dp(50f), dp(6f)).apply {
                    marginStart = dp(4f)
                }
            }

            addView(freqLabelView)
            addView(miniArrowView)
            addView(miniMeterView)
        }

        fun applyTypography(enabled: Boolean, fontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE) {
            AutoHudTextFit.applyScaledSingleLineText(freqLabelView, 11.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(miniArrowView, 12f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
            (miniMeterView.layoutParams as? LayoutParams)?.let { lp ->
                lp.width = dp(if (enabled) 42f else 50f)
                miniMeterView.layoutParams = lp
            }
        }

        fun bind(
            bogey: TrackedBogey,
            showDirectionArrow: Boolean,
            isSilent: Boolean,
            isNight: Boolean,
            showSignalMeter: Boolean = true
        ) {
            val label = RadarBandMeterRenderer.formatBogeyBandAndFrequency(
                band = bogey.band,
                frequencyGhz = bogey.frequencyGhz,
                isPrimaryHeader = false
            )
            if (freqLabelView.text != label) freqLabelView.text = label
            freqLabelView.setTextColor(
                when {
                    isSilent -> if (isNight) Color.rgb(148, 163, 184) else Color.rgb(100, 116, 139)
                    isNight -> Color.rgb(226, 232, 240)
                    else -> Color.rgb(30, 41, 59)
                }
            )

            if (showDirectionArrow && bogey.direction != RadarDirection.UNKNOWN) {
                val arrow = RadarBandMeterRenderer.compactDirectionArrow(bogey.direction)
                if (miniArrowView.text != arrow) miniArrowView.text = arrow
                miniArrowView.setTextColor(
                    if (isSilent) Color.rgb(148, 163, 184) else Color.rgb(245, 158, 11)
                )
                miniArrowView.visibility = View.VISIBLE
            } else {
                miniArrowView.visibility = View.GONE
            }

            if (showSignalMeter) {
                miniMeterView.visibility = View.VISIBLE
                miniMeterView.updateBars(
                    bars = bogey.signalBars,
                    maxBars = bogey.maxBars.coerceAtLeast(1),
                    band = bogey.band,
                    isCritical = bogey.band == RadarBand.LASER || bogey.band == RadarBand.KA,
                    isSilent = isSilent,
                    isNight = isNight
                )
            } else {
                miniMeterView.visibility = View.GONE
            }
        }
    }
}

/**
 * Dedicated Top-Left Waze / TomTom Crowd Hazard banner hosted exclusively inside
 * [TopLeftCascadingTurnStackView] below `THEN` (preserving Step 7.9.2 without modifying
 * `TurnManeuverHudView.kt`).
 *
 * Strictly renders ONLY non-radar, non-hotspot crowd alerts (`POLICE`, `Heavy Traffic`,
 * `Road Hazard`) so Waze alerts have a single on-screen home and never duplicate onto the right side.
 */
class TopLeftWazeHazardHudView(context: Context) : TopRightAlertHudView(context) {

    var onDismissWazeAlert: (() -> Unit)? = null

    private val wazeContainer: LinearLayout
    private val wazeBadgeView: TextView
    private val wazeMuteHintView: TextView
    private val wazeMoreBadgeView: TextView
    private val wazeTitleView: TextView
    private val wazeSubtitleView: TextView

    private val wazeBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val wazeMuteDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val wazeMoreDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }

    private var lastWazeNight: Boolean = true
    private var lastWazeCategory: ActiveThreatCategory = ActiveThreatCategory.HAZARD
    private var lastWazeCritical: Boolean = false
    private var lastWazeSilent: Boolean = false

    override val badgeText: String get() = wazeBadgeView.text.toString()
    override val titleText: String get() = wazeTitleView.text.toString()
    override val subtitleText: String get() = wazeSubtitleView.text.toString()
    override val moreBadgeText: String get() = wazeMoreBadgeView.text.toString()
    override val isShowingMoreBadge: Boolean get() = wazeMoreBadgeView.visibility == View.VISIBLE
    override val muteHintText: String get() = wazeMuteHintView.text.toString()
    override val isShowingMuteHint: Boolean get() = wazeMuteHintView.visibility == View.VISIBLE
    override val isShowingSilent: Boolean get() = lastWazeSilent

    init {
        hideRadarRootForSubclass()

        wazeContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val topTagRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        wazeBadgeView = TextView(context).apply {
            text = "HAZARD"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.06f
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
            background = wazeBadgeDrawable
            maxLines = 1
        }

        val spacer = View(context).apply { layoutParams = LayoutParams(0, 1, 1f) }

        wazeMuteHintView = TextView(context).apply {
            text = WAZE_DISMISS_PILL_LABEL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.04f
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = wazeMuteDrawable
            maxLines = 1
            isSingleLine = true
            visibility = View.VISIBLE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = 0
            }
        }

        wazeMoreBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            includeFontPadding = false
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = wazeMoreDrawable
            maxLines = 1
            visibility = View.GONE
        }

        topTagRow.addView(wazeBadgeView)
        topTagRow.addView(spacer)
        topTagRow.addView(wazeMuteHintView)
        topTagRow.addView(wazeMoreBadgeView)

        wazeTitleView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            isSingleLine = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3f)
            }
        }

        // Zero-footprint state/accessibility anchor so the subtype/reason renders inline inside
        // wazeTitleView's larger primary-detail font instead of stacking a tiny secondary line.
        wazeSubtitleView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, 0)
        }

        wazeContainer.addView(topTagRow)
        wazeContainer.addView(wazeTitleView)
        wazeContainer.addView(wazeSubtitleView)
        addView(wazeContainer)

        setOnClickListener {
            if (visibility == View.VISIBLE) {
                onDismissWazeAlert?.invoke()
            }
        }

        applyWazeDensityAndTypography()
        applyWazeStyling(
            isNight = true,
            category = ActiveThreatCategory.HAZARD,
            isCritical = false,
            isSilent = false
        )
    }

    var useRightSlotWidth: Boolean = false

    override val maxCardWidthPx: Int
        get() {
            val baseDp = if (useRightSlotWidth) {
                if (compactLowDpiEnabled) COMPACT_MAX_CARD_WIDTH_DP else MAX_CARD_WIDTH_DP
            } else if (compactLowDpiEnabled) {
                AutoViewportMetrics.COMPACT_LEFT_TURN_MAX_WIDTH_DP
            } else {
                AutoViewportMetrics.STANDARD_LEFT_TURN_MAX_WIDTH_DP
            }
            val mult = AutoHudTextFit.resolveTopBoxWidthMultiplier(topHudFontScaleValue)
            val desiredPx = dp(baseDp * mult)
            return if (useRightSlotWidth && viewportMaxWidthOverridePx > 0) {
                minOf(desiredPx, viewportMaxWidthOverridePx)
            } else {
                desiredPx
            }
        }
    val isSubtitleVisible: Boolean get() = wazeSubtitleView.visibility == View.VISIBLE

    override fun setCompactLowDpiMode(enabled: Boolean) {
        if (compactLowDpiEnabled == enabled) return
        compactLowDpiEnabled = enabled
        applyWazeDensityAndTypography()
    }

    override fun setTopHudFontScale(scale: Float) {
        val snapped = com.example.state.TopHudFontScale.snap(scale)
        topHudFontScaleValue = snapped
        applyWazeDensityAndTypography()
    }

    private fun applyWazeDensityAndTypography() {
        val enabled = compactLowDpiEnabled
        val fontScale = topHudFontScaleValue
        val hPad = if (enabled) dp(7f) else dp(9f)
        val vPad = if (enabled) dp(4.5f) else dp(5.5f)
        setPadding(hPad, vPad, hPad, vPad)
        AutoHudTextFit.applyScaledSingleLineText(wazeBadgeView, 11f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        AutoHudTextFit.applyScaledSingleLineText(wazeMuteHintView, 10f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        AutoHudTextFit.applyScaledSingleLineText(wazeMoreBadgeView, 10.5f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        AutoHudTextFit.applyScaledSingleLineText(wazeTitleView, 15f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        // Allow clean 2-line wrap fallback on compact SYNC 3 (<=520px || <=160 dpi) or enlarged font scale (1.15x / 1.30x)
        wazeTitleView.isSingleLine = false
        wazeTitleView.maxLines = if (enabled || fontScale >= 1.15f) 2 else 1
        wazeTitleView.ellipsize = TextUtils.TruncateAt.END
        AutoHudTextFit.applyScaledSingleLineText(wazeSubtitleView, 12f, isCompactLowDpi = enabled, topHudFontScale = fontScale)
        requestLayout()
    }

    fun updateWazeThreat(
        threat: ActiveThreatItem?,
        additionalCrowdCount: Int,
        isNight: Boolean,
        driverMode: DriverMode = DriverMode.ENTHUSIAST
    ) {
        if (threat == null || threat.isRadar || threat.isHotspot || threat.category == ActiveThreatCategory.HOTSPOT) {
            if (visibility != View.GONE) visibility = View.GONE
            return
        }
        val badgeLabel = threat.badgeLabel
        if (wazeBadgeView.text != badgeLabel) wazeBadgeView.text = badgeLabel

        // Waze banners use single-tap trip dismissal (never radar 30s timed mute countdowns).
        if (wazeMuteHintView.text != WAZE_DISMISS_PILL_LABEL) {
            wazeMuteHintView.text = WAZE_DISMISS_PILL_LABEL
        }
        if (wazeMuteHintView.visibility != View.VISIBLE) {
            wazeMuteHintView.visibility = View.VISIBLE
        }
        val desiredDismissMarginEnd = if (additionalCrowdCount > 0) dp(5f) else 0
        (wazeMuteHintView.layoutParams as? LayoutParams)?.let { lp ->
            if (lp.marginEnd != desiredDismissMarginEnd) {
                lp.marginEnd = desiredDismissMarginEnd
                wazeMuteHintView.layoutParams = lp
            }
        }

        if (additionalCrowdCount > 0) {
            val moreStr = "+$additionalCrowdCount MORE"
            if (wazeMoreBadgeView.text != moreStr) wazeMoreBadgeView.text = moreStr
            wazeMoreBadgeView.visibility = View.VISIBLE
        } else {
            wazeMoreBadgeView.visibility = View.GONE
        }

        val header = DriverModeSilo.formatThreatHeaderForMode(driverMode, threat)
        val rawSub = DriverModeSilo.formatThreatSubtitleForMode(driverMode, threat)
        val sub = com.example.state.ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
            rawText = rawSub,
            primaryHeaderOrLabel = header
        )
        val inlineReason = formatInlineWazeReason(sub)
        val inlinePrimary = formatInlineWazePrimaryText(header, inlineReason)
        if (wazeTitleView.text != inlinePrimary) wazeTitleView.text = inlinePrimary
        if (inlineReason.isNotBlank()) {
            if (wazeSubtitleView.text != inlineReason) wazeSubtitleView.text = inlineReason
            if (wazeSubtitleView.visibility != View.VISIBLE) {
                wazeSubtitleView.visibility = View.VISIBLE
            }
            contentDescription = "$badgeLabel, $inlinePrimary, Tap to dismiss"
        } else {
            if (wazeSubtitleView.text.isNotEmpty()) wazeSubtitleView.text = ""
            if (wazeSubtitleView.visibility != View.GONE) {
                wazeSubtitleView.visibility = View.GONE
            }
            contentDescription = "$badgeLabel, $header, Tap to dismiss"
        }

        applyWazeStyling(
            isNight = isNight,
            category = threat.category,
            isCritical = threat.isCritical,
            isSilent = threat.isSilent
        )
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
        }
    }

    override fun updateThreat(
        state: ActiveThreatUiState,
        isNight: Boolean,
        driverMode: DriverMode
    ) {
        val crowdThreats = state.rankedThreats.filter {
            !it.isRadar && !it.isHotspot && it.category != ActiveThreatCategory.HOTSPOT
        }
        val topCrowd = crowdThreats.firstOrNull()
        updateWazeThreat(
            threat = topCrowd,
            additionalCrowdCount = (crowdThreats.size - 1).coerceAtLeast(0),
            isNight = isNight,
            driverMode = driverMode
        )
    }

    override fun updateBanner(
        banner: ThreatBanner,
        isNight: Boolean,
        mutedRemainingSeconds: Int,
        driverMode: DriverMode
    ) {
        if (banner.isRadar || !banner.isSabreAlert) {
            if (visibility != View.GONE) visibility = View.GONE
            return
        }
        val category = when (banner.sabreAlertType) {
            SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP, SabreAlertType.CAMERA -> ActiveThreatCategory.POLICE
            else -> ActiveThreatCategory.HAZARD
        }
        val hasUnit = banner.title.contains(" ft") || banner.title.contains(" mi")
        val primaryHeader = if (banner.distanceFeet != null && !hasUnit) {
            "${banner.title} • ${ThreatDistanceFormatter.formatDistanceFeet(banner.distanceFeet)}"
        } else {
            banner.title
        }
        val synth = ActiveThreatItem(
            id = banner.id,
            category = category,
            badgeLabel = category.badgeLabel,
            shortLabel = banner.title,
            primaryHeader = primaryHeader,
            contextSubtitle = banner.subtitle,
            source = com.example.state.ActiveThreatSource.WAZE,
            distanceFeet = banner.distanceFeet,
            formattedDistance = banner.distanceFeet?.let { ThreatDistanceFormatter.formatDistanceFeet(it) },
            isSabreAlert = true,
            isSilent = banner.isSilent,
            isCritical = banner.isCritical,
            sabreAlertType = banner.sabreAlertType,
            mutedRemainingSeconds = 0
        )
        updateWazeThreat(
            threat = synth,
            additionalCrowdCount = banner.queuedAlertsCount.coerceAtLeast(0),
            isNight = isNight,
            driverMode = driverMode
        )
    }

    override fun refreshTheme(isNight: Boolean) {
        if (lastWazeNight == isNight) return
        applyWazeStyling(
            isNight = isNight,
            category = lastWazeCategory,
            isCritical = lastWazeCritical,
            isSilent = lastWazeSilent
        )
    }

    private fun applyWazeStyling(
        isNight: Boolean,
        category: ActiveThreatCategory,
        isCritical: Boolean,
        isSilent: Boolean
    ) {
        lastWazeNight = isNight
        lastWazeCategory = category
        lastWazeCritical = isCritical
        lastWazeSilent = isSilent
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        val banditGold = Color.rgb(212, 175, 55)
        val banditGlossBlack = Color.argb(246, 9, 9, 11)

        val badgeColor = when {
            isSilent -> Color.rgb(71, 85, 105)
            category == ActiveThreatCategory.POLICE -> Color.rgb(220, 38, 38)
            else -> Color.rgb(217, 119, 6)
        }
        val borderColor = when {
            isSilent -> if (isBandit) banditGold else if (isNight) Color.rgb(100, 116, 139) else Color.rgb(71, 85, 105)
            category == ActiveThreatCategory.POLICE || isCritical -> Color.rgb(239, 68, 68)
            else -> Color.rgb(245, 158, 11)
        }
        cardBackgroundDrawable.setColor(
            when {
                isBandit -> banditGlossBlack
                isNight -> Color.argb(242, 11, 17, 30)
                else -> Color.argb(248, 248, 250, 252)
            }
        )
        val strokeDp = when {
            isBandit -> 2.5f
            isCritical && !isSilent -> 1.8f
            else -> 1.3f
        }
        cardBackgroundDrawable.setStroke(dp(strokeDp).coerceAtLeast(1), borderColor)
        wazeBadgeDrawable.setColor(badgeColor)

        if (isBandit) {
            wazeMuteDrawable.setColor(Color.rgb(32, 26, 10))
            wazeMuteDrawable.setStroke(dp(1f).coerceAtLeast(1), banditGold)
            wazeMuteHintView.setTextColor(Color.rgb(254, 243, 199))
            wazeMoreDrawable.setColor(Color.rgb(43, 34, 10))
            wazeMoreDrawable.setStroke(dp(1f).coerceAtLeast(1), banditGold)
            wazeMoreBadgeView.setTextColor(banditGold)
            wazeTitleView.setTextColor(Color.WHITE)
            wazeSubtitleView.setTextColor(Color.rgb(229, 216, 176))
        } else if (isNight) {
            wazeMuteDrawable.setColor(Color.rgb(30, 41, 59))
            wazeMuteDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(100, 116, 139))
            wazeMuteHintView.setTextColor(Color.rgb(226, 232, 240))
            wazeMoreDrawable.setColor(Color.rgb(30, 41, 59))
            wazeMoreDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(71, 85, 105))
            wazeMoreBadgeView.setTextColor(Color.rgb(226, 232, 240))
            wazeTitleView.setTextColor(Color.WHITE)
            wazeSubtitleView.setTextColor(Color.rgb(203, 213, 225))
        } else {
            wazeMuteDrawable.setColor(Color.rgb(226, 232, 240))
            wazeMuteDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(100, 116, 139))
            wazeMuteHintView.setTextColor(Color.rgb(15, 23, 42))
            wazeMoreDrawable.setColor(Color.rgb(226, 232, 240))
            wazeMoreDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(100, 116, 139))
            wazeMoreBadgeView.setTextColor(Color.rgb(15, 23, 42))
            wazeTitleView.setTextColor(Color.rgb(15, 23, 42))
            wazeSubtitleView.setTextColor(Color.rgb(51, 65, 85))
        }
    }

    companion object {
        const val WAZE_DISMISS_PILL_LABEL: String = "DISMISS"

        private val MINOR_CONNECTOR_WORDS = setOf(
            "a", "an", "and", "at", "by", "for", "in", "of", "on", "or", "the", "to", "with"
        )

        /**
         * Normalizes a Waze alert subtype/reason into clean title-cased inline copy
         * (e.g., `"Turn closed"` -> `"Turn Closed"`, `"Object on road"` -> `"Object on Road"`).
         */
        fun formatInlineWazeReason(rawReason: String?): String {
            val trimmed = rawReason?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            return trimmed
                .split("•")
                .mapNotNull { part ->
                    val seg = part.trim()
                    if (seg.isEmpty()) return@mapNotNull null
                    val words = seg.split(Regex("\\s+"))
                    words.mapIndexed { idx, word ->
                        val hasAllUpperAcronym = word.length in 2..6 &&
                            word.any { it.isLetter() } &&
                            word.all { !it.isLetter() || it.isUpperCase() }
                        val lower = word.lowercase(Locale.US)
                        when {
                            hasAllUpperAcronym -> word
                            idx > 0 && lower in MINOR_CONNECTOR_WORDS -> lower
                            word.firstOrNull()?.isLowerCase() == true ->
                                word.replaceFirstChar { ch ->
                                    if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
                                }
                            else -> word
                        }
                    }.joinToString(" ")
                }
                .joinToString(" • ")
        }

        /**
         * Formats the Waze primary banner line with the subtype/reason rendered inline to the
         * right of the distance (e.g., `"0.9 mi • Turn Closed"` or `"Road Closed • 0.9 mi • Turn Closed"`).
         */
        fun formatInlineWazePrimaryText(header: String, subtitle: String?): String {
            val cleanHeader = header.trim()
            val cleanReason = formatInlineWazeReason(subtitle)
            if (cleanReason.isBlank()) return cleanHeader
            if (cleanHeader.isBlank()) return cleanReason
            if (cleanHeader.contains(cleanReason, ignoreCase = true)) return cleanHeader
            return "$cleanHeader • $cleanReason"
        }
    }
}
