package com.example.state

import android.location.Location

enum class RadarBand(val displayName: String) {
    KA("Ka"),
    K("K"),
    X("X"),
    LASER("Laser"),
    MRCD("MRCD"),
    GATSO("Gatso"),
    POP("POP"),
    UNKNOWN("Radar");

    companion object {
        val Ka: RadarBand get() = KA
        val Laser: RadarBand get() = LASER
        val Gatso: RadarBand get() = GATSO
    }
}

enum class RadarDirection(val displayName: String, val shortLabel: String) {
    FRONT("Front", "FWD"),
    SIDE("Side", "SIDE"),
    REAR("Rear", "REAR"),
    UNKNOWN("Unknown", "DIR")
}

data class UnidenAlert(
    val id: String,
    val band: RadarBand,
    val frequencyGhz: Double?,
    val signalBars: Int,
    val maxBars: Int = 8,
    val direction: RadarDirection,
    val isMuted: Boolean,
    val timestampMs: Long = System.currentTimeMillis(),
    val isCorrelatedThreat: Boolean = false,
    val isInstantOnHit: Boolean = false,
    val isGhostTail: Boolean = false,
    val ghostTailRemainingSec: Int = 0,
    val frequencyMhz: Int? = Bogey.normalizeGhzToMhz(frequencyGhz),
    val isJunked: Boolean = false,
    val hardwareMuteReason: RadarMuteReason? = null,
    val hardwareMuteCode: Int? = null,
    val laserJammerConnected: Boolean = false,
    val laserJammerState: LaserJammerState = LaserJammerState.NONE,
    val laserGunIdCode: Int? = null,
    val laserGunName: String? = null
) {
    fun formattedFrequency(): String {
        return when {
            band == RadarBand.LASER -> "LASER"
            frequencyMhz != null && frequencyMhz > 0 ->
                String.format(java.util.Locale.US, "%.3f GHz", frequencyMhz / 1_000.0)
            frequencyGhz != null && frequencyGhz > 0.0 ->
                String.format(java.util.Locale.US, "%.3f GHz", frequencyGhz)
            else -> band.displayName
        }
    }
}

enum class DetectorGpsPoiType {
    SPEED_CAMERA,
    RED_LIGHT_CAMERA,
    USER_MARK
}

/**
 * Decoded binary GPS POI record broadcast by the Uniden R8w on BLE characteristic `15005991`.
 * Note: [DetectorGpsPoiType.USER_MARK] (`0x03`) records are strictly plot-only and must never
 * be written into `LockoutEngine`.
 */
data class DetectorGpsPoi(
    val type: DetectorGpsPoiType,
    val latitude: Double,
    val longitude: Double,
    val headingDeg: Int?,
    val speedLimit: Int? = null
)

sealed interface UnidenConnectionState {
    data object Disconnected : UnidenConnectionState
    data object Scanning : UnidenConnectionState
    data class PairingRequired(val message: String) : UnidenConnectionState
    data class Connecting(val deviceName: String) : UnidenConnectionState
    data class Connected(
        val deviceName: String,
        val deviceAddress: String,
        val isMuted: Boolean = false
    ) : UnidenConnectionState
    data class Error(val message: String) : UnidenConnectionState
}

enum class SabreAlertType(val label: String) {
    POLICE("Police"),
    SPEED_TRAP("Speed Trap"),
    HAZARD("Road Hazard"),
    ACCIDENT("Crash"),
    CAMERA("Traffic Camera"),
    CONSTRUCTION("Construction"),
    WEATHER("Weather Hazard"),
    OTHER("Alert")
}

data class RoadAlert(
    val id: String,
    val type: SabreAlertType,
    val label: String,
    val description: String,
    val lat: Double,
    val lng: Double,
    val timestampSec: Long,
    val confidenceThumbs: Int = 1,
    val distanceMiles: Double = 0.0,
    val lateralMeters: Double = 0.0,
    val roadName: String = "",
    val source: String = "SABRE",
    val bearingDeg: Double? = null,
    val rawSubtype: String = ""
)

/**
 * Granular per-category Waze / WzSabre alert ingestion filter persisted per driver profile.
 * Applied upstream before Android Auto map markers, top-left Hazard banners, Phone HUD
 * "Ahead on My Road", SESSION W counter increments, TTS/audio cues, and Risk Score calculations.
 */
data class WazeAlertFilterConfig(
    val policeEnabled: Boolean = true,
    val accidentsEnabled: Boolean = true,
    val roadClosuresEnabled: Boolean = true,
    val roadHazardsEnabled: Boolean = true,
    val shoulderCarEnabled: Boolean = false,
    val weatherHazardsEnabled: Boolean = true,
    val trafficJamsEnabled: Boolean = true
) {
    val enabledCategoryCount: Int
        get() = listOf(
            policeEnabled,
            accidentsEnabled,
            roadClosuresEnabled,
            roadHazardsEnabled,
            shoulderCarEnabled,
            weatherHazardsEnabled,
            trafficJamsEnabled
        ).count { it }

    fun matches(alert: RoadAlert): Boolean = when (classifyCategory(alert)) {
        WazeAlertFilterCategory.POLICE -> policeEnabled
        WazeAlertFilterCategory.ACCIDENT -> accidentsEnabled
        WazeAlertFilterCategory.ROAD_CLOSURE -> roadClosuresEnabled
        WazeAlertFilterCategory.SHOULDER_CAR -> shoulderCarEnabled
        WazeAlertFilterCategory.WEATHER -> weatherHazardsEnabled
        WazeAlertFilterCategory.TRAFFIC_JAM -> trafficJamsEnabled
        WazeAlertFilterCategory.ROAD_HAZARD -> roadHazardsEnabled
    }

    companion object {
        const val TOTAL_CATEGORY_COUNT: Int = 7

        enum class WazeAlertFilterCategory {
            POLICE,
            ACCIDENT,
            ROAD_CLOSURE,
            ROAD_HAZARD,
            SHOULDER_CAR,
            WEATHER,
            TRAFFIC_JAM
        }

        fun classifyCategory(alert: RoadAlert): WazeAlertFilterCategory {
            val rawSub = alert.rawSubtype.uppercase(java.util.Locale.US)
            val combined = "${alert.rawSubtype} ${alert.label} ${alert.description}".uppercase(java.util.Locale.US)

            if (rawSub.contains("SHOULDER") ||
                combined.contains("HAZARD_ON_SHOULDER") ||
                combined.contains("ON SHOULDER") ||
                combined.contains("CAR STOPPED") ||
                combined.contains("STOPPED CAR") ||
                combined.contains("STOPPED VEHICLE") ||
                combined.contains("VEHICLE STOPPED")
            ) {
                return WazeAlertFilterCategory.SHOULDER_CAR
            }

            if (rawSub.contains("ROAD_CLOSED") ||
                rawSub.contains("CLOSURE") ||
                combined.contains("ROAD_CLOSED") ||
                combined.contains("ROAD CLOSED") ||
                combined.contains("ROAD CLOSURE") ||
                combined.contains("LANE CLOSED")
            ) {
                return WazeAlertFilterCategory.ROAD_CLOSURE
            }

            if (rawSub.contains("JAM") ||
                combined.contains("JAM_") ||
                combined.contains("HEAVY TRAFFIC") ||
                combined.contains("TRAFFIC JAM") ||
                combined.contains("STANDSTILL") ||
                combined.contains("MODERATE TRAFFIC")
            ) {
                return WazeAlertFilterCategory.TRAFFIC_JAM
            }

            if (alert.type == SabreAlertType.WEATHER ||
                rawSub.contains("WEATHER") ||
                rawSub.contains("FOG") ||
                rawSub.contains("HAIL") ||
                rawSub.contains("FLOOD") ||
                rawSub.contains("ICE") ||
                rawSub.contains("SNOW") ||
                combined.contains("HAZARD_WEATHER") ||
                combined.contains("FOG AHEAD") ||
                combined.contains("FLOODING") ||
                combined.contains("ICE ON ROAD")
            ) {
                return WazeAlertFilterCategory.WEATHER
            }

            if (alert.type == SabreAlertType.POLICE ||
                alert.type == SabreAlertType.SPEED_TRAP ||
                alert.type == SabreAlertType.CAMERA ||
                rawSub.contains("POLICE") ||
                rawSub.contains("SPEED_TRAP") ||
                rawSub.contains("CAMERA")
            ) {
                return WazeAlertFilterCategory.POLICE
            }

            if (alert.type == SabreAlertType.ACCIDENT ||
                rawSub.contains("ACCIDENT") ||
                rawSub.contains("CRASH")
            ) {
                return WazeAlertFilterCategory.ACCIDENT
            }

            return WazeAlertFilterCategory.ROAD_HAZARD
        }

        /**
         * Normalizes raw Waze subtype strings for clean driver display
         * (e.g., `"Hazard on shoulder car stopped"` -> `"Car Stopped on Shoulder"`,
         * `"Hazard on road object"` -> `"Object on Road"`).
         */
        fun normalizeWazeSubtypeDisplay(rawSubtypeOrText: String): String {
            val cleaned = rawSubtypeOrText.trim()
            if (cleaned.isEmpty()) return ""
            val key = cleaned.uppercase(java.util.Locale.US)
                .replace(Regex("[\\s\\-]+"), "_")
                .replace(Regex("_+"), "_")
                .trim('_')
            return when {
                key == "HAZARD_ON_SHOULDER_CAR_STOPPED" || key.contains("SHOULDER_CAR_STOPPED") ->
                    "Car Stopped on Shoulder"
                key == "HAZARD_ON_SHOULDER_ANIMALS" || key.contains("SHOULDER_ANIMAL") ->
                    "Animal on Shoulder"
                key == "HAZARD_ON_SHOULDER_MISSING_SIGN" ->
                    "Missing Sign"
                key == "HAZARD_ON_SHOULDER" ->
                    "Hazard on Shoulder"
                key == "HAZARD_ON_ROAD_OBJECT" || key.contains("ROAD_OBJECT") ->
                    "Object on Road"
                key == "HAZARD_ON_ROAD_POT_HOLE" || key.contains("POT_HOLE") || key.contains("POTHOLE") ->
                    "Pothole on Road"
                key == "HAZARD_ON_ROAD_CONSTRUCTION" || key.contains("ROAD_CONSTRUCTION") ->
                    "Construction"
                key == "HAZARD_ON_ROAD_ROAD_KILL" || key.contains("ROAD_KILL") || key.contains("ROADKILL") ->
                    "Animal on Road"
                key == "HAZARD_ON_ROAD_CAR_STOPPED" ->
                    "Stopped Car on Road"
                key == "HAZARD_ON_ROAD_TRAFFIC_LIGHT_FAULT" ->
                    "Broken Traffic Light"
                key == "HAZARD_ON_ROAD_EMERGENCY_VEHICLE" || key.contains("EMERGENCY_VEHICLE") ->
                    "Emergency Vehicle"
                key == "HAZARD_ON_ROAD_ICE" ->
                    "Ice on Road"
                key == "HAZARD_ON_ROAD_LANE_CLOSED" ->
                    "Lane Closed"
                key == "HAZARD_ON_ROAD_OIL" ->
                    "Oil on Road"
                key == "HAZARD_ON_ROAD" ->
                    "Road Hazard"
                key == "HAZARD_WEATHER_FOG" ->
                    "Fog Ahead"
                key == "HAZARD_WEATHER_HAIL" ->
                    "Hail"
                key == "HAZARD_WEATHER_HEAVY_RAIN" ->
                    "Heavy Rain"
                key == "HAZARD_WEATHER_HEAVY_SNOW" ->
                    "Heavy Snow"
                key == "HAZARD_WEATHER_FLOOD" ->
                    "Flooding"
                key == "HAZARD_WEATHER_MONSOON" ->
                    "Severe Storm"
                key == "HAZARD_WEATHER_TORNADO" ->
                    "Tornado Warning"
                key == "HAZARD_WEATHER_HEAT_WAVE" ->
                    "Heat Advisory"
                key == "HAZARD_WEATHER_HURRICANE" ->
                    "Hurricane Warning"
                key == "HAZARD_WEATHER_FREEZING_RAIN" ->
                    "Freezing Rain"
                key == "HAZARD_WEATHER" ->
                    "Weather Hazard"
                key.startsWith("ROAD_CLOSED") ->
                    "Road Closed"
                key == "POLICE_HIDING" ->
                    "Police (Hidden)"
                key == "POLICE_VISIBLE" ->
                    "Police"
                key == "POLICE_WITH_MOBILE_CAMERA" ->
                    "Mobile Speed Camera"
                key == "ACCIDENT_MAJOR" ->
                    "Major Crash"
                key == "ACCIDENT_MINOR" ->
                    "Minor Crash"
                key == "JAM_STAND_STILL_TRAFFIC" ->
                    "Standstill Traffic"
                key == "JAM_HEAVY_TRAFFIC" ->
                    "Heavy Traffic"
                key == "JAM_MODERATE_TRAFFIC" ->
                    "Moderate Traffic"
                key == "JAM_LIGHT_TRAFFIC" ->
                    "Light Traffic"
                else -> cleaned
            }
        }
    }
}

data class ThreatBanner(
    val id: String,
    val title: String,
    val subtitle: String,
    val isRadar: Boolean,
    val isCritical: Boolean = false,
    val isSilent: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val radarBand: RadarBand? = null,
    val radarFrequencyGhz: Double? = null,
    val radarSignalBars: Int = 0,
    val radarMaxBars: Int = 8,
    val radarDirection: RadarDirection? = null,
    val radarGunFamily: String? = null,
    val isCorrelatedThreat: Boolean = false,
    val isSabreAlert: Boolean = false,
    val sabreAlertType: SabreAlertType? = null,
    val distanceFeet: Int? = null,
    val queuedAlertsCount: Int = 0,
    val isInstantOnHit: Boolean = false,
    val isGhostTail: Boolean = false,
    val ghostTailRemainingSec: Int = 0
)

enum class NavSdkStatus(val label: String) {
    UNINITIALIZED("Uninitialized"),
    TERMS_REQUIRED("Terms Required"),
    READY("Ready"),
    NAVIGATING("Navigating"),
    ERROR("Error")
}

enum class SabreStatus(val label: String) {
    IDLE("Idle"),
    PLUGIN_ACTIVE("Plugin IPC"),
    ERROR("Error")
}

data class RouteDestination(
    val placeId: String,
    val name: String,
    val address: String,
    val lat: Double,
    val lng: Double
)

enum class FavoriteSlotType(val displayLabel: String) {
    HOME("Home"),
    WORK("Work"),
    CUSTOM("Favorite")
}

data class FavoriteDestination(
    val id: String,
    val slotType: FavoriteSlotType,
    val label: String,
    val destination: RouteDestination,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val entranceLat: Double? = null,
    val entranceLon: Double? = null,
    val pinZoneStreetOverride: String? = null
) {
    val cleanPinZoneStreetOverride: String?
        get() = pinZoneStreetOverride?.trim()?.takeIf { it.isNotEmpty() }

    val hasEntrancePin: Boolean
        get() = entranceLat != null &&
            entranceLon != null &&
            entranceLat.isFinite() &&
            entranceLon.isFinite() &&
            entranceLat in -90.0..90.0 &&
            entranceLon in -180.0..180.0 &&
            (entranceLat != 0.0 || entranceLon != 0.0)

    /**
     * Returns the effective [RouteDestination] for TomTom routing: routes directly to
     * `(entranceLat, entranceLon)` when an Entrance Pin is set while preserving the clean
     * Favorite display name.
     */
    fun toRoutingDestination(): RouteDestination {
        val pinLat = entranceLat
        val pinLon = entranceLon
        return if (hasEntrancePin && pinLat != null && pinLon != null) {
            destination.copy(lat = pinLat, lng = pinLon)
        } else {
            destination
        }
    }
}

enum class PoiCategory(
    val label: String,
    val shortLabel: String,
    val tomTomCategorySet: String,
    val badgeGlyph: String,
    val markerColorArgb: Int
) {
    EV_CHARGING(
        label = "EV Charging",
        shortLabel = "EV Charge",
        tomTomCategorySet = "7309",
        badgeGlyph = "EV",
        markerColorArgb = 0xFF00E676.toInt()
    ),
    GAS_STATION(
        label = "Gas Stations",
        shortLabel = "Gas",
        tomTomCategorySet = "7311",
        badgeGlyph = "G",
        markerColorArgb = 0xFF00E5FF.toInt()
    ),
    RESTAURANT(
        label = "Restaurants",
        shortLabel = "Food",
        tomTomCategorySet = "7315",
        badgeGlyph = "R",
        markerColorArgb = 0xFFFFB300.toInt()
    ),
    BANK(
        label = "Banks & ATMs",
        shortLabel = "Banks",
        tomTomCategorySet = "7321,7397",
        badgeGlyph = "$",
        markerColorArgb = 0xFF7C4DFF.toInt()
    ),
    COFFEE(
        label = "Coffee & Cafes",
        shortLabel = "Coffee",
        tomTomCategorySet = "9376",
        badgeGlyph = "C",
        markerColorArgb = 0xFFFF7043.toInt()
    ),
    REST_PARKING(
        label = "Rest & Parking",
        shortLabel = "Rest/Park",
        tomTomCategorySet = "7395,7313",
        badgeGlyph = "P",
        markerColorArgb = 0xFF40C4FF.toInt()
    );

    fun matchesTomTomCategoryId(id: Int): Boolean {
        val codes = tomTomCategorySet.split(',').mapNotNull { it.trim().toIntOrNull() }
        return codes.any { code -> id == code || id / 1000 == code }
    }
}

data class EvChargingAvailability(
    val availableConnectors: Int,
    val totalConnectors: Int,
    val maxPowerKw: Double? = null,
    val connectorSummary: String = ""
) {
    val availableStalls: Int get() = availableConnectors

    fun formattedBadge(): String {
        val powerPart = maxPowerKw?.takeIf { it > 0.0 }?.let { " • ${kotlin.math.round(it).toInt()} kW" }.orEmpty()
        return "$availableConnectors/$totalConnectors open$powerPart"
    }

    fun compactLabel(): String = formattedBadge()
    fun formattedSummary(): String = formattedBadge()
}

data class FavoriteEtaSummary(
    val favoriteId: String,
    val travelTimeSeconds: Int,
    val trafficDelaySeconds: Int = 0,
    val distanceMeters: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val delayMinutes: Int get() = (trafficDelaySeconds / 60).coerceAtLeast(0)

    fun formattedDuration(): String {
        val mins = ((travelTimeSeconds + 30) / 60).coerceAtLeast(1)
        return if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "$mins min"
    }

    fun formattedDelayTag(): String? = if (delayMinutes >= 3) "+${delayMinutes}m traffic" else null

    fun formattedCompactEta(): String {
        val duration = formattedDuration()
        return if (delayMinutes >= 3) "$duration (+${delayMinutes}m)" else duration
    }

    fun formattedEtaLabel(): String {
        val duration = formattedDuration()
        return if (delayMinutes >= 3) "$duration (+${delayMinutes}m traffic)" else duration
    }
}

