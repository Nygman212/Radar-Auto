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
import com.example.service.AddressDisplayFormatter
import com.example.service.DirectionProgressFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.EtaStabilizer
import com.example.state.ActiveNavigationState
import com.example.state.AmbientWeatherSnapshot
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarHudSettings
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Mode for the compact secondary turn preview pills (`NEXT` for `activeStepIndex + 1`,
 * `THEN` for `activeStepIndex + 2`) rendered directly beneath the top-left primary turn card.
 */
enum class SecondaryTurnPillMode(
    val badgeLabel: String,
    val borderColorArgb: Int,
    val badgeBackgroundArgb: Int
) {
    /**
     * Immediate subsequent maneuver (`activeStepIndex + 1`) or pre-gate lookahead preview.
     */
    NEXT(
        badgeLabel = "NEXT",
        borderColorArgb = Color.rgb(56, 189, 248), // #38BDF8
        badgeBackgroundArgb = Color.rgb(2, 132, 199)
    ),

    /**
     * Second subsequent maneuver (`activeStepIndex + 2`) or compound-turn cascade preview.
     */
    THEN(
        badgeLabel = "THEN",
        borderColorArgb = Color.rgb(71, 85, 105), // #475569
        badgeBackgroundArgb = Color.rgb(51, 65, 85)
    )
}

/**
 * Cascading visibility stage for the top-left Android Auto navigation stack.
 */
enum class CascadingTurnHudStage {
    /** Stage 0: Far cruise (> pre-gate lookahead) or no active route. */
    STAGE_0_HIDDEN,

    /** Stage 1: Within pre-gate lookahead window but outside primary gate. */
    STAGE_1_PRE_GATE_NEXT,

    /** Stage 2A: Primary Turn Card active without secondary pill. */
    STAGE_2_PRIMARY_ONLY,

    /** Stage 2B: Primary Turn Card active with secondary `THEN` (or `NEXT` + `THEN`) sub-pills. */
    STAGE_2_PRIMARY_WITH_THEN
}

/**
 * Immutable UI state for a compact secondary turn preview pill (`NEXT` or `THEN`).
 * Strictly decoupled from Waze IPC hazards so only route steps populate `NEXT` and `THEN`.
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
    val compoundGapMeters: Int,
    val nextPill: SecondaryTurnPillState? = secondaryPill,
    val thenPill: SecondaryTurnPillState? = null
) {
    val showSecondaryPill: Boolean get() = secondaryPill != null || nextPill != null || thenPill != null
    val isAnyBoxVisible: Boolean get() = showPrimaryBanner || showSecondaryPill
}

/**
 * Pure, deterministic evaluator for the top-left Android Auto turn stack.
 */
object CascadingTurnPreviewEvaluator {
    private const val METERS_PER_MILE = 1609.344
    private const val FEET_PER_METER = 3.2808399
    private const val METERS_PER_KM = 1000.0
    private const val METRIC_METERS_SWITCH_THRESHOLD = 300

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

    fun formatGapDistance(distanceMeters: Int, useMetricUnits: Boolean = false): String {
        val meters = distanceMeters.coerceAtLeast(0)
        if (useMetricUnits) {
            return if (meters >= METRIC_METERS_SWITCH_THRESHOLD) {
                val km = meters / METERS_PER_KM
                String.format(Locale.US, "in %.1f km", km)
            } else {
                val roundedMeters = when {
                    meters < 20 -> maxOf(10, ((meters + 5) / 10) * 10)
                    meters < 100 -> ((meters + 5) / 10) * 10
                    else -> ((meters + 12) / 25) * 25
                }
                "in $roundedMeters m"
            }
        }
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
        val rawRoad = roadName.trim().ifBlank { instruction.trim() }
        val normalizedRoad = AddressDisplayFormatter.normalizeTriStateRoadName(rawRoad)
        val cleanRoad = TurnManeuverHudView.deduplicateRoadDisplay(normalizedRoad)
        return when {
            cleanRoad.isNotBlank() -> cleanRoad
            cleanExit != null -> "Exit ${cleanExit.uppercase(Locale.US)}"
            else -> maneuverDirection.shortLabel
        }
    }

