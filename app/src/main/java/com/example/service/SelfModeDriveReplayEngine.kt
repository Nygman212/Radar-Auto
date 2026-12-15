package com.example.service

import android.location.Location
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Trip
import com.example.auto.ClusterNavigationController
import com.example.heatmap.AlertEncounterTracker
import com.example.state.ActiveNavigationState
import com.example.state.ActiveThreatResolver
import com.example.state.ActiveTripTelemetry
import com.example.state.AlertEncounter
import com.example.state.DeadReckoningState
import com.example.state.DetectorCommand
import com.example.state.DetectorSessionMode
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.FilterMode
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.LaserJammerState
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavSdkStatus
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryRenderDataHub
import com.example.state.TelemetryTripMode
import com.example.state.ThreatDistanceFormatter
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.UpcomingHotspotAlert
import com.example.state.VehicleProfileClassifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Outbound Android Auto instrument cluster gate state observed by the Diagnostics Packet Mirror.
 */
enum class ClusterPacketMirrorGateState(val label: String) {
    IDLE("IDLE"),
    FULL_TRIP("FULL_TRIP")
}

/**
 * Read-only mirror of the latest outbound [androidx.car.app.navigation.NavigationManager.updateTrip]
 * payload for live inspection in the Diagnostics screen.
 */
data class ClusterPacketMirrorSnapshot(
    val gateState: ClusterPacketMirrorGateState = ClusterPacketMirrorGateState.IDLE,
    val maneuverLabel: String = "--",
    val normalizedStreetName: String = "--",
    val stepCue: String = "No active cluster packet",
    val remainingStepDistance: String = "--",
    val destinationEstimate: String = "--",
    val currentRoad: String = "--",
    val isLoading: Boolean = false,
    val heartbeatTimestampMs: Long = 0L,
    val updateCount: Long = 0L,
    val sourceLabel: String = "Standby"
)

/**
 * Single lightweight observation bus populated directly from [ClusterNavigationController]
 * on every outbound `updateTrip()` / `navigationEnded()`, plus bench preview during phone-only
 * Self-Mode replay when no Android Auto head-unit session is attached.
 */
object ClusterPacketMirrorBus {

    private val _latestPacket = MutableStateFlow(ClusterPacketMirrorSnapshot())
    val latestPacket: StateFlow<ClusterPacketMirrorSnapshot> = _latestPacket.asStateFlow()

    fun publishFromClusterController(
        trip: Trip,
        effectiveEmissionMode: EffectiveClusterEmissionMode,
        includeManeuverStep: Boolean,
        nowEpochMs: Long = System.currentTimeMillis(),
        sourceLabel: String = "AA NavigationManager"
    ) {
        val gateState = ClusterPacketMirrorGateState.FULL_TRIP
        val firstStep = trip.steps.firstOrNull()
        val firstStepEstimate = trip.stepTravelEstimates.firstOrNull()
        val firstDestEstimate = trip.destinationTravelEstimates.firstOrNull()

        val maneuverLabel = firstStep?.maneuver?.type?.let(::formatCarManeuverType) ?: "NONE"
        val rawStreet = firstStep?.road?.toString().orEmpty()
        val normalizedStreet = normalizeStreetName(rawStreet)
            .ifBlank { normalizeStreetName(trip.currentRoad?.toString().orEmpty()) }
            .ifBlank { "--" }
        val stepCue = firstStep?.cue?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "--"
        val stepDistText = firstStepEstimate?.remainingDistance?.let(::formatCarDistance) ?: "--"
        val destDistText = firstDestEstimate?.remainingDistance?.let(::formatCarDistance)
        val destSec = firstDestEstimate?.remainingTimeSeconds ?: -1L
        val destEtaText = buildString {
            if (!destDistText.isNullOrBlank()) append(destDistText)
            if (destSec >= 0L) {
                if (isNotEmpty()) append(" • ")
                val mins = ((destSec + 30L) / 60L).coerceAtLeast(1L)
                append(if (mins >= 60L) "${mins / 60L}h ${mins % 60L}m" else "${mins}m")
            }
        }.ifBlank { "--" }

        val currentRoadText = normalizeStreetName(trip.currentRoad?.toString().orEmpty()).ifBlank { "--" }
        val nextCount = _latestPacket.value.updateCount + 1L

        _latestPacket.value = ClusterPacketMirrorSnapshot(
            gateState = gateState,
            maneuverLabel = maneuverLabel,
            normalizedStreetName = normalizedStreet,
            stepCue = stepCue,
            remainingStepDistance = stepDistText,
            destinationEstimate = destEtaText,
            currentRoad = currentRoadText,
            isLoading = trip.isLoading,
            heartbeatTimestampMs = nowEpochMs,
            updateCount = nextCount,
            sourceLabel = sourceLabel
        )
    }

    fun resetToIdle(nowEpochMs: Long = System.currentTimeMillis()) {
        val current = _latestPacket.value
        _latestPacket.value = ClusterPacketMirrorSnapshot(
            gateState = ClusterPacketMirrorGateState.IDLE,
            maneuverLabel = "--",
            normalizedStreetName = "--",
            stepCue = "Navigation ended",
            remainingStepDistance = "--",
            destinationEstimate = "--",
            currentRoad = "--",
            isLoading = false,
            heartbeatTimestampMs = nowEpochMs,
            updateCount = current.updateCount + 1L,
            sourceLabel = current.sourceLabel
        )
    }

    private fun normalizeStreetName(raw: String): String {
        return raw.trim().replace(Regex("\\s+"), " ")
    }

    private fun formatCarDistance(distance: Distance): String {
        val v = distance.displayDistance
        return when (distance.displayUnit) {
            Distance.UNIT_FEET -> "${v.roundToInt()} ft"
            Distance.UNIT_MILES -> "${v.roundToInt()} mi"
            Distance.UNIT_MILES_P1 -> String.format(Locale.US, "%.1f mi", v)
            Distance.UNIT_METERS -> "${v.roundToInt()} m"
            Distance.UNIT_KILOMETERS -> "${v.roundToInt()} km"
            Distance.UNIT_KILOMETERS_P1 -> String.format(Locale.US, "%.1f km", v)
            Distance.UNIT_YARDS -> "${v.roundToInt()} yd"
            else -> String.format(Locale.US, "%.1f", v)
        }
    }

