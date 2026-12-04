package com.example.trip

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.ActiveTripTelemetry
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.SabreAlertType
import com.example.state.TripEncounterKind
import com.example.state.TripEncounterPin
import com.example.state.TripSummary
import java.util.Locale
import java.util.UUID

/**
 * Accumulates distance traveled, average/max speed, and deduplicated radar, speed trap,
 * and hazard alerts for the current driving session.
 */
class TripSessionTracker {

    companion object {
        private const val RADAR_COUNT_COOLDOWN_MS = 15_000L
        private const val MIN_MOVING_STEP_METERS = 2.0f
        private const val MIN_STATIC_DRIFT_METERS = 2.5f
        private const val MIN_MOVING_SPEED_MPS = 0.5f // ~1.1 mph
        private const val MAX_VALID_ACCURACY_METERS = 50.0f
        private const val MAX_PLAUSIBLE_SPEED_MPS = 100.0 // ~223 mph teleport guard
        private const val MAX_GPS_GAP_MS = 30_000L // >30s without valid fix = GPS outage
        private const val METERS_PER_MILE = 1609.344
        private const val MPS_TO_MPH = 2.23693629
        private const val ROUTE_SAMPLE_MIN_METERS = 25.0
        private const val MAX_DRIVEN_ROUTE_POINTS = 1_200
        private const val MAX_TRIP_ENCOUNTER_PINS = 120

        fun isSpeedTrapAlertType(type: SabreAlertType): Boolean {
            return type == SabreAlertType.SPEED_TRAP ||
                type == SabreAlertType.POLICE ||
                type == SabreAlertType.CAMERA
        }
    }

    private var active = false
    private var holdingLastTripMetrics = false
    private var startedAtMs = 0L
    private var firstValidFixMs = 0L
    private var lastValidFixMs = 0L
    private var activeGpsDurationMs = 0L
    private var lastLocation: Location? = null
    private var distanceMeters = 0.0
    private var maxSpeedMph = 0.0
    private var destinationName: String? = null

    private var radarAlertCount = 0
    private val bandAlertCounts = mutableMapOf<RadarBand, Int>()
    private val lastRadarTimes = mutableMapOf<String, Long>()
    private val encounteredSabreIds = mutableSetOf<String>()
    private val encounteredSpeedTrapIds = mutableSetOf<String>()
    private val drivenRoutePoints = mutableListOf<LatLngPoint>()
    private val encounterPinsById = LinkedHashMap<String, TripEncounterPin>()

    val isHoldingLastTripMetrics: Boolean
        get() = holdingLastTripMetrics

    fun startSession(nowMs: Long = System.currentTimeMillis(), destination: String? = null) {
        active = true
        holdingLastTripMetrics = false
        startedAtMs = nowMs
        firstValidFixMs = 0L
        lastValidFixMs = 0L
        activeGpsDurationMs = 0L
        lastLocation = null
        distanceMeters = 0.0
        maxSpeedMph = 0.0
        radarAlertCount = 0
        bandAlertCounts.clear()
        lastRadarTimes.clear()
        encounteredSabreIds.clear()
        encounteredSpeedTrapIds.clear()
        drivenRoutePoints.clear()
        encounterPinsById.clear()
        destinationName = destination
    }

    /**
     * Marks the current trip as stopped/held without wiping accumulated trip metrics
     * so completed trip values remain visible on screen until a new trip actually starts.
     */
    fun holdCurrentTripUntilNextStart() {
        active = false
        holdingLastTripMetrics = distanceMeters > 0.0 ||
            maxSpeedMph > 0.0 ||
            radarAlertCount > 0 ||
            encounteredSabreIds.isNotEmpty() ||
            activeGpsDurationMs > 0L
        lastLocation = null
    }

    fun updateDestination(destination: String?) {
        if (!destination.isNullOrBlank()) {
            destinationName = destination
        }
    }

