package com.example.service

import com.example.state.SpeedLimitSource
import com.example.state.SpeedSourceSnapshot
import com.example.state.TelemetrySpeedSource

/**
 * Enforces strict telemetry source priority:
 * 1. Current Speed:
 *    - Android Auto CarHardware wheel-fused speed first (when fresh within [CAR_HARDWARE_SPEED_TTL_MS],
 *      whether sourced from dedicated `CAR_SPEED` or wheel-fused `CarHardwareLocation.speed`),
 *      including low-speed garage speeds (`0.5–15 mph`) when GNSS and R8w GPS lose lock,
 *    - Primary Uniden R8 speed next (when connected & fresh within [R8_SPEED_TTL_MS]),
 *    - Live GNSS / TomTom speed next (when fresh within [GPS_SPEED_STALE_TTL_MS] and not in a
 *      GPS dead zone: accuracy <= [DEAD_ZONE_ACCURACY_METERS] and gpsSignalLost == false).
 * 2. Speed Limit: Primary Uniden R8 speed limit first (when connected & fresh within [R8_LIMIT_TTL_MS]),
 *    with automatic fallback to TomTom Reverse Geocode API when unavailable or stale.
 */
class SpeedSourceArbitrator {

    companion object {
        const val R8_SPEED_TTL_MS: Long = 3_500L
        const val R8_LIMIT_TTL_MS: Long = 15_000L
        const val GPS_SPEED_STALE_TTL_MS: Long = 2_500L
        const val CAR_HARDWARE_SPEED_TTL_MS: Long = 3_500L
        const val DEAD_ZONE_ACCURACY_METERS: Float = 35.0f
        const val MPS_TO_MPH: Double = 2.23693629
        const val MPS_TO_KMH: Double = 3.6
    }

    private var r8SpeedMph: Double? = null
    private var r8SpeedAtMs: Long = 0L
    private var r8SpeedLimitMph: Int? = null
    private var r8LimitAtMs: Long = 0L

    private var gpsSpeedMph: Double? = null
    private var gpsSpeedAtMs: Long = 0L
    private var gpsAccuracyMeters: Float? = null
    private var gpsSignalLost: Boolean = false

    private var carHardwareSpeedMph: Double? = null
    private var carHardwareSpeedKmh: Double? = null
    private var carHardwareSpeedAtMs: Long = 0L

    private var tomTomLimitMph: Int? = null

    fun onR8Telemetry(
        speedMph: Double?,
        speedLimitMph: Int?,
        nowMs: Long = System.currentTimeMillis(),
        supportsDetectorGps: Boolean = true
    ) {
        if (!supportsDetectorGps) {
            clearR8Telemetry()
            return
        }
        if (speedMph != null && speedMph.isFinite() && speedMph in 0.0..240.0) {
            r8SpeedMph = speedMph
            r8SpeedAtMs = nowMs
        }
        if (speedLimitMph != null && speedLimitMph in 5..100) {
            r8SpeedLimitMph = speedLimitMph
            r8LimitAtMs = nowMs
        }
    }

    fun clearR8Telemetry() {
        r8SpeedMph = null
        r8SpeedAtMs = 0L
        r8SpeedLimitMph = null
        r8LimitAtMs = 0L
    }

    fun onGpsSpeed(
        speedMph: Double,
        nowMs: Long = System.currentTimeMillis(),
        accuracyMeters: Float? = null,
        isGpsLost: Boolean = false
    ) {
        if (speedMph.isFinite() && speedMph >= 0.0) {
            gpsSpeedMph = speedMph
            gpsSpeedAtMs = nowMs
        }
        if (accuracyMeters != null && accuracyMeters.isFinite() && accuracyMeters >= 0f) {
            gpsAccuracyMeters = accuracyMeters
        }
        gpsSignalLost = isGpsLost
    }

    fun onGpsCondition(
        accuracyMeters: Float? = null,
        isGpsLost: Boolean = false
    ) {
        if (accuracyMeters != null && accuracyMeters.isFinite() && accuracyMeters >= 0f) {
            gpsAccuracyMeters = accuracyMeters
        }
        gpsSignalLost = isGpsLost
    }

    fun onCarHardwareSpeedMps(
        speedMps: Double?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (speedMps == null || !speedMps.isFinite() || speedMps < 0.0) {
            clearCarHardwareSpeed()
            return
        }
        val mph = speedMps * MPS_TO_MPH
        if (mph in 0.0..240.0) {
            carHardwareSpeedMph = mph
            carHardwareSpeedKmh = speedMps * MPS_TO_KMH
            carHardwareSpeedAtMs = nowMs
        }
    }

    fun clearCarHardwareSpeed() {
        carHardwareSpeedMph = null
        carHardwareSpeedKmh = null
        carHardwareSpeedAtMs = 0L
    }