    private fun formatCarManeuverType(type: Int): String {
        return when (type) {
            Maneuver.TYPE_TURN_NORMAL_LEFT -> "TURN_LEFT"
            Maneuver.TYPE_TURN_NORMAL_RIGHT -> "TURN_RIGHT"
            Maneuver.TYPE_TURN_SLIGHT_LEFT -> "SLIGHT_LEFT"
            Maneuver.TYPE_TURN_SLIGHT_RIGHT -> "SLIGHT_RIGHT"
            Maneuver.TYPE_TURN_SHARP_LEFT -> "SHARP_LEFT"
            Maneuver.TYPE_TURN_SHARP_RIGHT -> "SHARP_RIGHT"
            Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT -> "RAMP_LEFT"
            Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT -> "RAMP_RIGHT"
            Maneuver.TYPE_FORK_LEFT -> "FORK_LEFT"
            Maneuver.TYPE_FORK_RIGHT -> "FORK_RIGHT"
            Maneuver.TYPE_MERGE_LEFT -> "MERGE_LEFT"
            Maneuver.TYPE_MERGE_RIGHT -> "MERGE_RIGHT"
            Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED -> "MERGE"
            Maneuver.TYPE_U_TURN_LEFT, Maneuver.TYPE_U_TURN_RIGHT -> "U_TURN"
            Maneuver.TYPE_ROUNDABOUT_ENTER_CCW, Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW -> "ROUNDABOUT"
            Maneuver.TYPE_DESTINATION -> "ARRIVE"
            Maneuver.TYPE_DEPART -> "DEPART"
            Maneuver.TYPE_STRAIGHT -> "STRAIGHT"
            else -> "TYPE_$type"
        }
    }
}

enum class LoopDetectorProfile(
    val label: String,
    val shortLabel: String,
    val unidenModel: UnidenDetectorModel?,
    val deviceName: String?,
    val wireKey: String
) {
    R8W("R8W", "R8W", UnidenDetectorModel.R8, "Uniden R8W (Loop)", "R8W"),
    R4W("R4W", "R4W", UnidenDetectorModel.R4, "Uniden R4W (Loop)", "R4W"),
    R9W("R9W", "R9W", UnidenDetectorModel.R9, "Uniden R9W (Loop)", "R9W"),
    V1_GEN2("V1 Gen2", "V1 Gen2", null, "Valentine One V1 Gen2 (Loop)", "V1_GEN2"),
    STANDALONE_GPS("Standalone GPS", "STANDALONE GPS", null, null, "STANDALONE_GPS");

    val supportsDirectionalArrows: Boolean
        get() = when (this) {
            R8W, R9W, V1_GEN2 -> true
            R4W, STANDALONE_GPS -> false
        }

    val isUnidenProfile: Boolean
        get() = unidenModel != null

    companion object {
        /** Source-compatible aliases preserving pre-11.15.1 callers & unit tests. */
        val R8: LoopDetectorProfile get() = R8W
        val R4: LoopDetectorProfile get() = R4W
        val R9: LoopDetectorProfile get() = R9W

        fun fromWireName(raw: String?): LoopDetectorProfile? {
            return when (LoopScriptSchema.normalizeDetectorProfile(raw)) {
                "R8W" -> R8W
                "R4W" -> R4W
                "R9W" -> R9W
                "V1_GEN2" -> V1_GEN2
                "STANDALONE_GPS" -> STANDALONE_GPS
                else -> null
            }
        }
    }
}

enum class ReplayBogeyPreset(val label: String) {
    CLEAR_0("Clear (0)"),
    MULTI_3_R8("3-Bogey + Waze + Hotspot"),
    SINGLE_R8("Single Bogey"),
    R4_OMNI("R4 Omni (No-Arrow)"),
    DISCONNECTED_NO_R8("Disconnected (NO R8)")
}

enum class ReplayFaultMode(val label: String) {
    NONE("Nominal"),
    RAPID_COMPOUND_TURNS("Rapid Compound Turns (<350 ft)"),
    BRIEF_REROUTE("Brief Reroute (2.5s)"),
    GPS_DROPOUT("Transverse GPS Dropout (12s)")
}

data class SelfModeReplayState(
    val isRunning: Boolean = false,
    val isSimulationLoopActive: Boolean = false,
    val loopPhaseLabel: String = "Standby",
    val isFreeDrive: Boolean = false,
    val activeFault: ReplayFaultMode = ReplayFaultMode.NONE,
    val faultRemainingSec: Int = 0,
    val bogeyPreset: ReplayBogeyPreset = ReplayBogeyPreset.CLEAR_0,
    val detectorProfile: LoopDetectorProfile = LoopDetectorProfile.R8W,
    val corridorSegmentLabel: String = "Standby",
    val simulatedSpeedMph: Double = 0.0,
    val simulatedAltitudeFeet: Int = 120,
    val stepDistanceLabel: String = "--",
    val killSwitchNotice: String? = null,
    val tickCount: Long = 0L,
    val activeScript: LoopScriptDefinition = LoopScriptSchema.defaultFullCoverageScript(),
    val isCustomScriptImported: Boolean = false,
    val scriptParseWarnings: List<String> = emptyList(),
    val lastImportError: String? = null,
    val activeBeatId: String? = null,
    val activeBeatLabel: String? = null,
    val completedBeatIds: Set<String> = emptySet(),
    val lastLoopbackEvent: String? = null
)

/**
 * Self-contained SYNC 4A bench-test replay engine feeding synthetic NY-9A North -> West 79th St
 * Transverse -> Columbus Ave -> East 84th St corridor telemetry, script-driven 11.15 protocol
 * replay, fault injections, and multi-bogey / Waze / Hotspot bursts through existing [RadarAppState] flows.
 *
 * Includes a strict Real-Drive Safety Kill-Switch that terminates and clears any active replay
 * the instant live device GNSS speed exceeds [REAL_GPS_KILL_SWITCH_MPH] (`5.0 mph`) with a valid
 * finite GNSS fix accuracy (`<= 25 m`), or on process restart.
 */
object SelfModeDriveReplayEngine {

    const val PROVIDER_SIMULATION_REPLAY: String = "sync4a_self_mode_replay"
    const val REAL_GPS_KILL_SWITCH_MPH: Double = 5.0
    const val REAL_GPS_KILL_SWITCH_MAX_ACCURACY_METERS: Float = 25.0f
    internal const val MPS_TO_MPH = 2.23693629
    internal const val MPH_TO_MPS = 0.44704
    internal const val FEET_TO_METERS = 0.3048
    internal const val REPLAY_TICK_MS = 1_000L
    internal const val BRIEF_REROUTE_DURATION_MS = 2_500L
    internal const val GPS_DROPOUT_DURATION_MS = 12_000L
    internal const val RAPID_TURNS_DURATION_MS = 12_000L
    internal const val LOOP_NAV_DURATION_SEC = 150
    internal const val LOOP_FREE_DRIVE_DURATION_SEC = 45
    internal const val LOOP_ARRIVAL_MAX_WAIT_MS = 20_500L

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    internal val _state = MutableStateFlow(SelfModeReplayState())
    val state: StateFlow<SelfModeReplayState> = _state.asStateFlow()

    internal val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    internal fun updateReplayState(newState: SelfModeReplayState) {
        _state.value = newState
        _isRunning.value = newState.isRunning || newState.isSimulationLoopActive
    }

    @Volatile
    internal var replayJob: Job? = null

