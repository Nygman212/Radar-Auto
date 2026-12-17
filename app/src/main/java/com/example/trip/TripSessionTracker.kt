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
import kotlin.math.abs

/**
 * Accumulates distance traveled, average/max speed, and deduplicated radar, speed trap,
 * and hazard alerts for the current driving session.
 */
class TripSessionTracker {

    companion object {
        private const val RADAR_COUNT_COOLDOWN_MS = 15_000L
        private const val MOVING_FREQ_DEDUP_WINDOW_MS = 10_000L
        private const val MOVING_FREQ_TOLERANCE_MHZ = 15
        private const val STATIONARY_SPEED_THRESHOLD_MPH = 3.0
        private const val STATIONARY_RADAR_COOLDOWN_MS = 30_000L
        private const val STATIONARY_FREQ_TOLERANCE_MHZ = 15
        private const val STATIONARY_MAX_DISPLACEMENT_METERS = 25.0
        private const val MIN_MOVING_STEP_METERS = 2.0f
        private const val MIN_STATIC_DRIFT_METERS = 2.5f
        private const val MIN_MOVING_SPEED_MPS = 0.5f // ~1.1 mph
        private const val MAX_VALID_ACCURACY_METERS = 50.0f
        private const val MAX_SPEED_VALID_ACCURACY_METERS = 25.0f
        private const val RECOVERY_CONFIRM_WINDOW_MS = 2_500L
        private const val RECOVERY_REQUIRED_CONSECUTIVE_TICKS = 2
        private const val MAX_SINGLE_TICK_ACCEL_DELTA_MPH = 25.0
        private const val ACCEL_JUMP_WINDOW_MS = 1_500L
        private const val HIGH_SPEED_CONFIRM_THRESHOLD_MPH = 115.0
        private const val HIGH_SPEED_CONFIRM_MAX_ACCURACY_METERS = 15.0f
        private const val HIGH_SPEED_CONFIRM_WINDOW_MS = 2_500L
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

    private data class StationaryRadarRecord(
        val band: RadarBand,
        var frequencyMhz: Int?,
        val bucketKey: String,
        var lastSeenMs: Long,
        val lat: Double?,
        val lng: Double?
    )

    private data class MovingRadarRecord(
        val band: RadarBand,
        var frequencyMhz: Int,
        var lastSeenMs: Long
    )

    private var radarAlertCount = 0
    private var lastKnownSpeedMph: Double? = null
    private var inColdStartOrGpsRecovery = true
    private var consecutivePlausibleSpeedTicks = 0
    private var lastPlausibleSpeedMph: Double? = null
    private var lastPlausibleSpeedAtMs: Long = 0L
    private var pendingJumpCandidateMph: Double? = null
    private var pendingJumpCandidateAtMs: Long = 0L
    private var highSpeedConfirmCount = 0
    private var lastHighSpeedCandidateAtMs: Long = 0L
    private val bandAlertCounts = mutableMapOf<RadarBand, Int>()
    private val lastRadarTimes = mutableMapOf<String, Long>()
    private val stationaryRadarRecords = mutableListOf<StationaryRadarRecord>()
    private val movingRadarRecords = mutableListOf<MovingRadarRecord>()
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
        lastKnownSpeedMph = null
        resetSpeedPlausibilityRecovery()
        bandAlertCounts.clear()
        lastRadarTimes.clear()
        stationaryRadarRecords.clear()
        movingRadarRecords.clear()
        encounteredSabreIds.clear()
        encounteredSpeedTrapIds.clear()
        drivenRoutePoints.clear()
        encounterPinsById.clear()
        destinationName = destination
    }

    private fun resetSpeedPlausibilityRecovery() {
        inColdStartOrGpsRecovery = true
        consecutivePlausibleSpeedTicks = 0
        lastPlausibleSpeedMph = null
        lastPlausibleSpeedAtMs = 0L
        pendingJumpCandidateMph = null
        pendingJumpCandidateAtMs = 0L
        highSpeedConfirmCount = 0
        lastHighSpeedCandidateAtMs = 0L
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
        resetSpeedPlausibilityRecovery()
    }

