package com.example.trip

import android.location.Location
import com.example.state.ActiveTripTelemetry
import com.example.state.RadarBand
import com.example.state.SabreAlertType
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
        private const val MIN_STEP_DISTANCE_METERS = 2.0f
        private const val MAX_REASONABLE_STEP_METERS = 800.0f
        private const val MPS_TO_MPH = 2.23693629

        fun isSpeedTrapAlertType(type: SabreAlertType): Boolean {
            return type == SabreAlertType.SPEED_TRAP ||
                type == SabreAlertType.POLICE ||
                type == SabreAlertType.CAMERA
        }
    }

    private var active = false
    private var startedAtMs = 0L
    private var lastLocation: Location? = null
    private var distanceMeters = 0.0
    private var maxSpeedMph = 0.0
    private var speedSampleSum = 0.0
    private var speedSampleCount = 0
    private var destinationName: String? = null

    private var radarAlertCount = 0
    private val bandAlertCounts = mutableMapOf<RadarBand, Int>()
    private val lastRadarTimes = mutableMapOf<String, Long>()
    private val encounteredSabreIds = mutableSetOf<String>()
    private val encounteredSpeedTrapIds = mutableSetOf<String>()

    fun startSession(nowMs: Long = System.currentTimeMillis(), destination: String? = null) {
        active = true
        startedAtMs = nowMs
        lastLocation = null
        distanceMeters = 0.0
        maxSpeedMph = 0.0
        speedSampleSum = 0.0
        speedSampleCount = 0
        radarAlertCount = 0
        bandAlertCounts.clear()
        lastRadarTimes.clear()
        encounteredSabreIds.clear()
        encounteredSpeedTrapIds.clear()
        destinationName = destination
    }

    fun updateDestination(destination: String?) {
        if (!destination.isNullOrBlank()) {
            destinationName = destination
        }
    }

    fun onLocationSample(location: Location, nowMs: Long = System.currentTimeMillis()): ActiveTripTelemetry {
        if (!active) {
            startSession(nowMs, destinationName)
        }

        val prev = lastLocation
        if (prev != null) {
            val delta = prev.distanceTo(location)
            if (delta in MIN_STEP_DISTANCE_METERS..MAX_REASONABLE_STEP_METERS) {
                distanceMeters += delta.toDouble()
            }
        }
        lastLocation = Location(location)

        if (location.hasSpeed()) {
            val mph = (location.speed * MPS_TO_MPH).coerceAtLeast(0.0)
            if (mph > maxSpeedMph) {
                maxSpeedMph = mph
            }
            speedSampleSum += mph
            speedSampleCount++
        }

        return snapshot(nowMs)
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
        nowMs: Long = System.currentTimeMillis()
    ): ActiveTripTelemetry {
        if (!active) {
            startSession(nowMs, destinationName)
        }
        val lastSeen = lastRadarTimes[alertKey]
        if (lastSeen == null || nowMs - lastSeen >= RADAR_COUNT_COOLDOWN_MS) {
            radarAlertCount++
            bandAlertCounts[band] = (bandAlertCounts[band] ?: 0) + 1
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
        nowMs: Long = System.currentTimeMillis()
    ): ActiveTripTelemetry {
        if (!active) {
            startSession(nowMs, destinationName)
        }
        encounteredSabreIds.add(alertId)
        if (isSpeedTrapAlertType(type)) {
            encounteredSpeedTrapIds.add(alertId)
        }
        return snapshot(nowMs)
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): ActiveTripTelemetry {
        val avgMph = computeAverageSpeedMph(nowMs)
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
            radarBandCounts = bandAlertCounts.toMap()
        )
    }

    fun finishSession(
        nowMs: Long = System.currentTimeMillis(),
        forceSave: Boolean = false
    ): TripSummary? {
        if (!active) return null
        val snap = snapshot(nowMs)
        active = false
        lastLocation = null

        val durationMs = (nowMs - startedAtMs).coerceAtLeast(0L)
        val hasMeaningfulData = snap.distanceMiles >= 0.02 || snap.totalAlerts > 0 || durationMs >= 10_000L
        if (!forceSave && !hasMeaningfulData) {
            return null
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
            destinationName = snap.destinationName
        )
    }

    private fun computeAverageSpeedMph(nowMs: Long): Double {
        val elapsedHours = ((nowMs - startedAtMs).coerceAtLeast(1_000L)) / 3_600_000.0
        val distanceMiles = distanceMeters / 1609.344
        return when {
            distanceMeters >= 20.0 -> (distanceMiles / elapsedHours).coerceAtMost(220.0)
            speedSampleCount > 0 -> speedSampleSum / speedSampleCount
            else -> 0.0
        }
    }
}