    @Volatile
    internal var loopJob: Job? = null

    @Volatile
    internal var faultResetJob: Job? = null

    @Volatile
    internal var corridorFrameIndex: Int = 0

    @Volatile
    internal var faultExpiresAtMs: Long = 0L

    @Volatile
    internal var lastValidReplayLocation: Location? = null

    @Volatile
    internal var lastSimulatedSpeedMph: Double = 0.0

    @Volatile
    internal var hasSyntheticThreatOverride: Boolean = false

    internal val loopTrailPoints = mutableListOf<LatLngPoint>()

    @Volatile
    internal var loopDistanceAlongRouteMeters: Double = 0.0

    @Volatile
    internal var freeDriveDistanceAlongPathMeters: Double = 0.0

    @Volatile
    internal var loopActiveStepIndex: Int = 0

    internal val loopWatchdog = TbtStepWatchdog()
    internal val syntheticEncounterTracker = AlertEncounterTracker(
        initialTripSessionId = "self_mode_replay_session"
    )
    private val ephemeralEncounterCommitLock = Any()

    fun isSyntheticReplayActive(): Boolean =
        _state.value.isRunning ||
            _state.value.isSimulationLoopActive ||
            _isRunning.value ||
            RadarAppState.isSimulationLoopActive.value ||
            hasSyntheticThreatOverride

    /**
     * Called on process start (`RadarHudApplication.onCreate`) so replay can never persist across restarts.
     */
    fun resetOnProcessStart() {
        replayJob?.cancel()
        replayJob = null
        loopJob?.cancel()
        loopJob = null
        faultResetJob?.cancel()
        faultResetJob = null
        corridorFrameIndex = 0
        faultExpiresAtMs = 0L
        lastValidReplayLocation = null
        lastSimulatedSpeedMph = 0.0
        hasSyntheticThreatOverride = false
        syntheticEncounterTracker.reset()
        synchronized(loopTrailPoints) {
            loopTrailPoints.clear()
        }
        RadarAppState.updateSimulationLoopActive(false)
        RadarAppState.updateEphemeralSimulationEncounters(emptyList())
        RadarAppState.updateUpcomingRoadControls(emptyList())
        RadarAppState.updateActiveCameraAlert(null)
        RadarAppState.updateDetectorHardwareMuteReason(null)
        RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
        SelfModeLoopScheduler.resetEphemeralLoopAdapter()
        resetEphemeralLiveGaugeAndMotion()
        updateReplayState(SelfModeReplayState())
    }

    /**
     * Real-Drive Safety Kill-Switch: called on every real device GNSS update from [RadarForegroundService].
     * Immediately stops and clears any active synthetic replay or Open Headunit Loop the instant live
     * GNSS speed exceeds `5.0 mph` AND the fix reports an explicitly valid finite accuracy (`0 < acc <= 25 m`)
     * so unverified or noisy indoor desk fixes never falsely abort stationary testing.
     */
    fun onLiveDeviceGnssLocation(location: Location): Boolean {
        if (!isSyntheticReplayActive()) return false
        val hasValidAccuracy = location.hasAccuracy() &&
            location.accuracy.isFinite() &&
            location.accuracy > 0f &&
            location.accuracy <= REAL_GPS_KILL_SWITCH_MAX_ACCURACY_METERS
        if (!hasValidAccuracy) return false
        val liveSpeedMph = if (location.hasSpeed() && location.speed.isFinite()) {
            location.speed * MPS_TO_MPH
        } else {
            0.0
        }
        if (liveSpeedMph > REAL_GPS_KILL_SWITCH_MPH) {
            val notice = String.format(
                Locale.US,
                "Safety Kill-Switch tripped: live GNSS %.1f mph > %.0f mph (±%.0fm)",
                liveSpeedMph,
                REAL_GPS_KILL_SWITCH_MPH,
                location.accuracy
            )
            if (_state.value.isSimulationLoopActive || RadarAppState.isSimulationLoopActive.value) {
                stopOpenHeadunitLoop(killSwitchReason = notice)
            } else {
                stopReplay(killSwitchReason = notice)
            }
            return true
        }
        return false
    }

    fun toggleOpenHeadunitLoop() = SelfModeLoopScheduler.toggleOpenHeadunitLoop()

    fun startOpenHeadunitLoop() = SelfModeLoopScheduler.startOpenHeadunitLoop()

    fun stopOpenHeadunitLoop(killSwitchReason: String? = null) =
        SelfModeLoopScheduler.stopOpenHeadunitLoop(killSwitchReason)

    fun setLoopDetectorProfile(profile: LoopDetectorProfile) =
        SelfModeLoopScheduler.setLoopDetectorProfile(profile)

    fun importLoopScriptJson(rawJson: String): LoopParseOutcome =
        SelfModeLoopScheduler.importLoopScriptJson(rawJson)

    fun resetLoopScriptToDefault() =
        SelfModeLoopScheduler.resetLoopScriptToDefault()

    fun setLoopActionEnabled(actionId: String, enabled: Boolean) =
        SelfModeLoopScheduler.setLoopActionEnabled(actionId, enabled)

    fun skipToNextBeat() =
        SelfModeLoopScheduler.skipToNextBeat()

    /**
     * Intercepts interactive detector commands (`DisarmLaserJammer`, `Mute`, `Unmute`) during an
     * active simulation loop and feeds simulated RX confirmations back into the ephemeral adapter.
     * Safety invariant: one-way disarm only — no outbound re-arm command exists anywhere.
     */
    fun handleSimulatedDetectorCommand(command: DetectorCommand): Boolean =
        SelfModeLoopScheduler.handleSimulatedDetectorCommand(command)

    fun startReplay() = SelfModeLoopScheduler.startReplay()

    fun stopReplay(killSwitchReason: String? = null) =
        SelfModeLoopScheduler.stopReplay(killSwitchReason)

    fun toggleFreeDrive() = SelfModeLoopScheduler.toggleFreeDrive()

    fun triggerRapidCompoundTurns() = SelfModeLoopScheduler.triggerRapidCompoundTurns()

    fun triggerBriefReroute() = SelfModeLoopScheduler.triggerBriefReroute()

    fun triggerTransverseGpsDropout() = SelfModeLoopScheduler.triggerTransverseGpsDropout()

    fun triggerMultiBogeyWazeHotspotBurst() {
        applyBogeyPreset(ReplayBogeyPreset.MULTI_3_R8)
    }

