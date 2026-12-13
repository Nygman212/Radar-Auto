package com.example.state

import com.example.audio.AlertAudioManager
import com.example.heatmap.EnforcementRiskEngine
import com.example.overlays.ProximityRingStyle
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.sabre.AheadFilter
import com.example.service.VoiceAlertPolicy
import com.example.uniden.RadarSignalIntelligence
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Standardized distance formatter shared across the Top-Right Priority Alert Card,
 * Bottom-Right Telemetry Footer, RISK engine factors, map markers, and Phone Cockpit.
 *
 * Rule:
 * - Strictly under 1,000 ft  -> feet ("<N> ft", e.g., "850 ft")
 * - At or above 1,000 ft     -> miles with 0.1 mi precision ("<X.X> mi", e.g., "0.2 mi", "1.4 mi")
 */
object ThreatDistanceFormatter {
    const val FEET_PER_METER: Double = 3.2808399
    const val METERS_PER_MILE: Double = 1_609.344
    const val FEET_PER_MILE: Double = 5_280.0
    const val FEET_TO_MILES_THRESHOLD_FEET: Int = 1_000

    fun metersToFeet(distanceMeters: Double): Int {
        if (!distanceMeters.isFinite()) return 0
        return (distanceMeters.coerceAtLeast(0.0) * FEET_PER_METER).roundToInt().coerceAtLeast(0)
    }

    fun formatDistanceFeet(distanceFeet: Int): String {
        val safeFeet = distanceFeet.coerceAtLeast(0)
        return if (safeFeet < FEET_TO_MILES_THRESHOLD_FEET) {
            "$safeFeet ft"
        } else {
            val miles = (safeFeet.toDouble() / FEET_PER_MILE).coerceAtLeast(0.2)
            String.format(Locale.US, "%.1f mi", miles)
        }
    }

    fun formatDistanceMeters(distanceMeters: Double): String {
        if (!distanceMeters.isFinite()) return "0 ft"
        val safeMeters = distanceMeters.coerceAtLeast(0.0)
        val feet = metersToFeet(safeMeters)
        return if (feet < FEET_TO_MILES_THRESHOLD_FEET) {
            "$feet ft"
        } else {
            val miles = (safeMeters / METERS_PER_MILE).coerceAtLeast(0.2)
            String.format(Locale.US, "%.1f mi", miles)
        }
    }

    fun formatDistanceMiles(distanceMiles: Double): String {
        if (!distanceMiles.isFinite()) return "0 ft"
        return formatDistanceMeters(distanceMiles.coerceAtLeast(0.0) * METERS_PER_MILE)
    }

    fun formatSpokenDistanceMeters(distanceMeters: Double): String {
        if (!distanceMeters.isFinite()) return "ahead"
        val safeMeters = distanceMeters.coerceAtLeast(0.0)
        val feet = metersToFeet(safeMeters)
        return if (feet < FEET_TO_MILES_THRESHOLD_FEET) {
            val roundedFeet = ((feet + 25) / 50 * 50).coerceAtLeast(50)
            "$roundedFeet feet"
        } else {
            val miles = (safeMeters / METERS_PER_MILE).coerceAtLeast(0.2)
            val formatted = String.format(Locale.US, "%.1f", miles)
            val unit = if (formatted == "1.0") "mile" else "miles"
            "$formatted $unit"
        }
    }
}

/**
 * Priority ranking tiers for the single unified HUD alert container:
 * Active Radar (4) > Live Waze Police (3) > Road Hazard (2) > Historical Hotspot (1).
 */
enum class ActiveThreatCategory(
    val priorityRank: Int,
    val badgeLabel: String
) {
    RADAR(priorityRank = 4, badgeLabel = "RADAR"),
    POLICE(priorityRank = 3, badgeLabel = "POLICE"),
    HAZARD(priorityRank = 2, badgeLabel = "HAZARD"),
    HOTSPOT(priorityRank = 1, badgeLabel = "HOTSPOT")
}

/**
 * Explicit data source attribution rendered in the bottom-right telemetry footer and
 * Priority Alert Card context subtitle when no active Uniden R8 radar lock is present.
 */
enum class ActiveThreatSource(
    val footerTag: String,
    val attributionLabel: String
) {
    UNIDEN_R8(footerTag = "RADAR", attributionLabel = "Uniden R8"),
    WAZE(footerTag = "WAZE", attributionLabel = "Confirmed by Waze"),
    TOMTOM(footerTag = "TOMTOM", attributionLabel = "Confirmed by TomTom"),
    HEATMAP(footerTag = "HEATMAP", attributionLabel = "Recorded Hotspot")
}

/**
 * Explicit mute reason classification for active radar alerts.
 * Guarantees every muted radar alert carries a specific reason (never bare `"MUTED"`),
 * with `LOCKOUT` strictly taking precedence over `UNDER_SPEED_LIMIT` (`<= LIMIT`).
 */