enum class TrafficIncidentCategory(val label: String, val badgeGlyph: String, val colorArgb: Int) {
    ACCIDENT("Crash", "!", 0xFFFF1744.toInt()),
    ROAD_CLOSED("Closed", "X", 0xFFD50000.toInt()),
    ROADWORKS("Roadwork", "W", 0xFFFFB300.toInt()),
    JAM("Traffic Jam", "J", 0xFFFF6D00.toInt()),
    HAZARD("Hazard", "H", 0xFFFFC400.toInt()),
    WEATHER("Weather", "S", 0xFF40C4FF.toInt()),
    OTHER("Traffic Alert", "T", 0xFFFFAB40.toInt());

    val shortLabel: String get() = label
}

data class TrafficIncident(
    val id: String,
    val category: TrafficIncidentCategory,
    val description: String,
    val roadNumber: String = "",
    val delaySeconds: Int = 0,
    val magnitude: Int = 0,
    val lat: Double,
    val lng: Double,
    val distanceAheadMeters: Int = 0
) {
    val isCritical: Boolean
        get() = category == TrafficIncidentCategory.ACCIDENT ||
            category == TrafficIncidentCategory.ROAD_CLOSED ||
            magnitude >= 3

    fun formattedAheadLabel(): String {
        val distPart = if (distanceAheadMeters > 0) {
            ThreatDistanceFormatter.formatDistanceMeters(distanceAheadMeters.toDouble())
        } else {
            "Ahead"
        }
        val delayPart = if (delaySeconds >= 60) {
            " • +${(delaySeconds + 30) / 60}m"
        } else {
            ""
        }
        val roadPart = roadNumber.takeIf { it.isNotBlank() }?.let { " on $it" }.orEmpty()
        return "${category.label}$roadPart ($distPart$delayPart)"
    }

    fun formattedSummary(): String = formattedAheadLabel()
    fun shortBanner(): String = formattedAheadLabel()
}

data class RoutePoi(
    val id: String,
    val name: String,
    val category: PoiCategory,
    val address: String,
    val lat: Double,
    val lng: Double,
    val distanceFromCarMeters: Int = 0,
    val detourSeconds: Int? = null,
    val chargingAvailabilityId: String? = null,
    val evAvailability: EvChargingAvailability? = null
) {
    fun toRouteDestination(): RouteDestination = RouteDestination(
        placeId = "poi_$id",
        name = name,
        address = address,
        lat = lat,
        lng = lng
    )

    fun formattedDetourLabel(): String {
        val base = run {
            val sec = detourSeconds
            if (sec != null && sec >= 60) {
                "+${(sec + 30) / 60} min detour"
            } else if (distanceFromCarMeters > 0) {
                val miles = distanceFromCarMeters / 1609.344
                if (miles < 10.0) String.format(java.util.Locale.US, "%.1f mi ahead", miles)
                else String.format(java.util.Locale.US, "%d mi ahead", kotlin.math.round(miles).toInt())
            } else {
                "On route"
            }
        }
        val evBadge = evAvailability?.formattedBadge()
        return if (evBadge != null) "$evBadge • $base" else base
    }
}

enum class ManeuverDirection(val shortLabel: String) {
    LEFT("Turn Left"),
    RIGHT("Turn Right"),
    SLIGHT_LEFT("Bear Left"),
    SLIGHT_RIGHT("Bear Right"),
    SHARP_LEFT("Sharp Left"),
    SHARP_RIGHT("Sharp Right"),
    MERGE_LEFT("Merge Left"),
    MERGE_RIGHT("Merge Right"),
    MERGE("Merge"),
    RAMP_LEFT("Exit Left"),
    RAMP_RIGHT("Exit Right"),
    FORK_LEFT("Keep Left"),
    FORK_RIGHT("Keep Right"),
    U_TURN("U-Turn"),
    ROUNDABOUT("Roundabout"),
    ARRIVE("Arrive"),
    DEPART("Depart"),
    STRAIGHT("Continue");

    val isActionableTurn: Boolean
        get() = this != STRAIGHT && this != DEPART
}

enum class LaneDirection(val shortLabel: String) {
    LEFT("Left"),
    SLIGHT_LEFT("Slight Left"),
    SHARP_LEFT("Sharp Left"),
    STRAIGHT("Straight"),
    SLIGHT_RIGHT("Slight Right"),
    RIGHT("Right"),
    SHARP_RIGHT("Sharp Right"),
    LEFT_U_TURN("U-Turn Left"),
    RIGHT_U_TURN("U-Turn Right")
}

data class LaneGuidanceOption(
    val directions: List<LaneDirection>,
    val isRecommended: Boolean
)

data class RouteLaneSection(
    val startPointIndex: Int,
    val endPointIndex: Int,
    val lanes: List<LaneGuidanceOption>
)

data class RouteTrafficSection(
    val startPointIndex: Int,
    val endPointIndex: Int,
    val delaySeconds: Int
)

data class NavStepPreview(
    val instruction: String,
    val roadName: String,
    val distanceMeters: Int,
    val remainingMeters: Int,
    val remainingSeconds: Int,
    val maneuverDirection: ManeuverDirection = ManeuverDirection.STRAIGHT,
    val isRecalculating: Boolean = false,
    val trafficDelaySeconds: Int = 0,
    val historicDurationSeconds: Int = 0,
    val noTrafficDurationSeconds: Int = 0,
    val routingProvider: String = "TomTom Traffic",
    val stepInitialDistanceMeters: Int = 0,
    val laneGuidance: List<LaneGuidanceOption> = emptyList(),
    val exitNumber: String? = null,
    val isHighwayRoad: Boolean = false,
    val nextStep: NextNavStepPreview? = null
) {
    /**
     * Compares live traffic ETA against TomTom historic typical travel time for this time of day.
     */
    fun formattedLiveVsHistoricLabel(): String? {
        if (historicDurationSeconds <= 0 || remainingSeconds <= 0) return null
        val deltaMin = kotlin.math.round((remainingSeconds - historicDurationSeconds) / 60.0).toInt()
        return when {
            deltaMin >= 2 -> "+${deltaMin}m vs typical"
            deltaMin <= -2 -> "${-deltaMin}m faster than usual"
            else -> "Typical traffic"
        }
    }
}

data class OpenRouteStep(
    val instruction: String,
    val roadName: String,
    val maneuverLat: Double,
    val maneuverLng: Double,
    val distanceMeters: Int,
    val durationSeconds: Int,
    val maneuverDirection: ManeuverDirection = ManeuverDirection.STRAIGHT,
    val exitNumber: String? = null,
    val routeOffsetMeters: Int = 0,
    val cumulativeTravelTimeSeconds: Int? = null,
    val isHighwayApproach: Boolean = false
)

data class OpenRoutePlan(
    val destination: RouteDestination,
    val points: List<LatLngPoint>,
    val steps: List<OpenRouteStep>,
    val totalDistanceMeters: Int,
    val totalDurationSeconds: Int,
    val routeSummary: String = "",
    val trafficDelaySeconds: Int = 0,
    val historicDurationSeconds: Int = 0,
    val noTrafficDurationSeconds: Int = 0,
    val liveTrafficIncidentsDurationSeconds: Int = 0,
    val routingProvider: String = "TomTom Traffic",
    val laneSections: List<RouteLaneSection> = emptyList(),
    val motorwayPointRanges: List<IntRange> = emptyList(),
    val trafficSections: List<RouteTrafficSection> = emptyList(),
    val tunnelPointRanges: List<IntRange> = emptyList(),
    val isDriversRoute: Boolean = false
)

data class FasterRouteOffer(
    val id: String = java.util.UUID.randomUUID().toString(),
    val candidatePlan: OpenRoutePlan,
    val alternatives: List<OpenRoutePlan>,
    val savedSeconds: Int,
    val routeSummary: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val expiresAtMs: Long = createdAtMs + AUTO_DISMISS_MS
) {
    companion object {
        const val AUTO_DISMISS_MS: Long = 30_000L
    }

    val savedMinutes: Int
        get() = ((savedSeconds + 30) / 60).coerceAtLeast(1)

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs
}

data class UpcomingHotspotAlert(
    val cluster: HeatMapCluster,
    val distanceMeters: Double
) {
    val distanceFeet: Int
        get() = kotlin.math.round(distanceMeters.coerceAtLeast(0.0) * 3.2808399).toInt().coerceAtLeast(0)

    val distanceMiles: Double
        get() = distanceMeters.coerceAtLeast(0.0) / 1609.344
}

enum class FilterMode(val label: String) {
    ROUTE_CORRIDOR("Route Corridor"),
    CRUISE_CONE("Cruise Cone ±30°"),
    NO_FIX("Awaiting GPS")
}

enum class AppThemeMode(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    SYSTEM("System (Auto)", "System", "Follows phone or vehicle headlights"),
    DAY("Day (Light)", "Day", "High-visibility light cockpit for sunny driving"),
    NIGHT("Night (Dark)", "Night", "Low-glare dark obsidian cockpit for night driving");

    fun next(): AppThemeMode = when (this) {
        SYSTEM -> DAY
        DAY -> NIGHT
        NIGHT -> SYSTEM
    }
}

enum class MapStyleMode(val label: String) {
    AUTO("Auto (Headlights & Time)"),
    LIGHT("Day Light"),
    DARK("Night Dark")
}

enum class MapViewTheme(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    AUTO_ADAPTIVE("Auto (Day/Night)", "Auto", "Switches TomTom Day & Night via headlights & time"),
    STEALTH_DARK("TomTom Night", "Night", "High-contrast dark TomTom navigation style"),
    DAYLIGHT_CRISP("TomTom Day", "Day", "Crisp daytime TomTom road map for bright glare"),
    SATELLITE("Satellite Hybrid", "Satellite", "TomTom satellite imagery with hybrid roads & labels");

    fun normalizedForTomTom(): MapViewTheme = this

    companion object {
        val PRIMARY_THEMES: List<MapViewTheme> = entries.toList()

        fun fromStorageName(raw: String?): MapViewTheme {
            return entries.firstOrNull { it.name == raw } ?: AUTO_ADAPTIVE
        }
    }
}

enum class MachEHeadlightMode(
    val label: String,
    val shortLabel: String
) {
    SUNRISE_SUNSET("Sunrise / Sunset", "Sunrise / Sunset"),
    AUTO_CAR_DARK_MODE("Auto (Android Auto Dark Mode)", "Auto (Car Dark)");

    fun next(): MachEHeadlightMode = when (this) {
        SUNRISE_SUNSET -> AUTO_CAR_DARK_MODE
        AUTO_CAR_DARK_MODE -> SUNRISE_SUNSET
    }
}

/**
 * Automotive K-band Blind Spot Monitor (BSM) platforms mapped to observed narrowband
 * sub-windows within 24.050–24.250 GHz.
 *
 * Top 5 highest-false-rate brands are enabled by default; critical police K-band
 * frequencies (24.125 GHz and 24.150 GHz ± 0.002 GHz) always bypass BSM suppression.
 */
enum class BsmManufacturer(
    val displayName: String,
    val minGhz: Double,
    val maxGhz: Double,
    val defaultEnabled: Boolean
) {
    HONDA_ACURA("Honda / Acura", 24.194, 24.208, defaultEnabled = true),
    MAZDA("Mazda", 24.120, 24.129, defaultEnabled = true),
    GM_CADILLAC("GM / Cadillac", 24.155, 24.172, defaultEnabled = true),
    FORD_LINCOLN("Ford / Lincoln", 24.102, 24.119, defaultEnabled = true),
    HYUNDAI_KIA("Hyundai / Kia", 24.173, 24.193, defaultEnabled = true),
    CHRYSLER_JEEP_DODGE("Chrysler / Jeep / Dodge", 24.086, 24.101, defaultEnabled = false),
    TOYOTA_LEXUS("Toyota / Lexus", 24.209, 24.228, defaultEnabled = false),
    SUBARU("Subaru", 24.130, 24.147, defaultEnabled = false),
    VW_AUDI("VW / Audi", 24.060, 24.085, defaultEnabled = false),
    MERCEDES_BMW("Mercedes-Benz / BMW", 24.229, 24.250, defaultEnabled = false);

    val frequencyRange: ClosedFloatingPointRange<Double>
        get() = minGhz..maxGhz

    fun containsFrequency(frequencyGhz: Double): Boolean =
        frequencyGhz >= minGhz && frequencyGhz <= maxGhz

    fun formattedWindow(): String =
        String.format(java.util.Locale.US, "%.3f–%.3f GHz", minGhz, maxGhz)

    companion object {
        val DEFAULT_ENABLED: Set<BsmManufacturer> = entries.filter { it.defaultEnabled }.toSet()

        val FREQUENCY_WINDOWS: Map<BsmManufacturer, ClosedFloatingPointRange<Double>> =
            entries.associateWith { it.frequencyRange }
    }
}

enum class HighwayFollowZoomMode(
    val label: String,
    val shortLabel: String
) {
    WIDE("Wide (Lookahead)", "Wide"),
    TIGHT("Tight (Close-Up)", "Tight");

    fun next(): HighwayFollowZoomMode = when (this) {
        WIDE -> TIGHT
        TIGHT -> WIDE
    }

    companion object {
        fun fromStorageName(raw: String?): HighwayFollowZoomMode {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: TIGHT
        }
    }
}

enum class TwistyLevel(val apiParam: String, val label: String) {
    LOW("low", "Low"),
    NORMAL("normal", "Normal"),
    HIGH("high", "High");

    companion object {
        fun fromStorageName(raw: String?): TwistyLevel {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return NORMAL
            return entries.firstOrNull {
                it.name.equals(cleaned, ignoreCase = true) ||
                    it.apiParam.equals(cleaned, ignoreCase = true)
            } ?: NORMAL
        }
    }
}

enum class TwistyDetourCap(
    val maxPercentOver: Double,
    val maxExtraMinutes: Int,
    val label: String
) {
    TIGHT(0.25, 15, "Tight (+25%/+15m)"),
    BALANCED(0.45, 30, "Balanced (+45%/+30m)"),
    OPEN(0.75, 45, "Open (+75%/+45m)");

    companion object {
        fun fromStorageName(raw: String?): TwistyDetourCap {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return BALANCED
            return entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) } ?: BALANCED
        }
    }
}

const val MIN_MAP_TILE_CACHE_MAX_MB: Int = 250
const val MAX_MAP_TILE_CACHE_MAX_MB: Int = 750
const val STEP_MAP_TILE_CACHE_MAX_MB: Int = 50
const val DEFAULT_MAP_TILE_CACHE_MAX_MB: Int = 500

/**
 * Pure-JVM sanitizer clamping the offline/disk map tile cache cap to `250..750 MB`
 * snapped to `50 MB` steps.
 */
fun sanitizeMapTileCacheMaxMb(mb: Int): Int {
    val clamped = mb.coerceIn(MIN_MAP_TILE_CACHE_MAX_MB, MAX_MAP_TILE_CACHE_MAX_MB)
    val offset = clamped - MIN_MAP_TILE_CACHE_MAX_MB
    val steps = (offset + STEP_MAP_TILE_CACHE_MAX_MB / 2) / STEP_MAP_TILE_CACHE_MAX_MB
    return (MIN_MAP_TILE_CACHE_MAX_MB + steps * STEP_MAP_TILE_CACHE_MAX_MB)
        .coerceIn(MIN_MAP_TILE_CACHE_MAX_MB, MAX_MAP_TILE_CACHE_MAX_MB)
}