    fun applyBogeyPreset(preset: ReplayBogeyPreset) {
        val nowMs = System.currentTimeMillis()
        val anchor = lastValidReplayLocation
            ?: RadarAppState.currentLocation.value
            ?: buildReplayLocation(SelfModeCorridorFixtures.corridorKeyframes.first(), nowMs, 6.5f)
        val anchorPt = LatLngPoint(anchor.latitude, anchor.longitude)
        val headingDeg = if (anchor.hasBearing()) anchor.bearing.toDouble() else 28.0
        val wasReplayOrThreatActive = isSyntheticReplayActive()
        hasSyntheticThreatOverride = preset != ReplayBogeyPreset.CLEAR_0

        SelfModeCorridorFixtures.applyBogeyPresetPayload(
            preset = preset,
            anchorPt = anchorPt,
            headingDeg = headingDeg,
            nowMs = nowMs
        )
        // Closing an active synthetic preset commits its finalized peak-signal encounter once.
        if (preset == ReplayBogeyPreset.CLEAR_0 && wasReplayOrThreatActive && syntheticEncounterTracker.hasActiveSession()) {
            val weakThreshold = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
            syntheticEncounterTracker.forceFlush(weakSignalThresholdTen = weakThreshold)
                ?.let(::commitFinalizedSyntheticEncounter)
        }
        _state.value = _state.value.copy(bogeyPreset = preset)
    }

    internal fun emitCorridorTick(nowMs: Long = System.currentTimeMillis()) {
        val currentState = _state.value
        val frame = interpolateLoopCorridorPose(corridorFrameIndex.coerceIn(0, LOOP_NAV_DURATION_SEC - 1))
        val activeFault = currentState.activeFault
        val remainingFaultSec = if (activeFault != ReplayFaultMode.NONE && faultExpiresAtMs > nowMs) {
            (((faultExpiresAtMs - nowMs) + 999L) / 1000L).toInt().coerceAtLeast(1)
        } else {
            0
        }

        val isGpsDropout = activeFault == ReplayFaultMode.GPS_DROPOUT
        val accuracyMeters = if (isGpsDropout) 48.0f else 6.5f
        val location = buildReplayLocation(frame, nowMs, accuracyMeters)
        if (!isGpsDropout) {
            lastValidReplayLocation = location
        }
        lastSimulatedSpeedMph = frame.speedMph

        // 1. Publish Location, Road, Speed Limit, Free-Drive Info, and Altitude
        RadarAppState.updateLocation(location)
        RadarAppState.updateCurrentRoadName(frame.currentRoad)
        RadarAppState.updateSpeedLimitMph(frame.speedLimitMph)
        RadarAppState.updateFreeDriveLocationInfo(
            FreeDriveLocationInfo(
                streetName = frame.currentRoad,
                city = "New York",
                state = "NY",
                altitudeFeet = if (isGpsDropout) null else frame.altitudeFeet,
                updatedAtMs = nowMs
            )
        )

        val currentGauge = RadarAppState.telemetryGaugeState.value
        val altMeters = frame.altitudeFeet * FEET_TO_METERS
        RadarAppState.updateTelemetryGaugeState(
            currentGauge.copy(
                currentAltitudeMeters = if (isGpsDropout) currentGauge.currentAltitudeMeters else altMeters,
                isAltitudeLocked = !isGpsDropout,
                sensorsActive = true,
                isSessionIdle = false
            )
        )

        // 2. Handle Transverse GPS Dropout fault state vs. nominal GNSS
        if (isGpsDropout) {
            val elapsedLossMs = (GPS_DROPOUT_DURATION_MS - (faultExpiresAtMs - nowMs).coerceAtLeast(0L)).coerceAtLeast(0L)
            RadarAppState.updateDeadReckoningState(
                DeadReckoningState(
                    isActive = true,
                    isReconciling = false,
                    isRouteSnapped = !currentState.isFreeDrive,
                    elapsedMs = elapsedLossMs,
                    imputedDistanceMeters = (elapsedLossMs / 1000.0) * (frame.speedMph * MPH_TO_MPS),
                    speedMps = frame.speedMph * MPH_TO_MPS,
                    speedSource = "SYNC 4A Replay DR"
                )
            )
            RadarAppState.updateGpsLossMuteState(
                GpsLossMuteState(
                    isGpsLost = true,
                    isMutedForGpsLoss = true,
                    entryLat = frame.lat,
                    entryLng = frame.lng,
                    entryRoadName = "W 79th St Transverse",
                    lostSinceMs = (faultExpiresAtMs - GPS_DROPOUT_DURATION_MS).coerceAtLeast(0L)
                )
            )
        } else {
            if (RadarAppState.deadReckoningState.value.isActive) {
                RadarAppState.updateDeadReckoningState(DeadReckoningState())
            }
            if (RadarAppState.gpsLossMuteState.value.isGpsLost) {
                RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
            }
        }

        // 3. Publish Guided Route / Fault Preview vs. Free-Drive
        var stepDistLabel = "--"
        if (currentState.isFreeDrive) {
            if (RadarAppState.activeDestination.value != null) {
                RadarAppState.updateActiveDestination(null)
                RadarAppState.updateNavStepPreview(null)
            }
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Self-Mode Free-Drive")
        } else {
            val activePlan = if (activeFault == ReplayFaultMode.RAPID_COMPOUND_TURNS) {
                SelfModeCorridorFixtures.rapidCompoundPlan
            } else {
                SelfModeCorridorFixtures.corridorRoutePlan
            }
            val activeStepIdx = if (activeFault == ReplayFaultMode.RAPID_COMPOUND_TURNS) 0 else frame.stepIndex

            if (RadarAppState.activeDestination.value?.placeId != SelfModeCorridorFixtures.ny9aDestination.placeId) {
                RadarAppState.updateActiveDestination(SelfModeCorridorFixtures.ny9aDestination)
            }
            RadarAppState.updateRoutePoints(activePlan.points)
            RadarAppState.updateRouteAlternatives(listOf(activePlan), 0)
            RadarAppState.updateActiveRouteStepState(activePlan, activeStepIdx)

            val preview = when (activeFault) {
                ReplayFaultMode.RAPID_COMPOUND_TURNS -> SelfModeCorridorFixtures.buildRapidCompoundPreview()
                ReplayFaultMode.BRIEF_REROUTE -> NavStepPreview(
                    instruction = "Recalculating route...",
                    roadName = frame.maneuverRoad,
                    distanceMeters = frame.stepDistanceMeters,
                    remainingMeters = frame.remainingMeters,
                    remainingSeconds = frame.remainingSeconds,
                    maneuverDirection = frame.maneuverDirection,
                    isRecalculating = true,
                    routingProvider = "SYNC 4A Self-Mode Replay",
                    stepInitialDistanceMeters = maxOf(frame.stepDistanceMeters, 150),
                    laneGuidance = frame.laneGuidance,
                    exitNumber = frame.exitNumber,
                    isHighwayRoad = frame.isHighway,
                    nextStep = frame.nextStep
                )
                else -> NavStepPreview(
                    instruction = frame.instruction,
                    roadName = frame.maneuverRoad,
                    distanceMeters = frame.stepDistanceMeters,
                    remainingMeters = frame.remainingMeters,
                    remainingSeconds = frame.remainingSeconds,
                    maneuverDirection = frame.maneuverDirection,
                    isRecalculating = false,
                    routingProvider = "SYNC 4A Self-Mode Replay",
                    stepInitialDistanceMeters = maxOf(frame.stepDistanceMeters, 150),
                    laneGuidance = frame.laneGuidance,
                    exitNumber = frame.exitNumber,
                    isHighwayRoad = frame.isHighway,
                    nextStep = frame.nextStep
                )
            }
            RadarAppState.updateNavStepPreview(preview)
            RadarAppState.updateActiveNavigationState(
                ActiveNavigationState.fromPreviewAndPlan(
                    destination = SelfModeCorridorFixtures.ny9aDestination,
                    plan = activePlan,
                    stepIndex = activeStepIdx,
                    preview = preview,
                    currentRoad = frame.currentRoad,
                    isRerouting = preview.isRecalculating,
                    nowEpochMs = nowMs
                )
            )
            RadarAppState.updateNavSdkStatus(
                NavSdkStatus.NAVIGATING,
                if (preview.isRecalculating) "Recalculating (Self-Mode Replay)..." else "Self-Mode Replay -> ${SelfModeCorridorFixtures.ny9aDestination.name}"
            )
            stepDistLabel = ThreatDistanceFormatter.formatDistanceMeters(preview.distanceMeters.toDouble())

            // When testing on phone without an Android Auto head-unit connected, evaluate the exact
            // ClusterNavigationController gate & native Trip builder locally so the Packet Mirror ticks at 1 Hz.
            if (!RadarAppState.carSessionActive.value) {
                emitBenchClusterPacketPreview(
                    destination = SelfModeCorridorFixtures.ny9aDestination,
                    step = preview,
                    currentRoad = frame.currentRoad,
                    speedMps = frame.speedMph * MPH_TO_MPS,
                    activePlan = activePlan,
                    nowMs = nowMs
                )
            }
        }

        // Keep Multi-Bogey TTL alive during active replay
        if (currentState.bogeyPreset == ReplayBogeyPreset.MULTI_3_R8) {
            refreshMultiBogeyTimestamps(nowMs)
        }

        updateReplayState(
            _state.value.copy(
                corridorSegmentLabel = if (isGpsDropout) "W 79th Transverse • GPS LOST" else frame.segmentLabel,
                simulatedSpeedMph = frame.speedMph,
                simulatedAltitudeFeet = frame.altitudeFeet,
                stepDistanceLabel = stepDistLabel,
                faultRemainingSec = remainingFaultSec,
                tickCount = _state.value.tickCount + 1L
            )
        )
    }