enum class RadarMuteReason(
    val shortTag: String,
    val badgeLabel: String
) {
    LOCKOUT(shortTag = "LOCKOUT", badgeLabel = "MUTED · LOCKOUT"),
    GPS_LOSS(shortTag = "GPS LOSS", badgeLabel = "MUTED · GPS LOSS"),
    UNDER_SPEED_LIMIT(shortTag = "<= LIMIT", badgeLabel = "MUTED · <= LIMIT"),
    LOW_SPEED(shortTag = "LOW SPEED", badgeLabel = "MUTED · LOW SPEED"),
    BSM(shortTag = "BSM", badgeLabel = "MUTED · BSM"),
    MANUAL(shortTag = "MANUAL", badgeLabel = "MUTED · MANUAL"),
    AUTO_MUTE(shortTag = "AUTO-MUTE", badgeLabel = "MUTED · AUTO-MUTE"),
    LOW_BAR(shortTag = "LOW BAR", badgeLabel = "MUTED · LOW BAR"),
    REAR_FILTER(shortTag = "REAR", badgeLabel = "MUTED · REAR"),
    BAND_SILENT(shortTag = "SILENT BAND", badgeLabel = "MUTED · SILENT BAND"),
    DETECTOR_MUTED(shortTag = "DETECTOR", badgeLabel = "MUTED · DETECTOR");

    /**
     * True for mute/suppression states that are scoped strictly to an active radar encounter
     * and must clear immediately once all active bogeys expire (preserving explicit manual user
     * mute and GPS dead-zone mute independently).
     */
    val isAlertScoped: Boolean
        get() = when (this) {
            LOCKOUT,
            UNDER_SPEED_LIMIT,
            LOW_SPEED,
            BSM,
            AUTO_MUTE,
            LOW_BAR,
            REAR_FILTER,
            BAND_SILENT,
            DETECTOR_MUTED -> true
            MANUAL,
            GPS_LOSS -> false
        }

    companion object {
        /**
         * Resolves an explicit [RadarMuteReason] from suppression metadata, giving `LOCKOUT`
         * strict display precedence over `<= LIMIT` and ensuring muted alerts never fall back
         * to bare `"MUTED"`.
         */
        fun resolve(
            rawReason: String? = null,
            isLockedOut: Boolean = false,
            isGpsLossMuted: Boolean = false,
            isUnderSpeedLimit: Boolean = false,
            isLowSpeedMuted: Boolean = false,
            isBsmMuted: Boolean = false,
            isManualMuted: Boolean = false,
            isTimedAutoMuted: Boolean = false,
            isRearFiltered: Boolean = false,
            lowLevelSilentReason: String? = null,
            isDetectorHardwareMuted: Boolean = false
        ): RadarMuteReason? {
            val norm = rawReason?.trim()?.uppercase(Locale.US).orEmpty()
            return when {
                isLockedOut ||
                    norm.contains("LOCKOUT") ||
                    norm.contains("LOCKED OUT") ||
                    norm.contains("AUTO-MUTE ZONE") ||
                    norm.contains("AUTO MUTE ZONE") -> LOCKOUT
                isGpsLossMuted ||
                    norm.contains("GPS LOSS") ||
                    norm.contains("GPS DEAD") ||
                    norm.contains("DEAD ZONE") -> GPS_LOSS
                isBsmMuted || norm.contains("BSM") -> BSM
                isManualMuted ||
                    norm.contains("MANUAL") ||
                    norm.contains("INSTANT MUTE") ||
                    norm.contains("TAP MUTE") -> MANUAL
                isUnderSpeedLimit ||
                    norm.contains("<=") ||
                    norm.contains("LIMIT") ||
                    norm.contains("MARGIN") -> UNDER_SPEED_LIMIT
                isLowSpeedMuted ||
                    norm.contains("LOW-SPEED") ||
                    norm.contains("LOW SPEED") ||
                    norm.contains("LOW SPD") ||
                    (norm.contains("QUIET") && norm.contains("<") && !norm.contains("<=")) -> LOW_SPEED
                isRearFiltered || norm.contains("REAR") -> REAR_FILTER
                !lowLevelSilentReason.isNullOrBlank() ||
                    norm.contains("LOW-LEVEL") ||
                    norm.contains("LOW LEVEL") ||
                    norm.contains("LOW BAR") ||
                    norm.contains("LOW SIGNAL") -> {
                    val lowNorm = (lowLevelSilentReason ?: rawReason).orEmpty().uppercase(Locale.US)
                    if (lowNorm.contains("X-BAND") || lowNorm.contains("K-BAND") || lowNorm.contains("SILENT BAND")) {
                        BAND_SILENT
                    } else {
                        LOW_BAR
                    }
                }
                norm.contains("SILENT X") || norm.contains("SILENT K") || norm.contains("SILENT BAND") -> BAND_SILENT
                isTimedAutoMuted || norm.contains("AUTO-MUTE") || norm.contains("AUTO MUTE") -> AUTO_MUTE
                isDetectorHardwareMuted || norm.contains("DETECTOR") -> DETECTOR_MUTED
                norm.isNotEmpty() -> MANUAL
                else -> null
            }
        }
    }
}

