package com.example.service

import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import kotlin.math.abs

/**
 * Road grade / class tier tracked for overpass and parallel-street snap hysteresis.
 */
enum class OverpassRoadTier {
    UNKNOWN,
    SURFACE,
    RAMP,
    MOTORWAY
}

/**
 * Output action emitted by [TbtStepWatchdog] on each location tick.
 */
sealed class TbtWatchdogAction {
    data object None : TbtWatchdogAction()

    data class ForceAdvanceNextStep(
        val targetStepIndex: Int,
        val reason: String
    ) : TbtWatchdogAction()

    data class TriggerRouteResnap(
        val reason: String
    ) : TbtWatchdogAction()
}

/**
 * Pure, deterministic state machine implementing:
 *
 * 1. **Step-Completion Forward-Progress Watchdog**:
 *    If `distanceToManeuver` stalls within `150–250 ft` (`45.72–76.20 m`) for more than `3 seconds`
 *    while vehicle speed exceeds `35 mph`, checks whether vehicle bearing aligns within `±25°` of
 *    the next route leg OR `distanceToNextManeuver` is decreasing. If true, force-advances to the
 *    next active step.
 *
 * 2. **Off-Route / Stale Maneuver Regression Guard**:
 *    If distance to a stuck maneuver node increases by `+50 ft` (`15.24 m`) above its recorded
 *    minimum without a heading match to the active or next leg, emits [TbtWatchdogAction.TriggerRouteResnap]
 *    so the navigator immediately attempts a local route re-snap (and silent reroute if off-corridor).
 *
 * 3. **Overpass Road-Class & Grade-Separation Hysteresis**:
 *    Tracks confirmed [OverpassRoadTier] and settled GPS altitude baseline (only once horizontal
 *    accuracy settles below `15 m`) so driving on a surface street beneath or parallel to an
 *    overpass does not prematurely snap onto the highway or emit false `"CONTINUE"` highway prompts
 *    without traversing a ramp link.
 */
class TbtStepWatchdog {

    companion object {
        const val FEET_TO_METERS: Double = 0.3048
        const val METERS_TO_FEET: Double = 3.2808399
        const val MPS_TO_MPH: Double = 2.23693629

        const val STALL_MIN_DISTANCE_FEET: Double = 150.0
        const val STALL_MAX_DISTANCE_FEET: Double = 250.0
        const val STALL_MIN_DISTANCE_METERS: Double = STALL_MIN_DISTANCE_FEET * FEET_TO_METERS // 45.72 m
        const val STALL_MAX_DISTANCE_METERS: Double = STALL_MAX_DISTANCE_FEET * FEET_TO_METERS // 76.20 m
        const val STALL_DURATION_MS: Long = 3_000L
        const val STALL_MIN_SPEED_MPH: Double = 35.0
        const val NEXT_LEG_BEARING_TOLERANCE_DEG: Double = 25.0

        const val REGRESSION_INCREASE_FEET: Double = 50.0
        const val REGRESSION_INCREASE_METERS: Double = REGRESSION_INCREASE_FEET * FEET_TO_METERS // 15.24 m
        const val REGRESSION_ARM_MAX_METERS: Double = 140.0
        const val RESNAP_COOLDOWN_MS: Long = 4_000L

        const val GRADE_ALTITUDE_ACCURACY_MAX_METERS: Float = 15f
        const val GRADE_SEPARATION_DELTA_METERS: Double = 4.5

        fun isRampManeuver(direction: ManeuverDirection): Boolean = when (direction) {
            ManeuverDirection.RAMP_LEFT,
            ManeuverDirection.RAMP_RIGHT,
            ManeuverDirection.MERGE,
            ManeuverDirection.MERGE_LEFT,
            ManeuverDirection.MERGE_RIGHT,
            ManeuverDirection.FORK_LEFT,
            ManeuverDirection.FORK_RIGHT -> true
            else -> false
        }

        /**
         * Estimates the outgoing bearing (degrees 0..360) of the leg immediately following [stepIndex].
         */
        fun computeNextLegBearingDeg(plan: OpenRoutePlan, stepIndex: Int): Double? {
            val steps = plan.steps
            val currentStep = steps.getOrNull(stepIndex) ?: return null
            val nextStep = steps.getOrNull(stepIndex + 1)

            // Prefer exact route polyline tangent starting just past the current maneuver node
            if (plan.points.size >= 3) {
                val maneuverPt = LatLngPoint(currentStep.maneuverLat, currentStep.maneuverLng)
                var nearestIdx = 0
                var bestDist = Double.MAX_VALUE
                for (i in plan.points.indices) {
                    val d = AheadFilter.haversineMeters(plan.points[i], maneuverPt)
                    if (d < bestDist) {
                        bestDist = d
                        nearestIdx = i
                    }
                }
                val startPt = plan.points[nearestIdx]
                for (j in (nearestIdx + 1) until plan.points.size) {
                    val candidate = plan.points[j]
                    if (AheadFilter.haversineMeters(startPt, candidate) >= 25.0) {
                        return AheadFilter.bearingDegrees(startPt, candidate)
                    }
                }
            }

            if (nextStep != null) {
                val a = LatLngPoint(currentStep.maneuverLat, currentStep.maneuverLng)
                val b = LatLngPoint(nextStep.maneuverLat, nextStep.maneuverLng)
                if (AheadFilter.haversineMeters(a, b) >= 10.0) {
                    return AheadFilter.bearingDegrees(a, b)
                }
            }
            return null
        }

        /**
         * Returns true if [step] is a highway "Continue" / straight-through prompt that should NOT
         * prematurely activate while the vehicle is locked on a surface street beneath an overpass
         * without having traversed a ramp link.
         */
        fun isPrematureHighwayContinueStep(
            step: OpenRouteStep,
            stepIsHighway: Boolean,
            currentRoadTier: OverpassRoadTier,
            traversedRampLink: Boolean
        ): Boolean {
            if (currentRoadTier != OverpassRoadTier.SURFACE || traversedRampLink) return false
            if (!stepIsHighway) return false
            if (isRampManeuver(step.maneuverDirection)) return false
            val instrUpper = step.instruction.uppercase()
            return step.maneuverDirection == ManeuverDirection.STRAIGHT ||
                instrUpper.startsWith("CONTINUE") ||
                instrUpper.startsWith("KEEP ")
        }
    }

