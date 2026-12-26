package com.example.state

import com.example.service.AddressDisplayFormatter
import com.example.service.CrashRingBuffer
import java.util.Locale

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
 * Immutable warning/capability notice describing whether the active or previewed route
 * was served by zero-key OSRM fallback rather than TomTom Extended Routing.
 *
 * Warning-only metadata: OSRM requests remain unmodified; unmet Toll/Highway avoidance
 * preferences and absence of live traffic are exposed with a monotonic [routeEventId]
 * so Android Auto can fire a one-shot toast/pill once per affected route.
 */
data class RoutingFallbackNotice(
    val isZeroKeyOsrmFallback: Boolean = false,
    val avoidTollsUnmet: Boolean = false,
    val avoidHighwaysUnmet: Boolean = false,
    val hasLiveTraffic: Boolean = true,
    val fallbackReason: String? = null,
    val routeEventId: Long = 0L
) {
    val hasUnmetAvoidance: Boolean
        get() = avoidTollsUnmet || avoidHighwaysUnmet

    companion object {
        const val REASON_NO_TOMTOM_KEY: String = "NO_TOMTOM_KEY"
        const val REASON_TOMTOM_QUOTA_OR_AUTH: String = "TOMTOM_QUOTA_OR_AUTH"
        const val REASON_TOMTOM_UNAVAILABLE: String = "TOMTOM_UNAVAILABLE"

        val INACTIVE: RoutingFallbackNotice = RoutingFallbackNotice()

        fun activeOsrmFallback(
            avoidTolls: Boolean,
            avoidHighways: Boolean,
            fallbackReason: String?,
            routeEventId: Long
        ): RoutingFallbackNotice = RoutingFallbackNotice(
            isZeroKeyOsrmFallback = true,
            avoidTollsUnmet = avoidTolls,
            avoidHighwaysUnmet = avoidHighways,
            hasLiveTraffic = false,
            fallbackReason = fallbackReason ?: REASON_TOMTOM_UNAVAILABLE,
            routeEventId = routeEventId
        )
    }
}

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

    /**
     * Number of route steps remaining including the active step (`1` on the final arrival step,
     * `0` when inactive or step list is empty).
     */
    val remainingSteps: Int
        get() = if (!isActive || steps.isEmpty() || activeStepIndex !in steps.indices) {
            0
        } else {
            (steps.size - activeStepIndex).coerceAtLeast(0)
        }

    /**
     * `true` ONLY during active navigation when on the last leg (`remainingSteps <= 1` / final
     * arrival step) AND either within `<= 0.3 mi` (`1,500 ft`) of the destination OR the stripped
     * current road matches the destination street name.
     */
    val isOnFinalApproachDestinationStreet: Boolean
        get() = AddressDisplayFormatter.isOnFinalApproachDestinationStreet(currentRoad, this)

    /**
     * Returns the display-formatted current road name, preserving live passing house numbers
     * only during final approach onto the destination street and stripping house numbers
     * everywhere else.
     */
    fun formattedCurrentRoad(rawRoadOverride: String? = null): String =
        AddressDisplayFormatter.formatCurrentRoadForDisplay(
            currentRoadRaw = rawRoadOverride ?: currentRoad,
            activeNavState = this
        )

    companion object {
        val INACTIVE: ActiveNavigationState = ActiveNavigationState()

        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val ROAD_KEY_PUNCTUATION_REGEX = Regex("[.,]+")

        fun normalizeRoadName(raw: String?): String {
            return AddressDisplayFormatter.normalizeWhitespace(raw)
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
                prev.routeOffsetMeters >= 0 &&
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

        private val LEADING_CARDINAL_REGEX =
            Regex("^(north|south|east|west)\\b", RegexOption.IGNORE_CASE)
        private val STREET_SUFFIX_REGEX = Regex(
            "\\b(street|st\\.|avenue|ave\\.|boulevard|blvd\\.|road|rd\\.|drive|dr\\.|lane|ln\\.|parkway|pkwy\\.|expressway|expy\\.|place|pl\\.|court|ct\\.|terrace|ter\\.|transverse|transv\\.)\\b",
            RegexOption.IGNORE_CASE
        )
        private val ARRIVE_PREFIX_REGEX = Regex(
            "^(?:you have arrived at|arriving at|arrive at|arrive on|destination at|destination on|destination:?|arrive:?)\\s+",
            RegexOption.IGNORE_CASE
        )
        private val INTERSECTION_SPLIT_REGEX =
            Regex("\\s*(?:&|/|\\band\\b|@)\\s*", RegexOption.IGNORE_CASE)
        private val GENERIC_ARRIVAL_PHRASE_REGEX = Regex(
            "^(?:your\\s+)?destination(?:\\s+(?:is\\s+)?on\\s+the\\s+(?:left|right))?$",
            RegexOption.IGNORE_CASE
        )

        /**
         * Canonical comparison key for street/highway names across live TomTom and replay routes
         * so `"East 84th St"`, `"E 84th St"`, and `"East 84th Street"` normalize to the same key.
         */
        fun roadNameComparisonKey(raw: String?): String {
            val triState = AddressDisplayFormatter.normalizeTriStateRoadName(raw)
                .ifBlank { normalizeRoadName(raw) }
            if (triState.isBlank()) return ""
            var key = triState.lowercase(Locale.US)
                .replace(ROAD_KEY_PUNCTUATION_REGEX, "")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
            key = LEADING_CARDINAL_REGEX.replace(key) { m ->
                when (m.groupValues[1].lowercase(Locale.US)) {
                    "north" -> "n"
                    "south" -> "s"
                    "east" -> "e"
                    "west" -> "w"
                    else -> m.value
                }
            }
            key = STREET_SUFFIX_REGEX.replace(key) { m ->
                when (m.groupValues[1].lowercase(Locale.US).trimEnd('.')) {
                    "street", "st" -> "st"
                    "avenue", "ave" -> "ave"
                    "boulevard", "blvd" -> "blvd"
                    "road", "rd" -> "rd"
                    "drive", "dr" -> "dr"
                    "lane", "ln" -> "ln"
                    "parkway", "pkwy" -> "pkwy"
                    "expressway", "expy" -> "expy"
                    "place", "pl" -> "pl"
                    "court", "ct" -> "ct"
                    "terrace", "ter" -> "ter"
                    "transverse", "transv" -> "transv"
                    else -> m.value
                }
            }
            return key.replace(WHITESPACE_REGEX, " ").trim()
        }

        fun isSameRoadName(first: String?, second: String?): Boolean {
            val keyA = roadNameComparisonKey(first)
            val keyB = roadNameComparisonKey(second)
            return keyA.isNotEmpty() && keyA == keyB
        }

        /**
         * Disambiguates an [ManeuverDirection.ARRIVE] label whose raw street name matches a
         * preceding visible turn pill (`Primary` or `NEXT`) by extracting a distinct cross-street
         * or destination name, falling back to `"Destination"`.
         */
        fun disambiguateArrivalRoadName(
            roadName: String?,
            instruction: String?,
            destinationName: String?,
            precedingRoadKeys: Set<String>
        ): String {
            fun pickDistinctPart(candidate: String?): String? {
                val cleaned = ARRIVE_PREFIX_REGEX.replace(normalizeRoadName(candidate), "").trim()
                if (cleaned.isBlank() || GENERIC_ARRIVAL_PHRASE_REGEX.matches(cleaned)) return null
                val parts = INTERSECTION_SPLIT_REGEX.split(cleaned)
                    .map { normalizeRoadName(it) }
                    .filter { it.isNotBlank() }
                if (parts.size >= 2) {
                    parts.firstOrNull { part ->
                        val key = roadNameComparisonKey(part)
                        key.isNotEmpty() && key !in precedingRoadKeys
                    }?.let { distinct ->
                        return AddressDisplayFormatter.normalizeTriStateRoadName(distinct)
                            .ifBlank { distinct }
                    }
                    return null
                }
                val singleKey = roadNameComparisonKey(cleaned)
                if (singleKey.isNotEmpty() && singleKey !in precedingRoadKeys) {
                    return AddressDisplayFormatter.normalizeTriStateRoadName(cleaned)
                        .ifBlank { cleaned }
                }
                return null
            }

            pickDistinctPart(instruction)?.let { return it }
            pickDistinctPart(destinationName)?.let { return it }
            pickDistinctPart(roadName)?.let { return it }
            return "Destination"
        }

        /**
         * Scans forward from `anchorIndex + 1` to pick the next non-duplicate lookahead step:
         * - If a candidate shares the exact same normalized street name as the immediately
         *   preceding visible pill:
         *   * For [ManeuverDirection.ARRIVE], keeps the step and disambiguates its `roadName` to
         *     the distinct cross-street, destination name, or `"Destination"`.
         *   * For non-arrival redundant continuations on the same street, advances to the next
         *     distinct turn (aggregating accurate leg distance) or returns `null` if none exists.
         */
        fun resolveDistinctLookaheadStep(
            steps: List<OpenRouteStep>,
            anchorIndex: Int,
            anchorStep: OpenRouteStep?,
            immediatePrecedingRoadKey: String,
            forbiddenArrivalRoadKeys: Set<String>,
            destinationName: String?
        ): Pair<Int, OpenRouteStep>? {
            if (anchorIndex < 0 || anchorIndex >= steps.lastIndex) return null
            for (idx in (anchorIndex + 1)..steps.lastIndex) {
                val cand = steps[idx]
                if (cand == anchorStep || isDuplicateManeuverSlot(cand, anchorStep)) continue

                val legMeters = if (
                    anchorStep != null &&
                    anchorStep.routeOffsetMeters > 0 &&
                    cand.routeOffsetMeters > anchorStep.routeOffsetMeters
                ) {
                    cand.routeOffsetMeters - anchorStep.routeOffsetMeters
                } else {
                    var sum = 0
                    for (k in (anchorIndex + 1)..idx) {
                        sum += steps[k].legDistanceMeters
                    }
                    sum.coerceAtLeast(cand.legDistanceMeters)
                }

                val candRoadKey = roadNameComparisonKey(cand.roadName.ifBlank { cand.instruction })
                val collidesWithImmediate = immediatePrecedingRoadKey.isNotEmpty() &&
                    candRoadKey == immediatePrecedingRoadKey

                if (collidesWithImmediate) {
                    if (cand.maneuverDirection == ManeuverDirection.ARRIVE) {
                        val disambiguatedRoad = disambiguateArrivalRoadName(
                            roadName = cand.roadName,
                            instruction = cand.instruction,
                            destinationName = destinationName,
                            precedingRoadKeys = forbiddenArrivalRoadKeys
                        )
                        return idx to cand.copy(
                            roadName = disambiguatedRoad,
                            distanceMeters = legMeters
                        )
                    }
                    // Redundant continuation on the same street: advance to next distinct turn
                    continue
                }

                val adjustedStep = if (cand.distanceMeters == legMeters) {
                    cand
                } else {
                    cand.copy(distanceMeters = legMeters)
                }
                return idx to adjustedStep
            }
            return null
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
         * Derives `primaryStep`, `nextStep`, and `thenStep` strictly from one immutable
         * `activeStepIndex` while preventing consecutive pills from displaying identical street names.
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
            val primaryRoadKey = roadNameComparisonKey(
                primaryStep?.roadName?.ifBlank { primaryStep.instruction }
            )
            val nextResolved = if (safeIndex >= 0 && primaryStep != null) {
                resolveDistinctLookaheadStep(
                    steps = immutableSteps,
                    anchorIndex = safeIndex,
                    anchorStep = primaryStep,
                    immediatePrecedingRoadKey = primaryRoadKey,
                    forbiddenArrivalRoadKeys = setOfNotNull(primaryRoadKey.ifEmpty { null }),
                    destinationName = destination.name
                )
            } else {
                null
            }
            val nextStepIndex = nextResolved?.first ?: -1
            val nextStep = nextResolved?.second

            val nextRoadKey = roadNameComparisonKey(
                nextStep?.roadName?.ifBlank { nextStep.instruction }
            )
            val thenStep = if (nextStepIndex >= 0 && nextStep != null) {
                resolveDistinctLookaheadStep(
                    steps = immutableSteps,
                    anchorIndex = nextStepIndex,
                    anchorStep = nextStep,
                    immediatePrecedingRoadKey = nextRoadKey,
                    forbiddenArrivalRoadKeys = setOfNotNull(
                        nextRoadKey.ifEmpty { null },
                        primaryRoadKey.ifEmpty { null }
                    ),
                    destinationName = destination.name
                )?.second?.takeIf {
                    it != primaryStep && !isDuplicateManeuverSlot(it, primaryStep)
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
