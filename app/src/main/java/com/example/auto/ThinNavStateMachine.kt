package com.example.auto

import com.example.service.DrivingEnvironmentMode
import com.example.state.ActiveCameraAlert
import com.example.state.ActiveNavigationState
import com.example.state.TrafficCameraType
import com.example.state.TripSummary
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Deterministic HUD display state for Compact Trip Pill (Thin Nav) mode on Android Auto.
 */
enum class ThinNavHudState {
    OFF_FULL_CARD,
    COLLAPSED_THIN_PILL,
    APPROACH_AWAKE,
    NEW_LEG_HOLD_5S,
    PAUSED_HIGH_PRIORITY_ALERT
}

/**
 * Discrete Quick Reroute / ETA deadband presets suppressing minor ETA jitter and nuisance swaps.
 */
enum class ThinNavEtaDeadbandMinutes(val minutes: Int) {
    TWO(2),
    THREE(3),
    FIVE(5);

    val seconds: Int
        get() = minutes * 60

    companion object {
        val DEFAULT = THREE

        fun fromMinutes(raw: Int): ThinNavEtaDeadbandMinutes = when {
            raw <= 2 -> TWO
            raw >= 5 -> FIVE
            else -> THREE
        }
    }
}

/**
 * Immutable cross-tick latch and hold memory for [ThinNavStateMachine].
 */
data class ThinNavMemory(
    val lastState: ThinNavHudState = ThinNavHudState.OFF_FULL_CARD,
    val activeStepSemanticKey: String? = null,
    val isApproachLatched: Boolean = false,
    val newLegHoldUntilElapsedMs: Long = 0L,
    val lastThinNavEnabled: Boolean = false,
    val lastCorridorSwapGeneration: Long = 0L,
    val lastSilentAtomicSwapGeneration: Long = 0L
)

/**
 * Pure-JVM single-tick evaluation output from [ThinNavStateMachine.evaluate].
 */
data class ThinNavEvaluation(
    val state: ThinNavHudState,
    val renderFullTurnCard: Boolean,
    val wakeThresholdMiles: Double,
    val sleepThresholdMiles: Double,
    val deadband: ThinNavEtaDeadbandMinutes,
    val nextMemory: ThinNavMemory
)

/**
 * Pure-JVM state machine controlling Android Auto Compact Trip Pill (Thin Nav) collapsing,
 * approach wake hysteresis, 5-second new-leg holds, Option 2A 0 ms toggle transitions, and
 * Build 113 RF-wins high-priority alert wake preemption.
 */
object ThinNavStateMachine {
    const val CITY_WAKE_MILES: Double = 0.50
    const val CITY_HYSTERESIS_MILES: Double = 0.15
    const val HIGHWAY_MIN_WAKE_MILES: Double = 1.50
    const val HIGHWAY_MAX_WAKE_MILES: Double = 2.00
    const val HIGHWAY_HYSTERESIS_MILES: Double = 0.35
    const val STATIONARY_TOGGLE_MAX_SPEED_MPH: Double = 5.0
    const val EXPANDED_HOLD_MS: Long = 5_000L

    private const val METERS_PER_MILE: Double = 1609.344

    /**
     * Resolves the stationary status-badge tap toggle target (`!currentThinNavEnabled`) when
     * navigation is active, the trip is not completed, and [liveSpeedMph] is finite and at or
     * below [STATIONARY_TOGGLE_MAX_SPEED_MPH] (`5.0 mph`), or `null` when moving / ineligible.
     */
    fun resolveStatusBadgeToggleTarget(
        currentThinNavEnabled: Boolean,
        navActive: Boolean,
        tripCompleted: Boolean,
        liveSpeedMph: Double
    ): Boolean? = if (
        navActive &&
        !tripCompleted &&
        liveSpeedMph.isFinite() &&
        liveSpeedMph <= STATIONARY_TOGGLE_MAX_SPEED_MPH
    ) {
        !currentThinNavEnabled
    } else {
        null
    }

