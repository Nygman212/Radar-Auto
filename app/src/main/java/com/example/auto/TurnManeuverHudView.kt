package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.service.DirectionProgressFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.EtaStabilizer
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.RadarHudSettings
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Mode for the single compact secondary turn preview pill rendered directly beneath
 * the top-left primary turn container on Android Auto.
 */
enum class SecondaryTurnPillMode(
    val badgeLabel: String,
    val borderColorArgb: Int,
    val badgeBackgroundArgb: Int
) {
    /**
     * Stage 1 (Pre-Gate Lookahead Window): Immediate maneuver (Step 0) is outside the primary
     * turn banner gate (> 1.5 mi highway / > 750 ft surface) but inside the active Highway
     * (3.0 mi default) or City (0.5 mi default) Pre-Gate Lookahead distance.
     */
    NEXT(
        badgeLabel = "NEXT",
        borderColorArgb = Color.rgb(56, 189, 248), // #38BDF8
        badgeBackgroundArgb = Color.rgb(2, 132, 199)
    ),

    /**
     * Stage 2 (Primary Banner Active + Compound Turn Cascade): Step 0 is active in the primary
     * banner and Step 1 is within the active Highway (0.5 mi default) or City (0.15 mi / ~800 ft
     * default) Compound Turn Gap.
     */
    THEN(
        badgeLabel = "THEN",
        borderColorArgb = Color.rgb(71, 85, 105), // #475569
        badgeBackgroundArgb = Color.rgb(51, 65, 85)
    )
}

/**
 * 3-stage cascading visibility state for the top-left Android Auto navigation stack.
 */
enum class CascadingTurnHudStage {
    /** Stage 0: Far cruise (> pre-gate lookahead) or no active route — both boxes hidden. */
    STAGE_0_HIDDEN,

    /** Stage 1: Within pre-gate lookahead window but outside primary gate — only secondary `NEXT` pill shown. */
    STAGE_1_PRE_GATE_NEXT,

    /** Stage 2A: Within primary gate; Step 1 is absent or beyond compound turn gap — only primary box shown. */
    STAGE_2_PRIMARY_ONLY,

    /** Stage 2B: Within primary gate and Step 1 is within compound turn gap — primary box + secondary `THEN` pill shown. */
    STAGE_2_PRIMARY_WITH_THEN
}

/**
 * Immutable UI state for the single compact secondary preview pill (`NEXT` or `THEN`).
 */
data class SecondaryTurnPillState(
    val mode: SecondaryTurnPillMode,
    val badgeLabel: String = mode.badgeLabel,
    val maneuverDirection: ManeuverDirection,
    val distanceText: String,
    val distanceMeters: Int,
    val roadOrExitText: String,
    val exitNumber: String? = null,
    val isHighwayContext: Boolean = false
)

/**
 * Deterministic cascading evaluation result for the top-left Android Auto turn stack.
 */
data class CascadingTurnHudDecision(
    val stage: CascadingTurnHudStage,
    val showPrimaryBanner: Boolean,
    val secondaryPill: SecondaryTurnPillState?,
    val isHighwayContext: Boolean,
    val primaryGateMeters: Int,
    val preGateLookaheadMeters: Int,
    val compoundGapMeters: Int
) {
    val showSecondaryPill: Boolean get() = secondaryPill != null
    val isAnyBoxVisible: Boolean get() = showPrimaryBanner || showSecondaryPill
}

/**
 * Pure, deterministic evaluator for the 2-tier cascading top-left Android Auto turn stack.
 *
 * Enforces:
 * - At most ONE compact secondary preview pill beneath the primary turn banner (never two).
 * - Stage 0 (Far Cruise / No Route): Both primary and secondary boxes hidden.
 * - Stage 1 (Pre-Gate Lookahead Window): Primary turn banner hidden while compact secondary pill
 *   labeled `NEXT` displays Step 0's maneuver arrow, live countdown distance, and target street/exit.
 * - Stage 2 (Primary Banner Active + Compound Turn Cascade): Primary turn banner displays Step 0;
 *   if Step 1's step-to-step distance after Step 0 is at or below the active Highway Compound Turn Gap
 *   (`0.5 mi` default) or City Compound Turn Gap (`0.15 mi` / `~800 ft` default), the secondary pill
 *   immediately populates as `THEN` with Step 1's arrow, `"in <distance>"` gap, and target street/exit.
 */
object CascadingTurnPreviewEvaluator {
    private const val METERS_PER_MILE = 1609.344
    private const val FEET_PER_METER = 3.2808399

    fun isHighwayManeuverContext(
        step: NavStepPreview,
        drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY
    ): Boolean {
        if (step.isHighwayRoad) return true
        if (drivingEnvironmentMode == DrivingEnvironmentMode.HIGHWAY) return true
        if (!step.exitNumber.isNullOrBlank()) return true
        return when (step.maneuverDirection) {
            ManeuverDirection.RAMP_LEFT,
            ManeuverDirection.RAMP_RIGHT,
            ManeuverDirection.MERGE,
            ManeuverDirection.MERGE_LEFT,
            ManeuverDirection.MERGE_RIGHT -> true
            else -> false
        }
    }

    fun formatGapDistance(distanceMeters: Int): String {
        val meters = distanceMeters.coerceAtLeast(0)
        return if (meters >= TurnManeuverHudView.FEET_SWITCH_THRESHOLD_METERS) {
            val miles = meters / METERS_PER_MILE
            String.format(Locale.US, "in %.1f mi", miles)
        } else {
            val rawFeet = (meters * FEET_PER_METER).roundToInt()
            val roundedFeet = when {
                rawFeet < 40 -> maxOf(10, ((rawFeet + 5) / 10) * 10)
                rawFeet < 150 -> ((rawFeet + 5) / 10) * 10
                rawFeet < 500 -> ((rawFeet + 12) / 25) * 25
                else -> ((rawFeet + 25) / 50) * 50
            }
            "in $roundedFeet ft"
        }
    }

    fun formatSecondaryTargetText(
        roadName: String,
        instruction: String,
        exitNumber: String?,
        maneuverDirection: ManeuverDirection
    ): String {
        val cleanExit = exitNumber?.trim()?.takeIf { it.isNotBlank() }
        val cleanRoad = TurnManeuverHudView.deduplicateRoadDisplay(
            roadName.trim().ifBlank { instruction.trim() }
        )
        return when {
            cleanRoad.isNotBlank() -> cleanRoad
            cleanExit != null -> "EXIT ${cleanExit.uppercase(Locale.US)}"
            else -> maneuverDirection.shortLabel
        }
    }

    fun resolveNextStep(
        step: NavStepPreview,
        activeRoutePlan: OpenRoutePlan? = null,
        activeRouteStepIndex: Int = 0
    ): NextNavStepPreview? {
        val direct = step.nextStep
        if (direct != null &&
            (direct.roadName.isNotBlank() ||
                direct.instruction.isNotBlank() ||
                !direct.exitNumber.isNullOrBlank())
        ) {
            return direct
        }
        val fallbackStep = activeRoutePlan?.steps?.getOrNull(activeRouteStepIndex + 1) ?: return null
        if (fallbackStep.roadName.isBlank() &&
            fallbackStep.instruction.isBlank() &&
            fallbackStep.exitNumber.isNullOrBlank()
        ) {
            return null
        }
        return NextNavStepPreview(
            instruction = fallbackStep.instruction,
            roadName = fallbackStep.roadName,
            distanceMeters = fallbackStep.distanceMeters,
            maneuverDirection = fallbackStep.maneuverDirection,
            exitNumber = fallbackStep.exitNumber
        )
    }