data class RadarHudSettings(
    val appThemeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val alertThresholdMiles: Float = 1.5f,
    val corridorWidthMeters: Float = 45.0f,
    val lookaheadMiles: Float = 5.0f,
    val sabrePollingIntervalSec: Int = 20,
    val ttsEnabled: Boolean = true,
    val audioDuckingEnabled: Boolean = true,
    val preferredR8Address: String = "",
    val mapStyleMode: MapStyleMode = MapStyleMode.AUTO,
    val mapViewTheme: MapViewTheme = MapViewTheme.AUTO_ADAPTIVE,
    val mapHeadingUp: Boolean = true,
    val autoAiR8ThreatSummary: Boolean = true,
    val autoLockoutsEnabled: Boolean = true,
    val autoLockoutPassCount: Int = 3,
    val defaultLockoutRadiusMeters: Int = 150,
    val defaultLockoutHeadingConeDeg: Int = 45,
    val ioKaGhostTailDurationSec: Int = 6,
    val hasMarkedSupportGiven: Boolean = false,
    val lowSpeedQuietMph: Int = 25,
    val quietBelowSpeedLimit: Boolean = false,
    val showHeatmapLayer: Boolean = true,
    val showSabreHeatmapLayer: Boolean = true,
    val showWeatherRadarLayer: Boolean = false,
    val showAircraftLayer: Boolean = false,
    val showTrafficLayer: Boolean = true,
    val showDrivingSessionPanel: Boolean = true,
    val silentLowLevelAlerts: Boolean = false,
    val silentXBandAlerts: Boolean = false,
    val xBandMinAlertBars: Int = DEFAULT_X_BAND_MIN_ALERT_BARS,
    val silentKBandAlerts: Boolean = false,
    val enabledPoiCategories: Set<PoiCategory> = emptySet(),
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val alertTonesEnabled: Boolean = true,
    val geigerTicksEnabled: Boolean = true,
    val bsmFilterEnabled: Boolean = true,
    val bsmSuppressionThreshold: Int = 3,
    val enabledBsmManufacturers: Set<BsmManufacturer> = BsmManufacturer.DEFAULT_ENABLED,
    val autoR8ModeEnabled: Boolean = false,
    val cityMaxMph: Int = 40,
    val highwayMinMph: Int = 55,
    val adaptivePollingEnabled: Boolean = true,
    val riskScoreEnabled: Boolean = true,
    val averageSpeedZonesEnabled: Boolean = true,
    val speedAutoZoomEnabled: Boolean = true,
    val highwayFollowZoomMode: HighwayFollowZoomMode = HighwayFollowZoomMode.TIGHT,
    val speedThresholdSuppressionEnabled: Boolean = true,
    val speedThresholdMarginPercent: Int = 3,
    val xKAutoMuteDelaySec: Int = 4,
    val kaMrcdOtherAutoMuteDelaySec: Int = 10,
    val heatmapWeakSignalThresholdTen: Int = 2,
    val showBreadcrumbs7Day: Boolean = true,
    val arrivalDebriefDurationSec: Int = 20,
    val tbtHighwayAdvanceMiles: Float = 1.5f,
    val tbtSurfaceAdvanceFeet: Int = 750,
    val showAltitudeInStatusPill: Boolean = false,
    val speedCameraAlertsEnabled: Boolean = true,
    val redLightCameraAlertsEnabled: Boolean = true,
    val cameraDownloadRadiusMi: Int = DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI,
    val cameraWeeklyWifiAutoRefreshEnabled: Boolean = true,
    val overpassEndpointUrl: String = "",
    val muteAllAlertsUnderSpeedLimit: Boolean = false,
    val machEHeadlightMode: MachEHeadlightMode = MachEHeadlightMode.SUNRISE_SUNSET,
    val headlightSolarOffsetMinutes: Int = 60,
    val clusterTelemetryMode: ClusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
    val lastValidGpsLat: Double? = null,
    val lastValidGpsLng: Double? = null,
    val vehicleAvatarModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
    val vehiclePaintColor: VehiclePaintColor = VehiclePaintColor.VAPOR_BLUE,
    val vehicleStripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
    val mustangBodyStyle: MustangBodyStyle = MustangBodyStyle.FASTBACK,
    val convertibleSoftTopColor: ConvertibleSoftTopColor = ConvertibleSoftTopColor.BLACK,
    val convertibleInteriorColor: ConvertibleInteriorColor = ConvertibleInteriorColor.BLACK,
    val convertibleRoofMode: ConvertibleRoofMode = ConvertibleRoofMode.AUTO_WEATHER,
    val convertibleMinTempF: Int = VehicleAvatarAppearance.DEFAULT_CONVERTIBLE_MIN_TEMP_F,
    val flexRoofFinish: FlexRoofFinish = FlexRoofFinish.BODY_COLOR_VISTA,
    val flexRoofRails: FlexRoofRails = FlexRoofRails.NONE,
    val lucidRoofStyle: LucidRoofStyle = LucidRoofStyle.GLASS_CANOPY,
    val lucidRoofArchTrim: LucidRoofArchTrim = LucidRoofArchTrim.PLATINUM_CHROME,
    val mysteryVehicleVariant: MysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE,
    val mysteryTestAnimationsEnabled: Boolean = false,
    val genericRoofStyle: GenericRoofStyle = GenericRoofStyle.SOLID,
    val sunroofPanelType: SunroofPanelType = SunroofPanelType.GLASS,
    val roofCargoBoxStyle: RoofCargoBoxStyle = RoofCargoBoxStyle.NONE,
    val headlightTemp: HeadlightTemp = HeadlightTemp.COOL_LED,
    val pickupCabStyle: PickupCabStyle = PickupCabStyle.CREW_CAB,
    val pickupBedLength: PickupBedLength = PickupBedLength.SHORT_BED,
    val specialModEnabled: Boolean = false,
    val riderHelmetColor: RiderHelmetColor = RiderHelmetColor.MATCHING_ACCENT,
    val customBodyColorHex: String? = null,
    val customStripeColorHex: String? = null,
    val paintFinish: PaintFinish = PaintFinish.METALLIC,
    val reactiveBrakeLightsEnabled: Boolean = VehicleAvatarAppearance.DEFAULT_REACTIVE_BRAKE_LIGHTS_ENABLED,
    val reactiveAlertHaloMode: ReactiveAlertHaloMode = ReactiveAlertHaloMode.OFF,
    val reactiveSlipstreamEnabled: Boolean = VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_ENABLED,
    val reactiveSlipstreamMinMph: Int = VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_MIN_MPH,
    val useMetricUnits: Boolean = false,
    val telemetrySlotMode: TelemetrySlotMode = TelemetrySlotMode.BOTH,
    val activeTelemetryGauge: ActiveTelemetryGauge = ActiveTelemetryGauge.G_FORCE,
    val telemetryTripMode: TelemetryTripMode = TelemetryTripMode.LIVE,
    val showTelemetryGaugeOnAuto: Boolean = true,
    val gForceCometTailSeconds: Float = TelemetryGaugeState.DEFAULT_COMET_TAIL_SECONDS,
    val gForceCalibrationLatOffset: Double = 0.0,
    val gForceCalibrationLongOffset: Double = 0.0,
    val minTripDistanceMiles: Float = DEFAULT_MIN_TRIP_DISTANCE_MILES,
    val minTripDurationMinutes: Int = DEFAULT_MIN_TRIP_DURATION_MINUTES,
    val diagnosticsUnlocked: Boolean = false,
    val cockpitUpcomingStepsCount: Int = DEFAULT_COCKPIT_UPCOMING_STEPS_COUNT,
    val highwayPreGateLookaheadMiles: Float = DEFAULT_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
    val cityPreGateLookaheadMiles: Float = DEFAULT_CITY_PRE_GATE_LOOKAHEAD_MILES,
    val highwayCompoundTurnGapMiles: Float = DEFAULT_HIGHWAY_COMPOUND_TURN_GAP_MILES,
    val cityCompoundTurnGapMiles: Float = DEFAULT_CITY_COMPOUND_TURN_GAP_MILES,
    val adapterType: AdapterType = AdapterType.AUTO,
    val lastPairedBleUuid: String = "",
    val unidenDetectorModel: UnidenDetectorModel = UnidenDetectorModel.R8,
    val volumeKeyQuickMuteEnabled: Boolean = false,
    val topHudFontScale: Float = TopHudFontScale.DEFAULT_SCALE,
    val phoneAlertCardSize: PhoneAlertCardSize = PhoneAlertCardSize.STANDARD,
    val playCompliantAaLayoutEnabled: Boolean = com.example.BuildConfig.IS_PLAY_STORE,
    val wazeAlertFilters: WazeAlertFilterConfig = WazeAlertFilterConfig(),
    val showRoadControlsEnabled: Boolean = false,
    /** Legacy passive learning toggle retained for DriverModeSilo JSON compatibility (unused after 11.20A). */
    val roadControlLearningEnabled: Boolean = false,
    val roadControlDownloadRadiusMi: Int = com.example.service.DEFAULT_ROAD_CONTROL_RADIUS_MI,
    val roadControlWeeklyWifiAutoRefreshEnabled: Boolean = true,
    val showWazeHeatmapEnabled: Boolean = false,
    val use24HourTime: Boolean = false,
    val garageMuteAllowKa: Boolean = true,
    val garageMuteAllowLaser: Boolean = true,
    val garageMuteAllowPop: Boolean = true,
    val garagePriorityExemptZoneIds: Set<String> = emptySet(),
    val twistyRouteEnabled: Boolean = false,
    val twistyWindingness: TwistyLevel = TwistyLevel.NORMAL,
    val twistyHilliness: TwistyLevel = TwistyLevel.NORMAL,
    val twistyMaxDetourCap: TwistyDetourCap = TwistyDetourCap.BALANCED,
    val mapTileCacheMaxMb: Int = DEFAULT_MAP_TILE_CACHE_MAX_MB,
    val thinNavEnabled: Boolean = false,
    val thinNavEtaDeadbandMinutes: Int = DEFAULT_THIN_NAV_ETA_DEADBAND_MINUTES
) {
    val clampedMapTileCacheMaxMb: Int
        get() = sanitizeMapTileCacheMaxMb(mapTileCacheMaxMb)

    val clampedThinNavEtaDeadbandMinutes: Int
        get() = sanitizeThinNavEtaDeadbandMinutes(thinNavEtaDeadbandMinutes)

    val clampedTopHudFontScale: Float
        get() = TopHudFontScale.snap(topHudFontScale)

    val clampedCameraDownloadRadiusMi: Int
        get() = normalizeCameraDownloadRadiusMi(cameraDownloadRadiusMi)

    val clampedRoadControlDownloadRadiusMi: Int
        get() = com.example.service.sanitizeRoadControlRadiusMi(roadControlDownloadRadiusMi)

    val clampedXBandMinAlertBars: Int
        get() = xBandMinAlertBars.coerceIn(
            MIN_X_BAND_MIN_ALERT_BARS,
            MAX_X_BAND_MIN_ALERT_BARS
        )

    val clampedCockpitUpcomingStepsCount: Int
        get() = cockpitUpcomingStepsCount.coerceIn(
            MIN_COCKPIT_UPCOMING_STEPS_COUNT,
            MAX_COCKPIT_UPCOMING_STEPS_COUNT
        )

    val clampedHighwayPreGateLookaheadMiles: Float
        get() = snapHighwayPreGateLookaheadMiles(highwayPreGateLookaheadMiles)

    val clampedCityPreGateLookaheadMiles: Float
        get() = snapCityPreGateLookaheadMiles(cityPreGateLookaheadMiles)

    val clampedHighwayCompoundTurnGapMiles: Float
        get() = snapHighwayCompoundTurnGapMiles(highwayCompoundTurnGapMiles)

    val clampedCityCompoundTurnGapMiles: Float
        get() = snapCityCompoundTurnGapMiles(cityCompoundTurnGapMiles)

    val effectiveVehicleStripeStyle: VehicleStripeStyle
        get() = if (vehicleAvatarModel.supportsStripes) vehicleStripeStyle else VehicleStripeStyle.NONE

    fun toVehicleAvatarAppearance(): VehicleAvatarAppearance {
        val activeProfile = runCatching { RadarAppState.activeVehicleProfile.value }.getOrNull()
        val matchesActiveProfile = activeProfile != null &&
            activeProfile.avatarModel == vehicleAvatarModel &&
            activeProfile.effectivePaintColor == vehiclePaintColor &&
            activeProfile.effectiveStripeStyle == effectiveVehicleStripeStyle
        val resolvedBodyHex = customBodyColorHex
            ?: if (matchesActiveProfile) activeProfile?.customBodyColorHex else null
        val resolvedStripeHex = customStripeColorHex
            ?: if (matchesActiveProfile) activeProfile?.customStripeColorHex else null
        val resolvedFinish = if (paintFinish != PaintFinish.GLOSS) {
            paintFinish
        } else if (matchesActiveProfile) {
            activeProfile?.paintFinish ?: PaintFinish.GLOSS
        } else {
            paintFinish
        }
        val resolvedBrakeLights = if (matchesActiveProfile) {
            activeProfile?.reactiveBrakeLightsEnabled ?: reactiveBrakeLightsEnabled
        } else {
            reactiveBrakeLightsEnabled
        }
        val resolvedHaloMode = if (matchesActiveProfile) {
            activeProfile?.reactiveAlertHaloMode ?: reactiveAlertHaloMode
        } else {
            reactiveAlertHaloMode
        }
        val resolvedSlipstreamEnabled = if (reactiveSlipstreamEnabled) {
            true
        } else if (matchesActiveProfile) {
            activeProfile?.reactiveSlipstreamEnabled ?: false
        } else {
            false
        }
        val resolvedSlipstreamMinMph = if (reactiveSlipstreamMinMph != VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_MIN_MPH) {
            reactiveSlipstreamMinMph
        } else if (matchesActiveProfile) {
            activeProfile?.reactiveSlipstreamMinMph ?: VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_MIN_MPH
        } else {
            reactiveSlipstreamMinMph
        }
        return VehicleAvatarAppearance(
            model = vehicleAvatarModel,
            paintColor = vehiclePaintColor,
            stripeStyle = vehicleStripeStyle,
            mustangBodyStyle = mustangBodyStyle,
            convertibleSoftTopColor = convertibleSoftTopColor,
            convertibleInteriorColor = convertibleInteriorColor,
            convertibleRoofMode = convertibleRoofMode,
            convertibleMinTempF = convertibleMinTempF,
            flexRoofFinish = flexRoofFinish,
            flexRoofRails = flexRoofRails,
            lucidRoofStyle = lucidRoofStyle,
            lucidRoofArchTrim = lucidRoofArchTrim,
            mysteryVehicleVariant = mysteryVehicleVariant,
            mysteryTestAnimationsEnabled = mysteryTestAnimationsEnabled,
            genericRoofStyle = genericRoofStyle,
            sunroofPanelType = sunroofPanelType,
            roofCargoBoxStyle = roofCargoBoxStyle,
            headlightTemp = headlightTemp,
            pickupCabStyle = pickupCabStyle,
            pickupBedLength = pickupBedLength,
            specialModEnabled = specialModEnabled,
            riderHelmetColor = riderHelmetColor,
            customBodyColorHex = resolvedBodyHex,
            customStripeColorHex = resolvedStripeHex,
            paintFinish = resolvedFinish,
            reactiveBrakeLightsEnabled = resolvedBrakeLights,
            reactiveAlertHaloMode = resolvedHaloMode,
            reactiveSlipstreamEnabled = resolvedSlipstreamEnabled,
            reactiveSlipstreamMinMph = resolvedSlipstreamMinMph
        ).normalized()
    }

    fun autoMuteDelaySecondsForBand(band: RadarBand): Int = when (band) {
        RadarBand.LASER -> 0
        RadarBand.X, RadarBand.K -> xKAutoMuteDelaySec.coerceIn(0, 20)
        RadarBand.KA, RadarBand.MRCD, RadarBand.GATSO, RadarBand.POP, RadarBand.UNKNOWN ->
            kaMrcdOtherAutoMuteDelaySec.coerceIn(0, 20)
    }

    companion object {
        const val DEFAULT_MIN_TRIP_DISTANCE_MILES: Float = 0.30f
        const val MIN_TRIP_DISTANCE_MILES: Float = 0.05f
        const val MAX_TRIP_DISTANCE_MILES: Float = 2.00f
        const val DEFAULT_MIN_TRIP_DURATION_MINUTES: Int = 3
        const val MIN_TRIP_DURATION_MINUTES: Int = 0
        const val MAX_TRIP_DURATION_MINUTES: Int = 15
        const val MIN_TRIP_AVERAGE_SPEED_MPH: Double = 3.0
        const val DEFAULT_COCKPIT_UPCOMING_STEPS_COUNT: Int = 3
        const val MIN_COCKPIT_UPCOMING_STEPS_COUNT: Int = 3
        const val MAX_COCKPIT_UPCOMING_STEPS_COUNT: Int = 4

        const val MIN_X_BAND_MIN_ALERT_BARS: Int = 2
        const val MAX_X_BAND_MIN_ALERT_BARS: Int = 8
        const val DEFAULT_X_BAND_MIN_ALERT_BARS: Int = 4

        const val DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI: Int = 25
        val ALLOWED_CAMERA_DOWNLOAD_RADII_MI: List<Int> = listOf(10, 15, 25)

        fun normalizeCameraDownloadRadiusMi(radiusMi: Int): Int = when (radiusMi) {
            10, 15, 25 -> radiusMi
            else -> when {
                radiusMi <= 0 -> DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI
                radiusMi <= 12 -> 10
                radiusMi <= 19 -> 15
                else -> 25
            }
        }

        const val DEFAULT_THIN_NAV_ETA_DEADBAND_MINUTES: Int = 3
        val ALLOWED_THIN_NAV_ETA_DEADBAND_MINUTES: List<Int> = listOf(2, 3, 5)

        fun sanitizeThinNavEtaDeadbandMinutes(minutes: Int): Int = when {
            minutes <= 2 -> 2
            minutes >= 5 -> 5
            else -> 3
        }

        /** JSON-safe sentinel for Turn Preview Timing "Always" mode (never uses Float.POSITIVE_INFINITY). */
        const val TURN_PREVIEW_ALWAYS: Float = -1f

        const val DEFAULT_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES: Float = TURN_PREVIEW_ALWAYS
        const val MIN_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES: Float = 1.5f
        const val MAX_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES: Float = 5.0f
        const val STEP_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES: Float = 0.5f
        const val SLIDER_ALWAYS_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES: Float =
            MAX_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES + STEP_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES

        const val DEFAULT_CITY_PRE_GATE_LOOKAHEAD_MILES: Float = TURN_PREVIEW_ALWAYS
        const val MIN_CITY_PRE_GATE_LOOKAHEAD_MILES: Float = 0.2f
        const val MAX_CITY_PRE_GATE_LOOKAHEAD_MILES: Float = 1.5f
        const val STEP_CITY_PRE_GATE_LOOKAHEAD_MILES: Float = 0.1f
        const val SLIDER_ALWAYS_CITY_PRE_GATE_LOOKAHEAD_MILES: Float =
            MAX_CITY_PRE_GATE_LOOKAHEAD_MILES + STEP_CITY_PRE_GATE_LOOKAHEAD_MILES

        const val DEFAULT_HIGHWAY_COMPOUND_TURN_GAP_MILES: Float = TURN_PREVIEW_ALWAYS
        const val MIN_HIGHWAY_COMPOUND_TURN_GAP_MILES: Float = 0.2f
        const val MAX_HIGHWAY_COMPOUND_TURN_GAP_MILES: Float = 1.5f
        const val STEP_HIGHWAY_COMPOUND_TURN_GAP_MILES: Float = 0.1f
        const val SLIDER_ALWAYS_HIGHWAY_COMPOUND_TURN_GAP_MILES: Float =
            MAX_HIGHWAY_COMPOUND_TURN_GAP_MILES + STEP_HIGHWAY_COMPOUND_TURN_GAP_MILES

        const val DEFAULT_CITY_COMPOUND_TURN_GAP_MILES: Float = TURN_PREVIEW_ALWAYS
        const val MIN_CITY_COMPOUND_TURN_GAP_MILES: Float = 0.05f
        const val MAX_CITY_COMPOUND_TURN_GAP_MILES: Float = 0.50f
        const val STEP_CITY_COMPOUND_TURN_GAP_MILES: Float = 0.05f
        const val SLIDER_ALWAYS_CITY_COMPOUND_TURN_GAP_MILES: Float =
            MAX_CITY_COMPOUND_TURN_GAP_MILES + STEP_CITY_COMPOUND_TURN_GAP_MILES

        fun isTurnPreviewAlways(raw: Float): Boolean = raw.isFinite() && raw <= -0.5f

        fun snapHighwayPreGateLookaheadMiles(raw: Float): Float {
            if (!raw.isFinite() || isTurnPreviewAlways(raw)) return TURN_PREVIEW_ALWAYS
            val clamped = raw.coerceIn(
                MIN_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
                MAX_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES
            )
            return ((kotlin.math.round(clamped * 2f) / 2f)).coerceIn(
                MIN_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
                MAX_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES
            )
        }

        fun snapCityPreGateLookaheadMiles(raw: Float): Float {
            if (!raw.isFinite() || isTurnPreviewAlways(raw)) return TURN_PREVIEW_ALWAYS
            val clamped = raw.coerceIn(
                MIN_CITY_PRE_GATE_LOOKAHEAD_MILES,
                MAX_CITY_PRE_GATE_LOOKAHEAD_MILES
            )
            return ((kotlin.math.round(clamped * 10f) / 10f)).coerceIn(
                MIN_CITY_PRE_GATE_LOOKAHEAD_MILES,
                MAX_CITY_PRE_GATE_LOOKAHEAD_MILES
            )
        }

        fun snapHighwayCompoundTurnGapMiles(raw: Float): Float {
            if (!raw.isFinite() || isTurnPreviewAlways(raw)) return TURN_PREVIEW_ALWAYS
            val clamped = raw.coerceIn(
                MIN_HIGHWAY_COMPOUND_TURN_GAP_MILES,
                MAX_HIGHWAY_COMPOUND_TURN_GAP_MILES
            )
            return ((kotlin.math.round(clamped * 10f) / 10f)).coerceIn(
                MIN_HIGHWAY_COMPOUND_TURN_GAP_MILES,
                MAX_HIGHWAY_COMPOUND_TURN_GAP_MILES
            )
        }

        fun snapCityCompoundTurnGapMiles(raw: Float): Float {
            if (!raw.isFinite() || isTurnPreviewAlways(raw)) return TURN_PREVIEW_ALWAYS
            val clamped = raw.coerceIn(
                MIN_CITY_COMPOUND_TURN_GAP_MILES,
                MAX_CITY_COMPOUND_TURN_GAP_MILES
            )
            return ((kotlin.math.round(clamped * 20f) / 20f)).coerceIn(
                MIN_CITY_COMPOUND_TURN_GAP_MILES,
                MAX_CITY_COMPOUND_TURN_GAP_MILES
            )
        }

        fun toHighwayPreGateSliderPosition(stored: Float): Float {
            val snapped = snapHighwayPreGateLookaheadMiles(stored)
            return if (isTurnPreviewAlways(snapped)) SLIDER_ALWAYS_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES else snapped
        }

        fun fromHighwayPreGateSliderPosition(sliderPosition: Float): Float {
            if (!sliderPosition.isFinite() || isTurnPreviewAlways(sliderPosition)) return TURN_PREVIEW_ALWAYS
            if (sliderPosition >= MAX_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES + (STEP_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES / 2f)) {
                return TURN_PREVIEW_ALWAYS
            }
            return snapHighwayPreGateLookaheadMiles(sliderPosition)
        }

        fun toCityPreGateSliderPosition(stored: Float): Float {
            val snapped = snapCityPreGateLookaheadMiles(stored)
            return if (isTurnPreviewAlways(snapped)) SLIDER_ALWAYS_CITY_PRE_GATE_LOOKAHEAD_MILES else snapped
        }

        fun fromCityPreGateSliderPosition(sliderPosition: Float): Float {
            if (!sliderPosition.isFinite() || isTurnPreviewAlways(sliderPosition)) return TURN_PREVIEW_ALWAYS
            if (sliderPosition >= MAX_CITY_PRE_GATE_LOOKAHEAD_MILES + (STEP_CITY_PRE_GATE_LOOKAHEAD_MILES / 2f)) {
                return TURN_PREVIEW_ALWAYS
            }
            return snapCityPreGateLookaheadMiles(sliderPosition)
        }

        fun toHighwayCompoundGapSliderPosition(stored: Float): Float {
            val snapped = snapHighwayCompoundTurnGapMiles(stored)
            return if (isTurnPreviewAlways(snapped)) SLIDER_ALWAYS_HIGHWAY_COMPOUND_TURN_GAP_MILES else snapped
        }

        fun fromHighwayCompoundGapSliderPosition(sliderPosition: Float): Float {
            if (!sliderPosition.isFinite() || isTurnPreviewAlways(sliderPosition)) return TURN_PREVIEW_ALWAYS
            if (sliderPosition >= MAX_HIGHWAY_COMPOUND_TURN_GAP_MILES + (STEP_HIGHWAY_COMPOUND_TURN_GAP_MILES / 2f)) {
                return TURN_PREVIEW_ALWAYS
            }
            return snapHighwayCompoundTurnGapMiles(sliderPosition)
        }

        fun toCityCompoundGapSliderPosition(stored: Float): Float {
            val snapped = snapCityCompoundTurnGapMiles(stored)
            return if (isTurnPreviewAlways(snapped)) SLIDER_ALWAYS_CITY_COMPOUND_TURN_GAP_MILES else snapped
        }

        fun fromCityCompoundGapSliderPosition(sliderPosition: Float): Float {
            if (!sliderPosition.isFinite() || isTurnPreviewAlways(sliderPosition)) return TURN_PREVIEW_ALWAYS
            if (sliderPosition >= MAX_CITY_COMPOUND_TURN_GAP_MILES + (STEP_CITY_COMPOUND_TURN_GAP_MILES / 2f)) {
                return TURN_PREVIEW_ALWAYS
            }
            return snapCityCompoundTurnGapMiles(sliderPosition)
        }
    }
}

