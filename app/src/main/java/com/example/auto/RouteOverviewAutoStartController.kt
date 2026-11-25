package com.example.auto

import kotlin.math.ceil

/**
 * Pure, deterministic state machine governing the Android Auto Route Overview 30-second
 * motion auto-start countdown.
 *
 * Behavior:
 * - While parked or below [MOTION_THRESHOLD_MPH] (5 mph), the route overview stays open
 *   indefinitely with no countdown so the driver can inspect alternative routes freely.
 * - As soon as vehicle speed exceeds [MOTION_THRESHOLD_MPH] while in Route Overview mode,
 *   a 30-second countdown starts and displays live remaining seconds on the `"Go"` button
 *   (e.g., `"Go (24s)"`).
 * - Manually tapping an alternative route immediately cancels/resets the timer so the driver
 *   gets a fresh 30-second window (if still rolling) or returns to idle (if parked).
 * - Reaching 0 seconds emits [Snapshot.shouldAutoStartNow] = `true` to automatically commit
 *   the selected route into active turn-by-turn navigation.
 */
class RouteOverviewAutoStartController {

    companion object {
        const val MOTION_THRESHOLD_MPH: Double = 5.0
        const val AUTO_START_DURATION_SECONDS: Int = 30
        const val AUTO_START_DURATION_MS: Long = 30_000L
    }

    data class Snapshot(
        val isOverviewActive: Boolean = false,
        val isCountingDown: Boolean = false,
        val remainingSeconds: Int = AUTO_START_DURATION_SECONDS,
        val motionStartedAtMs: Long? = null,
        val shouldAutoStartNow: Boolean = false
    ) {
        fun formatGoButtonLabel(): String {
            return if (isCountingDown && remainingSeconds in 1..AUTO_START_DURATION_SECONDS) {
                "Go (${remainingSeconds}s)"
            } else {
                "Go"
            }
        }
    }

    private var overviewActive: Boolean = false
    private var motionStartedAtMs: Long? = null
    private var autoStartFired: Boolean = false

    fun enterOverview(): Snapshot {
        overviewActive = true
        motionStartedAtMs = null
        autoStartFired = false
        return Snapshot(
            isOverviewActive = true,
            isCountingDown = false,
            remainingSeconds = AUTO_START_DURATION_SECONDS,
            motionStartedAtMs = null,
            shouldAutoStartNow = false
        )
    }

    fun exitOverview(): Snapshot {
        overviewActive = false
        motionStartedAtMs = null
        autoStartFired = false
        return Snapshot()
    }

    /**
     * Cancels and resets any active countdown when the user manually interacts with
     * alternative routes on the overview map or bottom route-switcher bar.
     */
    fun onUserInteractedWithAlternatives(): Snapshot {
        motionStartedAtMs = null
        autoStartFired = false
        return Snapshot(
            isOverviewActive = overviewActive,
            isCountingDown = false,
            remainingSeconds = AUTO_START_DURATION_SECONDS,
            motionStartedAtMs = null,
            shouldAutoStartNow = false
        )
    }

    fun currentSnapshot(nowMs: Long = System.currentTimeMillis()): Snapshot {
        if (!overviewActive) return Snapshot()
        val started = motionStartedAtMs ?: return Snapshot(
            isOverviewActive = true,
            isCountingDown = false,
            remainingSeconds = AUTO_START_DURATION_SECONDS,
            motionStartedAtMs = null,
            shouldAutoStartNow = false
        )
        val elapsedMs = (nowMs - started).coerceAtLeast(0L)
        val remainingMs = (AUTO_START_DURATION_MS - elapsedMs).coerceAtLeast(0L)
        val remainingSec = ceil(remainingMs / 1000.0).toInt().coerceIn(0, AUTO_START_DURATION_SECONDS)
        return Snapshot(
            isOverviewActive = true,
            isCountingDown = !autoStartFired && remainingMs > 0L,
            remainingSeconds = remainingSec,
            motionStartedAtMs = started,
            shouldAutoStartNow = false
        )
    }

    /**
     * Advances the countdown timer using live vehicle speed (CarHardware speed or GPS speed).
     */
    fun onTick(
        speedMph: Double,
        nowMs: Long = System.currentTimeMillis()
    ): Snapshot {
        if (!overviewActive || autoStartFired) {
            return Snapshot(isOverviewActive = overviewActive)
        }

        val safeSpeedMph = if (speedMph.isFinite()) speedMph.coerceAtLeast(0.0) else 0.0
        if (motionStartedAtMs == null) {
            if (safeSpeedMph > MOTION_THRESHOLD_MPH) {
                motionStartedAtMs = nowMs
                return Snapshot(
                    isOverviewActive = true,
                    isCountingDown = true,
                    remainingSeconds = AUTO_START_DURATION_SECONDS,
                    motionStartedAtMs = nowMs,
                    shouldAutoStartNow = false
                )
            }
            return Snapshot(
                isOverviewActive = true,
                isCountingDown = false,
                remainingSeconds = AUTO_START_DURATION_SECONDS,
                motionStartedAtMs = null,
                shouldAutoStartNow = false
            )
        }

        val started = motionStartedAtMs!!
        val elapsedMs = (nowMs - started).coerceAtLeast(0L)
        if (elapsedMs >= AUTO_START_DURATION_MS) {
            autoStartFired = true
            overviewActive = false
            motionStartedAtMs = null
            return Snapshot(
                isOverviewActive = false,
                isCountingDown = false,
                remainingSeconds = 0,
                motionStartedAtMs = started,
                shouldAutoStartNow = true
            )
        }

        val remainingMs = (AUTO_START_DURATION_MS - elapsedMs).coerceAtLeast(1L)
        val remainingSec = ceil(remainingMs / 1000.0).toInt().coerceIn(1, AUTO_START_DURATION_SECONDS)
        return Snapshot(
            isOverviewActive = true,
            isCountingDown = true,
            remainingSeconds = remainingSec,
            motionStartedAtMs = started,
            shouldAutoStartNow = false
        )
    }
}
