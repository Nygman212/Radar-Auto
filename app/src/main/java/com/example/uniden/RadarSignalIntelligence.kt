package com.example.uniden

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure RF signal intelligence utilities:
 * - Ka-band police radar gun family hints
 * - Instant-On (I/O) spike classification
 * - Multi-bogey distinct frequency tracking
 * - Live Uniden R8 + WzSabre police/speed-trap cross-correlation
 */
object RadarSignalIntelligence {

    const val CORRELATION_MAX_DISTANCE_METERS: Double = 804.672 // 0.5 miles
    const val CORRELATION_MAX_HEADING_DELTA_DEG: Double = 30.0

    data class SabreCorrelationResult(
        val isCorrelated: Boolean,
        val matchedAlert: RoadAlert? = null,
        val distanceMeters: Double? = null,
        val headingDeltaDeg: Double? = null
    )

    fun identifyGunFamilyHint(band: RadarBand, frequencyGhz: Double?): String? {
        if (frequencyGhz == null || frequencyGhz <= 0.0) return null
        return when (band) {
            RadarBand.KA -> when (frequencyGhz) {
                in 33.700..33.900 -> "MPH Bee III"
                in 34.200..34.480 -> "Stalker / Multa"
                in 34.600..34.820 -> "Stalker DSR"
                in 35.400..35.620 -> "Kustom Eagle"
                else -> "Ka Wide"
            }
            RadarBand.K -> when (frequencyGhz) {
                in 24.050..24.250 -> "K / BSM Band"
                else -> "K-Band"
            }
            RadarBand.MRCD -> "MRCD Photo"
            RadarBand.LASER -> "LIDAR Gun"
            RadarBand.POP -> "POP Burst"
            else -> null
        }
    }

    /**
     * Returns a natural Text-to-Speech phrase identifying the likely police radar system
     * from its band and frequency (spoken once on initial encounter acquisition).
     */
    fun spokenGunFamilyName(band: RadarBand, frequencyGhz: Double?): String? {
        return when (band) {
            RadarBand.KA -> {
                val freq = frequencyGhz?.takeIf { it > 0.0 } ?: return null
                when (freq) {
                    in 33.700..33.900 -> "M P H Bee 3"
                    in 34.200..34.480 -> "Stalker or MultaRadar"
                    in 34.600..34.820 -> "Stalker D S R"
                    in 35.400..35.620 -> "Kustom or Decatur"
                    else -> null
                }
            }
            RadarBand.MRCD -> "photo radar"
            RadarBand.POP -> "instant on"
            RadarBand.LASER -> "lidar"
            else -> null
        }
    }

    fun isInstantOnJump(previousBars: Int, newBars: Int, elapsedMs: Long): Boolean {
        if (elapsedMs > 2_500L) return false
        return (previousBars <= 1 && newBars >= 5) || (newBars - previousBars >= 4)
    }

    fun frequencyKey(band: RadarBand, frequencyGhz: Double?): String {
        val bucket = frequencyGhz?.takeIf { it > 0.0 }?.let {
            String.format(java.util.Locale.US, "%.2f", it)
        } ?: "any"
        return "${band.name}_$bucket"
    }

    fun frequenciesMatch(a: Double?, b: Double?, toleranceGhz: Double = 0.008): Boolean {
        if (a == null || b == null) return a == null && b == null
        return abs(a - b) <= toleranceGhz
    }

    fun countActiveBogeys(
        recentAlerts: List<UnidenAlert>,
        nowMs: Long = System.currentTimeMillis(),
        windowMs: Long = 6_000L
    ): Int {
        return recentAlerts
            .filter { (nowMs - it.timestampMs) <= windowMs }
            .map { frequencyKey(it.band, it.frequencyGhz) }
            .distinct()
            .size
    }

    /**
     * Cross-correlates a live Uniden R8 hit (`KA`, `MRCD`, `POP`, `LASER`, or non-BSM `K` — even
     * at 1–2 signal bars) against active forward-corridor WzSabre `POLICE` / `SPEED_TRAP` alerts
     * within 0.5 miles ([CORRELATION_MAX_DISTANCE_METERS]) and ±30° heading alignment.
     */
    fun correlateWithSabrePolice(
        alert: UnidenAlert,
        isLikelyBsm: Boolean,
        carLocation: Location?,
        aheadSabreAlerts: List<RoadAlert>
    ): SabreCorrelationResult {
        val eligibleBand = when (alert.band) {
            RadarBand.KA, RadarBand.MRCD, RadarBand.POP, RadarBand.LASER -> true
            RadarBand.K -> !isLikelyBsm
            else -> false
        }
        if (!eligibleBand || carLocation == null || aheadSabreAlerts.isEmpty()) {
            return SabreCorrelationResult(isCorrelated = false)
        }

        val hasBearing = carLocation.hasBearing()
        val carBearingDeg = if (hasBearing) carLocation.bearing.toDouble() else null

        var bestAlert: RoadAlert? = null
        var bestDist = Double.MAX_VALUE
        var bestHeadingDelta: Double? = null

        for (candidate in aheadSabreAlerts) {
            if (candidate.type != SabreAlertType.POLICE && candidate.type != SabreAlertType.SPEED_TRAP) {
                continue
            }
            val distMeters = AheadFilter.haversineMeters(
                LatLngPoint(carLocation.latitude, carLocation.longitude),
                LatLngPoint(candidate.lat, candidate.lng)
            )
            if (distMeters > CORRELATION_MAX_DISTANCE_METERS) continue

            val headingDelta = if (carBearingDeg != null && distMeters > 5.0) {
                val bearingToAlert = computeBearingDeg(
                    carLocation.latitude,
                    carLocation.longitude,
                    candidate.lat,
                    candidate.lng
                )
                val delta = shortestAngleDeltaDeg(carBearingDeg, bearingToAlert)
                if (delta > CORRELATION_MAX_HEADING_DELTA_DEG) continue
                delta
            } else {
                0.0
            }

            if (distMeters < bestDist) {
                bestDist = distMeters
                bestAlert = candidate
                bestHeadingDelta = headingDelta
            }
        }

        return if (bestAlert != null) {
            SabreCorrelationResult(
                isCorrelated = true,
                matchedAlert = bestAlert,
                distanceMeters = bestDist,
                headingDeltaDeg = bestHeadingDelta
            )
        } else {
            SabreCorrelationResult(isCorrelated = false)
        }
    }

    internal fun computeBearingDeg(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLambda = Math.toRadians(lng2 - lng1)
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    internal fun shortestAngleDeltaDeg(aDeg: Double, bDeg: Double): Double {
        var diff = (bDeg - aDeg + 540.0) % 360.0 - 180.0
        if (diff < -180.0) diff += 360.0
        return abs(diff)
    }
}
