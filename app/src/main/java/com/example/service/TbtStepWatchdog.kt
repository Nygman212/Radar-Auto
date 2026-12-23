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

    data class ClearPassedManeuver(
        val stepIndex: Int,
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
        const val CITY_STALL_MIN_SPEED_MPH: Double = 8.0
        const val PASSED_ZERO_DISTANCE_METERS: Double = 0.0
        const val DETERMINISTIC_ADVANCE_RADIUS_METERS: Double = 25.0 // ~82 ft deterministic step advance radius
        const val NEXT_LEG_BEARING_TOLERANCE_DEG: Double = 25.0

        const val REGRESSION_INCREASE_FEET: Double = 50.0
        const val REGRESSION_INCREASE_METERS: Double = REGRESSION_INCREASE_FEET * FEET_TO_METERS // 15.24 m
        const val DIRECTIONAL_TURN_MIN_ANGLE_DEG: Double = 35.0
        const val DIRECTIONAL_TURN_RECEDING_METERS: Double = 29.0 // ~95 ft receding margin when heading has not rotated
        const val DIRECTIONAL_TURN_POST_PASS_HEADING_CONE_DEG: Double = 35.0
        const val DIRECTIONAL_TURN_CLEAR_PROGRESSION_MIN_TICKS: Int = 2
        const val REGRESSION_ARM_MAX_METERS: Double = 140.0
        const val RESNAP_COOLDOWN_MS: Long = 4_000L

        const val GRADE_ALTITUDE_ACCURACY_MAX_METERS: Float = 15f
        const val GRADE_SEPARATION_DELTA_METERS: Double = 4.5

        const val OFF_ROUTE_HYSTERESIS_CROSS_TRACK_METERS: Double = 35.0
        const val OFF_ROUTE_HYSTERESIS_HEADING_DIVERGENCE_DEG: Double = 45.0
        const val OFF_ROUTE_HYSTERESIS_REQUIRED_TICKS: Int = 3
        const val TURN_VERTEX_SUPPRESSION_RADIUS_METERS: Double = 55.0

        const val ACTIVE_SEGMENT_SPEED_LIMIT_BEARING_TOLERANCE_DEG: Double = 30.0
        const val ACTIVE_SEGMENT_SPEED_LIMIT_MAX_LATERAL_METERS: Double = 25.0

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
         * Validates whether a candidate speed-limit or snapped road-speed observation belongs to
         * the currently snapped active route segment using road-class continuity, a `±30°` bearing
         * tolerance, and a `<= 25m` lateral corridor distance.
         *
         * Prevents parallel limited-access highways (e.g., Henry Hudson Pkwy / NY-9A while driving
         * north on Columbus Ave) from hijacking `LIMIT` (`50`) or snapped road speed (`62`).
         */
        fun isCandidateLockedToActiveRouteSegment(
            lateralDistanceMeters: Double,
            vehicleOrCandidateBearingDeg: Double?,
            activeSegmentBearingDeg: Double?,
            activeSegmentIsHighway: Boolean,
            candidateIsHighway: Boolean
        ): Boolean {
            if (!lateralDistanceMeters.isFinite() ||
                lateralDistanceMeters < 0.0 ||
                lateralDistanceMeters > ACTIVE_SEGMENT_SPEED_LIMIT_MAX_LATERAL_METERS
            ) {
                return false
            }
            if (activeSegmentIsHighway != candidateIsHighway) {
                return false
            }
            if (vehicleOrCandidateBearingDeg != null &&
                activeSegmentBearingDeg != null &&
                AheadFilter.shortestCircularAngleDiffDeg(
                    vehicleOrCandidateBearingDeg,
                    activeSegmentBearingDeg
                ) > ACTIVE_SEGMENT_SPEED_LIMIT_BEARING_TOLERANCE_DEG
            ) {
                return false
            }
            return true
        }

        /**
         * Estimates the outgoing bearing (degrees 0..360) of the leg immediately following [stepIndex].
         */
        fun computeNextLegBearingDeg(plan: OpenRoutePlan, stepIndex: Int): Double? {
            return runCatching {
                val steps = plan.steps
                if (steps.isEmpty()) return null
                val currentStep = steps.getOrNull(stepIndex) ?: return null
                val nextStep = steps.getOrNull(stepIndex + 1)

                // Prefer exact route polyline tangent starting just past the current maneuver node
                val points = plan.points
                if (points.size >= 3) {
                    val maneuverPt = LatLngPoint(currentStep.maneuverLat, currentStep.maneuverLng)
                    var nearestIdx = -1
                    var bestDist = Double.MAX_VALUE
                    for (i in points.indices) {
                        val pt = points.getOrNull(i) ?: continue
                        val d = AheadFilter.haversineMeters(pt, maneuverPt)
                        if (d < bestDist) {
                            bestDist = d
                            nearestIdx = i
                        }
                    }
                    val startPt = points.getOrNull(nearestIdx)
                    if (startPt != null) {
                        for (j in (nearestIdx + 1) until points.size) {
                            val candidate = points.getOrNull(j) ?: continue
                            if (AheadFilter.haversineMeters(startPt, candidate) >= 25.0) {
                                return AheadFilter.bearingDegrees(startPt, candidate)
                            }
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
                null
            }.onFailure { err ->
                CrashRingBuffer.recordBoundaryException(
                    source = "TBT_WATCHDOG_BEARING",
                    throwable = err,
                    extraContext = "stepIndex=$stepIndex steps=${plan.steps.size} points=${plan.points.size}"
                )
            }.getOrNull()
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
    private var consecutiveOffRouteTicks: Int = 0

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
        consecutiveOffRouteTicks = 0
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
        consecutiveOffRouteTicks = 0
    }

    fun consecutiveOffRouteTickCount(): Int = consecutiveOffRouteTicks

    /**
     * Off-route hysteresis gate before emitting `isRerouting = true` (`REROUTING...`):
     * - Requires lateral cross-track error `> 35m` AND heading divergence `> 45°` for at least
     *   `3` consecutive `1 Hz` ticks.
     * - Suppresses false reroute strikes while turning cleanly onto the active or next step vertex.
     */
    fun evaluateOffRouteHysteresis(
        crossTrackMeters: Double,
        vehicleBearingDeg: Double?,
        currentLegBearingDeg: Double?,
        nextLegBearingDeg: Double?,
        distanceToCurrentStepVertexMeters: Double,
        distanceToNextStepVertexMeters: Double? = null
    ): Boolean {
        val nearTurnVertex = (distanceToCurrentStepVertexMeters.isFinite() &&
            distanceToCurrentStepVertexMeters <= TURN_VERTEX_SUPPRESSION_RADIUS_METERS) ||
            (distanceToNextStepVertexMeters != null &&
                distanceToNextStepVertexMeters.isFinite() &&
                distanceToNextStepVertexMeters <= TURN_VERTEX_SUPPRESSION_RADIUS_METERS)

        val currentHeadingDiff = if (vehicleBearingDeg != null && currentLegBearingDeg != null) {
            AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, currentLegBearingDeg)
        } else {
            null
        }
        val nextHeadingDiff = if (vehicleBearingDeg != null && nextLegBearingDeg != null) {
            AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, nextLegBearingDeg)
        } else {
            null
        }
        val minHeadingDivergenceDeg = when {
            currentHeadingDiff != null && nextHeadingDiff != null -> minOf(currentHeadingDiff, nextHeadingDiff)
            currentHeadingDiff != null -> currentHeadingDiff
            nextHeadingDiff != null -> nextHeadingDiff
            else -> 0.0
        }

        // Suppress false reroutes while turning cleanly onto the next active step vertex
        if (nearTurnVertex && minHeadingDivergenceDeg <= OFF_ROUTE_HYSTERESIS_HEADING_DIVERGENCE_DEG) {
            consecutiveOffRouteTicks = 0
            return false
        }

        val crossTrackExceeded = crossTrackMeters.isFinite() &&
            crossTrackMeters > OFF_ROUTE_HYSTERESIS_CROSS_TRACK_METERS
        val headingDiverged = minHeadingDivergenceDeg > OFF_ROUTE_HYSTERESIS_HEADING_DIVERGENCE_DEG

        return if (crossTrackExceeded && headingDiverged) {
            consecutiveOffRouteTicks++
            consecutiveOffRouteTicks >= OFF_ROUTE_HYSTERESIS_REQUIRED_TICKS
        } else {
            consecutiveOffRouteTicks = 0
            false
        }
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
        nowMs: Long,
        projectedProgressMeters: Double? = null,
        stepCumulativeOffsetMeters: Double? = null,
        maneuverDirection: ManeuverDirection? = null
    ): TbtWatchdogAction {
        if (totalSteps <= 0 || stepIndex < 0 || stepIndex >= totalSteps) {
            if (totalSteps > 0 && stepIndex != -1) {
                CrashRingBuffer.recordBoundaryException(
                    source = "TBT_WATCHDOG_BOUNDS",
                    throwable = IndexOutOfBoundsException("stepIndex=$stepIndex outside 0..${totalSteps - 1}"),
                    extraContext = "totalSteps=$totalSteps"
                )
            }
            return TbtWatchdogAction.None
        }
        if (!distanceToManeuverMeters.isFinite()) {
            CrashRingBuffer.recordBoundaryException(
                source = "TBT_WATCHDOG_NON_FINITE_DIST",
                throwable = IllegalArgumentException("Non-finite distanceToManeuverMeters=$distanceToManeuverMeters"),
                extraContext = "stepIndex=$stepIndex totalSteps=$totalSteps"
            )
            return TbtWatchdogAction.None
        }

        if (trackedStepIndex != stepIndex) {
            resetStepProgress(stepIndex)
        }

        val hasCumulativeProjection = projectedProgressMeters != null &&
            stepCumulativeOffsetMeters != null &&
            projectedProgressMeters.isFinite() &&
            stepCumulativeOffsetMeters.isFinite() &&
            stepCumulativeOffsetMeters > 0.0
        val passedCumulativeOffset = hasCumulativeProjection &&
            projectedProgressMeters!! >= stepCumulativeOffsetMeters!!

        val isDirectionalTurn = when {
            maneuverDirection != null ->
                maneuverDirection != ManeuverDirection.DEPART &&
                    maneuverDirection != ManeuverDirection.ARRIVE &&
                    maneuverDirection != ManeuverDirection.STRAIGHT
            currentLegBearingDeg != null && nextLegBearingDeg != null &&
                currentLegBearingDeg.isFinite() && nextLegBearingDeg.isFinite() ->
                AheadFilter.shortestCircularAngleDiffDeg(currentLegBearingDeg, nextLegBearingDeg) >=
                    NavigatorHolder.SPLIT_JUNCTION_MIN_TURN_ANGLE_DEG
            vehicleBearingDeg != null && nextLegBearingDeg != null &&
                vehicleBearingDeg.isFinite() && nextLegBearingDeg.isFinite() ->
                AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, nextLegBearingDeg) >
                    NEXT_LEG_BEARING_TOLERANCE_DEG
            else -> false
        }

        val shouldDeterministicAdvance = if (isDirectionalTurn && stepIndex < totalSteps - 1) {
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = maneuverDirection ?: ManeuverDirection.LEFT,
                distanceToManeuverMeters = distanceToManeuverMeters,
                projectedProgressMeters = if (hasCumulativeProjection) projectedProgressMeters else null,
                stepTargetOffsetMeters = if (hasCumulativeProjection) stepCumulativeOffsetMeters else null,
                vehicleBearingDeg = vehicleBearingDeg,
                approachLegBearingDeg = currentLegBearingDeg,
                nextLegBearingDeg = nextLegBearingDeg,
                stepAdvanceRadiusMeters = DETERMINISTIC_ADVANCE_RADIUS_METERS
            )
        } else {
            distanceToManeuverMeters <= PASSED_ZERO_DISTANCE_METERS ||
                passedCumulativeOffset ||
                (stepIndex < totalSteps - 1 && distanceToManeuverMeters < DETERMINISTIC_ADVANCE_RADIUS_METERS)
        }

        // 0. Immediate Passed-Intersection / Deterministic Advance Check:
        //    For directional turns, honors NavigatorHolder.shouldAdvanceActiveManeuverStep (+8m past
        //    anchor or post-turn heading alignment onto nextLegBearingDeg, never popping < 25m early).
        if (shouldDeterministicAdvance) {
            return if (stepIndex < totalSteps - 1) {
                val targetIdx = stepIndex + 1
                resetStepProgress(targetIdx)
                TbtWatchdogAction.ForceAdvanceNextStep(
                    targetStepIndex = targetIdx,
                    reason = if (passedCumulativeOffset) {
                        "Projected polyline progress passed step cumulative offset — deterministic step advance"
                    } else {
                        "Reached maneuver — deterministic step advance"
                    }
                )
            } else {
                resetStepProgress(stepIndex)
                TbtWatchdogAction.ClearPassedManeuver(
                    stepIndex = stepIndex,
                    reason = "Passed final maneuver (<= 0 ft) — clearing stale turn"
                )
            }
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

        val requiresDirectionalTurnGate = when {
            maneuverDirection != null -> NavigatorHolder.requiresDirectionalTurnHeadingGate(
                maneuverDirection = maneuverDirection,
                approachLegBearingDeg = currentLegBearingDeg,
                nextLegBearingDeg = nextLegBearingDeg,
                minTurnAngleDeg = DIRECTIONAL_TURN_MIN_ANGLE_DEG
            )
            currentLegBearingDeg != null && nextLegBearingDeg != null &&
                currentLegBearingDeg.isFinite() && nextLegBearingDeg.isFinite() ->
                AheadFilter.shortestCircularAngleDiffDeg(currentLegBearingDeg, nextLegBearingDeg) >=
                    DIRECTIONAL_TURN_MIN_ANGLE_DEG
            else -> false
        }

        val headingRotatedTowardNextLeg = NavigatorHolder.isPostTurnHeadingAlignedWithNextLeg(
            vehicleBearingDeg = vehicleBearingDeg,
            approachLegBearingDeg = currentLegBearingDeg,
            nextLegBearingDeg = nextLegBearingDeg,
            maxDeltaDeg = DIRECTIONAL_TURN_POST_PASS_HEADING_CONE_DEG
        )

        // 1. Forward-Progress Stall Check:
        //    distanceToManeuver stalls within 150–250 ft for > 3 seconds:
        //    - Allows city & highway advance at >= 8 mph when heading aligns within ±25° of next leg
        //    - Also allows highway (> 35 mph) advance on non-directional / shallow / ramp maneuvers
        //      when distance to the next maneuver is shrinking
        val inStallWindow = safeDistMeters in STALL_MIN_DISTANCE_METERS..STALL_MAX_DISTANCE_METERS
        if (inStallWindow && speedMph >= CITY_STALL_MIN_SPEED_MPH) {
            val enteredAt = stallEnteredAtMs ?: nowMs.also { stallEnteredAtMs = it }
            val stalledForMs = (nowMs - enteredAt).coerceAtLeast(0L)
            val qualifiedForwardProgress = if (requiresDirectionalTurnGate) {
                bearingAlignedWithNextLeg && headingRotatedTowardNextLeg
            } else {
                bearingAlignedWithNextLeg ||
                    (speedMph > STALL_MIN_SPEED_MPH && isNextStepDecreasing)
            }
            if (stalledForMs > STALL_DURATION_MS && qualifiedForwardProgress) {
                val reason = when {
                    bearingAlignedWithNextLeg && isNextStepDecreasing ->
                        "Stalled ${"%.0f".format(safeDistMeters * METERS_TO_FEET)} ft (>3s, ${speedMph.toInt()} mph) — next-leg bearing aligned & distance shrinking"
                    bearingAlignedWithNextLeg ->
                        "Stalled ${"%.0f".format(safeDistMeters * METERS_TO_FEET)} ft (>3s, ${speedMph.toInt()} mph) — bearing within ±25° of next leg"
                    else ->
                        "Stalled ${"%.0f".format(safeDistMeters * METERS_TO_FEET)} ft (>3s, ${speedMph.toInt()} mph) — distance to next maneuver decreasing"
                }
                return if (stepIndex < totalSteps - 1) {
                    val targetIdx = stepIndex + 1
                    resetStepProgress(targetIdx)
                    TbtWatchdogAction.ForceAdvanceNextStep(targetStepIndex = targetIdx, reason = reason)
                } else {
                    resetStepProgress(stepIndex)
                    TbtWatchdogAction.ClearPassedManeuver(stepIndex = stepIndex, reason = reason)
                }
            }
        } else {
            stallEnteredAtMs = null
        }

        // 2. Receding Completed-Maneuver Check:
        //    - Straight/continue/ramp/merge & shallow (< 35°) maneuvers advance at >= +50 ft (15.24 m)
        //      receding past close approach with next-leg progression.
        //    - >= 35° directional turns (`LEFT`, `RIGHT`, `SHARP_*`, `SLIGHT_* >= 35°`) require EITHER
        //      confirmed post-turn heading rotation toward nextLegBearingDeg (at >= +50 ft receding) OR
        //      a larger >= 29 m (~95 ft) receding margin with clear multi-tick next-leg progression,
        //      preventing premature advances at 19–20 ft min (+55–58 ft receding) in turn lanes.
        val regressionMeters = safeDistMeters - minDistanceToStepMeters
        val passedCloseApproach = minDistanceToStepMeters <= 95.0
        if (passedCloseApproach && regressionMeters >= REGRESSION_INCREASE_METERS) {
            val minFt = (minDistanceToStepMeters * METERS_TO_FEET).toInt()
            val increaseFt = (regressionMeters * METERS_TO_FEET).toInt()
            if (stepIndex < totalSteps - 1) {
                val projectionConfirmsLargeReceding = !hasCumulativeProjection ||
                    projectedProgressMeters!! >= (stepCumulativeOffsetMeters!! + DIRECTIONAL_TURN_RECEDING_METERS)
                val clearUnalignedDirectionalProgression =
                    regressionMeters >= DIRECTIONAL_TURN_RECEDING_METERS &&
                        !bearingAlignedWithCurrentLeg &&
                        isNextStepDecreasing &&
                        consecutiveNextStepDecreases >= DIRECTIONAL_TURN_CLEAR_PROGRESSION_MIN_TICKS &&
                        projectionConfirmsLargeReceding
                val allowRecedingStepAdvance = if (requiresDirectionalTurnGate) {
                    headingRotatedTowardNextLeg || clearUnalignedDirectionalProgression
                } else {
                    bearingAlignedWithNextLeg || isNextStepDecreasing
                }
                if (allowRecedingStepAdvance) {
                    val targetIdx = stepIndex + 1
                    val reason = "Passed maneuver at ${minFt} ft min (+${increaseFt} ft receding) with next-leg progression"
                    resetStepProgress(targetIdx)
                    return TbtWatchdogAction.ForceAdvanceNextStep(targetStepIndex = targetIdx, reason = reason)
                }
            }
            val allowFinalRecedingClear = if (requiresDirectionalTurnGate) {
                headingRotatedTowardNextLeg ||
                    (regressionMeters >= DIRECTIONAL_TURN_RECEDING_METERS && !bearingAlignedWithCurrentLeg)
            } else {
                bearingAlignedWithNextLeg || !bearingAlignedWithCurrentLeg
            }
            if (stepIndex == totalSteps - 1 && allowFinalRecedingClear) {
                val reason = "Passed final maneuver at ${minFt} ft min (+${increaseFt} ft receding) — clearing stale turn"
                resetStepProgress(stepIndex)
                return TbtWatchdogAction.ClearPassedManeuver(stepIndex = stepIndex, reason = reason)
            }
        }

        // 3. Off-Route / Stuck Node Regression Check:
        //    Distance increases by >= +50 ft (15.24 m) from recorded minimum without a heading match.
        val armedForRegression = minDistanceToStepMeters <= REGRESSION_ARM_MAX_METERS
        val cooldownReady = (nowMs - lastResnapAtMs) >= RESNAP_COOLDOWN_MS
        val lowSpeedTurnPocketCreep = requiresDirectionalTurnGate &&
            vehicleBearingDeg == null &&
            speedMph < CITY_STALL_MIN_SPEED_MPH &&
            regressionMeters < DIRECTIONAL_TURN_RECEDING_METERS
        if (armedForRegression &&
            regressionMeters >= REGRESSION_INCREASE_METERS &&
            !lowSpeedTurnPocketCreep &&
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
