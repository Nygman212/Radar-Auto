package com.example.service

import com.example.state.PollingModeState
import com.example.state.PollingTier
import com.example.state.RadarHudSettings

/**
 * Speed-adaptive WzSabre & telemetry polling scheduler conserving cellular data,
 * API quota, and battery based on arbitrated vehicle speed:
 *
 * When [RadarHudSettings.adaptivePollingEnabled] is enabled:
 * - **HIGHWAY (`> 55 mph`)**: WzSabre FETCH every **45s** (Aircraft 25s, SpeedLimit 8s, Traffic 60s)
 * - **SUBURBAN (`20–55 mph`)**: WzSabre FETCH every **75s** (Aircraft 45s, SpeedLimit 12s, Traffic 90s)
 * - **CONGESTED (`3–19 mph`)**: WzSabre FETCH every **120s** (Aircraft 60s, SpeedLimit 15s, Traffic 120s)
 * - **STATIONARY_PAUSED (`< 3 mph` for `> 2 minutes`)**: Pause automatic background WzSabre FETCH
 *   (`sabreIntervalSec = 0`, `isSabrePaused = true`) until vehicle resumes movement (`> 5 mph`)
 *   or a manual refresh is requested.
 *
 * When [RadarHudSettings.adaptivePollingEnabled] is disabled, falls back to the user's configured
 * fixed [RadarHudSettings.sabrePollingIntervalSec] without stationary pausing.
 */
class AdaptivePollingPolicy {

    private var stationarySinceMs: Long? = null
    private var totalCallsSaved: Int = 0
    private var currentTier: PollingTier = PollingTier.SUBURBAN
    private var lastTransitionReason: String = "Initial suburban polling"

    fun onSpeedSample(
        speedMph: Double,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ): PollingModeState {
        val safeSpeed = if (speedMph.isFinite() && speedMph >= 0.0) speedMph else 0.0

        if (!settings.adaptivePollingEnabled) {
            stationarySinceMs = null
            currentTier = PollingTier.SUBURBAN
            lastTransitionReason = "Fixed polling (adaptive disabled)"
            return PollingModeState(
                tier = PollingTier.SUBURBAN,
                sabreIntervalSec = settings.sabrePollingIntervalSec.coerceIn(10, 180),
                aircraftIntervalSec = 35,
                speedLimitIntervalSec = 12,
                trafficIntervalSec = 90,
                estimatedCallsSaved = totalCallsSaved,
                isSabrePaused = false,
                lastTransitionReason = lastTransitionReason
            )
        }

        val previousTier = currentTier
        val nextTier = when {
            // Hysteresis: once stationary-paused, remain paused until movement exceeds 5 mph
            previousTier == PollingTier.STATIONARY_PAUSED && safeSpeed <= RESUME_MOVEMENT_MPH -> {
                PollingTier.STATIONARY_PAUSED
            }
            safeSpeed < STATIONARY_SPEED_MPH -> {
                val start = stationarySinceMs ?: nowMs.also { stationarySinceMs = it }
                if ((nowMs - start) >= STATIONARY_PAUSE_THRESHOLD_MS) {
                    PollingTier.STATIONARY_PAUSED
                } else {
                    PollingTier.CONGESTED
                }
            }
            safeSpeed > HIGHWAY_MIN_SPEED_MPH -> {
                stationarySinceMs = null
                PollingTier.HIGHWAY
            }
            safeSpeed >= SUBURBAN_MIN_SPEED_MPH -> {
                stationarySinceMs = null
                PollingTier.SUBURBAN
            }
            else -> {
                // 3..19 mph (or > 5 mph resuming from stationary)
                stationarySinceMs = null
                PollingTier.CONGESTED
            }
        }

        if (nextTier != previousTier) {
            lastTransitionReason = formatTransitionReason(previousTier, nextTier, safeSpeed)
        }
        currentTier = nextTier

        return when (nextTier) {
            PollingTier.STATIONARY_PAUSED -> PollingModeState(
                tier = PollingTier.STATIONARY_PAUSED,
                sabreIntervalSec = 0, // paused until > 5 mph or manual refresh
                aircraftIntervalSec = 120,
                speedLimitIntervalSec = 0,
                trafficIntervalSec = 0,
                estimatedCallsSaved = totalCallsSaved,
                isSabrePaused = true,
                lastTransitionReason = lastTransitionReason
            )
            PollingTier.CONGESTED -> PollingModeState(
                tier = PollingTier.CONGESTED,
                sabreIntervalSec = CONGESTED_SABRE_INTERVAL_SEC,
                aircraftIntervalSec = 60,
                speedLimitIntervalSec = 15,
                trafficIntervalSec = 120,
                estimatedCallsSaved = totalCallsSaved,
                isSabrePaused = false,
                lastTransitionReason = lastTransitionReason
            )
            PollingTier.SUBURBAN -> PollingModeState(
                tier = PollingTier.SUBURBAN,
                sabreIntervalSec = SUBURBAN_SABRE_INTERVAL_SEC,
                aircraftIntervalSec = 45,
                speedLimitIntervalSec = 12,
                trafficIntervalSec = 90,
                estimatedCallsSaved = totalCallsSaved,
                isSabrePaused = false,
                lastTransitionReason = lastTransitionReason
            )
            PollingTier.HIGHWAY -> PollingModeState(
                tier = PollingTier.HIGHWAY,
                sabreIntervalSec = HIGHWAY_SABRE_INTERVAL_SEC,
                aircraftIntervalSec = 25,
                speedLimitIntervalSec = 8,
                trafficIntervalSec = 60,
                estimatedCallsSaved = totalCallsSaved,
                isSabrePaused = false,
                lastTransitionReason = lastTransitionReason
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
        currentTier = PollingTier.SUBURBAN
        lastTransitionReason = "Reset to suburban polling"
    }

    private fun formatTransitionReason(
        from: PollingTier,
        to: PollingTier,
        speedMph: Double
    ): String {
        val speedInt = kotlin.math.round(speedMph).toInt()
        val cadence = when (to) {
            PollingTier.HIGHWAY -> "${HIGHWAY_SABRE_INTERVAL_SEC}s"
            PollingTier.SUBURBAN -> "${SUBURBAN_SABRE_INTERVAL_SEC}s"
            PollingTier.CONGESTED -> "${CONGESTED_SABRE_INTERVAL_SEC}s"
            PollingTier.STATIONARY_PAUSED -> "PAUSED"
        }
        return "${from.label} -> ${to.label} ($cadence @ $speedInt mph)"
    }

    companion object {
        const val HIGHWAY_MIN_SPEED_MPH: Double = 55.0
        const val SUBURBAN_MIN_SPEED_MPH: Double = 20.0
        const val STATIONARY_SPEED_MPH: Double = 3.0
        const val RESUME_MOVEMENT_MPH: Double = 5.0
        const val STATIONARY_PAUSE_THRESHOLD_MS: Long = 120_000L // 2 minutes

        const val HIGHWAY_SABRE_INTERVAL_SEC: Int = 45
        const val SUBURBAN_SABRE_INTERVAL_SEC: Int = 75
        const val CONGESTED_SABRE_INTERVAL_SEC: Int = 120
    }
}