    /**
     * Pure-JVM high-priority alert predicate honoring Build 113 RF-wins camera deduplication:
     * - Returns `true` immediately when [hasActiveHighPriorityRfAlert], [corroboratedRlcPillActive],
     *   or [hasHighPriorityCrowdAlert] is active (keeping static-RLC <-> live-MRCD RF handoffs
     *   seamlessly `true` with zero collapse flicker).
     * - Evaluates [activeCameraAlert] only when [trafficCamerasEnabled] is `true`, the static
     *   camera has not been dismissed ([staticCameraDismissed] == `false`), is neither muted by a
     *   lockout (`!isSuppressedByLockout`) nor deduplicated by live/recent MRCD RF
     *   (`!suppressedByLiveMrcdRf`), and its specific [TrafficCameraType] alert toggle is enabled.
     */
    fun isHighPriorityAlertActive(
        hasActiveHighPriorityRfAlert: Boolean,
        corroboratedRlcPillActive: Boolean,
        activeCameraAlert: ActiveCameraAlert?,
        trafficCamerasEnabled: Boolean = true,
        staticCameraDismissed: Boolean = false,
        speedCameraAlertsEnabled: Boolean = trafficCamerasEnabled,
        redLightCameraAlertsEnabled: Boolean = trafficCamerasEnabled,
        hasHighPriorityCrowdAlert: Boolean = false
    ): Boolean {
        if (hasActiveHighPriorityRfAlert || corroboratedRlcPillActive || hasHighPriorityCrowdAlert) {
            return true
        }
        val cameraAlert = activeCameraAlert ?: return false
        if (!trafficCamerasEnabled || staticCameraDismissed) return false
        if (cameraAlert.isSuppressedByLockout || cameraAlert.suppressedByLiveMrcdRf) return false
        if (cameraAlert.distanceMeters < 0) return false
        return when (cameraAlert.camera.type) {
            TrafficCameraType.SPEED_CAMERA -> speedCameraAlertsEnabled
            TrafficCameraType.RED_LIGHT_CAMERA -> redLightCameraAlertsEnabled
            TrafficCameraType.COMBINED -> speedCameraAlertsEnabled || redLightCameraAlertsEnabled
        }
    }

    /**
     * Resolves `(wakeThresholdMiles, sleepThresholdMiles)` for [environmentMode] and
     * [configuredHighwayWakeMiles].
     */
    fun resolveWakeAndSleepThresholdsMiles(
        environmentMode: DrivingEnvironmentMode,
        configuredHighwayWakeMiles: Float = 1.5f
    ): Pair<Double, Double> {
        return if (environmentMode == DrivingEnvironmentMode.HIGHWAY) {
            val wakeMiles = if (configuredHighwayWakeMiles.isFinite()) {
                configuredHighwayWakeMiles.toDouble()
                    .coerceIn(HIGHWAY_MIN_WAKE_MILES, HIGHWAY_MAX_WAKE_MILES)
            } else {
                HIGHWAY_MIN_WAKE_MILES
            }
            wakeMiles to (wakeMiles + HIGHWAY_HYSTERESIS_MILES)
        } else {
            CITY_WAKE_MILES to (CITY_WAKE_MILES + CITY_HYSTERESIS_MILES)
        }
    }

    /**
     * Derives a stable, 1-Hz-invariant semantic key for the active maneuver step in [navState]
     * when the caller does not pass an explicit `activeStepSemanticKey`.
     */
    fun resolveStepSemanticKey(navState: ActiveNavigationState): String? {
        if (!navState.isActive) return null
        val primaryStep = navState.primaryStep ?: navState.steps.getOrNull(navState.activeStepIndex)
        if (primaryStep != null) {
            val dir = primaryStep.maneuverDirection.name
            val roadKey = ActiveNavigationState.roadNameComparisonKey(
                primaryStep.roadName.ifBlank { primaryStep.instruction }
            )
            val exitKey = primaryStep.exitNumber?.trim()?.uppercase(Locale.US).orEmpty()
            val hasCoordinates = primaryStep.maneuverLat.isFinite() &&
                primaryStep.maneuverLng.isFinite() &&
                (primaryStep.maneuverLat != 0.0 || primaryStep.maneuverLng != 0.0)
            val locationKey = if (hasCoordinates) {
                val latE4 = (primaryStep.maneuverLat * 10_000.0).roundToLong()
                val lngE4 = (primaryStep.maneuverLng * 10_000.0).roundToLong()
                "$latE4,$lngE4"
            } else {
                "idx=${navState.activeStepIndex}@${primaryStep.routeOffsetMeters}"
            }
            return "$dir|$roadKey|$exitKey|$locationKey"
        }
        val preview = navState.activeStepPreview
        if (preview != null && !preview.isRecalculating) {
            val dir = preview.maneuverDirection.name
            val roadKey = ActiveNavigationState.roadNameComparisonKey(
                preview.roadName.ifBlank { preview.instruction }
            )
            val exitKey = preview.exitNumber?.trim()?.uppercase(Locale.US).orEmpty()
            return "$dir|$roadKey|$exitKey|idx=${navState.activeStepIndex}"
        }
        if (navState.isRerouting || preview?.isRecalculating == true) {
            return null
        }
        val destKey = ActiveNavigationState.roadNameComparisonKey(navState.destination?.name)
        return "ROUTE|dest=$destKey|idx=${navState.activeStepIndex}"
    }

