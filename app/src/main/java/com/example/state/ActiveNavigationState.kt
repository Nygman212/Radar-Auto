package com.example.state

import com.example.service.CrashRingBuffer

/**
 * Immutable destination ETA/distance/time snapshot carried inside [ActiveNavigationState]
 * so both the always-on center HUD and Android Auto instrument cluster stay unit- and time-synced.
 */
data class DestinationTravelEstimateSnapshot(
    val remainingMeters: Int = 0,
    val remainingSeconds: Int = 0,
    val etaEpochMs: Long = 0L,
    val trafficDelaySeconds: Int = 0,
    val historicDurationSeconds: Int = 0,
    val noTrafficDurationSeconds: Int = 0
)

/**
 * Fixed route leg length in meters for this maneuver step, used to display deterministic,
 * jitter-free `NEXT` and `THEN` secondary pill distances.
 */
val OpenRouteStep.legDistanceMeters: Int
    get() = distanceMeters.coerceAtLeast(0)

/**
 * Single immutable atomic navigation snapshot consolidating active route steps, bounds-safe
 * `primaryStep` (`activeStep`) / `nextStep` (`+1`) / `thenStep` (`+2`), remaining maneuver distance,
 * defensive lane guidance arrays, destination travel estimate, normalized current road, and reroute status.
 *
 * Always exposes live center-HUD navigation state for the full duration of an active route,
 * completely decoupled from Android Auto instrument cluster Smart Hybrid Gating.
 */
