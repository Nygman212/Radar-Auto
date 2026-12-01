package com.example.service

import android.location.Location
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Trip
import com.example.auto.ClusterGatingInput
import com.example.auto.ClusterGatingStateMachine
import com.example.auto.ClusterNavigationController
import com.example.state.ActiveThreatResolver
import com.example.state.ActiveTripTelemetry
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.BogeyTelemetryStatus
import com.example.state.DeadReckoningState
import com.example.state.DetectorSessionMode
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.EnforcementRiskState
import com.example.state.FilterMode
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.HeatMapCluster
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavSdkStatus
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetryRenderDataHub
import com.example.state.TelemetryTripMode
import com.example.state.ThreatDistanceFormatter
import com.example.state.TrackedBogey
import com.example.state.TripEncounterKind
import com.example.state.TripEncounterPin
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UpcomingHotspotAlert
import com.example.state.VehicleProfileClassifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    GATED_QUIET("GATED_QUIET"),
    GATED_ACTIVE("GATED_ACTIVE"),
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
        val gateState = when (effectiveEmissionMode) {
            EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP -> ClusterPacketMirrorGateState.FULL_TRIP
            EffectiveClusterEmissionMode.GATED -> if (includeManeuverStep) {
                ClusterPacketMirrorGateState.GATED_ACTIVE
            } else {
                ClusterPacketMirrorGateState.GATED_QUIET
            }
        }
        val firstStep = trip.steps.firstOrNull()
        val firstStepEstimate = trip.stepTravelEstimates.firstOrNull()
        val firstDestEstimate = trip.destinationTravelEstimates.firstOrNull()

        val maneuverLabel = firstStep?.maneuver?.type?.let(::formatCarManeuverType) ?: "NONE"
        val rawStreet = firstStep?.road?.toString().orEmpty()
        val normalizedStreet = normalizeStreetName(rawStreet)
            .ifBlank { normalizeStreetName(trip.currentRoad?.toString().orEmpty()) }
            .ifBlank { "--" }
        val stepCue = firstStep?.cue?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (gateState == ClusterPacketMirrorGateState.GATED_QUIET) {
                "Quiet (outside lookahead window)"
            } else {
                "--"
            }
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
    val corridorSegmentLabel: String = "Standby",
    val simulatedSpeedMph: Double = 0.0,
    val simulatedAltitudeFeet: Int = 120,
    val stepDistanceLabel: String = "--",
    val killSwitchNotice: String? = null,
    val tickCount: Long = 0L
)

/**
 * Self-contained SYNC 4A bench-test replay engine feeding synthetic NY-9A North -> West 79th St
 * Transverse -> Columbus Ave -> East 84th St corridor telemetry, fault injections, and multi-bogey
 * / Waze / Hotspot bursts through existing [RadarAppState] flows.
 *
 * Includes a strict Real-Drive Safety Kill-Switch that terminates and clears any active replay
 * the instant live device GNSS speed exceeds [REAL_GPS_KILL_SWITCH_MPH] (`5.0 mph`) or on process restart.
 */
object SelfModeDriveReplayEngine {

    const val REAL_GPS_KILL_SWITCH_MPH: Double = 5.0
    private const val MPS_TO_MPH = 2.23693629
    private const val MPH_TO_MPS = 0.44704
    private const val FEET_TO_METERS = 0.3048
    private const val REPLAY_TICK_MS = 1_000L
    private const val BRIEF_REROUTE_DURATION_MS = 2_500L
    private const val GPS_DROPOUT_DURATION_MS = 12_000L
    private const val RAPID_TURNS_DURATION_MS = 12_000L
    private const val LOOP_NAV_DURATION_SEC = 150
    private const val LOOP_FREE_DRIVE_DURATION_SEC = 45
    private const val LOOP_ARRIVAL_MAX_WAIT_MS = 20_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val benchGatingStateMachine = ClusterGatingStateMachine()

    private val _state = MutableStateFlow(SelfModeReplayState())
    val state: StateFlow<SelfModeReplayState> = _state.asStateFlow()

    @Volatile
    private var replayJob: Job? = null

    @Volatile
    private var loopJob: Job? = null

    @Volatile
    private var faultResetJob: Job? = null

    @Volatile
    private var corridorFrameIndex: Int = 0

    @Volatile
    private var faultExpiresAtMs: Long = 0L

    @Volatile
    private var lastValidReplayLocation: Location? = null

    @Volatile
    private var lastSimulatedSpeedMph: Double = 0.0

    @Volatile
    private var hasSyntheticThreatOverride: Boolean = false

    private val loopTrailPoints = mutableListOf<LatLngPoint>()

    private data class CorridorKeyframe(
        val segmentLabel: String,
        val currentRoad: String,
        val lat: Double,
        val lng: Double,
        val bearingDeg: Float,
        val speedMph: Double,
        val speedLimitMph: Int,
        val altitudeFeet: Int,
        val stepIndex: Int,
        val stepDistanceMeters: Int,
        val remainingMeters: Int,
        val remainingSeconds: Int,
        val instruction: String,
        val maneuverRoad: String,
        val maneuverDirection: ManeuverDirection,
        val exitNumber: String?,
        val isHighway: Boolean,
        val laneGuidance: List<LaneGuidanceOption>,
        val nextStep: NextNavStepPreview?
    )

    private val ny9aDestination = RouteDestination(
        placeId = "replay_ny9a_e84th",
        name = "East 84th St & Madison Ave",
        address = "E 84th St, New York, NY 10028",
        lat = 40.7794,
        lng = -73.9602
    )

