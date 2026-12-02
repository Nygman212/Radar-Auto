package com.example.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Lane
import androidx.car.app.navigation.model.LaneDirection as CarLaneDirection
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.core.graphics.drawable.IconCompat
import com.example.service.ClusterPacketMirrorBus
import com.example.service.CrashRingBuffer
import com.example.service.DrivingEnvironmentMode
import com.example.state.ActiveNavigationState
import com.example.state.ClusterTbtMode
import com.example.state.ClusterTelemetryMode
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.state.legDistanceMeters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Snapshot passed to [ClusterGatingStateMachine] to evaluate whether Android Auto's native
 * instrument cluster turn-by-turn display should be active right now.
 */
data class ClusterGatingInput(
    val mode: ClusterTbtMode,
    val hasActiveDestination: Boolean,
    val isTripCompleted: Boolean,
    val step: NavStepPreview?,
    val currentSpeedMps: Double,
    val drivingEnvironmentMode: DrivingEnvironmentMode,
    val highwayTriggerMeters: Double = ClusterGatingStateMachine.HIGHWAY_TRIGGER_METERS,
    val surfaceTriggerMeters: Double = ClusterGatingStateMachine.SURFACE_TRIGGER_METERS
)

/**
 * Result of a [ClusterGatingStateMachine.evaluate] cycle.
 */
data class ClusterGatingDecision(
    val shouldBeActive: Boolean,
    val triggerReason: String,
    val isHighwayContext: Boolean,
    val maneuverKey: String?
)

/**
 * Pure, deterministic Smart Hybrid Gating state machine with maneuver-level hysteresis for
 * Android Auto instrument cluster turn-by-turn (e.g. Ford SYNC 4A driver display).
 *
 * Rules when [ClusterTbtMode.SMART_HYBRID_GATED] is selected:
 * - **Highway / Controlled-Access Roads:** Activates when EITHER `distanceToNextManeuver <= 3.0 miles`
 *   (15,840 ft / 4,828.032 m) OR `timeToNextManeuver <= 120 seconds` (using live speed, whichever comes first).
 * - **Non-Highway / Surface Streets:** Activates when EITHER `distanceToNextManeuver <= 750 feet`
 *   (228.6 m) OR `timeToNextManeuver <= 25 seconds` (using live GPS speed, whichever comes first).
 * - **Hysteresis:** Once triggered for a maneuver, stays latched active until that maneuver is
 *   completed so GPS speed dips around 25s/120s never cause cluster flapping. When the maneuver
 *   completes and the *next* maneuver is outside its trigger window, deactivates cleanly.
 */
class ClusterGatingStateMachine {

    companion object {
        const val HIGHWAY_TRIGGER_METERS: Double = 2_414.016 // 1.5 miles (7,920 ft)
        const val HIGHWAY_TRIGGER_SECONDS: Double = 120.0    // 2 minutes at highway pacing
        const val SURFACE_TRIGGER_METERS: Double = 228.6     // 750 feet
        const val SURFACE_TRIGGER_SECONDS: Double = 25.0
        private const val MIN_SPEED_FOR_TIME_TRIGGER_MPS: Double = 1.0 // ~2.2 mph
        private const val STEP_RESET_DISTANCE_JUMP_METERS: Int = 150
        private const val PASSED_NODE_ARM_MAX_METERS: Int = 100 // ~328 ft close approach
        private const val PASSED_NODE_RECEDE_DELTA_METERS: Int = 15 // ~50 ft receding after pass
    }

    private var latchedManeuverKey: String? = null
    private var lastObservedManeuverKey: String? = null
    private var lastObservedDistanceMeters: Int? = null
    private var minObservedDistanceMeters: Int? = null

    fun reset() {
        latchedManeuverKey = null
        lastObservedManeuverKey = null
        lastObservedDistanceMeters = null
        minObservedDistanceMeters = null
    }