    fun onLocationSample(location: Location, nowMs: Long = System.currentTimeMillis()): ActiveTripTelemetry {
        if (!active) {
            if (holdingLastTripMetrics) {
                val movingIntoNewTrip = location.hasSpeed() && (location.speed * MPS_TO_MPH) >= 5.0
                if (!movingIntoNewTrip) {
                    return snapshot(nowMs)
                }
            }
            startSession(nowMs, destinationName)
        }

        if (!isValidGpsFix(location)) {
            return snapshot(nowMs)
        }

        val prev = lastLocation
        if (prev == null || firstValidFixMs <= 0L) {
            firstValidFixMs = nowMs
            lastValidFixMs = nowMs
            lastLocation = Location(location)
        } else {
            val dtMs = (nowMs - lastValidFixMs).coerceAtLeast(0L)
            if (dtMs in 1L..MAX_GPS_GAP_MS) {
                // Count all live-GPS intervals — including traffic-light and standstill stops —
                // in total active trip time.
                activeGpsDurationMs += dtMs

                val deltaMeters = prev.distanceTo(location)
                val dtSec = dtMs / 1000.0
                val impliedSpeedMps = deltaMeters.toDouble() / dtSec
                val accuracyFloor = if (location.hasAccuracy() && location.accuracy > 0f) {
                    maxOf(MIN_STATIC_DRIFT_METERS, location.accuracy * 0.5f)
                } else {
                    MIN_STATIC_DRIFT_METERS
                }
                val isMoving = location.hasSpeed() && location.speed >= MIN_MOVING_SPEED_MPS
                val minAcceptableStep = if (isMoving) MIN_MOVING_STEP_METERS else accuracyFloor

                // Accumulate verified GPS distance only when above stationary drift floor
                // and below physical teleport speed ceiling.
                if (deltaMeters >= minAcceptableStep && impliedSpeedMps <= MAX_PLAUSIBLE_SPEED_MPS) {
                    distanceMeters += deltaMeters.toDouble()
                }
            }
            // If dtMs > MAX_GPS_GAP_MS, GPS signal was lost (e.g. tunnel/garage): exclude the
            // unverified outage interval and jump distance, then re-anchor cleanly at the new fix.
            if (dtMs > 0L) {
                lastValidFixMs = nowMs
                lastLocation = Location(location)
            }
        }

        if (location.hasSpeed()) {
            val mph = (location.speed * MPS_TO_MPH).coerceIn(0.0, 220.0)
            if (mph > maxSpeedMph) {
                maxSpeedMph = mph
            }
        }

        appendDrivenRoutePoint(LatLngPoint(location.latitude, location.longitude))

        return snapshot(nowMs)
    }

    private fun appendDrivenRoutePoint(pt: LatLngPoint) {
        val last = drivenRoutePoints.lastOrNull()
        if (last == null || AheadFilter.haversineMeters(last, pt) >= ROUTE_SAMPLE_MIN_METERS) {
            drivenRoutePoints.add(pt)
            if (drivenRoutePoints.size > MAX_DRIVEN_ROUTE_POINTS) {
                // Uniformly decimate interior points while preserving exact start & end anchors
                val compacted = ArrayList<LatLngPoint>((MAX_DRIVEN_ROUTE_POINTS / 2) + 2)
                compacted.add(drivenRoutePoints.first())
                var idx = 1
                while (idx < drivenRoutePoints.lastIndex) {
                    compacted.add(drivenRoutePoints[idx])
                    idx += 2
                }
                compacted.add(drivenRoutePoints.last())
                drivenRoutePoints.clear()
                drivenRoutePoints.addAll(compacted)
            }
        }
    }

    private fun isValidGpsFix(location: Location): Boolean {
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return false
        if (location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0) return false
        if (location.hasAccuracy() && location.accuracy > MAX_VALID_ACCURACY_METERS) return false
        return true
    }

    fun onRadarAlert(alertKey: String, nowMs: Long = System.currentTimeMillis()): ActiveTripTelemetry {
        return onRadarAlert(
            alertKey = alertKey,
            band = inferBandFromKey(alertKey),
            nowMs = nowMs
        )
    }

    fun onRadarAlert(
        alertKey: String,
        band: RadarBand,
        nowMs: Long = System.currentTimeMillis(),
        lat: Double? = null,
        lng: Double? = null,
        label: String? = null
    ): ActiveTripTelemetry {
        if (!active) {
            startSession(nowMs, destinationName)
        }
        val lastSeen = lastRadarTimes[alertKey]
        if (lastSeen == null || nowMs - lastSeen >= RADAR_COUNT_COOLDOWN_MS) {
            radarAlertCount++
            bandAlertCounts[band] = (bandAlertCounts[band] ?: 0) + 1
            val pinLat = lat?.takeIf { it.isFinite() } ?: lastLocation?.latitude
            val pinLng = lng?.takeIf { it.isFinite() } ?: lastLocation?.longitude
            if (pinLat != null && pinLng != null && encounterPinsById.size < MAX_TRIP_ENCOUNTER_PINS) {
                val pinId = "radar_${alertKey}_$radarAlertCount"
                encounterPinsById[pinId] = TripEncounterPin(
                    id = pinId,
                    kind = TripEncounterKind.RADAR_HIT,
                    lat = pinLat,
                    lng = pinLng,
                    label = label?.takeIf { it.isNotBlank() } ?: band.displayName
                )
            }
        }
        lastRadarTimes[alertKey] = nowMs
        return snapshot(nowMs)
    }

