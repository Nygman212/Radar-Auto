package com.example.heatmap

import android.location.Location
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.RejectedSuggestionEntity
import com.example.lockout.LockoutEngine
import com.example.sabre.AheadFilter
import com.example.service.TrafficCameraAlertEngine
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.GeoLockoutRule
import com.example.state.HeatmapTimeWindow
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert
import com.example.state.TrafficCamera
import com.example.state.UnidenAlert
import com.example.uniden.RadarSignalIntelligence
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Unified grouped hotspot displayed on the phone-only Heatmap review screen.
 * Represents either a spatial group of nearby Uniden R8 radar hits or a group of nearby SABRE alerts.
 */
data class HeatmapAlertGroup(
    val id: String,
    val source: AlertSource,
    val centerLat: Double,
    val centerLng: Double,
    val roadName: String,
    val hitCount: Int,
    val radarBand: RadarBand? = null,
    val frequencyGhz: Double? = null,
    val avgPeakBars: Double = 0.0,
    val maxPeakBars: Int = 0,
    val sabreType: SabreAlertType? = null,
    val peakHoursSummary: String = "Any time",
    val firstSeenMs: Long = 0L,
    val lastSeenMs: Long = 0L,
    val isProtectedKaOrLaser: Boolean = false,
    val canAutoMute: Boolean = true,
    val suggestedRadiusMeters: Double = 180.0,
    val aiInsight: String? = null,
    val radarEncounters: List<AlertEncounter> = emptyList(),
    val sabreAlerts: List<SabreHistoricalAlert> = emptyList()
) {
    val primaryLabel: String
        get() = when (source) {
            AlertSource.RADAR -> {
                val b = radarBand?.displayName ?: "Radar"
                val f = frequencyGhz?.let { String.format(Locale.US, " %.3f", it) }.orEmpty()
                "$b$f"
            }
            AlertSource.SABRE -> sabreType?.label ?: "SABRE"
        }
}

/**
 * A distinct Band + Frequency signature inside a spatial heatmap cluster, enabling
 * granular signature-level Mute/Unmute toggles without blind cluster-wide muting.
 */
data class HeatmapClusterSignature(
    val id: String,
    val band: RadarBand,
    val frequencyGhz: Double?,
    val displayLabel: String,
    val sessionCount: Int,
    val avgPeakStrengthTen: Double,
    val maxPeakStrengthTen: Int,
    val avgBearingDeg: Double?,
    val isProtected: Boolean,
    val canGeofenceMute: Boolean,
    val isMuted: Boolean,
    val matchedZone: AutoMuteZoneEntity?,
    val lastSeenMs: Long,
    val encounters: List<AlertEncounter>
) {
    val encounterIds: List<String> get() = encounters.map { it.id }
}

/**
 * Spatial heatmap cluster combining all nearby unique radar alert sessions (within ~220 m)
 * regardless of band/frequency, surfacing each distinct signature inside the bottom sheet.
 */
data class HeatmapSpatialCluster(
    val id: String,
    val centerLat: Double,
    val centerLng: Double,
    val roadName: String,
    val totalSessionCount: Int,
    val activeSessionCount: Int,
    val mutedSessionCount: Int,
    val dominantBand: RadarBand,
    val signatures: List<HeatmapClusterSignature>,
    val peakHoursSummary: String,
    val lastSeenMs: Long
) {
    val isFullyMuted: Boolean get() = activeSessionCount == 0 && mutedSessionCount > 0
    val hasMutedSignatures: Boolean get() = signatures.any { it.isMuted }
    val allEncounterIds: List<String> get() = signatures.flatMap { it.encounterIds }
}

/**
 * History-derived recommendation to permanently auto-mute a recurring static low-signal K or X spot.
 */
data class AutoMuteSuggestion(
    val id: String,
    val fingerprintKey: String,
    val centerLat: Double,
    val centerLng: Double,
    val roadName: String,
    val band: RadarBand,
    val frequencyGhz: Double?,
    val hitCount: Int,
    val distinctPasses: Int,
    val avgPeakBars: Double,
    val maxPeakBars: Int,
    val spanDays: Int,
    val recommendedRadiusMeters: Double,
    val confidencePercent: Int,
    val reasonSummary: String,
    val lastSeenMs: Long,
    val bearingDeg: Double? = null,
    val matchHeading: Boolean = false,
    val suppressCameraCallout: Boolean = false,
    val linkedCameraId: String? = null,
    val mrcdConfirmed: Boolean = false
)

/**
 * Result of correlating an incoming MRCD or GATSO encounter against cached OSM SC/RLC camera pins
 * (within 100 m + directional heading cone when camera has a direction tag).
 *
 * - Never silently auto-mutes on pass 1: when no saved lockout exists at the intersection, produces
 *   a ready-to-approve [fastTrackSuggestion] with [requiresUserApproval] == true.
 * - When an active lockout already exists at that intersection, marks it `mrcdConfirmed = true`
 *   and increments its hit stats ([updatedLockout] / [updatedZone]).
 */
data class MrcdCameraConfirmationResult(
    val encounter: AlertEncounter,
    val matchedCamera: TrafficCamera? = null,
    val updatedLockout: GeoLockoutRule? = null,
    val updatedZone: AutoMuteZoneEntity? = null,
    val fastTrackSuggestion: AutoMuteSuggestion? = null,
    val requiresUserApproval: Boolean = fastTrackSuggestion != null
) {
    val isMrcdConfirmed: Boolean
        get() = encounter.mrcdConfirmed && matchedCamera != null
}

/**
 * Pure spatial grouping, geofenced lockout matching, and static low-value K/X suggestion engine.
 *
 * Safety invariants:
 * - Ka, Laser, and POP radar bands are ALWAYS strictly protected and can never be muted,
 *   suppressed by a zone, or suggested for auto-muting.
 * - MRCD supports manual geofenced muting (GPS + radius + directional heading ±45° default,
 *   toggleable to Any Direction) without globally disabling MRCD, and is NEVER auto-suggested.
 * - K and X support manual geofenced muting AND multi-trip weak-signal Auto-Mute Suggestions.
 */
object AutoMuteIntelligenceEngine {

    const val DEFAULT_RADAR_GROUP_RADIUS_METERS = 220.0
    const val DEFAULT_SABRE_GROUP_RADIUS_METERS = 250.0
    const val SUGGESTION_CLUSTER_RADIUS_METERS = 150.0
    const val SUGGESTION_FREQ_TOLERANCE_GHZ = 0.005
    const val SUGGESTION_FREQ_TOLERANCE_MHZ = 5
    const val MRCD_FREQ_TOLERANCE_GHZ = 0.015
    const val MRCD_CAMERA_CONFIRM_RADIUS_METERS = 100.0
    const val MRCD_CONFIRMED_SUGGESTION_CONFIDENCE = 95
    const val MRCD_CONFIRMED_DEFAULT_RADIUS_METERS = 140.0
    const val DEFAULT_HEADING_TOLERANCE_DEG = 45.0
    const val MIN_DISTINCT_PASSES_FOR_SUGGESTION = 2
    const val DISTINCT_PASS_GAP_MS = 15L * 60L * 1_000L
    const val MAX_STATIC_AVG_PEAK_BARS = 3.0
    const val MAX_STATIC_PEAK_BARS = 4
    private const val METERS_PER_DEGREE_LAT = 111_320.0