    fun evaluate(input: ClusterGatingInput): ClusterGatingDecision {
        if (!input.hasActiveDestination ||
            input.isTripCompleted ||
            input.step == null ||
            input.step.isRecalculating
        ) {
            if (!input.hasActiveDestination || input.isTripCompleted || input.step == null) {
                reset()
            }
            return ClusterGatingDecision(
                shouldBeActive = false,
                triggerReason = if (input.step?.isRecalculating == true) "recalculating_clear_stale" else "no_active_trip",
                isHighwayContext = false,
                maneuverKey = null
            )
        }

        val step = input.step
        val hasActionableManeuver = step.instruction.isNotBlank() || step.roadName.isNotBlank()
        if (!hasActionableManeuver) {
            reset()
            return ClusterGatingDecision(
                shouldBeActive = false,
                triggerReason = "no_active_maneuver",
                isHighwayContext = false,
                maneuverKey = null
            )
        }
        val maneuverKey = buildManeuverKey(step)
        val isHighway = isHighwayManeuver(step, input.drivingEnvironmentMode)
        val rawDistanceMeters = step.distanceMeters
        val distanceMeters = rawDistanceMeters.coerceAtLeast(0)

        // Detect maneuver completion / advance to a new step
        val prevKey = lastObservedManeuverKey
        val prevDist = lastObservedDistanceMeters
        val maneuverAdvanced = when {
            prevKey == null -> false
            prevKey != maneuverKey -> true
            // Same-named consecutive step (e.g. "Turn Left" onto another street or reset):
            // distance jumps significantly upward once the prior maneuver passes.
            prevDist != null && distanceMeters - prevDist >= STEP_RESET_DISTANCE_JUMP_METERS -> true
            else -> false
        }
        if (maneuverAdvanced || prevKey != maneuverKey) {
            latchedManeuverKey = null
            minObservedDistanceMeters = distanceMeters
        } else {
            val currentMin = minObservedDistanceMeters
            minObservedDistanceMeters = if (currentMin == null) distanceMeters else minOf(currentMin, distanceMeters)
        }

        lastObservedManeuverKey = maneuverKey
        lastObservedDistanceMeters = distanceMeters

        // Immediate passed-turn unlatch (<= 0 ft) or receding +50 ft past recorded minimum:
        // prevents SYNC 4A instrument cluster from freezing on a passed street maneuver.
        val minDist = minObservedDistanceMeters
        val passedAtZero = input.mode == ClusterTbtMode.SMART_HYBRID_GATED &&
            rawDistanceMeters <= 0 &&
            (prevDist != null && prevDist > 0)
        val passedAndReceding = input.mode == ClusterTbtMode.SMART_HYBRID_GATED &&
            minDist != null &&
            minDist <= PASSED_NODE_ARM_MAX_METERS &&
            (distanceMeters - minDist) >= PASSED_NODE_RECEDE_DELTA_METERS
        if (passedAtZero || passedAndReceding) {
            latchedManeuverKey = null
            return ClusterGatingDecision(
                shouldBeActive = false,
                triggerReason = if (passedAtZero) "maneuver_passed_zero" else "maneuver_passed_receding",
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        }

        // Always On fallback mode keeps cluster active continuously during an active trip
        if (input.mode == ClusterTbtMode.ALWAYS_ON) {
            latchedManeuverKey = maneuverKey
            return ClusterGatingDecision(
                shouldBeActive = true,
                triggerReason = "always_on",
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        }

        // Hysteresis: once triggered for this maneuver, remain active until it completes
        if (latchedManeuverKey == maneuverKey) {
            return ClusterGatingDecision(
                shouldBeActive = true,
                triggerReason = "hysteresis_latched",
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        }

        // Evaluate Smart Hybrid trigger thresholds
        val timeSeconds = if (input.currentSpeedMps > MIN_SPEED_FOR_TIME_TRIGGER_MPS) {
            distanceMeters.toDouble() / input.currentSpeedMps
        } else {
            Double.POSITIVE_INFINITY
        }
        val triggeredReason: String? = if (isHighway) {
            val hwyMeters = input.highwayTriggerMeters.coerceAtLeast(100.0)
            val withinHighwayDistance = distanceMeters.toDouble() <= hwyMeters
            val withinHighwayTime = timeSeconds <= HIGHWAY_TRIGGER_SECONDS
            when {
                withinHighwayDistance -> "highway_distance"
                withinHighwayTime -> "highway_time_120s"
                else -> null
            }
        } else {
            val surfaceMeters = input.surfaceTriggerMeters.coerceAtLeast(50.0)
            val withinSurfaceDistance = distanceMeters.toDouble() <= surfaceMeters
            val withinSurfaceTime = timeSeconds <= SURFACE_TRIGGER_SECONDS
            when {
                withinSurfaceDistance -> "surface_distance"
                withinSurfaceTime -> "surface_time_25s"
                else -> null
            }
        }

        return if (triggeredReason != null) {
            latchedManeuverKey = maneuverKey
            ClusterGatingDecision(
                shouldBeActive = true,
                triggerReason = triggeredReason,
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        } else {
            ClusterGatingDecision(
                shouldBeActive = false,
                triggerReason = "outside_trigger_window",
                isHighwayContext = isHighway,
                maneuverKey = maneuverKey
            )
        }
    }

    internal fun isHighwayManeuver(
        step: NavStepPreview,
        drivingEnvironmentMode: DrivingEnvironmentMode
    ): Boolean {
        if (step.isHighwayRoad) return true
        if (drivingEnvironmentMode == DrivingEnvironmentMode.HIGHWAY) return true
        return step.maneuverDirection == ManeuverDirection.RAMP_LEFT ||
            step.maneuverDirection == ManeuverDirection.RAMP_RIGHT ||
            step.maneuverDirection == ManeuverDirection.MERGE ||
            step.maneuverDirection == ManeuverDirection.MERGE_LEFT ||
            step.maneuverDirection == ManeuverDirection.MERGE_RIGHT
    }

    internal fun buildManeuverKey(step: NavStepPreview): String {
        return "${step.maneuverDirection.name}|${step.roadName.trim()}|${step.instruction.trim()}|${step.exitNumber.orEmpty().trim()}"
    }
}

/**
 * Bridges RadarHUD active navigation state to Android Auto's native [NavigationManager] API
 * so the vehicle's digital instrument cluster (e.g. Ford SYNC 4A) displays turn-by-turn
 * directions according to [ClusterTbtMode] (Smart Hybrid Gated or Always On).
 */
class ClusterNavigationController(
    private val carContext: CarContext,
    navigationManagerOverride: NavigationManager? = null,
    private val tripSinkOverride: ((Trip) -> Unit)? = null,
    private val onStopNavigationFromCar: () -> Unit
) {

    companion object {
        private const val TAG = "ClusterNavController"
        private const val MIN_UPDATE_INTERVAL_MS = 950L
        private const val TICKER_INTERVAL_MS = 1_000L
        const val BRIEF_REROUTE_HOLD_MS = 3_000L
        private const val SIGNIFICANT_DISTANCE_DELTA_METERS = 30
        private const val METERS_PER_MILE = 1609.344
        private const val METERS_PER_FOOT = 0.3048
        private const val SHORT_DISTANCE_FEET_THRESHOLD_METERS = 322.0 // ~0.2 miles

        private val maneuverIconCache = HashMap<ManeuverDirection, CarIcon>()
        private val laneGuidanceIconCache = LinkedHashMap<String, CarIcon>(32, 0.75f, true)
        private const val MAX_LANE_ICON_CACHE_ENTRIES = 24

        /**
         * Maps RadarHUD's [LaneDirection] to Android Auto's native [CarLaneDirection] shape constant.
         */
        fun mapLaneDirectionShape(direction: LaneDirection): Int {
            return when (direction) {
                LaneDirection.LEFT -> CarLaneDirection.SHAPE_NORMAL_LEFT
                LaneDirection.SLIGHT_LEFT -> CarLaneDirection.SHAPE_SLIGHT_LEFT
                LaneDirection.SHARP_LEFT -> CarLaneDirection.SHAPE_SHARP_LEFT
                LaneDirection.STRAIGHT -> CarLaneDirection.SHAPE_STRAIGHT
                LaneDirection.SLIGHT_RIGHT -> CarLaneDirection.SHAPE_SLIGHT_RIGHT
                LaneDirection.RIGHT -> CarLaneDirection.SHAPE_NORMAL_RIGHT
                LaneDirection.SHARP_RIGHT -> CarLaneDirection.SHAPE_SHARP_RIGHT
                LaneDirection.LEFT_U_TURN -> CarLaneDirection.SHAPE_U_TURN_LEFT
                LaneDirection.RIGHT_U_TURN -> CarLaneDirection.SHAPE_U_TURN_RIGHT
            }
        }

        /**
         * Converts RadarHUD [LaneGuidanceOption]s into Android Auto [Lane] objects for [Step.Builder.addLane].
         */
        fun buildCarLanes(lanes: List<LaneGuidanceOption>): List<Lane> {
            if (lanes.isEmpty()) return emptyList()
            return lanes.take(6).mapNotNull { option ->
                val dirs = option.directions.ifEmpty { listOf(LaneDirection.STRAIGHT) }
                val laneBuilder = Lane.Builder()
                dirs.forEach { dir ->
                    laneBuilder.addDirection(
                        CarLaneDirection.create(
                            mapLaneDirectionShape(dir),
                            option.isRecommended
                        )
                    )
                }
                runCatching { laneBuilder.build() }
                    .onFailure { err ->
                        CrashRingBuffer.recordBoundaryException("CLUSTER_BUILD_LANE", err)
                    }
                    .getOrNull()
            }
        }

        /**
         * Formats a concise, cluster-safe maneuver cue with optional highway exit number.
         */
        private fun buildStepCueText(
            instruction: String,
            roadName: String,
            direction: ManeuverDirection,
            exitNumber: String?
        ): String {
            val cleanRoad = roadName.trim()
            val cleanExit = exitNumber?.trim()?.takeIf { it.isNotEmpty() }
            val baseCue = instruction.trim().ifBlank {
                if (cleanRoad.isNotEmpty()) {
                    "${direction.shortLabel} onto $cleanRoad"
                } else {
                    direction.shortLabel
                }
            }
            return if (cleanExit != null &&
                !baseCue.contains("exit", ignoreCase = true) &&
                (direction == ManeuverDirection.RAMP_LEFT ||
                    direction == ManeuverDirection.RAMP_RIGHT ||
                    direction == ManeuverDirection.FORK_LEFT ||
                    direction == ManeuverDirection.FORK_RIGHT)
            ) {
                "Exit $cleanExit • $baseCue"
            } else {
                baseCue
            }
        }

        /**
         * Maps RadarHUD's [ManeuverDirection] to Android Auto's native [Maneuver] type constant.
         */
        fun mapManeuverType(direction: ManeuverDirection, exitNumber: String? = null): Int {
            return when (direction) {
                ManeuverDirection.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
                ManeuverDirection.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
                ManeuverDirection.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
                ManeuverDirection.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
                ManeuverDirection.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
                ManeuverDirection.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
                ManeuverDirection.MERGE_LEFT -> Maneuver.TYPE_MERGE_LEFT
                ManeuverDirection.MERGE_RIGHT -> Maneuver.TYPE_MERGE_RIGHT
                ManeuverDirection.MERGE -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
                ManeuverDirection.RAMP_LEFT -> Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT
                ManeuverDirection.RAMP_RIGHT -> Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT
                ManeuverDirection.FORK_LEFT -> Maneuver.TYPE_FORK_LEFT
                ManeuverDirection.FORK_RIGHT -> Maneuver.TYPE_FORK_RIGHT
                ManeuverDirection.U_TURN -> Maneuver.TYPE_U_TURN_LEFT
                ManeuverDirection.ROUNDABOUT -> {
                    val parsedExit = exitNumber?.filter { it.isDigit() }?.toIntOrNull()
                    if (parsedExit != null && parsedExit > 0) {
                        Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
                    } else {
                        Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
                    }
                }
                ManeuverDirection.ARRIVE -> Maneuver.TYPE_DESTINATION
                ManeuverDirection.DEPART -> Maneuver.TYPE_DEPART
                ManeuverDirection.STRAIGHT -> Maneuver.TYPE_STRAIGHT
            }
        }

        /**
         * Formats a distance in meters to Android Auto's [Distance] respecting Imperial vs Metric:
         * - Imperial (`useMetricUnits = false`, default): `UNIT_FEET` under 0.2 mi, `UNIT_MILES_P1` at/above 0.2 mi.
         * - Metric (`useMetricUnits = true`): `UNIT_METERS` under 1,000 m, `UNIT_KILOMETERS_P1` under 10 km, `UNIT_KILOMETERS` at/above 10 km.
         */
        fun buildCarDistance(meters: Int, useMetricUnits: Boolean = false): Distance {
            val safeMeters = meters.coerceAtLeast(0).toDouble()
            if (useMetricUnits) {
                return if (safeMeters < 1000.0) {
                    val roundedMeters = if (safeMeters > 0.0) {
                        max(10, ((safeMeters / 10.0).roundToInt() * 10))
                    } else {
                        0
                    }
                    Distance.create(roundedMeters.toDouble(), Distance.UNIT_METERS)
                } else {
                    val km = safeMeters / 1000.0
                    if (km < 10.0) {
                        val roundedTenths = (km * 10.0).roundToInt() / 10.0
                        Distance.create(max(1.0, roundedTenths), Distance.UNIT_KILOMETERS_P1)
                    } else {
                        val roundedKm = km.roundToInt().toDouble()
                        Distance.create(max(10.0, roundedKm), Distance.UNIT_KILOMETERS)
                    }
                }
            }
            return if (safeMeters < SHORT_DISTANCE_FEET_THRESHOLD_METERS) {
                val rawFeet = (safeMeters / METERS_PER_FOOT).roundToInt()
                val feet = if (safeMeters > 0.0) max(10, rawFeet) else 0
                Distance.create(feet.toDouble(), Distance.UNIT_FEET)
            } else {
                val miles = safeMeters / METERS_PER_MILE
                val roundedTenths = (miles * 10.0).roundToInt() / 10.0
                Distance.create(max(0.1, roundedTenths), Distance.UNIT_MILES_P1)
            }
        }

        /**
         * Resolves a complete [NavStepPreview] backed by [activeRoutePlan] and optional
         * [heldLastValidStep] when live step telemetry is momentarily empty, recalculating,
         * or zero-initialized so Ford SYNC 3 / SYNC 4A instrument clusters never emit `0.0 km / 0:00m`.
         */
        internal fun resolveEffectiveStep(
            step: NavStepPreview?,
            activeRoutePlan: OpenRoutePlan?,
            destination: RouteDestination,
            heldLastValidStep: NavStepPreview? = null,
            activeStepIndex: Int = 0,
            activeNavigationState: ActiveNavigationState? = null
        ): NavStepPreview? {
            val planSteps = activeNavigationState?.steps?.takeIf { it.isNotEmpty() }
                ?: activeRoutePlan?.steps.orEmpty()
            val safeIdx = if (planSteps.isNotEmpty()) {
                (activeNavigationState?.activeStepIndex ?: activeStepIndex).coerceIn(0, planSteps.lastIndex)
            } else {
                0
            }
            val atomicPrimaryStep = activeNavigationState?.primaryStep ?: planSteps.getOrNull(safeIdx)
            val atomicNextStep = activeNavigationState?.nextStep
                ?: planSteps.getOrNull(safeIdx + 1)?.takeIf {
                    it != atomicPrimaryStep && !ActiveNavigationState.isDuplicateManeuverSlot(it, atomicPrimaryStep)
                }
            val atomicNextLegMeters = activeNavigationState?.nextStepLegDistanceMeters?.takeIf { it > 0 }
                ?: ActiveNavigationState.resolveFixedLegDistanceMeters(planSteps, safeIdx + 1)
                    .takeIf { it > 0 }
                ?: atomicNextStep?.legDistanceMeters?.takeIf { it > 0 }

            if (step == null) {
                val plan = activeRoutePlan
                val totalMeters = plan?.totalDistanceMeters?.coerceAtLeast(0) ?: 0
                val totalSeconds = plan?.totalDurationSeconds?.coerceAtLeast(0) ?: 0
                if (plan != null && (totalMeters > 0 || totalSeconds > 0)) {
                    val primaryRouteStep = atomicPrimaryStep ?: plan.steps.getOrNull(safeIdx)
                    val nextRouteStep = atomicNextStep
                    val stepMeters = primaryRouteStep?.legDistanceMeters
                        ?.takeIf { it > 0 }
                        ?: primaryRouteStep?.distanceMeters?.takeIf { it > 0 }
                        ?: primaryRouteStep?.routeOffsetMeters?.takeIf { it > 0 }
                        ?: totalMeters.coerceAtLeast(10)
                    val road = primaryRouteStep?.roadName?.trim().orEmpty()
                        .ifBlank { plan.routeSummary.trim() }
                    val cue = primaryRouteStep?.instruction?.trim()?.takeIf { it.isNotBlank() }
                        ?: if (road.isNotEmpty()) "Continue on $road" else "Continue to ${destination.name.ifBlank { "Destination" }}"
                    val nextPreview = nextRouteStep?.let { ns ->
                        val fixedLeg = atomicNextLegMeters ?: ns.legDistanceMeters.coerceAtLeast(10)
                        NextNavStepPreview(
                            instruction = ns.instruction.ifBlank { ns.maneuverDirection.shortLabel },
                            roadName = ns.roadName,
                            distanceMeters = fixedLeg,
                            maneuverDirection = ns.maneuverDirection,
                            exitNumber = ns.exitNumber
                        )
                    }
                    val resolvedTotalMeters = max(totalMeters, stepMeters).coerceAtLeast(10)
                    val resolvedTotalSeconds = totalSeconds.takeIf { it > 0 }
                        ?: (resolvedTotalMeters / 13.4).roundToInt().coerceAtLeast(1)
                    return NavStepPreview(
                        instruction = cue,
                        roadName = road,
                        distanceMeters = stepMeters,
                        remainingMeters = resolvedTotalMeters,
                        remainingSeconds = resolvedTotalSeconds,
                        maneuverDirection = primaryRouteStep?.maneuverDirection ?: ManeuverDirection.STRAIGHT,
                        exitNumber = primaryRouteStep?.exitNumber,
                        isHighwayRoad = primaryRouteStep?.isHighwayApproach ?: false,
                        nextStep = nextPreview
                    )
                }
                if (heldLastValidStep != null && heldLastValidStep.remainingMeters > 0) {
                    return heldLastValidStep.copy(isRecalculating = true)
                }
                return null
            }

            val fallbackTotalMeters = max(
                activeRoutePlan?.totalDistanceMeters?.coerceAtLeast(0) ?: 0,
                heldLastValidStep?.remainingMeters?.coerceAtLeast(0) ?: 0
            )
            val fallbackTotalSeconds = when {
                (heldLastValidStep?.remainingSeconds ?: 0) > 0 -> heldLastValidStep!!.remainingSeconds
                (activeRoutePlan?.totalDurationSeconds ?: 0) > 0 -> activeRoutePlan!!.totalDurationSeconds
                else -> 0
            }

            if (step.isRecalculating) {
                val heldRemainingMeters = when {
                    step.remainingMeters > 0 -> max(step.remainingMeters, step.distanceMeters)
                    (heldLastValidStep?.remainingMeters ?: 0) > 0 -> heldLastValidStep!!.remainingMeters
                    fallbackTotalMeters > 0 -> fallbackTotalMeters
                    else -> return null
                }
                val heldStepMeters = when {
                    step.distanceMeters > 0 -> step.distanceMeters
                    (heldLastValidStep?.distanceMeters ?: 0) > 0 -> heldLastValidStep!!.distanceMeters.coerceAtMost(heldRemainingMeters)
                    else -> heldRemainingMeters
                }.coerceAtLeast(10)
                val heldRemainingSeconds = when {
                    step.remainingSeconds > 0 -> step.remainingSeconds
                    fallbackTotalSeconds > 0 -> fallbackTotalSeconds
                    else -> (heldRemainingMeters / 13.4).roundToInt().coerceAtLeast(1)
                }
                val heldRoad = step.roadName.trim().ifBlank {
                    heldLastValidStep?.roadName?.trim().orEmpty()
                        .ifBlank { activeRoutePlan?.routeSummary?.trim().orEmpty() }
                }
                val heldCue = step.instruction.trim().ifBlank {
                    heldLastValidStep?.instruction?.trim().orEmpty()
                        .ifBlank { "Continue to ${destination.name.ifBlank { "Destination" }}" }
                }
                return step.copy(
                    instruction = heldCue,
                    roadName = heldRoad,
                    distanceMeters = heldStepMeters,
                    remainingMeters = max(heldRemainingMeters, heldStepMeters),
                    remainingSeconds = heldRemainingSeconds,
                    isRecalculating = true
                )
            }

            val resolvedRemainingMeters = when {
                step.remainingMeters > 0 -> max(step.remainingMeters, step.distanceMeters)
                (heldLastValidStep?.remainingMeters ?: 0) > 0 -> max(heldLastValidStep!!.remainingMeters, step.distanceMeters)
                fallbackTotalMeters > 0 -> max(fallbackTotalMeters, step.distanceMeters)
                step.distanceMeters > 0 -> step.distanceMeters
                else -> 0
            }
            val resolvedStepMeters = when {
                step.distanceMeters > 0 -> step.distanceMeters
                step.maneuverDirection == ManeuverDirection.ARRIVE -> resolvedRemainingMeters.coerceAtLeast(10)
                (heldLastValidStep?.distanceMeters ?: 0) > 0 -> heldLastValidStep!!.distanceMeters.coerceAtMost(max(10, resolvedRemainingMeters))
                else -> atomicPrimaryStep?.legDistanceMeters?.takeIf { it > 0 }
                    ?.coerceAtMost(max(10, resolvedRemainingMeters))
                    ?: resolvedRemainingMeters
            }
            val finalRemainingMeters = max(resolvedRemainingMeters, resolvedStepMeters)
            val resolvedRemainingSeconds = when {
                step.remainingSeconds > 0 -> step.remainingSeconds
                fallbackTotalSeconds > 0 -> fallbackTotalSeconds
                finalRemainingMeters > 0 -> (finalRemainingMeters / 13.4).roundToInt().coerceAtLeast(1)
                else -> 0
            }
            val resolvedRoadName = atomicPrimaryStep?.roadName?.trim()?.takeIf { it.isNotBlank() }
                ?: step.roadName.trim().ifBlank {
                    heldLastValidStep?.roadName?.trim().orEmpty()
                        .ifBlank { activeRoutePlan?.routeSummary?.trim().orEmpty() }
                }
            val resolvedInstruction = atomicPrimaryStep?.instruction?.trim()?.takeIf { it.isNotBlank() }
                ?: step.instruction.trim().ifBlank {
                    heldLastValidStep?.instruction?.trim()?.takeIf { it.isNotBlank() }
                        ?: if (resolvedRoadName.isNotEmpty()) "Continue on $resolvedRoadName" else step.maneuverDirection.shortLabel
                }
            val syncedNextStep = if (planSteps.isNotEmpty()) {
                atomicNextStep?.let { ns ->
                    val fixedLeg = atomicNextLegMeters ?: ns.legDistanceMeters.coerceAtLeast(10)
                    NextNavStepPreview(
                        instruction = ns.instruction.ifBlank { ns.maneuverDirection.shortLabel },
                        roadName = ns.roadName,
                        distanceMeters = fixedLeg,
                        maneuverDirection = ns.maneuverDirection,
                        exitNumber = ns.exitNumber
                    )
                }
            } else {
                step.nextStep
            }
            return step.copy(
                instruction = resolvedInstruction,
                roadName = resolvedRoadName,
                distanceMeters = resolvedStepMeters,
                remainingMeters = finalRemainingMeters,
                remainingSeconds = resolvedRemainingSeconds,
                maneuverDirection = atomicPrimaryStep?.maneuverDirection ?: step.maneuverDirection,
                exitNumber = atomicPrimaryStep?.exitNumber ?: step.exitNumber,
                nextStep = syncedNextStep
            )
        }

        /**
         * Builds a native Android Auto [Trip] payload containing destination + live destination
         * [TravelEstimate] (remaining distance in active Metric/Imperial unit, remaining seconds,
         * and arrival time) and current road. When [includeManeuverStep] is true, also includes
         * the upcoming maneuver [Step] cue text and live step [TravelEstimate].
         */
        fun buildNativeTrip(
            destination: RouteDestination,
            step: NavStepPreview?,
            currentRoadName: String?,
            currentSpeedMps: Double,
            nowEpochMs: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault(),
            includeManeuverStep: Boolean = true,
            activeRoutePlan: OpenRoutePlan? = null,
            useMetricUnits: Boolean = false,
            heldLastValidStep: NavStepPreview? = null,
            activeStepIndex: Int = 0,
            activeNavigationState: ActiveNavigationState? = null
        ): Trip {
            val effectiveStep = resolveEffectiveStep(
                step = step,
                activeRoutePlan = activeRoutePlan,
                destination = destination,
                heldLastValidStep = heldLastValidStep,
                activeStepIndex = activeStepIndex,
                activeNavigationState = activeNavigationState
            )
                ?: NavStepPreview(
                    instruction = "Continue to ${destination.name.ifBlank { "Destination" }}",
                    roadName = currentRoadName.orEmpty(),
                    distanceMeters = 10,
                    remainingMeters = 10,
                    remainingSeconds = 1,
                    isRecalculating = true
                )
            val safeRemainingMeters = max(effectiveStep.remainingMeters, effectiveStep.distanceMeters).coerceAtLeast(10)
            val safeStepMeters = effectiveStep.distanceMeters.coerceIn(10, safeRemainingMeters)
            val safeRemainingSec = effectiveStep.remainingSeconds.takeIf { it > 0 }?.toLong()
                ?: (safeRemainingMeters / max(currentSpeedMps, 13.4)).roundToInt().coerceAtLeast(1).toLong()

            val destArrival = DateTimeWithZone.create(nowEpochMs + safeRemainingSec * 1000L, timeZone)

            val destBuilder = Destination.Builder()
                .setName(destination.name.ifBlank { "Destination" })
            if (destination.address.isNotBlank()) {
                destBuilder.setAddress(destination.address)
            }

            val destEstimate = TravelEstimate.Builder(
                buildCarDistance(safeRemainingMeters, useMetricUnits),
                destArrival
            )
                .setRemainingTimeSeconds(safeRemainingSec)
                .build()

            val stepRoad = effectiveStep.roadName.trim()
            val tripBuilder = Trip.Builder()
                .addDestination(destBuilder.build(), destEstimate)
                .setLoading(effectiveStep.isRecalculating)

            if (includeManeuverStep) {
                val stepEtaSec = if (currentSpeedMps > 1.0) {
                    (safeStepMeters / currentSpeedMps).roundToInt().coerceAtLeast(1).toLong()
                } else {
                    (safeStepMeters / 13.4).roundToInt().coerceAtLeast(1).toLong()
                }.coerceAtMost(max(1L, safeRemainingSec.takeIf { it > 0L } ?: Long.MAX_VALUE))

                val stepArrival = DateTimeWithZone.create(nowEpochMs + stepEtaSec * 1000L, timeZone)

                val maneuverType = mapManeuverType(effectiveStep.maneuverDirection, effectiveStep.exitNumber)
                val maneuverBuilder = Maneuver.Builder(maneuverType)
                    .setIcon(getOrCreateManeuverCarIcon(effectiveStep.maneuverDirection))

                if (maneuverType == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW) {
                    val parsedExit = effectiveStep.exitNumber?.filter { it.isDigit() }?.toIntOrNull()
                    if (parsedExit != null && parsedExit > 0) {
                        maneuverBuilder.setRoundaboutExitNumber(parsedExit)
                    }
                }

                val cueText = buildStepCueText(
                    instruction = effectiveStep.instruction,
                    roadName = stepRoad,
                    direction = effectiveStep.maneuverDirection,
                    exitNumber = effectiveStep.exitNumber
                )

                val stepBuilder = Step.Builder(cueText)
                    .setManeuver(maneuverBuilder.build())

                if (stepRoad.isNotEmpty()) {
                    stepBuilder.setRoad(stepRoad)
                }

                // Attach lane guidance metadata + mandatory lanesImage when available
                val carLanes = buildCarLanes(effectiveStep.laneGuidance)
                if (carLanes.isNotEmpty()) {
                    carLanes.forEach { lane -> stepBuilder.addLane(lane) }
                    stepBuilder.setLanesImage(getOrCreateLanesCarIcon(effectiveStep.laneGuidance))
                }

                val stepEstimate = TravelEstimate.Builder(
                    buildCarDistance(safeStepMeters, useMetricUnits),
                    stepArrival
                )
                    .setRemainingTimeSeconds(stepEtaSec)
                    .build()

                tripBuilder.addStep(stepBuilder.build(), stepEstimate)

                // Attach secondary preview Step when available (SYNC 3 & SYNC 4A upcoming turn preview)
                val preview = effectiveStep.nextStep
                if (preview != null && (preview.instruction.isNotBlank() || preview.roadName.isNotBlank())) {
                    val previewDistMeters = preview.distanceMeters.coerceAtLeast(0)
                    val previewRoad = preview.roadName.trim()
                    val previewCue = buildStepCueText(
                        instruction = preview.instruction,
                        roadName = previewRoad,
                        direction = preview.maneuverDirection,
                        exitNumber = preview.exitNumber
                    )
                    val previewManeuverType = mapManeuverType(preview.maneuverDirection, preview.exitNumber)
                    val previewManeuverBuilder = Maneuver.Builder(previewManeuverType)
                        .setIcon(getOrCreateManeuverCarIcon(preview.maneuverDirection))
                    if (previewManeuverType == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW) {
                        val parsedExit = preview.exitNumber?.filter { it.isDigit() }?.toIntOrNull()
                        if (parsedExit != null && parsedExit > 0) {
                            previewManeuverBuilder.setRoundaboutExitNumber(parsedExit)
                        }
                    }
                    val previewStepBuilder = Step.Builder(previewCue)
                        .setManeuver(previewManeuverBuilder.build())
                    if (previewRoad.isNotEmpty()) {
                        previewStepBuilder.setRoad(previewRoad)
                    }
                    val previewEtaSec = if (currentSpeedMps > 1.0) {
                        (previewDistMeters / currentSpeedMps).roundToInt().coerceAtLeast(1).toLong()
                    } else {
                        (previewDistMeters / 13.4).roundToInt().coerceAtLeast(1).toLong()
                    }
                    val previewArrival = DateTimeWithZone.create(
                        nowEpochMs + (stepEtaSec + previewEtaSec) * 1000L,
                        timeZone
                    )
                    val previewEstimate = TravelEstimate.Builder(
                        buildCarDistance(previewDistMeters, useMetricUnits),
                        previewArrival
                    )
                        .setRemainingTimeSeconds(previewEtaSec)
                        .build()
                    tripBuilder.addStep(previewStepBuilder.build(), previewEstimate)
                }
            }

            val activeRoad = ActiveNavigationState.normalizeRoadName(currentRoadName)
                .ifBlank { ActiveNavigationState.normalizeRoadName(stepRoad) }
                .ifBlank {
                    ActiveNavigationState.normalizeRoadName(
                        activeRoutePlan?.steps?.firstOrNull { it.roadName.isNotBlank() }?.roadName
                    )
                }
                .ifBlank { ActiveNavigationState.normalizeRoadName(activeRoutePlan?.routeSummary) }
                .ifBlank { ActiveNavigationState.normalizeRoadName(destination.name) }
                .takeIf { it.isNotEmpty() }
            if (activeRoad != null) {
                tripBuilder.setCurrentRoad(activeRoad)
            }

            return tripBuilder.build()
        }

        /**
         * Builds a safe loading [Trip] payload (`Trip.Builder().setLoading(true)`) for extended
         * off-route recalculations (`>= 3.0s`) or initial route calculation before a valid step
         * exists, preserving destination estimate and normalized current road when available.
         */
        fun buildLoadingTrip(
            destination: RouteDestination,
            currentRoadName: String?,
            heldLastValidStep: NavStepPreview? = null,
            activeRoutePlan: OpenRoutePlan? = null,
            currentSpeedMps: Double = 0.0,
            nowEpochMs: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault(),
            useMetricUnits: Boolean = false
        ): Trip {
            val tripBuilder = Trip.Builder().setLoading(true)
            val fallbackMeters = max(
                heldLastValidStep?.remainingMeters?.coerceAtLeast(0) ?: 0,
                activeRoutePlan?.totalDistanceMeters?.coerceAtLeast(0) ?: 0
            )
            if (fallbackMeters > 0) {
                val fallbackSec = when {
                    (heldLastValidStep?.remainingSeconds ?: 0) > 0 -> heldLastValidStep!!.remainingSeconds.toLong()
                    (activeRoutePlan?.totalDurationSeconds ?: 0) > 0 -> activeRoutePlan!!.totalDurationSeconds.toLong()
                    else -> (fallbackMeters / max(currentSpeedMps, 13.4)).roundToInt().coerceAtLeast(1).toLong()
                }
                val destArrival = DateTimeWithZone.create(nowEpochMs + fallbackSec * 1000L, timeZone)
                val destBuilder = Destination.Builder()
                    .setName(destination.name.ifBlank { "Destination" })
                if (destination.address.isNotBlank()) {
                    destBuilder.setAddress(destination.address)
                }
                val destEstimate = TravelEstimate.Builder(
                    buildCarDistance(fallbackMeters, useMetricUnits),
                    destArrival
                )
                    .setRemainingTimeSeconds(fallbackSec)
                    .build()
                tripBuilder.addDestination(destBuilder.build(), destEstimate)
            }
            val normalizedRoad = ActiveNavigationState.normalizeRoadName(currentRoadName)
                .ifBlank { ActiveNavigationState.normalizeRoadName(heldLastValidStep?.roadName) }
                .ifBlank { ActiveNavigationState.normalizeRoadName(activeRoutePlan?.routeSummary) }
                .takeIf { it.isNotEmpty() }
            if (normalizedRoad != null) {
                tripBuilder.setCurrentRoad(normalizedRoad)
            }
            return tripBuilder.build()
        }

        private fun getOrCreateLanesCarIcon(lanes: List<LaneGuidanceOption>): CarIcon {
            val capped = lanes.take(6)
            val cacheKey = capped.joinToString("|") { opt ->
                val rec = if (opt.isRecommended) "1" else "0"
                val dirs = opt.directions.joinToString(",") { it.name }
                "$rec:$dirs"
            }
            synchronized(laneGuidanceIconCache) {
                laneGuidanceIconCache[cacheKey]?.let { return it }
            }
            val bitmap = renderLanesBitmap(capped)
            val icon = CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
            synchronized(laneGuidanceIconCache) {
                if (laneGuidanceIconCache.size >= MAX_LANE_ICON_CACHE_ENTRIES) {
                    val oldest = laneGuidanceIconCache.entries.firstOrNull()?.key
                    if (oldest != null) laneGuidanceIconCache.remove(oldest)
                }
                laneGuidanceIconCache[cacheKey] = icon
            }
            return icon
        }

        private fun renderLanesBitmap(lanes: List<LaneGuidanceOption>): Bitmap {
            val laneCount = lanes.size.coerceIn(1, 6)
            val laneWidth = 56
            val height = 72
            val width = (laneCount * laneWidth).coerceAtLeast(64)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)

            val activeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 6f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val activeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val dimStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(115, 203, 213, 225)
                style = Paint.Style.STROKE
                strokeWidth = 4.5f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val dimFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(115, 203, 213, 225)
                style = Paint.Style.FILL
            }
            val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(70, 148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }

            lanes.forEachIndexed { index, option ->
                val cx = index * laneWidth + laneWidth * 0.5f
                if (index > 0) {
                    val x = index * laneWidth.toFloat()
                    canvas.drawLine(x, 14f, x, height - 10f, dividerPaint)
                }
                val stroke = if (option.isRecommended) activeStroke else dimStroke
                val fill = if (option.isRecommended) activeFill else dimFill
                val dirs = option.directions.ifEmpty { listOf(LaneDirection.STRAIGHT) }

                // Base stem
                canvas.drawLine(cx, height - 10f, cx, 36f, stroke)
                dirs.forEach { dir ->
                    when (dir) {
                        LaneDirection.STRAIGHT -> {
                            canvas.drawLine(cx, 38f, cx, 18f, stroke)
                            drawArrowHead(canvas, fill, cx, 10f, cx - 8f, 22f, cx + 8f, 22f)
                        }
                        LaneDirection.LEFT, LaneDirection.SHARP_LEFT -> {
                            canvas.drawLine(cx, 36f, cx - 14f, 36f, stroke)
                            drawArrowHead(canvas, fill, cx - 20f, 36f, cx - 10f, 28f, cx - 10f, 44f)
                        }
                        LaneDirection.SLIGHT_LEFT -> {
                            canvas.drawLine(cx, 38f, cx - 12f, 22f, stroke)
                            drawArrowHead(canvas, fill, cx - 16f, 16f, cx - 4f, 20f, cx - 14f, 30f)
                        }
                        LaneDirection.RIGHT, LaneDirection.SHARP_RIGHT -> {
                            canvas.drawLine(cx, 36f, cx + 14f, 36f, stroke)
                            drawArrowHead(canvas, fill, cx + 20f, 36f, cx + 10f, 28f, cx + 10f, 44f)
                        }
                        LaneDirection.SLIGHT_RIGHT -> {
                            canvas.drawLine(cx, 38f, cx + 12f, 22f, stroke)
                            drawArrowHead(canvas, fill, cx + 16f, 16f, cx + 4f, 20f, cx + 14f, 30f)
                        }
                        LaneDirection.LEFT_U_TURN -> {
                            val p = Path().apply {
                                moveTo(cx + 4f, 44f)
                                lineTo(cx + 4f, 24f)
                                cubicTo(cx + 4f, 14f, cx - 10f, 14f, cx - 10f, 24f)
                                lineTo(cx - 10f, 38f)
                            }
                            canvas.drawPath(p, stroke)
                            drawArrowHead(canvas, fill, cx - 10f, 44f, cx - 17f, 34f, cx - 3f, 34f)
                        }
                        LaneDirection.RIGHT_U_TURN -> {
                            val p = Path().apply {
                                moveTo(cx - 4f, 44f)
                                lineTo(cx - 4f, 24f)
                                cubicTo(cx - 4f, 14f, cx + 10f, 14f, cx + 10f, 24f)
                                lineTo(cx + 10f, 38f)
                            }
                            canvas.drawPath(p, stroke)
                            drawArrowHead(canvas, fill, cx + 10f, 44f, cx + 3f, 34f, cx + 17f, 34f)
                        }
                    }
                }
            }
            return bmp
        }

        private fun getOrCreateManeuverCarIcon(direction: ManeuverDirection): CarIcon {
            synchronized(maneuverIconCache) {
                maneuverIconCache[direction]?.let { return it }
            }
            val bitmap = renderManeuverArrowBitmap(direction)
            val icon = CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
            synchronized(maneuverIconCache) {
                maneuverIconCache[direction] = icon
            }
            return icon
        }

        private fun renderManeuverArrowBitmap(direction: ManeuverDirection): Bitmap {
            val size = 96
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 9f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }

            val path = Path()
            when (direction) {
                ManeuverDirection.LEFT, ManeuverDirection.SHARP_LEFT -> {
                    path.moveTo(56f, 82f)
                    path.lineTo(56f, 40f)
                    path.lineTo(22f, 40f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 16f, 40f, 32f, 26f, 32f, 54f)
                }
                ManeuverDirection.RIGHT, ManeuverDirection.SHARP_RIGHT -> {
                    path.moveTo(40f, 82f)
                    path.lineTo(40f, 40f)
                    path.lineTo(74f, 40f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 80f, 40f, 64f, 26f, 64f, 54f)
                }
                ManeuverDirection.SLIGHT_LEFT,
                ManeuverDirection.RAMP_LEFT,
                ManeuverDirection.FORK_LEFT,
                ManeuverDirection.MERGE_LEFT -> {
                    path.moveTo(56f, 82f)
                    path.lineTo(56f, 52f)
                    path.lineTo(28f, 24f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 22f, 18f, 42f, 20f, 24f, 38f)
                }
                ManeuverDirection.SLIGHT_RIGHT,
                ManeuverDirection.RAMP_RIGHT,
                ManeuverDirection.FORK_RIGHT,
                ManeuverDirection.MERGE_RIGHT -> {
                    path.moveTo(40f, 82f)
                    path.lineTo(40f, 52f)
                    path.lineTo(68f, 24f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 74f, 18f, 54f, 20f, 72f, 38f)
                }
                ManeuverDirection.U_TURN -> {
                    path.moveTo(64f, 82f)
                    path.lineTo(64f, 36f)
                    path.cubicTo(64f, 16f, 32f, 16f, 32f, 36f)
                    path.lineTo(32f, 60f)
                    canvas.drawPath(path, strokePaint)
                    drawArrowHead(canvas, fillPaint, 32f, 68f, 18f, 52f, 46f, 52f)
                }
                ManeuverDirection.ROUNDABOUT -> {
                    canvas.drawCircle(48f, 48f, 22f, strokePaint)
                    canvas.drawLine(48f, 84f, 48f, 70f, strokePaint)
                    drawArrowHead(canvas, fillPaint, 48f, 14f, 35f, 30f, 61f, 30f)
                }
                ManeuverDirection.ARRIVE -> {
                    canvas.drawCircle(48f, 40f, 20f, strokePaint)
                    canvas.drawCircle(48f, 40f, 7f, fillPaint)
                    canvas.drawLine(48f, 60f, 48f, 84f, strokePaint)
                }
                ManeuverDirection.STRAIGHT,
                ManeuverDirection.DEPART,
                ManeuverDirection.MERGE -> {
                    canvas.drawLine(48f, 82f, 48f, 24f, strokePaint)
                    drawArrowHead(canvas, fillPaint, 48f, 14f, 33f, 32f, 63f, 32f)
                }
            }
            return bmp
        }

        private fun drawArrowHead(
            canvas: Canvas,
            paint: Paint,
            tipX: Float,
            tipY: Float,
            leftX: Float,
            leftY: Float,
            rightX: Float,
            rightY: Float
        ) {
            val head = Path().apply {
                moveTo(tipX, tipY)
                lineTo(leftX, leftY)
                lineTo(rightX, rightY)
                close()
            }
            canvas.drawPath(head, paint)
        }
    }

    private data class CachedClusterSyncParams(
        val mode: ClusterTbtMode,
        val destination: RouteDestination,
        val step: NavStepPreview?,
        val currentRoadName: String?,
        val currentSpeedMps: Double,
        val drivingEnvironmentMode: DrivingEnvironmentMode,
        val isTripCompleted: Boolean,
        val isHandedOffToExternalNav: Boolean,
        val highwayAdvanceMiles: Float,
        val surfaceAdvanceFeet: Int,
        val telemetryMode: ClusterTelemetryMode?,
        val activeVehicleProfile: VehicleProfile?,
        val connectedVehicleIdentity: VehicleIdentity?,
        val activeRoutePlan: OpenRoutePlan?,
        val useMetricUnits: Boolean,
        val activeNavigationState: ActiveNavigationState?
    )

    private val gatingStateMachine = ClusterGatingStateMachine()
    private val navigationManager: NavigationManager? = when {
        navigationManagerOverride != null -> navigationManagerOverride
        tripSinkOverride != null -> null
        else -> runCatching {
            carContext.getCarService(NavigationManager::class.java)
        }.onFailure { err ->
            Log.w(TAG, "NavigationManager unavailable in CarContext: ${err.message}")
            CrashRingBuffer.recordBoundaryException("CLUSTER_NAV_MANAGER_LOOKUP", err)
        }.getOrNull()
    }

    /**
     * Always-on center HUD navigation state flow exposing live `activeStep`, `nextStep`,
     * `thenStep`, and `destinationTravelEstimate` for the full duration of an active route,
     * completely decoupled from Smart Hybrid Gated cluster suppression.
     */
    private val _centerHudNavigationState = MutableStateFlow(ActiveNavigationState.INACTIVE)
    val centerHudNavigationState: StateFlow<ActiveNavigationState> = _centerHudNavigationState.asStateFlow()

    internal var isClusterNavigationActive: Boolean = false
        private set
    internal var gatedManeuverClearCount: Int = 0
        private set
    private var lastTripPushAtMs: Long = 0L
    private var lastPushedManeuverKey: String? = null
    private var lastPushedDistanceMeters: Int? = null
    private var lastPushedRemainingMeters: Int? = null
    private var lastPushedStepIncluded: Boolean? = null
    private var lastEffectiveEmissionMode: EffectiveClusterEmissionMode? = null
    private var lastPushedUseMetricUnits: Boolean? = null
    private var lastPushedIsLoading: Boolean? = null
    private var lastValidDestinationKey: String? = null
    private var lastValidStepSnapshot: NavStepPreview? = null
    private var recalculationStartedAtMs: Long? = null
    private var lastCachedSyncParams: CachedClusterSyncParams? = null
    private var isReleased: Boolean = false
    private var tickerRunning: Boolean = false

    private val mainHandler: Handler? = if (tripSinkOverride == null) {
        runCatching {
            Looper.getMainLooper()?.let { Handler(it) }
        }.getOrNull()
    } else {
        null
    }

    private val clusterOneHzTicker = object : Runnable {
        override fun run() {
            if (isReleased || !isClusterNavigationActive) {
                tickerRunning = false
                return
            }
            val cached = lastCachedSyncParams
            if (cached != null && !cached.isTripCompleted && !cached.isHandedOffToExternalNav) {
                val liveNav = RadarAppState.activeNavigationState.value.takeIf {
                    it.isActive && it.destination?.placeId == cached.destination.placeId
                } ?: cached.activeNavigationState
                val liveStep = liveNav?.activeStepPreview ?: RadarAppState.navStepPreview.value ?: cached.step
                val liveRoad = liveNav?.currentRoad?.takeIf { it.isNotBlank() }
                    ?: RadarAppState.currentRoadName.value
                    ?: cached.currentRoadName
                syncState(
                    mode = cached.mode,
                    destination = cached.destination,
                    step = liveStep,
                    currentRoadName = liveRoad,
                    currentSpeedMps = cached.currentSpeedMps,
                    drivingEnvironmentMode = cached.drivingEnvironmentMode,
                    isTripCompleted = false,
                    isHandedOffToExternalNav = false,
                    highwayAdvanceMiles = cached.highwayAdvanceMiles,
                    surfaceAdvanceFeet = cached.surfaceAdvanceFeet,
                    forceUpdate = false,
                    nowEpochMs = System.currentTimeMillis(),
                    telemetryMode = cached.telemetryMode,
                    activeVehicleProfile = cached.activeVehicleProfile,
                    connectedVehicleIdentity = cached.connectedVehicleIdentity,
                    activeRoutePlan = cached.activeRoutePlan,
                    useMetricUnits = cached.useMetricUnits,
                    activeNavigationState = liveNav
                )
            }
            if (!isReleased && isClusterNavigationActive) {
                mainHandler?.postDelayed(this, TICKER_INTERVAL_MS)
            } else {
                tickerRunning = false
            }
        }
    }

    private val callback = object : NavigationManagerCallback {
        override fun onStopNavigation() {
            Log.i(TAG, "Vehicle/Android Auto invoked onStopNavigation() — ending active route")
            stopOneHzTicker()
            isClusterNavigationActive = false
            lastTripPushAtMs = 0L
            lastPushedManeuverKey = null
            lastPushedDistanceMeters = null
            lastPushedRemainingMeters = null
            lastPushedStepIncluded = null
            lastEffectiveEmissionMode = null
            lastPushedUseMetricUnits = null
            lastPushedIsLoading = null
            lastValidDestinationKey = null
            lastValidStepSnapshot = null
            recalculationStartedAtMs = null
            lastCachedSyncParams = null
            gatingStateMachine.reset()
            _centerHudNavigationState.value = ActiveNavigationState.INACTIVE
            ClusterPacketMirrorBus.resetToIdle()
            onStopNavigationFromCar()
        }

        override fun onAutoDriveEnabled() {
            // RadarHUD uses live GPS / TomTom telemetry directly
        }
    }

    init {
        runCatching {
            navigationManager?.setNavigationManagerCallback(callback)
        }.onFailure { err ->
            Log.w(TAG, "Failed to register NavigationManagerCallback: ${err.message}")
            CrashRingBuffer.recordBoundaryException("CLUSTER_CALLBACK_REGISTER", err)
        }
    }

    private fun startOneHzTickerIfNeeded() {
        val handler = mainHandler ?: return
        if (isReleased || !isClusterNavigationActive || tickerRunning) return
        tickerRunning = true
        handler.removeCallbacks(clusterOneHzTicker)
        handler.postDelayed(clusterOneHzTicker, TICKER_INTERVAL_MS)
    }

    private fun stopOneHzTicker() {
        tickerRunning = false
        mainHandler?.removeCallbacks(clusterOneHzTicker)
    }

    /**
     * Evaluates the active cluster projection mode (Smart Hybrid Gated for SYNC 4A / Mach-E vs
     * Continuous Full-Trip at 1 Hz for SYNC 3 / Ford Flex & default vehicles) and drives
     * [NavigationManager.navigationStarted], [NavigationManager.updateTrip], and
     * [NavigationManager.navigationEnded].
     *
     * Lifecycle guarantees:
     * - Always updates [centerHudNavigationState] with unfiltered live `activeStep`, `nextStep`,
     *   `thenStep`, and `destinationTravelEstimate` for the entire duration of an active route.
     * - Calls `navigationStarted()` once when an active route begins and calls `navigationEnded()`
     *   strictly on final arrival, explicit `END TRIP` cancellation, external-navigation handoff,
     *   or controller release — never during off-route recalculations or gated highway stretches.
     * - Streams `updateTrip()` on a steady `1 Hz` cadence with unit-synced (`Imperial` / `Metric`)
     *   `destinationTravelEstimate` and normalized `currentRoad`, updating [ClusterPacketMirrorBus]
     *   on every emission.
     */
    fun syncState(
        mode: ClusterTbtMode,
        destination: RouteDestination?,
        step: NavStepPreview?,
        currentRoadName: String?,
        currentSpeedMps: Double,
        drivingEnvironmentMode: DrivingEnvironmentMode,
        isTripCompleted: Boolean,
        isHandedOffToExternalNav: Boolean = false,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750,
        forceUpdate: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis(),
        telemetryMode: ClusterTelemetryMode? = null,
        activeVehicleProfile: VehicleProfile? = null,
        connectedVehicleIdentity: VehicleIdentity? = null,
        activeRoutePlan: OpenRoutePlan? = null,
        useMetricUnits: Boolean = false,
        activeNavigationState: ActiveNavigationState? = null
    ) {
        if (isReleased) return

        try {
            // 1. Always-On Center HUD State Flow — completely decoupled from cluster gating.
            val resolvedCenterNavState = if (destination != null && !isTripCompleted) {
                val supplied = activeNavigationState?.takeIf { it.isActive }
                    ?: RadarAppState.activeNavigationState.value.takeIf {
                        it.isActive && it.destination?.placeId == destination.placeId
                    }
                supplied ?: ActiveNavigationState.fromPreviewAndPlan(
                    destination = destination,
                    plan = activeRoutePlan,
                    stepIndex = RadarAppState.activeRouteStepIndex.value,
                    preview = step,
                    currentRoad = currentRoadName,
                    isRerouting = step?.isRecalculating == true,
                    nowEpochMs = nowEpochMs
                )
            } else {
                ActiveNavigationState.INACTIVE
            }
            _centerHudNavigationState.value = resolvedCenterNavState

            if (isHandedOffToExternalNav) {
                gatingStateMachine.reset()
                recalculationStartedAtMs = null
                lastCachedSyncParams = null
                if (isClusterNavigationActive) {
                    endClusterSessionInternal(reason = "external_nav_handoff")
                }
                return
            }

            if (destination == null || isTripCompleted) {
                // End cluster session strictly on final arrival or explicit END TRIP cancellation
                gatingStateMachine.reset()
                recalculationStartedAtMs = null
                lastValidDestinationKey = null
                lastValidStepSnapshot = null
                lastCachedSyncParams = null
                if (isClusterNavigationActive || lastPushedStepIncluded == true) {
                    endClusterSessionInternal(
                        reason = if (isTripCompleted) "trip_completed_arrival" else "explicit_end_trip"
                    )
                }
                return
            }

            val normalizedRoad = ActiveNavigationState.normalizeRoadName(currentRoadName)
                .ifBlank { resolvedCenterNavState.currentRoad }
                .takeIf { it.isNotEmpty() }

            lastCachedSyncParams = CachedClusterSyncParams(
                mode = mode,
                destination = destination,
                step = step,
                currentRoadName = normalizedRoad,
                currentSpeedMps = currentSpeedMps,
                drivingEnvironmentMode = drivingEnvironmentMode,
                isTripCompleted = isTripCompleted,
                isHandedOffToExternalNav = isHandedOffToExternalNav,
                highwayAdvanceMiles = highwayAdvanceMiles,
                surfaceAdvanceFeet = surfaceAdvanceFeet,
                telemetryMode = telemetryMode,
                activeVehicleProfile = activeVehicleProfile,
                connectedVehicleIdentity = connectedVehicleIdentity,
                activeRoutePlan = activeRoutePlan,
                useMetricUnits = useMetricUnits,
                activeNavigationState = resolvedCenterNavState
            )

            val destKey = "${destination.placeId}|${destination.name}|${destination.lat}|${destination.lng}"
            if (destKey != lastValidDestinationKey) {
                lastValidDestinationKey = destKey
                lastValidStepSnapshot = null
                recalculationStartedAtMs = null
                gatingStateMachine.reset()
            }

            val heldSnapshot = lastValidStepSnapshot
            val rawIsRerouting = (step?.isRecalculating == true) || resolvedCenterNavState.isRerouting

            // Two-stage off-route recalculation handling:
            // - Brief (< 3.0s) with prior valid step: hold last valid Step & TravelEstimate seamlessly
            // - Extended (>= 3.0s) or no prior valid step: emit Trip.Builder().setLoading(true) while
            //   keeping navigationStarted() open (never call navigationEnded() mid-reroute)
            val useExtendedLoadingTrip: Boolean
            val stepForCluster: NavStepPreview?
            if (rawIsRerouting) {
                val startedAt = recalculationStartedAtMs ?: nowEpochMs.also { recalculationStartedAtMs = it }
                val recalcElapsedMs = (nowEpochMs - startedAt).coerceAtLeast(0L)
                if (recalcElapsedMs < BRIEF_REROUTE_HOLD_MS && heldSnapshot != null) {
                    useExtendedLoadingTrip = false
                    stepForCluster = heldSnapshot.copy(isRecalculating = false)
                } else {
                    useExtendedLoadingTrip = true
                    stepForCluster = null
                }
            } else {
                recalculationStartedAtMs = null
                useExtendedLoadingTrip = false
                stepForCluster = resolveEffectiveStep(
                    step = resolvedCenterNavState.activeStepPreview ?: step,
                    activeRoutePlan = activeRoutePlan,
                    destination = destination,
                    heldLastValidStep = heldSnapshot,
                    activeStepIndex = resolvedCenterNavState.activeStepIndex.coerceAtLeast(0),
                    activeNavigationState = resolvedCenterNavState
                )
            }

            // Persist latest valid non-recalculating progress for brief reroute hold
            if (!rawIsRerouting &&
                stepForCluster != null &&
                !stepForCluster.isRecalculating &&
                stepForCluster.remainingMeters > 0 &&
                stepForCluster.remainingSeconds > 0
            ) {
                lastValidStepSnapshot = stepForCluster
            }

            val effectiveEmissionMode = if (telemetryMode != null) {
                VehicleProfileClassifier.resolveEffectiveClusterMode(
                    telemetryMode = telemetryMode,
                    profile = activeVehicleProfile,
                    identity = connectedVehicleIdentity
                )
            } else {
                if (mode == ClusterTbtMode.ALWAYS_ON) {
                    EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP
                } else {
                    EffectiveClusterEmissionMode.GATED
                }
            }

            val gatingMode = when (effectiveEmissionMode) {
                EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP -> ClusterTbtMode.ALWAYS_ON
                EffectiveClusterEmissionMode.GATED -> ClusterTbtMode.SMART_HYBRID_GATED
            }

            val decision = gatingStateMachine.evaluate(
                ClusterGatingInput(
                    mode = gatingMode,
                    hasActiveDestination = true,
                    isTripCompleted = false,
                    step = stepForCluster,
                    currentSpeedMps = currentSpeedMps,
                    drivingEnvironmentMode = drivingEnvironmentMode,
                    highwayTriggerMeters = highwayAdvanceMiles.coerceIn(0.5f, 3.0f).toDouble() * METERS_PER_MILE,
                    surfaceTriggerMeters = surfaceAdvanceFeet.coerceIn(300, 1500).toDouble() * METERS_PER_FOOT
                )
            )

            // If no valid route estimate exists yet and we are not in loading-reroute mode,
            // emit a native loading trip once the session begins instead of a blank/null packet.
            val safeRemainingMeters = stepForCluster?.let { max(it.remainingMeters, it.distanceMeters) } ?: 0
            val emitLoadingTrip = useExtendedLoadingTrip || (stepForCluster == null || safeRemainingMeters <= 0)

            // Transition OFF -> ON once per active route (never torn down mid-trip)
            var justStarted = false
            if (!isClusterNavigationActive) {
                val started = runCatching {
                    navigationManager?.navigationStarted()
                    true
                }.onFailure { err ->
                    Log.w(TAG, "navigationStarted() failed: ${err.message}")
                    CrashRingBuffer.recordBoundaryException("CLUSTER_NAV_STARTED", err)
                }.getOrDefault(false)
                if (started) {
                    isClusterNavigationActive = true
                    justStarted = true
                    startOneHzTickerIfNeeded()
                    Log.d(
                        TAG,
                        "Cluster navigationStarted (mode=$effectiveEmissionMode, loading=$emitLoadingTrip, reason=${decision.triggerReason}, hwy=${decision.isHighwayContext})"
                    )
                } else {
                    return
                }
            } else {
                startOneHzTickerIfNeeded()
            }

            val includeManeuverStep = if (emitLoadingTrip) {
                false
            } else {
                when (effectiveEmissionMode) {
                    EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP -> true
                    EffectiveClusterEmissionMode.GATED -> decision.shouldBeActive
                }
            }

            // Track cleared gated turn transitions cleanly without calling navigationEnded()
            val clearedFromActiveToQuiet = effectiveEmissionMode == EffectiveClusterEmissionMode.GATED &&
                lastPushedStepIncluded == true &&
                !includeManeuverStep
            val gatedStepChanged = effectiveEmissionMode == EffectiveClusterEmissionMode.GATED &&
                lastPushedStepIncluded == true &&
                includeManeuverStep &&
                lastPushedManeuverKey != null &&
                decision.maneuverKey != null &&
                decision.maneuverKey != lastPushedManeuverKey
            if (clearedFromActiveToQuiet || gatedStepChanged) {
                gatedManeuverClearCount++
            }

            // Stream updates on a steady 1 Hz cadence (or immediately on start, mode switch,
            // loading state flip, gated step visibility toggle, maneuver change, unit change, or distance shift)
            val elapsedMs = nowEpochMs - lastTripPushAtMs
            val emissionModeChanged = lastEffectiveEmissionMode != effectiveEmissionMode
            val stepVisibilityChanged = lastPushedStepIncluded != includeManeuverStep
            val unitsChanged = lastPushedUseMetricUnits != useMetricUnits
            val loadingChanged = lastPushedIsLoading != emitLoadingTrip
            val maneuverChanged = includeManeuverStep && decision.maneuverKey != lastPushedManeuverKey
            val currentStepMeters = stepForCluster?.distanceMeters ?: 0
            val stepDistanceDelta = lastPushedDistanceMeters?.let { abs(it - currentStepMeters) } ?: Int.MAX_VALUE
            val remainingDistanceDelta = lastPushedRemainingMeters?.let { abs(it - safeRemainingMeters) } ?: Int.MAX_VALUE
            val shouldPushTrip = justStarted ||
                forceUpdate ||
                emissionModeChanged ||
                stepVisibilityChanged ||
                unitsChanged ||
                loadingChanged ||
                maneuverChanged ||
                elapsedMs >= MIN_UPDATE_INTERVAL_MS ||
                remainingDistanceDelta >= SIGNIFICANT_DISTANCE_DELTA_METERS ||
                (includeManeuverStep && stepDistanceDelta >= SIGNIFICANT_DISTANCE_DELTA_METERS)

            if (!shouldPushTrip) return

            val trip = if (emitLoadingTrip) {
                buildLoadingTrip(
                    destination = destination,
                    currentRoadName = normalizedRoad,
                    heldLastValidStep = lastValidStepSnapshot,
                    activeRoutePlan = activeRoutePlan,
                    currentSpeedMps = currentSpeedMps,
                    nowEpochMs = nowEpochMs,
                    useMetricUnits = useMetricUnits
                )
            } else {
                buildNativeTrip(
                    destination = destination,
                    step = stepForCluster,
                    currentRoadName = normalizedRoad,
                    currentSpeedMps = currentSpeedMps,
                    nowEpochMs = nowEpochMs,
                    includeManeuverStep = includeManeuverStep,
                    activeRoutePlan = activeRoutePlan,
                    useMetricUnits = useMetricUnits,
                    heldLastValidStep = lastValidStepSnapshot,
                    activeStepIndex = resolvedCenterNavState.activeStepIndex.coerceAtLeast(0),
                    activeNavigationState = resolvedCenterNavState
                )
            }

            try {
                if (tripSinkOverride != null) {
                    tripSinkOverride.invoke(trip)
                } else {
                    navigationManager?.updateTrip(trip)
                }
                ClusterPacketMirrorBus.publishFromClusterController(
                    trip = trip,
                    effectiveEmissionMode = effectiveEmissionMode,
                    includeManeuverStep = includeManeuverStep,
                    nowEpochMs = nowEpochMs
                )
                lastTripPushAtMs = nowEpochMs
                lastPushedManeuverKey = if (includeManeuverStep) decision.maneuverKey else null
                lastPushedDistanceMeters = if (emitLoadingTrip) null else currentStepMeters
                lastPushedRemainingMeters = if (safeRemainingMeters > 0) safeRemainingMeters else lastPushedRemainingMeters
                lastPushedStepIncluded = includeManeuverStep
                lastEffectiveEmissionMode = effectiveEmissionMode
                lastPushedUseMetricUnits = useMetricUnits
                lastPushedIsLoading = emitLoadingTrip
            } catch (ise: IllegalStateException) {
                // Host externally ended navigation without notifying this controller — recover once cleanly.
                isClusterNavigationActive = false
                Log.w(TAG, "updateTrip() IllegalStateException (recovering cluster session): ${ise.message}")
                val navMgr = navigationManager
                if (!justStarted && navMgr != null) {
                    runCatching {
                        navMgr.navigationStarted()
                        isClusterNavigationActive = true
                        startOneHzTickerIfNeeded()
                        navMgr.updateTrip(trip)
                        ClusterPacketMirrorBus.publishFromClusterController(
                            trip = trip,
                            effectiveEmissionMode = effectiveEmissionMode,
                            includeManeuverStep = includeManeuverStep,
                            nowEpochMs = nowEpochMs
                        )
                        lastTripPushAtMs = nowEpochMs
                        lastPushedManeuverKey = if (includeManeuverStep) decision.maneuverKey else null
                        lastPushedDistanceMeters = if (emitLoadingTrip) null else currentStepMeters
                        lastPushedRemainingMeters = if (safeRemainingMeters > 0) safeRemainingMeters else lastPushedRemainingMeters
                        lastPushedStepIncluded = includeManeuverStep
                        lastEffectiveEmissionMode = effectiveEmissionMode
                        lastPushedUseMetricUnits = useMetricUnits
                        lastPushedIsLoading = emitLoadingTrip
                    }.onFailure { retryErr ->
                        isClusterNavigationActive = false
                        stopOneHzTicker()
                        Log.w(TAG, "Cluster navigationStarted/updateTrip recovery failed: ${retryErr.message}")
                        CrashRingBuffer.recordBoundaryException("CLUSTER_RECOVERY", retryErr)
                    }
                } else {
                    CrashRingBuffer.recordBoundaryException("CLUSTER_UPDATE_ILLEGAL_STATE", ise)
                }
            } catch (err: Throwable) {
                Log.w(TAG, "updateTrip() failed: ${err.message}")
                CrashRingBuffer.recordBoundaryException("CLUSTER_BOUNDARY", err)
            }
        } catch (err: Throwable) {
            Log.w(TAG, "syncState() boundary exception: ${err.message}")
            CrashRingBuffer.recordBoundaryException(
                source = "CLUSTER_SYNC_STATE",
                throwable = err,
                extraContext = "dest=${destination?.name ?: "none"} mode=$mode"
            )
        }
    }

    /**
     * Cleanly releases active cluster navigation ownership when handing off to an external
     * navigation app (e.g., Google Maps for EV battery preconditioning) while leaving
     * RadarHUD's internal route and background radar/WzSabre alerts uninterrupted.
     */
    fun releaseForExternalNavigation() {
        gatingStateMachine.reset()
        recalculationStartedAtMs = null
        lastCachedSyncParams = null
        endClusterSessionInternal(reason = "external_nav_handoff")
    }

    /**
     * Immediately ends active cluster navigation (e.g. when the user taps END TRIP or arrives).
     */
    fun endTrip() {
        gatingStateMachine.reset()
        recalculationStartedAtMs = null
        lastValidDestinationKey = null
        lastValidStepSnapshot = null
        lastCachedSyncParams = null
        _centerHudNavigationState.value = ActiveNavigationState.INACTIVE
        if (isClusterNavigationActive) {
            endClusterSessionInternal(reason = "explicit_end_trip")
        }
    }

    /**
     * Cleans up callback and ends any active cluster session when the Car App Screen is destroyed.
     */
    fun release() {
        if (isReleased) return
        isReleased = true
        stopOneHzTicker()
        endTrip()
        runCatching {
            navigationManager?.clearNavigationManagerCallback()
        }.onFailure { err ->
            Log.w(TAG, "clearNavigationManagerCallback() failed: ${err.message}")
            CrashRingBuffer.recordBoundaryException("CLUSTER_RELEASE", err)
        }
    }

    private fun endClusterSessionInternal(reason: String) {
        stopOneHzTicker()
        if (isClusterNavigationActive || lastPushedStepIncluded == true) {
            gatedManeuverClearCount++
        }
        isClusterNavigationActive = false
        lastTripPushAtMs = 0L
        lastPushedManeuverKey = null
        lastPushedDistanceMeters = null
        lastPushedRemainingMeters = null
        lastPushedStepIncluded = null
        lastEffectiveEmissionMode = null
        lastPushedUseMetricUnits = null
        lastPushedIsLoading = null
        lastValidDestinationKey = null
        lastValidStepSnapshot = null
        recalculationStartedAtMs = null
        lastCachedSyncParams = null
        runCatching {
            navigationManager?.navigationEnded()
            Log.d(TAG, "Cluster navigationEnded ($reason)")
        }.onFailure { err ->
            Log.w(TAG, "navigationEnded() failed: ${err.message}")
            CrashRingBuffer.recordBoundaryException("CLUSTER_NAV_ENDED", err, extraContext = reason)
        }
        ClusterPacketMirrorBus.resetToIdle()
    }
}