    internal fun emitBenchClusterPacketPreview(
        destination: RouteDestination,
        step: NavStepPreview,
        currentRoad: String,
        speedMps: Double,
        activePlan: OpenRoutePlan,
        nowMs: Long
    ) {
        runCatching {
            val settings = RadarAppState.settings.value
            val effectiveMode = EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP
            val includeManeuver = !step.isRecalculating
            val trip = ClusterNavigationController.buildNativeTrip(
                destination = destination,
                step = step,
                currentRoadName = currentRoad,
                currentSpeedMps = speedMps,
                nowEpochMs = nowMs,
                includeManeuverStep = includeManeuver,
                activeRoutePlan = activePlan,
                useMetricUnits = settings.useMetricUnits
            )
            ClusterPacketMirrorBus.publishFromClusterController(
                trip = trip,
                effectiveEmissionMode = effectiveMode,
                includeManeuverStep = includeManeuver,
                nowEpochMs = nowMs,
                sourceLabel = "Self-Mode Mirror (Phone Bench)"
            )
        }.onFailure { err ->
            CrashRingBuffer.recordBoundaryException("REPLAY_CLUSTER_MIRROR", err)
        }
    }

    internal fun refreshMultiBogeyTimestamps(nowMs: Long) {
        val currentBogeys = RadarAppState.activeTrackedBogeys.value
        if (currentBogeys.isEmpty()) return
        currentBogeys.forEach { bogey ->
            RadarAppState.upsertTrackedBogey(bogey.copy(lastSeenMs = nowMs), nowMs = nowMs, ttlMs = 30_000L)
        }
    }

    internal fun clearSyntheticRadarAndThreats(disconnectDetector: Boolean) {
        val nowMs = System.currentTimeMillis()
        if (disconnectDetector) {
            // Replay is stopping completely: discard any in-progress session without polluting heatmap.
            syntheticEncounterTracker.reset()
        } else if (syntheticEncounterTracker.hasActiveSession()) {
            val weakThreshold = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
            syntheticEncounterTracker.forceFlush(weakSignalThresholdTen = weakThreshold)
                ?.let(::commitFinalizedSyntheticEncounter)
        }
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
        RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
        RadarAppState.updateActiveHotspotAlert(null)
        RadarAppState.updateUpcomingRoadControls(emptyList())
        RadarAppState.updateActiveCameraAlert(null)
        RadarAppState.updateDetectorHardwareMuteReason(null)
        if (disconnectDetector) {
            RadarAppState.updateLaserJammerState(LaserJammerState.NONE)
            RadarAppState.setWasDetectorConnectedThisSession(false)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
        }
    }

    /**
     * Commits a single finalized synthetic encounter (pinned at its peak-signal coordinate after
     * its alert session closes) into [RadarAppState.ephemeralSimulationEncounters].
     */
    internal fun commitFinalizedSyntheticEncounter(completed: AlertEncounter) {
        if (!AlertEncounterTracker.isHeatmapEligible(completed)) return
        synchronized(ephemeralEncounterCommitLock) {
            val current = RadarAppState.ephemeralSimulationEncounters.value
            if (current.any { it.id == completed.id }) return
            val updated = (current + completed).takeLast(64)
            RadarAppState.updateEphemeralSimulationEncounters(updated)
        }
    }

    internal fun resetEphemeralLiveGaugeAndMotion() {
        TelemetryRenderDataHub.clearLiveGForceMotion()
        TelemetryRenderDataHub.clearElevationBucket(TelemetryTripMode.LIVE)
        val currentGauge = RadarAppState.telemetryGaugeState.value
        RadarAppState.updateTelemetryGaugeState(
            currentGauge.copy(
                currentLateralG = 0.0,
                currentLongitudinalG = 0.0,
                currentCombinedG = 0.0,
                hasGForceSignal = true,
                liveBucket = TelemetryGaugeBucket(),
                // Preserve persistent trip1Bucket & trip2Bucket completely untouched!
                trip1Bucket = currentGauge.trip1Bucket,
                trip2Bucket = currentGauge.trip2Bucket,
                liveAutoClearDeadlineMs = null,
                liveAutoClearReason = null
            )
        )
    }

