package com.example.service

import com.example.state.ActiveCameraAlert
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.BogeyTelemetryStatus
import com.example.state.DetectorCapabilities
import com.example.state.DetectorSessionMode
import com.example.state.EnforcementRiskState
import com.example.state.FilterMode
import com.example.state.HeatMapCluster
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.LaserJammerState
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarMuteReason
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.TelemetryGaugeBucket
import com.example.state.TrackedBogey
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.TripEncounterKind
import com.example.state.TripEncounterPin
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UpcomingHotspotAlert
import com.example.state.UpcomingRoadControl
import com.example.uniden.V1EspPacketCodec
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

internal data class CorridorKeyframe(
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

/**
 * Road-snapped Free-Drive Manhattan street path segment for Segment 3.
 */
internal data class FreeDriveWaysegment(
    val point: LatLngPoint,
    val roadName: String
)

internal data class PolylineSample(
    val point: LatLngPoint,
    val bearingDeg: Float,
    val segmentIndex: Int,
    val distanceAlongMeters: Double,
    val totalLengthMeters: Double
)

internal data class LoopThreatWindowResult(
    val activeRadar: UnidenAlert?,
    val wazeAlerts: List<RoadAlert>,
    val hotspotAlert: UpcomingHotspotAlert?,
    val activePreset: ReplayBogeyPreset
)

/**
 * Static corridor geometry, turn-step plans, speed-limit segment tables, and synthetic
 * multi-bogey / Waze / hotspot event payloads for [SelfModeDriveReplayEngine].
 */
internal object SelfModeCorridorFixtures {

    private const val FEET_TO_METERS = 0.3048

    val ny9aDestination = RouteDestination(
        placeId = "replay_ny9a_e84th",
        name = "East 84th St & Madison Ave",
        address = "E 84th St, New York, NY 10028",
        lat = 40.7794,
        lng = -73.9602
    )

    val corridorKeyframes: List<CorridorKeyframe> = listOf(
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
            nextStep = NextNavStepPreview("Turn left onto Columbus Ave", "Columbus Ave", 520, ManeuverDirection.LEFT)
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
            nextStep = NextNavStepPreview("Turn left onto Columbus Ave", "Columbus Ave", 520, ManeuverDirection.LEFT)
        ),
        CorridorKeyframe(
            segmentLabel = "NY-9A N • Cruise 58 mph",
            currentRoad = "NY-9A N (Henry Hudson Pkwy)",
            lat = 40.7720, lng = -73.9917, bearingDeg = 26f,
            speedMph = 58.0, speedLimitMph = 50, altitudeFeet = 148,
            stepIndex = 0, stepDistanceMeters = 1_609, remainingMeters = 3_892, remainingSeconds = 315,
            instruction = "Exit right toward W 79th St", maneuverRoad = "W 79th St Transverse",
            maneuverDirection = ManeuverDirection.RAMP_RIGHT, exitNumber = "10", isHighway = true,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.SLIGHT_RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Turn left onto Columbus Ave", "Columbus Ave", 520, ManeuverDirection.LEFT)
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
            speedMph = 28.0, speedLimitMph = 30, altitudeFeet = 178,
            stepIndex = 0, stepDistanceMeters = 122, remainingMeters = 2_405, remainingSeconds = 228,
            instruction = "Exit right toward W 79th St", maneuverRoad = "W 79th St Transverse",
            maneuverDirection = ManeuverDirection.RAMP_RIGHT, exitNumber = "10", isHighway = true,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Turn left onto Columbus Ave", "Columbus Ave", 520, ManeuverDirection.LEFT)
        ),
        // 5-7: West 79th St Transverse, alt climbs 195 -> 240 ft (urban surface street 15-30 mph, LIMIT 25)
        CorridorKeyframe(
            segmentLabel = "W 79th St Transverse",
            currentRoad = "W 79th St Transverse",
            lat = 40.7842, lng = -73.9818, bearingDeg = 118f,
            speedMph = 25.0, speedLimitMph = 25, altitudeFeet = 198,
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
            speedMph = 20.0, speedLimitMph = 25, altitudeFeet = 224,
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
            speedMph = 16.0, speedLimitMph = 25, altitudeFeet = 238,
            stepIndex = 1, stepDistanceMeters = 24, remainingMeters = 1_684, remainingSeconds = 165,
            instruction = "Turn left onto Columbus Ave", maneuverRoad = "Columbus Ave",
            maneuverDirection = ManeuverDirection.LEFT, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.LEFT), isRecommended = true),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false)
            ),
            nextStep = NextNavStepPreview("Turn right onto E 84th St", "E 84th St", 420, ManeuverDirection.RIGHT)
        ),
        // 8-9: Columbus Ave, alt 252 -> 265 ft (urban surface street 15-30 mph, LIMIT 25)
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
            nextStep = NextNavStepPreview("Arrive at East 84th St & Madison Ave", "Madison Ave", 910, ManeuverDirection.ARRIVE)
        ),
        CorridorKeyframe(
            segmentLabel = "Columbus Ave • 80 ft to E 84th",
            currentRoad = "Columbus Ave",
            lat = 40.7852, lng = -73.9739, bearingDeg = 28f,
            speedMph = 17.0, speedLimitMph = 25, altitudeFeet = 265,
            stepIndex = 2, stepDistanceMeters = 24, remainingMeters = 969, remainingSeconds = 104,
            instruction = "Turn right onto E 84th St", maneuverRoad = "E 84th St",
            maneuverDirection = ManeuverDirection.RIGHT, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview("Arrive at East 84th St & Madison Ave", "Madison Ave", 910, ManeuverDirection.ARRIVE)
        ),
        // 10-11: East 84th St -> Arrival approach, alt 218 -> 165 ft (urban surface street 15-30 mph, LIMIT 25)
        CorridorKeyframe(
            segmentLabel = "East 84th St • Eastbound",
            currentRoad = "E 84th St",
            lat = 40.7818, lng = -73.9665, bearingDeg = 118f,
            speedMph = 22.0, speedLimitMph = 25, altitudeFeet = 218,
            stepIndex = 3, stepDistanceMeters = 490, remainingMeters = 490, remainingSeconds = 58,
            instruction = "Arrive at East 84th St & Madison Ave", maneuverRoad = "Madison Ave",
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
            speedMph = 15.0, speedLimitMph = 25, altitudeFeet = 165,
            stepIndex = 3, stepDistanceMeters = 24, remainingMeters = 24, remainingSeconds = 8,
            instruction = "Arrive at East 84th St & Madison Ave", maneuverRoad = "Madison Ave",
            maneuverDirection = ManeuverDirection.ARRIVE, exitNumber = null, isHighway = false,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = true)
            ),
            nextStep = null
        )
    )

    /**
     * Dense road-snapped polyline following the actual street centerlines for the NY-9A North ->
     * Exit 10 -> W 79th St -> Columbus Ave -> W 79th St Transverse -> E 84th St corridor so the
     * simulated Mach-E avatar tracks road centerlines instead of cutting diagonally across blocks
     * or Central Park.
     */
    val corridorRoutePoints: List<LatLngPoint> = listOf(
        // Leg 0: NY-9A North (Henry Hudson Pkwy) from W 48th St along the Hudson River shoreline to Exit 10 (W 79th St)
        LatLngPoint(40.7642, -73.9964),
        LatLngPoint(40.7652, -73.9958),
        LatLngPoint(40.7663, -73.9951),
        LatLngPoint(40.7675, -73.9943),
        LatLngPoint(40.7687, -73.9936),
        LatLngPoint(40.7700, -73.9928),
        LatLngPoint(40.7713, -73.9921),
        LatLngPoint(40.7726, -73.9913),
        LatLngPoint(40.7739, -73.9905),
        LatLngPoint(40.7752, -73.9897),
        LatLngPoint(40.7765, -73.9890),
        LatLngPoint(40.7778, -73.9882),
        LatLngPoint(40.7791, -73.9874),
        LatLngPoint(40.7804, -73.9866),
        LatLngPoint(40.7816, -73.9859),
        LatLngPoint(40.7828, -73.9853),
        // Exit 10 ramp curving east onto W 79th St (Step 0 maneuver at index 19: 40.7842, -73.9818)
        LatLngPoint(40.7835, -73.9846),
        LatLngPoint(40.7839, -73.9837),
        LatLngPoint(40.7841, -73.9828),
        LatLngPoint(40.7842, -73.9818),
        // Leg 1: W 79th St eastbound (Riverside Dr -> West End Ave -> Broadway -> Amsterdam Ave -> Columbus Ave)
        LatLngPoint(40.7838, -73.9808),
        LatLngPoint(40.7834, -73.9798),
        LatLngPoint(40.7829, -73.9787),
        LatLngPoint(40.7824, -73.9774),
        LatLngPoint(40.7821, -73.9766), // Ephemeral Waze Police & Heatmap cluster center
        LatLngPoint(40.7819, -73.9762), // Step 1 maneuver at index 25: W 79th St & Columbus Ave
        // Leg 2: Columbus Ave northbound (W 79th St -> W 84th St)
        LatLngPoint(40.7825, -73.9758),
        LatLngPoint(40.7832, -73.9753),
        LatLngPoint(40.7838, -73.9749),
        LatLngPoint(40.7845, -73.9744),
        LatLngPoint(40.7852, -73.9739), // Step 2 maneuver at index 30: Columbus Ave & W 84th St
        // Leg 3: W 84th St -> Central Park West -> Transverse approach -> E 84th St & Fifth Ave -> Madison Ave
        LatLngPoint(40.7847, -73.9728),
        LatLngPoint(40.7842, -73.9716),
        LatLngPoint(40.7836, -73.9704),
        LatLngPoint(40.7830, -73.9691),
        LatLngPoint(40.7824, -73.9678),
        LatLngPoint(40.7818, -73.9665),
        LatLngPoint(40.7812, -73.9652),
        LatLngPoint(40.7807, -73.9639),
        LatLngPoint(40.7802, -73.9626),
        LatLngPoint(40.7798, -73.9614),
        LatLngPoint(40.7796, -73.9606),
        LatLngPoint(40.7794, -73.9602)  // Step 3 Destination arrival at index 42: E 84th St & Madison Ave
    )

    fun computeCumulativeDistanceAtVertex(points: List<LatLngPoint>, targetIndex: Int): Int {
        if (points.size < 2 || targetIndex <= 0) return 0
        val clamped = targetIndex.coerceIn(0, points.lastIndex)
        var acc = 0.0
        for (i in 0 until clamped) {
            acc += com.example.sabre.AheadFilter.haversineMeters(points[i], points[i + 1])
        }
        return acc.roundToInt()
    }

    val step0OffsetMeters = computeCumulativeDistanceAtVertex(corridorRoutePoints, 19)
    val step1OffsetMeters = computeCumulativeDistanceAtVertex(corridorRoutePoints, 25)
    val step2OffsetMeters = computeCumulativeDistanceAtVertex(corridorRoutePoints, 30)
    val totalCorridorDistanceMeters = computeCumulativeDistanceAtVertex(corridorRoutePoints, corridorRoutePoints.lastIndex)

    val corridorRoutePlan: OpenRoutePlan = OpenRoutePlan(
        destination = ny9aDestination,
        points = corridorRoutePoints,
        steps = listOf(
            OpenRouteStep(
                instruction = "Exit right toward W 79th St",
                roadName = "W 79th St Transverse",
                maneuverLat = 40.7842,
                maneuverLng = -73.9818,
                distanceMeters = step0OffsetMeters,
                durationSeconds = 180,
                maneuverDirection = ManeuverDirection.RAMP_RIGHT,
                exitNumber = "10",
                routeOffsetMeters = step0OffsetMeters,
                isHighwayApproach = true
            ),
            OpenRouteStep(
                instruction = "Turn left onto Columbus Ave",
                roadName = "Columbus Ave",
                maneuverLat = 40.7819,
                maneuverLng = -73.9762,
                distanceMeters = (step1OffsetMeters - step0OffsetMeters).coerceAtLeast(100),
                durationSeconds = 72,
                maneuverDirection = ManeuverDirection.LEFT,
                routeOffsetMeters = step1OffsetMeters,
                isHighwayApproach = false
            ),
            OpenRouteStep(
                instruction = "Turn right onto E 84th St",
                roadName = "E 84th St",
                maneuverLat = 40.7852,
                maneuverLng = -73.9739,
                distanceMeters = (step2OffsetMeters - step1OffsetMeters).coerceAtLeast(100),
                durationSeconds = 60,
                maneuverDirection = ManeuverDirection.RIGHT,
                routeOffsetMeters = step2OffsetMeters,
                isHighwayApproach = false
            ),
            OpenRouteStep(
                instruction = "Arrive at East 84th St & Madison Ave",
                roadName = "Madison Ave",
                maneuverLat = ny9aDestination.lat,
                maneuverLng = ny9aDestination.lng,
                distanceMeters = (totalCorridorDistanceMeters - step2OffsetMeters).coerceAtLeast(100),
                durationSeconds = 108,
                maneuverDirection = ManeuverDirection.ARRIVE,
                routeOffsetMeters = totalCorridorDistanceMeters,
                isHighwayApproach = false
            )
        ),
        totalDistanceMeters = totalCorridorDistanceMeters,
        totalDurationSeconds = 420,
        routeSummary = "NY-9A N • W 79th St • Columbus Ave",
        routingProvider = "SYNC 4A Self-Mode Replay",
        motorwayPointRanges = listOf(0..19)
    )

    val rapidCompoundPlan: OpenRoutePlan = OpenRoutePlan(
        destination = ny9aDestination,
        points = corridorRoutePoints,
        steps = listOf(
            OpenRouteStep(
                instruction = "Turn left onto W 79th St",
                roadName = "W 79th St",
                maneuverLat = 40.7819,
                maneuverLng = -73.9762,
                distanceMeters = 85, // ~280 ft (< 350 ft)
                durationSeconds = 12,
                maneuverDirection = ManeuverDirection.LEFT,
                routeOffsetMeters = step1OffsetMeters
            ),
            OpenRouteStep(
                instruction = "Turn right onto Columbus Ave",
                roadName = "Columbus Ave",
                maneuverLat = 40.7852,
                maneuverLng = -73.9739,
                distanceMeters = 73, // ~240 ft (< 350 ft)
                durationSeconds = 11,
                maneuverDirection = ManeuverDirection.RIGHT,
                routeOffsetMeters = step2OffsetMeters
            ),
            OpenRouteStep(
                instruction = "Turn right onto E 84th St",
                roadName = "E 84th St",
                maneuverLat = ny9aDestination.lat,
                maneuverLng = ny9aDestination.lng,
                distanceMeters = 94, // ~310 ft (< 350 ft)
                durationSeconds = 14,
                maneuverDirection = ManeuverDirection.RIGHT,
                routeOffsetMeters = totalCorridorDistanceMeters
            )
        ),
        totalDistanceMeters = totalCorridorDistanceMeters,
        totalDurationSeconds = 145,
        routeSummary = "Rapid Compound Turns (<350 ft)",
        routingProvider = "SYNC 4A Self-Mode Replay",
        motorwayPointRanges = listOf(0..19)
    )

    /**
     * Road-snapped Free-Drive Manhattan street path for Segment 3:
     * E 84th St (Madison Ave -> Park Ave) -> Madison Ave / Park Ave -> E 86th St -> Park Ave northbound.
     */
    val freeDriveStreetWaypoints: List<FreeDriveWaysegment> = listOf(
        // E 84th St eastbound from Fifth/Madison toward Madison Ave
        FreeDriveWaysegment(LatLngPoint(40.7794, -73.9602), "E 84th St"),
        FreeDriveWaysegment(LatLngPoint(40.7791, -73.9595), "E 84th St"),
        FreeDriveWaysegment(LatLngPoint(40.7788, -73.9588), "E 84th St"),
        // Turn left (northbound) onto Madison Ave (E 84th St -> E 86th St)
        FreeDriveWaysegment(LatLngPoint(40.7794, -73.9583), "Madison Ave"),
        FreeDriveWaysegment(LatLngPoint(40.7800, -73.9579), "Madison Ave"),
        FreeDriveWaysegment(LatLngPoint(40.7807, -73.9574), "Madison Ave"),
        // Turn right (eastbound) onto E 86th St (Madison Ave -> Park Ave)
        FreeDriveWaysegment(LatLngPoint(40.7803, -73.9565), "E 86th St"),
        FreeDriveWaysegment(LatLngPoint(40.7799, -73.9556), "E 86th St"),
        FreeDriveWaysegment(LatLngPoint(40.7795, -73.9547), "E 86th St"),
        // Turn left (northbound) onto Park Ave (E 86th St -> E 90th St)
        FreeDriveWaysegment(LatLngPoint(40.7802, -73.9542), "Park Ave"),
        FreeDriveWaysegment(LatLngPoint(40.7809, -73.9537), "Park Ave"),
        FreeDriveWaysegment(LatLngPoint(40.7816, -73.9532), "Park Ave"),
        FreeDriveWaysegment(LatLngPoint(40.7823, -73.9527), "Park Ave")
    )

    val freeDrivePolylinePoints: List<LatLngPoint> = freeDriveStreetWaypoints.map { it.point }

    val totalFreeDriveDistanceMeters: Double = computeCumulativeDistanceAtVertex(
        freeDrivePolylinePoints,
        freeDrivePolylinePoints.lastIndex
    ).toDouble().coerceAtLeast(100.0)

    /**
     * Interpolates exact coordinates and a smooth `12 m` lookahead road-aligned forward bearing
     * directly along [points] at [distanceAlongMeters].
     */
    fun samplePolylineAtDistance(
        points: List<LatLngPoint>,
        distanceAlongMeters: Double,
        lookaheadMeters: Double = 12.0
    ): PolylineSample {
        if (points.isEmpty()) {
            return PolylineSample(
                point = LatLngPoint(ny9aDestination.lat, ny9aDestination.lng),
                bearingDeg = 28f,
                segmentIndex = 0,
                distanceAlongMeters = 0.0,
                totalLengthMeters = 0.0
            )
        }
        if (points.size == 1) {
            return PolylineSample(
                point = points.first(),
                bearingDeg = 28f,
                segmentIndex = 0,
                distanceAlongMeters = 0.0,
                totalLengthMeters = 0.0
            )
        }

        val segLengths = DoubleArray(points.size - 1)
        var totalLen = 0.0
        for (i in 0 until points.lastIndex) {
            val d = com.example.sabre.AheadFilter.haversineMeters(points[i], points[i + 1]).coerceAtLeast(0.01)
            segLengths[i] = d
            totalLen += d
        }
        val clampedDist = distanceAlongMeters.coerceIn(0.0, totalLen)

        fun pointAt(targetDist: Double): Pair<LatLngPoint, Int> {
            val d = targetDist.coerceIn(0.0, totalLen)
            var acc = 0.0
            for (i in segLengths.indices) {
                val segLen = segLengths[i]
                if (d <= acc + segLen || i == segLengths.lastIndex) {
                    val frac = ((d - acc) / segLen).coerceIn(0.0, 1.0)
                    val a = points[i]
                    val b = points[i + 1]
                    return LatLngPoint(
                        lat = a.lat + (b.lat - a.lat) * frac,
                        lng = a.lng + (b.lng - a.lng) * frac
                    ) to i
                }
                acc += segLen
            }
            return points.last() to (points.lastIndex - 1).coerceAtLeast(0)
        }

        val (currentPt, segIdx) = pointAt(clampedDist)
        val lookaheadTarget = (clampedDist + lookaheadMeters).coerceAtMost(totalLen)
        val (aheadPt, _) = if (lookaheadTarget - clampedDist >= 1.5) {
            pointAt(lookaheadTarget)
        } else {
            val behindTarget = (clampedDist - lookaheadMeters).coerceAtLeast(0.0)
            val (behindPt, _) = pointAt(behindTarget)
            val bDeg = com.example.sabre.AheadFilter.bearingDegrees(behindPt, currentPt).toFloat()
            return PolylineSample(
                point = currentPt,
                bearingDeg = bDeg,
                segmentIndex = segIdx,
                distanceAlongMeters = clampedDist,
                totalLengthMeters = totalLen
            )
        }
        val bearingDeg = com.example.sabre.AheadFilter.bearingDegrees(currentPt, aheadPt).toFloat()
        return PolylineSample(
            point = currentPt,
            bearingDeg = bearingDeg,
            segmentIndex = segIdx,
            distanceAlongMeters = clampedDist,
            totalLengthMeters = totalLen
        )
    }

    /**
     * Speed-limit & realistic speed segment table for the NY-9A / W 79th St / Columbus / E 84th corridor:
     * - Highway segment (`NY-9A N`, stepIndex == 0): 50 mph posted limit, 24–58 mph speed.
     * - Urban surface street segments (`W 79th St Transverse`, `Columbus Ave`, `E 84th St`):
     *   clamped strictly to 15–30 mph with 25 mph posted limit.
     */
    fun resolveSegmentSpeedAndLimit(
        clampedSec: Int,
        isCurrentlyOnHighwaySegment: Boolean
    ): Pair<Double, Int> {
        if (isCurrentlyOnHighwaySegment) {
            val speed = when (clampedSec) {
                in 0..5 -> 24.0 + clampedSec * 5.6
                in 6..37 -> 56.0
                else -> 28.0 // Exit 10 ramp deceleration toward W 79th St Transverse
            }
            return speed to 50
        }
        val rawSurfaceSpeed = when (clampedSec) {
            in 45..69 -> 24.0 // W 79th St Transverse -> Columbus Ave
            in 70..94 -> 26.0 // Columbus Ave northbound (urban 25 mph limit, never 50/62 mph parkway hijack)
            in 95..124 -> 23.0 // E 84th St eastbound
            in 125..139 -> 22.0 // E 84th St recovery window (> 3 mph gate)
            else -> {
                val f = ((clampedSec - 140) / 9.0).coerceIn(0.0, 1.0)
                20.0 - 5.0 * f // Smooth urban approach 20 -> 15 mph
            }
        }
        return rawSurfaceSpeed.coerceIn(15.0, 30.0) to 25
    }

    fun resolveCurrentRoadName(currentIdx: Int, segmentIndex: Int): String = when (currentIdx) {
        0 -> if (segmentIndex >= 16) "Exit 10 • W 79th St Ramp" else "NY-9A N (Henry Hudson Pkwy)"
        1 -> "W 79th St Transverse"
        2 -> "Columbus Ave"
        else -> "E 84th St"
    }

    fun resolveSegmentLabel(currentIdx: Int): String = when (currentIdx) {
        0 -> "NY-9A N • Exit 10 Approach"
        1 -> "W 79th St -> Columbus Ave"
        2 -> "Columbus Ave Northbound"
        else -> "E 84th St -> Madison Ave"
    }

    fun resolveLaneOptions(currentIdx: Int): List<LaneGuidanceOption> = when (currentIdx) {
        0 -> listOf(
            LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
            LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
            LaneGuidanceOption(listOf(LaneDirection.SLIGHT_RIGHT, LaneDirection.RIGHT), isRecommended = true)
        )
        1 -> listOf(
            LaneGuidanceOption(listOf(LaneDirection.LEFT), isRecommended = true),
            LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false)
        )
        2 -> listOf(
            LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
            LaneGuidanceOption(listOf(LaneDirection.RIGHT), isRecommended = true)
        )
        else -> listOf(
            LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = true),
            LaneGuidanceOption(listOf(LaneDirection.RIGHT), isRecommended = true)
        )
    }

    fun buildRapidCompoundPreview(): NavStepPreview = NavStepPreview(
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

    fun buildLoopEphemeralHeatmapEncounters(nowMs: Long): List<AlertEncounter> {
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

    fun applyBogeyPresetPayload(
        preset: ReplayBogeyPreset,
        anchorPt: LatLngPoint,
        headingDeg: Double,
        nowMs: Long
    ) {
        val currentProfile = SelfModeDriveReplayEngine.state.value.detectorProfile
        val isV1Profile = currentProfile == LoopDetectorProfile.V1_GEN2
        when (preset) {
            ReplayBogeyPreset.MULTI_3_R8 -> {
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Connected(
                        deviceName = if (isV1Profile) "Valentine One V1 Gen2 (Replay)" else "Uniden R8 (Replay)",
                        deviceAddress = if (isV1Profile) "00:V1:ES:P2:79:4C" else "00:R8:RE:PL:AY:08",
                        isMuted = false
                    )
                )
                RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                RadarAppState.updateActiveDetectorCapabilities(
                    if (isV1Profile) DetectorCapabilities.VALENTINE_V1_GEN2 else DetectorCapabilities.UNIDEN_R8
                )
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 10_000L, ttlMs = 0L)

                if (isV1Profile) {
                    val activeV1Mode = RadarAppState.v1AnalyzerMode.value
                    val espPayload = V1EspPacketCodec.concatFrames(
                        V1EspPacketCodec.encodeInfDisplayData(
                            isMuted = false,
                            analyzerMode = activeV1Mode,
                            isLaserActive = false,
                            signalStrengthBarMask = 0x7F
                        ),
                        V1EspPacketCodec.encodeInfAlertData(
                            index = 1,
                            count = 3,
                            band = RadarBand.KA,
                            frequencyMhz = 34_712,
                            frontRawStrength = 224,
                            rearRawStrength = 0,
                            direction = RadarDirection.FRONT,
                            isPriority = true,
                            isJunked = false
                        ),
                        V1EspPacketCodec.encodeInfAlertData(
                            index = 2,
                            count = 3,
                            band = RadarBand.KA,
                            frequencyMhz = 35_504,
                            frontRawStrength = 128,
                            rearRawStrength = 0,
                            direction = RadarDirection.FRONT,
                            isPriority = false,
                            isJunked = false
                        ),
                        V1EspPacketCodec.encodeInfAlertData(
                            index = 3,
                            count = 3,
                            band = RadarBand.K,
                            frequencyMhz = 24_150,
                            frontRawStrength = 0,
                            rearRawStrength = 64,
                            direction = RadarDirection.REAR,
                            isPriority = false,
                            isJunked = false
                        )
                    )
                    val normalizedBogeys = SelfModeLoopScheduler.feedEphemeralV1EspPayload(espPayload)
                    RadarAppState.updateActiveNormalizedBogeys(normalizedBogeys)
                }

                val primaryKa = UnidenAlert(
                    id = if (isV1Profile) "replay_v1_ka_34712" else "replay_r8_ka_34712",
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
                        alertId = if (isV1Profile) "replay_v1_ka_35504" else "replay_r8_ka_35504",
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
                        alertId = if (isV1Profile) "replay_v1_k_24150" else "replay_r8_k_24150",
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
                SelfModeDriveReplayEngine.recomputeUnifiedThreats(anchorPt, headingDeg, primaryKa, wazeAlerts, hotspot, nowMs)
                RadarAppState.appendLog("REPLAY", "Injected 3-Bogey (34.712/35.504/24.150) + Waze Police/Traffic + 850ft Hotspot")
            }

            ReplayBogeyPreset.SINGLE_R8 -> {
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = false)
                SelfModeDriveReplayEngine.hasSyntheticThreatOverride = true
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Connected(
                        deviceName = if (isV1Profile) "Valentine One V1 Gen2 (Replay)" else "Uniden R8 (Replay)",
                        deviceAddress = if (isV1Profile) "00:V1:ES:P2:79:4C" else "00:R8:RE:PL:AY:08",
                        isMuted = false
                    )
                )
                RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                RadarAppState.updateActiveDetectorCapabilities(
                    if (isV1Profile) DetectorCapabilities.VALENTINE_V1_GEN2 else DetectorCapabilities.UNIDEN_R8
                )
                if (isV1Profile) {
                    val activeV1Mode = RadarAppState.v1AnalyzerMode.value
                    val espPayload = V1EspPacketCodec.concatFrames(
                        V1EspPacketCodec.encodeInfDisplayData(
                            isMuted = false,
                            analyzerMode = activeV1Mode,
                            isLaserActive = false,
                            signalStrengthBarMask = 0x3F
                        ),
                        V1EspPacketCodec.encodeInfAlertData(
                            index = 1,
                            count = 1,
                            band = RadarBand.KA,
                            frequencyMhz = 34_712,
                            frontRawStrength = 192,
                            rearRawStrength = 0,
                            direction = RadarDirection.FRONT,
                            isPriority = true,
                            isJunked = false
                        )
                    )
                    val normalizedBogeys = SelfModeLoopScheduler.feedEphemeralV1EspPayload(espPayload)
                    RadarAppState.updateActiveNormalizedBogeys(normalizedBogeys)
                }
                val singleKa = UnidenAlert(
                    id = if (isV1Profile) "replay_v1_single_ka" else "replay_r8_single_ka",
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
                SelfModeDriveReplayEngine.recomputeUnifiedThreats(anchorPt, headingDeg, singleKa, emptyList(), null, nowMs)
                RadarAppState.appendLog("REPLAY", "Switched bogey preset -> Single Bogey (Ka 34.712 GHz Front)")
            }

            ReplayBogeyPreset.R4_OMNI -> {
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = false)
                SelfModeDriveReplayEngine.hasSyntheticThreatOverride = true
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Connected(
                        deviceName = "Uniden R4 (Replay)",
                        deviceAddress = "00:R4:RE:PL:AY:04",
                        isMuted = false
                    )
                )
                RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.UNIDEN_R4)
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
                SelfModeDriveReplayEngine.recomputeUnifiedThreats(anchorPt, headingDeg, r4Omni, emptyList(), null, nowMs)
                RadarAppState.appendLog("REPLAY", "Switched bogey preset -> R4 Omni (No-Arrow Ka 35.504 GHz)")
            }

            ReplayBogeyPreset.CLEAR_0 -> {
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = false)
                if (isV1Profile) {
                    val activeV1Mode = RadarAppState.v1AnalyzerMode.value
                    val espPayload = V1EspPacketCodec.concatFrames(
                        V1EspPacketCodec.encodeInfDisplayData(
                            isMuted = false,
                            analyzerMode = activeV1Mode,
                            isLaserActive = false,
                            signalStrengthBarMask = 0
                        ),
                        V1EspPacketCodec.encodeEmptyAlertTable()
                    )
                    val clearedBogeys = SelfModeLoopScheduler.feedEphemeralV1EspPayload(espPayload)
                    RadarAppState.updateActiveNormalizedBogeys(clearedBogeys)
                }
                RadarAppState.updateUnidenConnectionState(
                    UnidenConnectionState.Connected(
                        deviceName = if (isV1Profile) "Valentine One V1 Gen2 (Replay)" else "Uniden R8 (Replay)",
                        deviceAddress = if (isV1Profile) "00:V1:ES:P2:79:4C" else "00:R8:RE:PL:AY:08",
                        isMuted = false
                    )
                )
                RadarAppState.updateDetectorSessionMode(DetectorSessionMode.R8_ACTIVE)
                RadarAppState.updateActiveDetectorCapabilities(
                    if (isV1Profile) DetectorCapabilities.VALENTINE_V1_GEN2 else DetectorCapabilities.UNIDEN_R8
                )
                SelfModeDriveReplayEngine.recomputeUnifiedThreats(anchorPt, headingDeg, null, emptyList(), null, nowMs)
                RadarAppState.appendLog("REPLAY", "Cleared synthetic bogeys, Waze burst, and hotspot (0 Bogeys)")
            }

            ReplayBogeyPreset.DISCONNECTED_NO_R8 -> {
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = true)
                SelfModeDriveReplayEngine.recomputeUnifiedThreats(anchorPt, headingDeg, null, emptyList(), null, nowMs)
                RadarAppState.appendLog("REPLAY", "Simulated detector Disconnected (NO R8 / Standalone GPS)")
            }
        }
    }

    /**
     * Publishes scripted radar, Waze, hotspot, and risk payloads for Segment 1 (`0..149s`).
     */
    fun applyLoopNavThreatWindow(
        sec: Int,
        carPoint: LatLngPoint,
        headingDeg: Double,
        effectiveMuted: Boolean,
        cycleStartedAtMs: Long,
        nowMs: Long,
        detectorProfile: LoopDetectorProfile = LoopDetectorProfile.R8
    ): LoopThreatWindowResult {
        var activeRadar: UnidenAlert? = null
        var wazeAlerts: List<RoadAlert> = emptyList()
        var hotspotAlert: UpcomingHotspotAlert? = null
        var activePreset = ReplayBogeyPreset.CLEAR_0
        val isStandaloneGps = detectorProfile == LoopDetectorProfile.STANDALONE_GPS
        val supportsArrows = when (detectorProfile) {
            LoopDetectorProfile.V1_GEN2 -> DetectorCapabilities.VALENTINE_V1_GEN2.supportsArrows
            LoopDetectorProfile.STANDALONE_GPS -> false
            else -> detectorProfile.unidenModel?.capabilities?.supportsArrows ?: false
        }

        when (sec) {
            // 1) 0:00–0:25 (0..24s): Clean cruise & primary turn countdown with Clear radar (alert card hidden)
            in 0..24 -> {
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = isStandaloneGps)
                SelfModeLoopScheduler.clearEphemeralV1LoopTableIfActive()
                RadarAppState.updateActiveNormalizedBogeys(emptyList())
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(
                        score = 18,
                        tier = RiskTier.LOW,
                        factors = listOf("Nominal NY-9A Corridor"),
                        updatedAtMs = nowMs
                    )
                )
            }

            // 2) 0:25–0:45 (25..44s): Hotspot Countdown Solo (850 ft -> 0 ft) with NO active bogey
            in 25..44 -> {
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = isStandaloneGps)
                RadarAppState.updateActiveNormalizedBogeys(emptyList())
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

            // 4) 1:10–1:30 (70..89s): Overspeed (62 mph in 50 mph zone) + High Risk (RISK >= 70) + 1-Bogey Ka (34.712 GHz)
            in 70..89 -> {
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
                RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.ROUTE_CORRIDOR)
                RadarAppState.updateActiveHotspotAlert(null)

                if (isStandaloneGps) {
                    activePreset = ReplayBogeyPreset.DISCONNECTED_NO_R8
                    SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = true)
                    RadarAppState.updateActiveNormalizedBogeys(emptyList())
                    RadarAppState.updateEnforcementRisk(
                        EnforcementRiskState(
                            score = 42,
                            tier = RiskTier.MODERATE,
                            factors = listOf("Standalone GPS • Overspeed 62/50 mph"),
                            heatmapPoints = 26,
                            updatedAtMs = nowMs
                        )
                    )
                } else {
                    activePreset = if (supportsArrows) ReplayBogeyPreset.SINGLE_R8 else ReplayBogeyPreset.R4_OMNI
                    val normalizedBogeys = SelfModeLoopScheduler.feedEphemeralLoopAlertFrame(
                        profile = detectorProfile,
                        bandByte = 0x03,
                        signalBars = 6,
                        directionByte = 0x01,
                        isMuted = effectiveMuted,
                        frequencyMhz = 34_712
                    )
                    RadarAppState.updateActiveNormalizedBogeys(normalizedBogeys)
                    val primary = normalizedBogeys.firstOrNull()
                    val singleDir = primary?.direction ?: if (supportsArrows) RadarDirection.FRONT else RadarDirection.UNKNOWN
                    val freqGhz = (primary?.frequencyMhz ?: 34_712) / 1000.0
                    val singleKa = UnidenAlert(
                        id = "loop_r8_single_ka_34712",
                        band = RadarBand.KA,
                        frequencyGhz = freqGhz,
                        signalBars = primary?.signalStrength ?: 6,
                        maxBars = 8,
                        direction = singleDir,
                        isMuted = effectiveMuted,
                        timestampMs = nowMs
                    )
                    activeRadar = singleKa
                    RadarAppState.updateActiveRadarAlert(singleKa)
                    RadarAppState.upsertTrackedBogey(
                        TrackedBogey(
                            key = "KA_34.712_${singleDir.name}",
                            alertId = singleKa.id,
                            band = RadarBand.KA,
                            frequencyGhz = freqGhz,
                            direction = singleDir,
                            signalBars = singleKa.signalBars,
                            maxBars = 8,
                            status = BogeyTelemetryStatus.LIVE_THREAT,
                            detailLabel = if (supportsArrows) "Single Front" else "Single Omni",
                            isPriority = primary?.isPriority == true,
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
                            factors = listOf(
                                if (supportsArrows) "Ka 34.712 GHz Front" else "Ka 34.712 GHz",
                                "Overspeed 62/50 mph"
                            ),
                            radarPoints = 52,
                            heatmapPoints = 26,
                            updatedAtMs = nowMs
                        )
                    )
                }
            }

            // 5) 1:30–1:55 (90..114s): Multi-Threat Stress Test (90..109s: 3-Bogey + Hotspot + Waze Heavy Traffic & Police)
            in 90..109 -> {
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)

                if (isStandaloneGps) {
                    activePreset = ReplayBogeyPreset.DISCONNECTED_NO_R8
                    RadarAppState.updateActiveRadarAlert(null)
                    RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
                    RadarAppState.updateActiveNormalizedBogeys(emptyList())
                } else {
                    activePreset = if (supportsArrows) ReplayBogeyPreset.MULTI_3_R8 else ReplayBogeyPreset.R4_OMNI
                    val normalizedMulti: List<Bogey> = if (detectorProfile == LoopDetectorProfile.V1_GEN2) {
                        SelfModeLoopScheduler.feedEphemeralLoopMultiBogeyFrames(
                            profile = detectorProfile,
                            bogeys = listOf(
                                LoopBogeyFrameSpec(
                                    band = RadarBand.KA,
                                    frequencyMhz = 34_712,
                                    signalBars = 7,
                                    direction = RadarDirection.FRONT,
                                    isPriority = true
                                ),
                                LoopBogeyFrameSpec(
                                    band = RadarBand.KA,
                                    frequencyMhz = 35_504,
                                    signalBars = 4,
                                    direction = RadarDirection.SIDE
                                ),
                                LoopBogeyFrameSpec(
                                    band = RadarBand.K,
                                    frequencyMhz = 24_150,
                                    signalBars = 2,
                                    direction = RadarDirection.REAR
                                )
                            ),
                            isMuted = effectiveMuted
                        )
                    } else {
                        val normalizedPrimary = SelfModeLoopScheduler.feedEphemeralLoopAlertFrame(
                            profile = detectorProfile,
                            bandByte = 0x03,
                            signalBars = 7,
                            directionByte = 0x01,
                            isMuted = effectiveMuted,
                            frequencyMhz = 34_712
                        ).firstOrNull()
                        val dir1 = normalizedPrimary?.direction ?: if (supportsArrows) RadarDirection.FRONT else RadarDirection.UNKNOWN
                        val dir2 = if (supportsArrows) RadarDirection.SIDE else RadarDirection.UNKNOWN
                        val dir3 = if (supportsArrows) RadarDirection.REAR else RadarDirection.UNKNOWN
                        val bars1Fallback = normalizedPrimary?.signalStrength ?: 7
                        listOf(
                            Bogey(
                                id = "loop_multi_ka_34712",
                                band = RadarBand.KA,
                                frequencyMhz = 34_712,
                                signalStrength = bars1Fallback,
                                direction = dir1,
                                isMuted = effectiveMuted,
                                isPriority = true
                            ),
                            Bogey(
                                id = "loop_multi_ka_35504",
                                band = RadarBand.KA,
                                frequencyMhz = 35_504,
                                signalStrength = 4,
                                direction = dir2,
                                isMuted = effectiveMuted
                            ),
                            Bogey(
                                id = "loop_multi_k_24150",
                                band = RadarBand.K,
                                frequencyMhz = 24_150,
                                signalStrength = 2,
                                direction = dir3,
                                isMuted = effectiveMuted
                            )
                        )
                    }
                    val normalizedPrimary = normalizedMulti.firstOrNull()
                    val dir1 = normalizedPrimary?.direction ?: if (supportsArrows) RadarDirection.FRONT else RadarDirection.UNKNOWN
                    val dir2 = normalizedMulti.getOrNull(1)?.direction ?: if (supportsArrows) RadarDirection.SIDE else RadarDirection.UNKNOWN
                    val dir3 = normalizedMulti.getOrNull(2)?.direction ?: if (supportsArrows) RadarDirection.REAR else RadarDirection.UNKNOWN
                    val freq1Ghz = (normalizedPrimary?.frequencyMhz ?: 34_712) / 1000.0
                    val bars1 = normalizedPrimary?.signalStrength ?: 7

                    RadarAppState.updateActiveNormalizedBogeys(normalizedMulti)

                    val primaryKa = UnidenAlert(
                        id = "loop_r8_multi_ka_34712",
                        band = RadarBand.KA,
                        frequencyGhz = freq1Ghz,
                        signalBars = bars1,
                        maxBars = 8,
                        direction = dir1,
                        isMuted = effectiveMuted,
                        timestampMs = nowMs,
                        isCorrelatedThreat = true
                    )
                    activeRadar = primaryKa
                    RadarAppState.updateActiveRadarAlert(primaryKa)
                    RadarAppState.upsertTrackedBogey(
                        TrackedBogey(
                            key = "KA_34.712_${dir1.name}",
                            alertId = primaryKa.id,
                            band = RadarBand.KA,
                            frequencyGhz = freq1Ghz,
                            direction = dir1,
                            signalBars = bars1,
                            maxBars = 8,
                            status = BogeyTelemetryStatus.LIVE_THREAT,
                            detailLabel = if (supportsArrows) "Strong Front" else "Strong",
                            isCorrelatedThreat = true,
                            isPriority = true,
                            lastSeenMs = nowMs
                        ),
                        nowMs = nowMs,
                        ttlMs = 30_000L
                    )
                    RadarAppState.upsertTrackedBogey(
                        TrackedBogey(
                            key = "KA_35.504_${dir2.name}",
                            alertId = "loop_r8_multi_ka_35504",
                            band = RadarBand.KA,
                            frequencyGhz = 35.504,
                            direction = dir2,
                            signalBars = 4,
                            maxBars = 8,
                            status = BogeyTelemetryStatus.LIVE_THREAT,
                            detailLabel = if (supportsArrows) "Medium Side" else "Medium",
                            lastSeenMs = nowMs
                        ),
                        nowMs = nowMs,
                        ttlMs = 30_000L
                    )
                    RadarAppState.upsertTrackedBogey(
                        TrackedBogey(
                            key = "K_24.150_${dir3.name}",
                            alertId = "loop_r8_multi_k_24150",
                            band = RadarBand.K,
                            frequencyGhz = 24.150,
                            direction = dir3,
                            signalBars = 2,
                            maxBars = 8,
                            status = BogeyTelemetryStatus.LIVE_THREAT,
                            detailLabel = if (supportsArrows) "Weak Rear" else "Weak",
                            lastSeenMs = nowMs
                        ),
                        nowMs = nowMs,
                        ttlMs = 30_000L
                    )
                    RadarAppState.updateRfIntelligence(bogeys = 3, instantOn = false, suppressionReason = null)
                }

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
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = isStandaloneGps)
                SelfModeLoopScheduler.clearEphemeralV1LoopTableIfActive()
                RadarAppState.updateActiveNormalizedBogeys(emptyList())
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

        return LoopThreatWindowResult(
            activeRadar = activeRadar,
            wazeAlerts = wazeAlerts,
            hotspotAlert = hotspotAlert,
            activePreset = activePreset
        )
    }

    /**
     * Publishes scripted Waze and radar payloads for Segment 3 Moving Free-Drive (`0..44s`).
     */
    fun applyLoopFreeDriveThreatWindow(
        clampedSec: Int,
        carPoint: LatLngPoint,
        bearingDeg: Float,
        currentRoad: String,
        effectiveMuted: Boolean,
        cycleStartedAtMs: Long,
        nowMs: Long,
        freeDriveDurationSec: Int,
        detectorProfile: LoopDetectorProfile = LoopDetectorProfile.R8
    ): LoopThreatWindowResult {
        var activeRadar: UnidenAlert? = null
        var wazeAlerts: List<RoadAlert> = emptyList()
        var activePreset = ReplayBogeyPreset.CLEAR_0
        val isStandaloneGps = detectorProfile == LoopDetectorProfile.STANDALONE_GPS
        val supportsArrows = when (detectorProfile) {
            LoopDetectorProfile.V1_GEN2 -> DetectorCapabilities.VALENTINE_V1_GEN2.supportsArrows
            LoopDetectorProfile.STANDALONE_GPS -> false
            else -> detectorProfile.unidenModel?.capabilities?.supportsArrows ?: false
        }

        when (clampedSec) {
            // 0:00–0:12 (0..11s): Clear Free-Drive baseline
            in 0..11 -> {
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = isStandaloneGps)
                SelfModeLoopScheduler.clearEphemeralV1LoopTableIfActive()
                RadarAppState.updateActiveNormalizedBogeys(emptyList())
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(score = 14, tier = RiskTier.LOW, updatedAtMs = nowMs)
                )
            }

            // 0:12–0:24 (12..23s): Free-Drive Waze Road Hazard / Police alert pill + upright map marker ahead
            in 12..23 -> {
                RadarAppState.updateActiveRadarAlert(null)
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
                RadarAppState.updateRfIntelligence(bogeys = 0, instantOn = false, suppressionReason = null)
                RadarAppState.updateActiveNormalizedBogeys(emptyList())
                RadarAppState.updateActiveHotspotAlert(null)

                val markerSample = samplePolylineAtDistance(
                    points = freeDrivePolylinePoints,
                    distanceAlongMeters = totalFreeDriveDistanceMeters * (18.0 / (freeDriveDurationSec - 1).toDouble()),
                    lookaheadMeters = 12.0
                )
                val markerPt = markerSample.point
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

            // 0:24–0:36 (24..35s): Free-Drive Ka Alert via ephemeral adapter (card appears 24..32s, then clears 33..35s)
            in 24..32 -> {
                RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)
                RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
                RadarAppState.updateActiveHotspotAlert(null)

                if (isStandaloneGps) {
                    activePreset = ReplayBogeyPreset.DISCONNECTED_NO_R8
                    SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = true)
                    RadarAppState.updateActiveNormalizedBogeys(emptyList())
                    RadarAppState.updateEnforcementRisk(
                        EnforcementRiskState(score = 16, tier = RiskTier.LOW, updatedAtMs = nowMs)
                    )
                } else {
                    activePreset = if (supportsArrows) ReplayBogeyPreset.SINGLE_R8 else ReplayBogeyPreset.R4_OMNI
                    val normalized = SelfModeLoopScheduler.feedEphemeralLoopAlertFrame(
                        profile = detectorProfile,
                        bandByte = 0x03,
                        signalBars = 6,
                        directionByte = 0x01,
                        isMuted = effectiveMuted,
                        frequencyMhz = 34_712
                    )
                    RadarAppState.updateActiveNormalizedBogeys(normalized)
                    val primary = normalized.firstOrNull()
                    val dir = primary?.direction ?: if (supportsArrows) RadarDirection.FRONT else RadarDirection.UNKNOWN
                    val freqGhz = (primary?.frequencyMhz ?: 34_712) / 1000.0
                    val freeKa = UnidenAlert(
                        id = "loop_freedrive_r8_ka_34712",
                        band = RadarBand.KA,
                        frequencyGhz = freqGhz,
                        signalBars = primary?.signalStrength ?: 6,
                        maxBars = 8,
                        direction = dir,
                        isMuted = effectiveMuted,
                        timestampMs = nowMs
                    )
                    activeRadar = freeKa
                    RadarAppState.updateActiveRadarAlert(freeKa)
                    RadarAppState.upsertTrackedBogey(
                        TrackedBogey(
                            key = "KA_34.712_${dir.name}",
                            alertId = freeKa.id,
                            band = RadarBand.KA,
                            frequencyGhz = freqGhz,
                            direction = dir,
                            signalBars = freeKa.signalBars,
                            maxBars = 8,
                            status = BogeyTelemetryStatus.LIVE_THREAT,
                            detailLabel = if (supportsArrows) "Free-Drive Front" else "Free-Drive Omni",
                            isPriority = primary?.isPriority == true,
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
            }

            // 0:33–0:45 (33..44s): Clear Free-Drive wind-down
            else -> {
                SelfModeDriveReplayEngine.clearSyntheticRadarAndThreats(disconnectDetector = isStandaloneGps)
                SelfModeLoopScheduler.clearEphemeralV1LoopTableIfActive()
                RadarAppState.updateActiveNormalizedBogeys(emptyList())
                RadarAppState.updateEnforcementRisk(
                    EnforcementRiskState(score = 12, tier = RiskTier.LOW, updatedAtMs = nowMs)
                )
            }
        }

        return LoopThreatWindowResult(
            activeRadar = activeRadar,
            wazeAlerts = wazeAlerts,
            hotspotAlert = null,
            activePreset = activePreset
        )
    }

    fun buildArrivalTripSummary(
        cycleStartedAtMs: Long,
        nowMs: Long,
        routeSnapshot: List<LatLngPoint>,
        liveBucket: TelemetryGaugeBucket
    ): TripSummary = TripSummary(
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

    // =========================================================================
    // Phase 11.15.1b — Authentic Raw 11.15 Packet Synthesis & Beat Fixtures
    // =========================================================================

    private val LOCKOUT_PROTECTED_RADAR_BANDS: Set<RadarBand> = setOf(
        RadarBand.KA,
        RadarBand.LASER,
        RadarBand.POP
    )

    fun parseScriptBand(raw: String?, default: RadarBand = RadarBand.KA): RadarBand =
        when (LoopScriptSchema.normalizeBand(raw)) {
            "KA" -> RadarBand.KA
            "K" -> RadarBand.K
            "X" -> RadarBand.X
            "LASER" -> RadarBand.LASER
            "MRCD" -> RadarBand.MRCD
            "GATSO" -> RadarBand.GATSO
            "POP" -> RadarBand.POP
            else -> default
        }

    fun parseScriptDirection(raw: String?, default: RadarDirection = RadarDirection.FRONT): RadarDirection =
        when (LoopScriptSchema.normalizeDirection(raw)) {
            "FRONT" -> RadarDirection.FRONT
            "SIDE" -> RadarDirection.SIDE
            "REAR" -> RadarDirection.REAR
            "UNKNOWN" -> RadarDirection.UNKNOWN
            else -> default
        }

    fun parseScriptLaserJammerState(
        raw: String?,
        default: LaserJammerState = LaserJammerState.NONE
    ): LaserJammerState =
        when (LoopScriptSchema.normalizeLaserJammerState(raw)) {
            "JAMMING" -> LaserJammerState.JAMMING
            "DISARMED" -> LaserJammerState.DISARMED
            "RECEIVE_ONLY" -> LaserJammerState.RECEIVE_ONLY
            "NONE" -> LaserJammerState.NONE
            else -> default
        }

    private fun directionToCsvChar(direction: RadarDirection): String = when (direction) {
        RadarDirection.FRONT -> "F"
        RadarDirection.SIDE -> "S"
        RadarDirection.REAR -> "R"
        RadarDirection.UNKNOWN -> "F"
    }

    private fun bandToCsvToken(band: RadarBand): String = when (band) {
        RadarBand.KA -> "KA"
        RadarBand.K -> "K"
        RadarBand.X -> "X"
        RadarBand.LASER -> "LASER"
        RadarBand.MRCD -> "MRCD"
        RadarBand.GATSO -> "GATSO"
        RadarBand.POP -> "POP"
        RadarBand.UNKNOWN -> "KA"
    }

    private fun formatFreqGhz4(frequencyMhz: Int): String =
        String.format(Locale.US, "%.4f", frequencyMhz / 1_000.0)

    private fun barsToRawStrength(signalBars: Int): Int =
        (signalBars.coerceIn(1, 8) * 11 + 10).coerceIn(20, 99)

    private fun barsToV1RawStrength(signalBars: Int): Int {
        if (signalBars <= 0) return 0
        return (((signalBars.coerceIn(1, 8) - 1) * 254 + 6) / 7 + 1).coerceIn(1, 255)
    }

    private fun wrapUnidenSlots(profile: LoopDetectorProfile, slotEntries: List<String>): ByteArray {
        val targetSlots = if (profile == LoopDetectorProfile.R9W) 8 else 4
        val padded = ArrayList<String>(targetSlots)
        for (i in 0 until targetSlots) {
            padded += slotEntries.getOrNull(i)?.takeIf { it.isNotBlank() } ?: "0"
        }
        return padded.joinToString("&").toByteArray(StandardCharsets.US_ASCII)
    }

    /**
     * Synthesizes an authentic Uniden Alert Clear packet (`0&0&0&0` for R4W/R8W,
     * `0&0&0&0&0&0&0&0` for R9W) suitable for `UnidenAdapter.feedRawPacketForTest(bytes)`.
     */
    fun buildUnidenAlertClearPacket(profile: LoopDetectorProfile): ByteArray {
        val slots = if (profile == LoopDetectorProfile.R9W) {
            "0&0&0&0&0&0&0&0"
        } else {
            "0&0&0&0"
        }
        return slots.toByteArray(StandardCharsets.US_ASCII)
    }

    /**
     * Synthesizes an authentic Uniden single-radar CSV frame (`6EB675AB` layout).
     *
     * Guardrails enforced:
     * - `Ka`, `Laser`, and `POP` are permanently protected from lockout (`field[7] == 3` clamped to `1`).
     * - On `R9W`, radar slot `0` (and optional slot `4` rear duplicate within `<= 3 MHz`) carry the
     *   authentic trailing empty 9th field (`...,1,`) to exercise the strict LASER-only 9th-field guard.
     */
    fun buildUnidenSingleRadarPacket(
        profile: LoopDetectorProfile,
        band: RadarBand,
        frequencyMhz: Int,
        signalBars: Int,
        direction: RadarDirection,
        field7MuteCode: Int = 1,
        includeR9wRearDuplicate: Boolean = false
    ): ByteArray {
        val safeField7 = if (band in LOCKOUT_PROTECTED_RADAR_BANDS && field7MuteCode == 3) {
            1
        } else {
            field7MuteCode.coerceIn(1, 6)
        }
        val flagToken = if (safeField7 in 2..6) "01" else "00"
        val bars = signalBars.coerceIn(1, 8)
        val rawStrength = barsToRawStrength(bars)
        val bandToken = bandToCsvToken(band)
        val dirChar = directionToCsvChar(direction)
        val freqText = formatFreqGhz4(frequencyMhz)
        val r9Trailing = if (profile == LoopDetectorProfile.R9W) "," else ""
        val slot0 = "1,$flagToken,$bandToken,$bars,$rawStrength,$freqText,$dirChar,$safeField7$r9Trailing"

        if (profile == LoopDetectorProfile.R9W) {
            val slot4 = if (includeR9wRearDuplicate && band != RadarBand.LASER) {
                val dupBars = (bars - 2).coerceAtLeast(1)
                val dupStrength = barsToRawStrength(dupBars)
                val dupFreq = formatFreqGhz4(frequencyMhz + 2) // <= 3 MHz front/rear duplicate
                "1,$flagToken,$bandToken,$dupBars,$dupStrength,$dupFreq,R,$safeField7,"
            } else {
                "0"
            }
            return wrapUnidenSlots(
                profile = profile,
                slotEntries = listOf(slot0, "0", "0", "0", slot4, "0", "0", "0")
            )
        }
        return wrapUnidenSlots(profile = profile, slotEntries = listOf(slot0))
    }

    /**
     * Synthesizes an authentic Uniden multi-bogey CSV frame:
     * - `R9W`: 8-slot `&`-delimited CSV with empty trailing 9th fields on radar slots `0` and `4`
     *   plus a duplicate Ka hit within `<= 3 MHz` across front/rear antenna groups (`+2 MHz`) so
     *   `UnidenPacketParser` deduplicates 4 active antenna slots down to 3 unique bogeys.
     * - `R8W` / `R4W`: 4-slot `&`-delimited CSV (`Ka 34.712 F`, `Ka 35.504 S`, `K 24.150 R`, `0`).
     */
    fun buildUnidenMultiBogeyPacket(
        profile: LoopDetectorProfile,
        primaryFreqMhz: Int = 34_712,
        primaryBars: Int = 7,
        isMuted: Boolean = false
    ): ByteArray {
        val flagToken = if (isMuted) "01" else "00"
        val field7 = if (isMuted) 2 else 1
        val clampedBars = primaryBars.coerceIn(1, 8)
        val primaryStrength = barsToRawStrength(clampedBars)
        val primaryFreqText = formatFreqGhz4(primaryFreqMhz)

        if (profile == LoopDetectorProfile.R9W) {
            val rearDupBars = (clampedBars - 2).coerceAtLeast(1)
            val rearDupStrength = barsToRawStrength(rearDupBars)
            val rearDupFreqText = formatFreqGhz4(primaryFreqMhz + 2) // 2 MHz <= 3 MHz tolerance
            return wrapUnidenSlots(
                profile = profile,
                slotEntries = listOf(
                    // Slot 0: Front antenna primary Ka with trailing empty 9th field
                    "1,$flagToken,KA,$clampedBars,$primaryStrength,$primaryFreqText,F,$field7,",
                    // Slot 1: Secondary Ka Side
                    "1,$flagToken,KA,4,68,35.5040,S,$field7",
                    "0",
                    "0",
                    // Slot 4: Rear antenna duplicate Ka within <= 3 MHz + trailing empty 9th field
                    "1,$flagToken,KA,$rearDupBars,$rearDupStrength,$rearDupFreqText,R,$field7,",
                    // Slot 5: Tertiary K Rear
                    "1,$flagToken,K,2,46,24.1500,R,$field7",
                    "0",
                    "0"
                )
            )
        }

        return wrapUnidenSlots(
            profile = profile,
            slotEntries = listOf(
                "1,$flagToken,KA,$clampedBars,$primaryStrength,$primaryFreqText,F,$field7",
                "1,$flagToken,KA,4,68,35.5040,S,$field7",
                "1,$flagToken,K,2,46,24.1500,R,$field7",
                "0"
            )
        )
    }

    /**
     * Synthesizes an authentic 9-field Uniden `LASER` jammer CSV frame
     * (`1,02,LASER,8,99,<gunId>,<dir>,<field7>,0` for `JAMMING`, or `01` for `DISARMED`/`RECEIVE_ONLY`).
     *
     * Works across `R9W` (8-slot + directional arrows), `R4W` (4-slot omni; adapter strips arrows to
     * `UNKNOWN` while preserving `laserJammerConnected = true` and Gun ID resolution), and `R8W`.
     */
    fun buildUnidenLaserJammerNineFieldPacket(
        profile: LoopDetectorProfile,
        jammerState: LaserJammerState,
        gunIdToken: String?,
        direction: RadarDirection = RadarDirection.FRONT,
        isMuted: Boolean = false
    ): ByteArray {
        val field1 = when (jammerState) {
            LaserJammerState.JAMMING -> "02"
            LaserJammerState.DISARMED, LaserJammerState.RECEIVE_ONLY -> "01"
            LaserJammerState.NONE -> "00"
        }
        val safeGun = gunIdToken?.trim()?.takeIf { it.isNotEmpty() } ?: "16"
        val dirChar = directionToCsvChar(direction)
        val field7 = if (isMuted) 2 else 1
        // Strictly 9 comma-separated fields on LASER slot so `laserJammerConnected == true`
        val laserSlot = "1,$field1,LASER,8,99,$safeGun,$dirChar,$field7,0"
        return wrapUnidenSlots(profile = profile, slotEntries = listOf(laserSlot))
    }

    /**
     * Synthesizes a simulated inbound `5987B4EF` Uniden RX command-response frame
     * (e.g., `BTdnGDEND:4=1`, `BTdnGDEND:3=1`, `BTdnGDEND:1=1`, `BTdnGDEND:0=1`, `BTdnGDEND:1=0`).
     */
    fun buildUnidenCommandResponseRxPacket(rxText: String): ByteArray =
        rxText.trim().toByteArray(StandardCharsets.UTF_8)

    /**
     * Synthesizes a valid Valentine One V1 Gen2 ESP alert table payload with optional `aux0` bit 6
     * K-verifier junk retraction (`isJunked = true`).
     */
    fun buildV1MultiBogeyEspPayload(
        primaryFreqMhz: Int = 34_712,
        primaryBars: Int = 7,
        isMuted: Boolean = false,
        includeJunkK: Boolean = false
    ): ByteArray {
        val specs = mutableListOf(
            LoopBogeyFrameSpec(
                band = RadarBand.KA,
                frequencyMhz = primaryFreqMhz,
                signalBars = primaryBars.coerceIn(1, 8),
                direction = RadarDirection.FRONT,
                isPriority = true,
                isJunked = false
            ),
            LoopBogeyFrameSpec(
                band = RadarBand.KA,
                frequencyMhz = 35_504,
                signalBars = 4,
                direction = RadarDirection.SIDE,
                isPriority = false,
                isJunked = false
            ),
            LoopBogeyFrameSpec(
                band = RadarBand.K,
                frequencyMhz = 24_150,
                signalBars = 2,
                direction = RadarDirection.REAR,
                isPriority = false,
                isJunked = false
            )
        )
        if (includeJunkK) {
            specs += LoopBogeyFrameSpec(
                band = RadarBand.K,
                frequencyMhz = 24_195,
                signalBars = 2,
                direction = RadarDirection.FRONT,
                isPriority = false,
                isJunked = true // Exercises aux0 bit 6 K-verifier junk retraction
            )
        }
        val frames = ArrayList<ByteArray>(specs.size + 1)
        frames += V1EspPacketCodec.encodeInfDisplayData(
            isMuted = isMuted,
            analyzerMode = RadarAppState.v1AnalyzerMode.value,
            isLaserActive = false,
            signalStrengthBarMask = 0x7F
        )
        specs.forEachIndexed { idx, spec ->
            val raw = barsToV1RawStrength(spec.signalBars)
            val isRear = spec.direction == RadarDirection.REAR
            frames += V1EspPacketCodec.encodeInfAlertData(
                index = idx + 1,
                count = specs.size,
                band = spec.band,
                frequencyMhz = spec.frequencyMhz,
                frontRawStrength = if (isRear) 0 else raw,
                rearRawStrength = if (isRear) raw else 0,
                direction = spec.direction,
                isPriority = spec.isPriority,
                isJunked = spec.isJunked
            )
        }
        return V1EspPacketCodec.concatFrames(*frames.toTypedArray())
    }

    /**
     * Synthesizes a single-alert Valentine One V1 Gen2 ESP payload (supporting Ka, K, X, Laser,
     * and `isJunked` K-verifier retraction).
     */
    fun buildV1SingleAlertEspPayload(
        band: RadarBand,
        frequencyMhz: Int,
        signalBars: Int,
        direction: RadarDirection,
        isMuted: Boolean,
        isJunked: Boolean = false
    ): ByteArray {
        val normalizedBand = when (band) {
            RadarBand.MRCD, RadarBand.GATSO -> RadarBand.K
            RadarBand.POP -> RadarBand.KA
            else -> band
        }
        val raw = barsToV1RawStrength(signalBars.coerceIn(1, 8))
        val isRear = direction == RadarDirection.REAR
        val display = V1EspPacketCodec.encodeInfDisplayData(
            isMuted = isMuted,
            analyzerMode = RadarAppState.v1AnalyzerMode.value,
            isLaserActive = normalizedBand == RadarBand.LASER,
            laserDirection = if (normalizedBand == RadarBand.LASER) direction else RadarDirection.UNKNOWN,
            signalStrengthBarMask = if (isJunked) 0x00 else 0x7F
        )
        val alertFrame = V1EspPacketCodec.encodeInfAlertData(
            index = 1,
            count = 1,
            band = normalizedBand,
            frequencyMhz = if (normalizedBand == RadarBand.LASER) 0 else frequencyMhz,
            frontRawStrength = if (isRear) 0 else raw,
            rearRawStrength = if (isRear) raw else 0,
            direction = direction,
            isPriority = !isJunked,
            isJunked = isJunked
        )
        return V1EspPacketCodec.concatFrames(display, alertFrame)
    }

    /**
     * Builds ephemeral Road Controls (`TRAFFIC_LIGHT` + `STOP_SIGN`) and a co-located
     * Red-Light / MRCD camera alert for `LoopActionType.ROAD_CONTROL_CAMERA` across all profiles
     * (including `STANDALONE_GPS`).
     */
    fun buildRoadControlAndCameraFixtures(
        action: LoopBeatAction,
        carPoint: LatLngPoint,
        headingDeg: Double,
        nowMs: Long,
        isStandaloneGps: Boolean
    ): Pair<List<UpcomingRoadControl>, ActiveCameraAlert> {
        val signalLat = action.lat ?: 40.7819
        val signalLon = action.lon ?: -73.9762
        val signalDistMeters = com.example.sabre.AheadFilter
            .haversineMeters(carPoint, LatLngPoint(signalLat, signalLon))
            .roundToInt()
            .coerceIn(35, 320)

        val stopLat = 40.7838
        val stopLon = -73.9749
        val stopDistMeters = com.example.sabre.AheadFilter
            .haversineMeters(carPoint, LatLngPoint(stopLat, stopLon))
            .roundToInt()
            .coerceIn(70, 480)

        val controls = listOf(
            UpcomingRoadControl(
                id = "sim_rc_signal_${action.id}",
                controlType = RoadControlType.TRAFFIC_LIGHT,
                latitude = signalLat,
                longitude = signalLon,
                distanceMeters = signalDistMeters,
                headingDeg = headingDeg,
                roadName = "W 79th St & Columbus Ave",
                source = RoadControlSource.OSM,
                status = RoadControlStatus.CONFIRMED
            ),
            UpcomingRoadControl(
                id = "sim_rc_stop_${action.id}",
                controlType = RoadControlType.STOP_SIGN,
                latitude = stopLat,
                longitude = stopLon,
                distanceMeters = stopDistMeters,
                headingDeg = headingDeg,
                roadName = "Columbus Ave",
                source = RoadControlSource.LEARNED,
                status = RoadControlStatus.CONFIRMED
            )
        )

        val camera = TrafficCamera(
            id = "sim_cam_rlc_mrcd_${action.id}",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = signalLat,
            lng = signalLon,
            bearingDeg = headingDeg,
            speedLimitMph = 25,
            roadName = "W 79th St & Columbus Ave",
            source = "SIM_OSM",
            updatedAtMs = nowMs
        )
        val cameraAlert = ActiveCameraAlert(
            camera = camera,
            distanceMeters = signalDistMeters,
            announcedAtMs = nowMs,
            isSuppressedByLockout = false,
            matchedLockoutId = null,
            mrcdConfirmed = !isStandaloneGps
        )
        return controls to cameraAlert
    }

    /**
     * Builds stationary Waze Police / Hazard alert pinned directly over the ephemeral heatmap cluster.
     */
    fun buildWazeHazardOverHeatmapFixtures(
        action: LoopBeatAction,
        carPoint: LatLngPoint,
        cycleStartedAtMs: Long
    ): List<RoadAlert> {
        val markerPt = LatLngPoint(action.lat ?: 40.7821, action.lon ?: -73.9766)
        val distMeters = com.example.sabre.AheadFilter.haversineMeters(carPoint, markerPt)
        return listOf(
            RoadAlert(
                id = "loop_waze_${action.id}",
                type = SabreAlertType.POLICE,
                label = "Police",
                description = action.notes?.take(64) ?: "Police reported on W 79th St Transverse",
                lat = markerPt.lat,
                lng = markerPt.lng,
                timestampSec = cycleStartedAtMs / 1000L,
                confidenceThumbs = 6,
                distanceMiles = distMeters / 1609.344,
                roadName = "W 79th St Transverse",
                source = "WAZE",
                bearingDeg = 119.0
            )
        )
    }

    /**
     * Builds an ephemeral Waze + Hotspot co-located stress bundle for multi-bogey correlation.
     */
    fun buildMultiThreatWazeAndHotspotFixtures(
        carPoint: LatLngPoint,
        headingDeg: Double,
        elapsedInBeatSec: Int,
        durationSec: Int,
        nowMs: Long
    ): Pair<List<RoadAlert>, UpcomingHotspotAlert> {
        val waze = listOf(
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
        val frac = (elapsedInBeatSec.toDouble() / max(durationSec - 1, 1).toDouble()).coerceIn(0.0, 1.0)
        val countdownFeet = (650.0 - 450.0 * frac).coerceAtLeast(100.0)
        val hotspot = UpcomingHotspotAlert(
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
            distanceMeters = countdownFeet * FEET_TO_METERS
        )
        return waze to hotspot
    }

    /**
     * Converts a normalized [Bogey] emitted by an ephemeral adapter into a HUD [UnidenAlert],
     * preserving all 11.15 fields (`hardwareMuteCode`, `hardwareMuteReason`, `laserJammerConnected`,
     * `laserJammerState`, `laserGunIdCode`, `laserGunName`, `isJunked`, and IO ghost tail fields).
     */
    fun bogeyToSimulatedUnidenAlert(
        bogey: Bogey,
        nowMs: Long,
        isCorrelatedThreat: Boolean = false,
        isInstantOnHit: Boolean = false,
        isGhostTail: Boolean = false,
        ghostTailRemainingSec: Int = 0,
        overrideJammerState: LaserJammerState? = null
    ): UnidenAlert {
        val muteReason = when (bogey.hardwareMuteCode) {
            2 -> RadarMuteReason.DETECTOR_MUTED
            3, 5 -> RadarMuteReason.LOCKOUT
            4 -> RadarMuteReason.AUTO_MUTE
            6 -> RadarMuteReason.LOW_SPEED
            else -> if (bogey.isMuted) RadarMuteReason.DETECTOR_MUTED else null
        }
        val effectiveJammerState = overrideJammerState ?: bogey.laserJammerState
        return UnidenAlert(
            id = bogey.id,
            band = bogey.band,
            frequencyGhz = bogey.frequencyGhz,
            signalBars = bogey.signalStrength.coerceIn(1, 8),
            maxBars = 8,
            direction = bogey.direction,
            isMuted = bogey.isMuted,
            timestampMs = nowMs,
            isCorrelatedThreat = isCorrelatedThreat,
            isInstantOnHit = isInstantOnHit,
            isGhostTail = isGhostTail,
            ghostTailRemainingSec = ghostTailRemainingSec,
            frequencyMhz = bogey.frequencyMhz,
            isJunked = bogey.isJunked,
            hardwareMuteReason = muteReason,
            hardwareMuteCode = bogey.hardwareMuteCode,
            laserJammerConnected = bogey.laserJammerConnected,
            laserJammerState = effectiveJammerState,
            laserGunIdCode = bogey.laserGunIdCode,
            laserGunName = bogey.laserGunName
        )
    }

    /**
     * Projects normalized [Bogey] objects returned from an ephemeral adapter (`UnidenAdapter` or
     * `V1Gen2Adapter`) directly onto `RadarAppState` HUD flows (`activeNormalizedBogeys`,
     * `activeRadarAlert`, `trackedBogeys`, `rfIntelligence`).
     */
    fun publishNormalizedBogeysToHud(
        bogeys: List<Bogey>,
        nowMs: Long,
        isCorrelatedThreat: Boolean = false,
        isInstantOnHit: Boolean = false,
        suppressionReason: String? = null,
        overrideJammerState: LaserJammerState? = null
    ): UnidenAlert? {
        RadarAppState.updateActiveNormalizedBogeys(bogeys)
        RadarAppState.pruneTrackedBogeys(nowMs = nowMs + 60_000L, ttlMs = 0L)

        val liveBogeys = bogeys.filterNot { it.isJunked }
        val priorityBogey = liveBogeys.firstOrNull { it.isPriority } ?: liveBogeys.firstOrNull()

        bogeys.forEach { bogey ->
            val keyFreq = bogey.frequencyMhz?.toString()
                ?: bogey.laserGunIdCode?.let { "g$it" }
                ?: "any"
            val status = when {
                bogey.isJunked -> BogeyTelemetryStatus.BSM
                bogey.hardwareMuteCode == 3 || bogey.hardwareMuteCode == 5 -> BogeyTelemetryStatus.LOCKED_OUT
                else -> BogeyTelemetryStatus.LIVE_THREAT
            }
            val detail = when {
                bogey.isJunked -> "V1 Junked"
                bogey.band == RadarBand.LASER && !bogey.laserGunName.isNullOrBlank() -> bogey.laserGunName
                bogey.hardwareMuteCode == 6 -> "Quiet-Ride"
                bogey.hardwareMuteCode == 3 -> "Lockout"
                bogey.direction == RadarDirection.UNKNOWN -> "Omni"
                else -> bogey.direction.displayName
            }
            RadarAppState.upsertTrackedBogey(
                TrackedBogey(
                    key = "${bogey.band.name}_${keyFreq}_${bogey.direction.name}",
                    alertId = bogey.id,
                    band = bogey.band,
                    frequencyGhz = bogey.frequencyGhz,
                    direction = bogey.direction,
                    signalBars = bogey.signalStrength.coerceIn(1, 8),
                    maxBars = 8,
                    status = status,
                    detailLabel = detail,
                    isInstantOn = isInstantOnHit && bogey.id == priorityBogey?.id,
                    isCorrelatedThreat = isCorrelatedThreat && bogey.id == priorityBogey?.id,
                    isPriority = bogey.isPriority,
                    isJunked = bogey.isJunked,
                    lastSeenMs = nowMs
                ),
                nowMs = nowMs,
                ttlMs = 30_000L
            )
        }

        val primaryAlert = priorityBogey?.let {
            bogeyToSimulatedUnidenAlert(
                bogey = it,
                nowMs = nowMs,
                isCorrelatedThreat = isCorrelatedThreat,
                isInstantOnHit = isInstantOnHit,
                overrideJammerState = overrideJammerState
            )
        }
        RadarAppState.updateActiveRadarAlert(primaryAlert)
        RadarAppState.updateDetectorHardwareMuteReason(primaryAlert?.hardwareMuteReason)
        RadarAppState.updateRfIntelligence(
            bogeys = liveBogeys.size,
            instantOn = isInstantOnHit,
            suppressionReason = suppressionReason
        )
        return primaryAlert
    }
}