/**
 * Discrete Android Auto top-box font scale presets persisted outside [DriverModeSilo]
 * so switching between Standard and Enthusiast modes never resets the driver's choice.
 */
enum class TopHudFontScale(
    val scale: Float,
    val label: String,
    val badge: String
) {
    STANDARD(scale = 1.0f, label = "Standard", badge = "1.0x"),
    LARGE(scale = 1.15f, label = "Large", badge = "1.15x"),
    XL(scale = 1.30f, label = "XL", badge = "1.30x");

    companion object {
        const val DEFAULT_SCALE: Float = 1.0f

        fun fromScale(raw: Float): TopHudFontScale {
            if (!raw.isFinite()) return STANDARD
            return when {
                raw >= 1.225f -> XL
                raw >= 1.075f -> LARGE
                else -> STANDARD
            }
        }

        fun snap(raw: Float): Float = fromScale(raw).scale
    }
}

/**
 * Global phone Cockpit active-alert card size presets persisted outside [DriverModeSilo]
 * so switching between Standard and Enthusiast modes or Garage vehicles never resets
 * the driver's selected alert card scale.
 */
enum class PhoneAlertCardSize(
    val storageKey: String,
    val displayLabel: String
) {
    STANDARD(storageKey = "standard", displayLabel = "Standard"),
    LARGE(storageKey = "large", displayLabel = "Large"),
    XL(storageKey = "xl", displayLabel = "XL");

    companion object {
        fun fromStorageKey(raw: String?): PhoneAlertCardSize {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return STANDARD
            return entries.firstOrNull {
                it.storageKey.equals(cleaned, ignoreCase = true) ||
                    it.name.equals(cleaned, ignoreCase = true)
            } ?: STANDARD
        }
    }
}

enum class VehicleAvatarModel(
    val displayName: String,
    val shortName: String,
    val supportsStripes: Boolean,
    val showInPrimarySelector: Boolean = true,
    val isGenericArchetype: Boolean = false
) {
    // 5 Featured Models
    MACH_E("Ford Mustang Mach-E", "Mach-E", supportsStripes = true),
    MUSTANG("Ford Mustang", "Mustang", supportsStripes = true),
    FLEX("Ford Flex", "Ford Flex", supportsStripes = false),
    BMW_E93("BMW E93", "BMW E93", supportsStripes = false),
    LUCID_AIR("Lucid Air", "Lucid Air", supportsStripes = false),

    // 10 Generic Archetypes (Garage 2.0)
    STATION_WAGON("Station Wagon", "Station Wagon", supportsStripes = true, isGenericArchetype = true),
    SEDAN("Sedan", "Sedan", supportsStripes = true, isGenericArchetype = true),
    HOT_HATCH("Hot Hatch", "Hot Hatch", supportsStripes = true, isGenericArchetype = true),
    SPORTS_COUPE("Sports Coupe / Supercar", "Sports Coupe / Supercar", supportsStripes = true, isGenericArchetype = true),
    MUSCLE_CAR("Muscle Car", "Muscle Car", supportsStripes = true, isGenericArchetype = true),
    CONVERTIBLE("Convertible / Roadster", "Convertible / Roadster", supportsStripes = true, isGenericArchetype = true),
    CROSSOVER_CUV("Crossover / EV Fastback", "Crossover / EV Fastback", supportsStripes = false, isGenericArchetype = true),
    SUV_4X4("SUV / 4x4", "SUV / 4x4", supportsStripes = false, isGenericArchetype = true),
    PICKUP_TRUCK("Pickup Truck", "Pickup Truck", supportsStripes = true, isGenericArchetype = true),
    MOTORCYCLE("Motorcycle", "Motorcycle", supportsStripes = true, isGenericArchetype = true),

    // Mystery (?) 5-Pack Slot
    MYSTERY("Mystery (?)", "?", supportsStripes = false),

    // Kept for backward compatibility with existing stored profiles and legacy unit tests
    EXPLORER("Ford Explorer", "Explorer", supportsStripes = false, showInPrimarySelector = false),
    BRONCO("Ford Bronco", "Bronco", supportsStripes = false, showInPrimarySelector = false);

    val isFeaturedModel: Boolean
        get() = this == MACH_E ||
            this == MUSTANG ||
            this == FLEX ||
            this == BMW_E93 ||
            this == LUCID_AIR

    /**
     * Allowed [GenericRoofStyle] options for this generic archetype (empty for Convertibles,
     * Motorcycles, Featured Models, and Mystery).
     * Note: Muscle Car and Pickup Truck support Solid, Gloss Black, and Sunroof (no Panoramic Glass).
     */
    val supportedGenericRoofStyles: List<GenericRoofStyle>
        get() = when (this) {
            STATION_WAGON,
            SEDAN,
            HOT_HATCH,
            SPORTS_COUPE,
            CROSSOVER_CUV,
            SUV_4X4 -> GenericRoofStyle.entries
            MUSCLE_CAR,
            PICKUP_TRUCK -> listOf(
                GenericRoofStyle.SOLID,
                GenericRoofStyle.GLOSS_BLACK,
                GenericRoofStyle.SUNROOF
            )
            else -> emptyList()
        }

    val supportsGenericRoofSelector: Boolean
        get() = supportedGenericRoofStyles.isNotEmpty()

    val supportsGenericRoofRails: Boolean
        get() = this == STATION_WAGON ||
            this == HOT_HATCH ||
            this == CROSSOVER_CUV ||
            this == SUV_4X4 ||
            this == PICKUP_TRUCK

    val supportsRoofCargoBox: Boolean
        get() = this == STATION_WAGON ||
            this == CROSSOVER_CUV ||
            this == SUV_4X4

    val supportsPickupCabAndBed: Boolean
        get() = this == PICKUP_TRUCK

    val supportsRiderHelmetColor: Boolean
        get() = this == MOTORCYCLE

    /**
     * Context-specific Special Mod toggle label for archetypes that support a physical body mod,
     * or `null` when the archetype has no Special Mod control.
     */
    val specialModLabel: String?
        get() = when (this) {
            HOT_HATCH -> "Rear Hatch Spoiler"
            SPORTS_COUPE -> "Rear Wing"
            MUSCLE_CAR -> "Hood Scoop"
            SUV_4X4 -> "Roof Rack & Rear Spare"
            PICKUP_TRUCK -> "Tonneau Cover"
            else -> null
        }

    val supportsSpecialMod: Boolean
        get() = specialModLabel != null

    companion object {
        /** Legacy and Step 9.6.1 source-level aliases mapped seamlessly to the 10 generic archetypes. */
        val GENERIC_SEDAN: VehicleAvatarModel get() = SEDAN
        val GENERIC_SUV: VehicleAvatarModel get() = SUV_4X4
        val GENERIC_PICKUP: VehicleAvatarModel get() = PICKUP_TRUCK
        val COUPE_SPORTS: VehicleAvatarModel get() = SPORTS_COUPE
        val HATCHBACK: VehicleAvatarModel get() = HOT_HATCH
        val MINIVAN_VAN: VehicleAvatarModel get() = MUSCLE_CAR
        val CROSSOVER_FASTBACK: VehicleAvatarModel get() = CROSSOVER_CUV
        val CONVERTIBLE_ROADSTER: VehicleAvatarModel get() = CONVERTIBLE

        val featuredModels: List<VehicleAvatarModel>
            get() = listOf(MACH_E, MUSTANG, FLEX, BMW_E93, LUCID_AIR)

        val genericArchetypeEntries: List<VehicleAvatarModel>
            get() = listOf(
                STATION_WAGON,
                SEDAN,
                HOT_HATCH,
                SPORTS_COUPE,
                MUSCLE_CAR,
                CONVERTIBLE,
                CROSSOVER_CUV,
                SUV_4X4,
                PICKUP_TRUCK,
                MOTORCYCLE
            )

        val primarySelectorEntries: List<VehicleAvatarModel>
            get() = entries.filter { it.showInPrimarySelector }

        /**
         * Seamless legacy enum migration:
         * Maps previously saved `"GENERIC_SEDAN"` / `"Generic Sedan"`,
         * `"GENERIC_SUV"` / `"Generic SUV"`, and
         * `"GENERIC_PICKUP"` / `"GENERIC_PICKUP_TRUCK"` / `"Generic Pickup Truck"`
         * directly to [SEDAN], [SUV_4X4], and [PICKUP_TRUCK] so existing Garage
         * and Guest profiles never reset or lose saved paint colors.
         */
        fun fromStorageName(raw: String?): VehicleAvatarModel {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return MACH_E
            when (clean.uppercase(java.util.Locale.US)) {
                "GENERIC_SEDAN", "GENERIC SEDAN", "SEDAN" -> return SEDAN
                "GENERIC_SUV", "GENERIC SUV", "SUV_4X4", "SUV / 4X4", "SUV" -> return SUV_4X4
                "GENERIC_PICKUP", "GENERIC_PICKUP_TRUCK", "GENERIC PICKUP TRUCK", "GENERIC PICKUP", "PICKUP_TRUCK", "PICKUP TRUCK" -> return PICKUP_TRUCK
                "SPORTS_COUPE", "COUPE_SPORTS", "SPORTS COUPE / SUPERCAR", "SPORTS COUPE", "COUPE / SPORTS", "SUPERCAR", "COUPE" -> return SPORTS_COUPE
                "MUSCLE_CAR", "MUSCLE CAR", "MINIVAN_VAN", "MINIVAN / VAN" -> return MUSCLE_CAR
                "CONVERTIBLE", "CONVERTIBLE_ROADSTER", "CONVERTIBLE / ROADSTER", "ROADSTER", "GENERIC_CONVERTIBLE", "GENERIC CONVERTIBLE" -> return CONVERTIBLE
                "HOT_HATCH", "HOT HATCH", "HATCHBACK", "GENERIC_HATCHBACK", "GENERIC HATCHBACK" -> return HOT_HATCH
                "STATION_WAGON", "STATION WAGON", "WAGON" -> return STATION_WAGON
                "CROSSOVER_CUV", "CROSSOVER_FASTBACK", "CROSSOVER / EV FASTBACK", "CROSSOVER / CUV", "CROSSOVER", "CUV", "EV FASTBACK" -> return CROSSOVER_CUV
                "MOTORCYCLE", "GENERIC_MOTORCYCLE" -> return MOTORCYCLE
            }
            return entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.displayName.equals(clean, ignoreCase = true) ||
                    it.shortName.equals(clean, ignoreCase = true)
            } ?: MACH_E
        }
    }
}

enum class VehiclePaintColor(
    val displayName: String,
    val baseArgb: Int,
    val highlightArgb: Int,
    val midtoneArgb: Int,
    val shadowArgb: Int,
    val isLightPaint: Boolean = false
) {
    VELOCITY_BLUE(
        displayName = "Velocity Blue",
        baseArgb = 0xFF12387C.toInt(),
        highlightArgb = 0xFF2162C4.toInt(),
        midtoneArgb = 0xFF15428E.toInt(),
        shadowArgb = 0xFF08193A.toInt()
    ),
    OXFORD_WHITE(
        displayName = "Oxford White",
        baseArgb = 0xFFE8EEF5.toInt(),
        highlightArgb = 0xFFFFFFFF.toInt(),
        midtoneArgb = 0xFFD6E0EC.toInt(),
        shadowArgb = 0xFF94A3B8.toInt(),
        isLightPaint = true
    ),
    SHADOW_BLACK(
        displayName = "Shadow Black",
        baseArgb = 0xFF181C24.toInt(),
        highlightArgb = 0xFF3A4252.toInt(),
        midtoneArgb = 0xFF212733.toInt(),
        shadowArgb = 0xFF090B0F.toInt()
    ),
    RAPID_RED(
        displayName = "Rapid Red",
        baseArgb = 0xFFB91C1C.toInt(),
        highlightArgb = 0xFFEF4444.toInt(),
        midtoneArgb = 0xFFDC2626.toInt(),
        shadowArgb = 0xFF5C0A0A.toInt()
    ),
    ICONIC_SILVER(
        displayName = "Iconic Silver",
        baseArgb = 0xFFB8C2CE.toInt(),
        highlightArgb = 0xFFE2E8F0.toInt(),
        midtoneArgb = 0xFFC7D0DB.toInt(),
        shadowArgb = 0xFF64748B.toInt(),
        isLightPaint = true
    ),
    CARBONIZED_GRAY(
        displayName = "Carbonized Gray",
        baseArgb = 0xFF475569.toInt(),
        highlightArgb = 0xFF7B8A9F.toInt(),
        midtoneArgb = 0xFF56657A.toInt(),
        shadowArgb = 0xFF1E293B.toInt()
    ),
    ERUPTION_GREEN(
        displayName = "Eruption Green",
        baseArgb = 0xFF166534.toInt(),
        highlightArgb = 0xFF22A052.toInt(),
        midtoneArgb = 0xFF1B7D40.toInt(),
        shadowArgb = 0xFF0A3319.toInt()
    ),
    CYBER_ORANGE(
        displayName = "Cyber Orange",
        baseArgb = 0xFFEA580C.toInt(),
        highlightArgb = 0xFFFB923C.toInt(),
        midtoneArgb = 0xFFF97316.toInt(),
        shadowArgb = 0xFF7C2D12.toInt()
    ),
    GRABBER_YELLOW(
        displayName = "Yellow",
        baseArgb = 0xFFEAB308.toInt(),
        highlightArgb = 0xFFFDE047.toInt(),
        midtoneArgb = 0xFFFACC15.toInt(),
        shadowArgb = 0xFF854D0E.toInt(),
        isLightPaint = true
    ),
    GRABBER_BLUE(
        displayName = "Grabber Blue",
        baseArgb = 0xFF0284C7.toInt(),
        highlightArgb = 0xFF38BDF8.toInt(),
        midtoneArgb = 0xFF0EA5E9.toInt(),
        shadowArgb = 0xFF075985.toInt()
    ),
    VAPOR_BLUE(
        displayName = "Vapor Blue",
        baseArgb = 0xFF5D768E.toInt(),
        highlightArgb = 0xFF8FAAC2.toInt(),
        midtoneArgb = 0xFF6F89A2.toInt(),
        shadowArgb = 0xFF2D3E50.toInt()
    ),
    CUSTOM(
        displayName = "Custom Paint",
        baseArgb = 0xFF2563EB.toInt(),
        highlightArgb = 0xFF60A5FA.toInt(),
        midtoneArgb = 0xFF3B82F6.toInt(),
        shadowArgb = 0xFF1E3A8A.toInt()
    );

    companion object {
        val factoryEntries: List<VehiclePaintColor>
            get() = entries.filter { it != CUSTOM }

        fun fromStorageName(raw: String?): VehiclePaintColor =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: VELOCITY_BLUE
    }
}