    /**
     * Interpolates a smooth 1 Hz vehicle pose directly along the active [RadarAppState.routePoints]
     * polyline (or [SelfModeCorridorFixtures.corridorRoutePlan] fallback) by advancing arc-length
     * (`speedMps * dtSeconds`), computing a `12m` lookahead road-aligned forward bearing, and
     * deterministically advancing [loopActiveStepIndex] whenever remaining distance to the current
     * maneuver vertex drops below `25 m` (`~82 ft`) or projected polyline progress passes that step's
     * cumulative `routeOffsetMeters`.
     *
     * Never parks or clamps at intermediate turn vertices, and locks surface-street segments
     * (`W 79th St Transverse`, `Columbus Ave`, `E 84th St`) to realistic urban speeds (`15–30 mph`)
     * and the active street's posted speed limit (`25 mph`).
     */
    internal fun interpolateLoopCorridorPose(sec: Int): CorridorKeyframe {
        val clampedSec = sec.coerceIn(0, LOOP_NAV_DURATION_SEC - 1)
        val activePoly = RadarAppState.routePoints.value.takeIf { it.size >= 2 }
            ?: SelfModeCorridorFixtures.corridorRoutePlan.points
        val totalRouteMeters = SelfModeCorridorFixtures.totalCorridorDistanceMeters.toDouble().coerceAtLeast(100.0)

        if (clampedSec == 0) {
            loopDistanceAlongRouteMeters = 0.0
            loopActiveStepIndex = 0
            loopWatchdog.reset()
        }

        val isCurrentlyOnHighwaySegment = loopActiveStepIndex == 0 &&
            loopDistanceAlongRouteMeters < (SelfModeCorridorFixtures.step0OffsetMeters.toDouble() - 25.0) &&
            clampedSec < 45

        val (rawSpeedMph, preliminaryLimitMph) = SelfModeCorridorFixtures.resolveSegmentSpeedAndLimit(
            clampedSec = clampedSec,
            isCurrentlyOnHighwaySegment = isCurrentlyOnHighwaySegment
        )

        val dtSeconds = 1.0
        val speedMps = (rawSpeedMph * MPH_TO_MPS).coerceAtLeast(1.0)

        // Advance continuously by arc-length (`speedMps * dtSeconds`) along the active route polyline
        // without per-leg vertex caps so the avatar never stalls or freezes at intermediate turns.
        if (clampedSec > 0) {
            val rawArcStepMeters = speedMps * dtSeconds
            val remainingRouteMeters = (totalRouteMeters - loopDistanceAlongRouteMeters).coerceAtLeast(0.0)
            val remainingTicks = (LOOP_NAV_DURATION_SEC - clampedSec).coerceAtLeast(1)
            val paceMetersPerTick = remainingRouteMeters / remainingTicks.toDouble()
            val advanceMeters = (0.55 * rawArcStepMeters + 0.45 * paceMetersPerTick).coerceAtLeast(4.5)
            loopDistanceAlongRouteMeters = (loopDistanceAlongRouteMeters + advanceMeters)
                .coerceIn(0.0, totalRouteMeters)
        }

        // Sample exact road-snapped position and 12m lookahead forward bearing directly from activePoly
        val sample = SelfModeCorridorFixtures.samplePolylineAtDistance(
            points = activePoly,
            distanceAlongMeters = loopDistanceAlongRouteMeters,
            lookaheadMeters = 12.0
        )

        // Deterministic Step Progression: evaluate distance to current maneuver vertex + cumulative route offset
        val steps = SelfModeCorridorFixtures.corridorRoutePlan.steps
        var currentIdx = if (steps.isEmpty()) 0 else loopActiveStepIndex.coerceIn(0, steps.lastIndex)
        while (currentIdx < steps.lastIndex) {
            val candidateStep = steps.getOrNull(currentIdx) ?: break
            val stepVertex = LatLngPoint(candidateStep.maneuverLat, candidateStep.maneuverLng)
            val vertexDistMeters = com.example.sabre.AheadFilter.haversineMeters(sample.point, stepVertex)
            val offsetRemainingMeters = candidateStep.routeOffsetMeters.toDouble() - sample.distanceAlongMeters
            val effectiveDistToStep = if (candidateStep.routeOffsetMeters > 0) {
                min(vertexDistMeters, offsetRemainingMeters.coerceAtLeast(0.0))
            } else {
                vertexDistMeters
            }
            val nextCandidate = steps.getOrNull(currentIdx + 1)
            val nextVertexDist = nextCandidate?.let {
                com.example.sabre.AheadFilter.haversineMeters(sample.point, LatLngPoint(it.maneuverLat, it.maneuverLng))
            } ?: Double.MAX_VALUE

            val nextLegBearing = TbtStepWatchdog.computeNextLegBearingDeg(SelfModeCorridorFixtures.corridorRoutePlan, currentIdx)
            val currentLegBearing = sample.bearingDeg.toDouble()
            val watchdogAction = loopWatchdog.evaluateStep(
                stepIndex = currentIdx,
                totalSteps = steps.size,
                distanceToManeuverMeters = effectiveDistToStep,
                distanceToNextManeuverMeters = nextVertexDist,
                speedMph = rawSpeedMph,
                vehicleBearingDeg = sample.bearingDeg.toDouble(),
                nextLegBearingDeg = nextLegBearing,
                currentLegBearingDeg = currentLegBearing,
                nowMs = System.currentTimeMillis(),
                projectedProgressMeters = sample.distanceAlongMeters,
                stepCumulativeOffsetMeters = candidateStep.routeOffsetMeters.toDouble()
            )
            val shouldAdvanceFromWatchdog =
                watchdogAction is TbtWatchdogAction.ForceAdvanceNextStep ||
                watchdogAction is TbtWatchdogAction.ClearPassedManeuver
            if (
                shouldAdvanceFromWatchdog ||
                vertexDistMeters < 25.0 ||
                offsetRemainingMeters < 25.0
            ) {
                currentIdx = (currentIdx + 1).coerceAtMost(steps.lastIndex)
                loopActiveStepIndex = currentIdx
            } else {
                break
            }
        }

        val activeStep = steps.getOrNull(currentIdx) ?: OpenRouteStep(
            instruction = "Arrive at ${SelfModeCorridorFixtures.ny9aDestination.name}",
            roadName = "E 84th St",
            maneuverLat = SelfModeCorridorFixtures.ny9aDestination.lat,
            maneuverLng = SelfModeCorridorFixtures.ny9aDestination.lng,
            distanceMeters = 5,
            durationSeconds = 1,
            maneuverDirection = ManeuverDirection.ARRIVE,
            routeOffsetMeters = sample.totalLengthMeters.roundToInt()
        )
        val nextStepModel = steps.getOrNull(currentIdx + 1)
            ?.takeIf { it != activeStep && !ActiveNavigationState.isDuplicateManeuverSlot(it, activeStep) }
        val fixedNextLegDistanceMeters = if (nextStepModel != null) {
            ActiveNavigationState.resolveFixedLegDistanceMeters(steps, currentIdx + 1)
        } else {
            0
        }

        // Enforce strict surface-street speed (15-30 mph) and speed limit (25 mph) lock whenever on stepIndex >= 1
        val isSurfaceStreetStep = currentIdx >= 1 || !activeStep.isHighwayApproach
        val speedMph = if (isSurfaceStreetStep) {
            rawSpeedMph.coerceIn(15.0, 30.0)
        } else {
            rawSpeedMph
        }
        val speedLimitMph = if (isSurfaceStreetStep) {
            25
        } else {
            preliminaryLimitMph
        }

        val stepRemainingMeters = (activeStep.routeOffsetMeters.toDouble() - sample.distanceAlongMeters)
            .roundToInt()
            .coerceAtLeast(if (steps.isEmpty() || currentIdx == steps.lastIndex) 5 else 15)
        val totalRemainingMeters = (sample.totalLengthMeters - sample.distanceAlongMeters)
            .roundToInt()
            .coerceAtLeast(stepRemainingMeters)
        val remainingSec = (LOOP_NAV_DURATION_SEC - clampedSec).coerceAtLeast(1)

        // Smooth elevation profile across NY-9A (118-138 ft) -> W 79th St (144-156 ft) -> Columbus/E 84th (160-172 ft)
        val baseAlt = (122.0 + 44.0 * (sample.distanceAlongMeters / sample.totalLengthMeters.coerceAtLeast(1.0)) +
            8.0 * sin(clampedSec * 0.16)).roundToInt()

        return CorridorKeyframe(
            segmentLabel = SelfModeCorridorFixtures.resolveSegmentLabel(currentIdx),
            currentRoad = SelfModeCorridorFixtures.resolveCurrentRoadName(currentIdx, sample.segmentIndex),
            lat = sample.point.lat,
            lng = sample.point.lng,
            bearingDeg = sample.bearingDeg,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            altitudeFeet = baseAlt,
            stepIndex = currentIdx,
            instruction = activeStep.instruction,
            maneuverRoad = activeStep.roadName,
            stepDistanceMeters = stepRemainingMeters,
            remainingMeters = totalRemainingMeters,
            remainingSeconds = remainingSec,
            maneuverDirection = activeStep.maneuverDirection,
            exitNumber = activeStep.exitNumber,
            isHighway = activeStep.isHighwayApproach,
            laneGuidance = SelfModeCorridorFixtures.resolveLaneOptions(currentIdx),
            nextStep = nextStepModel?.let { next ->
                NextNavStepPreview(
                    instruction = next.instruction,
                    roadName = next.roadName,
                    distanceMeters = fixedNextLegDistanceMeters,
                    maneuverDirection = next.maneuverDirection,
                    exitNumber = next.exitNumber
                )
            }
        )
    }