data class ActiveThreatItem(
    val id: String,
    val category: ActiveThreatCategory,
    val badgeLabel: String,
    val shortLabel: String,
    val primaryHeader: String,
    val contextSubtitle: String,
    val source: ActiveThreatSource,
    val distanceMeters: Double? = null,
    val distanceFeet: Int? = null,
    val distanceMiles: Double? = null,
    val formattedDistance: String? = null,
    val isRadar: Boolean = false,
    val isSabreAlert: Boolean = false,
    val isHotspot: Boolean = false,
    val isTrafficJam: Boolean = false,
    val isSilent: Boolean = false,
    val isMuted: Boolean = false,
    val muteReason: RadarMuteReason? = null,
    val muteReasonLabel: String? = null,
    val isCritical: Boolean = false,
    val isCorrelatedThreat: Boolean = false,
    val sabreAlertType: SabreAlertType? = null,
    val radarBand: RadarBand? = null,
    val radarFrequencyGhz: Double? = null,
    val radarSignalBars: Int = 0,
    val radarMaxBars: Int = 8,
    val radarDirection: RadarDirection? = null,
    val radarGunFamily: String? = null,
    val mutedRemainingSeconds: Int = 0,
    val isInstantOnHit: Boolean = false,
    val isGhostTail: Boolean = false,
    val ghostTailRemainingSec: Int = 0
)

/**
 * Single source of truth driving:
 * 1) Top-Right Unified Priority Alert Card (maxHeight = 84dp + "+N MORE" badge)
 * 2) Bottom-Right Telemetry Footer (exact same distance, units, and WAZE/TOMTOM attribution)
 * 3) Bottom-Left RISK circular badge & Phone Cockpit EnforcementRiskGaugeCard
 */
data class ActiveThreatUiState(
    val primaryThreat: ActiveThreatItem? = null,
    val rankedThreats: List<ActiveThreatItem> = emptyList(),
    val additionalThreatsCount: Int = 0,
    val hasActiveRadarLock: Boolean = false,
    val isPrimaryRadarMuted: Boolean = false,
    val primaryRadarMuteReason: RadarMuteReason? = null,
    val primaryRadarMuteLabel: String? = null,
    val enforcementRisk: EnforcementRiskState = EnforcementRiskState(),
    val updatedAtMs: Long = 0L
) {
    /**
     * Returns an idle radar snapshot preserving any non-radar threats while immediately clearing
     * active radar lock and all alert-scoped mute badges when active bogeys expire.
     */
    fun withoutActiveRadar(nowMs: Long = System.currentTimeMillis()): ActiveThreatUiState {
        val remaining = rankedThreats.filterNot { it.isRadar }
        return copy(
            primaryThreat = remaining.firstOrNull(),
            rankedThreats = remaining,
            additionalThreatsCount = (remaining.size - 1).coerceAtLeast(0),
            hasActiveRadarLock = false,
            isPrimaryRadarMuted = false,
            primaryRadarMuteReason = null,
            primaryRadarMuteLabel = null,
            updatedAtMs = nowMs
        )
    }
}

/**
 * Pure, deterministic resolver that computes distances once, ranks all active threats by
 * severity tier then proximity, strips duplicate copy, and computes the synchronized
 * [EnforcementRiskState] from the exact same threat list.
 */
object ActiveThreatResolver {

    private const val TRAFFIC_INCIDENT_DUPLICATE_RADIUS_M = 250.0
    private const val OPPOSITE_DIRECTION_BEARING_THRESHOLD_DEG = 120.0

    /**
     * Canonical distance calculation (in meters) used across the Top Priority Alert Card,
     * Enforcement Risk Engine, and Ahead on My Road alert cards so identical threats never show
     * conflicting distances.
     */
    fun computeAlertDistanceMeters(alert: RoadAlert, carPoint: LatLngPoint?): Double {
        return if (carPoint != null) {
            AheadFilter.haversineMeters(carPoint, LatLngPoint(alert.lat, alert.lng)).coerceAtLeast(0.0)
        } else {
            alert.distanceMiles.coerceAtLeast(0.0) * ThreatDistanceFormatter.METERS_PER_MILE
        }
    }

    fun synchronizeAlertDistance(alert: RoadAlert, carPoint: LatLngPoint?): RoadAlert {
        val distMeters = computeAlertDistanceMeters(alert, carPoint)
        val distMiles = distMeters / ThreatDistanceFormatter.METERS_PER_MILE
        return if (kotlin.math.abs(alert.distanceMiles - distMiles) < 1e-7) {
            alert
        } else {
            alert.copy(distanceMiles = distMiles)
        }
    }

    fun synchronizeAlerts(alerts: List<RoadAlert>, carPoint: LatLngPoint?): List<RoadAlert> {
        if (alerts.isEmpty()) return emptyList()
        return alerts
            .map { synchronizeAlertDistance(it, carPoint) }
            .sortedBy { it.distanceMiles }
    }