enum class VehicleStripeStyle(
    val displayName: String,
    val shortLabel: String,
    val stripeArgb: Int?
) {
    NONE("No Stripes", "None", null),
    GOLD("Gold Stripes", "Gold", 0xFFEAB308.toInt()),
    BLUE("Blue Stripes", "Blue", 0xFF1D4ED8.toInt()),
    WHITE("White Stripes", "White", 0xFFF8FAFC.toInt()),
    BLACK("Black Stripes", "Black", 0xFF0F172A.toInt()),
    RED("Red Stripes", "Red", 0xFFDC2626.toInt()),
    SILVER("Silver Stripes", "Silver", 0xFFCBD5E1.toInt()),
    CUSTOM("Custom Stripes", "Custom", 0xFF38BDF8.toInt());

    companion object {
        val standardSwatches: List<VehicleStripeStyle> = listOf(
            NONE,
            GOLD,
            BLUE,
            WHITE,
            BLACK,
            RED,
            SILVER
        )

        fun fromStorageName(raw: String?): VehicleStripeStyle =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: NONE

        fun normalizeForModel(
            model: VehicleAvatarModel,
            stripe: VehicleStripeStyle
        ): VehicleStripeStyle = if (model.supportsStripes) stripe else NONE
    }
}

data class DeadReckoningState(
    val isActive: Boolean = false,
    val isReconciling: Boolean = false,
    val isRouteSnapped: Boolean = false,
    val elapsedMs: Long = 0L,
    val imputedDistanceMeters: Double = 0.0,
    val speedMps: Double = 0.0,
    val speedSource: String = "",
    val isCapped: Boolean = false,
    val isHoldingGracePeriod: Boolean = false,
    val isImuStopped: Boolean = false
)

enum class RiskTier(val label: String, val badgeColorArgb: Int) {
    LOW("LOW RISK", 0xFF00E676.toInt()),
    MODERATE("MODERATE", 0xFFFFC400.toInt()),
    HIGH("HIGH RISK", 0xFFFF6D00.toInt()),
    CRITICAL("CRITICAL", 0xFFFF1744.toInt())
}

data class EnforcementRiskState(
    val score: Int = 0,
    val tier: RiskTier = RiskTier.LOW,
    val factors: List<String> = emptyList(),
    val heatmapPoints: Int = 0,
    val sabrePoints: Int = 0,
    val radarPoints: Int = 0,
    val aircraftPoints: Int = 0,
    val correlatedThreatBoost: Int = 0,
    val updatedAtMs: Long = 0L
)

data class ThreatRouteSegment(
    val points: List<LatLngPoint>,
    val riskTier: RiskTier,
    val reason: String? = null
)

enum class UnidenSensitivityMode(
    val displayName: String,
    val shortCode: String,
    val asciiCommand: String,
    val binaryCode: Byte
) {
    CITY("City", "CITY", "CITY\r\n", 0x01),
    AUTO("Auto", "AUTO", "AUTO\r\n", 0x02),
    HIGHWAY("Highway", "HWY", "HWY\r\n", 0x03),
    ADVANCED("Advanced", "ADV", "ADV\r\n", 0x04)
}

data class UnidenAutomationState(
    val activeMode: UnidenSensitivityMode = UnidenSensitivityMode.AUTO,
    val autoModeEnabled: Boolean = false,
    val lastModeSwitchMs: Long = 0L,
    val bsmFilteredCount: Int = 0,
    val lastBsmReason: String? = null
)

data class AverageSpeedZoneState(
    val zoneId: String = "",
    val roadName: String = "",
    val speedLimitMph: Int = 55,
    val totalDistanceMiles: Double = 0.0,
    val distanceRemainingMiles: Double = 0.0,
    val currentAverageMph: Double = 0.0,
    val recommendedExitSpeedMph: Double? = null,
    val isOverLimit: Boolean = false,
    val active: Boolean = false,
    val isSimulated: Boolean = false
)

enum class PollingTier(val label: String) {
    STATIONARY_PAUSED("Stationary (Paused)"),
    CONGESTED("Slow / Congested"),
    SUBURBAN("Suburban / Arterial"),
    HIGHWAY("Highway")
}

data class PollingModeState(
    val tier: PollingTier = PollingTier.SUBURBAN,
    val sabreIntervalSec: Int = 75,
    val aircraftIntervalSec: Int = 45,
    val speedLimitIntervalSec: Int = 12,
    val trafficIntervalSec: Int = 90,
    val estimatedCallsSaved: Int = 0,
    val isSabrePaused: Boolean = false,
    val lastTransitionReason: String = ""
)

/**
 * Evaluates whether an incoming radar hit or SABRE road alert should be presented
 * visually in silent mode (no voice announcement or audio beep).
 *
 * High-priority enforcement threats (Laser, Instant-On jumps, Ka/MRCD/POP >= 3 bars,
 * Police, Speed Traps, Crashes, and Traffic Cameras) are NEVER silenced by low-level rules.
 */
object LowLevelAlertPolicy {
    const val LOW_SIGNAL_MAX_BARS: Int = 2

    private val NON_POLICE_LOW_LEVEL_SABRE_TYPES = setOf(
        SabreAlertType.HAZARD,
        SabreAlertType.CONSTRUCTION,
        SabreAlertType.WEATHER,
        SabreAlertType.OTHER
    )

    fun silentReasonForRadar(
        alert: UnidenAlert,
        settings: RadarHudSettings,
        isInstantOn: Boolean = false
    ): String? {
        if (alert.band == RadarBand.LASER || isInstantOn) return null
        if (settings.silentXBandAlerts && alert.band == RadarBand.X) {
            return "Silent X-Band"
        }
        if (settings.silentKBandAlerts && alert.band == RadarBand.K) {
            return "Silent K-Band"
        }
        if (settings.silentLowLevelAlerts && alert.signalBars <= LOW_SIGNAL_MAX_BARS) {
            return "Silent Low Signal"
        }
        return null
    }

    fun isSilentRadarAlert(
        alert: UnidenAlert,
        settings: RadarHudSettings,
        isInstantOn: Boolean = false
    ): Boolean = silentReasonForRadar(alert, settings, isInstantOn) != null

    private val TRAFFIC_JAM_KEYWORDS = listOf(
        "jam",
        "heavy traffic",
        "standstill",
        "traffic slow",
        "congestion",
        "stop and go",
        "stop-and-go"
    )

    /**
     * Identifies Waze "Jam / Heavy Traffic" alerts so they remain strictly visual-only
     * ("Silent Hazard") and never trigger repetitive TTS announcements or audio chimes
     * during stop-and-go highway driving.
     */
    fun isTrafficJamAlert(alert: RoadAlert): Boolean {
        if (alert.type == SabreAlertType.POLICE ||
            alert.type == SabreAlertType.SPEED_TRAP ||
            alert.type == SabreAlertType.CAMERA ||
            alert.type == SabreAlertType.ACCIDENT
        ) {
            return false
        }
        val combined = "${alert.label} ${alert.description} ${alert.id}".lowercase(java.util.Locale.US)
        return TRAFFIC_JAM_KEYWORDS.any { keyword -> combined.contains(keyword) }
    }

    fun silentReasonForSabre(
        alert: RoadAlert,
        settings: RadarHudSettings
    ): String? {
        if (isTrafficJamAlert(alert)) {
            return "Silent Hazard"
        }
        if (!settings.silentLowLevelAlerts) return null
        return if (alert.type in NON_POLICE_LOW_LEVEL_SABRE_TYPES) {
            "Silent Hazard"
        } else {
            null
        }
    }

    fun isSilentSabreAlert(
        alert: RoadAlert,
        settings: RadarHudSettings
    ): Boolean = silentReasonForSabre(alert, settings) != null
}

data class PairedBtDevice(
    val name: String,
    val address: String,
    val likelyUnidenR8: Boolean,
    val majorDeviceClass: Int = 0,
    val isWearable: Boolean = false
)

data class ScannedBleDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val likelyUnidenR8: Boolean,
    val isBonded: Boolean,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class TelemetryStats(
    val packetsReceived: Long = 0L,
    val alertsParsed: Long = 0L,
    val lastPacketMs: Long? = null,
    val rssiDbm: Int? = null,
    val lastSessionAlertsParsed: Long = 0L,
    val lastSessionPacketsReceived: Long = 0L
) {
    val effectiveSessionAlertsParsed: Long
        get() = if (alertsParsed > 0L) alertsParsed else lastSessionAlertsParsed

    val effectiveSessionPacketsReceived: Long
        get() = if (packetsReceived > 0L) packetsReceived else lastSessionPacketsReceived
}

enum class TripEncounterKind {
    RADAR_HIT,
    REPORTED_TRAP,
    HAZARD
}

data class TripEncounterPin(
    val id: String,
    val kind: TripEncounterKind,
    val lat: Double,
    val lng: Double,
    val label: String
)

data class ActiveTripTelemetry(
    val isActive: Boolean = false,
    val startedAtMs: Long = 0L,
    val distanceMeters: Double = 0.0,
    val averageSpeedMph: Double = 0.0,
    val maxSpeedMph: Double = 0.0,
    val radarAlertsCount: Int = 0,
    val hazardAlertsCount: Int = 0,
    val speedTrapsCount: Int = 0,
    val destinationName: String? = null,
    val radarBandCounts: Map<RadarBand, Int> = emptyMap(),
    val completedRoutePoints: List<LatLngPoint> = emptyList(),
    val encounterPins: List<TripEncounterPin> = emptyList()
) {
    val distanceMiles: Double get() = distanceMeters / 1609.344
    val totalAlerts: Int get() = radarAlertsCount + hazardAlertsCount
    val alertedSpeedTrapsEncountered: Int get() = speedTrapsCount + radarAlertsCount
    val kaBandCount: Int get() = radarBandCounts[RadarBand.KA] ?: 0
    val kBandCount: Int get() = radarBandCounts[RadarBand.K] ?: 0
    val laserBandCount: Int get() = radarBandCounts[RadarBand.LASER] ?: 0
    val xBandCount: Int get() = radarBandCounts[RadarBand.X] ?: 0
    val mrcdPopCount: Int get() = (radarBandCounts[RadarBand.MRCD] ?: 0) + (radarBandCounts[RadarBand.POP] ?: 0)

    fun elapsedMs(nowMs: Long = System.currentTimeMillis()): Long {
        return if (isActive && startedAtMs > 0L) (nowMs - startedAtMs).coerceAtLeast(0L) else 0L
    }
}

data class TripSummary(
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val distanceMiles: Double,
    val averageSpeedMph: Double,
    val maxSpeedMph: Double,
    val radarAlertsCount: Int,
    val hazardAlertsCount: Int,
    val speedTrapsCount: Int = 0,
    val destinationName: String? = null,
    val completedRoutePoints: List<LatLngPoint> = emptyList(),
    val encounterPins: List<TripEncounterPin> = emptyList(),
    val originPoint: LatLngPoint? = null,
    val destinationPoint: LatLngPoint? = null,
    val vehicleId: String? = null,
    val vehicleName: String? = null,
    val radarBandCounts: Map<RadarBand, Int> = emptyMap(),
    val peakCombinedG: Double? = null,
    val peakLateralG: Double? = null,
    val peakAccelG: Double? = null,
    val peakBrakeG: Double? = null,
    val elevationGainMeters: Double? = null,
    val elevationLossMeters: Double? = null,
    val isPinned: Boolean = false,
    val evBatteryUsedPercent: Int? = null
) {
    val totalAlerts: Int get() = radarAlertsCount + hazardAlertsCount
    val alertedSpeedTrapsEncountered: Int get() = speedTrapsCount + radarAlertsCount
    val durationSeconds: Long get() = ((endedAtMs - startedAtMs).coerceAtLeast(0L) / 1_000L)
    val durationMinutes: Int get() = ((endedAtMs - startedAtMs).coerceAtLeast(0L) / 60_000L).toInt()
    val displayVehicleName: String
        get() = vehicleName?.trim()?.takeIf { it.isNotEmpty() } ?: PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME
    val hasGForceStats: Boolean
        get() = listOf(peakCombinedG, peakLateralG, peakAccelG, peakBrakeG)
            .any { it != null && it.isFinite() && it > 0.005 }
    val hasElevationStats: Boolean
        get() = (elevationGainMeters != null && elevationGainMeters.isFinite()) ||
            (elevationLossMeters != null && elevationLossMeters.isFinite())
    val hasTelemetryStats: Boolean
        get() = hasGForceStats || hasElevationStats

    fun formatDurationCompact(): String {
        val totalSec = durationSeconds
        if (totalSec < 60L) return "< 1m"
        val totalMin = (totalSec / 60L).toInt()
        val hours = totalMin / 60
        val remMin = totalMin % 60
        return when {
            hours > 0 && remMin > 0 -> "${hours}h ${remMin}m"
            hours > 0 -> "${hours}h"
            else -> "${totalMin}m"
        }
    }
}

data class ActivityLogEntry(
    val id: Long = System.nanoTime(),
    val timestampMs: Long = System.currentTimeMillis(),
    val tag: String,
    val message: String,
    val isWarning: Boolean = false
)

data class R8TelemetryRecord(
    val alert: UnidenAlert,
    val speedMph: Double,
    val recordedAtMs: Long = alert.timestampMs
)

data class R8ThreatSummary(
    val threatLevel: String,
    val headline: String,
    val spokenSummary: String,
    val recommendation: String,
    val alertsAnalyzed: Int,
    val generatedAtMs: Long = System.currentTimeMillis()
)

sealed interface ThreatSummaryStatus {
    data object Idle : ThreatSummaryStatus
    data class Analyzing(val alertsCount: Int) : ThreatSummaryStatus
    data class Ready(val summary: R8ThreatSummary) : ThreatSummaryStatus
    data class Error(val message: String) : ThreatSummaryStatus
}

enum class AlertClassTag(val label: String, val isThreat: Boolean) {
    LEO_KA_STALKER_347("LEO Ka 34.7 (Stalker)", true),
    LEO_KA_KUSTOM_355("LEO Ka 35.5 (Kustom)", true),
    LEO_KA_MPH_338("LEO Ka 33.8 (MPH)", true),
    INSTANT_ON_TRAP("Instant-On Trap", true),
    STATIONARY_SPEED_TRAP("Stationary Speed Trap", true),
    HIGH_RISK_CORRIDOR("High-Risk Corridor", true),
    LASER_SCATTER_ZONE("Laser Enforcement / Scatter", true),
    BSM_FALSE_POSITIVE("BSM False Alert", false),
    FIXED_DOOR_OPENER("Fixed Door Opener", false),
    SPEED_SIGN_K("Radar Speed Sign", false),
    UNCLASSIFIED("Unclassified Hit", false)
}

enum class HeatmapFilterMode(val label: String) {
    ALL("All Hits"),
    THREATS_ONLY("Threats Only"),
    KA_LEO("Ka LEO"),
    FALSE_BSM("BSM / Fixed")
}

enum class HeatmapTimeWindow(
    val label: String,
    val shortLabel: String,
    val windowMs: Long?
) {
    DAYS_7("Last 7 Days", "7d", 7L * 24L * 60L * 60L * 1_000L),
    DAYS_30("Last 30 Days", "30d", 30L * 24L * 60L * 60L * 1_000L),
    DAYS_90("Last 90 Days", "90d", 90L * 24L * 60L * 60L * 1_000L),
    ALL("All Time", "All", null);

    fun cutoffMs(nowMs: Long = System.currentTimeMillis()): Long {
        val span = windowMs ?: return 0L
        return (nowMs - span).coerceAtLeast(0L)
    }
}

enum class HeatmapBandQuickFilter(
    val label: String,
    val bands: Set<RadarBand>
) {
    ALL("All", RadarBand.entries.toSet()),
    KA("Ka", setOf(RadarBand.KA)),
    K("K", setOf(RadarBand.K)),
    X("X", setOf(RadarBand.X)),
    MRCD("MRCD", setOf(RadarBand.MRCD, RadarBand.GATSO, RadarBand.POP)),
    LASER("Laser", setOf(RadarBand.LASER));

    fun matches(band: RadarBand): Boolean = band in bands
}

enum class RadarBandFilterGroup(
    val label: String,
    val bands: Set<RadarBand>
) {
    KA_BAND("Ka-Band", setOf(RadarBand.KA)),
    K_BAND("K-Band", setOf(RadarBand.K)),
    LASER("Laser", setOf(RadarBand.LASER)),
    MRCD_POP("MRCD / POP", setOf(RadarBand.MRCD, RadarBand.GATSO, RadarBand.POP)),
    X_OTHER("X / Other", setOf(RadarBand.X, RadarBand.UNKNOWN));

    companion object {
        val ALL_BANDS: Set<RadarBand> = RadarBand.entries.toSet()
        val THREAT_BANDS: Set<RadarBand> = setOf(
            RadarBand.KA,
            RadarBand.LASER,
            RadarBand.MRCD,
            RadarBand.GATSO,
            RadarBand.POP
        )
    }
}