    /**
     * Builds a dedicated `NEXT` (`activeStepIndex + 1`) or `THEN` (`activeStepIndex + 2`) sub-pill
     * state strictly from an immutable [OpenRouteStep], completely isolated from Waze IPC hazards.
     */
    fun buildSubPillFromRouteStep(
        step: OpenRouteStep?,
        mode: SecondaryTurnPillMode,
        useMetricUnits: Boolean = false
    ): SecondaryTurnPillState? {
        if (step == null) return null
        val cleanExit = step.exitNumber?.trim()?.takeIf { it.isNotBlank() }
        val hasRoadOrInstruction =
            step.roadName.isNotBlank() || step.instruction.isNotBlank() || cleanExit != null
        if (!hasRoadOrInstruction && step.distanceMeters <= 0) return null
        val distMeters = step.distanceMeters.coerceAtLeast(0)
        return SecondaryTurnPillState(
            mode = mode,
            badgeLabel = mode.badgeLabel,
            maneuverDirection = step.maneuverDirection,
            distanceText = TurnManeuverHudView.formatCountdownDistance(distMeters, useMetricUnits),
            distanceMeters = distMeters,
            roadOrExitText = formatSecondaryTargetText(
                roadName = step.roadName,
                instruction = step.instruction,
                exitNumber = cleanExit,
                maneuverDirection = step.maneuverDirection
            ),
            exitNumber = cleanExit,
            isHighwayContext = step.isHighwayApproach
        )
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

        if (distanceMeters > primaryGateMeters) {
            val cleanExit = step.exitNumber?.trim()?.takeIf { it.isNotBlank() }
            val nextPill = SecondaryTurnPillState(
                mode = SecondaryTurnPillMode.NEXT,
                badgeLabel = SecondaryTurnPillMode.NEXT.badgeLabel,
                maneuverDirection = step.maneuverDirection,
                distanceText = TurnManeuverHudView.formatCountdownDistance(distanceMeters, settings.useMetricUnits),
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
                compoundGapMeters = compoundGapMeters,
                nextPill = nextPill,
                thenPill = null
            )
        }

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
                    distanceText = formatGapDistance(stepGapMeters, settings.useMetricUnits),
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
                    compoundGapMeters = compoundGapMeters,
                    nextPill = thenPill,
                    thenPill = null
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
 * Top-left Android Auto Primary Turn & Free-Drive Status Card (`TurnManeuverHudView`).
 *
 * - **Active Navigation Mode**:
 *   * Permanently mounted at the top of the top-left stack throughout the active route.
 *   * Merges clock **ETA**, **remaining duration**, and **remaining distance** (e.g., `8:42 AM`
 *     above `14 min • 12.4 mi`, respecting Imperial/Metric units) directly into the top-right
 *     corner of the Primary Turn Card stacked cleanly above the white-on-red `END TRIP` button.
 *   * Renders the normalized **current road name** in large high-contrast typography along the
 *     bottom of the Primary Turn Card directly below the horizontal leg-progress bar.
 *   * Shrinks the horizontal leg-progress bar proportionally as the vehicle approaches the
 *     maneuver (`100%` -> `0%`), and shifts the enlarged primary turn arrow + progress bar fill
 *     from cyan (`#00E5FF`) to high-urgency amber-orange (`#F59E0B`) inside the close-approach
 *     threshold (`<= 500 ft` surface / `<= 0.25 mi` highway).
 * - **Free-Drive Mode (No Active Destination)**:
 *   * Keeps the same top-left card footprint visible as a clean **Free-Drive Status Card** showing:
 *     - Normalized **Current Street / Highway** in large bold text + compact compass heading badge (`N`, `NE`, `E`, etc.).
 *     - **City & State** directly underneath (e.g., `Tarrytown, NY`).
 *     - **Current Altitude** (`ALT 245 ft` or `m` in Metric, respecting the `< 15m` HDOP cold-start gate
 *       showing `ALT --` until locked) alongside ambient temperature from `AmbientWeatherRepository`.
 */
class TurnManeuverHudView(context: Context) : LinearLayout(context) {

    companion object {
        const val VISIBILITY_THRESHOLD_METERS: Int = 2414 // 1.5 miles
        const val FEET_SWITCH_THRESHOLD_METERS: Int = 305 // ~1,000 ft (0.19 mi)
        const val IMMINENT_TURN_FEET: Int = 500
        const val CLOSE_APPROACH_SURFACE_FEET: Int = 500
        const val CLOSE_APPROACH_HIGHWAY_FEET: Int = 1_320 // 0.25 mi
        const val CLOSE_APPROACH_SURFACE_METERS: Int = 152 // ~500 ft
        const val CLOSE_APPROACH_HIGHWAY_METERS: Int = 402 // ~0.25 mi
        const val HIGHWAY_LANE_GUIDANCE_MAX_METERS: Int = 2_414 // 1.5 miles (7,920 ft)
        const val SURFACE_LANE_GUIDANCE_MAX_METERS: Int = 229 // 750 ft
        const val LANE_GUIDANCE_MAX_METERS: Int = SURFACE_LANE_GUIDANCE_MAX_METERS
        const val HDOP_ALTITUDE_GATE_MAX_ACCURACY_METERS: Float = 15.0f
        val NORMAL_TURN_CYAN_ARGB: Int = Color.rgb(0, 229, 255)      // #00E5FF
        val CLOSE_APPROACH_AMBER_ARGB: Int = Color.rgb(245, 158, 11) // #F59E0B
        private const val METERS_PER_MILE = 1609.344
        private const val METERS_PER_KM = 1000.0
        private const val METRIC_METERS_SWITCH_THRESHOLD = 300
        private const val FEET_PER_METER = 3.2808399

        fun shouldShowForStep(step: NavStepPreview?): Boolean {
            if (step == null) return false
            if (step.isRecalculating) return true
            if (!step.maneuverDirection.isActionableTurn) return false
            return step.distanceMeters in 0..VISIBILITY_THRESHOLD_METERS
        }

        fun shouldShowForActiveRoute(step: NavStepPreview?): Boolean = step != null

        fun formatGapDistance(distanceMeters: Int, useMetricUnits: Boolean = false): String =
            CascadingTurnPreviewEvaluator.formatGapDistance(distanceMeters, useMetricUnits)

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

        fun formatCountdownDistance(distanceMeters: Int, useMetricUnits: Boolean = false): String {
            val meters = distanceMeters.coerceAtLeast(0)
            if (useMetricUnits) {
                return if (meters >= METRIC_METERS_SWITCH_THRESHOLD) {
                    val km = meters / METERS_PER_KM
                    String.format(Locale.US, "%.1f km", km)
                } else {
                    when {
                        meters < 12 -> "NOW"
                        meters < 50 -> "${((meters + 2) / 5) * 5} m"
                        meters < 150 -> "${((meters + 5) / 10) * 10} m"
                        else -> "${((meters + 12) / 25) * 25} m"
                    }
                }
            }
            val rawFeet = (meters * FEET_PER_METER).roundToInt()
            return if (rawFeet >= 1_000) {
                val miles = meters / METERS_PER_MILE
                String.format(Locale.US, "%.1f mi", miles.coerceAtLeast(0.1))
            } else {
                when {
                    rawFeet < 40 -> "NOW"
                    rawFeet < 150 -> "${((rawFeet + 5) / 10) * 10} ft"
                    rawFeet < 500 -> "${((rawFeet + 12) / 25) * 25} ft"
                    else -> "${((rawFeet + 25) / 50) * 50} ft"
                }
            }
        }

        fun formatRemainingTripDistance(remainingMeters: Int, useMetricUnits: Boolean = false): String {
            if (remainingMeters <= 0) return ""
            if (useMetricUnits) {
                return if (remainingMeters < METRIC_METERS_SWITCH_THRESHOLD) {
                    formatCountdownDistance(remainingMeters, useMetricUnits = true)
                } else {
                    val km = remainingMeters / METERS_PER_KM
                    if (km >= 100.0) {
                        String.format(Locale.US, "%.0f km", km)
                    } else {
                        String.format(Locale.US, "%.1f km", km)
                    }
                }
            }
            val rawFeet = (remainingMeters * FEET_PER_METER).roundToInt()
            return if (rawFeet < 1_000) {
                formatCountdownDistance(remainingMeters, useMetricUnits = false)
            } else {
                val miles = remainingMeters / METERS_PER_MILE
                if (miles >= 100.0) {
                    String.format(Locale.US, "%.0f mi", miles)
                } else {
                    String.format(Locale.US, "%.1f mi", miles.coerceAtLeast(0.1))
                }
            }
        }

        /**
         * Returns true when the vehicle is inside the close-approach threshold:
         * `<= 500 ft` on surface streets or `<= 0.25 mi` (`1,320 ft`) on highways.
         */
        fun isCloseApproach(distanceMeters: Int, isHighwayRoad: Boolean = false): Boolean {
            val feet = (distanceMeters.coerceAtLeast(0) * FEET_PER_METER).roundToInt()
            val thresholdFeet = if (isHighwayRoad) CLOSE_APPROACH_HIGHWAY_FEET else CLOSE_APPROACH_SURFACE_FEET
            return feet <= thresholdFeet
        }

        fun isImminent(distanceMeters: Int, isHighwayRoad: Boolean = false): Boolean =
            isCloseApproach(distanceMeters, isHighwayRoad)

        /**
         * Computes the remaining leg progress fraction shrinking proportionally from `1.0f` (`100%`)
         * at the start of the leg down to `0.0f` (`0%`) at the maneuver (`remainingMeters == 0`).
         */
        fun computeRemainingLegProgress(remainingMeters: Int, initialStepMeters: Int): Float {
            val rem = remainingMeters.coerceAtLeast(0)
            if (rem == 0) return 0f
            val baseline = when {
                initialStepMeters > 0 -> maxOf(initialStepMeters, rem)
                else -> maxOf(rem, 400)
            }
            return (rem.toFloat() / baseline.toFloat()).coerceIn(0f, 1f)
        }

        /**
         * Formats Free-Drive altitude respecting the `< 15m` HDOP cold-start gate (`ALT --` until locked).
         */
        fun formatFreeDriveAltitude(
            altitudeMeters: Double?,
            gpsAccuracyMeters: Float?,
            useMetricUnits: Boolean = false
        ): String {
            val accuracyLocked = gpsAccuracyMeters != null &&
                gpsAccuracyMeters.isFinite() &&
                gpsAccuracyMeters > 0f &&
                gpsAccuracyMeters < HDOP_ALTITUDE_GATE_MAX_ACCURACY_METERS
            if (!accuracyLocked || altitudeMeters == null || !altitudeMeters.isFinite()) {
                return "ALT --"
            }
            return if (useMetricUnits) {
                "ALT ${altitudeMeters.roundToInt()} m"
            } else {
                "ALT ${(altitudeMeters * FEET_PER_METER).roundToInt()} ft"
            }
        }

        /**
         * Formats ambient temperature from [AmbientWeatherSnapshot] in `°F` or `°C` (Metric).
         */
        fun formatFreeDriveAmbientTemp(
            ambientWeather: AmbientWeatherSnapshot?,
            useMetricUnits: Boolean = false
        ): String {
            if (ambientWeather == null || !ambientWeather.temperatureF.isFinite()) return ""
            return if (useMetricUnits) {
                val c = ((ambientWeather.temperatureF - 32.0) * 5.0 / 9.0).roundToInt()
                "${c}°C"
            } else {
                "${ambientWeather.temperatureF.roundToInt()}°F"
            }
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
            val normalizedTriState = AddressDisplayFormatter.normalizeTriStateRoadName(raw)
            val stripped = normalizedTriState.trim().replace(MANEUVER_PREFIX_REGEX, "")
            return stripped
                .lowercase(Locale.US)
                .replace(Regex("""[^a-z0-9]+"""), " ")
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
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val mainRow: LinearLayout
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

    // Free-Drive Status Card views (shown when no destination/route is active)
    private val freeDriveContainer: LinearLayout
    private val freeDriveTopRow: LinearLayout
    private val freeDriveStreetView: TextView
    private val freeDriveHeadingBadgeView: TextView
    private val freeDriveCityStateView: TextView
    private val freeDriveAltitudeWeatherView: TextView

    private var compactTopBarMode: Boolean = false
    private var isCompactLowDpiMode: Boolean = false
    private var freeDriveModeActive: Boolean = false
    val isCompactTopBarMode: Boolean get() = compactTopBarMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val isFreeDriveMode: Boolean get() = freeDriveModeActive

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
    private val freeDriveHeadingBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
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
    val isEndTripButtonVisible: Boolean
        get() = !freeDriveModeActive &&
            footerRow.visibility == View.VISIBLE &&
            endTripButtonView.visibility == View.VISIBLE

    val freeDriveStreetText: String get() = freeDriveStreetView.text.toString()
    val freeDriveHeadingText: String get() = freeDriveHeadingBadgeView.text.toString()
    val freeDriveCityStateText: String get() = freeDriveCityStateView.text.toString()
    val freeDriveAltitudeWeatherText: String get() = freeDriveAltitudeWeatherView.text.toString()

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
    val isEtaBlockVisible: Boolean get() = !freeDriveModeActive && etaContainer.visibility == View.VISIBLE
    val isLaneGuidanceVisible: Boolean get() = !freeDriveModeActive && laneGuidanceStripView.visibility == View.VISIBLE
    val renderedLaneCount: Int get() = laneGuidanceStripView.laneCount
    val nowTravelingText: String get() = nowTravelingView.text.toString()
    val progressFraction: Float get() = directionProgressBar.progress
    val activeArrowColorArgb: Int get() = arrowView.currentArrowColorArgb
    val activeProgressFillColorArgb: Int get() = directionProgressBar.currentFillColorArgb

    init {
        orientation = VERTICAL
        setPadding(dp(13f), dp(10f), dp(14f), dp(10f))
        elevation = dp(6f).toFloat()

        mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Left column: Lane-Choice Indicator strip directly ABOVE the enlarged main directional turn arrow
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
            layoutParams = LayoutParams(dp(50f), dp(50f))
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
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
            minWidth = dp(56f)
            minimumWidth = dp(56f)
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
        // Left (weight=1): Constrained horizontal leg-progress bar + normalized Current Road Name
        //   in large high-contrast typography directly below the progress bar.
        // Right: White-on-red >=48dp "END TRIP" button stacked cleanly beneath the top-right ETA block.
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

        // Free-Drive Status Card layout (mounted in the exact same top-left card footprint when !isActive)
        freeDriveContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        freeDriveTopRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        freeDriveStreetView = TextView(context).apply {
            text = "Acquiring Road..."
            textSize = 18.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            }
        }

        freeDriveHeadingBadgeView = TextView(context).apply {
            text = "N"
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            includeFontPadding = false
            minWidth = dp(36f)
            minimumWidth = dp(36f)
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            background = freeDriveHeadingBadgeDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        freeDriveTopRow.addView(freeDriveStreetView)
        freeDriveTopRow.addView(freeDriveHeadingBadgeView)

        freeDriveCityStateView = TextView(context).apply {
            text = ""
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3f)
            }
        }

        freeDriveAltitudeWeatherView = TextView(context).apply {
            text = "ALT --"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }

        freeDriveContainer.addView(freeDriveTopRow)
        freeDriveContainer.addView(freeDriveCityStateView)
        freeDriveContainer.addView(freeDriveAltitudeWeatherView)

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
        addView(freeDriveContainer)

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
                width = dp(40f)
                height = dp(40f)
            }
            (laneGuidanceStripView.layoutParams as? LayoutParams)?.apply {
                height = dp(20f)
                bottomMargin = dp(2f)
            }
            AutoHudTextFit.applyScaledSingleLineText(distanceView, 17.5f, lowDpi)
            exitBadgeView.setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = exitBadgeView,
                badgeText = exitBadgeView.text.toString().ifBlank { "EXIT 8E" },
                baseSp = 11f,
                isCompactLowDpi = lowDpi,
                density = density,
                minBadgeDp = 52f
            )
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
            AutoHudTextFit.applyScaledSingleLineText(currentRoadNameView, 15.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(endTripButtonView, 11.5f, lowDpi)
            endTripButtonView.minHeight = dp(48f)
            endTripButtonView.minWidth = dp(74f)
            endTripButtonView.setPadding(dp(if (lowDpi) 7f else 9f), dp(5f), dp(if (lowDpi) 7f else 9f), dp(5f))

            AutoHudTextFit.applyScaledSingleLineText(freeDriveStreetView, 16.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveHeadingBadgeView, 12f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveCityStateView, 13f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveAltitudeWeatherView, 11.5f, lowDpi)
        } else {
            if (lowDpi) {
                setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
            } else {
                setPadding(dp(13f), dp(10f), dp(14f), dp(10f))
            }
            (arrowColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (lowDpi) 6f else 10f)
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(50f)
                height = dp(50f)
            }
            (laneGuidanceStripView.layoutParams as? LayoutParams)?.apply {
                height = dp(26f)
                bottomMargin = dp(4f)
            }
            AutoHudTextFit.applyScaledSingleLineText(distanceView, 22f, lowDpi)
            exitBadgeView.setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = exitBadgeView,
                badgeText = exitBadgeView.text.toString().ifBlank { "EXIT 8E" },
                baseSp = 12.5f,
                isCompactLowDpi = lowDpi,
                density = density,
                minBadgeDp = 56f
            )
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