    fun resolve(
        carPoint: LatLngPoint?,
        carHeadingDeg: Double?,
        activeRadar: UnidenAlert?,
        aheadAlerts: List<RoadAlert>,
        dismissedAlertIds: Set<String>,
        dismissedHotspotIds: Set<String>,
        trafficIncidents: List<TrafficIncident>,
        upcomingHotspot: UpcomingHotspotAlert?,
        clusters: List<HeatMapCluster>,
        recentR8Telemetry: List<R8TelemetryRecord>,
        aircraftTargets: List<AircraftTarget>,
        routePoints: List<LatLngPoint>,
        speedMph: Double,
        speedLimitMph: Int?,
        alertThresholdMiles: Double,
        settings: RadarHudSettings,
        mutedRemainingProvider: (id: String, isRadar: Boolean) -> Int = { _, _ -> 0 },
        nowMs: Long = System.currentTimeMillis(),
        rfSuppressionReason: String? = RadarAppState.activeAlertSuppressionReason.value,
        isGpsLossMuted: Boolean = RadarAppState.isGpsLossRadarMuteActive(),
        isDetectorMutedFlag: Boolean = RadarAppState.r8Muted.value
    ): ActiveThreatUiState {
        val candidates = mutableListOf<ActiveThreatItem>()

        // 1. Synchronize distances once for all forward Waze/SABRE alerts (auto-dismissing passed hazards > 150 ft)
        val normalizedAheadAlerts = aheadAlerts
            .filterNot { alert ->
                alert.id in dismissedAlertIds ||
                    (ZoneLabelBadgeOverlay.isHazardAlertType(alert.type) &&
                        ProximityRingStyle.isEventPassedBeyondFeet(
                            eventLat = alert.lat,
                            eventLng = alert.lng,
                            carPoint = carPoint,
                            carHeadingDeg = carHeadingDeg,
                            routePoints = routePoints
                        ))
            }
            .map { alert ->
                val synced = synchronizeAlertDistance(alert, carPoint)
                val distMeters = synced.distanceMiles * ThreatDistanceFormatter.METERS_PER_MILE
                synced to distMeters
            }
            .sortedBy { it.second }

        val synchronizedAlertsForRisk = normalizedAheadAlerts.map { it.first }

        // 2. Active Uniden R8 Radar Lock (Priority Tier 4) — strictly ignoring isJunked bogeys
        val cleanActiveRadar = activeRadar?.takeUnless { it.isJunked }
        val hasActiveRadarLock = cleanActiveRadar != null
        if (cleanActiveRadar != null) {
            val bandPrefix = when (cleanActiveRadar.band) {
                RadarBand.KA -> "Ka"
                RadarBand.K -> "K"
                RadarBand.X -> "X"
                RadarBand.LASER -> "LASER"
                RadarBand.MRCD -> "MRCD"
                RadarBand.GATSO -> "Gatso"
                RadarBand.POP -> "POP"
                RadarBand.UNKNOWN -> "Radar"
            }
            val validRadarFreqGhz = sanitizeFrequencyGhzForBand(cleanActiveRadar.band, cleanActiveRadar.frequencyGhz)
            val primaryHeader = when {
                cleanActiveRadar.band == RadarBand.LASER -> "LASER DETECTED"
                validRadarFreqGhz != null ->
                    "$bandPrefix ${String.format(Locale.US, "%.3f GHz", validRadarFreqGhz)}"
                else -> "$bandPrefix Radar"
            }
            val gunFamily = RadarSignalIntelligence.identifyGunFamilyHint(
                band = cleanActiveRadar.band,
                frequencyGhz = cleanActiveRadar.frequencyGhz
            )
            val dirLabel = when (cleanActiveRadar.direction) {
                RadarDirection.FRONT -> "Front"
                RadarDirection.REAR -> "Rear"
                RadarDirection.SIDE -> "Side"
                RadarDirection.UNKNOWN -> null
            }
            val mutedSec = mutedRemainingProvider(cleanActiveRadar.id, true)
            val lowLevelSilentReason = LowLevelAlertPolicy.silentReasonForRadar(
                alert = cleanActiveRadar,
                settings = settings,
                isInstantOn = cleanActiveRadar.isInstantOnHit
            )
            val overSpeedLimitNow = VoiceAlertPolicy.isOverSpeedLimitThreshold(
                currentSpeedMph = speedMph,
                speedLimitMph = speedLimitMph,
                settings = settings
            )
            val dynamicUnderSpeedLimit = !overSpeedLimitNow && (
                AlertAudioManager.shouldMuteAllAudioForSpeedLimit(
                    settings = settings,
                    currentSpeedMph = speedMph,
                    speedLimitMph = speedLimitMph
                ) || (
                    settings.quietBelowSpeedLimit &&
                        (cleanActiveRadar.band == RadarBand.K || cleanActiveRadar.band == RadarBand.X) &&
                        speedLimitMph != null &&
                        speedLimitMph > 0 &&
                        !SpeedLimitEvaluator.isOverPostedLimit(speedMph, speedLimitMph)
                    )
                )
            val dynamicLowSpeed = !overSpeedLimitNow &&
                (cleanActiveRadar.band == RadarBand.K || cleanActiveRadar.band == RadarBand.X) &&
                settings.lowSpeedQuietMph > 0 &&
                speedMph < settings.lowSpeedQuietMph
            // Drop any stale <= LIMIT / Quiet suppression string once vehicle exceeds the posted limit
            val sanitizedRfReason = rfSuppressionReason?.takeIf { raw ->
                val norm = raw.uppercase(Locale.US)
                val isStaleSpeedLimitReason = overSpeedLimitNow &&
                    (norm.contains("<=") || norm.contains("LIMIT") || norm.contains("MARGIN") || norm.contains("QUIET")) &&
                    !norm.contains("LOCKOUT") &&
                    !norm.contains("MANUAL")
                !isStaleSpeedLimitReason
            }
            val resolvedMuteReason = RadarMuteReason.resolve(
                rawReason = sanitizedRfReason,
                isLockedOut = false,
                isGpsLossMuted = isGpsLossMuted,
                isUnderSpeedLimit = dynamicUnderSpeedLimit,
                isLowSpeedMuted = dynamicLowSpeed,
                isManualMuted = mutedSec > 0,
                isRearFiltered = !overSpeedLimitNow && VoiceAlertPolicy.shouldSuppressRearRadarVoice(cleanActiveRadar),
                lowLevelSilentReason = if (overSpeedLimitNow) null else lowLevelSilentReason,
                isDetectorHardwareMuted = cleanActiveRadar.isMuted || isDetectorMutedFlag
            )
            val isRadarMuted = resolvedMuteReason != null
            val isRadarSilent = cleanActiveRadar.isGhostTail || isRadarMuted
            val maxBars = cleanActiveRadar.maxBars.coerceAtLeast(1)
            val contextSubtitle = buildList {
                if (cleanActiveRadar.isGhostTail) add("IO Hold")
                if (dirLabel != null) add(dirLabel)
                if (!gunFamily.isNullOrBlank()) add(gunFamily)
                if (cleanActiveRadar.signalBars > 0) {
                    val label = if (cleanActiveRadar.isGhostTail) "Peak" else "Signal"
                    add("$label ${cleanActiveRadar.signalBars}/$maxBars")
                }
                if (cleanActiveRadar.isCorrelatedThreat) add("Confirmed Threat")
            }.joinToString(" • ").ifBlank { "Uniden R8 Active" }

            val shortLabel = when {
                cleanActiveRadar.band == RadarBand.LASER -> "Laser"
                validRadarFreqGhz != null ->
                    "$bandPrefix ${String.format(Locale.US, "%.1f", validRadarFreqGhz)}"
                else -> cleanActiveRadar.band.displayName
            }

            candidates.add(
                ActiveThreatItem(
                    id = cleanActiveRadar.id,
                    category = ActiveThreatCategory.RADAR,
                    badgeLabel = ActiveThreatCategory.RADAR.badgeLabel,
                    shortLabel = shortLabel,
                    primaryHeader = primaryHeader,
                    contextSubtitle = contextSubtitle,
                    source = ActiveThreatSource.UNIDEN_R8,
                    distanceMeters = 0.0,
                    distanceFeet = 0,
                    distanceMiles = 0.0,
                    formattedDistance = null,
                    isRadar = true,
                    isSilent = isRadarSilent,
                    isMuted = isRadarMuted,
                    muteReason = resolvedMuteReason,
                    muteReasonLabel = resolvedMuteReason?.badgeLabel,
                    isCritical = !isRadarMuted && (
                        cleanActiveRadar.isGhostTail ||
                            cleanActiveRadar.isInstantOnHit ||
                            cleanActiveRadar.isCorrelatedThreat ||
                            cleanActiveRadar.band == RadarBand.LASER ||
                            cleanActiveRadar.band == RadarBand.KA ||
                            cleanActiveRadar.signalBars >= 5
                        ),
                    isCorrelatedThreat = cleanActiveRadar.isCorrelatedThreat,
                    radarBand = cleanActiveRadar.band,
                    radarFrequencyGhz = validRadarFreqGhz,
                    radarSignalBars = cleanActiveRadar.signalBars,
                    radarMaxBars = maxBars,
                    radarDirection = cleanActiveRadar.direction,
                    radarGunFamily = gunFamily,
                    mutedRemainingSeconds = mutedSec,
                    isInstantOnHit = cleanActiveRadar.isInstantOnHit,
                    isGhostTail = cleanActiveRadar.isGhostTail,
                    ghostTailRemainingSec = cleanActiveRadar.ghostTailRemainingSec
                )
            )
        }

        // 3. Live Waze / SABRE Police (Priority Tier 3) and Road Hazards (Priority Tier 2)
        val withinRangeAlerts = normalizedAheadAlerts.filter { (alert, _) ->
            alert.distanceMiles <= alertThresholdMiles
        }
        withinRangeAlerts.forEach { (alert, distMeters) ->
            val distFeet = ThreatDistanceFormatter.metersToFeet(distMeters)
            val formattedDist = ThreatDistanceFormatter.formatDistanceMeters(distMeters)
            val isPoliceTier = alert.type == SabreAlertType.POLICE ||
                alert.type == SabreAlertType.SPEED_TRAP ||
                alert.type == SabreAlertType.CAMERA
            val category = if (isPoliceTier) {
                ActiveThreatCategory.POLICE
            } else {
                ActiveThreatCategory.HAZARD
            }
            val source = resolveSourceForAlert(alert)
            val isJam = LowLevelAlertPolicy.isTrafficJamAlert(alert)
            val lowLevelSilent = LowLevelAlertPolicy.silentReasonForSabre(alert, settings) != null
            val speedQuiet = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(speedMph, speedLimitMph, settings)
            val underLimitMuted = AlertAudioManager.shouldMuteAllAudioForSpeedLimit(
                settings = settings,
                currentSpeedMph = speedMph,
                speedLimitMph = speedLimitMph
            )
            val mutedSec = mutedRemainingProvider(alert.id, false)
            val isSilent = isJam || lowLevelSilent || speedQuiet || underLimitMuted || mutedSec > 0

            val cleanTitleBase = resolveCleanPrimaryTitleBase(alert, isJam)
            val primaryHeader = "$cleanTitleBase • $formattedDist"
            val contextSubtitle = buildDirectionalSourceContext(
                alert = alert,
                source = source,
                carHeadingDeg = carHeadingDeg,
                isJam = isJam
            )

            candidates.add(
                ActiveThreatItem(
                    id = alert.id,
                    category = category,
                    badgeLabel = category.badgeLabel,
                    shortLabel = cleanTitleBase,
                    primaryHeader = primaryHeader,
                    contextSubtitle = contextSubtitle,
                    source = source,
                    distanceMeters = distMeters,
                    distanceFeet = distFeet,
                    distanceMiles = alert.distanceMiles,
                    formattedDistance = formattedDist,
                    isSabreAlert = true,
                    isTrafficJam = isJam,
                    isSilent = isSilent,
                    isCritical = !isSilent && (isPoliceTier || distFeet < ThreatDistanceFormatter.FEET_TO_MILES_THRESHOLD_FEET),
                    sabreAlertType = alert.type,
                    mutedRemainingSeconds = mutedSec
                )
            )
        }

        // 4. TomTom Corridor Traffic Incidents (Priority Tier 2 — deduplicated against Waze alerts)
        if (carPoint != null && trafficIncidents.isNotEmpty()) {
            val alertThresholdMeters = alertThresholdMiles * ThreatDistanceFormatter.METERS_PER_MILE
            trafficIncidents
                .filterNot { incident ->
                    incident.id in dismissedAlertIds ||
                        ProximityRingStyle.isEventPassedBeyondFeet(
                            eventLat = incident.lat,
                            eventLng = incident.lng,
                            carPoint = carPoint,
                            carHeadingDeg = carHeadingDeg,
                            routePoints = routePoints
                        )
                }
                .forEach { incident ->
                    val distMeters = AheadFilter.haversineMeters(
                        carPoint,
                        LatLngPoint(incident.lat, incident.lng)
                    )
                    if (distMeters > alertThresholdMeters) return@forEach
                    if (carHeadingDeg != null && !VoiceAlertPolicy.isPointAheadOfVehicle(
                            carLat = carPoint.lat,
                            carLng = carPoint.lng,
                            bearingDeg = carHeadingDeg,
                            targetLat = incident.lat,
                            targetLng = incident.lng
                        )
                    ) {
                        return@forEach
                    }
                    val duplicatedByWaze = withinRangeAlerts.any { (alert, _) ->
                        AheadFilter.haversineMeters(
                            LatLngPoint(alert.lat, alert.lng),
                            LatLngPoint(incident.lat, incident.lng)
                        ) <= TRAFFIC_INCIDENT_DUPLICATE_RADIUS_M
                    }
                    if (duplicatedByWaze) return@forEach

                    val distFeet = ThreatDistanceFormatter.metersToFeet(distMeters)
                    val distMiles = distMeters / ThreatDistanceFormatter.METERS_PER_MILE
                    val formattedDist = ThreatDistanceFormatter.formatDistanceMeters(distMeters)
                    val isJam = incident.category == TrafficIncidentCategory.JAM
                    val cleanTitle = if (isJam) "Heavy Traffic" else incident.category.label
                    val rawSubtitle = incident.description.trim().ifBlank {
                        incident.roadNumber.takeIf { it.isNotBlank() }?.let { "on $it" }.orEmpty()
                    }
                    val contextSubtitle = sanitizeWazeAlertDescriptorSubtitle(
                        rawText = rawSubtitle,
                        primaryHeaderOrLabel = cleanTitle
                    )

                    candidates.add(
                        ActiveThreatItem(
                            id = incident.id,
                            category = ActiveThreatCategory.HAZARD,
                            badgeLabel = ActiveThreatCategory.HAZARD.badgeLabel,
                            shortLabel = cleanTitle,
                            primaryHeader = "$cleanTitle • $formattedDist",
                            contextSubtitle = contextSubtitle,
                            source = ActiveThreatSource.TOMTOM,
                            distanceMeters = distMeters,
                            distanceFeet = distFeet,
                            distanceMiles = distMiles,
                            formattedDistance = formattedDist,
                            isSabreAlert = false,
                            isTrafficJam = isJam,
                            isSilent = isJam || !incident.isCritical,
                            isCritical = !isJam && incident.isCritical,
                            sabreAlertType = if (incident.category == TrafficIncidentCategory.ACCIDENT) {
                                SabreAlertType.ACCIDENT
                            } else {
                                SabreAlertType.HAZARD
                            }
                        )
                    )
                }
        }

        // 5. Historical Heatmap Hotspot (Priority Tier 1)
        if (upcomingHotspot != null && upcomingHotspot.cluster.dominantBand != RadarBand.UNKNOWN) {
            val hotspotId = "hotspot_${upcomingHotspot.cluster.id}"
            if (hotspotId !in dismissedHotspotIds) {
                val distMeters = upcomingHotspot.distanceMeters.coerceAtLeast(0.0)
                val distFeet = ThreatDistanceFormatter.metersToFeet(distMeters)
                val distMiles = distMeters / ThreatDistanceFormatter.METERS_PER_MILE
                val formattedDist = ThreatDistanceFormatter.formatDistanceMeters(distMeters)
                val cluster = upcomingHotspot.cluster
                val validFreqGhz = sanitizeFrequencyGhzForBand(cluster.dominantBand, cluster.dominantFrequencyGhz)
                val freqHint = validFreqGhz?.let {
                    String.format(Locale.US, " %.1f GHz", it)
                }.orEmpty()
                val roadHint = cluster.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                val contextSubtitle = "${cluster.dominantBand.displayName}$freqHint (${cluster.encounterCount} prior)$roadHint"

                candidates.add(
                    ActiveThreatItem(
                        id = hotspotId,
                        category = ActiveThreatCategory.HOTSPOT,
                        badgeLabel = ActiveThreatCategory.HOTSPOT.badgeLabel,
                        shortLabel = "Hotspot",
                        primaryHeader = "Hotspot • $formattedDist",
                        contextSubtitle = contextSubtitle,
                        source = ActiveThreatSource.HEATMAP,
                        distanceMeters = distMeters,
                        distanceFeet = distFeet,
                        distanceMiles = distMiles,
                        formattedDistance = formattedDist,
                        isHotspot = true,
                        isSilent = true,
                        isCritical = false
                    )
                )
            }
        }

        // Deterministic sort: Severity Tier DESC -> Distance ASC -> Stable ID
        val ranked = candidates.sortedWith(
            compareByDescending<ActiveThreatItem> { it.category.priorityRank }
                .thenBy { it.distanceMeters ?: Double.MAX_VALUE }
                .thenBy { it.id }
        )

        // Synchronized Enforcement Risk computed from the exact same threat list & distances
        val riskState = if (settings.riskScoreEnabled) {
            EnforcementRiskEngine.computeRiskState(
                carPoint = carPoint,
                clusters = clusters,
                aheadAlerts = synchronizedAlertsForRisk,
                activeRadar = cleanActiveRadar,
                recentR8Telemetry = recentR8Telemetry,
                aircraftTargets = aircraftTargets,
                nowMs = nowMs,
                routePoints = routePoints,
                vehicleBearingDeg = carHeadingDeg
            )
        } else {
            EnforcementRiskState(updatedAtMs = nowMs)
        }

        val primaryThreat = ranked.firstOrNull()
        val primaryRadar = primaryThreat?.takeIf { it.isRadar }
        return ActiveThreatUiState(
            primaryThreat = primaryThreat,
            rankedThreats = ranked,
            additionalThreatsCount = (ranked.size - 1).coerceAtLeast(0),
            hasActiveRadarLock = hasActiveRadarLock,
            isPrimaryRadarMuted = primaryRadar?.isMuted == true,
            primaryRadarMuteReason = primaryRadar?.muteReason,
            primaryRadarMuteLabel = primaryRadar?.muteReasonLabel,
            enforcementRisk = riskState,
            updatedAtMs = nowMs
        )
    }