    private fun resolveManeuverDistanceMiles(navState: ActiveNavigationState): Double {
        val preview = navState.activeStepPreview
        val distanceMeters = if (
            navState.primaryStep == null &&
            navState.remainingManeuverDistanceMeters == 0 &&
            preview != null &&
            preview.distanceMeters > 0
        ) {
            preview.distanceMeters
        } else {
            navState.remainingManeuverDistanceMeters
        }
        return distanceMeters.coerceAtLeast(0).toDouble() / METERS_PER_MILE
    }

    /**
     * Evaluates the single-tick Thin Nav state and returns [ThinNavEvaluation] with updated
     * cross-tick [ThinNavMemory].
     */
    fun evaluate(
        previous: ThinNavMemory = ThinNavMemory(),
        thinNavEnabled: Boolean = false,
        etaDeadbandMinutes: Int = ThinNavEtaDeadbandMinutes.DEFAULT.minutes,
        navState: ActiveNavigationState = ActiveNavigationState(),
        activeStepSemanticKey: String? = null,
        completedTripSummary: TripSummary? = null,
        tripCompleted: Boolean = false,
        endTripRequested: Boolean = false,
        environmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
        configuredHighwayWakeMiles: Float = 1.5f,
        hasActiveHighPriorityRfAlert: Boolean = false,
        corroboratedRlcPillActive: Boolean = false,
        activeCameraAlert: ActiveCameraAlert? = null,
        trafficCamerasEnabled: Boolean = true,
        staticCameraDismissed: Boolean = false,
        speedCameraAlertsEnabled: Boolean = trafficCamerasEnabled,
        redLightCameraAlertsEnabled: Boolean = trafficCamerasEnabled,
        hasHighPriorityCrowdAlert: Boolean = false,
        corridorSwapGeneration: Long = previous.lastCorridorSwapGeneration,
        isAtomicMultiRouteSwapTick: Boolean = false,
        isManualQuickRerouteCycleTick: Boolean = false,
        nowElapsedMs: Long = 0L,
        silentAtomicSwapGeneration: Long = previous.lastSilentAtomicSwapGeneration
    ): ThinNavEvaluation {
        val deadband = ThinNavEtaDeadbandMinutes.fromMinutes(etaDeadbandMinutes)
        val (wakeThresholdMiles, sleepThresholdMiles) = resolveWakeAndSleepThresholdsMiles(
            environmentMode = environmentMode,
            configuredHighwayWakeMiles = configuredHighwayWakeMiles
        )

        if (
            !thinNavEnabled ||
            !navState.isActive ||
            completedTripSummary != null ||
            tripCompleted ||
            endTripRequested
        ) {
            val clearedMemory = ThinNavMemory(
                lastState = ThinNavHudState.OFF_FULL_CARD,
                activeStepSemanticKey = null,
                isApproachLatched = false,
                newLegHoldUntilElapsedMs = 0L,
                lastThinNavEnabled = thinNavEnabled,
                lastCorridorSwapGeneration = corridorSwapGeneration,
                lastSilentAtomicSwapGeneration = silentAtomicSwapGeneration
            )
            return ThinNavEvaluation(
                state = ThinNavHudState.OFF_FULL_CARD,
                renderFullTurnCard = true,
                wakeThresholdMiles = wakeThresholdMiles,
                sleepThresholdMiles = sleepThresholdMiles,
                deadband = deadband,
                nextMemory = clearedMemory
            )
        }

        val resolvedStepKey: String = activeStepSemanticKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: resolveStepSemanticKey(navState)
            ?: previous.activeStepSemanticKey
            ?: "ACTIVE_ROUTE"

        val distanceMiles = resolveManeuverDistanceMiles(navState)
        val isSilentSwapEvent = isAtomicMultiRouteSwapTick ||
            (previous.activeStepSemanticKey != null &&
                silentAtomicSwapGeneration != previous.lastSilentAtomicSwapGeneration)
        val isGenuineStepOrCorridorAdvance = previous.lastThinNavEnabled &&
            previous.activeStepSemanticKey != null &&
            (resolvedStepKey != previous.activeStepSemanticKey ||
                corridorSwapGeneration != previous.lastCorridorSwapGeneration) &&
            !isSilentSwapEvent

        val carryApproachLatch = previous.lastThinNavEnabled &&
            previous.isApproachLatched &&
            !isGenuineStepOrCorridorAdvance &&
            (isSilentSwapEvent || previous.activeStepSemanticKey != null)

        val nextApproachLatched = if (carryApproachLatch) {
            distanceMiles <= sleepThresholdMiles
        } else {
            distanceMiles <= wakeThresholdMiles
        }

        val isRouteStartWithThinNavAlreadyOn =
            previous.lastThinNavEnabled && previous.activeStepSemanticKey == null
        val isOutsideWakeThreshold = distanceMiles > wakeThresholdMiles

        val shouldArmNewLegHold = isRouteStartWithThinNavAlreadyOn ||
            isManualQuickRerouteCycleTick ||
            (isGenuineStepOrCorridorAdvance && isOutsideWakeThreshold)

        val rawHoldUntilElapsedMs = when {
            shouldArmNewLegHold -> nowElapsedMs + EXPANDED_HOLD_MS
            !previous.lastThinNavEnabled -> 0L
            else -> previous.newLegHoldUntilElapsedMs
        }
        val isNewLegHoldActive = nowElapsedMs < rawHoldUntilElapsedMs
        val nextHoldUntilElapsedMs = if (isNewLegHoldActive) rawHoldUntilElapsedMs else 0L

        val highPriorityAlert = isHighPriorityAlertActive(
            hasActiveHighPriorityRfAlert = hasActiveHighPriorityRfAlert,
            corroboratedRlcPillActive = corroboratedRlcPillActive,
            activeCameraAlert = activeCameraAlert,
            trafficCamerasEnabled = trafficCamerasEnabled,
            staticCameraDismissed = staticCameraDismissed,
            speedCameraAlertsEnabled = speedCameraAlertsEnabled,
            redLightCameraAlertsEnabled = redLightCameraAlertsEnabled,
            hasHighPriorityCrowdAlert = hasHighPriorityCrowdAlert
        )

        val resolvedState = when {
            highPriorityAlert -> ThinNavHudState.PAUSED_HIGH_PRIORITY_ALERT
            nextApproachLatched -> ThinNavHudState.APPROACH_AWAKE
            isNewLegHoldActive -> ThinNavHudState.NEW_LEG_HOLD_5S
            else -> ThinNavHudState.COLLAPSED_THIN_PILL
        }
        val renderFullTurnCard = resolvedState != ThinNavHudState.COLLAPSED_THIN_PILL

        val nextMemory = ThinNavMemory(
            lastState = resolvedState,
            activeStepSemanticKey = resolvedStepKey,
            isApproachLatched = nextApproachLatched,
            newLegHoldUntilElapsedMs = nextHoldUntilElapsedMs,
            lastThinNavEnabled = true,
            lastCorridorSwapGeneration = corridorSwapGeneration,
            lastSilentAtomicSwapGeneration = silentAtomicSwapGeneration
        )

        return ThinNavEvaluation(
            state = resolvedState,
            renderFullTurnCard = renderFullTurnCard,
            wakeThresholdMiles = wakeThresholdMiles,
            sleepThresholdMiles = sleepThresholdMiles,
            deadband = deadband,
            nextMemory = nextMemory
        )
    }
}
