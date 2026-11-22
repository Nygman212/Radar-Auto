package com.example.service

import com.example.state.PollingModeState
import com.example.state.PollingTier
import com.example.state.RadarHudSettings

/**
 * Speed-adaptive polling scheduler conserving cellular data, TomTom/ADS-B API quota, and battery:
 * - PARKED (< 2 mph for > 45s): SABRE/Aircraft slow to 120s; SpeedLimit & Traffic pause until movement
 * - CITY (2-45 mph): uses configured SABRE cadence, 45s Aircraft, 12s SpeedLimit, 90s Traffic
 * - HIGHWAY (> 45 mph): faster SABRE cadence, 25s Aircraft, 8s SpeedLimit, 60s Traffic
 */
class AdaptivePollingPolicy {

    private var stationarySinceMs: Long? = null
    private var totalCallsSaved: Int = 0
    private var currentTier: PollingTier = PollingTier.CITY

    fun onSpeedSample(
        speedMph: Double,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): PollingModeState {
        if (!settings.adaptivePollingEnabled) {
            stationarySinceMs = null
            currentTier = PollingTier.CITY
            return PollingModeState(
                tier = PollingTier.CITY,
                sabreIntervalSec = settings.sabrePollingIntervalSec.coerceIn(10, 120),
                aircraftIntervalSec = 35,
                speedLimitIntervalSec = 12,
                trafficIntervalSec = 90,
                estimatedCallsSaved = totalCallsSaved
            )
        }

        val tier = when {
            speedMph < 2.0 -> {
                val start = stationarySinceMs ?: nowMs.also { stationarySinceMs = it }
                if ((nowMs - start) >= PARKED_THRESHOLD_MS) PollingTier.PARKED else currentTier.takeIf { it != PollingTier.HIGHWAY } ?: PollingTier.CITY
            }
            speedMph > 45.0 -> {
                stationarySinceMs = null
                PollingTier.HIGHWAY
            }
            else -> {
                stationarySinceMs = null
                PollingTier.CITY
            }
        }
        currentTier = tier

        val userSabre = settings.sabrePollingIntervalSec.coerceIn(10, 60)
        return when (tier) {
            PollingTier.PARKED -> PollingModeState(
                tier = PollingTier.PARKED,
                sabreIntervalSec = 120,
                aircraftIntervalSec = 120,
                speedLimitIntervalSec = 0, // paused while parked
                trafficIntervalSec = 0, // paused while parked
                estimatedCallsSaved = totalCallsSaved
            )
            PollingTier.CITY -> PollingModeState(
                tier = PollingTier.CITY,
                sabreIntervalSec = userSabre,
                aircraftIntervalSec = 45,
                speedLimitIntervalSec = 12,
                trafficIntervalSec = 90,
                estimatedCallsSaved = totalCallsSaved
            )
            PollingTier.HIGHWAY -> PollingModeState(
                tier = PollingTier.HIGHWAY,
                sabreIntervalSec = minOf(userSabre, 15),
                aircraftIntervalSec = 25,
                speedLimitIntervalSec = 8,
                trafficIntervalSec = 60,
                estimatedCallsSaved = totalCallsSaved
            )
        }
    }

    fun recordSkippedPoll(count: Int = 1): Int {
        totalCallsSaved += count.coerceAtLeast(1)
        return totalCallsSaved
    }

    fun reset() {
        stationarySinceMs = null
        totalCallsSaved = 0
        currentTier = PollingTier.CITY
    }

    companion object {
        internal const val PARKED_THRESHOLD_MS = 45_000L
    }
}