    /**
     * Shortest circular angular difference between two headings in degrees [0.0, 180.0].
     */
    fun circularHeadingDeltaDeg(headingA: Double, headingB: Double): Double {
        val normA = ((headingA % 360.0) + 360.0) % 360.0
        val normB = ((headingB % 360.0) + 360.0) % 360.0
        return abs(((normA - normB + 540.0) % 360.0) - 180.0)
    }

    /**
     * Computes circular mean bearing in degrees [0, 360) for a list of bearings.
     */
    fun circularMeanBearingDeg(bearings: List<Double>): Double? {
        val valid = bearings.filter { it.isFinite() }
        if (valid.isEmpty()) return null
        var sumSin = 0.0
        var sumCos = 0.0
        for (deg in valid) {
            val rad = Math.toRadians(deg)
            sumSin += sin(rad)
            sumCos += cos(rad)
        }
        if (abs(sumSin) < 1e-6 && abs(sumCos) < 1e-6) return valid.first()
        val meanRad = atan2(sumSin, sumCos)
        return ((Math.toDegrees(meanRad) % 360.0) + 360.0) % 360.0
    }

    fun formatCardinalHeading(bearingDeg: Double?): String {
        if (bearingDeg == null || !bearingDeg.isFinite()) return "Any dir"
        val norm = ((bearingDeg % 360.0) + 360.0) % 360.0
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val idx = ((norm + 22.5) / 45.0).toInt() % 8
        return "${dirs[idx]} ${norm.roundToInt()}°"
    }