    private fun inferBandFromKey(alertKey: String): RadarBand {
        val upper = alertKey.uppercase(Locale.US)
        return when {
            upper.contains("LASER") || upper.contains("LIDAR") -> RadarBand.LASER
            upper.contains("MRCD") || upper.contains("MRCT") -> RadarBand.MRCD
            upper.contains("POP") -> RadarBand.POP
            upper.contains("_KA_") || upper.startsWith("KA_") || upper == "KA" -> RadarBand.KA
            upper.contains("_K_") || upper.startsWith("K_") || upper == "K" -> RadarBand.K
            upper.contains("_X_") || upper.startsWith("X_") || upper == "X" -> RadarBand.X
            else -> RadarBand.UNKNOWN
        }
    }

    fun onSabreAlert(alertId: String, nowMs: Long): ActiveTripTelemetry {
        return onSabreAlert(alertId = alertId, type = SabreAlertType.OTHER, nowMs = nowMs)
    }

    fun onSabreAlert(
        alertId: String,
        type: SabreAlertType = SabreAlertType.OTHER,
        nowMs: Long = System.currentTimeMillis(),
        lat: Double? = null,
        lng: Double? = null,
        label: String? = null
    ): ActiveTripTelemetry {
        if (!active) {
            startSession(nowMs, destinationName)
        }
        val isNew = encounteredSabreIds.add(alertId)
        val isTrap = isSpeedTrapAlertType(type)
        if (isTrap) {
            encounteredSpeedTrapIds.add(alertId)
        }
        if (isNew || !encounterPinsById.containsKey("sabre_$alertId")) {
            val pinLat = lat?.takeIf { it.isFinite() } ?: lastLocation?.latitude
            val pinLng = lng?.takeIf { it.isFinite() } ?: lastLocation?.longitude
            if (pinLat != null && pinLng != null && encounterPinsById.size < MAX_TRIP_ENCOUNTER_PINS) {
                encounterPinsById["sabre_$alertId"] = TripEncounterPin(
                    id = "sabre_$alertId",
                    kind = if (isTrap) TripEncounterKind.REPORTED_TRAP else TripEncounterKind.HAZARD,
                    lat = pinLat,
                    lng = pinLng,
                    label = label?.takeIf { it.isNotBlank() } ?: if (isTrap) "Police" else "Hazard"
                )
            }
        }
        return snapshot(nowMs)
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): ActiveTripTelemetry {
        val avgMph = computeAverageSpeedMph(nowMs)
        val routeSnapshot = buildRouteSnapshot()
        return ActiveTripTelemetry(
            isActive = active,
            startedAtMs = startedAtMs,
            distanceMeters = distanceMeters,
            averageSpeedMph = avgMph,
            maxSpeedMph = maxSpeedMph,
            radarAlertsCount = radarAlertCount,
            hazardAlertsCount = encounteredSabreIds.size,
            speedTrapsCount = encounteredSpeedTrapIds.size,
            destinationName = destinationName,
            radarBandCounts = bandAlertCounts.toMap(),
            completedRoutePoints = routeSnapshot,
            encounterPins = encounterPinsById.values.toList()
        )
    }

    private fun buildRouteSnapshot(): List<LatLngPoint> {
        val tail = lastLocation?.let { LatLngPoint(it.latitude, it.longitude) }
        if (drivenRoutePoints.isEmpty()) return listOfNotNull(tail)
        if (tail == null) return drivenRoutePoints.toList()
        val copy = ArrayList<LatLngPoint>(drivenRoutePoints.size + 1)
        copy.addAll(drivenRoutePoints)
        if (AheadFilter.haversineMeters(copy.last(), tail) >= 3.0) {
            copy.add(tail)
        }
        return copy
    }