    internal fun recordEphemeralLoopStepTelemetry(
        lat: Double,
        lng: Double,
        speedMph: Double,
        bearingDeg: Float,
        altitudeFeet: Int,
        isGpsDropout: Boolean,
        elapsedCycleSec: Int,
        activeDestinationName: String?,
        radarHitsCount: Int,
        hazardHitsCount: Int,
        nowMs: Long
    ) {
        val currentPt = LatLngPoint(lat, lng)
        val segmentsSnapshot: List<RenderedBreadcrumbSegment>
        val trailCopy: List<LatLngPoint>
        synchronized(loopTrailPoints) {
            val prevPt = loopTrailPoints.lastOrNull()
            if (prevPt == null || com.example.sabre.AheadFilter.haversineMeters(prevPt, currentPt) >= 3.5) {
                loopTrailPoints.add(currentPt)
            }
            trailCopy = loopTrailPoints.toList()
            segmentsSnapshot = if (loopTrailPoints.size >= 2) {
                buildList(loopTrailPoints.size - 1) {
                    for (i in 0 until loopTrailPoints.lastIndex) {
                        val p0 = loopTrailPoints[i]
                        val p1 = loopTrailPoints[i + 1]
                        add(
                            RenderedBreadcrumbSegment(
                                startLat = p0.lat,
                                startLng = p0.lng,
                                endLat = p1.lat,
                                endLng = p1.lng,
                                tripCount = 1,
                                lastRecordedAtMs = nowMs
                            )
                        )
                    }
                }
            } else {
                emptyList()
            }
        }
        RadarAppState.updateBreadcrumbs7Day(segmentsSnapshot, segmentsSnapshot.size)

        // Ephemeral active trip telemetry for the top-right SESSION card
        val prevSpeed = lastSimulatedSpeedMph
        lastSimulatedSpeedMph = speedMph
        val prevActive = RadarAppState.activeTrip.value
        val stepMeters = (speedMph * MPH_TO_MPS).coerceAtLeast(0.0)
        val totalDistMeters = if (elapsedCycleSec == 0) 0.0 else (prevActive.distanceMeters + stepMeters)
        val avgMph = if (elapsedCycleSec <= 0) speedMph else {
            ((totalDistMeters / 1609.344) / (elapsedCycleSec.coerceAtLeast(1) / 3600.0)).coerceIn(8.0, 62.0)
        }
        val maxMph = if (elapsedCycleSec == 0) speedMph else max(prevActive.maxSpeedMph, speedMph)
        RadarAppState.updateActiveTrip(
            ActiveTripTelemetry(
                isActive = true,
                startedAtMs = nowMs - elapsedCycleSec * 1000L,
                distanceMeters = totalDistMeters,
                averageSpeedMph = avgMph,
                maxSpeedMph = maxMph,
                radarAlertsCount = radarHitsCount,
                hazardAlertsCount = hazardHitsCount,
                speedTrapsCount = hazardHitsCount,
                destinationName = activeDestinationName,
                radarBandCounts = if (radarHitsCount > 0) mapOf(RadarBand.KA to radarHitsCount) else emptyMap(),
                completedRoutePoints = trailCopy
            )
        )

        // Ephemeral Live (L) G-Force comet tail + Altimeter profile animation (Trip 1 / Trip 2 untouched!)
        val accelDeltaMph = (speedMph - prevSpeed).coerceIn(-12.0, 12.0)
        val longG = (accelDeltaMph * 0.038 + 0.06 * sin(elapsedCycleSec * 0.45)).toFloat().coerceIn(-0.65f, 0.65f)
        val latG = (0.18 * sin(elapsedCycleSec * 0.35) + (if (bearingDeg > 60f) 0.14 else -0.06)).toFloat().coerceIn(-0.75f, 0.75f)
        val combinedG = hypot(latG.toDouble(), longG.toDouble()).toFloat()

        // Push 4 sub-samples across the trail buffer so the G-force comet tail is silky smooth
        for (sub in 3 downTo 0) {
            val sampleTs = nowMs - sub * 180L
            val subScale = 1f - sub * 0.08f
            TelemetryRenderDataHub.recordGForceSample(
                latG = latG * subScale,
                longG = longG * subScale,
                combinedG = combinedG * subScale,
                timestampMs = sampleTs
            )
        }

        val currentGauge = RadarAppState.telemetryGaugeState.value
        val altMeters = altitudeFeet * FEET_TO_METERS
        if (!isGpsDropout) {
            TelemetryRenderDataHub.elevationBufferFor(TelemetryTripMode.LIVE).append(altMeters.toFloat())
            TelemetryRenderDataHub.notifyListeners()
        }

        val prevLive = currentGauge.liveBucket
        val prevLatAlt = prevLive.latestAltitudeMeters
        val climbDelta = if (!isGpsDropout && prevLatAlt != null && altMeters > prevLatAlt) altMeters - prevLatAlt else 0.0
        val descentDelta = if (!isGpsDropout && prevLatAlt != null && altMeters < prevLatAlt) prevLatAlt - altMeters else 0.0
        val updatedLiveBucket = prevLive.copy(
            peakCombinedG = max(prevLive.peakCombinedG, combinedG.toDouble()),
            peakLateralG = max(prevLive.peakLateralG, abs(latG).toDouble()),
            peakLeftG = if (latG < 0f) max(prevLive.peakLeftG, abs(latG).toDouble()) else prevLive.peakLeftG,
            peakRightG = if (latG > 0f) max(prevLive.peakRightG, latG.toDouble()) else prevLive.peakRightG,
            peakAccelG = if (longG > 0f) max(prevLive.peakAccelG, longG.toDouble()) else prevLive.peakAccelG,
            peakBrakeG = if (longG < 0f) max(prevLive.peakBrakeG, abs(longG).toDouble()) else prevLive.peakBrakeG,
            startAltitudeMeters = prevLive.startAltitudeMeters ?: if (!isGpsDropout) altMeters else null,
            latestAltitudeMeters = if (!isGpsDropout) altMeters else prevLive.latestAltitudeMeters,
            minAltitudeMeters = if (!isGpsDropout) {
                prevLive.minAltitudeMeters?.let { min(it, altMeters) } ?: altMeters
            } else {
                prevLive.minAltitudeMeters
            },
            maxAltitudeMeters = if (!isGpsDropout) {
                prevLive.maxAltitudeMeters?.let { max(it, altMeters) } ?: altMeters
            } else {
                prevLive.maxAltitudeMeters
            },
            totalClimbMeters = prevLive.totalClimbMeters + climbDelta,
            totalDescentMeters = prevLive.totalDescentMeters + descentDelta,
            gSampleCount = prevLive.gSampleCount + 1,
            altSampleCount = if (!isGpsDropout) prevLive.altSampleCount + 1 else prevLive.altSampleCount,
            lastUpdatedMs = nowMs
        )

        RadarAppState.updateTelemetryGaugeState(
            currentGauge.copy(
                currentLateralG = latG.toDouble(),
                currentLongitudinalG = longG.toDouble(),
                currentCombinedG = combinedG.toDouble(),
                hasGForceSignal = true,
                currentAltitudeMeters = if (isGpsDropout) currentGauge.currentAltitudeMeters else altMeters,
                isAltitudeLocked = !isGpsDropout,
                sensorsActive = true,
                isSessionIdle = false,
                liveBucket = updatedLiveBucket,
                // Strict Ephemeral Safeguard: keep persistent Trip 1 and Trip 2 buckets frozen
                trip1Bucket = currentGauge.trip1Bucket,
                trip2Bucket = currentGauge.trip2Bucket
            )
        )
    }