    private var trackedStepIndex: Int = -1
    private var stallEnteredAtMs: Long? = null
    private var minDistanceToStepMeters: Double = Double.MAX_VALUE
    private var prevDistanceToNextStepMeters: Double? = null
    private var consecutiveNextStepDecreases: Int = 0
    private var lastResnapAtMs: Long = 0L

    private var currentRoadTier: OverpassRoadTier = OverpassRoadTier.UNKNOWN
    private var traversedRampLink: Boolean = false
    private var baselineAltitudeMeters: Double? = null
    private var lastConfirmedAltitudeMeters: Double? = null

    fun reset() {
        trackedStepIndex = -1
        stallEnteredAtMs = null
        minDistanceToStepMeters = Double.MAX_VALUE
        prevDistanceToNextStepMeters = null
        consecutiveNextStepDecreases = 0
        lastResnapAtMs = 0L
        currentRoadTier = OverpassRoadTier.UNKNOWN
        traversedRampLink = false
        baselineAltitudeMeters = null
        lastConfirmedAltitudeMeters = null
    }

    fun resetStepProgress(newStepIndex: Int) {
        trackedStepIndex = newStepIndex
        stallEnteredAtMs = null
        minDistanceToStepMeters = Double.MAX_VALUE
        prevDistanceToNextStepMeters = null
        consecutiveNextStepDecreases = 0
    }

    fun currentRoadTier(): OverpassRoadTier = currentRoadTier

    fun hasTraversedRampLink(): Boolean = traversedRampLink

    /**
     * Returns vertical altitude delta relative to the current road-tier baseline when GPS altitude
     * is locked with horizontal accuracy `< 15m`, or `null` if altitude is unsettled.
     */
    fun elevationDeltaFromBaselineMeters(): Double? {
        val base = baselineAltitudeMeters ?: return null
        val cur = lastConfirmedAltitudeMeters ?: return null
        return cur - base
    }