    fun evaluate(
        step: NavStepPreview?,
        hasActiveRoute: Boolean = step != null,
        drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
        driverMode: DriverMode = DriverMode.STANDARD,
        settings: RadarHudSettings = RadarHudSettings(),
        highwayPrimaryGateMiles: Float = settings.tbtHighwayAdvanceMiles,
        cityPrimaryGateFeet: Int = settings.tbtSurfaceAdvanceFeet,
        activeRoutePlan: OpenRoutePlan? = null,
        activeRouteStepIndex: Int = 0
    ): CascadingTurnHudDecision {
        val tolerances = DriverModeSilo.resolveEffectiveTurnPreviewTolerances(
            mode = driverMode,
            settings = settings
        )
        val isHighway = if (step != null) {
            isHighwayManeuverContext(step, drivingEnvironmentMode)
        } else {
            drivingEnvironmentMode == DrivingEnvironmentMode.HIGHWAY
        }
        val primaryGateMeters = TurnManeuverHudView.laneGuidanceThresholdMeters(
            isHighwayRoad = isHighway,
            highwayAdvanceMiles = highwayPrimaryGateMiles,
            surfaceAdvanceFeet = cityPrimaryGateFeet
        )
        val preGateLookaheadMiles = if (isHighway) {
            tolerances.highwayPreGateLookaheadMiles
        } else {
            tolerances.cityPreGateLookaheadMiles
        }
        val preGateLookaheadMeters = (preGateLookaheadMiles * METERS_PER_MILE)
            .roundToInt()
            .coerceAtLeast(primaryGateMeters)
        val compoundGapMiles = if (isHighway) {
            tolerances.highwayCompoundTurnGapMiles
        } else {
            tolerances.cityCompoundTurnGapMiles
        }
        val compoundGapMeters = (compoundGapMiles * METERS_PER_MILE)
            .roundToInt()
            .coerceAtLeast(1)

        if (!hasActiveRoute || step == null) {
            return CascadingTurnHudDecision(
                stage = CascadingTurnHudStage.STAGE_0_HIDDEN,
                showPrimaryBanner = false,
                secondaryPill = null,
                isHighwayContext = isHighway,
                primaryGateMeters = primaryGateMeters,
                preGateLookaheadMeters = preGateLookaheadMeters,
                compoundGapMeters = compoundGapMeters
            )
        }

        if (step.isRecalculating) {
            return CascadingTurnHudDecision(
                stage = CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY,
                showPrimaryBanner = true,
                secondaryPill = null,
                isHighwayContext = isHighway,
                primaryGateMeters = primaryGateMeters,
                preGateLookaheadMeters = preGateLookaheadMeters,
                compoundGapMeters = compoundGapMeters
            )
        }

        val distanceMeters = step.distanceMeters.coerceAtLeast(0)

        // Stage 0: Outside pre-gate lookahead window -> keep both primary and secondary hidden.
        if (distanceMeters > preGateLookaheadMeters) {
            return CascadingTurnHudDecision(
                stage = CascadingTurnHudStage.STAGE_0_HIDDEN,
                showPrimaryBanner = false,
                secondaryPill = null,
                isHighwayContext = isHighway,
                primaryGateMeters = primaryGateMeters,
                preGateLookaheadMeters = preGateLookaheadMeters,
                compoundGapMeters = compoundGapMeters
            )
        }

        // Stage 1: Outside primary turn gate (> 1.5 mi highway / > 750 ft surface) but inside
        // Pre-Gate Lookahead window -> hide primary box, show compact secondary `NEXT` pill.
        if (distanceMeters > primaryGateMeters) {
            val cleanExit = step.exitNumber?.trim()?.takeIf { it.isNotBlank() }
            val nextPill = SecondaryTurnPillState(
                mode = SecondaryTurnPillMode.NEXT,
                badgeLabel = SecondaryTurnPillMode.NEXT.badgeLabel,
                maneuverDirection = step.maneuverDirection,
                distanceText = TurnManeuverHudView.formatCountdownDistance(distanceMeters),
                distanceMeters = distanceMeters,
                roadOrExitText = formatSecondaryTargetText(
                    roadName = step.roadName,
                    instruction = step.instruction,
                    exitNumber = cleanExit,
                    maneuverDirection = step.maneuverDirection
                ),
                exitNumber = cleanExit,
                isHighwayContext = isHighway
            )
            return CascadingTurnHudDecision(
                stage = CascadingTurnHudStage.STAGE_1_PRE_GATE_NEXT,
                showPrimaryBanner = false,
                secondaryPill = nextPill,
                isHighwayContext = isHighway,
                primaryGateMeters = primaryGateMeters,
                preGateLookaheadMeters = preGateLookaheadMeters,
                compoundGapMeters = compoundGapMeters
            )
        }

        // Stage 2: Step 0 is inside the primary turn banner gate -> promote Step 0 to primary banner
        // and inspect Step 1 for compound turn cascade (`THEN`).
        val nextStep = resolveNextStep(
            step = step,
            activeRoutePlan = activeRoutePlan,
            activeRouteStepIndex = activeRouteStepIndex
        )
        if (nextStep != null) {
            val stepGapMeters = nextStep.distanceMeters.coerceAtLeast(0)
            if (stepGapMeters <= compoundGapMeters) {
                val cleanNextExit = nextStep.exitNumber?.trim()?.takeIf { it.isNotBlank() }
                val thenPill = SecondaryTurnPillState(
                    mode = SecondaryTurnPillMode.THEN,
                    badgeLabel = SecondaryTurnPillMode.THEN.badgeLabel,
                    maneuverDirection = nextStep.maneuverDirection,
                    distanceText = formatGapDistance(stepGapMeters),
                    distanceMeters = stepGapMeters,
                    roadOrExitText = formatSecondaryTargetText(
                        roadName = nextStep.roadName,
                        instruction = nextStep.instruction,
                        exitNumber = cleanNextExit,
                        maneuverDirection = nextStep.maneuverDirection
                    ),
                    exitNumber = cleanNextExit,
                    isHighwayContext = nextStep.isHighwayRoad ?: isHighway
                )
                return CascadingTurnHudDecision(
                    stage = CascadingTurnHudStage.STAGE_2_PRIMARY_WITH_THEN,
                    showPrimaryBanner = true,
                    secondaryPill = thenPill,
                    isHighwayContext = isHighway,
                    primaryGateMeters = primaryGateMeters,
                    preGateLookaheadMeters = preGateLookaheadMeters,
                    compoundGapMeters = compoundGapMeters
                )
            }
        }

        return CascadingTurnHudDecision(
            stage = CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY,
            showPrimaryBanner = true,
            secondaryPill = null,
            isHighwayContext = isHighway,
            primaryGateMeters = primaryGateMeters,
            preGateLookaheadMeters = preGateLookaheadMeters,
            compoundGapMeters = compoundGapMeters
        )
    }
}

/**
 * Top-right Android Auto turn-by-turn maneuver countdown HUD card stacked cleanly
 * ABOVE DrivingSessionPanelView and flush-aligned to the right edge of the viewport.
 *
 * Includes:
 * - Road-class-aware Lane Choice Indicators rendered directly ABOVE the main turn directional arrow
 *   (1.5 miles / 2,414 m on Highways & Controlled-Access roads; 750 ft / 229 m on surface streets).
 * - Crisp directional maneuver arrow + enlarged countdown distance (mi -> ft) + Highway Exit badge
 *   (e.g. "EXIT 14B") + stabilized traffic-aware ETA chip.
 * - Animated horizontal direction progress bar (Cyan -> Amber within 500 ft).
 * - Prominent high-contrast Current Road Name directly underneath the turn instruction & progress bar,
 *   paired with a one-tap >=48dp "END TRIP" quick-action button.
 */
class TurnManeuverHudView(context: Context) : LinearLayout(context) {