    internal fun recomputeUnifiedThreats(
        carPoint: LatLngPoint,
        headingDeg: Double,
        activeRadar: UnidenAlert?,
        aheadAlerts: List<RoadAlert>,
        upcomingHotspot: UpcomingHotspotAlert?,
        nowMs: Long
    ) {
        val settings = RadarAppState.settings.value
        val synthLocation = Location(PROVIDER_SIMULATION_REPLAY).apply {
            latitude = carPoint.lat
            longitude = carPoint.lng
            bearing = headingDeg.toFloat()
            speed = (lastSimulatedSpeedMph * MPH_TO_MPS).toFloat()
            time = nowMs
        }
        // Hold active synthetic Ka/K/MRCD alert sessions in AlertEncounterTracker until close,
        // committing only the finalized peak-signal encounter once the threat window ends.
        val finalizedSynthetic = syntheticEncounterTracker.onAlertPacket(
            alert = activeRadar?.takeIf { !it.isMuted },
            location = synthLocation,
            speedMph = lastSimulatedSpeedMph,
            speedLimitMph = RadarAppState.speedLimitMph.value,
            roadName = RadarAppState.currentRoadName.value.orEmpty(),
            sabreAlerts = aheadAlerts,
            nowMs = nowMs,
            weakSignalThresholdTen = settings.heatmapWeakSignalThresholdTen
        )
        if (finalizedSynthetic != null) {
            commitFinalizedSyntheticEncounter(finalizedSynthetic)
        }

        val state = ActiveThreatResolver.resolve(
            carPoint = carPoint,
            carHeadingDeg = headingDeg,
            activeRadar = activeRadar,
            aheadAlerts = aheadAlerts,
            dismissedAlertIds = RadarAppState.dismissedSabreIds.value,
            dismissedHotspotIds = RadarAppState.dismissedHotspotIds.value,
            trafficIncidents = emptyList(),
            upcomingHotspot = upcomingHotspot,
            clusters = upcomingHotspot?.let { listOf(it.cluster) } ?: emptyList(),
            recentR8Telemetry = emptyList(),
            aircraftTargets = RadarAppState.aircraftTargets.value,
            routePoints = RadarAppState.routePoints.value,
            speedMph = lastSimulatedSpeedMph,
            speedLimitMph = RadarAppState.speedLimitMph.value,
            alertThresholdMiles = maxOf(settings.alertThresholdMiles.toDouble(), 2.0),
            settings = settings,
            nowMs = nowMs,
            mutedRemainingProvider = { alertId, _ ->
                maxOf(
                    RadarAppState.remainingAlertMuteSeconds(alertId, nowMs),
                    RadarAppState.remainingInstantMuteSeconds(nowMs),
                    RadarAppState.remainingManualMuteSeconds(nowMs)
                )
            }
        )
        RadarAppState.updateActiveThreatUiState(state)
    }

    internal fun buildReplayLocation(
        frame: CorridorKeyframe,
        nowMs: Long,
        accuracyMeters: Float
    ): Location {
        return Location(PROVIDER_SIMULATION_REPLAY).apply {
            latitude = frame.lat
            longitude = frame.lng
            bearing = frame.bearingDeg
            speed = (frame.speedMph * MPH_TO_MPS).toFloat()
            altitude = frame.altitudeFeet * FEET_TO_METERS
            accuracy = accuracyMeters
            time = nowMs
        }
    }
}