    private val REDUNDANT_WAZE_DESCRIPTOR_REGEX = Regex(
        """(?i)\b(?:confirmed\s+by\s+(?:waze|tomtom)|reported\s+by\s+(?:waze|tomtom)|(?:waze|tomtom)\s+traffic|(?:waze|tomtom)|(?:same|opposite|both)\s+(?:direction|directions|side|lane|lanes)|silent\s+hazard|crowd\s+report)\b"""
    )
    private val LEADING_CATEGORY_PREFIX_REGEX = Regex(
        """(?i)^(?:police|hazard|road\s+hazard|alert|warning|report)\s*(?:[:\-–—•|]|\()\s*"""
    )

    /**
     * Strips redundant source and directional fluff from Waze/crowd alert subtitles
     * (`"Confirmed by Waze"`, `"Waze"`, `"Same Direction"`, `"Opposite Direction"`,
     * `"Opposite Side"`, `"Silent Hazard"`, and any dangling `"•"` separators), returning ONLY a
     * brief actionable subtype (e.g., `"Hidden"`, `"Object on Road"`, `"Heavy Traffic"`) or `""`
     * when no actionable subtype exists.
     */
    fun sanitizeWazeAlertDescriptorSubtitle(
        rawText: String?,
        primaryHeaderOrLabel: String? = null
    ): String {
        if (rawText.isNullOrBlank()) return ""
        val primaryBase = primaryHeaderOrLabel
            ?.substringBefore('•')
            ?.trim()
            ?.lowercase(Locale.US)
            .orEmpty()

        val cleanedSegments = rawText
            .split('•', '|')
            .mapNotNull { segment ->
                var s = REDUNDANT_WAZE_DESCRIPTOR_REGEX.replace(segment, "").trim()
                s = s.trim(' ', '•', '|', '-', '–', '—', ':', ',', ';')
                if (s.startsWith("(") && s.endsWith(")") && s.length > 2) {
                    s = s.substring(1, s.length - 1).trim()
                }
                s = LEADING_CATEGORY_PREFIX_REGEX.replace(s, "").trim()
                if (s.endsWith(")") && !s.contains("(")) {
                    s = s.removeSuffix(")").trim()
                }
                s = s.replace(Regex("\\s{2,}"), " ").trim(' ', '•', '|', '-', '–', '—', ':', ',', ';')
                s = WazeAlertFilterConfig.normalizeWazeSubtypeDisplay(s)
                val lower = s.lowercase(Locale.US)
                when {
                    s.isEmpty() -> null
                    lower == "ahead" || lower == "alert" || lower == "police" || lower == "hazard" || lower == "road hazard" -> null
                    primaryBase.isNotEmpty() && lower == primaryBase -> null
                    else -> s
                }
            }
            .distinctBy { it.lowercase(Locale.US) }

        return cleanedSegments.joinToString(" • ")
    }