    /**
     * Updates road-class and altitude continuity state from live GPS + road metadata.
     */
    fun updateGradeAndRoadClass(
        isOnMotorwaySegment: Boolean,
        isOnRampStep: Boolean,
        speedMph: Double,
        altitudeMeters: Double?,
        horizontalAccuracyMeters: Float?
    ) {
        val altitudeTrusted = altitudeMeters != null &&
            altitudeMeters.isFinite() &&
            horizontalAccuracyMeters != null &&
            horizontalAccuracyMeters in 0.1f..GRADE_ALTITUDE_ACCURACY_MAX_METERS

        if (altitudeTrusted && altitudeMeters != null) {
            lastConfirmedAltitudeMeters = altitudeMeters
            if (baselineAltitudeMeters == null) {
                baselineAltitudeMeters = altitudeMeters
            }
        }

        if (isOnRampStep) {
            traversedRampLink = true
            currentRoadTier = OverpassRoadTier.RAMP
            return
        }

        when (currentRoadTier) {
            OverpassRoadTier.UNKNOWN -> {
                currentRoadTier = if (isOnMotorwaySegment) {
                    OverpassRoadTier.MOTORWAY
                } else {
                    OverpassRoadTier.SURFACE
                }
                if (altitudeTrusted) {
                    baselineAltitudeMeters = altitudeMeters
                }
            }
            OverpassRoadTier.RAMP -> {
                val nextTier = if (isOnMotorwaySegment) OverpassRoadTier.MOTORWAY else OverpassRoadTier.SURFACE
                currentRoadTier = nextTier
                if (altitudeTrusted) {
                    baselineAltitudeMeters = altitudeMeters
                }
            }
            OverpassRoadTier.SURFACE -> {
                // Only promote SURFACE -> MOTORWAY if a ramp link was traversed OR speed & grade
                // unambiguously indicate highway entry (never jump mid-overpass on a surface street).
                val altDelta = elevationDeltaFromBaselineMeters()?.let { abs(it) } ?: 0.0
                if (isOnMotorwaySegment && (traversedRampLink || (speedMph >= 52.0 && altDelta >= GRADE_SEPARATION_DELTA_METERS))) {
                    currentRoadTier = OverpassRoadTier.MOTORWAY
                    traversedRampLink = false
                    if (altitudeTrusted) {
                        baselineAltitudeMeters = altitudeMeters
                    }
                } else if (altitudeTrusted && altitudeMeters != null && baselineAltitudeMeters != null) {
                    // Gently track rolling surface terrain slope
                    baselineAltitudeMeters = baselineAltitudeMeters!! * 0.85 + altitudeMeters * 0.15
                }
            }
            OverpassRoadTier.MOTORWAY -> {
                if (!isOnMotorwaySegment && (traversedRampLink || speedMph < 32.0)) {
                    currentRoadTier = OverpassRoadTier.SURFACE
                    traversedRampLink = false
                    if (altitudeTrusted) {
                        baselineAltitudeMeters = altitudeMeters
                    }
                } else if (altitudeTrusted && altitudeMeters != null && baselineAltitudeMeters != null) {
                    baselineAltitudeMeters = baselineAltitudeMeters!! * 0.85 + altitudeMeters * 0.15
                }
            }
        }
    }

    /**
     * Evaluates the active maneuver step for stalled forward progress or `+50 ft` regression.
     */
    fun evaluateStep(
        stepIndex: Int,
        totalSteps: Int,
        distanceToManeuverMeters: Double,
        distanceToNextManeuverMeters: Double?,
        speedMph: Double,
        vehicleBearingDeg: Double?,
        nextLegBearingDeg: Double?,
        currentLegBearingDeg: Double?,
        nowMs: Long
    ): TbtWatchdogAction {
        if (stepIndex < 0 || stepIndex >= totalSteps || !distanceToManeuverMeters.isFinite()) {
            return TbtWatchdogAction.None
        }

        if (trackedStepIndex != stepIndex) {
            resetStepProgress(stepIndex)
        }

        val safeDistMeters = distanceToManeuverMeters.coerceAtLeast(0.0)
        if (safeDistMeters < minDistanceToStepMeters) {
            minDistanceToStepMeters = safeDistMeters
        }

        val isNextStepDecreasing = if (distanceToNextManeuverMeters != null && distanceToNextManeuverMeters.isFinite()) {
            val prev = prevDistanceToNextStepMeters
            prevDistanceToNextStepMeters = distanceToNextManeuverMeters
            if (prev != null && distanceToNextManeuverMeters < prev - 1.5) {
                consecutiveNextStepDecreases++
                true
            } else {
                consecutiveNextStepDecreases = 0
                false
            }
        } else {
            prevDistanceToNextStepMeters = null
            consecutiveNextStepDecreases = 0
            false
        }

        val bearingAlignedWithNextLeg = vehicleBearingDeg != null &&
            nextLegBearingDeg != null &&
            AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, nextLegBearingDeg) <= NEXT_LEG_BEARING_TOLERANCE_DEG

