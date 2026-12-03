package com.example.service

import com.example.state.SpeedLimitSource
import com.example.state.SpeedSourceSnapshot
import com.example.state.TelemetrySpeedSource

/**
 * Enforces strict telemetry source priority:
 * 1. Current Speed: Primary Uniden R8 speed first (when connected & fresh within [R8_SPEED_TTL_MS]),
 *    with automatic fallback to GPS / TomTom location speed when unavailable or stale.
 * 2. Speed Limit: Primary Uniden R8 speed limit first (when connected & fresh within [R8_LIMIT_TTL_MS]),
 *    with automatic fallback to TomTom Reverse Geocode API when unavailable or stale.
 */
class SpeedSourceArbitrator {

    companion object {
        const val R8_SPEED_TTL_MS: Long = 3_500L
        const val R8_LIMIT_TTL_MS: Long = 15_000L
    }

    private var r8SpeedMph: Double? = null
    private var r8SpeedAtMs: Long = 0L
    private var r8SpeedLimitMph: Int? = null
    private var r8LimitAtMs: Long = 0L

    private var gpsSpeedMph: Double? = null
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

    fun onGpsSpeed(speedMph: Double) {
        if (speedMph.isFinite() && speedMph >= 0.0) {
            gpsSpeedMph = speedMph
        }
    }

    fun onTomTomSpeedLimit(limitMph: Int?) {
        tomTomLimitMph = limitMph?.takeIf { it in 5..100 }
    }

    fun resolve(
        r8Connected: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        supportsDetectorGps: Boolean = true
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

        val resolvedSpeed: Double
        val speedSource: TelemetrySpeedSource
        when {
            freshR8Speed != null -> {
                resolvedSpeed = freshR8Speed
                speedSource = TelemetrySpeedSource.UNIDEN_R8
            }
            gpsSpeedMph != null -> {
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
                r8UpdatedAtMs = if (detectorGpsEligible) maxOf(r8SpeedAtMs, r8LimitAtMs) else 0L
            )
        )
    }

    data class ResolvedSpeedTelemetry(
        val speedMph: Double,
        val speedLimitMph: Int?,
        val snapshot: SpeedSourceSnapshot
    )
}