    internal fun resolveSourceForAlert(alert: RoadAlert): ActiveThreatSource {
        val src = alert.source.uppercase(Locale.US)
        return when {
            src.contains("TOMTOM") -> ActiveThreatSource.TOMTOM
            else -> ActiveThreatSource.WAZE
        }
    }

    internal fun resolveCleanPrimaryTitleBase(alert: RoadAlert, isJam: Boolean): String {
        if (isJam) return "Heavy Traffic"
        return when (alert.type) {
            SabreAlertType.POLICE -> "Police"
            SabreAlertType.SPEED_TRAP -> "Speed Trap"
            SabreAlertType.CAMERA -> "Traffic Camera"
            SabreAlertType.ACCIDENT -> "Crash"
            SabreAlertType.CONSTRUCTION -> "Construction"
            SabreAlertType.WEATHER -> {
                val normalized = WazeAlertFilterConfig.normalizeWazeSubtypeDisplay(
                    alert.rawSubtype.ifBlank { alert.description }
                )
                normalized.takeIf { it.isNotBlank() && !it.equals(alert.rawSubtype, ignoreCase = true) }
                    ?: "Weather Hazard"
            }
            SabreAlertType.HAZARD -> {
                val normalizedSub = WazeAlertFilterConfig.normalizeWazeSubtypeDisplay(alert.rawSubtype)
                val cleanDesc = sanitizeWazeAlertDescriptorSubtitle(alert.description)
                val cleanLabel = sanitizeWazeAlertDescriptorSubtitle(alert.label)
                when {
                    normalizedSub.isNotBlank() && !normalizedSub.equals(alert.rawSubtype, ignoreCase = true) -> normalizedSub
                    cleanLabel.isNotBlank() && !cleanLabel.equals("Alert", ignoreCase = true) -> cleanLabel
                    cleanDesc.isNotBlank() -> cleanDesc
                    else -> "Road Hazard"
                }
            }
            SabreAlertType.OTHER -> sanitizeWazeAlertDescriptorSubtitle(alert.label).ifBlank { "Road Hazard" }
        }
    }

    internal fun buildDirectionalSourceContext(
        alert: RoadAlert,
        source: ActiveThreatSource,
        carHeadingDeg: Double?,
        isJam: Boolean
    ): String {
        val primaryBase = resolveCleanPrimaryTitleBase(alert, isJam)
        val rawCandidate = buildList {
            val desc = alert.description.trim()
            val lbl = alert.label.trim()
            if (desc.isNotEmpty()) add(desc)
            if (lbl.isNotEmpty() && !lbl.equals(desc, ignoreCase = true)) add(lbl)
        }.joinToString(" • ")
        return sanitizeWazeAlertDescriptorSubtitle(
            rawText = rawCandidate,
            primaryHeaderOrLabel = primaryBase
        )
    }
}