    private val corridorKeyframes: List<CorridorKeyframe> = listOf(
        // 0-5: NY-9A North (Henry Hudson Pkwy), 0 -> 62 mph, step distance 1.8 mi (2897 m) -> 0.4 mi (644 m), alt 120 -> 168 ft
        CorridorKeyframe(
            segmentLabel = "NY-9A N • Launch",
            currentRoad = "NY-9A N (Henry Hudson Pkwy)",
            lat = 40.7642, lng = -73.9964, bearingDeg = 28f,
            speedMph = 0.0, speedLimitMph = 50, altitudeFeet = 120,
            stepIndex = 0, stepDistanceMeters = 2_897, remainingMeters = 5_180, remainingSeconds = 420,
            instruction = "Exit right toward W 79th St", maneuverRoad = "W 79th St Transverse",
            maneuverDirection = ManeuverDirection.RAMP_RIGHT, exitNumber = "10", isHighway = true,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT, LaneDirection.SLIGHT_RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Continue onto W 79th St Transverse", "W 79th St Transverse", 680, ManeuverDirection.STRAIGHT)
        ),
        CorridorKeyframe(
            segmentLabel = "NY-9A N • Accelerating",
            currentRoad = "NY-9A N (Henry Hudson Pkwy)",
            lat = 40.7678, lng = -73.9942, bearingDeg = 27f,
            speedMph = 38.0, speedLimitMph = 50, altitudeFeet = 132,
            stepIndex = 0, stepDistanceMeters = 2_253, remainingMeters = 4_536, remainingSeconds = 368,
            instruction = "Exit right toward W 79th St", maneuverRoad = "W 79th St Transverse",
            maneuverDirection = ManeuverDirection.RAMP_RIGHT, exitNumber = "10", isHighway = true,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.SLIGHT_RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Continue onto W 79th St Transverse", "W 79th St Transverse", 680, ManeuverDirection.STRAIGHT)
        ),
        CorridorKeyframe(
            segmentLabel = "NY-9A N • Cruise 62 mph",
            currentRoad = "NY-9A N (Henry Hudson Pkwy)",
            lat = 40.7720, lng = -73.9917, bearingDeg = 26f,
            speedMph = 62.0, speedLimitMph = 50, altitudeFeet = 148,
            stepIndex = 0, stepDistanceMeters = 1_609, remainingMeters = 3_892, remainingSeconds = 315,
            instruction = "Exit right toward W 79th St", maneuverRoad = "W 79th St Transverse",
            maneuverDirection = ManeuverDirection.RAMP_RIGHT, exitNumber = "10", isHighway = true,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.SLIGHT_RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Continue onto W 79th St Transverse", "W 79th St Transverse", 680, ManeuverDirection.STRAIGHT)
        ),
        CorridorKeyframe(
            segmentLabel = "NY-9A N • Approach Exit 10",
            currentRoad = "NY-9A N (Henry Hudson Pkwy)",
            lat = 40.7770, lng = -73.9888, bearingDeg = 26f,
            speedMph = 54.0, speedLimitMph = 50, altitudeFeet = 162,
            stepIndex = 0, stepDistanceMeters = 805, remainingMeters = 3_088, remainingSeconds = 265,
            instruction = "Exit right toward W 79th St", maneuverRoad = "W 79th St Transverse",
            maneuverDirection = ManeuverDirection.RAMP_RIGHT, exitNumber = "10", isHighway = true,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Turn left onto Columbus Ave", "Columbus Ave", 520, ManeuverDirection.LEFT)
        ),
        CorridorKeyframe(
            segmentLabel = "NY-9A N • Exit 10 Ramp",
            currentRoad = "NY-9A N (Henry Hudson Pkwy)",
            lat = 40.7834, lng = -73.9852, bearingDeg = 42f,
            speedMph = 29.0, speedLimitMph = 30, altitudeFeet = 178,
            stepIndex = 0, stepDistanceMeters = 122, remainingMeters = 2_405, remainingSeconds = 228,
            instruction = "Exit right toward W 79th St", maneuverRoad = "W 79th St Transverse",
            maneuverDirection = ManeuverDirection.RAMP_RIGHT, exitNumber = "10", isHighway = true,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Turn left onto Columbus Ave", "Columbus Ave", 520, ManeuverDirection.LEFT)
        ),
        // 5-7: West 79th St Transverse, alt climbs 195 -> 240 ft
        CorridorKeyframe(
            segmentLabel = "W 79th St Transverse",
            currentRoad = "W 79th St Transverse",
            lat = 40.7842, lng = -73.9818, bearingDeg = 118f,
            speedMph = 26.0, speedLimitMph = 25, altitudeFeet = 198,
            stepIndex = 1, stepDistanceMeters = 520, remainingMeters = 2_180, remainingSeconds = 205,
            instruction = "Turn left onto Columbus Ave", maneuverRoad = "Columbus Ave",
            maneuverDirection = ManeuverDirection.LEFT, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.LEFT), isRecommended = true),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false)
            ),
            nextStep = NextNavStepPreview("Turn right onto E 84th St", "E 84th St", 420, ManeuverDirection.RIGHT)
        ),
        CorridorKeyframe(
            segmentLabel = "W 79th St • Approaching Columbus",
            currentRoad = "W 79th St Transverse",
            lat = 40.7824, lng = -73.9774, bearingDeg = 119f,
            speedMph = 18.0, speedLimitMph = 25, altitudeFeet = 224,
            stepIndex = 1, stepDistanceMeters = 140, remainingMeters = 1_800, remainingSeconds = 178,
            instruction = "Turn left onto Columbus Ave", maneuverRoad = "Columbus Ave",
            maneuverDirection = ManeuverDirection.LEFT, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.LEFT), isRecommended = true),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false)
            ),
            nextStep = NextNavStepPreview("Turn right onto E 84th St", "E 84th St", 420, ManeuverDirection.RIGHT)
        ),
        CorridorKeyframe(
            segmentLabel = "W 79th St • 80 ft to Turn",
            currentRoad = "W 79th St Transverse",
            lat = 40.7819, lng = -73.9762, bearingDeg = 119f,
            speedMph = 11.0, speedLimitMph = 25, altitudeFeet = 238,
            stepIndex = 1, stepDistanceMeters = 24, remainingMeters = 1_684, remainingSeconds = 165,
            instruction = "Turn left onto Columbus Ave", maneuverRoad = "Columbus Ave",
            maneuverDirection = ManeuverDirection.LEFT, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.LEFT), isRecommended = true),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false)
            ),
            nextStep = NextNavStepPreview("Turn right onto E 84th St", "E 84th St", 420, ManeuverDirection.RIGHT)
        ),
        // 8-9: Columbus Ave, alt 252 -> 265 ft
        CorridorKeyframe(
            segmentLabel = "Columbus Ave • Northbound",
            currentRoad = "Columbus Ave",
            lat = 40.7838, lng = -73.9749, bearingDeg = 28f,
            speedMph = 24.0, speedLimitMph = 25, altitudeFeet = 252,
            stepIndex = 2, stepDistanceMeters = 365, remainingMeters = 1_310, remainingSeconds = 132,
            instruction = "Turn right onto E 84th St", maneuverRoad = "E 84th St",
            maneuverDirection = ManeuverDirection.RIGHT, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT, LaneDirection.RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Arrive at East 84th St & Madison Ave", "E 84th St", 910, ManeuverDirection.ARRIVE)
        ),
        CorridorKeyframe(
            segmentLabel = "Columbus Ave • 80 ft to E 84th",
            currentRoad = "Columbus Ave",
            lat = 40.7852, lng = -73.9739, bearingDeg = 28f,
            speedMph = 14.0, speedLimitMph = 25, altitudeFeet = 265,
            stepIndex = 2, stepDistanceMeters = 24, remainingMeters = 969, remainingSeconds = 104,
            instruction = "Turn right onto E 84th St", maneuverRoad = "E 84th St",
            maneuverDirection = ManeuverDirection.RIGHT, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Arrive at East 84th St & Madison Ave", "E 84th St", 910, ManeuverDirection.ARRIVE)
        ),
        // 10-11: East 84th St -> Arrival approach, alt 218 -> 165 ft
        CorridorKeyframe(
            segmentLabel = "East 84th St • Eastbound",
            currentRoad = "E 84th St",
            lat = 40.7818, lng = -73.9665, bearingDeg = 118f,
            speedMph = 21.0, speedLimitMph = 25, altitudeFeet = 218,
            stepIndex = 3, stepDistanceMeters = 490, remainingMeters = 490, remainingSeconds = 58,
            instruction = "Arrive at East 84th St & Madison Ave", maneuverRoad = "E 84th St",
            maneuverDirection = ManeuverDirection.ARRIVE, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = true),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = true)
            ),
            nextStep = null
        ),
        CorridorKeyframe(
            segmentLabel = "East 84th St • 80 ft Final",
            currentRoad = "E 84th St",
            lat = 40.7796, lng = -73.9606, bearingDeg = 118f,
            speedMph = 6.0, speedLimitMph = 25, altitudeFeet = 165,
            stepIndex = 3, stepDistanceMeters = 24, remainingMeters = 24, remainingSeconds = 8,
            instruction = "Arrive at East 84th St & Madison Ave", maneuverRoad = "E 84th St",
            maneuverDirection = ManeuverDirection.ARRIVE, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = true)
            ),
            nextStep = null
        )
    )

    private val corridorRoutePlan: OpenRoutePlan = OpenRoutePlan(
        destination = ny9aDestination,
        points = corridorKeyframes.map { LatLngPoint(it.lat, it.lng) } + LatLngPoint(ny9aDestination.lat, ny9aDestination.lng),
        steps = listOf(
            OpenRouteStep(
                instruction = "Exit right toward W 79th St",
                roadName = "W 79th St Transverse",
                maneuverLat = 40.7842,
                maneuverLng = -73.9818,
                distanceMeters = 2_897,
                durationSeconds = 180,
                maneuverDirection = ManeuverDirection.RAMP_RIGHT,
                exitNumber = "10",
                routeOffsetMeters = 0,
                isHighwayApproach = true
            ),
            OpenRouteStep(
                instruction = "Turn left onto Columbus Ave",
                roadName = "Columbus Ave",
                maneuverLat = 40.7819,
                maneuverLng = -73.9762,
                distanceMeters = 520,
                durationSeconds = 72,
                maneuverDirection = ManeuverDirection.LEFT,
                routeOffsetMeters = 2_897,
                isHighwayApproach = false
            ),
            OpenRouteStep(
                instruction = "Turn right onto E 84th St",
                roadName = "E 84th St",
                maneuverLat = 40.7852,
                maneuverLng = -73.9739,
                distanceMeters = 365,
                durationSeconds = 60,
                maneuverDirection = ManeuverDirection.RIGHT,
                routeOffsetMeters = 3_417,
                isHighwayApproach = false
            ),
            OpenRouteStep(
                instruction = "Arrive at East 84th St & Madison Ave",
                roadName = "E 84th St",
                maneuverLat = ny9aDestination.lat,
                maneuverLng = ny9aDestination.lng,
                distanceMeters = 910,
                durationSeconds = 108,
                maneuverDirection = ManeuverDirection.ARRIVE,
                routeOffsetMeters = 3_782,
                isHighwayApproach = false
            )
        ),
        totalDistanceMeters = 5_180,
        totalDurationSeconds = 420,
        routeSummary = "NY-9A N • W 79th St • Columbus Ave",
        routingProvider = "SYNC 4A Self-Mode Replay",
        motorwayPointRanges = listOf(0..4)
    )

    private val rapidCompoundPlan: OpenRoutePlan = OpenRoutePlan(
        destination = ny9aDestination,
        points = listOf(
            LatLngPoint(40.7824, -73.9774),
            LatLngPoint(40.7819, -73.9762),
            LatLngPoint(40.7826, -73.9756),
            LatLngPoint(40.7822, -73.9746),
            LatLngPoint(ny9aDestination.lat, ny9aDestination.lng)
        ),
        steps = listOf(
            OpenRouteStep(
                instruction = "Turn left onto W 79th St",
                roadName = "W 79th St",
                maneuverLat = 40.7819,
                maneuverLng = -73.9762,
                distanceMeters = 85, // ~280 ft (< 350 ft)
                durationSeconds = 12,
                maneuverDirection = ManeuverDirection.LEFT
            ),
            OpenRouteStep(
                instruction = "Turn right onto Columbus Ave",
                roadName = "Columbus Ave",
                maneuverLat = 40.7826,
                maneuverLng = -73.9756,
                distanceMeters = 73, // ~240 ft (< 350 ft)
                durationSeconds = 11,
                maneuverDirection = ManeuverDirection.RIGHT
            ),
            OpenRouteStep(
                instruction = "Turn right onto E 84th St",
                roadName = "E 84th St",
                maneuverLat = 40.7822,
                maneuverLng = -73.9746,
                distanceMeters = 94, // ~310 ft (< 350 ft)
                durationSeconds = 14,
                maneuverDirection = ManeuverDirection.RIGHT
            )
        ),
        totalDistanceMeters = 1_320,
        totalDurationSeconds = 145,
        routeSummary = "Rapid Compound Turns (<350 ft)",
        routingProvider = "SYNC 4A Self-Mode Replay"
    )

    fun isSyntheticReplayActive(): Boolean =
        _state.value.isRunning || _state.value.isSimulationLoopActive || hasSyntheticThreatOverride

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
        synchronized(loopTrailPoints) {
            loopTrailPoints.clear()
        }
        RadarAppState.updateSimulationLoopActive(false)
        RadarAppState.updateEphemeralSimulationEncounters(emptyList())
        benchGatingStateMachine.reset()
        _state.value = SelfModeReplayState()
    }

    /**
     * Real-Drive Safety Kill-Switch: called on every real device GNSS update from [RadarForegroundService].
     * Immediately stops and clears any active synthetic replay or Open Headunit Loop the instant live GNSS speed exceeds 5 mph.
     */
    fun onLiveDeviceGnssLocation(location: Location): Boolean {
        if (!isSyntheticReplayActive()) return false
        val liveSpeedMph = if (location.hasSpeed()) location.speed * MPS_TO_MPH else 0.0
        if (liveSpeedMph > REAL_GPS_KILL_SWITCH_MPH) {
            val notice = String.format(
                Locale.US,
                "Safety Kill-Switch tripped: live GNSS %.1f mph > %.0f mph",
                liveSpeedMph,
                REAL_GPS_KILL_SWITCH_MPH
            )
            if (_state.value.isSimulationLoopActive) {
                stopOpenHeadunitLoop(killSwitchReason = notice)
            } else {
                stopReplay(killSwitchReason = notice)
            }
            return true
        }
        return false
    }

    fun toggleOpenHeadunitLoop() {
        if (_state.value.isSimulationLoopActive) {
            stopOpenHeadunitLoop()
        } else {
            startOpenHeadunitLoop()
        }
    }

    fun startOpenHeadunitLoop() {
        if (_state.value.isSimulationLoopActive) return
        replayJob?.cancel()
        replayJob = null
        faultResetJob?.cancel()
        faultResetJob = null
        loopJob?.cancel()
        faultExpiresAtMs = 0L
        hasSyntheticThreatOverride = true
        benchGatingStateMachine.reset()

        val nowMs = System.currentTimeMillis()
        RadarAppState.updateSimulationLoopActive(true)
        resetLoopCycleEphemeralState(nowMs)

        _state.value = SelfModeReplayState(
            isRunning = false,
            isSimulationLoopActive = true,
            loopPhaseLabel = "NAV 00:00 / 02:30",
            isFreeDrive = false,
            activeFault = ReplayFaultMode.NONE,
            faultRemainingSec = 0,
            bogeyPreset = ReplayBogeyPreset.CLEAR_0,
            corridorSegmentLabel = "NY-9A N • Launch",
            simulatedSpeedMph = 0.0,
            simulatedAltitudeFeet = 120,
            stepDistanceLabel = "1.8 mi",
            killSwitchNotice = null,
            tickCount = _state.value.tickCount
        )
        RadarAppState.appendLog(
            "REPLAY",
            "Started Open Headunit Continuous Scripted Loop (150s Nav -> Gated Arrival -> 45s Free-Drive)"
        )

        // Emit t=0s immediately so HUD, map, gauges, and Diagnostics reflect live state without waiting 1s
        emitLoopNavSecond(sec = 0, cycleStartedAtMs = nowMs, nowMs = nowMs)

        loopJob = scope.launch {
            var cycleStartedAtMs = System.currentTimeMillis()
            var isFirstCycle = true
            while (isActive && _state.value.isSimulationLoopActive) {
                if (!isFirstCycle) {
                    val resetNowMs = System.currentTimeMillis()
                    cycleStartedAtMs = resetNowMs
                    // Segment 4 — Seamless Loop Reset: clear ephemeral trail, encounters, and live L bucket
                    resetLoopCycleEphemeralState(resetNowMs)
                    emitLoopNavSecond(sec = 0, cycleStartedAtMs = cycleStartedAtMs, nowMs = resetNowMs)
                }
                isFirstCycle = false

                // Segment 1 — Active Navigation (150s / 02:30)
                for (sec in 1 until LOOP_NAV_DURATION_SEC) {
                    delay(REPLAY_TICK_MS)
                    if (!isActive || !_state.value.isSimulationLoopActive) return@launch
                    emitLoopNavSecond(
                        sec = sec,
                        cycleStartedAtMs = cycleStartedAtMs,
                        nowMs = System.currentTimeMillis()
                    )
                }

                delay(REPLAY_TICK_MS)
                if (!isActive || !_state.value.isSimulationLoopActive) return@launch

                // Segment 2 — Arrival Debrief Card (Gated Transition: hold until dismissed via tap or 20s timeout)
                val arrivalNowMs = System.currentTimeMillis()
                emitLoopArrivalSegment(cycleStartedAtMs = cycleStartedAtMs, nowMs = arrivalNowMs)
                val arrivalGateStartMs = System.currentTimeMillis()
                while (
                    isActive &&
                    _state.value.isSimulationLoopActive &&
                    RadarAppState.completedTripSummary.value != null
                ) {
                    val waitedMs = System.currentTimeMillis() - arrivalGateStartMs
                    if (waitedMs >= LOOP_ARRIVAL_MAX_WAIT_MS) {
                        RadarAppState.dismissCompletedTripSummary()
                        break
                    }
                    delay(200L)
                }
                if (!isActive || !_state.value.isSimulationLoopActive) return@launch

                // Segment 3 — Moving Free-Drive (45s / 00:45)
                for (freeSec in 0 until LOOP_FREE_DRIVE_DURATION_SEC) {
                    if (freeSec > 0) {
                        delay(REPLAY_TICK_MS)
                    }
                    if (!isActive || !_state.value.isSimulationLoopActive) return@launch
                    emitLoopFreeDriveSecond(
                        sec = freeSec,
                        cycleStartedAtMs = cycleStartedAtMs,
                        nowMs = System.currentTimeMillis()
                    )
                }
                delay(REPLAY_TICK_MS)
            }
        }
    }

    fun stopOpenHeadunitLoop(killSwitchReason: String? = null) {
        loopJob?.cancel()
        loopJob = null
        replayJob?.cancel()
        replayJob = null
        faultResetJob?.cancel()
        faultResetJob = null
        faultExpiresAtMs = 0L
        hasSyntheticThreatOverride = false
        benchGatingStateMachine.reset()

        synchronized(loopTrailPoints) {
            loopTrailPoints.clear()
        }
        RadarAppState.updateSimulationLoopActive(false)
        RadarAppState.updateEphemeralSimulationEncounters(emptyList())
        RadarAppState.clearDriverReportedAlerts()
        RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)
        RadarAppState.dismissCompletedTripSummary()

        // Clear all synthetic navigation, threat, GPS-loss, and radar overrides cleanly
        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateRoutePoints(emptyList())
        RadarAppState.updateRouteAlternatives(emptyList(), 0)
        RadarAppState.updateActiveRouteStepState(null, 0)
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        RadarAppState.updateEnforcementRisk(EnforcementRiskState())
        clearSyntheticRadarAndThreats(disconnectDetector = false)
        resetEphemeralLiveGaugeAndMotion()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "TomTom Navigation Ready")
        if (!RadarAppState.carSessionActive.value) {
            ClusterPacketMirrorBus.resetToIdle()
        }

        _state.value = SelfModeReplayState(
            isRunning = false,
            isSimulationLoopActive = false,
            loopPhaseLabel = "Standby",
            isFreeDrive = false,
            activeFault = ReplayFaultMode.NONE,
            faultRemainingSec = 0,
            bogeyPreset = ReplayBogeyPreset.CLEAR_0,
            corridorSegmentLabel = "Standby",
            simulatedSpeedMph = 0.0,
            simulatedAltitudeFeet = 120,
            stepDistanceLabel = "--",
            killSwitchNotice = killSwitchReason,
            tickCount = _state.value.tickCount
        )
        RadarAppState.appendLog(
            "REPLAY",
            killSwitchReason ?: "Stopped Open Headunit Continuous Scripted Loop",
            isWarning = killSwitchReason != null
        )
    }

    fun startReplay() {
        if (_state.value.isSimulationLoopActive) {
            stopOpenHeadunitLoop()
        }
        if (_state.value.isRunning) return
        corridorFrameIndex = 0
        faultExpiresAtMs = 0L
        benchGatingStateMachine.reset()
        _state.value = _state.value.copy(
            isRunning = true,
            isSimulationLoopActive = false,
            loopPhaseLabel = "Standby",
            activeFault = ReplayFaultMode.NONE,
            faultRemainingSec = 0,
            killSwitchNotice = null
        )
        RadarAppState.appendLog("REPLAY", "Started SYNC 4A Self-Mode Drive Replay (NY-9A -> W 79th -> Columbus -> E 84th)")

        // Emit first frame immediately so HUD and Diagnostics reflect live state without waiting 1s
        emitCorridorTick()

        replayJob?.cancel()
        replayJob = scope.launch {
            while (isActive && _state.value.isRunning) {
                delay(REPLAY_TICK_MS)
                if (!_state.value.isRunning) break
                corridorFrameIndex = (corridorFrameIndex + 1) % corridorKeyframes.size
                emitCorridorTick()
            }
        }
    }

    fun stopReplay(killSwitchReason: String? = null) {
        if (_state.value.isSimulationLoopActive) {
            stopOpenHeadunitLoop(killSwitchReason)
            return
        }
        replayJob?.cancel()
        replayJob = null
        faultResetJob?.cancel()
        faultResetJob = null
        faultExpiresAtMs = 0L
        hasSyntheticThreatOverride = false
        benchGatingStateMachine.reset()

        // Clear all synthetic navigation, threat, GPS-loss, and radar overrides cleanly
        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateRoutePoints(emptyList())
        RadarAppState.updateRouteAlternatives(emptyList(), 0)
        RadarAppState.updateActiveRouteStepState(null, 0)
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        clearSyntheticRadarAndThreats(disconnectDetector = false)
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "TomTom Navigation Ready")
        if (!RadarAppState.carSessionActive.value) {
            ClusterPacketMirrorBus.resetToIdle()
        }

        _state.value = SelfModeReplayState(
            isRunning = false,
            isSimulationLoopActive = false,
            loopPhaseLabel = "Standby",
            isFreeDrive = false,
            activeFault = ReplayFaultMode.NONE,
            faultRemainingSec = 0,
            bogeyPreset = ReplayBogeyPreset.CLEAR_0,
            corridorSegmentLabel = "Standby",
            simulatedSpeedMph = 0.0,
            simulatedAltitudeFeet = 120,
            stepDistanceLabel = "--",
            killSwitchNotice = killSwitchReason,
            tickCount = _state.value.tickCount
        )
        RadarAppState.appendLog(
            "REPLAY",
            killSwitchReason ?: "Stopped SYNC 4A Self-Mode Drive Replay",
            isWarning = killSwitchReason != null
        )
    }

    fun toggleFreeDrive() {
        val nextFreeDrive = !_state.value.isFreeDrive
        _state.value = _state.value.copy(
            isFreeDrive = nextFreeDrive,
            activeFault = if (nextFreeDrive) ReplayFaultMode.NONE else _state.value.activeFault,
            faultRemainingSec = if (nextFreeDrive) 0 else _state.value.faultRemainingSec
        )
        if (!_state.value.isRunning) {
            startReplay()
            _state.value = _state.value.copy(isFreeDrive = nextFreeDrive)
        }
        if (nextFreeDrive) {
            RadarAppState.updateActiveDestination(null)
            RadarAppState.updateNavStepPreview(null)
            RadarAppState.updateRoutePoints(emptyList())
            RadarAppState.updateRouteAlternatives(emptyList(), 0)
            RadarAppState.updateActiveRouteStepState(null, 0)
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Self-Mode Free-Drive")
            if (!RadarAppState.carSessionActive.value) {
                ClusterPacketMirrorBus.resetToIdle()
            }
            RadarAppState.appendLog("REPLAY", "Switched to Free-Drive mode (live road/city/state/heading/alt active)")
        } else {
            RadarAppState.appendLog("REPLAY", "Restored NY-9A Corridor active route guidance")
        }
        emitCorridorTick()
    }

    fun triggerRapidCompoundTurns() {
        ensureRunningInGuidedMode()
        val nowMs = System.currentTimeMillis()
        faultExpiresAtMs = nowMs + RAPID_TURNS_DURATION_MS
        _state.value = _state.value.copy(
            activeFault = ReplayFaultMode.RAPID_COMPOUND_TURNS,
            faultRemainingSec = (RAPID_TURNS_DURATION_MS / 1000L).toInt()
        )
        RadarAppState.appendLog("REPLAY", "Injected Rapid Compound Turns (<350 ft Primary -> NEXT -> THEN cascade)")
        emitCorridorTick()
        scheduleFaultAutoClear(ReplayFaultMode.RAPID_COMPOUND_TURNS, RAPID_TURNS_DURATION_MS)
    }

    fun triggerBriefReroute() {
        ensureRunningInGuidedMode()
        val nowMs = System.currentTimeMillis()
        faultExpiresAtMs = nowMs + BRIEF_REROUTE_DURATION_MS
        _state.value = _state.value.copy(
            activeFault = ReplayFaultMode.BRIEF_REROUTE,
            faultRemainingSec = 3
        )
        RadarAppState.appendLog("REPLAY", "Injected Brief Reroute burst (2.5s)")
        emitCorridorTick()
        scheduleFaultAutoClear(ReplayFaultMode.BRIEF_REROUTE, BRIEF_REROUTE_DURATION_MS)
    }

    fun triggerTransverseGpsDropout() {
        if (!_state.value.isRunning) {
            startReplay()
        }
        val nowMs = System.currentTimeMillis()
        faultExpiresAtMs = nowMs + GPS_DROPOUT_DURATION_MS
        _state.value = _state.value.copy(
            activeFault = ReplayFaultMode.GPS_DROPOUT,
            faultRemainingSec = (GPS_DROPOUT_DURATION_MS / 1000L).toInt()
        )
        RadarAppState.appendLog("REPLAY", "Injected Transverse GPS Dropout (12s GNSS loss -> <15m lock recovery)", isWarning = true)
        emitCorridorTick()
        scheduleFaultAutoClear(ReplayFaultMode.GPS_DROPOUT, GPS_DROPOUT_DURATION_MS)
    }

    fun triggerMultiBogeyWazeHotspotBurst() {
        applyBogeyPreset(ReplayBogeyPreset.MULTI_3_R8)
    }

    fun applyBogeyPreset(preset: ReplayBogeyPreset) {
        val nowMs = System.currentTimeMillis()
        val anchor = lastValidReplayLocation ?: RadarAppState.currentLocation.value ?: buildReplayLocation(corridorKeyframes.first(), nowMs, 6.5f)
        val anchorPt = LatLngPoint(anchor.latitude, anchor.longitude)
        val headingDeg = if (anchor.hasBearing()) anchor.bearing.toDouble() else 28.0
        hasSyntheticThreatOverride = preset != ReplayBogeyPreset.CLEAR_0

        when (preset) {
            ReplayBogeyPreset.MULTI_3_R8 -> {
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Connected(
                        deviceName = "Uniden R8 (Replay)",
                        deviceAddress = "00:R8:RE:PL:AY:08",
                        isMuted = false
                    )
                )
                RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 10_000L, ttlMs = 0L)

                val primaryKa = UnidenAlert(
                    id = "replay_r8_ka_34712",
                    band = RadarBand.KA,
                    frequencyGhz = 34.712,
                    signalBars = 7,
                    maxBars = 8,
                    direction = RadarDirection.FRONT,
                    isMuted = false,
                    timestampMs = nowMs,
                    isCorrelatedThreat = true
                )
                RadarAppState.updateActiveRadarAlert(primaryKa)
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "KA_34.712_FRONT",
                        alertId = primaryKa.id,
                        band = RadarBand.KA,
                        frequencyGhz = 34.712,
                        direction = RadarDirection.FRONT,
                        signalBars = 7,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Strong Front",
                        isCorrelatedThreat = true,
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "KA_35.504_FRONT",
                        alertId = "replay_r8_ka_35504",
                        band = RadarBand.KA,
                        frequencyGhz = 35.504,
                        direction = RadarDirection.FRONT,
                        signalBars = 4,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Medium Front",
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "K_24.150_REAR",
                        alertId = "replay_r8_k_24150",
                        band = RadarBand.K,
                        frequencyGhz = 24.150,
                        direction = RadarDirection.REAR,
                        signalBars = 2,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Weak Rear",
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.updateRfIntelligence(bogeys = 3, instantOn = false, suppressionReason = null)

                val wazeAlerts = listOf(
                    RoadAlert(
                        id = "replay_waze_police_ny9a",
                        type = SabreAlertType.POLICE,
                        label = "Police",
                        description = "Police hidden on shoulder",
                        lat = anchorPt.lat + 0.0042,
                        lng = anchorPt.lng + 0.0020,
                        timestampSec = nowMs / 1000L,
                        confidenceThumbs = 6,
                        distanceMiles = 0.31,
                        roadName = "NY-9A N",
                        source = "WAZE",
                        bearingDeg = headingDeg
                    ),
                    RoadAlert(
                        id = "replay_waze_jam_ny9a",
                        type = SabreAlertType.HAZARD,
                        label = "Heavy Traffic",
                        description = "Heavy Traffic Jam ahead",
                        lat = anchorPt.lat + 0.0025,
                        lng = anchorPt.lng + 0.0012,
                        timestampSec = nowMs / 1000L,
                        confidenceThumbs = 4,
                        distanceMiles = 0.18,
                        roadName = "W 79th St Transverse",
                        source = "WAZE",
                        bearingDeg = headingDeg
                    )
                )
                RadarAppState.updateSabreAlerts(wazeAlerts, wazeAlerts, FilterMode.ROUTE_CORRIDOR)

                val hotspotDistMeters = 850.0 * FEET_TO_METERS // 850 ft = 259.08 m
                val hotspot = UpcomingHotspotAlert(
                    cluster = HeatMapCluster(
                        id = "replay_hotspot_ny9a_79th",
                        centerLat = anchorPt.lat + 0.0023,
                        centerLng = anchorPt.lng + 0.0011,
                        roadName = "NY-9A N • W 79th St",
                        encounterCount = 9,
                        threatScore = 88.0,
                        dominantBand = RadarBand.KA,
                        dominantFrequencyGhz = 34.712,
                        dominantTags = emptyList(),
                        peakHoursSummary = "07:00–10:00",
                        latestAiExplanation = null,
                        encounters = emptyList()
                    ),
                    distanceMeters = hotspotDistMeters
                )
                RadarAppState.updateActiveHotspotAlert(hotspot)
                recomputeUnifiedThreats(anchorPt, headingDeg, primaryKa, wazeAlerts, hotspot, nowMs)
                RadarAppState.appendLog("REPLAY", "Injected 3-Bogey R8 (34.712/35.504/24.150) + Waze Police/Traffic + 850ft Hotspot")
            }

            ReplayBogeyPreset.SINGLE_R8 -> {
                clearSyntheticRadarAndThreats(disconnectDetector = false)
                hasSyntheticThreatOverride = true
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Connected(
                        deviceName = "Uniden R8 (Replay)",
                        deviceAddress = "00:R8:RE:PL:AY:08",
                        isMuted = false
                    )
                )
                RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                val singleKa = UnidenAlert(
                    id = "replay_r8_single_ka",
                    band = RadarBand.KA,
                    frequencyGhz = 34.712,
                    signalBars = 6,
                    maxBars = 8,
                    direction = RadarDirection.FRONT,
                    isMuted = false,
                    timestampMs = nowMs
                )
                RadarAppState.updateActiveRadarAlert(singleKa)
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "KA_34.712_FRONT",
                        alertId = singleKa.id,
                        band = RadarBand.KA,
                        frequencyGhz = 34.712,
                        direction = RadarDirection.FRONT,
                        signalBars = 6,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Single Front",
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.updateRfIntelligence(bogeys = 1, instantOn = false, suppressionReason = null)
                recomputeUnifiedThreats(anchorPt, headingDeg, singleKa, emptyList(), null, nowMs)
                RadarAppState.appendLog("REPLAY", "Switched bogey preset -> Single R8 Bogey (Ka 34.712 GHz Front)")
            }

            ReplayBogeyPreset.R4_OMNI -> {
                clearSyntheticRadarAndThreats(disconnectDetector = false)
                hasSyntheticThreatOverride = true
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Connected(
                        deviceName = "Uniden R4 (Replay)",
                        deviceAddress = "00:R4:RE:PL:AY:04",
                        isMuted = false
                    )
                )
                RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                val r4Omni = UnidenAlert(
                    id = "replay_r4_omni_ka",
                    band = RadarBand.KA,
                    frequencyGhz = 35.504,
                    signalBars = 5,
                    maxBars = 8,
                    direction = RadarDirection.UNKNOWN, // Omni / No directional arrow
                    isMuted = false,
                    timestampMs = nowMs
                )
                RadarAppState.updateActiveRadarAlert(r4Omni)
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "KA_35.504_OMNI",
                        alertId = r4Omni.id,
                        band = RadarBand.KA,
                        frequencyGhz = 35.504,
                        direction = RadarDirection.UNKNOWN,
                        signalBars = 5,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "R4 Omni",
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.updateRfIntelligence(bogeys = 1, instantOn = false, suppressionReason = null)
                recomputeUnifiedThreats(anchorPt, headingDeg, r4Omni, emptyList(), null, nowMs)
                RadarAppState.appendLog("REPLAY", "Switched bogey preset -> R4 Omni (No-Arrow Ka 35.504 GHz)")
            }

            ReplayBogeyPreset.CLEAR_0 -> {
                clearSyntheticRadarAndThreats(disconnectDetector = false)
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Connected(
                        deviceName = "Uniden R8 (Replay)",
                        deviceAddress = "00:R8:RE:PL:AY:08",
                        isMuted = false
                    )
                )
                RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                recomputeUnifiedThreats(anchorPt, headingDeg, null, emptyList(), null, nowMs)
                RadarAppState.appendLog("REPLAY", "Cleared synthetic bogeys, Waze burst, and hotspot (0 Bogeys)")
            }

            ReplayBogeyPreset.DISCONNECTED_NO_R8 -> {
                clearSyntheticRadarAndThreats(disconnectDetector = true)
                recomputeUnifiedThreats(anchorPt, headingDeg, null, emptyList(), null, nowMs)
                RadarAppState.appendLog("REPLAY", "Simulated detector Disconnected (NO R8 / Standalone GPS)")
            }
        }

        _state.value = _state.value.copy(bogeyPreset = preset)
    }

    private fun ensureRunningInGuidedMode() {
        if (!_state.value.isRunning) {
            startReplay()
        }
        if (_state.value.isFreeDrive) {
            _state.value = _state.value.copy(isFreeDrive = false)
        }
    }

    private fun scheduleFaultAutoClear(fault: ReplayFaultMode, durationMs: Long) {
        faultResetJob?.cancel()
        faultResetJob = scope.launch {
            delay(durationMs)
            if (_state.value.activeFault == fault) {
                val nowMs = System.currentTimeMillis()
                faultExpiresAtMs = 0L
                if (fault == ReplayFaultMode.GPS_DROPOUT) {
                    // Explicit valid GNSS lock (< 15m) + movement recovery
                    RadarAppState.updateDeadReckoningState(DeadReckoningState(isActive = false, isReconciling = false))
                    RadarAppState.updateGpsLossMuteState(GpsLossMuteState(isGpsLost = false, isMutedForGpsLoss = false))
                    RadarAppState.appendLog("REPLAY", "Transverse GPS Dropout recovered: valid GNSS lock (±6.5m < 15m)")
                } else if (fault == ReplayFaultMode.BRIEF_REROUTE) {
                    RadarAppState.appendLog("REPLAY", "Brief Reroute completed: resumed NY-9A guidance")
                }
                _state.value = _state.value.copy(
                    activeFault = ReplayFaultMode.NONE,
                    faultRemainingSec = 0
                )
                if (_state.value.isRunning) {
                    emitCorridorTick(nowMs)
                }
            }
        }
    }

    private fun emitCorridorTick(nowMs: Long = System.currentTimeMillis()) {
        val currentState = _state.value
        val frame = corridorKeyframes[corridorFrameIndex.coerceIn(0, corridorKeyframes.lastIndex)]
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
                rapidCompoundPlan
            } else {
                corridorRoutePlan
            }
            val activeStepIdx = if (activeFault == ReplayFaultMode.RAPID_COMPOUND_TURNS) 0 else frame.stepIndex

            if (RadarAppState.activeDestination.value?.placeId != ny9aDestination.placeId) {
                RadarAppState.updateActiveDestination(ny9aDestination)
            }
            RadarAppState.updateRoutePoints(activePlan.points)
            RadarAppState.updateRouteAlternatives(listOf(activePlan), 0)
            RadarAppState.updateActiveRouteStepState(activePlan, activeStepIdx)

            val preview = when (activeFault) {
                ReplayFaultMode.RAPID_COMPOUND_TURNS -> {
                    NavStepPreview(
                        instruction = "Turn left onto W 79th St",
                        roadName = "W 79th St",
                        distanceMeters = 85, // 280 ft (< 350 ft)
                        remainingMeters = 1_320,
                        remainingSeconds = 145,
                        maneuverDirection = ManeuverDirection.LEFT,
                        isRecalculating = false,
                        routingProvider = "SYNC 4A Self-Mode Replay",
                        stepInitialDistanceMeters = 150,
                        laneGuidance = listOf(
                            LaneGuidanceOption(listOf(LaneDirection.LEFT), isRecommended = true),
                            LaneGuidanceOption(listOf(LaneDirection.STRAIGHT, LaneDirection.RIGHT), isRecommended = false)
                        ),
                        isHighwayRoad = false,
                        nextStep = NextNavStepPreview(
                            instruction = "Turn right onto Columbus Ave",
                            roadName = "Columbus Ave",
                            distanceMeters = 73, // 240 ft (< 350 ft)
                            maneuverDirection = ManeuverDirection.RIGHT
                        )
                    )
                }
                ReplayFaultMode.BRIEF_REROUTE -> {
                    NavStepPreview(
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
                }
                else -> {
                    NavStepPreview(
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
            }
            RadarAppState.updateNavStepPreview(preview)
            RadarAppState.updateNavSdkStatus(
                NavSdkStatus.NAVIGATING,
                if (preview.isRecalculating) "Recalculating (Self-Mode Replay)..." else "Self-Mode Replay -> ${ny9aDestination.name}"
            )
            stepDistLabel = ThreatDistanceFormatter.formatDistanceMeters(preview.distanceMeters.toDouble())

            // When testing on phone without an Android Auto head-unit connected, evaluate the exact
            // ClusterNavigationController gate & native Trip builder locally so the Packet Mirror ticks at 1 Hz.
            if (!RadarAppState.carSessionActive.value) {
                emitBenchClusterPacketPreview(
                    destination = ny9aDestination,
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

        _state.value = _state.value.copy(
            corridorSegmentLabel = if (isGpsDropout) "W 79th Transverse • GPS LOST" else frame.segmentLabel,
            simulatedSpeedMph = frame.speedMph,
            simulatedAltitudeFeet = frame.altitudeFeet,
            stepDistanceLabel = stepDistLabel,
            faultRemainingSec = remainingFaultSec,
            tickCount = _state.value.tickCount + 1L
        )
    }

    private fun emitBenchClusterPacketPreview(
        destination: RouteDestination,
        step: NavStepPreview,
        currentRoad: String,
        speedMps: Double,
        activePlan: OpenRoutePlan,
        nowMs: Long
    ) {
        runCatching {
            val settings = RadarAppState.settings.value
            val profile = RadarAppState.activeVehicleProfile.value
            val identity = RadarAppState.connectedVehicleIdentity.value
            val effectiveMode = VehicleProfileClassifier.resolveEffectiveClusterMode(
                telemetryMode = profile.clusterTelemetryMode,
                profile = profile,
                identity = identity
            )
            val gatingMode = when (effectiveMode) {
                EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP -> com.example.state.ClusterTbtMode.ALWAYS_ON
                EffectiveClusterEmissionMode.GATED -> com.example.state.ClusterTbtMode.SMART_HYBRID_GATED
            }
            val envMode = if (step.isHighwayRoad) DrivingEnvironmentMode.HIGHWAY else DrivingEnvironmentMode.CITY
            val decision = benchGatingStateMachine.evaluate(
                ClusterGatingInput(
                    mode = gatingMode,
                    hasActiveDestination = true,
                    isTripCompleted = false,
                    step = step,
                    currentSpeedMps = speedMps,
                    drivingEnvironmentMode = envMode,
                    highwayTriggerMeters = settings.tbtHighwayAdvanceMiles.coerceIn(0.5f, 3.0f).toDouble() * 1609.344,
                    surfaceTriggerMeters = settings.tbtSurfaceAdvanceFeet.coerceIn(300, 1500).toDouble() * 0.3048
                )
            )
            val includeManeuver = when (effectiveMode) {
                EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP -> !step.isRecalculating
                EffectiveClusterEmissionMode.GATED -> decision.shouldBeActive && !step.isRecalculating
            }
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

    private fun refreshMultiBogeyTimestamps(nowMs: Long) {
        val currentBogeys = RadarAppState.activeTrackedBogeys.value
        if (currentBogeys.isEmpty()) return
        currentBogeys.forEach { bogey ->
            RadarAppState.upsertTrackedBogey(bogey.copy(lastSeenMs = nowMs), nowMs = nowMs, ttlMs = 30_000L)
        }
    }

    private fun clearSyntheticRadarAndThreats(disconnectDetector: Boolean) {
        val nowMs = System.currentTimeMillis()
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
        RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
        RadarAppState.updateActiveHotspotAlert(null)
        if (disconnectDetector) {
            RadarAppState.setWasDetectorConnectedThisSession(false)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
        }
    }

    private fun resetLoopCycleEphemeralState(nowMs: Long) {
        synchronized(loopTrailPoints) {
            loopTrailPoints.clear()
        }
        RadarAppState.updateBreadcrumbs7Day(emptyList(), 0)
        RadarAppState.clearDriverReportedAlerts()
        RadarAppState.dismissCompletedTripSummary()
        RadarAppState.cancelInstantMute()
        RadarAppState.setR8Muted(false)
        resetEphemeralLiveGaugeAndMotion()

        // Force Uniden R8 Connected baseline (R8 LIVE, supportsArrows = true)
        RadarAppState.setWasDetectorConnectedThisSession(true)
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected(
                deviceName = "Uniden R8 (Loop)",
                deviceAddress = "00:R8:LO:OP:79:4C",
                isMuted = false
            )
        )
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
        RadarAppState.updateEphemeralSimulationEncounters(buildLoopEphemeralHeatmapEncounters(nowMs))
    }

    private fun resetEphemeralLiveGaugeAndMotion() {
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

    private fun buildLoopEphemeralHeatmapEncounters(nowMs: Long): List<AlertEncounter> {
        // Place an ephemeral heatmap cluster directly over the W 79th St Transverse -> Columbus Ave
        // driven intersection (40.7821, -73.9766) so the Mach-E avatar drives over it at 0:45-1:10.
        return listOf(
            AlertEncounter(
                id = "ephemeral_loop_hm_1",
                lat = 40.7821,
                lng = -73.9766,
                roadName = "W 79th St Transverse",
                band = RadarBand.KA,
                frequencyGhz = 34.712,
                initialBars = 5,
                peakBars = 8,
                direction = RadarDirection.FRONT,
                speedMph = 24.0,
                speedLimitMph = 25,
                sabreCorroborated = true,
                startedAtMs = nowMs - 3_600_000L,
                endedAtMs = nowMs - 3_580_000L,
                tags = listOf(AlertClassTag.LEO_KA_STALKER_347)
            ),
            AlertEncounter(
                id = "ephemeral_loop_hm_2",
                lat = 40.7822,
                lng = -73.9768,
                roadName = "W 79th St Transverse",
                band = RadarBand.KA,
                frequencyGhz = 34.712,
                initialBars = 4,
                peakBars = 7,
                direction = RadarDirection.FRONT,
                speedMph = 22.0,
                speedLimitMph = 25,
                sabreCorroborated = true,
                startedAtMs = nowMs - 7_200_000L,
                endedAtMs = nowMs - 7_180_000L,
                tags = listOf(AlertClassTag.LEO_KA_STALKER_347)
            ),
            AlertEncounter(
                id = "ephemeral_loop_hm_3",
                lat = 40.7820,
                lng = -73.9764,
                roadName = "Columbus Ave",
                band = RadarBand.KA,
                frequencyGhz = 35.504,
                initialBars = 4,
                peakBars = 6,
                direction = RadarDirection.FRONT,
                speedMph = 25.0,
                speedLimitMph = 25,
                sabreCorroborated = false,
                startedAtMs = nowMs - 10_800_000L,
                endedAtMs = nowMs - 10_780_000L,
                tags = listOf(AlertClassTag.LEO_KA_KUSTOM_355)
            )
        )
    }

    /**
     * Interpolates a smooth 1 Hz vehicle pose along the 12-keyframe NY-9A -> W 79th -> Columbus -> E 84th
     * corridor across [LOOP_NAV_DURATION_SEC] (`150s`), overriding speed/limit during scripted timeline windows.
     */
    private fun interpolateLoopCorridorPose(sec: Int): CorridorKeyframe {
        val clampedSec = sec.coerceIn(0, LOOP_NAV_DURATION_SEC - 1)
        // Map timeline windows smoothly onto corridor keyframes so at 0:45-1:10 we drive across
        // W 79th St Transverse -> Columbus Ave (keyframes 5 -> 7) right over (40.7821, -73.9766).
        val progressIndex: Double = when {
            clampedSec < 25 -> (clampedSec / 25.0) * 3.0 // 0.0 -> 3.0 (NY-9A N launch & cruise)
            clampedSec < 45 -> 3.0 + ((clampedSec - 25) / 20.0) * 2.0 // 3.0 -> 5.0 (Approach Exit 10 -> W 79th)
            clampedSec < 70 -> 5.0 + ((clampedSec - 45) / 25.0) * 2.3 // 5.0 -> 7.3 (W 79th Transverse -> Columbus)
            clampedSec < 90 -> 7.3 + ((clampedSec - 70) / 20.0) * 1.2 // 7.3 -> 8.5 (Columbus Ave Northbound)
            clampedSec < 115 -> 8.5 + ((clampedSec - 90) / 25.0) * 1.3 // 8.5 -> 9.8 (Columbus Ave -> E 84th turn)
            clampedSec < 140 -> 9.8 + ((clampedSec - 115) / 25.0) * 1.2 // 9.8 -> 11.0 (E 84th St Eastbound)
            else -> 11.0 // Final 10s approach on E 84th St
        }
        val lowIdx = progressIndex.toInt().coerceIn(0, corridorKeyframes.lastIndex)
        val highIdx = (lowIdx + 1).coerceAtMost(corridorKeyframes.lastIndex)
        val frac = (progressIndex - lowIdx).coerceIn(0.0, 1.0)
        val a = corridorKeyframes[lowIdx]
        val b = corridorKeyframes[highIdx]

        val lat = if (clampedSec >= 140) {
            val f = ((clampedSec - 140) / 9.0).coerceIn(0.0, 1.0)
            a.lat + (ny9aDestination.lat - a.lat) * f
        } else {
            a.lat + (b.lat - a.lat) * frac
        }
        val lng = if (clampedSec >= 140) {
            val f = ((clampedSec - 140) / 9.0).coerceIn(0.0, 1.0)
            a.lng + (ny9aDestination.lng - a.lng) * f
        } else {
            a.lng + (b.lng - a.lng) * frac
        }
        val bearing = (a.bearingDeg + (b.bearingDeg - a.bearingDeg) * frac.toFloat())
        val baseAlt = (a.altitudeFeet + (b.altitudeFeet - a.altitudeFeet) * frac).roundToInt()

        // Scripted speed & speed limit overrides per timeline window:
        // 1:10-1:30 (70..89s): Overspeed 62 mph in a 50 mph zone
        // 2:05-2:20 (125..139s): 28 mph movement (> 3 mph recovery gate)
        // 2:20-2:30 (140..149s): Smooth slowdown 18 -> 6 mph into arrival
        val speedMph: Double
        val speedLimitMph: Int
        when (clampedSec) {
            in 0..5 -> {
                speedMph = 18.0 + clampedSec * 5.5
                speedLimitMph = 50
            }
            in 70..89 -> {
                speedMph = 62.0
                speedLimitMph = 50
            }
            in 125..139 -> {
                speedMph = 28.0
                speedLimitMph = 25
            }
            in 140..149 -> {
                val f = ((clampedSec - 140) / 9.0).coerceIn(0.0, 1.0)
                speedMph = 18.0 - 12.0 * f
                speedLimitMph = 25
            }
            else -> {
                speedMph = (a.speedMph + (b.speedMph - a.speedMph) * frac).coerceAtLeast(14.0)
                speedLimitMph = a.speedLimitMph
            }
        }

        val interpStepDist = if (clampedSec >= 140) {
            // Final approach: 180 ft (55m) draining down to 15 ft (5m) for close-approach amber progress bar
            val f = ((clampedSec - 140) / 9.0).coerceIn(0.0, 1.0)
            (55.0 * (1.0 - f) + 5.0 * f).roundToInt()
        } else if (a.stepIndex == b.stepIndex) {
            (a.stepDistanceMeters + (b.stepDistanceMeters - a.stepDistanceMeters) * frac).roundToInt().coerceAtLeast(18)
        } else {
            a.stepDistanceMeters
        }
        val interpRemMeters = if (clampedSec >= 140) {
            interpStepDist
        } else {
            (a.remainingMeters + (b.remainingMeters - a.remainingMeters) * frac).roundToInt().coerceAtLeast(interpStepDist)
        }
        val interpRemSec = (LOOP_NAV_DURATION_SEC - clampedSec).coerceAtLeast(1)

        return a.copy(
            lat = lat,
            lng = lng,
            bearingDeg = bearing,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            altitudeFeet = baseAlt,
            stepDistanceMeters = interpStepDist,
            remainingMeters = interpRemMeters,
            remainingSeconds = interpRemSec
        )
    }

    private fun recordEphemeralLoopStepTelemetry(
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

    /**
     * Segment 1 — Active Navigation (`150s` / `0..149`):
     * Executes the 8 scripted timeline windows along NY-9A North -> W 79th St Transverse -> Columbus Ave -> E 84th St.
     */
    private fun emitLoopNavSecond(sec: Int, cycleStartedAtMs: Long, nowMs: Long) {
        val pose = interpolateLoopCorridorPose(sec)
        val isGpsDropout = sec in 125..129 // 2:05-2:10 (5s GPS SIGNAL LOST dropout)
        val isBriefReroute = sec in 115..117 // 1:55-1:58 (2.5s brief reroute)
        val isRapidCompoundTurns = sec in 45..69 // 0:45-1:10 (Primary + NEXT + THEN cascade + Waze/Heatmap pass)

        val accuracyMeters = if (isGpsDropout) 48.0f else 6.5f
        val location = buildReplayLocation(pose, nowMs, accuracyMeters)
        if (!isGpsDropout) {
            lastValidReplayLocation = location
        }
        val carPoint = LatLngPoint(pose.lat, pose.lng)
        val headingDeg = pose.bearingDeg.toDouble()

        // Force Uniden R8 Connected baseline (R8 LIVE, supportsArrows = true)
        val isMutedNow = RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.r8Muted.value
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected(
                deviceName = "Uniden R8 (Loop)",
                deviceAddress = "00:R8:LO:OP:79:4C",
                isMuted = isMutedNow
            )
        )
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)

        // Publish Location, Road, Speed Limit, and Free-Drive Info
        RadarAppState.updateLocation(location)
        RadarAppState.updateCurrentRoadName(pose.currentRoad)
        RadarAppState.updateSpeedLimitMph(pose.speedLimitMph)
        RadarAppState.updateFreeDriveLocationInfo(
            FreeDriveLocationInfo(
                streetName = pose.currentRoad,
                city = "New York",
                state = "NY",
                altitudeFeet = if (isGpsDropout) null else pose.altitudeFeet,
                updatedAtMs = nowMs
            )
        )

        // GPS Dropout window (2:05-2:10) vs recovery (2:10-2:20)
        if (isGpsDropout) {
            val elapsedLossMs = ((sec - 125) + 1) * 1000L
            RadarAppState.updateDeadReckoningState(
                DeadReckoningState(
                    isActive = true,
                    isReconciling = false,
                    isRouteSnapped = true,
                    elapsedMs = elapsedLossMs,
                    imputedDistanceMeters = (elapsedLossMs / 1000.0) * (pose.speedMph * MPH_TO_MPS),
                    speedMps = pose.speedMph * MPH_TO_MPS,
                    speedSource = "Open Headunit Loop DR"
                )
            )
            RadarAppState.updateGpsLossMuteState(
                GpsLossMuteState(
                    isGpsLost = true,
                    isMutedForGpsLoss = true,
                    entryLat = pose.lat,
                    entryLng = pose.lng,
                    entryRoadName = "W 79th St Transverse",
                    lostSinceMs = nowMs - elapsedLossMs,
                    shouldPromptSaveZone = true
                )
            )
        } else {
            if (RadarAppState.deadReckoningState.value.isActive) {
                RadarAppState.updateDeadReckoningState(DeadReckoningState())
            }
            if (RadarAppState.gpsLossMuteState.value.isGpsLost || RadarAppState.gpsLossMuteState.value.shouldPromptSaveZone) {
                RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
            }
        }

        // Active Route & Step Preview
        val activePlan = if (isRapidCompoundTurns) rapidCompoundPlan else corridorRoutePlan
        val activeStepIdx = if (isRapidCompoundTurns) 0 else pose.stepIndex
        if (RadarAppState.activeDestination.value?.placeId != ny9aDestination.placeId) {
            RadarAppState.updateActiveDestination(ny9aDestination)
        }
        RadarAppState.updateRoutePoints(activePlan.points)
        RadarAppState.updateRouteAlternatives(listOf(activePlan), 0)
        RadarAppState.updateActiveRouteStepState(activePlan, activeStepIdx)

        val preview = when {
            isRapidCompoundTurns -> {
                val compoundProgress = ((sec - 45) / 24.0).coerceIn(0.0, 1.0)
                val primaryDistMeters = (95.0 * (1.0 - compoundProgress * 0.65)).roundToInt().coerceAtLeast(24)
                NavStepPreview(
                    instruction = "Turn left onto W 79th St",
                    roadName = "W 79th St",
                    distanceMeters = primaryDistMeters, // < 350 ft (triggers Primary + NEXT + THEN cascade)
                    remainingMeters = pose.remainingMeters,
                    remainingSeconds = pose.remainingSeconds,
                    maneuverDirection = ManeuverDirection.LEFT,
                    isRecalculating = false,
                    routingProvider = "Open Headunit Loop",
                    stepInitialDistanceMeters = 150,
                    laneGuidance = listOf(
                        LaneGuidanceOption(listOf(LaneDirection.LEFT), isRecommended = true),
                        LaneGuidanceOption(listOf(LaneDirection.STRAIGHT, LaneDirection.RIGHT), isRecommended = false)
                    ),
                    isHighwayRoad = false,
                    nextStep = NextNavStepPreview(
                        instruction = "Turn right onto Columbus Ave",
                        roadName = "Columbus Ave",
                        distanceMeters = 73, // 240 ft (< 350 ft)
                        maneuverDirection = ManeuverDirection.RIGHT
                    )
                )
            }
            isBriefReroute -> {
                NavStepPreview(
                    instruction = "Recalculating route...",
                    roadName = pose.maneuverRoad,
                    distanceMeters = pose.stepDistanceMeters,
                    remainingMeters = pose.remainingMeters,
                    remainingSeconds = pose.remainingSeconds,
                    maneuverDirection = pose.maneuverDirection,
                    isRecalculating = true,
                    routingProvider = "Open Headunit Loop",
                    stepInitialDistanceMeters = maxOf(pose.stepDistanceMeters, 150),
                    laneGuidance = pose.laneGuidance,
                    exitNumber = pose.exitNumber,
                    isHighwayRoad = pose.isHighway,
                    nextStep = pose.nextStep
                )
            }
            else -> {
                val initialStepMeters = when (pose.stepIndex) {
                    0 -> 2_897
                    1 -> 520
                    2 -> 365
                    else -> 490
                }
                NavStepPreview(
                    instruction = pose.instruction,
                    roadName = pose.maneuverRoad,
                    distanceMeters = pose.stepDistanceMeters,
                    remainingMeters = pose.remainingMeters,
                    remainingSeconds = pose.remainingSeconds,
                    maneuverDirection = pose.maneuverDirection,
                    isRecalculating = false,
                    routingProvider = "Open Headunit Loop",
                    stepInitialDistanceMeters = initialStepMeters,
                    laneGuidance = pose.laneGuidance,
                    exitNumber = pose.exitNumber,
                    isHighwayRoad = pose.isHighway,
                    nextStep = pose.nextStep
                )
            }
        }
        RadarAppState.updateNavStepPreview(preview)
        RadarAppState.updateNavSdkStatus(
            NavSdkStatus.NAVIGATING,
            if (preview.isRecalculating) "Recalculating (Open Headunit Loop)..." else "Open Headunit Loop -> ${ny9aDestination.name}"
        )

        // Reset Instant Mute on entry to a new scripted radar threat window so next threat is active
        if (sec == 70 || sec == 90) {
            RadarAppState.cancelInstantMute()
            RadarAppState.setR8Muted(false)
        }
        val effectiveMuted = RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.r8Muted.value

        var activeRadar: UnidenAlert? = null
        var wazeAlerts: List<RoadAlert> = emptyList()
        var hotspotAlert: UpcomingHotspotAlert? = null
        var activePreset = ReplayBogeyPreset.CLEAR_0

        when (sec) {
            // 1) 0:00–0:25 (0..24s): Clean cruise & primary turn countdown with Clear radar (R8 alert card hidden)
            in 0..24 -> {
                clearSyntheticRadarAndThreats(disconnectDetector = false)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 18,
                        tier = RiskTier.LOW,
                        factors = listOf("Nominal NY-9A Corridor"),
                        updatedAtMs = nowMs
                    )
                )
            }

            // 2) 0:25–0:45 (25..44s): Hotspot Countdown Solo (850 ft -> 0 ft) with NO active R8 bogey
            in 25..44 -> {
                clearSyntheticRadarAndThreats(disconnectDetector = false)
                val frac = ((sec - 25) / 19.0).coerceIn(0.0, 1.0)
                val countdownFeet = (850.0 * (1.0 - frac)).coerceAtLeast(0.0)
                val distMeters = countdownFeet * FEET_TO_METERS
                hotspotAlert = UpcomingHotspotAlert(
                    cluster = HeatMapCluster(
                        id = "loop_hotspot_solo_ny9a",
                        centerLat = 40.7834,
                        centerLng = -73.9852,
                        roadName = "NY-9A N • Exit 10 W 79th St",
                        encounterCount = 8,
                        threatScore = 76.0,
                        dominantBand = RadarBand.KA,
                        dominantFrequencyGhz = 34.712,
                        dominantTags = listOf(AlertClassTag.LEO_KA_STALKER_347),
                        peakHoursSummary = "07:00–10:00",
                        latestAiExplanation = null,
                        encounters = emptyList()
                    ),
                    distanceMeters = distMeters
                )
                RadarAppState.updateActiveHotspotAlert(hotspotAlert)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 45,
                        tier = RiskTier.MODERATE,
                        factors = listOf("Approaching Ka Hotspot"),
                        heatmapPoints = 45,
                        updatedAtMs = nowMs
                    )
                )
            }

            // 3) 0:45–1:10 (45..69s): Rapid Compound Turns + Drive Over Waze Hazard & Heatmap Blob
            in 45..69 -> {
                RadarAppState.updateActiveRadarAlert(null)
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
                RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
                RadarAppState.updateActiveHotspotAlert(null)

                // Stationary Waze Police/Hazard placed directly on the W 79th St Transverse driven path
                // at (40.7821, -73.9766) right over the ephemeral heatmap zone.
                // Avatar approaches it from 45..57s, drives directly over it around 57s, and drives 50-150 ft past it at 58..69s.
                val markerPt = LatLngPoint(40.7821, -73.9766)
                val distMeters = com.example.sabre.AheadFilter.haversineMeters(carPoint, markerPt)
                val distMiles = distMeters / 1609.344
                val transverseWaze = RoadAlert(
                    id = "loop_waze_transverse_hazard",
                    type = SabreAlertType.POLICE,
                    label = "Police",
                    description = "Police reported on W 79th St Transverse",
                    lat = markerPt.lat,
                    lng = markerPt.lng,
                    timestampSec = cycleStartedAtMs / 1000L,
                    confidenceThumbs = 5,
                    distanceMiles = distMiles,
                    roadName = "W 79th St Transverse",
                    source = "WAZE",
                    bearingDeg = 119.0
                )
                wazeAlerts = listOf(transverseWaze)
                RadarAppState.updateSabreAlerts(wazeAlerts, wazeAlerts, FilterMode.ROUTE_CORRIDOR)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 54,
                        tier = RiskTier.MODERATE,
                        factors = listOf("Waze Police + Heatmap Zone"),
                        heatmapPoints = 28,
                        sabrePoints = 26,
                        updatedAtMs = nowMs
                    )
                )
            }

            // 4) 1:10–1:30 (70..89s): Overspeed (62 mph in 50 mph zone) + High Risk (RISK >= 70) + 1-Bogey R8 Ka Front (34.712 GHz)
            in 70..89 -> {
                activePreset = ReplayBogeyPreset.SINGLE_R8
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
                RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
                RadarAppState.updateActiveHotspotAlert(null)

                val singleKa = UnidenAlert(
                    id = "loop_r8_single_ka_34712",
                    band = RadarBand.KA,
                    frequencyGhz = 34.712,
                    signalBars = 6,
                    maxBars = 8,
                    direction = RadarDirection.FRONT,
                    isMuted = effectiveMuted,
                    timestampMs = nowMs
                )
                activeRadar = singleKa
                RadarAppState.updateActiveRadarAlert(singleKa)
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "KA_34.712_FRONT",
                        alertId = singleKa.id,
                        band = RadarBand.KA,
                        frequencyGhz = 34.712,
                        direction = RadarDirection.FRONT,
                        signalBars = 6,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Single Front",
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.updateRfIntelligence(bogeys = 1, instantOn = false, suppressionReason = null)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 78,
                        tier = RiskTier.CRITICAL,
                        factors = listOf("Ka 34.712 GHz Front", "Overspeed 62/50 mph"),
                        radarPoints = 52,
                        heatmapPoints = 26,
                        updatedAtMs = nowMs
                    )
                )
            }

            // 5) 1:30–1:55 (90..114s): Multi-Threat Stress Test (90..109s: 3-Bogey R8 + Hotspot + Waze Heavy Traffic & Police; 110..114s: return to Clear)
            in 90..109 -> {
                activePreset = ReplayBogeyPreset.MULTI_3_R8
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)

                val primaryKa = UnidenAlert(
                    id = "loop_r8_multi_ka_34712",
                    band = RadarBand.KA,
                    frequencyGhz = 34.712,
                    signalBars = 7,
                    maxBars = 8,
                    direction = RadarDirection.FRONT,
                    isMuted = effectiveMuted,
                    timestampMs = nowMs,
                    isCorrelatedThreat = true
                )
                activeRadar = primaryKa
                RadarAppState.updateActiveRadarAlert(primaryKa)
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "KA_34.712_FRONT",
                        alertId = primaryKa.id,
                        band = RadarBand.KA,
                        frequencyGhz = 34.712,
                        direction = RadarDirection.FRONT,
                        signalBars = 7,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Strong Front",
                        isCorrelatedThreat = true,
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "KA_35.504_SIDE",
                        alertId = "loop_r8_multi_ka_35504",
                        band = RadarBand.KA,
                        frequencyGhz = 35.504,
                        direction = RadarDirection.SIDE,
                        signalBars = 4,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Medium Side",
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "K_24.150_REAR",
                        alertId = "loop_r8_multi_k_24150",
                        band = RadarBand.K,
                        frequencyGhz = 24.150,
                        direction = RadarDirection.REAR,
                        signalBars = 2,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Weak Rear",
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.updateRfIntelligence(bogeys = 3, instantOn = false, suppressionReason = null)

                wazeAlerts = listOf(
                    RoadAlert(
                        id = "loop_waze_stress_police",
                        type = SabreAlertType.POLICE,
                        label = "Police",
                        description = "Police ahead on Columbus Ave",
                        lat = carPoint.lat + 0.0022,
                        lng = carPoint.lng + 0.0011,
                        timestampSec = nowMs / 1000L,
                        confidenceThumbs = 7,
                        distanceMiles = 0.17,
                        roadName = "Columbus Ave",
                        source = "WAZE",
                        bearingDeg = headingDeg
                    ),
                    RoadAlert(
                        id = "loop_waze_stress_traffic",
                        type = SabreAlertType.HAZARD,
                        label = "Heavy Traffic",
                        description = "Heavy Traffic Jam ahead",
                        lat = carPoint.lat + 0.0014,
                        lng = carPoint.lng + 0.0007,
                        timestampSec = nowMs / 1000L,
                        confidenceThumbs = 4,
                        distanceMiles = 0.11,
                        roadName = "Columbus Ave",
                        source = "WAZE",
                        bearingDeg = headingDeg
                    )
                )
                RadarAppState.updateSabreAlerts(wazeAlerts, wazeAlerts, FilterMode.ROUTE_CORRIDOR)

                val stressFrac = ((sec - 90) / 19.0).coerceIn(0.0, 1.0)
                val stressHotspotFeet = 650.0 - 450.0 * stressFrac
                hotspotAlert = UpcomingHotspotAlert(
                    cluster = HeatMapCluster(
                        id = "loop_hotspot_stress_columbus",
                        centerLat = carPoint.lat + 0.0018,
                        centerLng = carPoint.lng + 0.0009,
                        roadName = "Columbus Ave • E 84th St",
                        encounterCount = 11,
                        threatScore = 92.0,
                        dominantBand = RadarBand.KA,
                        dominantFrequencyGhz = 34.712,
                        dominantTags = listOf(AlertClassTag.LEO_KA_STALKER_347),
                        peakHoursSummary = "07:00–10:00",
                        latestAiExplanation = null,
                        encounters = emptyList()
                    ),
                    distanceMeters = stressHotspotFeet * FEET_TO_METERS
                )
                RadarAppState.updateActiveHotspotAlert(hotspotAlert)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 92,
                        tier = RiskTier.CRITICAL,
                        factors = listOf("3-Bogey R8 + Waze Police + Hotspot"),
                        heatmapPoints = 25,
                        sabrePoints = 25,
                        radarPoints = 27,
                        correlatedThreatBoost = 15,
                        updatedAtMs = nowMs
                    )
                )
            }

            // 1:50–2:30 (110..149s): Return to Clear (card hides) across Brief Reroute, GPS Dropout, and Final Approach
            else -> {
                clearSyntheticRadarAndThreats(disconnectDetector = false)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 20,
                        tier = RiskTier.LOW,
                        factors = listOf("Clear Corridor"),
                        updatedAtMs = nowMs
                    )
                )
            }
        }

        // Append any ephemeral in-memory user-reported alerts created via REPORT button during the loop
        val driverReports = RadarAppState.driverReportedAlerts.value
        val combinedWaze = if (driverReports.isEmpty()) wazeAlerts else (wazeAlerts + driverReports)
        if (driverReports.isNotEmpty()) {
            RadarAppState.updateSabreAlerts(combinedWaze, combinedWaze, FilterMode.ROUTE_CORRIDOR)
        }

        recomputeUnifiedThreats(
            carPoint = carPoint,
            headingDeg = headingDeg,
            activeRadar = activeRadar,
            aheadAlerts = combinedWaze,
            upcomingHotspot = hotspotAlert,
            nowMs = nowMs
        )

        val radarCountSoFar = when {
            sec >= 90 -> 4
            sec >= 70 -> 1
            else -> 0
        }
        val hazardCountSoFar = when {
            sec >= 90 -> 3
            sec >= 45 -> 1
            else -> 0
        } + driverReports.size

        recordEphemeralLoopStepTelemetry(
            lat = pose.lat,
            lng = pose.lng,
            speedMph = pose.speedMph,
            bearingDeg = pose.bearingDeg,
            altitudeFeet = pose.altitudeFeet,
            isGpsDropout = isGpsDropout,
            elapsedCycleSec = sec,
            activeDestinationName = ny9aDestination.name,
            radarHitsCount = radarCountSoFar,
            hazardHitsCount = hazardCountSoFar,
            nowMs = nowMs
        )

        if (!RadarAppState.carSessionActive.value) {
            emitBenchClusterPacketPreview(
                destination = ny9aDestination,
                step = preview,
                currentRoad = pose.currentRoad,
                speedMps = pose.speedMph * MPH_TO_MPS,
                activePlan = activePlan,
                nowMs = nowMs
            )
        }

        val activeFault = when {
            isRapidCompoundTurns -> ReplayFaultMode.RAPID_COMPOUND_TURNS
            isBriefReroute -> ReplayFaultMode.BRIEF_REROUTE
            isGpsDropout -> ReplayFaultMode.GPS_DROPOUT
            else -> ReplayFaultMode.NONE
        }
        val faultRemSec = when {
            isRapidCompoundTurns -> (70 - sec).coerceAtLeast(1)
            isBriefReroute -> (118 - sec).coerceAtLeast(1)
            isGpsDropout -> (130 - sec).coerceAtLeast(1)
            else -> 0
        }
        val navPhaseLabel = String.format(Locale.US, "NAV %02d:%02d / 02:30", sec / 60, sec % 60)
        val stepDistLabel = ThreatDistanceFormatter.formatDistanceMeters(preview.distanceMeters.toDouble())

        _state.value = _state.value.copy(
            isSimulationLoopActive = true,
            loopPhaseLabel = navPhaseLabel,
            isFreeDrive = false,
            activeFault = activeFault,
            faultRemainingSec = faultRemSec,
            bogeyPreset = activePreset,
            corridorSegmentLabel = when {
                isGpsDropout -> "W 79th Transverse • GPS LOST"
                isBriefReroute -> "${pose.segmentLabel} • Rerouting"
                isRapidCompoundTurns -> "W 79th -> Columbus • Compound Turns"
                else -> pose.segmentLabel
            },
            simulatedSpeedMph = pose.speedMph,
            simulatedAltitudeFeet = pose.altitudeFeet,
            stepDistanceLabel = stepDistLabel,
            tickCount = _state.value.tickCount + 1L
        )
    }

    /**
     * Segment 2 — Arrival Debrief Card (Gated Transition):
     * Triggers normal `ARRIVED` state cleanly, sends `navigationEnded()` to cluster, animates North-up
     * full-route overview camera with encounter-only pins, and displays the 20s Trip Summary debrief card.
     */
    private fun emitLoopArrivalSegment(cycleStartedAtMs: Long, nowMs: Long) {
        clearSyntheticRadarAndThreats(disconnectDetector = false)
        RadarAppState.updateDeadReckoningState(DeadReckoningState())
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())

        val arrivalLoc = Location("sync4a_self_mode_replay").apply {
            latitude = ny9aDestination.lat
            longitude = ny9aDestination.lng
            bearing = 118f
            speed = 0f
            altitude = 165 * FEET_TO_METERS
            accuracy = 5.5f
            time = nowMs
        }
        lastValidReplayLocation = arrivalLoc
        lastSimulatedSpeedMph = 0.0
        RadarAppState.updateLocation(arrivalLoc)
        RadarAppState.updateCurrentRoadName("E 84th St")
        RadarAppState.updateSpeedLimitMph(25)

        // End active navigation so ClusterNavigationController emits navigationEnded()
        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateRoutePoints(emptyList())
        RadarAppState.updateRouteAlternatives(emptyList(), 0)
        RadarAppState.updateActiveRouteStepState(null, 0)
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Arrived at ${ny9aDestination.name}")
        if (!RadarAppState.carSessionActive.value) {
            ClusterPacketMirrorBus.resetToIdle(nowMs)
        }

        val routeSnapshot = synchronized(loopTrailPoints) {
            if (loopTrailPoints.size >= 2) loopTrailPoints.toList() else corridorRoutePlan.points
        }
        val liveBucket = RadarAppState.telemetryGaugeState.value.liveBucket
        val ephemeralSummary = TripSummary(
            id = "ephemeral_loop_arrival_$cycleStartedAtMs",
            startedAtMs = cycleStartedAtMs,
            endedAtMs = nowMs,
            distanceMiles = 3.22,
            averageSpeedMph = 31.4,
            maxSpeedMph = 62.0,
            radarAlertsCount = 4,
            hazardAlertsCount = 3,
            speedTrapsCount = 2,
            destinationName = ny9aDestination.name,
            completedRoutePoints = routeSnapshot,
            encounterPins = listOf(
                TripEncounterPin(
                    id = "loop_pin_waze_transverse",
                    kind = TripEncounterKind.REPORTED_TRAP,
                    lat = 40.7821,
                    lng = -73.9766,
                    label = "Police"
                ),
                TripEncounterPin(
                    id = "loop_pin_ka_columbus",
                    kind = TripEncounterKind.RADAR_HIT,
                    lat = 40.7838,
                    lng = -73.9749,
                    label = "Ka 34.712"
                ),
                TripEncounterPin(
                    id = "loop_pin_multi_84th",
                    kind = TripEncounterKind.RADAR_HIT,
                    lat = 40.7852,
                    lng = -73.9739,
                    label = "3-Bogey Ka/K"
                )
            ),
            originPoint = routeSnapshot.firstOrNull(),
            destinationPoint = routeSnapshot.lastOrNull(),
            vehicleId = RadarAppState.activeVehicleProfile.value.id,
            vehicleName = RadarAppState.activeVehicleProfile.value.displayName,
            radarBandCounts = mapOf(RadarBand.KA to 3, RadarBand.K to 1),
            peakCombinedG = liveBucket.peakCombinedG.takeIf { it > 0.0 } ?: 0.34,
            peakLateralG = liveBucket.peakLateralG.takeIf { it > 0.0 } ?: 0.28,
            peakAccelG = liveBucket.peakAccelG.takeIf { it > 0.0 } ?: 0.22,
            peakBrakeG = liveBucket.peakBrakeG.takeIf { it > 0.0 } ?: 0.25,
            elevationGainMeters = liveBucket.totalClimbMeters.takeIf { it > 0.0 } ?: 44.2,
            elevationLossMeters = liveBucket.totalDescentMeters.takeIf { it > 0.0 } ?: 30.5
        )
        // Publish strictly to in-memory completedTripSummary flow (never TripSummaryStore!)
        RadarAppState.publishCompletedTripSummary(ephemeralSummary)

        _state.value = _state.value.copy(
            isSimulationLoopActive = true,
            loopPhaseLabel = "ARRIVED (waiting for dismiss)",
            isFreeDrive = false,
            activeFault = ReplayFaultMode.NONE,
            faultRemainingSec = 0,
            bogeyPreset = ReplayBogeyPreset.CLEAR_0,
            corridorSegmentLabel = "Arrived • ${ny9aDestination.name}",
            simulatedSpeedMph = 0.0,
            simulatedAltitudeFeet = 165,
            stepDistanceLabel = "0 ft",
            tickCount = _state.value.tickCount + 1L
        )
    }

    /**
     * Segment 3 — Moving Free-Drive (`45s` / `0..44`):
     * Resumes moving along E 84th St -> Fifth Ave with no active route, showing the Free-Drive Location Card
     * in top-left and cycling through Clear (0:00-0:12), Waze Hazard/Police pass (0:12-0:24),
     * Uniden R8 Directional Ka Alert (0:24-0:36), and Clear wind-down (0:36-0:45).
     */
    private fun emitLoopFreeDriveSecond(sec: Int, cycleStartedAtMs: Long, nowMs: Long) {
        val clampedSec = sec.coerceIn(0, LOOP_FREE_DRIVE_DURATION_SEC - 1)
        val frac = clampedSec / (LOOP_FREE_DRIVE_DURATION_SEC - 1).toDouble()
        // Smooth path east on E 84th St turning south onto Fifth Ave:
        // (40.7794, -73.9602) -> (40.7818, -73.9568)
        val startLat = 40.7794
        val startLng = -73.9602
        val endLat = 40.7830
        val endLng = -73.9566
        val lat = startLat + (endLat - startLat) * frac
        val lng = startLng + (endLng - startLng) * frac
        val bearingDeg = if (clampedSec < 18) 118f else 28f
        val currentRoad = if (clampedSec < 18) "E 84th St" else "Fifth Ave"
        val speedMph = 24.0 + 6.0 * sin(clampedSec * 0.22)
        val altitudeFeet = (165 + 32 * sin(clampedSec * 0.14)).roundToInt()

        val location = Location("sync4a_self_mode_replay").apply {
            latitude = lat
            longitude = lng
            bearing = bearingDeg
            speed = (speedMph * MPH_TO_MPS).toFloat()
            altitude = altitudeFeet * FEET_TO_METERS
            accuracy = 6.0f
            time = nowMs
        }
        lastValidReplayLocation = location
        val carPoint = LatLngPoint(lat, lng)

        // Ensure no active route is present so Top-Left displays Free-Drive Location Card
        if (RadarAppState.activeDestination.value != null) {
            RadarAppState.updateActiveDestination(null)
        }
        if (RadarAppState.navStepPreview.value != null) {
            RadarAppState.updateNavStepPreview(null)
        }
        if (RadarAppState.routePoints.value.isNotEmpty()) {
            RadarAppState.updateRoutePoints(emptyList())
            RadarAppState.updateRouteAlternatives(emptyList(), 0)
            RadarAppState.updateActiveRouteStepState(null, 0)
        }
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Open Headunit Loop • Free-Drive")

        RadarAppState.updateLocation(location)
        RadarAppState.updateCurrentRoadName(currentRoad)
        RadarAppState.updateSpeedLimitMph(25)
        RadarAppState.updateFreeDriveLocationInfo(
            FreeDriveLocationInfo(
                streetName = currentRoad,
                city = "New York",
                state = "NY",
                altitudeFeet = altitudeFeet,
                updatedAtMs = nowMs
            )
        )

        if (clampedSec == 24) {
            RadarAppState.cancelInstantMute()
            RadarAppState.setR8Muted(false)
        }
        val effectiveMuted = RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.isManualMuteActive(nowMs) ||
            RadarAppState.r8Muted.value
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected(
                deviceName = "Uniden R8 (Loop)",
                deviceAddress = "00:R8:LO:OP:79:4C",
                isMuted = effectiveMuted
            )
        )
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)

        var activeRadar: UnidenAlert? = null
        var wazeAlerts: List<RoadAlert> = emptyList()
        var activePreset = ReplayBogeyPreset.CLEAR_0

        when (clampedSec) {
            // 0:00–0:12 (0..11s): Clear Free-Drive baseline
            in 0..11 -> {
                clearSyntheticRadarAndThreats(disconnectDetector = false)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(score = 14, tier = RiskTier.LOW, updatedAtMs = nowMs)
                )
            }

            // 0:12–0:24 (12..23s): Free-Drive Waze Road Hazard / Police alert pill + upright map marker ahead (drive past to confirm culling)
            in 12..23 -> {
                RadarAppState.updateActiveRadarAlert(null)
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
                RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
                RadarAppState.updateActiveHotspotAlert(null)

                // Place marker at t=18s position along the free-drive path so avatar approaches (12..17s) and drives past (18..23s)
                val markerFrac = 18.0 / (LOOP_FREE_DRIVE_DURATION_SEC - 1).toDouble()
                val markerPt = LatLngPoint(
                    lat = startLat + (endLat - startLat) * markerFrac,
                    lng = startLng + (endLng - startLng) * markerFrac
                )
                val distMiles = com.example.sabre.AheadFilter.haversineMeters(carPoint, markerPt) / 1609.344
                val freeDriveWaze = RoadAlert(
                    id = "loop_freedrive_waze_police",
                    type = SabreAlertType.POLICE,
                    label = "Police",
                    description = "Police ahead on Fifth Ave",
                    lat = markerPt.lat,
                    lng = markerPt.lng,
                    timestampSec = cycleStartedAtMs / 1000L,
                    confidenceThumbs = 5,
                    distanceMiles = distMiles,
                    roadName = currentRoad,
                    source = "WAZE",
                    bearingDeg = bearingDeg.toDouble()
                )
                wazeAlerts = listOf(freeDriveWaze)
                RadarAppState.updateSabreAlerts(wazeAlerts, wazeAlerts, FilterMode.CRUISE_CONE)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 48,
                        tier = RiskTier.MODERATE,
                        factors = listOf("Free-Drive Waze Police"),
                        sabrePoints = 48,
                        updatedAtMs = nowMs
                    )
                )
            }

            // 0:24–0:36 (24..35s): Free-Drive Uniden R8 Directional Ka Alert (card appears 24..32s, then clears 33..35s)
            in 24..32 -> {
                activePreset = ReplayBogeyPreset.SINGLE_R8
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
                RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
                RadarAppState.updateActiveHotspotAlert(null)

                val freeKa = UnidenAlert(
                    id = "loop_freedrive_r8_ka_34712",
                    band = RadarBand.KA,
                    frequencyGhz = 34.712,
                    signalBars = 6,
                    maxBars = 8,
                    direction = RadarDirection.FRONT,
                    isMuted = effectiveMuted,
                    timestampMs = nowMs
                )
                activeRadar = freeKa
                RadarAppState.updateActiveRadarAlert(freeKa)
                RadarAppState.upsertTrackedBogey(
                    TrackedBogey(
                        key = "KA_34.712_FRONT",
                        alertId = freeKa.id,
                        band = RadarBand.KA,
                        frequencyGhz = 34.712,
                        direction = RadarDirection.FRONT,
                        signalBars = 6,
                        maxBars = 8,
                        status = BogeyTelemetryStatus.LIVE_THREAT,
                        detailLabel = "Free-Drive Front",
                        lastSeenMs = nowMs
                    ),
                    nowMs = nowMs,
                    ttlMs = 30_000L
                )
                RadarAppState.updateRfIntelligence(bogeys = 1, instantOn = false, suppressionReason = null)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 66,
                        tier = RiskTier.HIGH,
                        factors = listOf("Free-Drive Ka 34.712 GHz"),
                        radarPoints = 66,
                        updatedAtMs = nowMs
                    )
                )
            }

            // 0:33–0:45 (33..44s): Clear Free-Drive wind-down
            else -> {
                clearSyntheticRadarAndThreats(disconnectDetector = false)
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(score = 12, tier = RiskTier.LOW, updatedAtMs = nowMs)
                )
            }
        }

        val driverReports = RadarAppState.driverReportedAlerts.value
        val combinedWaze = if (driverReports.isEmpty()) wazeAlerts else (wazeAlerts + driverReports)
        if (driverReports.isNotEmpty()) {
            RadarAppState.updateSabreAlerts(combinedWaze, combinedWaze, FilterMode.CRUISE_CONE)
        }

        recomputeUnifiedThreats(
            carPoint = carPoint,
            headingDeg = bearingDeg.toDouble(),
            activeRadar = activeRadar,
            aheadAlerts = combinedWaze,
            upcomingHotspot = null,
            nowMs = nowMs
        )

        recordEphemeralLoopStepTelemetry(
            lat = lat,
            lng = lng,
            speedMph = speedMph,
            bearingDeg = bearingDeg,
            altitudeFeet = altitudeFeet,
            isGpsDropout = false,
            elapsedCycleSec = LOOP_NAV_DURATION_SEC + clampedSec,
            activeDestinationName = null,
            radarHitsCount = if (clampedSec >= 24) 5 else 4,
            hazardHitsCount = (if (clampedSec >= 12) 4 else 3) + driverReports.size,
            nowMs = nowMs
        )

        val freePhaseLabel = String.format(Locale.US, "FREE DRIVE %02d:%02d / 00:45", clampedSec / 60, clampedSec % 60)
        _state.value = _state.value.copy(
            isSimulationLoopActive = true,
            loopPhaseLabel = freePhaseLabel,
            isFreeDrive = true,
            activeFault = ReplayFaultMode.NONE,
            faultRemainingSec = 0,
            bogeyPreset = activePreset,
            corridorSegmentLabel = "Free-Drive • $currentRoad",
            simulatedSpeedMph = speedMph,
            simulatedAltitudeFeet = altitudeFeet,
            stepDistanceLabel = "--",
            tickCount = _state.value.tickCount + 1L
        )
    }

    private fun recomputeUnifiedThreats(
        carPoint: LatLngPoint,
        headingDeg: Double,
        activeRadar: UnidenAlert?,
        aheadAlerts: List<RoadAlert>,
        upcomingHotspot: UpcomingHotspotAlert?,
        nowMs: Long
    ) {
        val settings = RadarAppState.settings.value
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

    private fun buildReplayLocation(
        frame: CorridorKeyframe,
        nowMs: Long,
        accuracyMeters: Float
    ): Location {
        return Location("sync4a_self_mode_replay").apply {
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