data class AlertEncounter(
    val id: String,
    val lat: Double,
    val lng: Double,
    val endLat: Double? = null,
    val endLng: Double? = null,
    val bearingDeg: Double? = null,
    val roadName: String = "",
    val band: RadarBand,
    val frequencyGhz: Double? = null,
    val initialBars: Int = 1,
    val peakBars: Int = 1,
    val isInstantOn: Boolean = false,
    val direction: RadarDirection = RadarDirection.UNKNOWN,
    val endDirection: RadarDirection = RadarDirection.UNKNOWN,
    val durationMs: Long = 0L,
    val speedMph: Double = 0.0,
    val speedLimitMph: Int? = null,
    val sabreCorroborated: Boolean = false,
    val startedAtMs: Long = System.currentTimeMillis(),
    val endedAtMs: Long = System.currentTimeMillis(),
    val tags: List<AlertClassTag> = emptyList(),
    val aiConfidence: Double? = null,
    val aiExplanation: String? = null,
    val aiTagged: Boolean = false,
    val travelDistanceMeters: Double = 0.0,
    val isMovingFollowSource: Boolean = false,
    val maxBars: Int = 8,
    val peakStrengthTen: Int = computePeakStrengthTen(peakBars, maxBars),
    val excludedWeakSignal: Boolean = false,
    val isBsmFlagged: Boolean = false,
    val telemetryTickCount: Int = 1,
    val tripSessionId: String = "",
    val frequencyMhz: Int? = Bogey.normalizeGhzToMhz(frequencyGhz),
    val isJunked: Boolean = false,
    val linkedCameraId: String? = null,
    val mrcdConfirmed: Boolean = false
) {
    companion object {
        fun computePeakStrengthTen(peakBars: Int, maxBars: Int = 8): Int {
            val safeMax = maxBars.coerceAtLeast(1)
            val safePeak = peakBars.coerceIn(0, safeMax)
            if (safePeak == 0) return 1
            return kotlin.math.round(safePeak * 10.0 / safeMax.toDouble()).toInt().coerceIn(1, 10)
        }
    }

    val isThreat: Boolean
        get() = if (tags.isNotEmpty()) {
            tags.any { it.isThreat }
        } else {
            band == RadarBand.KA || band == RadarBand.LASER || band == RadarBand.MRCD || band == RadarBand.GATSO || band == RadarBand.POP
        }

    val threatWeight: Double
        get() {
            val base = when (band) {
                RadarBand.LASER -> 3.5
                RadarBand.KA -> 3.0
                RadarBand.MRCD, RadarBand.GATSO, RadarBand.POP -> 2.4
                RadarBand.K -> if (tags.any { !it.isThreat }) 0.45 else 1.2
                RadarBand.X, RadarBand.UNKNOWN -> 0.5
            }
            val bonus = (if (isInstantOn) 1.0 else 0.0) +
                (if (sabreCorroborated) 1.2 else 0.0) +
                (if (peakStrengthTen >= 7 || peakBars >= 6) 0.5 else 0.0)
            return base + bonus
        }
}

data class HeatMapCluster(
    val id: String,
    val centerLat: Double,
    val centerLng: Double,
    val roadName: String,
    val encounterCount: Int,
    val threatScore: Double,
    val dominantBand: RadarBand,
    val dominantFrequencyGhz: Double?,
    val dominantTags: List<AlertClassTag>,
    val peakHoursSummary: String,
    val latestAiExplanation: String?,
    val encounters: List<AlertEncounter>
)

data class SabreHistoricalAlert(
    val id: String,
    val lat: Double,
    val lng: Double,
    val type: SabreAlertType,
    val roadName: String = "",
    val description: String = "",
    val hitCount: Int = 1,
    val totalConfidenceThumbs: Int = 1,
    val firstSeenMs: Long = System.currentTimeMillis(),
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    val isEnforcementTrap: Boolean
        get() = type == SabreAlertType.POLICE ||
            type == SabreAlertType.SPEED_TRAP ||
            type == SabreAlertType.CAMERA

    val threatWeight: Double
        get() {
            val base = when (type) {
                SabreAlertType.SPEED_TRAP -> 3.6
                SabreAlertType.POLICE -> 3.3
                SabreAlertType.CAMERA -> 2.8
                SabreAlertType.ACCIDENT -> 2.1
                SabreAlertType.CONSTRUCTION -> 1.5
                SabreAlertType.WEATHER -> 1.6
                SabreAlertType.HAZARD -> 1.4
                SabreAlertType.OTHER -> 1.0
            }
            val repeatBoost = ((hitCount - 1).coerceIn(0, 6)) * 0.55
            val thumbBoost = (totalConfidenceThumbs.coerceIn(0, 8)) * 0.1
            return base + repeatBoost + thumbBoost
        }
}

data class SabreHeatZone(
    val id: String,
    val centerLat: Double,
    val centerLng: Double,
    val roadName: String,
    val totalReports: Int,
    val trapScore: Double,
    val dominantType: SabreAlertType,
    val lastSeenMs: Long
)

data class GeoLockoutRule(
    val id: String,
    val lat: Double,
    val lng: Double,
    val radiusMeters: Double = 120.0,
    val band: RadarBand,
    val frequencyGhz: Double? = null,
    val frequencyToleranceGhz: Double = 0.005,
    val bearingDeg: Double? = null,
    val headingToleranceDeg: Double = 45.0,
    val matchHeading: Boolean = false,
    val roadName: String = "",
    val isAutoLearned: Boolean = false,
    val passCount: Int = 1,
    val enabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val frequencyMhz: Int? = Bogey.normalizeGhzToMhz(frequencyGhz),
    val suppressCameraCallout: Boolean = true,
    val linkedCameraId: String? = null,
    val mrcdConfirmed: Boolean = false
)

enum class CrowdVoteType(val label: String) {
    CONFIRM("Still There"),
    NOT_THERE("Not There")
}

data class AircraftTarget(
    val icao24: String,
    val callsign: String,
    val lat: Double,
    val lng: Double,
    val altitudeFeet: Int,
    val speedKnots: Int,
    val headingDeg: Double,
    val isLikelyLawEnforcementOrbit: Boolean = false,
    val registration: String = "",
    val aircraftType: String = "",
    val dbFlags: Int = 0,
    val feedSource: String = "OpenSky",
    val cumulativeTurnDeg: Double = 0.0,
    val orbitDetected: Boolean = false,
    val lawEnforcementMatchReason: String? = null
)

data class LatLngPoint(
    val lat: Double,
    val lng: Double
)

fun Location.toLatLngPoint(): LatLngPoint = LatLngPoint(latitude, longitude)

/**
 * Per-band real-time radar telemetry snapshot used by the Android Auto Radar Band Dashboard
 * to render live visual bar indicators and clear frequency labels for X, K, and Ka bands.
 */
data class BandIntensitySnapshot(
    val band: RadarBand,
    val signalBars: Int = 0,
    val maxBars: Int = 8,
    val peakBars: Int = 0,
    val frequencyGhz: Double? = null,
    val direction: RadarDirection = RadarDirection.UNKNOWN,
    val isMuted: Boolean = false,
    val isActive: Boolean = false,
    val updatedAtMs: Long = 0L
) {
    fun nominalRangeLabel(): String = when (band) {
        RadarBand.KA -> "33.4–36.0 GHz"
        RadarBand.K -> "24.05–24.25 GHz"
        RadarBand.X -> "10.50–10.55 GHz"
        RadarBand.LASER -> "904 nm LIDAR"
        else -> band.displayName
    }

    fun formattedFrequencyLabel(): String {
        val freq = frequencyGhz
        return if (isActive && freq != null && freq > 0.0) {
            String.format(java.util.Locale.US, "%.3f GHz", freq)
        } else {
            nominalRangeLabel()
        }
    }

    fun visualBarString(): String {
        val filled = if (isActive) signalBars.coerceIn(0, maxBars) else 0
        val empty = (maxBars - filled).coerceAtLeast(0)
        return "█".repeat(filled) + "░".repeat(empty)
    }
}

data class RadarBandDashboardState(
    val xBand: BandIntensitySnapshot = BandIntensitySnapshot(band = RadarBand.X),
    val kBand: BandIntensitySnapshot = BandIntensitySnapshot(band = RadarBand.K),
    val kaBand: BandIntensitySnapshot = BandIntensitySnapshot(band = RadarBand.KA),
    val laserActive: Boolean = false,
    val laserDirection: RadarDirection = RadarDirection.UNKNOWN,
    val bogeyCount: Int = 0,
    val updatedAtMs: Long = 0L
) {
    val hasAnyActiveBand: Boolean
        get() = xBand.isActive || kBand.isActive || kaBand.isActive || laserActive
}

/**
 * Aggregated 7-day map breadcrumb segment quantized by spatial corridor cells.
 * Repeated trips increase [tripCount], shifting rendering from Cyan (1x) to Teal/Gold (2-3x)
 * to Warm Amber (4x+) with increasing stroke thickness.
 */
data class RenderedBreadcrumbSegment(
    val startLat: Double,
    val startLng: Double,
    val endLat: Double,
    val endLng: Double,
    val tripCount: Int,
    val lastRecordedAtMs: Long
)

/**
 * Live reverse-geocoded street, city, state, and altitude snapshot for the Android Auto
 * Free-Drive Location Status Box and optional Top-Right Altitude pill.
 */
data class FreeDriveLocationInfo(
    val streetName: String = "",
    val city: String = "",
    val state: String = "",
    val altitudeFeet: Int? = null,
    val updatedAtMs: Long = 0L
) {
    fun formattedCityState(): String = listOf(city.trim(), state.trim())
        .filter { it.isNotBlank() }
        .joinToString(", ")

    fun formattedAltitude(): String = altitudeFeet?.let {
        String.format(java.util.Locale.US, "%,d ft", it)
    } ?: "--"
}

enum class TrafficCameraType(val label: String, val shortLabel: String) {
    SPEED_CAMERA("Speed Camera", "SPD CAM"),
    RED_LIGHT_CAMERA("Red-Light Camera", "RED LIGHT"),
    COMBINED("Speed & Red-Light Camera", "CAM")
}

data class TrafficCamera(
    val id: String,
    val type: TrafficCameraType,
    val lat: Double,
    val lng: Double,
    val bearingDeg: Double? = null,
    val speedLimitMph: Int? = null,
    val roadName: String = "",
    val source: String = "OSM",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val mrcdVerified: Boolean = false,
    val promotedFromRoadControlId: String? = null
)

data class ActiveCameraAlert(
    val camera: TrafficCamera,
    val distanceMeters: Int,
    val announcedAtMs: Long = System.currentTimeMillis(),
    val isSuppressedByLockout: Boolean = false,
    val matchedLockoutId: String? = null,
    val mrcdConfirmed: Boolean = false,
    val suppressedByLiveMrcdRf: Boolean = false
) {
    val distanceMiles: Double get() = distanceMeters / 1609.344

    fun formattedDistance(): String {
        val feet = kotlin.math.round(distanceMeters * 3.2808399).toInt()
        return if (feet < 1000) {
            "${((feet + 25) / 50 * 50).coerceAtLeast(50)} ft"
        } else {
            String.format(java.util.Locale.US, "%.2f mi", distanceMiles)
        }
    }
}

data class GpsLossZone(
    val id: String,
    val label: String,
    val entryLat: Double,
    val entryLng: Double,
    val radiusMeters: Double = 150.0,
    val hitCount: Int = 1,
    val enabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastTriggeredAtMs: Long? = null
)

data class GpsLossMuteState(
    val isGpsLost: Boolean = false,
    val isMutedForGpsLoss: Boolean = false,
    val entryLat: Double? = null,
    val entryLng: Double? = null,
    val entryRoadName: String = "",
    val matchedZoneId: String? = null,
    val matchedZoneLabel: String? = null,
    val shouldPromptSaveZone: Boolean = false,
    val lostSinceMs: Long = 0L,
    val speedExitPendingSinceMs: Long? = null,
    val lastValidSpeedExitTickMs: Long = 0L
)

enum class PerformanceBenchmarkCategory {
    STANDING,
    ROLLING,
    DISTANCE,
    ACCEL_BRAKE
}

enum class PerformanceUnitScope {
    IMPERIAL,
    METRIC,
    BOTH
}

enum class PerformanceMetricType(
    val label: String,
    val unit: String,
    val category: PerformanceBenchmarkCategory,
    val unitScope: PerformanceUnitScope,
    val startSpeedMph: Double = 0.0,
    val targetSpeedMph: Double = 0.0,
    val targetDistanceMeters: Double = 0.0,
    val lowerIsBetter: Boolean = true
) {
    // Standing Acceleration — Imperial (mph, ascending speed order)
    ZERO_TO_30_MPH("0–30 mph", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.IMPERIAL, 0.0, 30.0),
    ZERO_TO_40_MPH("0–40 mph", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.IMPERIAL, 0.0, 40.0),
    ZERO_TO_55_MPH("0–55 mph", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.IMPERIAL, 0.0, 55.0),
    ZERO_TO_60_MPH("0–60 mph", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.IMPERIAL, 0.0, 60.0),
    ZERO_TO_75_MPH("0–75 mph", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.IMPERIAL, 0.0, 75.0),
    ZERO_TO_80_MPH("0–80 mph", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.IMPERIAL, 0.0, 80.0),
    ZERO_TO_100_MPH("0–100 mph", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.IMPERIAL, 0.0, 100.0),

    // Standing Acceleration — Metric (rounded km/h equivalents, ascending speed order)
    ZERO_TO_50_KMH("0–50 km/h", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.METRIC, 0.0, 50.0 / 1.609344),
    ZERO_TO_65_KMH("0–65 km/h", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.METRIC, 0.0, 65.0 / 1.609344),
    ZERO_TO_90_KMH("0–90 km/h", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.METRIC, 0.0, 90.0 / 1.609344),
    ZERO_TO_100_KMH("0–100 km/h", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.METRIC, 0.0, 100.0 / 1.609344),
    ZERO_TO_120_KMH("0–120 km/h", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.METRIC, 0.0, 120.0 / 1.609344),
    ZERO_TO_130_KMH("0–130 km/h", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.METRIC, 0.0, 130.0 / 1.609344),
    ZERO_TO_160_KMH("0–160 km/h", "s", PerformanceBenchmarkCategory.STANDING, PerformanceUnitScope.METRIC, 0.0, 160.0 / 1.609344),

    // Rolling / Mid-Range — Imperial (mph, ascending speed order)
    ROLL_5_TO_60_MPH("5–60 mph", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.IMPERIAL, 5.0, 60.0),
    ROLL_15_TO_35_MPH("15–35 mph", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.IMPERIAL, 15.0, 35.0),
    ROLL_20_TO_40_MPH("20–40 mph", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.IMPERIAL, 20.0, 40.0),
    ROLL_20_TO_50_MPH("20–50 mph", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.IMPERIAL, 20.0, 50.0),
    ROLL_30_TO_60_MPH("30–60 mph", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.IMPERIAL, 30.0, 60.0),
    ROLL_40_TO_70_MPH("40–70 mph", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.IMPERIAL, 40.0, 70.0),

    // Rolling / Mid-Range — Metric (5/10-rounded km/h equivalents, ascending speed order)
    ROLL_10_TO_100_KMH("10–100 km/h", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.METRIC, 10.0 / 1.609344, 100.0 / 1.609344),
    ROLL_25_TO_55_KMH("25–55 km/h", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.METRIC, 25.0 / 1.609344, 55.0 / 1.609344),
    ROLL_30_TO_65_KMH("30–65 km/h", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.METRIC, 30.0 / 1.609344, 65.0 / 1.609344),
    ROLL_30_TO_80_KMH("30–80 km/h", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.METRIC, 30.0 / 1.609344, 80.0 / 1.609344),
    ROLL_50_TO_100_KMH("50–100 km/h", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.METRIC, 50.0 / 1.609344, 100.0 / 1.609344),
    ROLL_65_TO_115_KMH("65–115 km/h", "s", PerformanceBenchmarkCategory.ROLLING, PerformanceUnitScope.METRIC, 65.0 / 1.609344, 115.0 / 1.609344),

    // Distance Runs (Elapsed Time + Trap Speed) — strictly excludes 1,000 m and 2,500 m
    EIGHTH_MILE("1/8 Mile", "s", PerformanceBenchmarkCategory.DISTANCE, PerformanceUnitScope.IMPERIAL, targetDistanceMeters = 201.168),
    QUARTER_MILE("1/4 Mile", "s", PerformanceBenchmarkCategory.DISTANCE, PerformanceUnitScope.IMPERIAL, targetDistanceMeters = 402.336),
    DIST_200M("200 m", "s", PerformanceBenchmarkCategory.DISTANCE, PerformanceUnitScope.METRIC, targetDistanceMeters = 200.0),
    DIST_400M("400 m", "s", PerformanceBenchmarkCategory.DISTANCE, PerformanceUnitScope.METRIC, targetDistanceMeters = 400.0),
    DIST_500M("500 m", "s", PerformanceBenchmarkCategory.DISTANCE, PerformanceUnitScope.BOTH, targetDistanceMeters = 500.0),

    // Accel-Brake (0–X–0) — Imperial (mph, ascending speed order)
    ZERO_TO_60_TO_0_MPH("0–60–0 mph", "s", PerformanceBenchmarkCategory.ACCEL_BRAKE, PerformanceUnitScope.IMPERIAL, 0.0, 60.0),
    ZERO_TO_80_TO_0_MPH("0–80–0 mph", "s", PerformanceBenchmarkCategory.ACCEL_BRAKE, PerformanceUnitScope.IMPERIAL, 0.0, 80.0),
    ZERO_TO_100_TO_0_MPH("0–100–0 mph", "s", PerformanceBenchmarkCategory.ACCEL_BRAKE, PerformanceUnitScope.IMPERIAL, 0.0, 100.0),

    // Accel-Brake (0–X–0) — Metric (rounded km/h equivalents, ascending speed order)
    ZERO_TO_100_TO_0_KMH("0–100–0 km/h", "s", PerformanceBenchmarkCategory.ACCEL_BRAKE, PerformanceUnitScope.METRIC, 0.0, 100.0 / 1.609344),
    ZERO_TO_130_TO_0_KMH("0–130–0 km/h", "s", PerformanceBenchmarkCategory.ACCEL_BRAKE, PerformanceUnitScope.METRIC, 0.0, 130.0 / 1.609344),
    ZERO_TO_160_TO_0_KMH("0–160–0 km/h", "s", PerformanceBenchmarkCategory.ACCEL_BRAKE, PerformanceUnitScope.METRIC, 0.0, 160.0 / 1.609344);

    fun matchesUnits(useMetricUnits: Boolean): Boolean = when (unitScope) {
        PerformanceUnitScope.BOTH -> true
        PerformanceUnitScope.METRIC -> useMetricUnits
        PerformanceUnitScope.IMPERIAL -> !useMetricUnits
    }

    fun accelSplitShortLabel(): String = when (this) {
        ZERO_TO_60_TO_0_MPH -> "0–60"
        ZERO_TO_80_TO_0_MPH -> "0–80"
        ZERO_TO_100_TO_0_MPH -> "0–100"
        ZERO_TO_100_TO_0_KMH -> "0–100"
        ZERO_TO_130_TO_0_KMH -> "0–130"
        ZERO_TO_160_TO_0_KMH -> "0–160"
        else -> label
    }

    fun decelSplitShortLabel(): String = when (this) {
        ZERO_TO_60_TO_0_MPH -> "60–0"
        ZERO_TO_80_TO_0_MPH -> "80–0"
        ZERO_TO_100_TO_0_MPH -> "100–0"
        ZERO_TO_100_TO_0_KMH -> "100–0"
        ZERO_TO_130_TO_0_KMH -> "130–0"
        ZERO_TO_160_TO_0_KMH -> "160–0"
        else -> label
    }

    /**
     * Clean two-phase launch/stop breakdown subtitle for Accel-Brake (0–X–0) rows
     * (e.g. `0–100 launch • 100–0 stop` in Metric, `0–60 launch • 60–0 stop` in Imperial).
     */
    fun accelBrakePhaseBreakdownLabel(): String = when (this) {
        ZERO_TO_60_TO_0_MPH,
        ZERO_TO_80_TO_0_MPH,
        ZERO_TO_100_TO_0_MPH,
        ZERO_TO_100_TO_0_KMH,
        ZERO_TO_130_TO_0_KMH,
        ZERO_TO_160_TO_0_KMH -> "${accelSplitShortLabel()} launch • ${decelSplitShortLabel()} stop"
        else -> ""
    }

    /**
     * All database metricType keys (including migrated legacy names) that map to this benchmark
     * so deleting an individual high score cleanly purges matching rows.
     */
    fun persistedKeys(): List<String> = when (this) {
        ZERO_TO_30_MPH -> listOf(name, "ZERO_TO_30")
        ZERO_TO_40_MPH -> listOf(name, "ZERO_TO_40")
        ZERO_TO_60_MPH -> listOf(name, "ZERO_TO_60")
        ROLL_20_TO_40_MPH -> listOf(name, "TWENTY_TO_40")
        ROLL_30_TO_60_MPH -> listOf(name, "THIRTY_TO_60")
        ROLL_10_TO_100_KMH -> listOf(name, "ROLL_8_TO_100_KMH")
        else -> listOf(name)
    }

    companion object {
        const val MPH_TO_KMH: Double = 1.609344

        /** Legacy alias preserved for backward source compatibility with prior verification tests. */
        val ROLL_8_TO_100_KMH: PerformanceMetricType get() = ROLL_10_TO_100_KMH

        fun forCategoryAndUnits(
            category: PerformanceBenchmarkCategory,
            useMetricUnits: Boolean
        ): List<PerformanceMetricType> = entries.filter {
            it.category == category && it.matchesUnits(useMetricUnits)
        }

        fun fromPersistedName(rawName: String): PerformanceMetricType? = when (rawName) {
            "ZERO_TO_30" -> ZERO_TO_30_MPH
            "ZERO_TO_40" -> ZERO_TO_40_MPH
            "ZERO_TO_60" -> ZERO_TO_60_MPH
            "TWENTY_TO_40" -> ROLL_20_TO_40_MPH
            "THIRTY_TO_60" -> ROLL_30_TO_60_MPH
            "ROLL_8_TO_100_KMH" -> ROLL_10_TO_100_KMH
            else -> entries.firstOrNull { it.name == rawName }
        }
    }
}

