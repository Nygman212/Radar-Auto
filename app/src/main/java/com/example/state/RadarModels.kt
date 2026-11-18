package com.example.state

import android.location.Location

enum class RadarBand(val displayName: String) {
    KA("Ka"),
    K("K"),
    X("X"),
    LASER("Laser"),
    MRCD("MRCD"),
    POP("POP"),
    UNKNOWN("Radar")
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
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun formattedFrequency(): String {
        return when {
            band == RadarBand.LASER -> "LASER"
            frequencyGhz != null && frequencyGhz > 0.0 -> String.format(java.util.Locale.US, "%.3f GHz", frequencyGhz)
            else -> band.displayName
        }
    }
}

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
    val source: String = "SABRE"
)

data class ThreatBanner(
    val id: String,
    val title: String,
    val subtitle: String,
    val isRadar: Boolean,
    val isCritical: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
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
    STANDALONE_ACTIVE("Direct Feed"),
    ERROR("Error")
}

data class RouteDestination(
    val placeId: String,
    val name: String,
    val address: String,
    val lat: Double,
    val lng: Double
)

data class NavStepPreview(
    val instruction: String,
    val roadName: String,
    val distanceMeters: Int,
    val remainingMeters: Int,
    val remainingSeconds: Int
)

data class OpenRouteStep(
    val instruction: String,
    val roadName: String,
    val maneuverLat: Double,
    val maneuverLng: Double,
    val distanceMeters: Int,
    val durationSeconds: Int
)

data class OpenRoutePlan(
    val destination: RouteDestination,
    val points: List<LatLngPoint>,
    val steps: List<OpenRouteStep>,
    val totalDistanceMeters: Int,
    val totalDurationSeconds: Int
)

enum class FilterMode(val label: String) {
    ROUTE_CORRIDOR("Route Corridor"),
    CRUISE_CONE("Cruise Cone ±30°"),
    NO_FIX("Awaiting GPS")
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
    AUTO_ADAPTIVE("Auto (Day/Night)", "Auto", "Switches dark/daylight via headlights & time"),
    STEALTH_DARK("Night / Stealth Dark", "Night", "High-contrast obsidian radar cockpit style"),
    DAYLIGHT_CRISP("Daylight Crisp", "Daylight", "Bright Voyager road canvas for daytime glare"),
    STANDARD_STREET("Standard Street", "Street", "Detailed OpenStreetMap road & POI layer"),
    SATELLITE("Satellite Hybrid", "Satellite", "Aerial satellite imagery with crisp road label overlay"),
    TOPO_TERRAIN("Topographic Terrain", "Topo", "Topographic elevation contours & passes"),
    HIGHWAY_TRANSIT("Highway & Arteries", "Highway", "Emphasized trunk routes, ramps & corridors")
}

data class RadarHudSettings(
    val alertThresholdMiles: Float = 1.5f,
    val corridorWidthMeters: Float = 45.0f,
    val lookaheadMiles: Float = 5.0f,
    val sabrePollingIntervalSec: Int = 20,
    val useStandaloneSabreFallback: Boolean = true,
    val ttsEnabled: Boolean = true,
    val audioDuckingEnabled: Boolean = true,
    val preferredR8Address: String = "",
    val mapStyleMode: MapStyleMode = MapStyleMode.AUTO,
    val mapViewTheme: MapViewTheme = MapViewTheme.AUTO_ADAPTIVE,
    val autoAiR8ThreatSummary: Boolean = true,
    val autoLockoutsEnabled: Boolean = true,
    val lowSpeedQuietMph: Int = 25,
    val quietBelowSpeedLimit: Boolean = false,
    val showHeatmapLayer: Boolean = true,
    val showSabreHeatmapLayer: Boolean = true,
    val showWeatherRadarLayer: Boolean = false,
    val showAircraftLayer: Boolean = false
)

data class PairedBtDevice(
    val name: String,
    val address: String,
    val likelyUnidenR8: Boolean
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
    val rssiDbm: Int? = null
)

data class ActiveTripTelemetry(
    val isActive: Boolean = false,
    val startedAtMs: Long = 0L,
    val distanceMeters: Double = 0.0,
    val averageSpeedMph: Double = 0.0,
    val maxSpeedMph: Double = 0.0,
    val radarAlertsCount: Int = 0,
    val hazardAlertsCount: Int = 0,
    val destinationName: String? = null
) {
    val distanceMiles: Double get() = distanceMeters / 1609.344
    val totalAlerts: Int get() = radarAlertsCount + hazardAlertsCount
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
    val destinationName: String? = null
) {
    val totalAlerts: Int get() = radarAlertsCount + hazardAlertsCount
    val durationMinutes: Int get() = ((endedAtMs - startedAtMs).coerceAtLeast(0L) / 60_000L).toInt()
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

enum class RadarBandFilterGroup(
    val label: String,
    val bands: Set<RadarBand>
) {
    KA_BAND("Ka-Band", setOf(RadarBand.KA)),
    K_BAND("K-Band", setOf(RadarBand.K)),
    LASER("Laser", setOf(RadarBand.LASER)),
    MRCD_POP("MRCD / POP", setOf(RadarBand.MRCD, RadarBand.POP)),
    X_OTHER("X / Other", setOf(RadarBand.X, RadarBand.UNKNOWN));

    companion object {
        val ALL_BANDS: Set<RadarBand> = RadarBand.entries.toSet()
        val THREAT_BANDS: Set<RadarBand> = setOf(
            RadarBand.KA,
            RadarBand.LASER,
            RadarBand.MRCD,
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
    val aiTagged: Boolean = false
) {
    val isThreat: Boolean
        get() = if (tags.isNotEmpty()) {
            tags.any { it.isThreat }
        } else {
            band == RadarBand.KA || band == RadarBand.LASER || band == RadarBand.MRCD || band == RadarBand.POP
        }

    val threatWeight: Double
        get() {
            val base = when (band) {
                RadarBand.LASER -> 3.5
                RadarBand.KA -> 3.0
                RadarBand.MRCD, RadarBand.POP -> 2.4
                RadarBand.K -> if (tags.any { !it.isThreat }) 0.45 else 1.2
                RadarBand.X, RadarBand.UNKNOWN -> 0.5
            }
            val bonus = (if (isInstantOn) 1.0 else 0.0) +
                (if (sabreCorroborated) 1.2 else 0.0) +
                (if (peakBars >= 6) 0.5 else 0.0)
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
    val frequencyToleranceGhz: Double = 0.008,
    val bearingDeg: Double? = null,
    val roadName: String = "",
    val isAutoLearned: Boolean = false,
    val passCount: Int = 1,
    val enabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis()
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
    val isLikelyLawEnforcementOrbit: Boolean = false
)

data class LatLngPoint(
    val lat: Double,
    val lng: Double
)

fun Location.toLatLngPoint(): LatLngPoint = LatLngPoint(latitude, longitude)