            AutoHudTextFit.applyScaledSingleLineText(freeDriveStreetView, 18.5f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveHeadingBadgeView, 13f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveCityStateView, 14f, lowDpi)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveAltitudeWeatherView, 12.5f, lowDpi)
        }
        requestLayout()
    }

    private fun setFreeDriveLayoutVisible(freeDrive: Boolean) {
        freeDriveModeActive = freeDrive
        val activeVis = if (freeDrive) View.GONE else View.VISIBLE
        if (mainRow.visibility != activeVis) mainRow.visibility = activeVis
        if (footerRow.visibility != activeVis) footerRow.visibility = activeVis
        val freeDriveVis = if (freeDrive) View.VISIBLE else View.GONE
        if (freeDriveContainer.visibility != freeDriveVis) freeDriveContainer.visibility = freeDriveVis
    }

    /**
     * Binds the Primary Top-Left Card directly to the immutable [ActiveNavigationState] when a
     * route is active, or transitions cleanly into the **Free-Drive Status Card** when no
     * destination is active (`!navState.isActive`).
     */
    fun bindActiveNavigationState(
        navState: ActiveNavigationState,
        isNight: Boolean,
        bearingDeg: Double? = null,
        fallbackCurrentRoadName: String? = null,
        freeDriveCityState: String? = null,
        altitudeMeters: Double? = null,
        gpsAccuracyMeters: Float? = null,
        ambientWeather: AmbientWeatherSnapshot? = null,
        useMetricUnits: Boolean = false,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750
    ) {
        if (!navState.isActive) {
            val street = navState.currentRoad.ifBlank { fallbackCurrentRoadName.orEmpty() }
            updateFreeDriveStatus(
                streetName = street,
                cityState = freeDriveCityState,
                bearingDeg = bearingDeg,
                altitudeMeters = altitudeMeters,
                gpsAccuracyMeters = gpsAccuracyMeters,
                ambientWeather = ambientWeather,
                useMetricUnits = useMetricUnits,
                isNight = isNight
            )
            return
        }

        val activeStepPreview = navState.activeStepPreview ?: NavStepPreview(
            instruction = navState.destination?.name ?: "Proceed to route",
            roadName = navState.currentRoad.ifBlank { fallbackCurrentRoadName.orEmpty() },
            distanceMeters = navState.remainingManeuverDistanceMeters,
            remainingMeters = navState.destinationRemainingMeters,
            remainingSeconds = navState.destinationRemainingSeconds,
            maneuverDirection = ManeuverDirection.STRAIGHT,
            isRecalculating = navState.isRerouting
        )
        val normalizedCurrentRoad = AddressDisplayFormatter.normalizeTriStateRoadName(
            navState.currentRoad.ifBlank {
                fallbackCurrentRoadName?.takeIf { it.isNotBlank() }
                    ?: activeStepPreview.roadName.ifBlank { activeStepPreview.instruction }
            }
        )
        updateManeuver(
            step = activeStepPreview,
            isNight = isNight,
            bearingDeg = bearingDeg,
            currentRoadName = normalizedCurrentRoad,
            highwayAdvanceMiles = highwayAdvanceMiles,
            surfaceAdvanceFeet = surfaceAdvanceFeet,
            useMetricUnits = useMetricUnits,
            alwaysShowCurrentRoadBelowProgressBar = true
        )
    }

    /**
     * Configures this card as the **Free-Drive Status Card** when no destination is active:
     * - Normalized **Current Street / Highway** in large bold text + compact compass heading badge (`N`, `NE`, `E`, etc.)
     * - **City & State** directly underneath (e.g., `Tarrytown, NY`)
     * - **Current Altitude** (`ALT 245 ft` or `m` in Metric, respecting `< 15m` HDOP cold-start gate)
     *   alongside ambient temperature from `AmbientWeatherRepository` when available.
     */
    fun updateFreeDriveStatus(
        streetName: String?,
        cityState: String?,
        bearingDeg: Double?,
        altitudeMeters: Double?,
        gpsAccuracyMeters: Float?,
        ambientWeather: AmbientWeatherSnapshot? = null,
        useMetricUnits: Boolean = false,
        isNight: Boolean = true
    ) {
        setFreeDriveLayoutVisible(true)

        val normalizedStreet = deduplicateRoadDisplay(streetName)
            .ifBlank { "Free Drive" }
        if (freeDriveStreetView.text != normalizedStreet) {
            freeDriveStreetView.text = normalizedStreet
        }

        val cardinal = DirectionProgressFormatter.cardinalDirectionFromBearing(bearingDeg) ?: "--"
        if (freeDriveHeadingBadgeView.text != cardinal) {
            freeDriveHeadingBadgeView.text = cardinal
        }

        val cleanCityState = cityState?.trim().orEmpty()
        if (cleanCityState.isNotEmpty()) {
            if (freeDriveCityStateView.text != cleanCityState) {
                freeDriveCityStateView.text = cleanCityState
            }
            if (freeDriveCityStateView.visibility != View.VISIBLE) {
                freeDriveCityStateView.visibility = View.VISIBLE
            }
        } else {
            if (freeDriveCityStateView.text.isNotEmpty()) {
                freeDriveCityStateView.text = ""
            }
            if (freeDriveCityStateView.visibility != View.GONE) {
                freeDriveCityStateView.visibility = View.GONE
            }
        }

        val altText = formatFreeDriveAltitude(
            altitudeMeters = altitudeMeters,
            gpsAccuracyMeters = gpsAccuracyMeters,
            useMetricUnits = useMetricUnits
        )
        val tempText = formatFreeDriveAmbientTemp(
            ambientWeather = ambientWeather,
            useMetricUnits = useMetricUnits
        )
        val telemetryLine = if (tempText.isNotEmpty()) "$altText • $tempText" else altText
        if (freeDriveAltitudeWeatherView.text != telemetryLine) {
            freeDriveAltitudeWeatherView.text = telemetryLine
        }

        val nextNowTraveling = DirectionProgressFormatter.formatNowTraveling(
            bearingDeg = bearingDeg,
            roadName = normalizedStreet
        )
        if (nowTravelingView.text != nextNowTraveling) {
            nowTravelingView.text = nextNowTraveling
        }

        applyStyling(isNight = isNight, imminent = false, recalculating = false, forceRefresh = true)
    }

    fun updateManeuver(
        step: NavStepPreview,
        isNight: Boolean,
        bearingDeg: Double? = null,
        currentRoadName: String? = null,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750,
        useMetricUnits: Boolean = false,
        alwaysShowCurrentRoadBelowProgressBar: Boolean = false
    ) {
        setFreeDriveLayoutVisible(false)
        if (endTripButtonView.visibility != View.VISIBLE) {
            endTripButtonView.visibility = View.VISIBLE
        }

        val isHighway = CascadingTurnPreviewEvaluator.isHighwayManeuverContext(step)
        val imminent = !step.isRecalculating && isCloseApproach(step.distanceMeters, isHighway)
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
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = exitBadgeView,
                badgeText = badgeText,
                baseSp = if (compactTopBarMode) 11f else 12.5f,
                isCompactLowDpi = isCompactLowDpiMode,
                density = density,
                minBadgeDp = if (compactTopBarMode) 52f else 56f
            )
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
            nextDistance = formatCountdownDistance(step.distanceMeters, useMetricUnits)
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
            formatRemainingTripDistance(step.remainingMeters, useMetricUnits)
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

        val normalizedCurrentRoad = deduplicateRoadDisplay(currentRoadName)
        val roadForNowTraveling = normalizedCurrentRoad.takeIf { it.isNotBlank() }
            ?: nextRoad.takeIf { it.isNotBlank() }
        val nextNowTraveling = DirectionProgressFormatter.formatNowTraveling(
            bearingDeg = bearingDeg,
            roadName = roadForNowTraveling
        )
        if (nowTravelingView.text != nextNowTraveling) {
            nowTravelingView.text = nextNowTraveling
        }

        val bottomCurrentRoadToShow = if (alwaysShowCurrentRoadBelowProgressBar) {
            normalizedCurrentRoad.ifBlank { nextRoad }.takeIf { it.isNotBlank() }
        } else {
            normalizedCurrentRoad.takeIf {
                it.isNotBlank() &&
                    !isDuplicateRoadName(nextRoad, it) &&
                    !isDuplicateRoadName(step.instruction, it)
            }
        }

        if (bottomCurrentRoadToShow != null) {
            if (currentRoadNameView.text != bottomCurrentRoadToShow) {
                currentRoadNameView.text = bottomCurrentRoadToShow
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
            computeRemainingLegProgress(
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

    /**
     * Screen-space touch hit test for the white-on-red `END TRIP` button inside the Primary Turn Card.
     * Accumulates parent offsets so it works accurately on both attached windows and offscreen
     * Android Auto `Surface` FrameLayouts.
     */
    fun hitTestEndTripButton(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE || !isEndTripButtonVisible) return false
        if (endTripButtonView.width <= 0 || endTripButtonView.height <= 0) return false
        var absLeft = endTripButtonView.left
        var absTop = endTripButtonView.top
        var p = endTripButtonView.parent
        while (p is View) {
            if (p.visibility != View.VISIBLE) return false
            absLeft += p.left - p.scrollX
            absTop += p.top - p.scrollY
            p = p.parent
        }
        val pad = 10f * density
        return screenX in (absLeft - pad)..(absLeft + endTripButtonView.width + pad) &&
            screenY in (absTop - pad)..(absTop + endTripButtonView.height + pad)
    }

    internal fun hitTestEndTripButtonLocal(localX: Float, localY: Float): Boolean {
        if (visibility != View.VISIBLE || !isEndTripButtonVisible) return false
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
        applyStyling(isNight = isNight, imminent = lastIsImminent, recalculating = lastRecalculating, forceRefresh = true)
    }

    private fun applyStyling(
        isNight: Boolean,
        imminent: Boolean,
        recalculating: Boolean,
        forceRefresh: Boolean = false
    ) {
        if (!forceRefresh &&
            lastIsNight == isNight &&
            lastIsImminent == imminent &&
            lastRecalculating == recalculating
        ) {
            return
        }
        lastIsNight = isNight
        lastIsImminent = imminent
        lastRecalculating = recalculating

        val accentBorder = when {
            recalculating || imminent -> CLOSE_APPROACH_AMBER_ARGB // #F59E0B
            isNight -> NORMAL_TURN_CYAN_ARGB                       // #00E5FF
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
                imminent && isNight -> CLOSE_APPROACH_AMBER_ARGB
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

        // Free-Drive Status Card colors
        freeDriveStreetView.setTextColor(if (isNight) Color.WHITE else Color.rgb(15, 23, 42))
        freeDriveCityStateView.setTextColor(if (isNight) Color.rgb(148, 163, 184) else Color.rgb(71, 85, 105))
        freeDriveAltitudeWeatherView.setTextColor(
            if (isNight) Color.rgb(125, 211, 252) else Color.rgb(3, 105, 161)
        )
        freeDriveHeadingBadgeDrawable.setColor(
            if (isNight) Color.rgb(18, 33, 54) else Color.rgb(224, 242, 254)
        )
        freeDriveHeadingBadgeDrawable.setStroke(
            dp(1.2f).coerceAtLeast(1),
            if (isNight) NORMAL_TURN_CYAN_ARGB else Color.rgb(2, 132, 199)
        )
        freeDriveHeadingBadgeView.setTextColor(
            if (isNight) NORMAL_TURN_CYAN_ARGB else Color.rgb(3, 105, 161)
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

        // Shift enlarged primary turn arrow from cyan (#00E5FF) to high-urgency amber-orange (#F59E0B)
        // inside close-approach threshold (<= 500 ft surface / <= 0.25 mi highway).
        val arrowTint = when {
            recalculating || imminent -> CLOSE_APPROACH_AMBER_ARGB // #F59E0B
            else -> NORMAL_TURN_CYAN_ARGB                          // #00E5FF
        }
        val arrowBg = when {
            recalculating || imminent -> if (isNight) Color.rgb(48, 28, 8) else Color.rgb(36, 22, 8)
            isNight -> Color.rgb(22, 33, 52)
            else -> Color.rgb(15, 23, 42)
        }
        arrowView.setColors(arrowColor = arrowTint, bgColor = arrowBg)
        directionProgressBar.updateProgress(
            progress = directionProgressBar.progress,
            imminent = imminent || recalculating,
            isNight = isNight
        )
    }

    /**
     * Multi-lane choice arrow strip drawn directly above the main turn arrow.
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
                imminent -> CLOSE_APPROACH_AMBER_ARGB
                isNight -> NORMAL_TURN_CYAN_ARGB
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
        var progress: Float = 1.0f
            private set
        private var imminent: Boolean = false
        private var isNight: Boolean = true

        val currentFillColorArgb: Int
            get() = if (imminent) CLOSE_APPROACH_AMBER_ARGB else NORMAL_TURN_CYAN_ARGB

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        fun updateProgress(progress: Float, imminent: Boolean, isNight: Boolean) {
            val clamped = progress.coerceIn(0.0f, 1.0f)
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
            fillPaint.color = currentFillColorArgb
            if (progress > 0f) {
                val fillWidth = (w * progress).coerceIn(minOf(h, w * progress), w)
                canvas.drawRoundRect(0f, 0f, fillWidth, h, radius, radius, fillPaint)
            }
        }
    }

    internal class ManeuverArrowView(context: Context) : View(context) {
        private var direction: ManeuverDirection = ManeuverDirection.STRAIGHT
        private var arrowColor: Int = NORMAL_TURN_CYAN_ARGB
        private var bgColor: Int = Color.DKGRAY

        val currentArrowColorArgb: Int get() = arrowColor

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
 * Compact secondary turn preview pill (`NEXT` for `activeStepIndex + 1`, or `THEN` for
 * `activeStepIndex + 2`) rendered directly beneath the top-left Primary Turn Card.
 *
 * Styling & Isolation:
 * - Strictly decoupled from Waze IPC hazards (`Heavy Traffic`, `Police`, `Road Hazard`).
 * - Dedicated directional turn-arrow container (`ManeuverArrowView`) and exact route-step distance.
 * - Non-crushing stage badge width so `NEXT` never clips off the left edge (`EXT`).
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
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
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
        AutoHudTextFit.applyNonCrushingTurnStageBadge(
            textView = badgeView,
            stageLabel = "NEXT",
            baseSp = 11f,
            density = density,
            minStageDp = 44f
        )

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
            isSingleLine = true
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
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
            includeFontPadding = false
            minWidth = dp(52f)
            minimumWidth = dp(52f)
            setPadding(dp(6f), dp(1.5f), dp(6f), dp(1.5f))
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
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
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
        AutoHudTextFit.applyNonCrushingTurnStageBadge(
            textView = badgeView,
            stageLabel = badgeView.text.toString().ifBlank { "NEXT" },
            baseSp = 11f,
            density = density,
            minStageDp = if (enabled) 42f else 44f
        )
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
        AutoHudTextFit.applyNonCrushingTurnStageBadge(
            textView = badgeView,
            stageLabel = state.badgeLabel,
            baseSp = 11f,
            density = density,
            minStageDp = if (isCompactLowDpiMode) 42f else 44f
        )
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
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = exitBadgeView,
                badgeText = formattedExit,
                baseSp = 11f,
                isCompactLowDpi = isCompactLowDpiMode,
                density = density,
                minBadgeDp = 50f
            )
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

        val normalizedRoadOrExit = AddressDisplayFormatter.normalizeTriStateRoadName(state.roadOrExitText)
            .ifBlank { state.roadOrExitText }
        if (roadView.text != normalizedRoadOrExit) {
            roadView.text = normalizedRoadOrExit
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
 * Locked 4-slot top-left vertical navigation & hazard stack container on Android Auto:
 * `Primary Card` -> `NEXT` pill -> `THEN` pill -> `Waze Hazard Banner`.
 *
 * Anchored to `visibleArea.left + 12.dp` and `visibleArea.top + 8.dp` with `4.dp–6.dp` spacing
 * and explicit `maxWidth` constraints so `NEXT` never clips off the left edge (`EXT`):
 * 1. [primaryTurnView] (`TurnManeuverHudView`) — permanently mounted top primary maneuver card
 *    in Active Navigation mode, or Free-Drive Status Card when no destination is active.
 * 2. [nextPillView] (`SecondaryTurnPreviewHudView`) — `NEXT` sub-turn pill strictly bound to
 *    `activeStepIndex + 1` (never hijacked by Waze IPC hazards).
 * 3. [thenPillView] (`SecondaryTurnPreviewHudView`) — `THEN` sub-turn pill strictly bound to
 *    `activeStepIndex + 2` on spacious viewports, automatically capped to 1 sub-pill (`NEXT` only)
 *    on compact/short screens (`min(visibleArea.width, visibleArea.height) <= 520px || surfaceDpi <= 160`).
 * 4. [hazardAlertView] (`TopRightAlertHudView`) — single dedicated on-screen home below `THEN` for
 *    Waze `Heavy Traffic`, `Police`, and `Road Hazard` banners (with R8 radar priority).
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
    },
    val thenPillView: SecondaryTurnPreviewHudView = SecondaryTurnPreviewHudView(context).apply {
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

    val nextPillView: SecondaryTurnPreviewHudView get() = secondaryPillView

    var maxConstrainedWidthPx: Int = 0
        private set
    var maxConstrainedHeightPx: Int = 0
        private set
    var currentStage: CascadingTurnHudStage = CascadingTurnHudStage.STAGE_0_HIDDEN
        private set
    private var isCompactLowDpiMode: Boolean = false

    val maxAllowedSubPills: Int
        get() = if (isCompactLowDpiMode) 1 else 2

    val visibleSecondaryBoxCount: Int
        get() {
            var count = 0
            if (nextPillView.visibility == View.VISIBLE) count++
            if (thenPillView.visibility == View.VISIBLE) count++
            return count
        }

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
            nextPillView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            thenPillView,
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
        nextPillView.setCompactLowDpiMode(enabled)
        thenPillView.setCompactLowDpiMode(enabled)
        hazardAlertView.setCompactLowDpiMode(enabled)
        if (enabled && thenPillView.visibility == View.VISIBLE) {
            thenPillView.visibility = View.GONE
        }
        syncChildTopMargins()
        syncStackVisibility()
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

    /**
     * Binds the locked 4-slot vertical stack (`Primary Card` -> `NEXT` -> `THEN` -> `Waze Hazard`)
     * directly to the immutable [ActiveNavigationState]:
     * - Active Navigation (`navState.isActive == true`):
     *   * Permanently mounts [primaryTurnView] at the top of the stack.
     *   * Populates [nextPillView] (`NEXT`) strictly from `navState.nextStep` (`activeStepIndex + 1`).
     *   * Populates [thenPillView] (`THEN`) strictly from `navState.thenStep` (`activeStepIndex + 2`)
     *     on spacious viewports, capping to 1 sub-pill (`NEXT` only) when [isCompactLowDpiMode] is true.
     * - Free-Drive (`navState.isActive == false`):
     *   * Keeps [primaryTurnView] mounted as the **Free-Drive Status Card** (`street` + heading badge,
     *     `city, state`, `ALT` with `< 15m` HDOP gate + ambient temperature).
     *   * Hides both `NEXT` and `THEN` sub-pills while keeping [hazardAlertView] available below.
     */
    fun bindActiveNavigationState(
        navState: ActiveNavigationState,
        isNight: Boolean,
        bearingDeg: Double? = null,
        fallbackCurrentRoadName: String? = null,
        freeDriveCityState: String? = null,
        altitudeMeters: Double? = null,
        gpsAccuracyMeters: Float? = null,
        ambientWeather: AmbientWeatherSnapshot? = null,
        useMetricUnits: Boolean = false,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750
    ) {
        primaryTurnView.bindActiveNavigationState(
            navState = navState,
            isNight = isNight,
            bearingDeg = bearingDeg,
            fallbackCurrentRoadName = fallbackCurrentRoadName,
            freeDriveCityState = freeDriveCityState,
            altitudeMeters = altitudeMeters,
            gpsAccuracyMeters = gpsAccuracyMeters,
            ambientWeather = ambientWeather,
            useMetricUnits = useMetricUnits,
            highwayAdvanceMiles = highwayAdvanceMiles,
            surfaceAdvanceFeet = surfaceAdvanceFeet
        )
        if (primaryTurnView.visibility != View.VISIBLE) {
            primaryTurnView.visibility = View.VISIBLE
        }

        if (navState.isActive && !navState.isRerouting) {
            val nextState = CascadingTurnPreviewEvaluator.buildSubPillFromRouteStep(
                step = navState.nextStep,
                mode = SecondaryTurnPillMode.NEXT,
                useMetricUnits = useMetricUnits
            )
            val thenState = if (!isCompactLowDpiMode && nextState != null) {
                CascadingTurnPreviewEvaluator.buildSubPillFromRouteStep(
                    step = navState.thenStep,
                    mode = SecondaryTurnPillMode.THEN,
                    useMetricUnits = useMetricUnits
                )
            } else {
                null
            }

            if (nextState != null) {
                nextPillView.updatePill(nextState)
                if (nextPillView.visibility != View.VISIBLE) {
                    nextPillView.visibility = View.VISIBLE
                }
            } else if (nextPillView.visibility != View.GONE) {
                nextPillView.visibility = View.GONE
            }

            if (thenState != null) {
                thenPillView.updatePill(thenState)
                if (thenPillView.visibility != View.VISIBLE) {
                    thenPillView.visibility = View.VISIBLE
                }
            } else if (thenPillView.visibility != View.GONE) {
                thenPillView.visibility = View.GONE
            }

            currentStage = if (nextState != null || thenState != null) {
                CascadingTurnHudStage.STAGE_2_PRIMARY_WITH_THEN
            } else {
                CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY
            }
        } else {
            if (nextPillView.visibility != View.GONE) {
                nextPillView.visibility = View.GONE
            }
            if (thenPillView.visibility != View.GONE) {
                thenPillView.visibility = View.GONE
            }
            currentStage = if (navState.isActive) {
                CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY
            } else {
                CascadingTurnHudStage.STAGE_0_HIDDEN
            }
        }

        syncChildTopMargins()
        syncStackVisibility()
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

        val firstPillState = decision.nextPill ?: decision.secondaryPill
        if (firstPillState != null) {
            nextPillView.updatePill(firstPillState)
            if (nextPillView.visibility != View.VISIBLE) {
                nextPillView.visibility = View.VISIBLE
            }
        } else {
            if (nextPillView.visibility != View.GONE) {
                nextPillView.visibility = View.GONE
            }
        }

        val secondPillState = if (!isCompactLowDpiMode) decision.thenPill else null
        if (secondPillState != null) {
            thenPillView.updatePill(secondPillState)
            if (thenPillView.visibility != View.VISIBLE) {
                thenPillView.visibility = View.VISIBLE
            }
        } else {
            if (thenPillView.visibility != View.GONE) {
                thenPillView.visibility = View.GONE
            }
        }

        syncChildTopMargins()
        syncStackVisibility()
    }

    /**
     * Updates the visibility of the stacked [hazardAlertView] below `THEN` and re-synchronizes
     * the `4.dp–6.dp` vertical spacing and parent container visibility.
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
     * Hides the navigation Turn Card and `NEXT`/`THEN` pills while preserving any active Waze/Radar
     * hazard banner in the top-left stack unless [includeHazardAlert] is true.
     */
    fun hideAll(includeHazardAlert: Boolean = false) {
        currentStage = CascadingTurnHudStage.STAGE_0_HIDDEN
        if (primaryTurnView.visibility != View.GONE) {
            primaryTurnView.visibility = View.GONE
        }
        if (nextPillView.visibility != View.GONE) {
            nextPillView.visibility = View.GONE
        }
        if (thenPillView.visibility != View.GONE) {
            thenPillView.visibility = View.GONE
        }
        if (includeHazardAlert && hazardAlertView.visibility != View.GONE) {
            hazardAlertView.visibility = View.GONE
        }
        syncChildTopMargins()
        syncStackVisibility()
    }

    fun syncStackVisibility() {
        val anyVisible = primaryTurnView.visibility == View.VISIBLE ||
            nextPillView.visibility == View.VISIBLE ||
            thenPillView.visibility == View.VISIBLE ||
            hazardAlertView.visibility == View.VISIBLE
        val targetStackVisibility = if (anyVisible) View.VISIBLE else View.GONE
        if (visibility != targetStackVisibility) {
            visibility = targetStackVisibility
        }
    }

    fun syncChildTopMargins() {
        val gapPx = dp(if (isCompactLowDpiMode) STACK_GAP_COMPACT_DP else STACK_GAP_STANDARD_DP)
        var hasVisibleAbove = primaryTurnView.visibility == View.VISIBLE

        (nextPillView.layoutParams as? LayoutParams)?.let { lp ->
            val desiredTop = if (nextPillView.visibility == View.VISIBLE && hasVisibleAbove) gapPx else 0
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                nextPillView.layoutParams = lp
            }
        }
        if (nextPillView.visibility == View.VISIBLE) {
            hasVisibleAbove = true
        }

        (thenPillView.layoutParams as? LayoutParams)?.let { lp ->
            val desiredTop = if (thenPillView.visibility == View.VISIBLE && hasVisibleAbove) gapPx else 0
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                thenPillView.layoutParams = lp
            }
        }
        if (thenPillView.visibility == View.VISIBLE) {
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

        if (maxConstrainedHeightPx > 0 && measuredHeight > maxConstrainedHeightPx) {
            setMeasuredDimension(measuredWidth, maxConstrainedHeightPx)
        }
    }
}