data class PerformanceRunRecord(
    val id: String,
    val metricType: PerformanceMetricType,
    val value: Double,
    val startSpeedMph: Double,
    val endSpeedMph: Double,
    val peakSpeedMph: Double,
    val recordedAtMs: Long = System.currentTimeMillis(),
    val tripSessionId: String = "",
    val vehicleId: String = UNASSIGNED_VEHICLE_ID,
    val vehicleName: String = UNASSIGNED_VEHICLE_NAME,
    val accelSplitSeconds: Double? = null,
    val decelSplitSeconds: Double? = null
) {
    companion object {
        const val UNASSIGNED_VEHICLE_ID: String = "unassigned"
        const val UNASSIGNED_VEHICLE_NAME: String = "Unassigned"

        fun resolveTag(vehicleId: String?, vehicleName: String?): Pair<String, String> {
            val cleanId = vehicleId?.trim().orEmpty()
            if (cleanId.isEmpty() ||
                cleanId.equals(UNASSIGNED_VEHICLE_ID, ignoreCase = true) ||
                cleanId == VehicleProfile.DEFAULT_STANDALONE_ID
            ) {
                return UNASSIGNED_VEHICLE_ID to UNASSIGNED_VEHICLE_NAME
            }
            val cleanName = vehicleName?.trim().orEmpty().ifEmpty { UNASSIGNED_VEHICLE_NAME }
            return cleanId to cleanName
        }
    }

    val isUnassigned: Boolean
        get() = vehicleId.isBlank() ||
            vehicleId.equals(UNASSIGNED_VEHICLE_ID, ignoreCase = true) ||
            vehicleId == VehicleProfile.DEFAULT_STANDALONE_ID

    val resolvedAccelSplitSeconds: Double?
        get() = accelSplitSeconds?.takeIf { it.isFinite() && it > 0.0 }
            ?: if (metricType.category == PerformanceBenchmarkCategory.ACCEL_BRAKE && startSpeedMph > 0.0) {
                startSpeedMph
            } else {
                null
            }

    val resolvedDecelSplitSeconds: Double?
        get() = decelSplitSeconds?.takeIf { it.isFinite() && it > 0.0 }
            ?: if (metricType.category == PerformanceBenchmarkCategory.ACCEL_BRAKE && endSpeedMph > 0.0) {
                endSpeedMph
            } else {
                null
            }

    fun resolvedVehicleDisplayName(vehicleNamesById: Map<String, String> = emptyMap()): String {
        if (isUnassigned) return UNASSIGNED_VEHICLE_NAME
        return vehicleNamesById[vehicleId]?.trim()?.takeIf { it.isNotEmpty() }
            ?: vehicleName.trim().ifEmpty { UNASSIGNED_VEHICLE_NAME }
    }

    fun formattedTimeOnly(): String = String.format(java.util.Locale.US, "%.2fs", value)

    fun formattedAccelSplit(): String? =
        resolvedAccelSplitSeconds?.let { String.format(java.util.Locale.US, "%.2fs", it) }

    fun formattedDecelSplit(): String? =
        resolvedDecelSplitSeconds?.let { String.format(java.util.Locale.US, "%.2fs", it) }

    fun formattedAccelBrakeSplits(): String? {
        if (metricType.category != PerformanceBenchmarkCategory.ACCEL_BRAKE) return null
        val a = formattedAccelSplit() ?: return null
        val d = formattedDecelSplit() ?: return null
        return "${metricType.accelSplitShortLabel()}: $a • ${metricType.decelSplitShortLabel()}: $d"
    }

    fun formattedCompactSplits(): String? {
        if (metricType.category != PerformanceBenchmarkCategory.ACCEL_BRAKE) return null
        val a = formattedAccelSplit() ?: return null
        val d = formattedDecelSplit() ?: return null
        return "$a / $d"
    }

    fun formattedTrapSpeed(useMetricUnits: Boolean = false): String? {
        if (metricType.category != PerformanceBenchmarkCategory.DISTANCE || endSpeedMph < 10.0) {
            return null
        }
        val effectiveMetric = when (metricType.unitScope) {
            PerformanceUnitScope.METRIC -> true
            PerformanceUnitScope.IMPERIAL -> false
            PerformanceUnitScope.BOTH -> useMetricUnits
        }
        return if (effectiveMetric) {
            val kmh = kotlin.math.round(endSpeedMph * PerformanceMetricType.MPH_TO_KMH).toInt()
            "$kmh km/h"
        } else {
            "${kotlin.math.round(endSpeedMph).toInt()} mph"
        }
    }

    fun formattedPeakSpeed(useMetricUnits: Boolean = false): String {
        val effectiveMetric = when (metricType.unitScope) {
            PerformanceUnitScope.METRIC -> true
            PerformanceUnitScope.IMPERIAL -> false
            PerformanceUnitScope.BOTH -> useMetricUnits
        }
        return if (effectiveMetric) {
            val kmh = kotlin.math.round(peakSpeedMph * PerformanceMetricType.MPH_TO_KMH).toInt()
            "$kmh km/h"
        } else {
            "${kotlin.math.round(peakSpeedMph).toInt()} mph"
        }
    }

    fun formattedValue(useMetricUnits: Boolean = false): String {
        val base = formattedTimeOnly()
        val splits = formattedAccelBrakeSplits()
        if (splits != null) return "$base ($splits)"
        val trap = formattedTrapSpeed(useMetricUnits)
        return if (trap != null) "$base @ $trap" else base
    }
}

sealed interface PerformanceVehicleFilter {
    val filterKey: String

    data object Global : PerformanceVehicleFilter {
        override val filterKey: String = GLOBAL_KEY
    }

    data class Vehicle(
        val vehicleId: String,
        val displayName: String,
        val isGuest: Boolean = false,
        val isUnassigned: Boolean = false
    ) : PerformanceVehicleFilter {
        override val filterKey: String = vehicleId
    }

    companion object {
        const val GLOBAL_KEY: String = "__global__"
    }
}

data class PerformanceSummaryState(
    val allTimeBests: Map<PerformanceMetricType, PerformanceRunRecord> = emptyMap(),
    val tripBests: Map<PerformanceMetricType, PerformanceRunRecord> = emptyMap(),
    val recentRuns: List<PerformanceRunRecord> = emptyList(),
    val liveRunStatus: String = "Ready — Stop for Standing / Distance or Roll Mid-Range",
    val isLaunchArmed: Boolean = false,
    val tripSessionId: String = "",
    val isHoldingLastTrip: Boolean = false,
    val liveRunStatusImperial: String = liveRunStatus,
    val liveRunStatusMetric: String = liveRunStatus,
    val perVehicleAllTimeBests: Map<String, Map<PerformanceMetricType, PerformanceRunRecord>> = emptyMap(),
    val perVehicleTripBests: Map<String, Map<PerformanceMetricType, PerformanceRunRecord>> = emptyMap(),
    val allRuns: List<PerformanceRunRecord> = recentRuns
) {
    val bestZeroTo60: PerformanceRunRecord? get() = allTimeBests[PerformanceMetricType.ZERO_TO_60_MPH]
    val bestQuarterMile: PerformanceRunRecord? get() = allTimeBests[PerformanceMetricType.QUARTER_MILE]
    val tripBestZeroTo60: PerformanceRunRecord? get() = tripBests[PerformanceMetricType.ZERO_TO_60_MPH]
    val tripBestQuarterMile: PerformanceRunRecord? get() = tripBests[PerformanceMetricType.QUARTER_MILE]

    fun liveRunStatusForUnits(useMetricUnits: Boolean): String =
        if (useMetricUnits) liveRunStatusMetric else liveRunStatusImperial

    fun primaryStandingMetric(useMetricUnits: Boolean): PerformanceMetricType =
        if (useMetricUnits) PerformanceMetricType.ZERO_TO_100_KMH else PerformanceMetricType.ZERO_TO_60_MPH

    fun primaryAccelBrakeMetric(useMetricUnits: Boolean): PerformanceMetricType =
        if (useMetricUnits) PerformanceMetricType.ZERO_TO_100_TO_0_KMH else PerformanceMetricType.ZERO_TO_60_TO_0_MPH

    fun primaryDistanceMetric(useMetricUnits: Boolean): PerformanceMetricType =
        if (useMetricUnits) PerformanceMetricType.DIST_400M else PerformanceMetricType.QUARTER_MILE

    fun shortDistanceMetric(useMetricUnits: Boolean): PerformanceMetricType =
        if (useMetricUnits) PerformanceMetricType.DIST_200M else PerformanceMetricType.EIGHTH_MILE

    fun recordedVehicleIds(): Set<String> = buildSet {
        addAll(perVehicleAllTimeBests.keys)
        addAll(perVehicleTripBests.keys)
        allRuns.forEach { add(it.vehicleId) }
        allTimeBests.values.forEach { add(it.vehicleId) }
        tripBests.values.forEach { add(it.vehicleId) }
    }

    fun latestVehicleName(vehicleId: String): String? {
        allRuns.firstOrNull { it.vehicleId == vehicleId && it.vehicleName.isNotBlank() }?.let {
            return it.vehicleName
        }
        perVehicleAllTimeBests[vehicleId]?.values?.firstOrNull { it.vehicleName.isNotBlank() }?.let {
            return it.vehicleName
        }
        return null
    }

    /**
     * Projects All-Time Bests, Current Trip Bests, and Recent Runs for the selected
     * [PerformanceVehicleFilter].
     *
     * - [PerformanceVehicleFilter.Global] aggregates saved Garage vehicles and pre-hotfix
     *   untagged ("unassigned") records while excluding Guest/temporary rental cars.
     * - [PerformanceVehicleFilter.Vehicle] isolates records strictly to that single vehicleId.
     */
    fun projectedForFilter(
        filter: PerformanceVehicleFilter,
        garageVehicleIds: Set<String>
    ): PerformanceSummaryState {
        val allowedIds: Set<String> = when (filter) {
            PerformanceVehicleFilter.Global -> garageVehicleIds + PerformanceRunRecord.UNASSIGNED_VEHICLE_ID
            is PerformanceVehicleFilter.Vehicle -> setOf(filter.vehicleId)
        }

        val filteredAllTime = mutableMapOf<PerformanceMetricType, PerformanceRunRecord>()
        if (perVehicleAllTimeBests.isNotEmpty()) {
            for (vehId in allowedIds) {
                val perVehicleMap = perVehicleAllTimeBests[vehId] ?: continue
                for ((metric, rec) in perVehicleMap) {
                    val existing = filteredAllTime[metric]
                    if (existing == null || rec.value < existing.value) {
                        filteredAllTime[metric] = rec
                    }
                }
            }
        } else {
            val source = if (allRuns.isNotEmpty()) allRuns else allTimeBests.values.toList()
            for (rec in source) {
                if (rec.vehicleId !in allowedIds) continue
                val existing = filteredAllTime[rec.metricType]
                if (existing == null || rec.value < existing.value) {
                    filteredAllTime[rec.metricType] = rec
                }
            }
        }

        val filteredTrip = mutableMapOf<PerformanceMetricType, PerformanceRunRecord>()
        if (tripBests.isNotEmpty()) {
            if (perVehicleTripBests.isNotEmpty()) {
                for (vehId in allowedIds) {
                    val perVehicleMap = perVehicleTripBests[vehId] ?: continue
                    for ((metric, rec) in perVehicleMap) {
                        val existing = filteredTrip[metric]
                        if (existing == null || rec.value < existing.value) {
                            filteredTrip[metric] = rec
                        }
                    }
                }
            } else {
                for ((metric, rec) in tripBests) {
                    if (rec.vehicleId !in allowedIds) continue
                    val existing = filteredTrip[metric]
                    if (existing == null || rec.value < existing.value) {
                        filteredTrip[metric] = rec
                    }
                }
            }
        }

        val filteredRecent = allRuns.filter { it.vehicleId in allowedIds }

        return copy(
            allTimeBests = filteredAllTime.toMap(),
            tripBests = filteredTrip.toMap(),
            recentRuns = filteredRecent,
            isHoldingLastTrip = isHoldingLastTrip && filteredTrip.isNotEmpty()
        )
    }
}

data class CarHardwareSpeedSample(
    val speedMps: Double,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val speedMph: Double get() = speedMps * 2.23693629
    val speedKmh: Double get() = speedMps * 3.6
}

enum class TelemetrySpeedSource(val label: String, val shortBadge: String) {
    UNIDEN_R8("Uniden R8 Primary", "R8"),
    TOMTOM_GPS("TomTom / GPS Fallback", "GPS"),
    CAR_HARDWARE("Android Auto Wheel Speed", "CAR"),
    NONE("No Source", "--")
}

enum class SpeedLimitSource(val label: String, val shortBadge: String) {
    UNIDEN_R8("Uniden R8 Primary", "R8"),
    TOMTOM("TomTom API Fallback", "TT"),
    NONE("Unavailable", "--")
}

data class SpeedSourceSnapshot(
    val speedSource: TelemetrySpeedSource = TelemetrySpeedSource.NONE,
    val speedLimitSource: SpeedLimitSource = SpeedLimitSource.NONE,
    val r8SpeedMph: Double? = null,
    val r8SpeedLimitMph: Int? = null,
    val r8UpdatedAtMs: Long = 0L,
    val carHardwareSpeedMph: Double? = null,
    val carHardwareUpdatedAtMs: Long = 0L
) {
    fun formatSourceCaption(): String {
        return when (speedSource) {
            TelemetrySpeedSource.UNIDEN_R8 -> when (speedLimitSource) {
                SpeedLimitSource.TOMTOM -> "Source: R8 + TomTom"
                SpeedLimitSource.UNIDEN_R8, SpeedLimitSource.NONE -> "Source: Uniden R8 GPS"
            }
            TelemetrySpeedSource.TOMTOM_GPS -> when (speedLimitSource) {
                SpeedLimitSource.UNIDEN_R8 -> "Source: GPS + R8"
                SpeedLimitSource.TOMTOM -> "Source: GPS + TomTom"
                SpeedLimitSource.NONE -> "Source: GPS"
            }
            TelemetrySpeedSource.CAR_HARDWARE -> when (speedLimitSource) {
                SpeedLimitSource.UNIDEN_R8 -> "Source: Car Sensors + R8"
                SpeedLimitSource.TOMTOM -> "Source: Car Sensors + TomTom"
                SpeedLimitSource.NONE -> "Source: Car Sensors"
            }
            TelemetrySpeedSource.NONE -> when (speedLimitSource) {
                SpeedLimitSource.UNIDEN_R8 -> "Source: Uniden R8"
                SpeedLimitSource.TOMTOM, SpeedLimitSource.NONE -> "Source: GPS + TomTom"
            }
        }
    }
}

enum class BogeyTelemetryStatus(val label: String, val sortPriority: Int) {
    LIVE_THREAT("LIVE THREAT", 0),
    MUTED("MUTED", 1),
    LOCKED_OUT("LOCKED OUT", 2),
    BSM("BSM", 3)
}

data class TrackedBogey(
    val key: String,
    val alertId: String,
    val band: RadarBand,
    val frequencyGhz: Double?,
    val direction: RadarDirection,
    val signalBars: Int,
    val maxBars: Int = 8,
    val status: BogeyTelemetryStatus = BogeyTelemetryStatus.LIVE_THREAT,
    val detailLabel: String? = null,
    val isInstantOn: Boolean = false,
    val isCorrelatedThreat: Boolean = false,
    val isPriority: Boolean = false,
    val isJunked: Boolean = false,
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    fun formattedFrequency(): String {
        val freq = frequencyGhz
        return when {
            band == RadarBand.LASER -> "904 nm"
            freq != null && freq > 0.0 -> String.format(java.util.Locale.US, "%.3f GHz", freq)
            else -> "${band.displayName} Band"
        }
    }
}

enum class TomTomHealthStatus {
    UNCHECKED,
    OK,
    KEY_ERROR,
    RATE_LIMIT,
    NETWORK_ERROR
}

data class TomTomApiHealthState(
    val status: TomTomHealthStatus = TomTomHealthStatus.UNCHECKED,
    val lastHttpCode: Int? = null,
    val lastLatencyMs: Long? = null,
    val lastUpdatedAtMs: Long = 0L,
    val lastEndpoint: String = ""
)

data class AiTriageHealthState(
    val isAnalyzing: Boolean = false,
    val lastLatencyMs: Long? = null,
    val lastError: String? = null,
    val lastSuccessAtMs: Long = 0L
)

/**
 * API key billing tier used to select tier-aware default Gemini models,
 * queue-tolerant timeouts, and session-pinned fallback behavior.
 */