data class ActiveNavigationState(
    val isActive: Boolean = false,
    val destination: RouteDestination? = null,
    val steps: List<OpenRouteStep> = emptyList(),
    val activeStepIndex: Int = -1,
    val activeStep: OpenRouteStep? = null,
    val nextStep: OpenRouteStep? = null,
    val thenStep: OpenRouteStep? = null,
    val remainingManeuverDistanceMeters: Int = 0,
    val laneGuidance: List<LaneGuidanceOption> = emptyList(),
    val destinationTravelEstimate: DestinationTravelEstimateSnapshot? = null,
    val destinationRemainingMeters: Int = 0,
    val destinationRemainingSeconds: Int = 0,
    val destinationEtaEpochMs: Long = 0L,
    val currentRoad: String = "",
    val isRerouting: Boolean = false,
    val activeStepPreview: NavStepPreview? = null,
    val updatedAtEpochMs: Long = 0L
) {
    /**
     * Canonical primary maneuver step strictly bound to `steps.getOrNull(activeStepIndex)`.
     */
    val primaryStep: OpenRouteStep?
        get() = activeStep

    val hasSteps: Boolean
        get() = steps.isNotEmpty() && primaryStep != null

    /**
     * Fixed route leg distance (in meters) for [nextStep] (`activeStepIndex + 1`).
     */
    val nextStepLegDistanceMeters: Int
        get() = nextStep?.legDistanceMeters ?: 0

    /**
     * Fixed route leg distance (in meters) for [thenStep] (`activeStepIndex + 2`).
     * Guaranteed to be `0` whenever [nextStep] is `null`.
     */
    val thenStepLegDistanceMeters: Int
        get() = if (nextStep != null) (thenStep?.legDistanceMeters ?: 0) else 0

    companion object {
        val INACTIVE: ActiveNavigationState = ActiveNavigationState()

        fun normalizeRoadName(raw: String?): String {
            return raw?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        }

        /**
         * Resolves the fixed route leg length (in meters) for the step at [stepIndex] using either
         * the exact route-polyline offset delta between sequential maneuver vertices
         * (`step.routeOffsetMeters - prevStep.routeOffsetMeters`) or the step's fixed `distanceMeters`.
         */
        fun resolveFixedLegDistanceMeters(
            steps: List<OpenRouteStep>,
            stepIndex: Int
        ): Int {
            val step = steps.getOrNull(stepIndex) ?: return 0
            val prev = if (stepIndex > 0) steps.getOrNull(stepIndex - 1) else null
            val offsetDelta = if (
                prev != null &&
                prev.routeOffsetMeters > 0 &&
                step.routeOffsetMeters > prev.routeOffsetMeters
            ) {
                step.routeOffsetMeters - prev.routeOffsetMeters
            } else {
                0
            }
            return when {
                offsetDelta > 0 -> offsetDelta
                else -> step.distanceMeters.coerceAtLeast(0)
            }
        }

        fun normalizeStepLegDistances(rawSteps: List<OpenRouteStep>): List<OpenRouteStep> {
            if (rawSteps.isEmpty()) return emptyList()
            return rawSteps.mapIndexed { idx, step ->
                val fixedLegMeters = resolveFixedLegDistanceMeters(rawSteps, idx)
                if (step.distanceMeters == fixedLegMeters) {
                    step
                } else {
                    step.copy(distanceMeters = fixedLegMeters)
                }
            }
        }

        fun isDuplicateManeuverSlot(candidate: OpenRouteStep, reference: OpenRouteStep?): Boolean {
            if (reference == null) return false
            if (candidate == reference) return true
            val sameCoordinates = kotlin.math.abs(candidate.maneuverLat - reference.maneuverLat) < 1e-6 &&
                kotlin.math.abs(candidate.maneuverLng - reference.maneuverLng) < 1e-6
            val sameRoadAndAction = candidate.maneuverDirection == reference.maneuverDirection &&
                normalizeRoadName(candidate.roadName).equals(normalizeRoadName(reference.roadName), ignoreCase = true) &&
                normalizeRoadName(candidate.instruction).equals(normalizeRoadName(reference.instruction), ignoreCase = true)
            return sameCoordinates && sameRoadAndAction
        }

        /**
         * Builds a bounds-guarded immutable [ActiveNavigationState] from route steps and telemetry.
         * Derives `primaryStep`, `nextStep` (`+1`), and `thenStep` (`+2`) strictly from one immutable
         * `activeStepIndex` so secondary pills can never bind to `activeStepIndex` or render orphaned.
         */
        fun fromRoute(
            destination: RouteDestination?,
            steps: List<OpenRouteStep>,
            requestedStepIndex: Int,
            remainingManeuverDistanceMeters: Int,
            laneGuidance: List<LaneGuidanceOption> = emptyList(),
            destinationRemainingMeters: Int = 0,
            destinationRemainingSeconds: Int = 0,
            trafficDelaySeconds: Int = 0,
            historicDurationSeconds: Int = 0,
            noTrafficDurationSeconds: Int = 0,
            currentRoad: String? = null,
            isRerouting: Boolean = false,
            activeStepPreview: NavStepPreview? = null,
            nowEpochMs: Long = System.currentTimeMillis()
        ): ActiveNavigationState {
            if (destination == null) return INACTIVE

            val immutableSteps = normalizeStepLegDistances(steps.toList())
            val safeIndex = when {
                immutableSteps.isEmpty() -> {
                    if (requestedStepIndex > 0) {
                        CrashRingBuffer.recordBoundaryException(
                            source = "ACTIVE_NAV_EMPTY_STEPS",
                            throwable = IndexOutOfBoundsException(
                                "Requested stepIndex=$requestedStepIndex on empty route steps"
                            ),
                            extraContext = "dest=${destination.name}"
                        )
                    }
                    -1
                }
                requestedStepIndex !in immutableSteps.indices -> {
                    CrashRingBuffer.recordBoundaryException(
                        source = "ACTIVE_NAV_STEP_BOUNDS",
                        throwable = IndexOutOfBoundsException(
                            "Requested stepIndex=$requestedStepIndex outside 0..${immutableSteps.lastIndex}"
                        ),
                        extraContext = "dest=${destination.name} steps=${immutableSteps.size}"
                    )
                    requestedStepIndex.coerceIn(0, immutableSteps.lastIndex)
                }
                else -> requestedStepIndex
            }

            val primaryStep = if (safeIndex >= 0) immutableSteps.getOrNull(safeIndex) else null
            val nextStep = if (safeIndex >= 0) {
                immutableSteps.getOrNull(safeIndex + 1)?.takeIf {
                    it != primaryStep && !isDuplicateManeuverSlot(it, primaryStep)
                }
            } else {
                null
            }
            val thenStep = if (safeIndex >= 0 && nextStep != null) {
                immutableSteps.getOrNull(safeIndex + 2)?.takeIf {
                    it != primaryStep &&
                        it != nextStep &&
                        !isDuplicateManeuverSlot(it, primaryStep) &&
                        !isDuplicateManeuverSlot(it, nextStep)
                }
            } else {
                null
            }

            val safeStepDist = remainingManeuverDistanceMeters.coerceAtLeast(0)
            val safeDestMeters = maxOf(destinationRemainingMeters.coerceAtLeast(0), safeStepDist)
            val safeDestSeconds = destinationRemainingSeconds.coerceAtLeast(0)
            val etaEpochMs = if (safeDestSeconds > 0) nowEpochMs + safeDestSeconds * 1000L else 0L

            val safeLanes = laneGuidance.mapNotNull { option ->
                val dirs = option.directions.toList()
                if (dirs.isEmpty()) null else LaneGuidanceOption(dirs, option.isRecommended)
            }

            val normalizedRoad = normalizeRoadName(currentRoad)
                .ifBlank { normalizeRoadName(primaryStep?.roadName) }
                .ifBlank { normalizeRoadName(activeStepPreview?.roadName) }

            val estimate = DestinationTravelEstimateSnapshot(
                remainingMeters = safeDestMeters,
                remainingSeconds = safeDestSeconds,
                etaEpochMs = etaEpochMs,
                trafficDelaySeconds = trafficDelaySeconds.coerceAtLeast(0),
                historicDurationSeconds = historicDurationSeconds.coerceAtLeast(0),
                noTrafficDurationSeconds = noTrafficDurationSeconds.coerceAtLeast(0)
            )

            val syncedPreview = when {
                activeStepPreview != null && primaryStep != null && !isRerouting -> {
                    activeStepPreview.copy(
                        instruction = primaryStep.instruction.ifBlank { activeStepPreview.instruction },
                        roadName = primaryStep.roadName.ifBlank { activeStepPreview.roadName },
                        distanceMeters = safeStepDist,
                        remainingMeters = safeDestMeters,
                        remainingSeconds = safeDestSeconds,
                        maneuverDirection = primaryStep.maneuverDirection,
                        exitNumber = primaryStep.exitNumber ?: activeStepPreview.exitNumber,
                        nextStep = nextStep?.let { next ->
                            NextNavStepPreview(
                                instruction = next.instruction,
                                roadName = next.roadName,
                                distanceMeters = next.legDistanceMeters,
                                maneuverDirection = next.maneuverDirection,
                                exitNumber = next.exitNumber,
                                isHighwayRoad = next.isHighwayApproach
                            )
                        }
                    )
                }
                else -> activeStepPreview
            }

            return ActiveNavigationState(
                isActive = true,
                destination = destination,
                steps = immutableSteps,
                activeStepIndex = safeIndex,
                activeStep = primaryStep,
                nextStep = nextStep,
                thenStep = thenStep,
                remainingManeuverDistanceMeters = safeStepDist,
                laneGuidance = safeLanes,
                destinationTravelEstimate = estimate,
                destinationRemainingMeters = safeDestMeters,
                destinationRemainingSeconds = safeDestSeconds,
                destinationEtaEpochMs = etaEpochMs,
                currentRoad = normalizedRoad,
                isRerouting = isRerouting,
                activeStepPreview = syncedPreview,
                updatedAtEpochMs = nowEpochMs
            )
        }

        /**
         * Derives a safe [ActiveNavigationState] when a route plan or step preview updates
         * independently (for example during synthetic replay or external state hydration).
         */
        fun fromPreviewAndPlan(
            destination: RouteDestination?,
            plan: OpenRoutePlan?,
            stepIndex: Int,
            preview: NavStepPreview?,
            currentRoad: String?,
            isRerouting: Boolean = preview?.isRecalculating == true,
            nowEpochMs: Long = System.currentTimeMillis()
        ): ActiveNavigationState {
            if (destination == null) return INACTIVE
            val steps = plan?.steps.orEmpty()
            val clampedIdx = if (steps.isEmpty()) -1 else stepIndex.coerceIn(0, steps.lastIndex)
            val stepMeters = preview?.distanceMeters
                ?: steps.getOrNull(clampedIdx)?.distanceMeters
                ?: plan?.totalDistanceMeters
                ?: 0
            val destMeters = preview?.remainingMeters
                ?: plan?.totalDistanceMeters
                ?: stepMeters
            val destSeconds = preview?.remainingSeconds
                ?: plan?.totalDurationSeconds
                ?: 0
            val road = normalizeRoadName(currentRoad)
                .ifBlank { normalizeRoadName(preview?.roadName) }
                .ifBlank { normalizeRoadName(steps.getOrNull(clampedIdx)?.roadName) }
                .ifBlank { normalizeRoadName(plan?.routeSummary) }
            return fromRoute(
                destination = destination,
                steps = steps,
                requestedStepIndex = if (steps.isEmpty()) -1 else stepIndex,
                remainingManeuverDistanceMeters = stepMeters,
                laneGuidance = preview?.laneGuidance.orEmpty(),
                destinationRemainingMeters = destMeters,
                destinationRemainingSeconds = destSeconds,
                trafficDelaySeconds = preview?.trafficDelaySeconds ?: plan?.trafficDelaySeconds ?: 0,
                historicDurationSeconds = preview?.historicDurationSeconds ?: plan?.historicDurationSeconds ?: 0,
                noTrafficDurationSeconds = preview?.noTrafficDurationSeconds ?: plan?.noTrafficDurationSeconds ?: 0,
                currentRoad = road,
                isRerouting = isRerouting,
                activeStepPreview = preview,
                nowEpochMs = nowEpochMs
            )
        }
    }
}
