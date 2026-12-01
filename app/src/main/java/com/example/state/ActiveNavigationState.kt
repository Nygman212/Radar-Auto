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
 * Single immutable atomic navigation snapshot consolidating active route steps, bounds-safe
 * `activeStep` / `nextStep` (`+1`) / `thenStep` (`+2`), remaining maneuver distance, defensive
 * lane guidance arrays, destination travel estimate, normalized current road, and reroute status.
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
    val hasSteps: Boolean
        get() = steps.isNotEmpty() && activeStep != null

    companion object {
        val INACTIVE: ActiveNavigationState = ActiveNavigationState()

        fun normalizeRoadName(raw: String?): String {
            return raw?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        }

        /**
         * Builds a bounds-guarded immutable [ActiveNavigationState] from route steps and telemetry.
         * Any out-of-bounds index request is safely clamped and recorded into [CrashRingBuffer].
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

            val immutableSteps = steps.toList()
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

            val resolvedActive = if (safeIndex >= 0) immutableSteps.getOrNull(safeIndex) else null
            val resolvedNext = if (safeIndex >= 0) immutableSteps.getOrNull(safeIndex + 1) else null
            val resolvedThen = if (safeIndex >= 0) immutableSteps.getOrNull(safeIndex + 2) else null

            val safeStepDist = remainingManeuverDistanceMeters.coerceAtLeast(0)
            val safeDestMeters = maxOf(destinationRemainingMeters.coerceAtLeast(0), safeStepDist)
            val safeDestSeconds = destinationRemainingSeconds.coerceAtLeast(0)
            val etaEpochMs = if (safeDestSeconds > 0) nowEpochMs + safeDestSeconds * 1000L else 0L

            val safeLanes = laneGuidance.mapNotNull { option ->
                val dirs = option.directions.toList()
                if (dirs.isEmpty()) null else LaneGuidanceOption(dirs, option.isRecommended)
            }

            val normalizedRoad = normalizeRoadName(currentRoad)
                .ifBlank { normalizeRoadName(resolvedActive?.roadName) }
                .ifBlank { normalizeRoadName(activeStepPreview?.roadName) }

            val estimate = DestinationTravelEstimateSnapshot(
                remainingMeters = safeDestMeters,
                remainingSeconds = safeDestSeconds,
                etaEpochMs = etaEpochMs,
                trafficDelaySeconds = trafficDelaySeconds.coerceAtLeast(0),
                historicDurationSeconds = historicDurationSeconds.coerceAtLeast(0),
                noTrafficDurationSeconds = noTrafficDurationSeconds.coerceAtLeast(0)
            )

            return ActiveNavigationState(
                isActive = true,
                destination = destination,
                steps = immutableSteps,
                activeStepIndex = safeIndex,
                activeStep = resolvedActive,
                nextStep = resolvedNext,
                thenStep = resolvedThen,
                remainingManeuverDistanceMeters = safeStepDist,
                laneGuidance = safeLanes,
                destinationTravelEstimate = estimate,
                destinationRemainingMeters = safeDestMeters,
                destinationRemainingSeconds = safeDestSeconds,
                destinationEtaEpochMs = etaEpochMs,
                currentRoad = normalizedRoad,
                isRerouting = isRerouting,
                activeStepPreview = activeStepPreview,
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