enum class AiKeyTier(
    val storageKey: String,
    val displayLabel: String
) {
    AUTO("AUTO", "Auto"),
    PAID("PAID", "Paid"),
    FREE("FREE", "Free");

    companion object {
        fun fromStorageName(raw: String?): AiKeyTier {
            val normalized = raw?.trim().orEmpty()
            if (normalized.isEmpty()) return AUTO
            return entries.firstOrNull {
                it.storageKey.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true) ||
                    it.displayLabel.equals(normalized, ignoreCase = true)
            } ?: AUTO
        }
    }
}

/**
 * Global AI model overrides persisted independently from DriverModeSilo
 * (Standard / Enthusiast profile switches never overwrite these fields).
 */
data class AiModelOverrides(
    val aiCopilotModelId: String = DEFAULT_AI_COPILOT_MODEL_ID,
    val aiTaggingModelId: String = DEFAULT_AI_TAGGING_MODEL_ID,
    val aiKeyTier: AiKeyTier = AiKeyTier.AUTO
) {
    val normalizedCopilotModelId: String
        get() = normalizeCopilotModelId(aiCopilotModelId, defaultCopilotModelForTier(aiKeyTier))

    val normalizedTaggingModelId: String
        get() = normalizeTaggingModelId(aiTaggingModelId, aiKeyTier)

    fun normalized(): AiModelOverrides = AiModelOverrides(
        aiCopilotModelId = normalizedCopilotModelId,
        aiTaggingModelId = normalizedTaggingModelId,
        aiKeyTier = aiKeyTier
    )

    fun effectiveCopilotModelIdForTier(): String =
        effectiveCopilotModelIdForTier(normalizedCopilotModelId, aiKeyTier)

    fun effectiveTaggingModelIdForTier(): String =
        effectiveTaggingModelIdForTier(normalizedTaggingModelId, aiKeyTier)

    companion object {
        const val MODEL_GEMINI_4_HELIUM: String = "gemini-4-helium"
        const val MODEL_GEMINI_4_HYDROGEN: String = "gemini-4-hydrogen"
        const val MODEL_GEMINI_3_8_FLASH: String = "gemini-3.8-flash"
        const val MODEL_GEMINI_3_5_FLASH_LITE: String = "gemini-3.5-flash-lite"
        const val MODEL_GEMINI_4_NEON: String = "gemini-4-neon"
        const val MODEL_GEMINI_4_CARBON: String = "gemini-4-carbon"
        const val DEPRECATED_MODEL_GEMINI_4_ARGON: String = "gemini-4-argon"

        const val DEFAULT_AI_COPILOT_MODEL_ID: String = MODEL_GEMINI_4_HELIUM
        const val DEFAULT_AI_TAGGING_MODEL_ID: String = MODEL_GEMINI_4_HYDROGEN
        const val FREE_DEFAULT_AI_COPILOT_MODEL_ID: String = MODEL_GEMINI_3_8_FLASH
        const val FREE_DEFAULT_AI_TAGGING_MODEL_ID: String = MODEL_GEMINI_3_5_FLASH_LITE

        val COPILOT_ALLOWED_MODEL_IDS: List<String> = listOf(
            MODEL_GEMINI_4_HELIUM,
            MODEL_GEMINI_4_HYDROGEN,
            MODEL_GEMINI_3_8_FLASH,
            MODEL_GEMINI_3_5_FLASH_LITE,
            MODEL_GEMINI_4_NEON,
            MODEL_GEMINI_4_CARBON
        )

        val TAGGING_ALLOWED_MODEL_IDS: List<String> = listOf(
            MODEL_GEMINI_4_HYDROGEN,
            MODEL_GEMINI_4_HELIUM,
            MODEL_GEMINI_3_8_FLASH,
            MODEL_GEMINI_3_5_FLASH_LITE
        )

        fun defaultCopilotModelForTier(tier: AiKeyTier = AiKeyTier.AUTO): String =
            if (tier == AiKeyTier.FREE) FREE_DEFAULT_AI_COPILOT_MODEL_ID else DEFAULT_AI_COPILOT_MODEL_ID

        fun defaultTaggingModelForTier(tier: AiKeyTier = AiKeyTier.AUTO): String =
            if (tier == AiKeyTier.FREE) FREE_DEFAULT_AI_TAGGING_MODEL_ID else DEFAULT_AI_TAGGING_MODEL_ID

        fun normalizeModelId(raw: String?, fallback: String): String =
            raw?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

        fun normalizeCopilotModelId(
            raw: String?,
            fallback: String = DEFAULT_AI_COPILOT_MODEL_ID
        ): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return fallback
            if (trimmed.equals(DEPRECATED_MODEL_GEMINI_4_ARGON, ignoreCase = true)) {
                return MODEL_GEMINI_4_HELIUM
            }
            return trimmed
        }

        fun normalizeTaggingModelId(
            raw: String?,
            tier: AiKeyTier = AiKeyTier.AUTO
        ): String {
            val fallback = defaultTaggingModelForTier(tier)
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return fallback
            if (
                trimmed.equals(DEPRECATED_MODEL_GEMINI_4_ARGON, ignoreCase = true) ||
                trimmed.equals(MODEL_GEMINI_4_NEON, ignoreCase = true) ||
                trimmed.equals(MODEL_GEMINI_4_CARBON, ignoreCase = true)
            ) {
                return fallback
            }
            return trimmed
        }

        fun effectiveCopilotModelIdForTier(
            modelId: String?,
            tier: AiKeyTier
        ): String {
            val normalized = normalizeCopilotModelId(modelId, defaultCopilotModelForTier(tier))
            if (tier != AiKeyTier.FREE) return normalized
            return if (
                normalized.equals(MODEL_GEMINI_4_NEON, ignoreCase = true) ||
                normalized.equals(MODEL_GEMINI_4_CARBON, ignoreCase = true) ||
                normalized.equals(MODEL_GEMINI_4_HELIUM, ignoreCase = true)
            ) {
                FREE_DEFAULT_AI_COPILOT_MODEL_ID
            } else {
                normalized
            }
        }

        fun effectiveTaggingModelIdForTier(
            modelId: String?,
            tier: AiKeyTier
        ): String {
            val normalized = normalizeTaggingModelId(modelId, tier)
            if (tier != AiKeyTier.FREE) return normalized
            return if (
                normalized.equals(MODEL_GEMINI_4_NEON, ignoreCase = true) ||
                normalized.equals(MODEL_GEMINI_4_CARBON, ignoreCase = true) ||
                normalized.equals(MODEL_GEMINI_4_HELIUM, ignoreCase = true) ||
                normalized.equals(MODEL_GEMINI_4_HYDROGEN, ignoreCase = true)
            ) {
                FREE_DEFAULT_AI_TAGGING_MODEL_ID
            } else {
                normalized
            }
        }
    }
}

/**
 * Global Channel 19 / Bandit Mode preferences persisted independently from DriverModeSilo
 * (Standard / Enthusiast profile switches never overwrite or reset these fields).
 */
data class BanditModePreferences(
    val banditModeEnabled: Boolean = DEFAULT_BANDIT_MODE_ENABLED,
    val banditCarAvatarEnabled: Boolean = DEFAULT_BANDIT_CAR_AVATAR_ENABLED,
    val banditAlertFlashesEnabled: Boolean = DEFAULT_BANDIT_ALERT_FLASHES_ENABLED,
    val banditVoicePromptsEnabled: Boolean = DEFAULT_BANDIT_VOICE_PROMPTS_ENABLED,
    val banditRogerBeepEnabled: Boolean = DEFAULT_BANDIT_ROGER_BEEP_ENABLED
) {
    val effectiveCarAvatarActive: Boolean
        get() = banditModeEnabled && banditCarAvatarEnabled

    val effectiveAlertFlashesActive: Boolean
        get() = banditModeEnabled && banditCarAvatarEnabled && banditAlertFlashesEnabled

    val effectiveVoicePromptsActive: Boolean
        get() = banditModeEnabled && banditVoicePromptsEnabled

    val effectiveRogerBeepActive: Boolean
        get() = banditModeEnabled && banditVoicePromptsEnabled && banditRogerBeepEnabled

    companion object {
        const val DEFAULT_BANDIT_MODE_ENABLED: Boolean = false
        const val DEFAULT_BANDIT_CAR_AVATAR_ENABLED: Boolean = true
        const val DEFAULT_BANDIT_ALERT_FLASHES_ENABLED: Boolean = true
        const val DEFAULT_BANDIT_VOICE_PROMPTS_ENABLED: Boolean = true
        const val DEFAULT_BANDIT_ROGER_BEEP_ENABLED: Boolean = true
    }
}

enum class RoadControlType(val label: String, val shortLabel: String) {
    STOP_SIGN("Stop Sign", "STOP"),
    TRAFFIC_LIGHT("Traffic Light", "SIGNAL");

    fun toggled(): RoadControlType = when (this) {
        STOP_SIGN -> TRAFFIC_LIGHT
        TRAFFIC_LIGHT -> STOP_SIGN
    }

    companion object {
        fun fromStorageName(raw: String?): RoadControlType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: STOP_SIGN
    }
}

enum class RoadControlStatus(val label: String) {
    CANDIDATE("Candidate"),
    CONFIRMED("Confirmed"),
    DISMISSED("Dismissed");

    companion object {
        fun fromStorageName(raw: String?): RoadControlStatus =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: CANDIDATE
    }
}

enum class RoadControlSource(val label: String) {
    LEARNED("Learned"),
    OSM("OSM"),
    USER_LOCKED("User Locked")
}

/**
 * Domain model representing a locally learned stop sign or traffic light intersection.
 */
data class LearnedRoadControl(
    val id: String,
    val controlType: RoadControlType,
    val latitude: Double,
    val longitude: Double,
    val headingDeg: Double? = null,
    val roadName: String? = null,
    val stopCount: Int = 1,
    val passThroughCount: Int = 0,
    val avgStopDurationMs: Long = 0L,
    val distinctTripCount: Int = 1,
    val status: RoadControlStatus = RoadControlStatus.CANDIDATE,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastSeenAtMs: Long = System.currentTimeMillis(),
    val userLocked: Boolean = false,
    val userDeleted: Boolean = false
)

/**
 * Cached regional OpenStreetMap intersection control node exposed for Heatmap review.
 */
data class CachedOsmRoadControl(
    val id: String,
    val controlType: RoadControlType,
    val latitude: Double,
    val longitude: Double,
    val roadName: String = ""
)

/**
 * Unified road-control pin displayed on the Heatmap when the Road Controls layer is toggled ON.
 */
data class HeatmapRoadControlPin(
    val id: String,
    val controlType: RoadControlType,
    val latitude: Double,
    val longitude: Double,
    val roadName: String = "",
    val source: RoadControlSource = RoadControlSource.LEARNED,
    val status: RoadControlStatus = RoadControlStatus.CONFIRMED,
    val stopCount: Int = 0,
    val passThroughCount: Int = 0,
    val distinctTripCount: Int = 0,
    val userLocked: Boolean = false,
    val headingDeg: Double? = null,
    val coLocatedCameraId: String? = null,
    val coLocatedCameraType: TrafficCameraType? = null,
    val isRlcMrcdMuted: Boolean = false,
    val isMrcdPromotedRlc: Boolean = false,
    val isDemotedFromRlc: Boolean = false,
    val mrcdPassCount: Int = 0
) {
    val totalPassCount: Int
        get() = (stopCount + passThroughCount).coerceAtLeast(distinctTripCount)

    val hasCoLocatedRlcCamera: Boolean
        get() = controlType == RoadControlType.TRAFFIC_LIGHT &&
            !coLocatedCameraId.isNullOrBlank() &&
            (coLocatedCameraType == TrafficCameraType.RED_LIGHT_CAMERA ||
                coLocatedCameraType == TrafficCameraType.COMBINED)
}

/**
 * Pure-JVM sidecar record persisted atomically in `filesDir/demoted_rlc_promotions.json`
 * when a driver demotes an `IDEA-01` MRCD-promoted Red-Light Camera back to a Traffic Light
 * (zero Room schema migration).
 */
data class DemotedRlcPromotionEntry(
    val nodeId: String,
    val latitude: Double,
    val longitude: Double,
    val demotedAtMs: Long = 0L
)

/**
 * Merged road control (confirmed learned node or non-suppressed cached OSM node) within the
 * active 0.5-mile route corridor or cruise heading cone.
 */
data class UpcomingRoadControl(
    val id: String,
    val controlType: RoadControlType,
    val latitude: Double,
    val longitude: Double,
    val distanceMeters: Int,
    val headingDeg: Double? = null,
    val roadName: String = "",
    val source: RoadControlSource = RoadControlSource.LEARNED,
    val status: RoadControlStatus = RoadControlStatus.CONFIRMED
) {
    val distanceMiles: Double get() = distanceMeters / 1609.344

    fun formattedDistance(): String = ThreatDistanceFormatter.formatDistanceMeters(distanceMeters.toDouble())
}

/**
 * Live and persisted synchronization state for the read-only regional road-control cache
 * (traffic lights and stop signs). Published reactively via `SettingsStore.roadControlCacheSyncState`.
 */
data class RoadControlCacheSyncState(
    val isSyncing: Boolean = false,
    val cachedTrafficLightCount: Int = 0,
    val cachedStopSignCount: Int = 0,
    val lastSyncEpochMs: Long = 0L,
    val lastProviderName: String? = null,
    val lastError: String? = null
) {
    val totalCachedCount: Int get() = cachedTrafficLightCount + cachedStopSignCount

    companion object {
        const val DEFAULT_WEEKLY_REFRESH_INTERVAL_MS: Long = 7L * 24L * 60L * 60L * 1_000L
        const val DEFAULT_WEEKLY_RETRY_COOLDOWN_MS: Long = 20L * 60L * 1_000L
    }
}

/**
 * Pure-JVM eligibility gate for automatic 7-day Wi-Fi regional road-control cache refreshes,
 * including a 20-minute retry cooldown (`SONNET-01`) and empty-cache recovery.
 */
fun shouldRunWeeklyRoadControlRefresh(
    lastSyncEpochMs: Long,
    nowMs: Long,
    weeklyWifiEnabled: Boolean,
    isWifiConnected: Boolean,
    showRoadControlsEnabled: Boolean,
    refreshIntervalMs: Long = RoadControlCacheSyncState.DEFAULT_WEEKLY_REFRESH_INTERVAL_MS,
    cachedNodeCount: Int = 1,
    lastAttemptEpochMs: Long = 0L,
    minRetryIntervalMs: Long = RoadControlCacheSyncState.DEFAULT_WEEKLY_RETRY_COOLDOWN_MS
): Boolean {
    if (!weeklyWifiEnabled || !isWifiConnected || !showRoadControlsEnabled) return false
    val safeCooldownMs = minRetryIntervalMs.coerceAtLeast(0L)
    if (lastAttemptEpochMs > 0L && nowMs >= lastAttemptEpochMs && (nowMs - lastAttemptEpochMs) < safeCooldownMs) {
        return false
    }
    if (cachedNodeCount <= 0) return true
    val safeInterval = refreshIntervalMs.coerceAtLeast(1L)
    if (lastSyncEpochMs <= 0L) return true
    if (nowMs < lastSyncEpochMs) return false
    return (nowMs - lastSyncEpochMs) >= safeInterval
}

/**
 * Pure-JVM builder unifying [RoadControlCacheSyncState] updates across foreground service and
 * ViewModel sync paths. Fail-closed: preserves previous cached counts and `lastSyncEpochMs`
 * whenever [success] is `false` or [effectiveNodes] is empty, and redacts error strings via
 * [redactSecrets].
 */
fun buildRoadControlSyncStateFromResult(
    previous: RoadControlCacheSyncState,
    success: Boolean,
    providerName: String?,
    errorMessage: String?,
    effectiveNodes: List<com.example.service.ExternalRoadControlNode>,
    nowMs: Long,
    redactSecrets: (String) -> String = { it }
): RoadControlCacheSyncState {
    val cleanProvider = providerName?.trim()?.takeIf { it.isNotEmpty() } ?: previous.lastProviderName
    if (success && effectiveNodes.isNotEmpty()) {
        var lightCount = 0
        var stopCount = 0
        for (i in effectiveNodes.indices) {
            when (effectiveNodes[i].controlType) {
                RoadControlType.TRAFFIC_LIGHT -> lightCount++
                RoadControlType.STOP_SIGN -> stopCount++
            }
        }
        return previous.copy(
            isSyncing = false,
            cachedTrafficLightCount = lightCount,
            cachedStopSignCount = stopCount,
            lastSyncEpochMs = nowMs,
            lastProviderName = cleanProvider,
            lastError = null
        )
    }
    val rawError = errorMessage?.trim()?.takeIf { it.isNotEmpty() }
        ?: if (success) "Road-control sync returned no nodes" else "Road-control sync failed"
    val safeError = redactSecrets(rawError).trim().takeIf { it.isNotEmpty() }
    return previous.copy(
        isSyncing = false,
        lastProviderName = cleanProvider,
        lastError = safeError
    )
}

/**
 * Persisted and live metadata for the direct regional OpenStreetMap Overpass camera cache
 * (Speed, Red-Light, and Combined camera counts, radius, weekly Wi-Fi auto-refresh, and sync timestamp).
 */
data class TrafficCameraDbStatus(
    val speedCameraCount: Int = 0,
    val redLightCameraCount: Int = 0,
    val combinedCameraCount: Int = 0,
    val totalCameraCount: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val cameraDownloadRadiusMi: Int = RadarHudSettings.DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI,
    val cameraWeeklyWifiAutoRefreshEnabled: Boolean = true,
    val isRefreshing: Boolean = false,
    val lastRefreshMessage: String? = null,
    val lastRefreshWasError: Boolean = false,
    val lastMirrorLabel: String? = null,
    val lastFailureSummary: String? = null
) {
    /** Total speed-enforcing cameras (Speed-only + Combined). */
    val effectiveSpeedCameraCount: Int get() = speedCameraCount + combinedCameraCount

    /** Total red-light-enforcing cameras (Red-Light-only + Combined). */
    val effectiveRedLightCameraCount: Int get() = redLightCameraCount + combinedCameraCount

    companion object {
        fun countsFromCameras(cameras: List<TrafficCamera>): TrafficCameraDbStatus {
            var speed = 0
            var redLight = 0
            var combined = 0
            for (cam in cameras) {
                when (cam.type) {
                    TrafficCameraType.SPEED_CAMERA -> speed++
                    TrafficCameraType.RED_LIGHT_CAMERA -> redLight++
                    TrafficCameraType.COMBINED -> combined++
                }
            }
            return TrafficCameraDbStatus(
                speedCameraCount = speed,
                redLightCameraCount = redLight,
                combinedCameraCount = combined,
                totalCameraCount = cameras.size
            )
        }
    }
}