    fun updateDestination(destination: String?) {
        if (!destination.isNullOrBlank()) {
            destinationName = destination
        }
    }

    fun onLocationSample(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        corroboratedCarSpeedMph: Double? = null,
        isGpsLostOrRecovering: Boolean = false
    ): ActiveTripTelemetry {
        val liveCarSpeedMph = corroboratedCarSpeedMph?.takeIf { it.isFinite() && it in 0.0..220.0 }
        if (!active) {
            if (holdingLastTripMetrics) {
                val gnssMph = if (location.hasSpeed() && location.speed.isFinite() && location.speed >= 0f) {
                    location.speed * MPS_TO_MPH
                } else {
                    0.0
                }
                val startCheckMph = liveCarSpeedMph ?: gnssMph
                val movingIntoNewTrip = startCheckMph >= 5.0
                if (!movingIntoNewTrip) {
                    return snapshot(nowMs)
                }
            }
            startSession(nowMs, destinationName)
        }

        if (!isValidGpsFix(location)) {
            if (isGpsLostOrRecovering) {
                resetSpeedPlausibilityRecovery()
            }
            return snapshot(nowMs)
        }

        var hadGpsOutageGap = false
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
            } else if (dtMs > MAX_GPS_GAP_MS) {
                hadGpsOutageGap = true
            }
            // If dtMs > MAX_GPS_GAP_MS, GPS signal was lost (e.g. tunnel/garage): exclude the
            // unverified outage interval and jump distance, then re-anchor cleanly at the new fix.
            if (dtMs > 0L) {
                lastValidFixMs = nowMs
                lastLocation = Location(location)
            }
        }

        updateMaxSpeedWithPlausibilityClamp(
            location = location,
            nowMs = nowMs,
            liveCarSpeedMph = liveCarSpeedMph,
            isGpsLostOrRecovering = isGpsLostOrRecovering,
            hadGpsOutageGap = hadGpsOutageGap
        )

        appendDrivenRoutePoint(LatLngPoint(location.latitude, location.longitude))

        return snapshot(nowMs)
    }

    /**
     * Guards trip [maxSpeedMph] against garage-exit cold-start GNSS spikes and single-tick jumps
     * (including `CarHardwareLocation.speed` fallback ticks forwarded into `carHardwareSpeedMps`):
     * - Rejects updates when GNSS accuracy > 25 m (unless backed by car hardware speed) or while
     *   in GPS-loss / cold-start recovery until 2 consecutive plausible readings arrive within <= 2.5 s.
     * - Requires 2 consecutive agreeing readings within <= 2.5 s for any > 25 mph spike within
     *   <= 1.5 s regardless of speed source (no single-tick `CAR_LOC` / `CAR_SPEED` bypass).
     * - Requires 2 consecutive readings within <= 2.5 s for any speed > 115 mph regardless of
     *   speed source (and enforces accuracy <= 15 m on both ticks when GNSS-only).
     * - Converts [Location.speed] (always m/s) to mph exactly once; [liveCarSpeedMph] is already
     *   converted once from m/s by CarHardwareSpeedSample.
     */
    private fun updateMaxSpeedWithPlausibilityClamp(
        location: Location,
        nowMs: Long,
        liveCarSpeedMph: Double?,
        isGpsLostOrRecovering: Boolean,
        hadGpsOutageGap: Boolean
    ) {
        if (hadGpsOutageGap || isGpsLostOrRecovering) {
            resetSpeedPlausibilityRecovery()
            if (isGpsLostOrRecovering) {
                return
            }
        }

        val isCarHardwareSpeed = liveCarSpeedMph != null
        val gnssMph = if (location.hasSpeed() && location.speed.isFinite() && location.speed >= 0f) {
            (location.speed.toDouble() * MPS_TO_MPH).coerceIn(0.0, 220.0)
        } else {
            null
        }
        val candidateMph = liveCarSpeedMph ?: gnssMph ?: return

        if (!isCarHardwareSpeed && location.hasAccuracy()) {
            val acc = location.accuracy
            if (!acc.isFinite() || acc <= 0f || acc > MAX_SPEED_VALID_ACCURACY_METERS) {
                consecutivePlausibleSpeedTicks = 0
                pendingJumpCandidateMph = null
                pendingJumpCandidateAtMs = 0L
                highSpeedConfirmCount = 0
                lastHighSpeedCandidateAtMs = 0L
                return
            }
        }

        val highSpeedAccOk = isCarHardwareSpeed ||
            !location.hasAccuracy() ||
            (location.accuracy.isFinite() && location.accuracy <= HIGH_SPEED_CONFIRM_MAX_ACCURACY_METERS)

        val prevPlausibleMph = lastPlausibleSpeedMph
        val dtSincePrevMs = if (lastPlausibleSpeedAtMs > 0L) (nowMs - lastPlausibleSpeedAtMs) else Long.MAX_VALUE
        val isSingleTickAccelJump = prevPlausibleMph != null &&
            dtSincePrevMs in 0L..ACCEL_JUMP_WINDOW_MS &&
            (candidateMph - prevPlausibleMph) > MAX_SINGLE_TICK_ACCEL_DELTA_MPH

        if (isSingleTickAccelJump) {
            val prevPendingMph = pendingJumpCandidateMph
            val withinJumpConfirmWindow = prevPendingMph != null &&
                pendingJumpCandidateAtMs > 0L &&
                (nowMs - pendingJumpCandidateAtMs) in 0L..RECOVERY_CONFIRM_WINDOW_MS
            val jumpConfirmedBySecondTick = withinJumpConfirmWindow &&
                prevPendingMph != null &&
                abs(candidateMph - prevPendingMph) <= MAX_SINGLE_TICK_ACCEL_DELTA_MPH

            if (!jumpConfirmedBySecondTick) {
                pendingJumpCandidateMph = candidateMph
                pendingJumpCandidateAtMs = nowMs
                if (candidateMph > HIGH_SPEED_CONFIRM_THRESHOLD_MPH && highSpeedAccOk) {
                    highSpeedConfirmCount = 1
                    lastHighSpeedCandidateAtMs = nowMs
                } else {
                    highSpeedConfirmCount = 0
                    lastHighSpeedCandidateAtMs = 0L
                }
                if (inColdStartOrGpsRecovery) {
                    consecutivePlausibleSpeedTicks = 0
                }
                return
            }
            // Confirmed by 2 consecutive agreeing ticks within <= 2.5 s
            pendingJumpCandidateMph = null
            pendingJumpCandidateAtMs = 0L
        } else {
            pendingJumpCandidateMph = null
            pendingJumpCandidateAtMs = 0L
        }

        if (inColdStartOrGpsRecovery) {
            val withinRecoveryWindow = lastPlausibleSpeedAtMs > 0L &&
                dtSincePrevMs in 0L..RECOVERY_CONFIRM_WINDOW_MS
            val consistentWithPrev = prevPlausibleMph != null &&
                abs(candidateMph - prevPlausibleMph) <= MAX_SINGLE_TICK_ACCEL_DELTA_MPH

            consecutivePlausibleSpeedTicks = if (withinRecoveryWindow && consistentWithPrev) {
                consecutivePlausibleSpeedTicks + 1
            } else {
                1
            }
            lastPlausibleSpeedMph = candidateMph
            lastPlausibleSpeedAtMs = nowMs
            lastKnownSpeedMph = candidateMph

            if (consecutivePlausibleSpeedTicks < RECOVERY_REQUIRED_CONSECUTIVE_TICKS) {
                if (candidateMph > HIGH_SPEED_CONFIRM_THRESHOLD_MPH && highSpeedAccOk) {
                    highSpeedConfirmCount = 1
                    lastHighSpeedCandidateAtMs = nowMs
                } else {
                    highSpeedConfirmCount = 0
                    lastHighSpeedCandidateAtMs = 0L
                }
                return
            }
            inColdStartOrGpsRecovery = false
        } else {
            lastPlausibleSpeedMph = candidateMph
            lastPlausibleSpeedAtMs = nowMs
            lastKnownSpeedMph = candidateMph
        }

        if (candidateMph > HIGH_SPEED_CONFIRM_THRESHOLD_MPH) {
            if (!highSpeedAccOk) {
                highSpeedConfirmCount = 0
                lastHighSpeedCandidateAtMs = 0L
                return
            }
            val withinHighWindow = lastHighSpeedCandidateAtMs > 0L &&
                (nowMs - lastHighSpeedCandidateAtMs) in 0L..HIGH_SPEED_CONFIRM_WINDOW_MS
            highSpeedConfirmCount = if (withinHighWindow) highSpeedConfirmCount + 1 else 1
            lastHighSpeedCandidateAtMs = nowMs
            if (highSpeedConfirmCount < RECOVERY_REQUIRED_CONSECUTIVE_TICKS) {
                return
            }
        } else {
            highSpeedConfirmCount = 0
            lastHighSpeedCandidateAtMs = 0L
        }

        if (candidateMph > maxSpeedMph) {
            maxSpeedMph = candidateMph
        }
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
        label: String? = null,
        frequencyMhz: Int? = null,
        speedMph: Double? = null
    ): ActiveTripTelemetry {
        if (!active) {
            startSession(nowMs, destinationName)
        }
        val effectiveBand = com.example.state.resolveBandForFrequencyMhz(band, frequencyMhz)
        val effectiveSpeedMph = speedMph?.takeIf { it.isFinite() } ?: lastKnownSpeedMph
        val isStationary = effectiveSpeedMph != null && effectiveSpeedMph < STATIONARY_SPEED_THRESHOLD_MPH
        val pinLat = lat?.takeIf { it.isFinite() } ?: lastLocation?.latitude
        val pinLng = lng?.takeIf { it.isFinite() } ?: lastLocation?.longitude

        val cooldownMs = if (isStationary) STATIONARY_RADAR_COOLDOWN_MS else RADAR_COUNT_COOLDOWN_MS
        val lastSeenByKey = lastRadarTimes[alertKey]
        val keyDuplicate = lastSeenByKey != null && (nowMs - lastSeenByKey) < cooldownMs

        val roundedTenMhz = frequencyMhz?.takeIf { it > 0 }?.let { ((it + 5) / 10) * 10 }
        val stationaryBucketKey = "stationary_${effectiveBand.name}_${roundedTenMhz ?: "any"}"

        var stationaryDuplicate = false
        if (isStationary) {
            stationaryRadarRecords.removeAll { (nowMs - it.lastSeenMs) >= STATIONARY_RADAR_COOLDOWN_MS }
            val lastSeenByBucket = lastRadarTimes[stationaryBucketKey]
            val matchingRecord = stationaryRadarRecords.firstOrNull { rec ->
                if (rec.band != effectiveBand) return@firstOrNull false
                if ((nowMs - rec.lastSeenMs) >= STATIONARY_RADAR_COOLDOWN_MS) return@firstOrNull false
                val freqClose = rec.frequencyMhz == null ||
                    frequencyMhz == null ||
                    abs(rec.frequencyMhz!! - frequencyMhz) <= STATIONARY_FREQ_TOLERANCE_MHZ
                if (!freqClose) return@firstOrNull false
                val sameSpot = if (rec.lat != null && rec.lng != null && pinLat != null && pinLng != null) {
                    AheadFilter.haversineMeters(
                        LatLngPoint(rec.lat, rec.lng),
                        LatLngPoint(pinLat, pinLng)
                    ) < STATIONARY_MAX_DISPLACEMENT_METERS
                } else {
                    true
                }
                sameSpot
            }
            if (matchingRecord != null) {
                stationaryDuplicate = true
                matchingRecord.lastSeenMs = nowMs
                if (frequencyMhz != null && frequencyMhz > 0) {
                    matchingRecord.frequencyMhz = frequencyMhz
                }
            } else if (lastSeenByBucket != null && (nowMs - lastSeenByBucket) < STATIONARY_RADAR_COOLDOWN_MS) {
                stationaryDuplicate = true
            }
        }

        var movingFreqDuplicate = false
        val validFreqMhz = frequencyMhz?.takeIf { it > 0 }
        if (validFreqMhz != null) {
            movingRadarRecords.removeAll { rec ->
                (nowMs - rec.lastSeenMs) >= MOVING_FREQ_DEDUP_WINDOW_MS
            }
            val matchingMoving = movingRadarRecords.firstOrNull { rec ->
                rec.band == effectiveBand &&
                    abs(nowMs - rec.lastSeenMs) < MOVING_FREQ_DEDUP_WINDOW_MS &&
                    abs(rec.frequencyMhz - validFreqMhz) <= MOVING_FREQ_TOLERANCE_MHZ
            }
            if (matchingMoving != null) {
                if (!isStationary) {
                    movingFreqDuplicate = true
                }
                if (nowMs > matchingMoving.lastSeenMs) {
                    matchingMoving.lastSeenMs = nowMs
                }
                matchingMoving.frequencyMhz = validFreqMhz
            }
        }

        if (!keyDuplicate && !stationaryDuplicate && !movingFreqDuplicate) {
            radarAlertCount++
            bandAlertCounts[effectiveBand] = (bandAlertCounts[effectiveBand] ?: 0) + 1
            if (pinLat != null && pinLng != null && encounterPinsById.size < MAX_TRIP_ENCOUNTER_PINS) {
                val pinId = "radar_${alertKey}_$radarAlertCount"
                encounterPinsById[pinId] = TripEncounterPin(
                    id = pinId,
                    kind = TripEncounterKind.RADAR_HIT,
                    lat = pinLat,
                    lng = pinLng,
                    label = label?.takeIf { it.isNotBlank() } ?: effectiveBand.displayName
                )
            }
            if (isStationary) {
                stationaryRadarRecords.add(
                    StationaryRadarRecord(
                        band = effectiveBand,
                        frequencyMhz = validFreqMhz,
                        bucketKey = stationaryBucketKey,
                        lastSeenMs = nowMs,
                        lat = pinLat,
                        lng = pinLng
                    )
                )
            }
            if (validFreqMhz != null) {
                movingRadarRecords.add(
                    MovingRadarRecord(
                        band = effectiveBand,
                        frequencyMhz = validFreqMhz,
                        lastSeenMs = nowMs
                    )
                )
            }
        }

        lastRadarTimes[alertKey] = nowMs
        if (isStationary) {
            lastRadarTimes[stationaryBucketKey] = nowMs
        }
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
        elevationLossMeters: Double? = null,
        evBatteryUsedPercent: Int? = null
    ): TripSummary? {
        if (!active) return null
        val snap = snapshot(nowMs)
        active = false
        lastLocation = null

        val durationMs = (nowMs - startedAtMs).coerceAtLeast(0L)
        if (!forceSave) {
            val requiredDistance = (minDistanceMiles ?: com.example.state.RadarHudSettings.DEFAULT_MIN_TRIP_DISTANCE_MILES.toDouble())
                .coerceAtLeast(0.0)
            val requiredDurationMs = (minDurationMinutes ?: com.example.state.RadarHudSettings.DEFAULT_MIN_TRIP_DURATION_MINUTES)
                .coerceAtLeast(0) * 60_000L
            if (snap.distanceMiles <= requiredDistance ||
                durationMs < requiredDurationMs ||
                snap.averageSpeedMph < com.example.state.RadarHudSettings.MIN_TRIP_AVERAGE_SPEED_MPH
            ) {
                return null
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
            elevationLossMeters = elevationLossMeters?.takeIf { it.isFinite() },
            evBatteryUsedPercent = evBatteryUsedPercent?.coerceAtLeast(0)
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