        val bearingAlignedWithCurrentLeg = vehicleBearingDeg != null &&
            currentLegBearingDeg != null &&
            AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, currentLegBearingDeg) <= NEXT_LEG_BEARING_TOLERANCE_DEG

        // 1. Forward-Progress Check:
        //    distanceToManeuver stalls within 150–250 ft for > 3 seconds while speed > 35 mph.
        val inStallWindow = safeDistMeters in STALL_MIN_DISTANCE_METERS..STALL_MAX_DISTANCE_METERS
        if (inStallWindow && speedMph > STALL_MIN_SPEED_MPH) {
            val enteredAt = stallEnteredAtMs ?: nowMs.also { stallEnteredAtMs = it }
            val stalledForMs = (nowMs - enteredAt).coerceAtLeast(0L)
            if (stalledForMs > STALL_DURATION_MS &&
                stepIndex < totalSteps - 1 &&
                (bearingAlignedWithNextLeg || isNextStepDecreasing)
            ) {
                val targetIdx = stepIndex + 1
                val reason = when {
                    bearingAlignedWithNextLeg && isNextStepDecreasing ->
                        "Stalled ${"%.0f".format(safeDistMeters * METERS_TO_FEET)} ft (>3s, ${speedMph.toInt()} mph) — next-leg bearing aligned & distance shrinking"
                    bearingAlignedWithNextLeg ->
                        "Stalled ${"%.0f".format(safeDistMeters * METERS_TO_FEET)} ft (>3s, ${speedMph.toInt()} mph) — bearing within ±25° of next leg"
                    else ->
                        "Stalled ${"%.0f".format(safeDistMeters * METERS_TO_FEET)} ft (>3s, ${speedMph.toInt()} mph) — distance to next maneuver decreasing"
                }
                resetStepProgress(targetIdx)
                return TbtWatchdogAction.ForceAdvanceNextStep(targetStepIndex = targetIdx, reason = reason)
            }
        } else {
            stallEnteredAtMs = null
        }

        // 2. Receding Completed-Maneuver Check:
        //    When passing a highway ramp/merge node (e.g. 225–235 ft lateral offset > 48m advance radius)
        //    and distance then recedes by >= +50 ft (15.24 m) while aligned with the next leg or
        //    shrinking distance to the following step, immediately advance to the next maneuver.
        val regressionMeters = safeDistMeters - minDistanceToStepMeters
        val passedCloseApproach = minDistanceToStepMeters <= 95.0
        if (passedCloseApproach &&
            regressionMeters >= REGRESSION_INCREASE_METERS &&
            stepIndex < totalSteps - 1 &&
            (bearingAlignedWithNextLeg || isNextStepDecreasing)
        ) {
            val targetIdx = stepIndex + 1
            val minFt = (minDistanceToStepMeters * METERS_TO_FEET).toInt()
            val increaseFt = (regressionMeters * METERS_TO_FEET).toInt()
            val reason = "Passed maneuver at ${minFt} ft min (+${increaseFt} ft receding) with next-leg progression"
            resetStepProgress(targetIdx)
            return TbtWatchdogAction.ForceAdvanceNextStep(targetStepIndex = targetIdx, reason = reason)
        }

        // 3. Off-Route / Stuck Node Regression Check:
        //    Distance increases by >= +50 ft (15.24 m) from recorded minimum without a heading match.
        val armedForRegression = minDistanceToStepMeters <= REGRESSION_ARM_MAX_METERS
        val cooldownReady = (nowMs - lastResnapAtMs) >= RESNAP_COOLDOWN_MS
        if (armedForRegression &&
            regressionMeters >= REGRESSION_INCREASE_METERS &&
            !bearingAlignedWithNextLeg &&
            !bearingAlignedWithCurrentLeg &&
            cooldownReady
        ) {
            lastResnapAtMs = nowMs
            val increaseFt = (regressionMeters * METERS_TO_FEET).toInt()
            val minFt = (minDistanceToStepMeters * METERS_TO_FEET).toInt()
            return TbtWatchdogAction.TriggerRouteResnap(
                reason = "Maneuver distance increased +$increaseFt ft from ${minFt} ft min without heading match"
            )
        }

        return TbtWatchdogAction.None
    }
}