    companion object {
        const val VISIBILITY_THRESHOLD_METERS: Int = 2414 // 1.5 miles
        const val FEET_SWITCH_THRESHOLD_METERS: Int = 322 // ~0.20 miles (1,056 ft)
        const val IMMINENT_TURN_FEET: Int = 500
        const val HIGHWAY_LANE_GUIDANCE_MAX_METERS: Int = 2_414 // 1.5 miles (7,920 ft)
        const val SURFACE_LANE_GUIDANCE_MAX_METERS: Int = 229 // 750 ft
        const val LANE_GUIDANCE_MAX_METERS: Int = SURFACE_LANE_GUIDANCE_MAX_METERS
        private const val METERS_PER_MILE = 1609.344
        private const val FEET_PER_METER = 3.2808399

        fun shouldShowForStep(step: NavStepPreview?): Boolean {
            if (step == null) return false
            if (step.isRecalculating) return true
            if (!step.maneuverDirection.isActionableTurn) return false
            return step.distanceMeters in 0..VISIBILITY_THRESHOLD_METERS
        }

        fun shouldShowForActiveRoute(step: NavStepPreview?): Boolean = step != null

        fun formatGapDistance(distanceMeters: Int): String =
            CascadingTurnPreviewEvaluator.formatGapDistance(distanceMeters)

        fun evaluateCascadingTurnHud(
            step: NavStepPreview?,
            hasActiveRoute: Boolean = step != null,
            drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            driverMode: DriverMode = DriverMode.STANDARD,
            settings: RadarHudSettings = RadarHudSettings(),
            highwayPrimaryGateMiles: Float = settings.tbtHighwayAdvanceMiles,
            cityPrimaryGateFeet: Int = settings.tbtSurfaceAdvanceFeet,
            activeRoutePlan: OpenRoutePlan? = null,
            activeRouteStepIndex: Int = 0
        ): CascadingTurnHudDecision = CascadingTurnPreviewEvaluator.evaluate(
            step = step,
            hasActiveRoute = hasActiveRoute,
            drivingEnvironmentMode = drivingEnvironmentMode,
            driverMode = driverMode,
            settings = settings,
            highwayPrimaryGateMiles = highwayPrimaryGateMiles,
            cityPrimaryGateFeet = cityPrimaryGateFeet,
            activeRoutePlan = activeRoutePlan,
            activeRouteStepIndex = activeRouteStepIndex
        )

        fun laneGuidanceThresholdMeters(
            isHighwayRoad: Boolean,
            highwayAdvanceMiles: Float = 1.5f,
            surfaceAdvanceFeet: Int = 750
        ): Int {
            return if (isHighwayRoad) {
                (highwayAdvanceMiles.coerceIn(0.5f, 3.0f) * METERS_PER_MILE).roundToInt()
            } else {
                (surfaceAdvanceFeet.coerceIn(300, 1500) / FEET_PER_METER).roundToInt()
            }
        }

        fun shouldShowLaneGuidance(
            step: NavStepPreview?,
            highwayAdvanceMiles: Float = 1.5f,
            surfaceAdvanceFeet: Int = 750
        ): Boolean {
            if (step == null || step.isRecalculating) return false
            if (step.laneGuidance.isEmpty()) return false
            val maxMeters = laneGuidanceThresholdMeters(
                isHighwayRoad = step.isHighwayRoad,
                highwayAdvanceMiles = highwayAdvanceMiles,
                surfaceAdvanceFeet = surfaceAdvanceFeet
            )
            return step.distanceMeters in 0..maxMeters
        }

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

        private val MANEUVER_PREFIX_REGEX = Regex(
            """^(?:continue|stay|keep|follow|proceed|head\s+(?:north|south|east|west|northeast|northwest|southeast|southwest)|turn\s+(?:slight\s+|sharp\s+)?(?:left|right)|bear\s+(?:left|right)|merge|take\s+exit\s+\S+)\s+(?:on|onto|toward|towards|via)\s+""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Normalizes road strings so identical or redundant primary/current road labels
         * (e.g. "I-287 E • Cross Westchester Expy E" repeated on two consecutive lines)
         * are detected reliably regardless of punctuation, bullets, maneuver prefixes, or casing.
         */
        internal fun normalizeRoadKey(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val stripped = raw.trim().replace(MANEUVER_PREFIX_REGEX, "")
            return stripped
                .lowercase(Locale.US)
                .replace(Regex("""[^a-z0-9]+"""), " ")
                .trim()
        }

        /**
         * Deduplicates repeated compound road segments separated by bullets/slashes
         * (e.g., "I-287 E • I-287 E" -> "I-287 E").
         */
        fun deduplicateRoadDisplay(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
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
                val clean = part.trim()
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
            // Suppress redundant secondary label when the primary road already contains it cleanly
            if (s.length >= 4 && p.contains(s)) return true
            if (p.length >= 4 && s.contains(p)) return true
            // Handle reordered multi-part aliases (e.g., "I-287 E • Cross Westchester Expy E" vs "Cross Westchester Expy E • I-287 E")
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
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val arrowColumn: LinearLayout
    private val laneGuidanceStripView: LaneGuidanceStripView
    private val arrowView: ManeuverArrowView
    private val distanceView: TextView
    private val exitBadgeView: TextView
    private val actionView: TextView
    private val etaDividerView: View
    private val etaContainer: LinearLayout
    private val etaView: TextView
    private val etaRemainingDistanceView: TextView
    private val roadView: TextView
    private val nowTravelingView: TextView
    private val directionProgressBar: DirectionProgressBarView
    private val footerRow: LinearLayout
    private val footerLeftColumn: LinearLayout
    private val currentRoadNameView: TextView
    private val endTripButtonView: TextView
    private var compactTopBarMode: Boolean = false
    private var isCompactLowDpiMode: Boolean = false
    val isCompactTopBarMode: Boolean get() = compactTopBarMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode

    private val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16f).toFloat()
    }
    private val exitBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val actionBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val etaBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }
    private val endTripButtonDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }

    private var lastIsNight: Boolean? = null
    private var lastIsImminent: Boolean = false
    private var lastRecalculating: Boolean = false
    private var lastDirection: ManeuverDirection = ManeuverDirection.STRAIGHT

    val distanceText: String get() = distanceView.text.toString()
    val exitBadgeText: String get() = exitBadgeView.text.toString()
    val isExitBadgeVisible: Boolean get() = exitBadgeView.visibility == View.VISIBLE
    val actionText: String get() = actionView.text.toString()
    val roadText: String get() = roadView.text.toString()
    val currentRoadText: String get() = currentRoadNameView.text.toString()
    val isCurrentRoadVisible: Boolean get() = currentRoadNameView.visibility == View.VISIBLE
    val currentRoadTextSizeSp: Float
        get() {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f)
            return currentRoadNameView.textSize / (dm.density * fontScale)
        }
    val endTripButtonText: String get() = endTripButtonView.text.toString()
    val endTripButtonTextColor: Int get() = endTripButtonView.currentTextColor
    val isEndTripButtonVisible: Boolean get() = endTripButtonView.visibility == View.VISIBLE

    /**
     * Verifies after measure/layout that the horizontal maneuver progress bar terminates strictly
     * to the left of the END TRIP button without clipping or overlapping behind it.
     */
    fun isProgressBarLeftOfEndTrip(): Boolean {
        if (directionProgressBar.width <= 0 || endTripButtonView.width <= 0) return false
        val progressRightInFooter = footerLeftColumn.left + directionProgressBar.right
        return progressRightInFooter <= endTripButtonView.left
    }
    val etaText: String get() = etaView.text.toString()
    val etaClockText: String get() = etaView.text.toString()
    val etaRemainingDistanceText: String get() = etaRemainingDistanceView.text.toString()
    val etaTextSizeSp: Float
        get() {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f)
            return etaView.textSize / (dm.density * fontScale)
        }
    val isEtaBlockVisible: Boolean get() = etaContainer.visibility == View.VISIBLE
    val isLaneGuidanceVisible: Boolean get() = laneGuidanceStripView.visibility == View.VISIBLE
    val renderedLaneCount: Int get() = laneGuidanceStripView.laneCount
    val nowTravelingText: String get() = nowTravelingView.text.toString()
    val progressFraction: Float get() = directionProgressBar.progress

    init {
        orientation = VERTICAL
        setPadding(dp(13f), dp(10f), dp(14f), dp(10f))
        elevation = dp(6f).toFloat()

        val mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Left column: Lane-Choice Indicator strip directly ABOVE the main directional turn arrow
        arrowColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(10f)
            }
        }

        laneGuidanceStripView = LaneGuidanceStripView(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(26f)
            ).apply {
                bottomMargin = dp(4f)
            }
        }

        arrowView = ManeuverArrowView(context).apply {
            layoutParams = LayoutParams(dp(46f), dp(46f))
        }

        arrowColumn.addView(laneGuidanceStripView)
        arrowColumn.addView(arrowView)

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
            textSize = 22f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }

        exitBadgeView = TextView(context).apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        actionView = TextView(context).apply {
            text = "TURN RIGHT"
            textSize = 11.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        etaDividerView = View(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(dp(1f).coerceAtLeast(1), dp(40f)).apply {
                marginStart = dp(8f)
                marginEnd = dp(8f)
            }
        }

        etaView = TextView(context).apply {
            text = ""
            textSize = 19.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
            includeFontPadding = false
        }

        etaRemainingDistanceView = TextView(context).apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
            includeFontPadding = false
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
            textSize = 15f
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

        // Kept updated for telemetry queries while current road is rendered prominently below
        // the turn instruction and progress bar in currentRoadNameView.
        nowTravelingView = TextView(context).apply {
            text = "Now traveling on route"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }

        directionProgressBar = DirectionProgressBarView(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(4f)
            ).apply {
                marginStart = dp(4f)
                marginEnd = dp(4f)
            }
        }

        // Footer directly beneath next-turn instruction:
        // Left (weight=1): Constrained progress bar + optional distinct Current Road Name,
        //   guaranteed to terminate cleanly to the left of END TRIP without clipping behind it.
        // Right: One-tap >=48dp "END TRIP" quick-action button with crisp white (#FFFFFF) label.
        footerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        footerLeftColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10f)
            }
        }

        currentRoadNameView = TextView(context).apply {
            text = ""
            textSize = 18.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(5f)
            }
        }

        footerLeftColumn.addView(directionProgressBar)
        footerLeftColumn.addView(currentRoadNameView)

        endTripButtonView = TextView(context).apply {
            text = "END TRIP"
            textSize = 13f
            letterSpacing = 0.04f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            minHeight = dp(48f)
            minWidth = dp(88f)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            contentDescription = "End trip early"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        footerRow.addView(footerLeftColumn)
        footerRow.addView(endTripButtonView)

        topRow.addView(distanceView)
        topRow.addView(exitBadgeView)
        topRow.addView(actionView)
        textColumn.addView(topRow)
        textColumn.addView(roadView)

        mainRow.addView(arrowColumn)
        mainRow.addView(textColumn)
        mainRow.addView(etaDividerView)
        mainRow.addView(etaContainer)

        background = cardBackgroundDrawable
        exitBadgeView.background = exitBadgeDrawable
        exitBadgeView.setTextColor(Color.WHITE)
        actionView.background = actionBadgeDrawable
        actionView.setTextColor(Color.WHITE)
        etaContainer.background = etaBadgeDrawable
        endTripButtonView.background = endTripButtonDrawable
        endTripButtonView.setTextColor(Color.WHITE)

        addView(mainRow)
        addView(nowTravelingView)
        addView(footerRow)

        applyStyling(isNight = true, imminent = false, recalculating = false)
    }

    /**
     * Enables compact/low-DPI 1.2x text enlargement with tightened 5-6dp card padding and
     * single-line auto-fit sizing so turn telemetry never clips on 800x480 SYNC 3 displays.
     */
    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        applyDensityTypographyAndPadding()
    }

    /**
     * Switches between the standalone vertical card layout and the slim side-by-side horizontal
     * top bar layout so Navigation and Driving Session share one compact top row without
     * obstructing the center of the portrait map.
     */
    fun setCompactTopBarMode(compact: Boolean) {
        if (compactTopBarMode == compact) return
        compactTopBarMode = compact
        applyDensityTypographyAndPadding()
    }

    private fun applyDensityTypographyAndPadding() {
        val compact = compactTopBarMode
        val lowDpi = isCompactLowDpiMode
        if (compact) {
            if (lowDpi) {
                setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
            } else {
                setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
            }
            (arrowColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 5f else 7f)
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(36f)
                height = dp(36f)
            }
            (laneGuidanceStripView.layoutParams as? LayoutParams)?.apply {
                height = dp(20f)
                bottomMargin = dp(2f)
            }
            AutoHudTextFit.applyScaledSingleLineText(distanceView, 17.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(exitBadgeView, 11f, lowDpi)
            exitBadgeView.setPadding(dp(5f), dp(2f), dp(5f), dp(2f))
            AutoHudTextFit.applyScaledSingleLineText(actionView, 10.5f, lowDpi)
            actionView.setPadding(dp(5f), dp(2f), dp(5f), dp(2f))
            (etaDividerView.layoutParams as? LayoutParams)?.apply {
                height = dp(28f)
                marginStart = dp(5f)
                marginEnd = dp(5f)
            }
            etaContainer.setPadding(dp(if (lowDpi) 5f else 6f), dp(3f), dp(if (lowDpi) 5f else 6f), dp(3f))
            AutoHudTextFit.applyScaledSingleLineText(etaView, 15f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(etaRemainingDistanceView, 10.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(roadView, 13.5f, lowDpi)
            (directionProgressBar.layoutParams as? LayoutParams)?.apply {
                height = dp(4f)
                topMargin = 0
                marginStart = dp(4f)
                marginEnd = dp(4f)
            }
            (footerRow.layoutParams as? LayoutParams)?.topMargin = dp(4f)
            (footerLeftColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 6f else 8f)
            (currentRoadNameView.layoutParams as? LayoutParams)?.topMargin = dp(3f)
            AutoHudTextFit.applyScaledSingleLineText(currentRoadNameView, 14.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(endTripButtonView, 11.5f, lowDpi)
            endTripButtonView.minHeight = dp(48f)
            endTripButtonView.minWidth = dp(74f)
            endTripButtonView.setPadding(dp(if (lowDpi) 7f else 9f), dp(5f), dp(if (lowDpi) 7f else 9f), dp(5f))
        } else {
            if (lowDpi) {
                setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
            } else {
                setPadding(dp(13f), dp(10f), dp(14f), dp(10f))
            }
            (arrowColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 6f else 10f)
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(46f)
                height = dp(46f)
            }
            (laneGuidanceStripView.layoutParams as? LayoutParams)?.apply {
                height = dp(26f)
                bottomMargin = dp(4f)
            }
            AutoHudTextFit.applyScaledSingleLineText(distanceView, 22f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(exitBadgeView, 12.5f, lowDpi)
            exitBadgeView.setPadding(dp(if (lowDpi) 5f else 7f), dp(2.5f), dp(if (lowDpi) 5f else 7f), dp(2.5f))
            AutoHudTextFit.applyScaledSingleLineText(actionView, 11.5f, lowDpi)
            actionView.setPadding(dp(if (lowDpi) 5f else 7f), dp(2.5f), dp(if (lowDpi) 5f else 7f), dp(2.5f))
            (etaDividerView.layoutParams as? LayoutParams)?.apply {
                height = dp(40f)
                marginStart = dp(if (lowDpi) 5f else 8f)
                marginEnd = dp(if (lowDpi) 5f else 8f)
            }
            etaContainer.setPadding(dp(if (lowDpi) 6f else 9f), dp(4f), dp(if (lowDpi) 6f else 9f), dp(4f))
            AutoHudTextFit.applyScaledSingleLineText(etaView, 19.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(etaRemainingDistanceView, 12.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(roadView, 15f, lowDpi)
            (directionProgressBar.layoutParams as? LayoutParams)?.apply {
                height = dp(4f)
                topMargin = 0
                marginStart = dp(4f)
                marginEnd = dp(4f)
            }
            (footerRow.layoutParams as? LayoutParams)?.topMargin = dp(if (lowDpi) 4f else 6f)
            (footerLeftColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 6f else 10f)
            (currentRoadNameView.layoutParams as? LayoutParams)?.topMargin = dp(if (lowDpi) 3f else 5f)
            AutoHudTextFit.applyScaledSingleLineText(currentRoadNameView, 18.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(endTripButtonView, 13f, lowDpi)
            endTripButtonView.minHeight = dp(48f)
            endTripButtonView.minWidth = dp(88f)
            endTripButtonView.setPadding(dp(if (lowDpi) 8f else 12f), dp(6f), dp(if (lowDpi) 8f else 12f), dp(6f))
        }
        requestLayout()
    }

    fun updateManeuver(
        step: NavStepPreview,
        isNight: Boolean,
        bearingDeg: Double? = null,
        currentRoadName: String? = null,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750
    ) {
        val imminent = !step.isRecalculating && isImminent(step.distanceMeters)
        lastDirection = step.maneuverDirection
        arrowView.setDirection(step.maneuverDirection)

        val showLanes = shouldShowLaneGuidance(
            step = step,
            highwayAdvanceMiles = highwayAdvanceMiles,
            surfaceAdvanceFeet = surfaceAdvanceFeet
        )
        if (showLanes) {
            laneGuidanceStripView.updateLanes(
                lanes = step.laneGuidance,
                isNight = isNight,
                imminent = imminent
            )
            if (laneGuidanceStripView.visibility != View.VISIBLE) {
                laneGuidanceStripView.visibility = View.VISIBLE
            }
        } else if (laneGuidanceStripView.visibility != View.GONE) {
            laneGuidanceStripView.updateLanes(emptyList(), isNight = isNight, imminent = imminent)
            laneGuidanceStripView.visibility = View.GONE
        }

        val nextExitNumber = if (!step.isRecalculating) {
            step.exitNumber?.trim()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        if (nextExitNumber != null) {
            val badgeText = "EXIT ${nextExitNumber.uppercase(Locale.US)}"
            if (exitBadgeView.text != badgeText) exitBadgeView.text = badgeText
            if (exitBadgeView.visibility != View.VISIBLE) exitBadgeView.visibility = View.VISIBLE
        } else {
            if (exitBadgeView.text.isNotEmpty()) exitBadgeView.text = ""
            if (exitBadgeView.visibility != View.GONE) exitBadgeView.visibility = View.GONE
        }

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
            nextRoad = deduplicateRoadDisplay(step.roadName.ifBlank { step.instruction })
        }
        if (distanceView.text != nextDistance) distanceView.text = nextDistance
        if (actionView.text != nextAction) actionView.text = nextAction
        if (roadView.text != nextRoad) roadView.text = nextRoad

        val hasRemainingTrip = !step.isRecalculating && (step.remainingMeters > 0 || step.remainingSeconds > 0)
        val nextArrivalClock = if (hasRemainingTrip) {
            EtaStabilizer.formatArrivalClockTime(
                remainingSeconds = step.remainingSeconds,
                remainingMeters = step.remainingMeters,
                is24Hour = android.text.format.DateFormat.is24HourFormat(context)
            )
        } else {
            ""
        }
        val nextRemainingDuration = if (hasRemainingTrip) {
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
        val nextRemainingSummary = listOf(nextRemainingDuration, nextRemainingDist)
            .filter { it.isNotBlank() }
            .joinToString(" • ")

        if (nextArrivalClock.isNotBlank()) {
            if (etaView.text != nextArrivalClock) etaView.text = nextArrivalClock
            if (etaContainer.visibility != View.VISIBLE) etaContainer.visibility = View.VISIBLE
            if (etaDividerView.visibility != View.VISIBLE) etaDividerView.visibility = View.VISIBLE
            if (nextRemainingSummary.isNotBlank()) {
                if (etaRemainingDistanceView.text != nextRemainingSummary) {
                    etaRemainingDistanceView.text = nextRemainingSummary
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

        val roadForNowTraveling = currentRoadName?.trim()?.takeIf { it.isNotBlank() }
            ?: step.roadName.trim().takeIf { it.isNotBlank() }
        val nextNowTraveling = DirectionProgressFormatter.formatNowTraveling(
            bearingDeg = bearingDeg,
            roadName = roadForNowTraveling
        )
        if (nowTravelingView.text != nextNowTraveling) {
            nowTravelingView.text = nextNowTraveling
        }

        // Deduplicate road name: only show secondary currentRoadNameView when it differs from both
        // the primary maneuver road line and instruction so identical street copy never repeats.
        val distinctCurrentRoad = deduplicateRoadDisplay(currentRoadName)
            .takeIf {
                it.isNotBlank() &&
                    !isDuplicateRoadName(nextRoad, it) &&
                    !isDuplicateRoadName(step.instruction, it)
            }

        if (distinctCurrentRoad != null) {
            if (currentRoadNameView.text != distinctCurrentRoad) {
                currentRoadNameView.text = distinctCurrentRoad
            }
            if (currentRoadNameView.visibility != View.VISIBLE) {
                currentRoadNameView.visibility = View.VISIBLE
            }
        } else {
            if (currentRoadNameView.text.isNotEmpty()) currentRoadNameView.text = ""
            if (currentRoadNameView.visibility != View.GONE) {
                currentRoadNameView.visibility = View.GONE
            }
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

    fun hitTestEndTripButton(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE || endTripButtonView.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        endTripButtonView.getLocationInWindow(loc)
        val pad = 10f * density
        return screenX in (loc[0] - pad)..(loc[0] + endTripButtonView.width + pad) &&
            screenY in (loc[1] - pad)..(loc[1] + endTripButtonView.height + pad)
    }

    internal fun hitTestEndTripButtonLocal(localX: Float, localY: Float): Boolean {
        if (visibility != View.VISIBLE || endTripButtonView.visibility != View.VISIBLE) return false
        val parentRow = endTripButtonView.parent as? View ?: return false
        val left = parentRow.left + endTripButtonView.left
        val top = parentRow.top + endTripButtonView.top
        val right = left + endTripButtonView.width
        val bottom = top + endTripButtonView.height
        return localX in left.toFloat()..right.toFloat() &&
            localY in top.toFloat()..bottom.toFloat()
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
            recalculating || imminent -> Color.rgb(194, 94, 0)
            isNight -> Color.rgb(3, 105, 161)
            else -> Color.rgb(15, 23, 42)
        }
        exitBadgeDrawable.setColor(if (isNight) Color.rgb(4, 120, 87) else Color.rgb(6, 95, 70))
        exitBadgeDrawable.setStroke(dp(1.2f).coerceAtLeast(1), Color.rgb(167, 243, 208))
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
        currentRoadNameView.setTextColor(if (isNight) Color.WHITE else Color.rgb(15, 23, 42))
        nowTravelingView.setTextColor(
            if (isNight) Color.rgb(125, 211, 252) else Color.rgb(3, 105, 161)
        )

        if (isNight) {
            endTripButtonDrawable.setColor(Color.argb(232, 153, 27, 27))
            endTripButtonDrawable.setStroke(dp(1.4f).coerceAtLeast(1), Color.rgb(248, 113, 113))
            endTripButtonView.setTextColor(Color.WHITE)
        } else {
            endTripButtonDrawable.setColor(Color.rgb(185, 28, 28))
            endTripButtonDrawable.setStroke(dp(1.4f).coerceAtLeast(1), Color.rgb(127, 29, 29))
            endTripButtonView.setTextColor(Color.WHITE)
        }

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

    /**
     * Multi-lane choice arrow strip drawn directly above the main turn arrow when within ~500 ft.
     * Recommended lanes glow in high-contrast Amber/Cyan; non-recommended lanes render dimmed.
     */
    internal class LaneGuidanceStripView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var lanes: List<LaneGuidanceOption> = emptyList()
        private var isNight: Boolean = true
        private var imminent: Boolean = false

        val laneCount: Int get() = lanes.size

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()
        private val headPath = Path()

        fun updateLanes(lanes: List<LaneGuidanceOption>, isNight: Boolean, imminent: Boolean) {
            val capped = lanes.take(6)
            if (this.lanes == capped && this.isNight == isNight && this.imminent == imminent) return
            val countChanged = this.lanes.size != capped.size
            this.lanes = capped
            this.isNight = isNight
            this.imminent = imminent
            if (countChanged) requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val count = lanes.size.coerceIn(1, 6)
            val laneSlotW = (18f * density).roundToInt()
            val padH = (6f * density).roundToInt()
            val desiredW = count * laneSlotW + padH * 2
            val desiredH = (26f * density).roundToInt()
            setMeasuredDimension(
                resolveSize(desiredW, widthMeasureSpec),
                resolveSize(desiredH, heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (lanes.isEmpty()) return
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val padH = 4f * density

            bgPaint.color = if (isNight) Color.argb(215, 18, 29, 48) else Color.argb(235, 226, 232, 240)
            canvas.drawRoundRect(0f, 0f, w, h, 7f * density, 7f * density, bgPaint)

            val slotW = (w - padH * 2f) / lanes.size
            dividerPaint.color = if (isNight) Color.argb(80, 148, 163, 184) else Color.argb(95, 100, 116, 139)

            val activeColor = when {
                imminent && isNight -> Color.rgb(253, 224, 71)
                imminent && !isNight -> Color.rgb(194, 94, 0)
                isNight -> Color.rgb(0, 229, 255)
                else -> Color.rgb(3, 105, 161)
            }
            val dimColor = if (isNight) Color.argb(95, 148, 163, 184) else Color.argb(115, 100, 116, 139)

            lanes.forEachIndexed { idx, lane ->
                val left = padH + idx * slotW
                if (idx > 0) {
                    canvas.drawLine(left, h * 0.22f, left, h * 0.78f, dividerPaint)
                }
                val cx = left + slotW * 0.5f
                val recommended = lane.isRecommended
                val chosenColor = if (recommended) activeColor else dimColor
                arrowPaint.strokeWidth = (if (recommended) 2.2f else 1.5f) * density

                val dirsToDraw = lane.directions.ifEmpty { listOf(LaneDirection.STRAIGHT) }
                dirsToDraw.forEach { dir ->
                    arrowPaint.color = chosenColor
                    headPaint.color = chosenColor
                    drawMiniLaneArrow(canvas, cx, h, slotW, dir)
                }
            }
        }

        private fun drawMiniLaneArrow(canvas: Canvas, cx: Float, h: Float, slotW: Float, dir: LaneDirection) {
            val baseY = h * 0.80f
            val midY = h * 0.48f
            val topY = h * 0.24f
            val dx = (slotW * 0.30f).coerceAtLeast(3.5f * density)
            val headSize = 3.8f * density

            path.reset()
            when (dir) {
                LaneDirection.LEFT, LaneDirection.SHARP_LEFT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, midY)
                    path.lineTo(cx - dx, midY)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx - dx - 1f, midY, -1f, 0f, headSize)
                }
                LaneDirection.SLIGHT_LEFT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, midY + 1f)
                    path.lineTo(cx - dx * 0.85f, topY + 1f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx - dx * 0.9f, topY, -0.707f, -0.707f, headSize)
                }
                LaneDirection.RIGHT, LaneDirection.SHARP_RIGHT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, midY)
                    path.lineTo(cx + dx, midY)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx + dx + 1f, midY, 1f, 0f, headSize)
                }
                LaneDirection.SLIGHT_RIGHT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, midY + 1f)
                    path.lineTo(cx + dx * 0.85f, topY + 1f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx + dx * 0.9f, topY, 0.707f, -0.707f, headSize)
                }
                LaneDirection.LEFT_U_TURN -> {
                    path.moveTo(cx + dx * 0.45f, baseY)
                    path.lineTo(cx + dx * 0.45f, topY + 2f)
                    path.lineTo(cx - dx * 0.45f, topY + 2f)
                    path.lineTo(cx - dx * 0.45f, midY + 2f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx - dx * 0.45f, midY + 4f, 0f, 1f, headSize * 0.9f)
                }
                LaneDirection.RIGHT_U_TURN -> {
                    path.moveTo(cx - dx * 0.45f, baseY)
                    path.lineTo(cx - dx * 0.45f, topY + 2f)
                    path.lineTo(cx + dx * 0.45f, topY + 2f)
                    path.lineTo(cx + dx * 0.45f, midY + 2f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx + dx * 0.45f, midY + 4f, 0f, 1f, headSize * 0.9f)
                }
                LaneDirection.STRAIGHT -> {
                    path.moveTo(cx, baseY)
                    path.lineTo(cx, topY + 2f)
                    canvas.drawPath(path, arrowPaint)
                    drawMiniHead(canvas, cx, topY, 0f, -1f, headSize)
                }
            }
        }

        private fun drawMiniHead(canvas: Canvas, tipX: Float, tipY: Float, dirX: Float, dirY: Float, size: Float) {
            val baseX = tipX - dirX * size
            val baseY = tipY - dirY * size
            val perpX = -dirY * (size * 0.72f)
            val perpY = dirX * (size * 0.72f)
            headPath.reset()
            headPath.moveTo(tipX, tipY)
            headPath.lineTo(baseX + perpX, baseY + perpY)
            headPath.lineTo(baseX - perpX, baseY - perpY)
            headPath.close()
            canvas.drawPath(headPath, headPaint)
        }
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
            trackPaint.color = if (isNight) Color.rgb(51, 65, 85) else Color.rgb(203, 213, 225) // #334155 track
            canvas.drawRoundRect(0f, 0f, w, h, radius, radius, trackPaint)
            fillPaint.color = when {
                imminent -> Color.rgb(245, 158, 11) // #F59E0B imminent accent
                else -> Color.rgb(56, 189, 248)     // #38BDF8 sky fill
            }
            val fillWidth = (w * progress).coerceIn(h, w)
            canvas.drawRoundRect(0f, 0f, fillWidth, h, radius, radius, fillPaint)
        }
    }

    internal class ManeuverArrowView(context: Context) : View(context) {
        private var direction: ManeuverDirection = ManeuverDirection.STRAIGHT
        private var arrowColor: Int = Color.CYAN
        private var bgColor: Int = Color.DKGRAY

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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

/**
 * Compact secondary turn preview pill (`NEXT` in Stage 1 Pre-Gate Lookahead window,
 * or `THEN` in Stage 2 Compound Turn Cascade) rendered directly beneath the top-left
 * primary turn container on Android Auto.
 *
 * Styling:
 * - Background: `rgba(15, 23, 42, 0.90)` (`Color.argb(230, 15, 23, 42)` / `0xE60F172A`)
 * - Border: `1dp` stroke in `#38BDF8` (`NEXT`) or `#475569` (`THEN`)
 * - Street / exit text: single-line truncated (`maxLines = 1`, `TruncateAt.END`) in `14sp` `#F1F5F9`
 */
class SecondaryTurnPreviewHudView(context: Context) : LinearLayout(context) {

    companion object {
        val BACKGROUND_COLOR_ARGB: Int = Color.argb(230, 15, 23, 42) // rgba(15, 23, 42, 0.90)
        val NEXT_BORDER_COLOR_ARGB: Int = Color.rgb(56, 189, 248)    // #38BDF8
        val THEN_BORDER_COLOR_ARGB: Int = Color.rgb(71, 85, 105)     // #475569
        val ROAD_TEXT_COLOR_ARGB: Int = Color.rgb(241, 245, 249)     // #F1F5F9
        const val ROAD_TEXT_SIZE_SP: Float = 14f
        const val BORDER_STROKE_DP: Float = 1f
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val badgeView: TextView
    private val arrowView: TurnManeuverHudView.ManeuverArrowView
    private val distanceView: TextView
    private val exitBadgeView: TextView
    private val roadView: TextView

    private var currentMode: SecondaryTurnPillMode? = null
    private var currentDirection: ManeuverDirection = ManeuverDirection.STRAIGHT
    private var isCompactLowDpiMode: Boolean = false
    private var appliedBackgroundColorArgb: Int = BACKGROUND_COLOR_ARGB
    private var appliedBorderColorArgb: Int = NEXT_BORDER_COLOR_ARGB
    private var appliedBorderStrokeWidthPx: Int = dp(BORDER_STROKE_DP).coerceAtLeast(1)

    private val pillBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(12f).toFloat()
    }
    private val modeBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(5f).toFloat()
    }
    private val exitBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(5f).toFloat()
        setColor(Color.rgb(4, 120, 87))
        setStroke(dp(1f).coerceAtLeast(1), Color.rgb(167, 243, 208))
    }

    val pillMode: SecondaryTurnPillMode? get() = currentMode
    val badgeText: String get() = badgeView.text.toString()
    val distanceText: String get() = distanceView.text.toString()
    val exitBadgeText: String get() = exitBadgeView.text.toString()
    val isExitBadgeVisible: Boolean get() = exitBadgeView.visibility == View.VISIBLE
    val roadText: String get() = roadView.text.toString()
    val roadTextSizeSp: Float
        get() {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f)
            return roadView.textSize / (dm.density * fontScale)
        }
    val roadTextColorArgb: Int get() = roadView.currentTextColor
    val roadMaxLines: Int get() = roadView.maxLines
    val roadEllipsize: TextUtils.TruncateAt? get() = roadView.ellipsize
    val backgroundColorArgb: Int get() = appliedBackgroundColorArgb
    val borderColorArgb: Int get() = appliedBorderColorArgb
    val borderStrokeWidthPx: Int get() = appliedBorderStrokeWidthPx
    val borderStrokeWidthDp: Float get() = BORDER_STROKE_DP
    val maneuverDirection: ManeuverDirection get() = currentDirection
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(9f), dp(5f), dp(10f), dp(5f))
        elevation = dp(4f).toFloat()

        badgeView = TextView(context).apply {
            text = "NEXT"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = modeBadgeDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6f)
            }
        }

        arrowView = TurnManeuverHudView.ManeuverArrowView(context).apply {
            layoutParams = LayoutParams(dp(24f), dp(24f)).apply {
                marginEnd = dp(6f)
            }
        }

        distanceView = TextView(context).apply {
            text = "2.5 mi"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(NEXT_BORDER_COLOR_ARGB)
            maxLines = 1
            includeFontPadding = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6f)
            }
        }

        exitBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(dp(5f), dp(1.5f), dp(5f), dp(1.5f))
            background = exitBadgeDrawable
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6f)
            }
        }

        roadView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, ROAD_TEXT_SIZE_SP)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ROAD_TEXT_COLOR_ARGB)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        background = pillBackgroundDrawable
        addView(badgeView)
        addView(arrowView)
        addView(distanceView)
        addView(exitBadgeView)
        addView(roadView)

        applyPillChrome(mode = SecondaryTurnPillMode.NEXT)
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        if (enabled) {
            setPadding(dp(6f), dp(4f), dp(7f), dp(4f))
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(22f)
                height = dp(22f)
                marginEnd = dp(5f)
            }
            (badgeView.layoutParams as? LayoutParams)?.marginEnd = dp(5f)
            (distanceView.layoutParams as? LayoutParams)?.marginEnd = dp(5f)
            (exitBadgeView.layoutParams as? LayoutParams)?.marginEnd = dp(5f)
        } else {
            setPadding(dp(9f), dp(5f), dp(10f), dp(5f))
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(24f)
                height = dp(24f)
                marginEnd = dp(6f)
            }
            (badgeView.layoutParams as? LayoutParams)?.marginEnd = dp(6f)
            (distanceView.layoutParams as? LayoutParams)?.marginEnd = dp(6f)
            (exitBadgeView.layoutParams as? LayoutParams)?.marginEnd = dp(6f)
        }
        // Keep street/exit text locked at exact 14sp #F1F5F9 single-line truncated
        roadView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ROAD_TEXT_SIZE_SP)
        roadView.setTextColor(ROAD_TEXT_COLOR_ARGB)
        requestLayout()
    }

    fun updatePill(state: SecondaryTurnPillState) {
        currentMode = state.mode
        currentDirection = state.maneuverDirection
        if (badgeView.text != state.badgeLabel) {
            badgeView.text = state.badgeLabel
        }
        arrowView.setDirection(state.maneuverDirection)
        if (distanceView.text != state.distanceText) {
            distanceView.text = state.distanceText
        }

        val cleanExit = state.exitNumber?.trim()?.takeIf { it.isNotBlank() }
        if (cleanExit != null) {
            val formattedExit = "EXIT ${cleanExit.uppercase(Locale.US)}"
            if (exitBadgeView.text != formattedExit) {
                exitBadgeView.text = formattedExit
            }
            if (exitBadgeView.visibility != View.VISIBLE) {
                exitBadgeView.visibility = View.VISIBLE
            }
        } else {
            if (exitBadgeView.text.isNotEmpty()) {
                exitBadgeView.text = ""
            }
            if (exitBadgeView.visibility != View.GONE) {
                exitBadgeView.visibility = View.GONE
            }
        }

        if (roadView.text != state.roadOrExitText) {
            roadView.text = state.roadOrExitText
        }
        roadView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ROAD_TEXT_SIZE_SP)
        roadView.setTextColor(ROAD_TEXT_COLOR_ARGB)

        applyPillChrome(mode = state.mode)
    }

    private fun applyPillChrome(mode: SecondaryTurnPillMode) {
        appliedBackgroundColorArgb = BACKGROUND_COLOR_ARGB
        appliedBorderColorArgb = mode.borderColorArgb
        appliedBorderStrokeWidthPx = dp(BORDER_STROKE_DP).coerceAtLeast(1)

        pillBackgroundDrawable.setColor(appliedBackgroundColorArgb)
        pillBackgroundDrawable.setStroke(appliedBorderStrokeWidthPx, appliedBorderColorArgb)

        modeBadgeDrawable.setColor(mode.badgeBackgroundArgb)
        distanceView.setTextColor(
            when (mode) {
                SecondaryTurnPillMode.NEXT -> NEXT_BORDER_COLOR_ARGB
                SecondaryTurnPillMode.THEN -> Color.rgb(226, 232, 240)
            }
        )
        arrowView.setColors(
            arrowColor = when (mode) {
                SecondaryTurnPillMode.NEXT -> NEXT_BORDER_COLOR_ARGB
                SecondaryTurnPillMode.THEN -> ROAD_TEXT_COLOR_ARGB
            },
            bgColor = Color.rgb(22, 33, 52)
        )
    }
}

/**
 * Top-left cascading navigation & hazard stack container on Android Auto.
 *
 * Strictly contains in a single vertical Column inside `stableArea` with `6.dp` vertical spacing:
 * 1. [primaryTurnView] (`TurnManeuverHudView`) — top primary maneuver card
 * 2. [secondaryPillView] (`SecondaryTurnPreviewHudView`) — at most ONE compact secondary preview pill
 *    (`NEXT` in Stage 1 Pre-Gate Lookahead window, or `THEN` in Stage 2 Compound Turn Cascade)
 * 3. [hazardAlertView] (`TopRightAlertHudView`) — active Waze / Sabre / Radar hazard banner stacked
 *    directly beneath the Turn Card and `NEXT`/`THEN` pill (matching the top-left Turn Card width
 *    constraint so it never renders at a hardcoded Y-offset that overlaps or covers `THEN`).
 *
 * Enforces constrained width and height inside `stableArea` so the stacked column never collides
 * with bottom-left controls (`REPORT`, `RISK`, traffic pill, zoom buttons) or SYNC 3 (`<= 520px || <= 160 dpi`)
 * clearances.
 */
class TopLeftCascadingTurnStackView(
    context: Context,
    val primaryTurnView: TurnManeuverHudView = TurnManeuverHudView(context).apply {
        setCompactTopBarMode(true)
        visibility = View.GONE
    },
    val secondaryPillView: SecondaryTurnPreviewHudView = SecondaryTurnPreviewHudView(context).apply {
        visibility = View.GONE
    },
    val hazardAlertView: TopRightAlertHudView = TopRightAlertHudView(context).apply {
        visibility = View.GONE
    }
) : LinearLayout(context) {

    companion object {
        const val BOTTOM_CONTROLS_RESERVE_DP: Float = 56f
        const val MIN_BOTTOM_CLEARANCE_DP: Float = 12f
        const val STACK_GAP_STANDARD_DP: Float = 6f
        const val STACK_GAP_COMPACT_DP: Float = 4f
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    var maxConstrainedWidthPx: Int = 0
        private set
    var maxConstrainedHeightPx: Int = 0
        private set
    var currentStage: CascadingTurnHudStage = CascadingTurnHudStage.STAGE_0_HIDDEN
        private set
    private var isCompactLowDpiMode: Boolean = false

    val visibleSecondaryBoxCount: Int
        get() = if (secondaryPillView.visibility == View.VISIBLE) 1 else 0

    val isHazardAlertVisible: Boolean
        get() = hazardAlertView.visibility == View.VISIBLE

    init {
        orientation = VERTICAL
        gravity = Gravity.START or Gravity.TOP
        clipChildren = false
        clipToPadding = false

        addView(
            primaryTurnView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            secondaryPillView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            hazardAlertView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        visibility = View.GONE
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        isCompactLowDpiMode = enabled
        primaryTurnView.setCompactLowDpiMode(enabled)
        secondaryPillView.setCompactLowDpiMode(enabled)
        hazardAlertView.setCompactLowDpiMode(enabled)
        syncChildTopMargins()
    }

    /**
     * Computes and applies strict width/height ceilings inside [metrics.stableRect] so the
     * stacked top-left container never overflows into the bottom-left control bar (`REPORT`,
     * `RISK`, traffic pill) or SYNC 3 low-DPI margins, and matches the top-left Turn Card
     * column width constraint (`topLeftTurnColumnMaxWidthPx`).
     */
    fun applyViewportConstraints(
        metrics: AutoViewportMetrics,
        measuredBottomControlsHeightPx: Int = 0
    ) {
        val effDensity = metrics.surfaceDensity.coerceAtLeast(1f)
        val stableW = metrics.stableRect.width()
        val stableH = metrics.stableRect.height()

        if (stableW > 0) {
            val columnCapPx = if (metrics.topLeftTurnColumnMaxWidthPx > 0) {
                metrics.topLeftTurnColumnMaxWidthPx
            } else {
                metrics.topMergedBarMaxWidthPx.coerceAtLeast((200f * effDensity).roundToInt())
            }
            maxConstrainedWidthPx = columnCapPx.coerceAtMost(stableW)
        } else {
            maxConstrainedWidthPx = 0
        }

        if (stableH > 0) {
            val topOffsetInsideStable = (metrics.topContainerTopMarginPx - metrics.stableRect.top)
                .coerceAtLeast((8f * effDensity).roundToInt())
            val stableBottomInset = (metrics.surfaceHeightPx - metrics.stableRect.bottom).coerceAtLeast(0)
            val bottomFloatInsideStable = (metrics.bottomSafeMarginPx - stableBottomInset).coerceAtLeast(0)
            val bottomControlsH = if (measuredBottomControlsHeightPx > 0) {
                measuredBottomControlsHeightPx
            } else {
                (BOTTOM_CONTROLS_RESERVE_DP * effDensity).roundToInt()
            }
            val minClearancePx = (MIN_BOTTOM_CLEARANCE_DP * effDensity).roundToInt()
            val availableAboveBottomControls =
                stableH - topOffsetInsideStable - bottomFloatInsideStable - bottomControlsH - minClearancePx
            maxConstrainedHeightPx = availableAboveBottomControls.coerceAtLeast((92f * effDensity).roundToInt())
        } else {
            maxConstrainedHeightPx = 0
        }
        requestLayout()
    }

    fun applyCascadingDecision(
        decision: CascadingTurnHudDecision,
        step: NavStepPreview?,
        isNight: Boolean,
        bearingDeg: Double? = null,
        currentRoadName: String? = null,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750
    ) {
        currentStage = decision.stage

        if (decision.showPrimaryBanner && step != null) {
            primaryTurnView.updateManeuver(
                step = step,
                isNight = isNight,
                bearingDeg = bearingDeg,
                currentRoadName = currentRoadName,
                highwayAdvanceMiles = highwayAdvanceMiles,
                surfaceAdvanceFeet = surfaceAdvanceFeet
            )
            if (primaryTurnView.visibility != View.VISIBLE) {
                primaryTurnView.visibility = View.VISIBLE
            }
        } else {
            if (primaryTurnView.visibility != View.GONE) {
                primaryTurnView.visibility = View.GONE
            }
        }

        val pillState = decision.secondaryPill
        if (pillState != null) {
            secondaryPillView.updatePill(pillState)
            if (secondaryPillView.visibility != View.VISIBLE) {
                secondaryPillView.visibility = View.VISIBLE
            }
        } else {
            if (secondaryPillView.visibility != View.GONE) {
                secondaryPillView.visibility = View.GONE
            }
        }

        syncChildTopMargins()
        syncStackVisibility()
    }

    /**
     * Updates the visibility of the stacked [hazardAlertView] and re-synchronizes the `6.dp`
     * vertical spacing and parent container visibility so the Waze/Radar hazard banner sits
     * directly below the Turn Card and `NEXT`/`THEN` pill in the top-left column.
     */
    fun setHazardAlertVisible(visible: Boolean) {
        val targetVis = if (visible) View.VISIBLE else View.GONE
        if (hazardAlertView.visibility != targetVis) {
            hazardAlertView.visibility = targetVis
        }
        syncChildTopMargins()
        syncStackVisibility()
    }

    /**
     * Hides the navigation Turn Card and `NEXT`/`THEN` pill while preserving any active Waze/Radar
     * hazard banner in the top-left stack unless [includeHazardAlert] is true.
     */
    fun hideAll(includeHazardAlert: Boolean = false) {
        currentStage = CascadingTurnHudStage.STAGE_0_HIDDEN
        if (primaryTurnView.visibility != View.GONE) {
            primaryTurnView.visibility = View.GONE
        }
        if (secondaryPillView.visibility != View.GONE) {
            secondaryPillView.visibility = View.GONE
        }
        if (includeHazardAlert && hazardAlertView.visibility != View.GONE) {
            hazardAlertView.visibility = View.GONE
        }
        syncChildTopMargins()
        syncStackVisibility()
    }

    fun syncStackVisibility() {
        val anyVisible = primaryTurnView.visibility == View.VISIBLE ||
            secondaryPillView.visibility == View.VISIBLE ||
            hazardAlertView.visibility == View.VISIBLE
        val targetStackVisibility = if (anyVisible) View.VISIBLE else View.GONE
        if (visibility != targetStackVisibility) {
            visibility = targetStackVisibility
        }
    }

    fun syncChildTopMargins() {
        val gapPx = dp(if (isCompactLowDpiMode) STACK_GAP_COMPACT_DP else STACK_GAP_STANDARD_DP)
        var hasVisibleAbove = primaryTurnView.visibility == View.VISIBLE

        (secondaryPillView.layoutParams as? LayoutParams)?.let { lp ->
            val desiredTop = if (secondaryPillView.visibility == View.VISIBLE && hasVisibleAbove) gapPx else 0
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                secondaryPillView.layoutParams = lp
            }
        }
        if (secondaryPillView.visibility == View.VISIBLE) {
            hasVisibleAbove = true
        }

        (hazardAlertView.layoutParams as? LayoutParams)?.let { lp ->
            val desiredTop = if (hazardAlertView.visibility == View.VISIBLE && hasVisibleAbove) gapPx else 0
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                hazardAlertView.layoutParams = lp
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val constrainedWidthSpec = if (maxConstrainedWidthPx > 0) {
            val mode = MeasureSpec.getMode(widthMeasureSpec)
            val size = MeasureSpec.getSize(widthMeasureSpec)
            when (mode) {
                MeasureSpec.EXACTLY ->
                    MeasureSpec.makeMeasureSpec(minOf(size, maxConstrainedWidthPx), MeasureSpec.EXACTLY)
                MeasureSpec.AT_MOST ->
                    MeasureSpec.makeMeasureSpec(minOf(size, maxConstrainedWidthPx), MeasureSpec.AT_MOST)
                else ->
                    MeasureSpec.makeMeasureSpec(maxConstrainedWidthPx, MeasureSpec.AT_MOST)
            }
        } else {
            widthMeasureSpec
        }

        val constrainedHeightSpec = if (maxConstrainedHeightPx > 0) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            when (mode) {
                MeasureSpec.EXACTLY ->
                    MeasureSpec.makeMeasureSpec(minOf(size, maxConstrainedHeightPx), MeasureSpec.EXACTLY)
                MeasureSpec.AT_MOST ->
                    MeasureSpec.makeMeasureSpec(minOf(size, maxConstrainedHeightPx), MeasureSpec.AT_MOST)
                else ->
                    MeasureSpec.makeMeasureSpec(maxConstrainedHeightPx, MeasureSpec.AT_MOST)
            }
        } else {
            heightMeasureSpec
        }

        super.onMeasure(constrainedWidthSpec, constrainedHeightSpec)

        // If on an extreme ultra-short viewport stacked children exceed maxConstrainedHeightPx,
        // clamp total measured height to maxConstrainedHeightPx so it can never collide with bottom-left controls.
        if (maxConstrainedHeightPx > 0 && measuredHeight > maxConstrainedHeightPx) {
            setMeasuredDimension(measuredWidth, maxConstrainedHeightPx)
        }
    }
}