    /**
     * Cheap inline degree-delta bounding-box guard evaluated before calling trigonometric
     * haversine math. Guarantees zero false negatives by padding latitude delta by 15%.
     */
    internal fun isWithinBoundingBox(
        lat1: Double,
        lng1: Double,
        lat2: Double,
        lng2: Double,
        radiusMeters: Double
    ): Boolean {
        val maxLatDelta = (radiusMeters / METERS_PER_DEGREE_LAT) * 1.15
        if (abs(lat1 - lat2) > maxLatDelta) return false
        val cosLat = cos(Math.toRadians(lat1.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
        val maxLngDelta = maxLatDelta / cosLat
        val rawDLng = abs(lng1 - lng2)
        val wrappedDLng = min(rawDLng, 360.0 - rawDLng)
        return wrappedDLng <= maxLngDelta
    }

    /**
     * Ka, Laser, and POP are strictly protected and can NEVER be muted or auto-suggested.
     */
    fun isRadarBandProtected(band: RadarBand): Boolean {
        return band == RadarBand.KA ||
            band == RadarBand.LASER ||
            band == RadarBand.POP
    }

    /**
     * K, X, and geofenced MRCD/Gatso are eligible for manual location-based geofence muting.
     * Ka, Laser, and POP always return false.
     */
    fun isRadarBandEligibleForGeofenceMute(band: RadarBand): Boolean {
        return band == RadarBand.K || band == RadarBand.X || band == RadarBand.MRCD || band == RadarBand.GATSO
    }

    /**
     * Alias retained for existing callers: K, X, and geofenced MRCD can be muted via geofence zones.
     */
    fun isRadarBandEligibleForAutoMute(band: RadarBand): Boolean {
        return isRadarBandEligibleForGeofenceMute(band)
    }

    /**
     * ONLY K and X are eligible for automated Auto-Mute Suggestions.
     * Strictly exempts Ka, Laser, MRCD, and POP.
     */
    fun isRadarBandEligibleForAutoMuteSuggestion(band: RadarBand): Boolean {
        return band == RadarBand.K || band == RadarBand.X
    }

    /**
     * Resets the shared low-speed heading guard fallback for deterministic JVM unit tests.
     */
    fun resetLastMovingValidHeadingForTest() {
        LockoutEngine.resetLastMovingValidHeadingForTest()
    }

    fun findMatchingRadarMuteZone(
        bogey: com.example.state.Bogey,
        location: Location?,
        zones: List<AutoMuteZoneEntity>,
        capabilities: com.example.state.DetectorCapabilities = com.example.state.RadarAppState.activeDetectorCapabilities.value,
        lastValidHeadingDeg: Double? = null,
        speedMph: Double? = null
    ): AutoMuteZoneEntity? {
        if (bogey.isJunked || location == null || zones.isEmpty()) return null
        if (!isRadarBandEligibleForGeofenceMute(bogey.band)) return null
        val bearing = LockoutEngine.resolveHeadingFromLocation(
            location = location,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg
        )
        val omniFallback = !capabilities.supportsArrows || bogey.direction == com.example.state.RadarDirection.UNKNOWN
        return findMatchingRadarZoneInternal(
            lat = location.latitude,
            lng = location.longitude,
            band = bogey.band,
            frequencyGhz = bogey.frequencyGhz,
            frequencyMhz = bogey.frequencyMhz,
            bearingDeg = bearing,
            zones = zones,
            omnidirectionalFallback = omniFallback
        )
    }

    /**
     * Checks whether a live Uniden R8 alert matches an active geofenced Auto-Mute Zone.
     * Supports K, X, and geofenced MRCD (respecting directional heading tolerance when enabled,
     * or falling back to `360°` omnidirectional radius matching when `capabilities.supportsArrows == false`
     * or `alert.direction == UNKNOWN`).
     * Ka, Laser, and POP always return null (never suppressed).
     */
    fun findMatchingRadarMuteZone(
        alert: UnidenAlert,
        location: Location?,
        zones: List<AutoMuteZoneEntity>,
        capabilities: com.example.state.DetectorCapabilities = com.example.state.RadarAppState.activeDetectorCapabilities.value,
        lastValidHeadingDeg: Double? = null,
        speedMph: Double? = null
    ): AutoMuteZoneEntity? {
        if (alert.isJunked || location == null || zones.isEmpty()) return null
        if (!isRadarBandEligibleForGeofenceMute(alert.band)) return null
        val bearing = LockoutEngine.resolveHeadingFromLocation(
            location = location,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg
        )
        val omniFallback = !capabilities.supportsArrows || alert.direction == com.example.state.RadarDirection.UNKNOWN
        return findMatchingRadarZoneInternal(
            lat = location.latitude,
            lng = location.longitude,
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            frequencyMhz = alert.frequencyMhz,
            bearingDeg = bearing,
            zones = zones,
            omnidirectionalFallback = omniFallback
        )
    }

    fun findMatchingRadarEncounterMuteZone(
        encounter: AlertEncounter,
        zones: List<AutoMuteZoneEntity>
    ): AutoMuteZoneEntity? {
        if (encounter.isJunked || zones.isEmpty()) return null
        if (!isRadarBandEligibleForGeofenceMute(encounter.band)) return null
        return findMatchingRadarZoneInternal(
            lat = encounter.lat,
            lng = encounter.lng,
            band = encounter.band,
            frequencyGhz = encounter.frequencyGhz,
            frequencyMhz = encounter.frequencyMhz,
            bearingDeg = encounter.bearingDeg,
            zones = zones,
            omnidirectionalFallback = false
        )
    }

    /**
     * O(N) fast-fail geofenced lockout matching algorithm:
     * 1. Band safety gate (K, X, MRCD/Gatso only; Ka/Laser/POP always rejected)
     * 2. Enabled + source + band exact match
     * 3. O(1) padded bounding-box pre-filter
     * 4. Exact Haversine distance <= radiusMeters
     * 5. Frequency window (|f1 - f2| <= frequencyToleranceGhz / ±5 MHz when both specified)
     * 6. Circular heading match (when !omnidirectionalFallback && zone.bearingDeg != null)
     * 7. Best-match tie-breaking (closest distance, frequency-specific > wildcard, directional > omni)
     */
    private fun findMatchingRadarZoneInternal(
        lat: Double,
        lng: Double,
        band: RadarBand,
        frequencyGhz: Double?,
        bearingDeg: Double?,
        zones: List<AutoMuteZoneEntity>,
        frequencyMhz: Int? = com.example.state.Bogey.normalizeGhzToMhz(frequencyGhz),
        omnidirectionalFallback: Boolean = false
    ): AutoMuteZoneEntity? {
        if (!lat.isFinite() || !lng.isFinite() || !isRadarBandEligibleForGeofenceMute(band)) return null
        val radarSourceName = AlertSource.RADAR.name
        val bandName = band.name
        var pt: LatLngPoint? = null
        var bestMatch: AutoMuteZoneEntity? = null
        var bestDist = Double.POSITIVE_INFINITY
        var bestSpecificity = -1
        val targetFreqMhz = frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(frequencyGhz)

        for (i in zones.indices) {
            val zone = zones[i]
            if (!zone.enabled || zone.source != radarSourceName || zone.radarBand != bandName) continue
            if (!zone.lat.isFinite() || !zone.lng.isFinite() || !zone.radiusMeters.isFinite()) continue
            if (!isWithinBoundingBox(lat, lng, zone.lat, zone.lng, zone.radiusMeters)) continue
            val origin = pt ?: LatLngPoint(lat, lng).also { pt = it }
            val dist = AheadFilter.haversineMeters(origin, LatLngPoint(zone.lat, zone.lng))
            if (!dist.isFinite() || dist > zone.radiusMeters) continue

            val safeFreqTolGhz = if (zone.frequencyToleranceGhz.isFinite()) zone.frequencyToleranceGhz else 0.015
            val zoneFreqMhz = com.example.state.Bogey.normalizeGhzToMhz(zone.frequencyGhz)
            if (zoneFreqMhz != null && targetFreqMhz != null) {
                val tolMhz = (safeFreqTolGhz.coerceAtLeast(0.005) * 1_000.0).roundToInt().coerceAtLeast(5)
                if (!RadarSignalIntelligence.frequenciesMatchMhz(zoneFreqMhz, targetFreqMhz, tolMhz)) {
                    continue
                }
            } else if (zone.frequencyGhz != null && frequencyGhz != null) {
                val tol = safeFreqTolGhz.coerceAtLeast(0.005)
                if (!RadarSignalIntelligence.frequenciesMatch(zone.frequencyGhz, frequencyGhz, tol)) {
                    continue
                }
            }

            val effectiveZoneBearing = if (zone.matchHeading) zone.bearingDeg?.takeIf { it.isFinite() } else null
            if (!omnidirectionalFallback) {
                if (effectiveZoneBearing != null) {
                    if (bearingDeg == null || !bearingDeg.isFinite()) {
                        // Conservative safety: directional zone does not mute when heading is unavailable
                        continue
                    }
                    val rawTolDeg = if (zone.headingToleranceDeg.isFinite()) zone.headingToleranceDeg else DEFAULT_HEADING_TOLERANCE_DEG
                    val tolDeg = rawTolDeg.coerceIn(15.0, 90.0)
                    if (circularHeadingDeltaDeg(bearingDeg, effectiveZoneBearing) > tolDeg) {
                        continue
                    }
                }
                if (bearingDeg != null && bearingDeg.isFinite() && dist > 35.0) {
                    val bearingToZone = AheadFilter.bearingDegrees(origin, LatLngPoint(zone.lat, zone.lng))
                    if (circularHeadingDeltaDeg(bearingDeg, bearingToZone) > 110.0) {
                        continue
                    }
                }
            }

            val specificity = (if (zone.frequencyGhz != null) 2 else 0) + (if (effectiveZoneBearing != null) 1 else 0)
            if (dist < bestDist - 1.0 || (abs(dist - bestDist) <= 1.0 && specificity > bestSpecificity)) {
                bestMatch = zone
                bestDist = dist
                bestSpecificity = specificity
            }
        }
        return bestMatch
    }

    internal fun findMatchingRadarZoneAtPoint(
        lat: Double,
        lng: Double,
        band: RadarBand,
        frequencyGhz: Double?,
        bearingDeg: Double?,
        zones: List<AutoMuteZoneEntity>
    ): AutoMuteZoneEntity? = findMatchingRadarZoneInternal(
        lat = lat,
        lng = lng,
        band = band,
        frequencyGhz = frequencyGhz,
        bearingDeg = bearingDeg,
        zones = zones
    )

    fun findMatchingSabreMuteZone(
        alert: RoadAlert,
        zones: List<AutoMuteZoneEntity>
    ): AutoMuteZoneEntity? {
        if (zones.isEmpty()) return null
        return findMatchingSabreZoneInternal(alert.lat, alert.lng, alert.type, zones)
    }

    fun findMatchingSabreHistoryMuteZone(
        alert: SabreHistoricalAlert,
        zones: List<AutoMuteZoneEntity>
    ): AutoMuteZoneEntity? {
        if (zones.isEmpty()) return null
        return findMatchingSabreZoneInternal(alert.lat, alert.lng, alert.type, zones)
    }

    private fun findMatchingSabreZoneInternal(
        lat: Double,
        lng: Double,
        type: SabreAlertType,
        zones: List<AutoMuteZoneEntity>
    ): AutoMuteZoneEntity? {
        val sabreSourceName = AlertSource.SABRE.name
        val typeName = type.name
        var pt: LatLngPoint? = null
        for (i in zones.indices) {
            val zone = zones[i]
            if (!zone.enabled || zone.source != sabreSourceName) continue
            if (zone.sabreType != null && zone.sabreType != typeName) continue
            if (!isWithinBoundingBox(lat, lng, zone.lat, zone.lng, zone.radiusMeters)) continue
            val origin = pt ?: LatLngPoint(lat, lng).also { pt = it }
            val dist = AheadFilter.haversineMeters(origin, LatLngPoint(zone.lat, zone.lng))
            if (dist <= zone.radiusMeters) return zone
        }
        return null
    }

    fun filterUnmutedRadarEncounters(
        encounters: List<AlertEncounter>,
        zones: List<AutoMuteZoneEntity>
    ): List<AlertEncounter> {
        if (encounters.isEmpty() || zones.isEmpty()) return encounters
        val activeRadarZones = zones.filter { it.enabled && it.source == AlertSource.RADAR.name }
        if (activeRadarZones.isEmpty()) return encounters
        return encounters.filter { findMatchingRadarEncounterMuteZone(it, activeRadarZones) == null }
    }

    fun filterUnmutedSabreAlerts(
        alerts: List<RoadAlert>,
        zones: List<AutoMuteZoneEntity>
    ): List<RoadAlert> {
        if (alerts.isEmpty() || zones.isEmpty()) return alerts
        val activeSabreZones = zones.filter { it.enabled && it.source == AlertSource.SABRE.name }
        if (activeSabreZones.isEmpty()) return alerts
        return alerts.filter { findMatchingSabreMuteZone(it, activeSabreZones) == null }
    }

    fun filterUnmutedSabreHistory(
        history: List<SabreHistoricalAlert>,
        zones: List<AutoMuteZoneEntity>
    ): List<SabreHistoricalAlert> {
        if (history.isEmpty() || zones.isEmpty()) return history
        val activeSabreZones = zones.filter { it.enabled && it.source == AlertSource.SABRE.name }
        if (activeSabreZones.isEmpty()) return history
        return history.filter { findMatchingSabreHistoryMuteZone(it, activeSabreZones) == null }
    }

    /**
     * Filters radar encounters for Heatmap display:
     * - Drops BSM-flagged and moving-follow sources
     * - Drops weak alerts whose peakStrengthTen <= weakSignalThresholdTen
     * - Applies selected Time Window (7d, 30d, 90d, All)
     * - Applies selected Band filter
     * - Optionally hides or shows encounters covered by active mute zones
     */
    fun filterHeatmapDisplayEncounters(
        encounters: List<AlertEncounter>,
        zones: List<AutoMuteZoneEntity>,
        visibleBands: Set<RadarBand>,
        timeWindow: HeatmapTimeWindow,
        weakSignalThresholdTen: Int,
        showMuted: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): List<AlertEncounter> = HeatmapSpatialClusterEngine.filterHeatmapDisplayEncounters(
        encounters = encounters,
        zones = zones,
        visibleBands = visibleBands,
        timeWindow = timeWindow,
        weakSignalThresholdTen = weakSignalThresholdTen,
        showMuted = showMuted,
        nowMs = nowMs
    )

    /**
     * Builds spatial clusters (radius ~220 m) across ALL visible bands at a location,
     * listing each distinct (Band, Frequency) signature inside the cluster so tapping a
     * circle lets the user inspect and mute/unmute individual signatures without blind muting.
     */
    fun buildSpatialClusters(
        encounters: List<AlertEncounter>,
        zones: List<AutoMuteZoneEntity>,
        radiusMeters: Double = DEFAULT_RADAR_GROUP_RADIUS_METERS
    ): List<HeatmapSpatialCluster> = HeatmapSpatialClusterEngine.buildSpatialClusters(
        encounters = encounters,
        zones = zones,
        radiusMeters = radiusMeters
    )

    /**
     * Creates a geofenced [AutoMuteZoneEntity] from an individual [HeatmapClusterSignature].
     * - Ka, Laser, POP return null (strictly protected).
     * - MRCD defaults to directional heading match (±45°) unless [matchHeading] is toggled off.
     */
    fun createZoneFromSignature(
        cluster: HeatmapSpatialCluster,
        signature: HeatmapClusterSignature,
        radiusMeters: Double = 180.0,
        matchHeading: Boolean = (signature.band == RadarBand.MRCD && signature.avgBearingDeg != null),
        headingToleranceDeg: Double = DEFAULT_HEADING_TOLERANCE_DEG,
        nowMs: Long = System.currentTimeMillis()
    ): AutoMuteZoneEntity? {
        if (!isRadarBandEligibleForGeofenceMute(signature.band)) return null
        val bearing = signature.avgBearingDeg
        val effectiveMatchHeading = matchHeading && bearing != null
        val freqTol = if (signature.band == RadarBand.MRCD) MRCD_FREQ_TOLERANCE_GHZ else SUGGESTION_FREQ_TOLERANCE_GHZ
        return AutoMuteZoneEntity(
            id = UUID.randomUUID().toString(),
            source = AlertSource.RADAR.name,
            lat = cluster.centerLat,
            lng = cluster.centerLng,
            radiusMeters = radiusMeters.coerceIn(80.0, 600.0),
            radarBand = signature.band.name,
            frequencyGhz = signature.frequencyGhz,
            frequencyToleranceGhz = freqTol,
            bearingDeg = bearing,
            headingToleranceDeg = headingToleranceDeg.coerceIn(15.0, 120.0),
            matchHeading = effectiveMatchHeading,
            roadName = cluster.roadName,
            origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
            hitCount = signature.sessionCount.coerceAtLeast(1),
            enabled = true,
            createdAtMs = nowMs
        )
    }

    /**
     * Groups nearby unmuted radar encounters and SABRE alerts into tappable heatmap hotspots.
     * Any encounter or SABRE alert already inside an active auto-mute zone is ignored.
     * Pass [alreadyZoneFiltered] = true when callers already pass pre-filtered active lists.
     */
    fun buildUnifiedHeatmapGroups(
        radarEncounters: List<AlertEncounter>,
        sabreAlerts: List<SabreHistoricalAlert>,
        zones: List<AutoMuteZoneEntity>,
        includeRadar: Boolean = true,
        includeSabre: Boolean = true,
        visibleBands: Set<RadarBand> = RadarBand.entries.toSet(),
        radarRadiusMeters: Double = DEFAULT_RADAR_GROUP_RADIUS_METERS,
        sabreRadiusMeters: Double = DEFAULT_SABRE_GROUP_RADIUS_METERS,
        alreadyZoneFiltered: Boolean = false
    ): List<HeatmapAlertGroup> = HeatmapSpatialClusterEngine.buildUnifiedHeatmapGroups(
        radarEncounters = radarEncounters,
        sabreAlerts = sabreAlerts,
        zones = zones,
        includeRadar = includeRadar,
        includeSabre = includeSabre,
        visibleBands = visibleBands,
        radarRadiusMeters = radarRadiusMeters,
        sabreRadiusMeters = sabreRadiusMeters,
        alreadyZoneFiltered = alreadyZoneFiltered
    )

    /**
     * Scans full retained radar history (including weak-signal encounters excluded from the
     * heatmap) to recommend auto-muting recurring static low-value K and X false-alarm clusters
     * after 2+ repeat passes on separate trips.
     *
     * Strictly excludes:
     * - Ka, Laser, MRCD, and POP bands
     * - BSM-flagged, junked (`isJunked == true`), or moving co-travel sources
     * - Any encounter with Instant-On jump or SABRE police/speed-trap corroboration
     * - Strong signals above weak/low-value thresholds
     * - Spots already covered by an active auto-mute zone
     * - Spots previously rejected by the user
     */
    /**
     * Explicit guard ensuring Instant-On (`isInstantOnHit`), `GHOST_TAIL` sessions, and
     * detector-rejected junk (`isJunked == true`) — along with protected bands (Ka, Laser, MRCD, POP),
     * BSM, moving sources, and SABRE-corroborated enforcement traps — can NEVER become
     * AutoMuteCandidates for GPS lockout.
     */
    fun isEligibleAutoMuteCandidate(
        encounter: AlertEncounter,
        isGhostTailSession: Boolean = false
    ): Boolean {
        if (isGhostTailSession) return false
        if (encounter.isJunked) return false
        if (encounter.isInstantOn) return false
        if (AlertClassTag.INSTANT_ON_TRAP in encounter.tags) return false
        if (!isRadarBandEligibleForAutoMuteSuggestion(encounter.band)) return false
        if (encounter.sabreCorroborated || encounter.isBsmFlagged || encounter.isMovingFollowSource) {
            return false
        }
        return true
    }

    /**
     * Guard for fixed-camera MRCD/GATSO confirmation:
     * - Strictly accepts ONLY `MRCD` or `GATSO` (Ka, Laser, POP are unconditionally rejected).
     * - Rejects junked, Instant-On, ghost-tail, BSM, and moving follow sources.
     */
    fun isEligibleForMrcdCameraConfirmation(
        encounter: AlertEncounter,
        isGhostTailSession: Boolean = false
    ): Boolean {
        if (isGhostTailSession) return false
        if (encounter.isJunked || encounter.isInstantOn) return false
        if (AlertClassTag.INSTANT_ON_TRAP in encounter.tags) return false
        if (encounter.isBsmFlagged || encounter.isMovingFollowSource) return false
        if (isRadarBandProtected(encounter.band)) return false
        return LockoutEngine.isMrcdOrGatsoBand(encounter.band)
    }

    /**
     * Evaluates an incoming MRCD or GATSO [AlertEncounter] against cached SC/RLC [TrafficCamera]
     * pins within 100 m (respecting the camera's direction tag if present, with `< 5 mph`
     * last-valid-heading guard).
     *
     * - If matched: tags the encounter `mrcdConfirmed = true` and `linkedCameraId = camera.id`.
     * - If a saved SC/RLC lockout already exists at that intersection: returns an updated lockout
     *   and/or Room zone marked `mrcdConfirmed = true` with incremented hit stats.
     * - If no lockout exists yet: fast-tracks a pass-1 high-confidence [AutoMuteSuggestion]
     *   requiring explicit user approval (never silently auto-mutes on pass 1).
     */
    fun evaluateMrcdCameraConfirmation(
        encounter: AlertEncounter,
        cachedCameras: List<TrafficCamera>,
        existingLockouts: List<GeoLockoutRule> = emptyList(),
        existingZones: List<AutoMuteZoneEntity> = emptyList(),
        rejectedSuggestions: List<RejectedSuggestionEntity> = emptyList(),
        speedMph: Double? = encounter.speedMph.takeIf { it > 0.0 },
        lastValidHeadingDeg: Double? = null,
        isGhostTailSession: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): MrcdCameraConfirmationResult {
        if (!isEligibleForMrcdCameraConfirmation(encounter, isGhostTailSession) || cachedCameras.isEmpty()) {
            return MrcdCameraConfirmationResult(encounter = encounter)
        }

        val matchedCamera = TrafficCameraAlertEngine.findNearestCameraForMrcdConfirmation(
            lat = encounter.lat,
            lng = encounter.lng,
            headingDeg = encounter.bearingDeg,
            cameras = cachedCameras,
            maxRadiusMeters = MRCD_CAMERA_CONFIRM_RADIUS_METERS,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg
        ) ?: return MrcdCameraConfirmationResult(encounter = encounter)

        val taggedEncounter = encounter.copy(
            mrcdConfirmed = true,
            linkedCameraId = matchedCamera.id
        )

        val effectiveHeading = LockoutEngine.resolveEffectiveHeadingDeg(
            speedMph = speedMph,
            currentHeadingDeg = encounter.bearingDeg,
            lastValidHeadingDeg = lastValidHeadingDeg
        )

        val mergedRulesById = LinkedHashMap<String, GeoLockoutRule>()
        existingLockouts.forEach { mergedRulesById[it.id] = it }
        existingZones.forEach { zone ->
            if (zone.enabled) {
                zone.toGeoLockoutRule()?.let { rule ->
                    mergedRulesById.putIfAbsent(rule.id, rule)
                }
            }
        }

        val matchedExistingRule = LockoutEngine.findExistingLockoutForMrcdCamera(
            camera = matchedCamera,
            lockouts = mergedRulesById.values.toList(),
            vehicleHeadingDeg = effectiveHeading,
            speedMph = speedMph,
            lastValidHeadingDeg = lastValidHeadingDeg
        )

        if (matchedExistingRule != null) {
            val confirmedRule = LockoutEngine.confirmLockoutWithMrcdCamera(matchedExistingRule, matchedCamera)
            val existingZone = existingZones.firstOrNull { it.id == matchedExistingRule.id }
            val confirmedZone = existingZone?.copy(
                mrcdConfirmed = true,
                linkedCameraId = existingZone.linkedCameraId ?: matchedCamera.id,
                hitCount = existingZone.hitCount.coerceAtLeast(1) + 1,
                lastMatchedAtMs = nowMs
            ) ?: AutoMuteZoneEntity.fromGeoLockoutRule(confirmedRule).copy(lastMatchedAtMs = nowMs)
            return MrcdCameraConfirmationResult(
                encounter = taggedEncounter,
                matchedCamera = matchedCamera,
                updatedLockout = confirmedRule,
                updatedZone = confirmedZone,
                fastTrackSuggestion = null,
                requiresUserApproval = false
            )
        }

        // Also check non-radar/camera-linked AutoMuteZoneEntity entries directly if present
        val matchedZoneOnly = findExistingZoneForMrcdCamera(
            camera = matchedCamera,
            zones = existingZones,
            vehicleHeadingDeg = effectiveHeading
        )
        if (matchedZoneOnly != null) {
            val confirmedZone = matchedZoneOnly.copy(
                mrcdConfirmed = true,
                linkedCameraId = matchedZoneOnly.linkedCameraId ?: matchedCamera.id,
                hitCount = matchedZoneOnly.hitCount.coerceAtLeast(1) + 1,
                lastMatchedAtMs = nowMs
            )
            return MrcdCameraConfirmationResult(
                encounter = taggedEncounter,
                matchedCamera = matchedCamera,
                updatedLockout = confirmedZone.toGeoLockoutRule(),
                updatedZone = confirmedZone,
                fastTrackSuggestion = null,
                requiresUserApproval = false
            )
        }

        val fingerprint = buildSuggestionFingerprint(
            band = taggedEncounter.band,
            frequencyGhz = taggedEncounter.frequencyGhz,
            lat = matchedCamera.lat,
            lng = matchedCamera.lng
        )
        val alreadyRejected = isRejected(
            fingerprint = fingerprint,
            band = taggedEncounter.band,
            frequencyGhz = taggedEncounter.frequencyGhz,
            centerLat = matchedCamera.lat,
            centerLng = matchedCamera.lng,
            rejectedList = rejectedSuggestions
        )
        if (alreadyRejected) {
            return MrcdCameraConfirmationResult(
                encounter = taggedEncounter,
                matchedCamera = matchedCamera,
                fastTrackSuggestion = null,
                requiresUserApproval = false
            )
        }

        val suggestion = buildMrcdCameraFastTrackSuggestion(
            encounter = taggedEncounter,
            camera = matchedCamera,
            fingerprint = fingerprint,
            effectiveHeadingDeg = effectiveHeading,
            hitCount = 1,
            distinctPasses = 1,
            spanDays = 1,
            lastSeenMs = taggedEncounter.endedAtMs.coerceAtLeast(taggedEncounter.startedAtMs).takeIf { it > 0L } ?: nowMs
        )
        return MrcdCameraConfirmationResult(
            encounter = taggedEncounter,
            matchedCamera = matchedCamera,
            fastTrackSuggestion = suggestion,
            requiresUserApproval = true
        )
    }

    private fun findExistingZoneForMrcdCamera(
        camera: TrafficCamera,
        zones: List<AutoMuteZoneEntity>,
        vehicleHeadingDeg: Double?
    ): AutoMuteZoneEntity? {
        if (zones.isEmpty() || !camera.lat.isFinite() || !camera.lng.isFinite()) return null
        val camPt = LatLngPoint(camera.lat, camera.lng)
        var best: AutoMuteZoneEntity? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (i in zones.indices) {
            val zone = zones[i]
            if (!zone.enabled) continue
            val band = zone.resolvedRadarBand()
            if (band != null && isRadarBandProtected(band)) continue

            val isDirectLink = zone.linkedCameraId == camera.id
            val dist = if (zone.lat.isFinite() && zone.lng.isFinite()) {
                AheadFilter.haversineMeters(camPt, LatLngPoint(zone.lat, zone.lng))
            } else {
                Double.POSITIVE_INFINITY
            }
            if (!isDirectLink) {
                val maxDist = maxOf(zone.radiusMeters.coerceIn(40.0, 600.0), MRCD_CAMERA_CONFIRM_RADIUS_METERS)
                if (!dist.isFinite() || dist > maxDist) continue
            }

            val zoneBearing = if (zone.matchHeading) zone.bearingDeg?.takeIf { it.isFinite() } else null
            if (zoneBearing != null &&
                !LockoutEngine.isHeadingAlignedForCameraLockout(
                    vehicleHeadingDeg = vehicleHeadingDeg,
                    targetBearingDeg = zoneBearing,
                    toleranceDeg = zone.headingToleranceDeg
                )
            ) {
                continue
            }

            if (isDirectLink) return zone
            if (dist < bestDist) {
                bestDist = dist
                best = zone
            }
        }
        return best
    }

    private fun buildMrcdCameraFastTrackSuggestion(
        encounter: AlertEncounter,
        camera: TrafficCamera,
        fingerprint: String,
        effectiveHeadingDeg: Double?,
        hitCount: Int,
        distinctPasses: Int,
        spanDays: Int,
        lastSeenMs: Long
    ): AutoMuteSuggestion {
        val resolvedBearing = camera.bearingDeg?.takeIf { it.isFinite() }
            ?: effectiveHeadingDeg?.takeIf { it.isFinite() }
        val resolvedRoad = camera.roadName.ifBlank { encounter.roadName }.ifBlank { "${camera.type.label} Zone" }
        val freqText = encounter.frequencyGhz?.let { String.format(Locale.US, " %.3f GHz", it) }.orEmpty()
        val dirText = resolvedBearing?.let { " • ${formatCardinalHeading(it)}" }.orEmpty()
        val reason = "Confirmed fixed-camera ${encounter.band.displayName}$freqText zone • " +
            "${camera.type.label}$dirText"
        return AutoMuteSuggestion(
            id = "sug_mrcd_cam_${camera.id}_${encounter.band.name}",
            fingerprintKey = fingerprint,
            centerLat = camera.lat,
            centerLng = camera.lng,
            roadName = resolvedRoad,
            band = encounter.band,
            frequencyGhz = encounter.frequencyGhz,
            hitCount = hitCount.coerceAtLeast(1),
            distinctPasses = distinctPasses.coerceAtLeast(1),
            avgPeakBars = encounter.peakBars.toDouble(),
            maxPeakBars = encounter.peakBars,
            spanDays = spanDays.coerceAtLeast(1),
            recommendedRadiusMeters = MRCD_CONFIRMED_DEFAULT_RADIUS_METERS,
            confidencePercent = MRCD_CONFIRMED_SUGGESTION_CONFIDENCE,
            reasonSummary = reason,
            lastSeenMs = lastSeenMs,
            bearingDeg = resolvedBearing,
            matchHeading = resolvedBearing != null,
            suppressCameraCallout = true,
            linkedCameraId = camera.id,
            mrcdConfirmed = true
        )
    }

    fun generateStaticLowValueSuggestions(
        radarEncounters: List<AlertEncounter>,
        activeZones: List<AutoMuteZoneEntity>,
        rejectedSuggestions: List<RejectedSuggestionEntity>,
        nowMs: Long = System.currentTimeMillis(),
        weakSignalThresholdTen: Int = AlertEncounterTracker.DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN,
        cachedCameras: List<TrafficCamera> = emptyList()
    ): List<AutoMuteSuggestion> {
        if (radarEncounters.isEmpty()) return emptyList()

        val activeRadarZones = activeZones.filter { it.enabled && it.source == AlertSource.RADAR.name }
        val maxCandidatePeakTen = maxOf(weakSignalThresholdTen.coerceIn(1, 4), 5)
        val candidates = radarEncounters.filter { enc ->
            isEligibleAutoMuteCandidate(enc, isGhostTailSession = false) &&
                (enc.excludedWeakSignal || enc.peakStrengthTen <= maxCandidatePeakTen || enc.peakBars <= MAX_STATIC_PEAK_BARS) &&
                findMatchingRadarEncounterMuteZone(enc, activeRadarZones) == null
        }
        val suggestions = ArrayList<AutoMuteSuggestion>()

        if (cachedCameras.isNotEmpty()) {
            val confirmedByCameraBand = LinkedHashMap<String, Pair<TrafficCamera, MutableList<AlertEncounter>>>()
            for (i in radarEncounters.indices) {
                val enc = radarEncounters[i]
                if (!isEligibleForMrcdCameraConfirmation(enc, isGhostTailSession = false)) continue
                if (findMatchingRadarEncounterMuteZone(enc, activeRadarZones) != null) continue
                val cam = TrafficCameraAlertEngine.findNearestCameraForMrcdConfirmation(
                    lat = enc.lat,
                    lng = enc.lng,
                    headingDeg = enc.bearingDeg,
                    cameras = cachedCameras,
                    maxRadiusMeters = MRCD_CAMERA_CONFIRM_RADIUS_METERS,
                    speedMph = enc.speedMph.takeIf { it > 0.0 }
                ) ?: continue
                if (findExistingZoneForMrcdCamera(cam, activeZones, enc.bearingDeg) != null) continue
                val key = "${cam.id}_${enc.band.name}"
                val bucket = confirmedByCameraBand.getOrPut(key) { cam to ArrayList(2) }
                bucket.second.add(enc)
            }
            for ((_, pair) in confirmedByCameraBand) {
                val (cam, group) = pair
                val sortedGroup = group.sortedBy { it.startedAtMs }
                val latest = sortedGroup.last()
                val fingerprint = buildSuggestionFingerprint(latest.band, latest.frequencyGhz, cam.lat, cam.lng)
                if (isRejected(
                        fingerprint = fingerprint,
                        band = latest.band,
                        frequencyGhz = latest.frequencyGhz,
                        centerLat = cam.lat,
                        centerLng = cam.lng,
                        rejectedList = rejectedSuggestions
                    )
                ) {
                    continue
                }
                val distinctTrips = sortedGroup.mapNotNull { it.tripSessionId.takeIf { id -> id.isNotBlank() } }.toSet().size
                    .coerceAtLeast(1)
                val firstMs = sortedGroup.first().startedAtMs
                val lastMs = latest.endedAtMs.coerceAtLeast(latest.startedAtMs).takeIf { it > 0L } ?: nowMs
                val spanDays = (TimeUnit.MILLISECONDS.toDays((lastMs - firstMs).coerceAtLeast(0L)).toInt() + 1)
                    .coerceAtLeast(1)
                val avgBearing = circularMeanBearingDeg(sortedGroup.mapNotNull { it.bearingDeg })
                suggestions.add(
                    buildMrcdCameraFastTrackSuggestion(
                        encounter = latest.copy(mrcdConfirmed = true, linkedCameraId = cam.id),
                        camera = cam,
                        fingerprint = fingerprint,
                        effectiveHeadingDeg = avgBearing ?: latest.bearingDeg,
                        hitCount = sortedGroup.size,
                        distinctPasses = distinctTrips,
                        spanDays = spanDays,
                        lastSeenMs = lastMs
                    )
                )
            }
        }

        if (candidates.size < MIN_DISTINCT_PASSES_FOR_SUGGESTION) {
            suggestions.sortWith(
                compareByDescending<AutoMuteSuggestion> { it.confidencePercent }
                    .thenByDescending { it.distinctPasses }
                    .thenByDescending { it.lastSeenMs }
            )
            return suggestions
        }

        val sorted = candidates.sortedBy { it.startedAtMs }
        val consumed = BooleanArray(sorted.size)

        for (i in sorted.indices) {
            if (consumed[i]) continue
            consumed[i] = true
            val seed = sorted[i]
            val seedPt = LatLngPoint(seed.lat, seed.lng)
            val cluster = ArrayList<AlertEncounter>(4)
            cluster.add(seed)

            val seedMhz = seed.frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(seed.frequencyGhz)
            for (j in (i + 1) until sorted.size) {
                if (consumed[j]) continue
                val other = sorted[j]
                if (other.band != seed.band) continue
                if (!isWithinBoundingBox(seed.lat, seed.lng, other.lat, other.lng, SUGGESTION_CLUSTER_RADIUS_METERS)) {
                    continue
                }
                val otherMhz = other.frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(other.frequencyGhz)
                if (seedMhz != null && otherMhz != null &&
                    !RadarSignalIntelligence.frequenciesMatchMhz(
                        seedMhz,
                        otherMhz,
                        SUGGESTION_FREQ_TOLERANCE_MHZ
                    )
                ) {
                    continue
                }
                val dist = AheadFilter.haversineMeters(seedPt, LatLngPoint(other.lat, other.lng))
                if (dist <= SUGGESTION_CLUSTER_RADIUS_METERS) {
                    consumed[j] = true
                    cluster.add(other)
                }
            }

            // Count distinct repeat passes on separate trips:
            // - Distinct non-blank tripSessionIds always count as separate trips
            // - Same non-blank tripSessionId counts as ONE trip even with multiple hits
            // - Blank/legacy tripSessionIds fall back to DISTINCT_PASS_GAP_MS (15 min) separation
            val distinctTripIds = HashSet<String>()
            var legacyPasses = 0
            var lastLegacyTs = Long.MIN_VALUE
            var sumBars = 0.0
            var maxPeakBars = 0
            var sumPeakTen = 0.0
            var sumLat = 0.0
            var sumLng = 0.0
            var sumFreqMhz = 0L
            var freqCount = 0
            var roadName = ""

            for (k in cluster.indices) {
                val item = cluster[k]
                if (item.tripSessionId.isNotBlank()) {
                    distinctTripIds.add(item.tripSessionId)
                } else {
                    if (lastLegacyTs == Long.MIN_VALUE || (item.startedAtMs - lastLegacyTs) >= DISTINCT_PASS_GAP_MS) {
                        legacyPasses++
                        lastLegacyTs = item.startedAtMs
                    }
                }
                sumBars += item.peakBars
                if (item.peakBars > maxPeakBars) maxPeakBars = item.peakBars
                sumPeakTen += item.peakStrengthTen
                sumLat += item.lat
                sumLng += item.lng
                (item.frequencyMhz ?: com.example.state.Bogey.normalizeGhzToMhz(item.frequencyGhz))?.let { mhz ->
                    sumFreqMhz += mhz
                    freqCount++
                }
                if (roadName.isEmpty() && item.roadName.isNotBlank()) roadName = item.roadName
            }
            val distinctPasses = distinctTripIds.size + legacyPasses
            if (distinctPasses < MIN_DISTINCT_PASSES_FOR_SUGGESTION) continue

            val invCount = 1.0 / cluster.size.toDouble()
            val avgPeakBars = sumBars * invCount
            val avgPeakTen = sumPeakTen * invCount
            if (avgPeakBars > MAX_STATIC_AVG_PEAK_BARS || maxPeakBars > MAX_STATIC_PEAK_BARS) continue

            val centerLat = sumLat * invCount
            val centerLng = sumLng * invCount
            val dominantFreq = if (freqCount > 0) {
                com.example.state.Bogey.mhzToGhz((sumFreqMhz.toDouble() / freqCount.toDouble()).roundToInt())
            } else {
                null
            }

            // Verify cluster centroid isn't already covered by an active zone
            val coveredByActiveZone = findMatchingRadarZoneInternal(
                lat = centerLat,
                lng = centerLng,
                band = seed.band,
                frequencyGhz = dominantFreq ?: seed.frequencyGhz,
                bearingDeg = null,
                zones = activeRadarZones
            ) != null
            if (coveredByActiveZone) continue

            val fingerprint = buildSuggestionFingerprint(seed.band, dominantFreq, centerLat, centerLng)
            val alreadyRejected = isRejected(
                fingerprint = fingerprint,
                band = seed.band,
                frequencyGhz = dominantFreq,
                centerLat = centerLat,
                centerLng = centerLng,
                rejectedList = rejectedSuggestions
            )
            if (alreadyRejected) continue

            val firstMs = cluster.first().startedAtMs
            val lastItem = cluster.last()
            val lastMs = lastItem.endedAtMs.coerceAtLeast(lastItem.startedAtMs)
            val spanDays = (TimeUnit.MILLISECONDS.toDays((lastMs - firstMs).coerceAtLeast(0L)).toInt() + 1)
                .coerceAtLeast(1)
            val resolvedRoadName = roadName.ifBlank { "Static False Zone" }

            val centerPt = LatLngPoint(centerLat, centerLng)
            var maxSpreadMeters = 0.0
            for (k in cluster.indices) {
                val item = cluster[k]
                val d = AheadFilter.haversineMeters(centerPt, LatLngPoint(item.lat, item.lng))
                if (d > maxSpreadMeters) maxSpreadMeters = d
            }
            val recommendedRadius = (maxSpreadMeters + 90.0).coerceIn(140.0, 260.0)

            val confidence = (
                58 +
                    (distinctPasses.coerceAtMost(6) * 6) +
                    (if (avgPeakTen <= 2.5) 8 else 0) +
                    (if (dominantFreq != null) 5 else 0) +
                    (if (spanDays >= 2) 5 else 0)
                ).coerceIn(60, 99)

            val freqText = dominantFreq?.let { String.format(Locale.US, " %.3f GHz", it) }.orEmpty()
            val reason = "Weak static ${seed.band.displayName}$freqText • " +
                "$distinctPasses trips over ${if (spanDays == 1) "1 day" else "$spanDays days"} • " +
                String.format(Locale.US, "avg %.1f/10 peak", avgPeakTen)

            suggestions.add(
                AutoMuteSuggestion(
                    id = "sug_$fingerprint",
                    fingerprintKey = fingerprint,
                    centerLat = centerLat,
                    centerLng = centerLng,
                    roadName = resolvedRoadName,
                    band = seed.band,
                    frequencyGhz = dominantFreq,
                    hitCount = cluster.size,
                    distinctPasses = distinctPasses,
                    avgPeakBars = avgPeakBars,
                    maxPeakBars = maxPeakBars,
                    spanDays = spanDays,
                    recommendedRadiusMeters = recommendedRadius,
                    confidencePercent = confidence,
                    reasonSummary = reason,
                    lastSeenMs = lastMs
                )
            )
        }

        suggestions.sortWith(
            compareByDescending<AutoMuteSuggestion> { it.confidencePercent }
                .thenByDescending { it.distinctPasses }
                .thenByDescending { it.lastSeenMs }
        )
        return suggestions
    }

    fun buildSuggestionFingerprint(
        band: RadarBand,
        frequencyGhz: Double?,
        lat: Double,
        lng: Double
    ): String {
        val latCell = (lat * 1_000.0).roundToInt() // ~111 m bucket
        val lngCell = (lng * 1_000.0).roundToInt()
        val freqKey = frequencyGhz?.let { String.format(Locale.US, "%.2f", it) } ?: "any"
        return "${band.name}_${freqKey}_${latCell}_${lngCell}"
    }

    private fun isRejected(
        fingerprint: String,
        band: RadarBand,
        frequencyGhz: Double?,
        centerLat: Double,
        centerLng: Double,
        rejectedList: List<RejectedSuggestionEntity>
    ): Boolean {
        if (rejectedList.isEmpty()) return false
        val bandName = band.name
        var pt: LatLngPoint? = null
        val targetMhz = com.example.state.Bogey.normalizeGhzToMhz(frequencyGhz)
        for (i in rejectedList.indices) {
            val rej = rejectedList[i]
            if (rej.fingerprintKey == fingerprint) return true
            if (rej.radarBand != bandName) continue
            if (!isWithinBoundingBox(centerLat, centerLng, rej.lat, rej.lng, SUGGESTION_CLUSTER_RADIUS_METERS)) continue
            val origin = pt ?: LatLngPoint(centerLat, centerLng).also { pt = it }
            val dist = AheadFilter.haversineMeters(origin, LatLngPoint(rej.lat, rej.lng))
            if (dist > SUGGESTION_CLUSTER_RADIUS_METERS) continue
            val rejMhz = com.example.state.Bogey.normalizeGhzToMhz(rej.frequencyGhz)
            if (rejMhz == null || targetMhz == null ||
                RadarSignalIntelligence.frequenciesMatchMhz(rejMhz, targetMhz, SUGGESTION_FREQ_TOLERANCE_MHZ)
            ) {
                return true
            }
        }
        return false
    }

    fun createZoneFromGroup(
        group: HeatmapAlertGroup,
        radiusMeters: Double = group.suggestedRadiusMeters,
        nowMs: Long = System.currentTimeMillis(),
        matchHeading: Boolean? = null
    ): AutoMuteZoneEntity? {
        if (group.source == AlertSource.RADAR) {
            val band = group.radarBand ?: return null
            if (!isRadarBandEligibleForGeofenceMute(band)) return null
            val avgBearing = circularMeanBearingDeg(group.radarEncounters.mapNotNull { it.bearingDeg })
            val directional = (matchHeading ?: (band == RadarBand.MRCD)) && avgBearing != null
            val freqTol = if (band == RadarBand.MRCD) MRCD_FREQ_TOLERANCE_GHZ else SUGGESTION_FREQ_TOLERANCE_GHZ
            return AutoMuteZoneEntity(
                id = UUID.randomUUID().toString(),
                source = AlertSource.RADAR.name,
                lat = group.centerLat,
                lng = group.centerLng,
                radiusMeters = radiusMeters.coerceIn(80.0, 600.0),
                radarBand = band.name,
                frequencyGhz = group.frequencyGhz,
                frequencyToleranceGhz = freqTol,
                bearingDeg = avgBearing,
                headingToleranceDeg = DEFAULT_HEADING_TOLERANCE_DEG,
                matchHeading = directional,
                roadName = group.roadName,
                origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
                hitCount = group.hitCount.coerceAtLeast(1),
                enabled = true,
                createdAtMs = nowMs
            )
        }
        return AutoMuteZoneEntity(
            id = UUID.randomUUID().toString(),
            source = AlertSource.SABRE.name,
            lat = group.centerLat,
            lng = group.centerLng,
            radiusMeters = radiusMeters.coerceIn(100.0, 600.0),
            sabreType = group.sabreType?.name,
            roadName = group.roadName,
            origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
            hitCount = group.hitCount.coerceAtLeast(1),
            enabled = true,
            createdAtMs = nowMs
        )
    }

    fun createZoneFromSuggestion(
        suggestion: AutoMuteSuggestion,
        nowMs: Long = System.currentTimeMillis()
    ): AutoMuteZoneEntity {
        require(!isRadarBandProtected(suggestion.band)) {
            "Protected radar band ${suggestion.band} cannot be converted to an AutoMuteZoneEntity"
        }
        val cleanBearing = suggestion.bearingDeg?.takeIf { it.isFinite() }
        val isMrcdOrGatso = LockoutEngine.isMrcdOrGatsoBand(suggestion.band)
        val freqTol = if (isMrcdOrGatso) MRCD_FREQ_TOLERANCE_GHZ else SUGGESTION_FREQ_TOLERANCE_GHZ
        return AutoMuteZoneEntity(
            id = UUID.randomUUID().toString(),
            source = AlertSource.RADAR.name,
            lat = suggestion.centerLat,
            lng = suggestion.centerLng,
            radiusMeters = suggestion.recommendedRadiusMeters.coerceIn(100.0, 500.0),
            radarBand = suggestion.band.name,
            frequencyGhz = suggestion.frequencyGhz,
            frequencyToleranceGhz = freqTol,
            bearingDeg = cleanBearing,
            headingToleranceDeg = DEFAULT_HEADING_TOLERANCE_DEG,
            matchHeading = (suggestion.matchHeading || isMrcdOrGatso) && cleanBearing != null,
            roadName = suggestion.roadName,
            origin = AutoMuteOrigin.SUGGESTION_ACCEPTED.name,
            hitCount = suggestion.hitCount.coerceAtLeast(1),
            enabled = true,
            createdAtMs = nowMs,
            suppressCameraCallout = if (suggestion.linkedCameraId != null || suggestion.mrcdConfirmed) {
                true
            } else {
                suggestion.suppressCameraCallout
            },
            linkedCameraId = suggestion.linkedCameraId,
            mrcdConfirmed = suggestion.mrcdConfirmed
        )
    }

    fun createRejectedFromSuggestion(
        suggestion: AutoMuteSuggestion,
        nowMs: Long = System.currentTimeMillis()
    ): RejectedSuggestionEntity {
        return RejectedSuggestionEntity(
            fingerprintKey = suggestion.fingerprintKey,
            lat = suggestion.centerLat,
            lng = suggestion.centerLng,
            radarBand = suggestion.band.name,
            frequencyGhz = suggestion.frequencyGhz,
            roadName = suggestion.roadName,
            rejectedAtMs = nowMs
        )
    }

}