    fun onTomTomSpeedLimit(limitMph: Int?) {
        tomTomLimitMph = limitMph?.takeIf { it in 5..100 }
    }

    fun resolve(
        r8Connected: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        supportsDetectorGps: Boolean = true,
        gpsAccuracyMeters: Float? = null,
        isGpsLost: Boolean? = null
    ): ResolvedSpeedTelemetry {
        val detectorGpsEligible = r8Connected && supportsDetectorGps
        val freshR8Speed = if (detectorGpsEligible && r8SpeedMph != null && (nowMs - r8SpeedAtMs) <= R8_SPEED_TTL_MS) {
            r8SpeedMph
        } else {
            null
        }
        val freshR8Limit = if (detectorGpsEligible && r8SpeedLimitMph != null && (nowMs - r8LimitAtMs) <= R8_LIMIT_TTL_MS) {
            r8SpeedLimitMph
        } else {
            null
        }

        val effectiveGpsLost = isGpsLost ?: gpsSignalLost
        val effectiveAccuracy = gpsAccuracyMeters?.takeIf { it.isFinite() && it >= 0f } ?: this.gpsAccuracyMeters
        val inGpsDeadZone = effectiveGpsLost || (effectiveAccuracy != null && effectiveAccuracy > DEAD_ZONE_ACCURACY_METERS)

        val gpsAgeMs = nowMs - gpsSpeedAtMs
        val gpsFresh = gpsSpeedMph != null && (
            gpsSpeedAtMs == 0L ||
                gpsAgeMs < 0L ||
                gpsAgeMs <= GPS_SPEED_STALE_TTL_MS
            )
        val liveGpsSpeed = if (!inGpsDeadZone && gpsFresh) gpsSpeedMph else null

        val carHwAgeMs = nowMs - carHardwareSpeedAtMs
        val freshCarHardwareSpeed = if (
            carHardwareSpeedMph != null &&
            carHardwareSpeedAtMs > 0L &&
            carHwAgeMs <= CAR_HARDWARE_SPEED_TTL_MS
        ) {
            carHardwareSpeedMph
        } else {
            null
        }

        val resolvedSpeed: Double
        val speedSource: TelemetrySpeedSource
        when {
            freshCarHardwareSpeed != null -> {
                resolvedSpeed = freshCarHardwareSpeed
                speedSource = TelemetrySpeedSource.CAR_HARDWARE
            }
            freshR8Speed != null -> {
                resolvedSpeed = freshR8Speed
                speedSource = TelemetrySpeedSource.UNIDEN_R8
            }
            liveGpsSpeed != null -> {
                resolvedSpeed = liveGpsSpeed
                speedSource = TelemetrySpeedSource.TOMTOM_GPS
            }
            !inGpsDeadZone && gpsSpeedMph != null -> {
                resolvedSpeed = gpsSpeedMph!!
                speedSource = TelemetrySpeedSource.TOMTOM_GPS
            }
            else -> {
                resolvedSpeed = 0.0
                speedSource = TelemetrySpeedSource.NONE
            }
        }

        val resolvedLimit: Int?
        val limitSource: SpeedLimitSource
        when {
            freshR8Limit != null -> {
                resolvedLimit = freshR8Limit
                limitSource = SpeedLimitSource.UNIDEN_R8
            }
            tomTomLimitMph != null -> {
                resolvedLimit = tomTomLimitMph
                limitSource = SpeedLimitSource.TOMTOM
            }
            else -> {
                resolvedLimit = null
                limitSource = SpeedLimitSource.NONE
            }
        }

        return ResolvedSpeedTelemetry(
            speedMph = resolvedSpeed,
            speedLimitMph = resolvedLimit,
            snapshot = SpeedSourceSnapshot(
                speedSource = speedSource,
                speedLimitSource = limitSource,
                r8SpeedMph = freshR8Speed,
                r8SpeedLimitMph = freshR8Limit,
                r8UpdatedAtMs = if (detectorGpsEligible) maxOf(r8SpeedAtMs, r8LimitAtMs) else 0L,
                carHardwareSpeedMph = freshCarHardwareSpeed,
                carHardwareUpdatedAtMs = if (freshCarHardwareSpeed != null) carHardwareSpeedAtMs else 0L
            ),
            speedKmh = if (speedSource == TelemetrySpeedSource.CAR_HARDWARE && carHardwareSpeedKmh != null) {
                carHardwareSpeedKmh!!
            } else {
                resolvedSpeed * 1.609344
            }
        )
    }

    data class ResolvedSpeedTelemetry(
        val speedMph: Double,
        val speedLimitMph: Int?,
        val snapshot: SpeedSourceSnapshot,
        val speedKmh: Double = speedMph * 1.609344
    )
}