    fun finishSession(
        nowMs: Long = System.currentTimeMillis(),
        forceSave: Boolean = false,
        minDistanceMiles: Double? = null,
        minDurationMinutes: Int? = null,
        vehicleId: String? = null,
        vehicleName: String? = null,
        peakCombinedG: Double? = null,
        peakLateralG: Double? = null,
        peakAccelG: Double? = null,
        peakBrakeG: Double? = null,
        elevationGainMeters: Double? = null,
        elevationLossMeters: Double? = null
    ): TripSummary? {
        if (!active) return null
        val snap = snapshot(nowMs)
        active = false
        lastLocation = null

        val durationMs = (nowMs - startedAtMs).coerceAtLeast(0L)
        if (!forceSave) {
            if (minDistanceMiles != null || minDurationMinutes != null) {
                val requiredDistance = (minDistanceMiles ?: com.example.state.RadarHudSettings.DEFAULT_MIN_TRIP_DISTANCE_MILES.toDouble())
                    .coerceAtLeast(0.0)
                val requiredDurationMs = (minDurationMinutes ?: com.example.state.RadarHudSettings.DEFAULT_MIN_TRIP_DURATION_MINUTES)
                    .coerceAtLeast(0) * 60_000L
                if (snap.distanceMiles < requiredDistance || durationMs < requiredDurationMs) {
                    return null
                }
            } else {
                val hasMeaningfulData = snap.distanceMiles >= 0.02 || snap.totalAlerts > 0 || durationMs >= 10_000L
                if (!hasMeaningfulData) {
                    return null
                }
            }
        }

        return TripSummary(
            id = UUID.randomUUID().toString(),
            startedAtMs = startedAtMs,
            endedAtMs = nowMs.coerceAtLeast(startedAtMs),
            distanceMiles = snap.distanceMiles,
            averageSpeedMph = snap.averageSpeedMph,
            maxSpeedMph = snap.maxSpeedMph,
            radarAlertsCount = snap.radarAlertsCount,
            hazardAlertsCount = snap.hazardAlertsCount,
            speedTrapsCount = snap.speedTrapsCount,
            destinationName = snap.destinationName,
            completedRoutePoints = snap.completedRoutePoints,
            encounterPins = snap.encounterPins,
            originPoint = snap.completedRoutePoints.firstOrNull(),
            destinationPoint = snap.completedRoutePoints.lastOrNull(),
            vehicleId = vehicleId?.trim()?.takeIf { it.isNotEmpty() },
            vehicleName = vehicleName?.trim()?.takeIf { it.isNotEmpty() },
            radarBandCounts = snap.radarBandCounts.filterValues { it > 0 },
            peakCombinedG = peakCombinedG?.takeIf { it.isFinite() },
            peakLateralG = peakLateralG?.takeIf { it.isFinite() },
            peakAccelG = peakAccelG?.takeIf { it.isFinite() },
            peakBrakeG = peakBrakeG?.takeIf { it.isFinite() },
            elevationGainMeters = elevationGainMeters?.takeIf { it.isFinite() },
            elevationLossMeters = elevationLossMeters?.takeIf { it.isFinite() }
        )
    }

    /**
     * Audited Total-Trip Average Speed Formula (includes stopped intervals):
     *
     *   averageSpeedMph = (verifiedGpsDistanceMeters / 1609.344) / (effectiveActiveGpsMs / 3_600_000.0)
     *
     * Rules:
     * - Only valid GPS fixes (finite lat/lng, accuracy <= 50 m) advance distance and active GPS time.
     * - Stopped intervals (traffic lights, standstill traffic) with live GPS ticks (gap <= 30 s)
     *   continue accruing into `effectiveActiveGpsMs`, while stationary drift below the accuracy floor
     *   does not add phantom distance.
     * - GPS signal-loss outages (gap > 30 s) and impossible teleport jumps (> 100 m/s) are excluded
     *   so signal loss or glitches never distort the trip average.
     * - Never mixes raw instantaneous speed ticks with distance/time telemetry.
     */
    private fun computeAverageSpeedMph(nowMs: Long): Double {
        if (firstValidFixMs <= 0L) return 0.0
        val liveTailMs = if (lastValidFixMs > 0L) {
            val sinceLastFix = (nowMs - lastValidFixMs).coerceAtLeast(0L)
            if (sinceLastFix <= MAX_GPS_GAP_MS) sinceLastFix else 0L
        } else {
            0L
        }
        val effectiveDurationMs = activeGpsDurationMs + liveTailMs
        if (effectiveDurationMs < 1_000L || distanceMeters <= 0.0) return 0.0

        val distanceMiles = distanceMeters / METERS_PER_MILE
        val elapsedHours = effectiveDurationMs / 3_600_000.0
        return (distanceMiles / elapsedHours).coerceIn(0.0, 220.0)
    }
}
