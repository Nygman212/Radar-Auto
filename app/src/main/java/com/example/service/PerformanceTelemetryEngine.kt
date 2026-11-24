package com.example.service

import com.example.state.PerformanceMetricType
import com.example.state.PerformanceRunRecord
import com.example.state.PerformanceSummaryState
import java.util.UUID

/**
 * Deterministic real-time vehicle performance telemetry calculator.
 *
 * Measures with linear timestamp interpolation between speed samples:
 * - Standing Acceleration: 0–30 mph, 0–40 mph, 0–60 mph
 * - Rolling Acceleration: 20–40 mph, 30–60 mph
 * - Distance & Braking: Quarter Mile (1,320 ft) elapsed time + trap speed, and Braking Distance (ft)
 * - Personal Bests: All-Time Bests (persisted in Room) + Current Trip Bests
 */
class PerformanceTelemetryEngine {

    companion object {
        const val LAUNCH_STANDSTILL_MPH: Double = 2.0
        const val LAUNCH_START_MPH: Double = 3.0
        const val QUARTER_MILE_FEET: Double = 1320.0
        const val BRAKING_MIN_START_MPH: Double = 25.0
        const val BRAKING_DECEL_TRIGGER_MPH_PER_SEC: Double = 5.5
        const val MPH_TO_FEET_PER_SEC: Double = 1.4666667
        private const val MAX_RUN_DURATION_SEC: Double = 35.0
        private const val MAX_BRAKING_DURATION_SEC: Double = 15.0
        private const val MIN_VALID_TIME_SEC: Double = 0.5
        private const val MAX_SAMPLE_GAP_SEC: Double = 3.0
    }

    private var prevSpeedMph: Double? = null
    private var prevTimeMs: Long = 0L

    // Standing launch state (0-30, 0-40, 0-60, Quarter Mile)
    private var launchArmed: Boolean = false
    private var launchActive: Boolean = false
    private var launchStartMs: Long = 0L
    private var launchDistanceFeet: Double = 0.0
    private var launchPeakSpeedMph: Double = 0.0
    private var recorded0To30: Boolean = false
    private var recorded0To40: Boolean = false
    private var recorded0To60: Boolean = false
    private var recordedQuarterMile: Boolean = false

    // Rolling pull state (20-40, 30-60)
    private var roll20StartMs: Long? = null
    private var roll30StartMs: Long? = null

    // Braking distance state
    private var brakingActive: Boolean = false
    private var brakingStartMs: Long = 0L
    private var brakingStartSpeedMph: Double = 0.0
    private var brakingDistanceFeet: Double = 0.0

    private val allTimeBests = mutableMapOf<PerformanceMetricType, PerformanceRunRecord>()
    private val tripBests = mutableMapOf<PerformanceMetricType, PerformanceRunRecord>()
    private val recentRuns = ArrayDeque<PerformanceRunRecord>()
    private var currentTripSessionId: String = ""
    private var isHoldingLastTrip: Boolean = false
    private var pendingResetOnNextTrip: Boolean = false

    fun seedPersistedRuns(
        runs: List<PerformanceRunRecord>,
        lastTripSessionId: String? = null,
        holdAsLastTrip: Boolean = false
    ) {
        allTimeBests.clear()
        recentRuns.clear()
        val sorted = runs.sortedByDescending { it.recordedAtMs }
        for (run in sorted) {
            if (recentRuns.size < 40) {
                recentRuns.addLast(run)
            }
            val existing = allTimeBests[run.metricType]
            if (existing == null || run.value < existing.value) {
                allTimeBests[run.metricType] = run
            }
        }

        // Update 4.1: Restore the last completed/recorded trip's bests across app restarts
        // and hold them visible until a new trip is initiated.
        val resolvedSessionId = lastTripSessionId?.takeIf { it.isNotBlank() }
            ?: sorted.firstOrNull { it.tripSessionId.isNotBlank() }?.tripSessionId
        if (holdAsLastTrip && !resolvedSessionId.isNullOrBlank()) {
            tripBests.clear()
            for (run in sorted) {
                if (run.tripSessionId == resolvedSessionId) {
                    val existing = tripBests[run.metricType]
                    if (existing == null || run.value < existing.value) {
                        tripBests[run.metricType] = run
                    }
                }
            }
            currentTripSessionId = resolvedSessionId
            isHoldingLastTrip = tripBests.isNotEmpty()
            pendingResetOnNextTrip = tripBests.isNotEmpty()
        }
    }

    /**
     * Marks the current trip as stopped WITHOUT clearing [tripBests].
     * Retains the last trip's Performance tab values until a new trip actually starts.
     */
    fun markTripStopped() {
        resetActiveTrackers()
        if (tripBests.isNotEmpty()) {
            isHoldingLastTrip = true
            pendingResetOnNextTrip = true
        }
    }

    /**
     * If the engine is currently holding the previous trip's stats after a stop/restart and the
     * vehicle starts moving into a new trip (>= 5 mph), reset held trip bests for the new trip.
     */
    fun consumePendingResetIfMoving(speedMph: Double, newSessionId: String): Boolean {
        if (!pendingResetOnNextTrip || speedMph < 5.0) return false
        startNewTrip(newSessionId)
        return true
    }

    fun startNewTrip(newSessionId: String = "") {
        tripBests.clear()
        currentTripSessionId = newSessionId
        isHoldingLastTrip = false
        pendingResetOnNextTrip = false
        resetActiveTrackers()
    }

    fun clearAllRecords() {
        allTimeBests.clear()
        tripBests.clear()
        recentRuns.clear()
        currentTripSessionId = ""
        isHoldingLastTrip = false
        pendingResetOnNextTrip = false
        resetActiveTrackers()
    }

    private fun resetActiveTrackers() {
        launchArmed = false
        launchActive = false
        launchStartMs = 0L
        launchDistanceFeet = 0.0
        launchPeakSpeedMph = 0.0
        recorded0To30 = false
        recorded0To40 = false
        recorded0To60 = false
        recordedQuarterMile = false
        roll20StartMs = null
        roll30StartMs = null
        brakingActive = false
        brakingStartMs = 0L
        brakingStartSpeedMph = 0.0
        brakingDistanceFeet = 0.0
    }

    /**
     * Feeds a speed sample (mph) at [timestampMs] and returns newly completed [PerformanceRunRecord]s
     * along with the updated [PerformanceSummaryState].
     */
    fun onSpeedSample(
        speedMph: Double,
        timestampMs: Long,
        tripSessionId: String = ""
    ): Pair<List<PerformanceRunRecord>, PerformanceSummaryState> {
        val cleanSpeed = speedMph.coerceIn(0.0, 240.0)
        val newRecords = mutableListOf<PerformanceRunRecord>()

        val pSpeed = prevSpeedMph
        val pTime = prevTimeMs
        prevSpeedMph = cleanSpeed
        prevTimeMs = timestampMs

        if (pSpeed == null || timestampMs <= pTime) {
            if (cleanSpeed <= LAUNCH_STANDSTILL_MPH) {
                launchArmed = true
            }
            return newRecords to buildSummary()
        }

        val dtSec = (timestampMs - pTime) / 1_000.0
        if (dtSec > MAX_SAMPLE_GAP_SEC) {
            resetActiveTrackers()
            if (cleanSpeed <= LAUNCH_STANDSTILL_MPH) launchArmed = true
            return newRecords to buildSummary()
        }

        val avgSpeedFps = ((pSpeed + cleanSpeed) * 0.5) * MPH_TO_FEET_PER_SEC
        val stepFeet = avgSpeedFps * dtSec
        val accelMphPerSec = (cleanSpeed - pSpeed) / dtSec

        // ── 1. Standing Launch Detection (0-30, 0-40, 0-60, Quarter Mile) ──
        if (cleanSpeed <= LAUNCH_STANDSTILL_MPH) {
            if (brakingActive && brakingDistanceFeet >= 15.0 && brakingStartSpeedMph >= BRAKING_MIN_START_MPH) {
                val rec = emitRecord(
                    metricType = PerformanceMetricType.BRAKING_DISTANCE,
                    value = brakingDistanceFeet,
                    startSpeed = brakingStartSpeedMph,
                    endSpeed = cleanSpeed,
                    peakSpeed = brakingStartSpeedMph,
                    timestampMs = timestampMs,
                    tripSessionId = tripSessionId
                )
                newRecords.add(rec)
            }
            brakingActive = false
            launchActive = false
            launchArmed = true
            launchDistanceFeet = 0.0
            launchPeakSpeedMph = 0.0
            recorded0To30 = false
            recorded0To40 = false
            recorded0To60 = false
            recordedQuarterMile = false
            roll20StartMs = null
            roll30StartMs = null
        } else {
            if (launchArmed && !launchActive && cleanSpeed >= LAUNCH_START_MPH) {
                launchArmed = false
                launchActive = true
                launchStartMs = interpolateThresholdTimeMs(pTime, pSpeed, timestampMs, cleanSpeed, LAUNCH_STANDSTILL_MPH)
                launchDistanceFeet = stepFeet
                launchPeakSpeedMph = cleanSpeed
            } else if (launchActive) {
                val elapsedSec = (timestampMs - launchStartMs) / 1_000.0
                if (elapsedSec > MAX_RUN_DURATION_SEC || accelMphPerSec < -6.0) {
                    launchActive = false
                } else {
                    val prevDist = launchDistanceFeet
                    launchDistanceFeet += stepFeet
                    if (cleanSpeed > launchPeakSpeedMph) launchPeakSpeedMph = cleanSpeed

                    if (!recorded0To30 && pSpeed < 30.0 && cleanSpeed >= 30.0) {
                        val hitMs = interpolateThresholdTimeMs(pTime, pSpeed, timestampMs, cleanSpeed, 30.0)
                        val sec = (hitMs - launchStartMs) / 1_000.0
                        if (sec in MIN_VALID_TIME_SEC..MAX_RUN_DURATION_SEC) {
                            recorded0To30 = true
                            newRecords.add(
                                emitRecord(PerformanceMetricType.ZERO_TO_30, sec, 0.0, 30.0, launchPeakSpeedMph, hitMs, tripSessionId)
                            )
                        }
                    }
                    if (!recorded0To40 && pSpeed < 40.0 && cleanSpeed >= 40.0) {
                        val hitMs = interpolateThresholdTimeMs(pTime, pSpeed, timestampMs, cleanSpeed, 40.0)
                        val sec = (hitMs - launchStartMs) / 1_000.0
                        if (sec in MIN_VALID_TIME_SEC..MAX_RUN_DURATION_SEC) {
                            recorded0To40 = true
                            newRecords.add(
                                emitRecord(PerformanceMetricType.ZERO_TO_40, sec, 0.0, 40.0, launchPeakSpeedMph, hitMs, tripSessionId)
                            )
                        }
                    }
                    if (!recorded0To60 && pSpeed < 60.0 && cleanSpeed >= 60.0) {
                        val hitMs = interpolateThresholdTimeMs(pTime, pSpeed, timestampMs, cleanSpeed, 60.0)
                        val sec = (hitMs - launchStartMs) / 1_000.0
                        if (sec in MIN_VALID_TIME_SEC..MAX_RUN_DURATION_SEC) {
                            recorded0To60 = true
                            newRecords.add(
                                emitRecord(PerformanceMetricType.ZERO_TO_60, sec, 0.0, 60.0, launchPeakSpeedMph, hitMs, tripSessionId)
                            )
                        }
                    }
                    if (!recordedQuarterMile && prevDist < QUARTER_MILE_FEET && launchDistanceFeet >= QUARTER_MILE_FEET) {
                        val frac = ((QUARTER_MILE_FEET - prevDist) / (launchDistanceFeet - prevDist).coerceAtLeast(0.01))
                            .coerceIn(0.0, 1.0)
                        val hitMs = pTime + ((timestampMs - pTime) * frac).toLong()
                        val trapSpeed = pSpeed + (cleanSpeed - pSpeed) * frac
                        val sec = (hitMs - launchStartMs) / 1_000.0
                        if (sec in 6.0..MAX_RUN_DURATION_SEC) {
                            recordedQuarterMile = true
                            newRecords.add(
                                emitRecord(PerformanceMetricType.QUARTER_MILE, sec, 0.0, trapSpeed, launchPeakSpeedMph, hitMs, tripSessionId)
                            )
                        }
                        launchActive = false
                    }
                }
            }

            // ── 2. Rolling Pulls (20–40 mph and 30–60 mph) ──
            if (pSpeed < 20.0 && cleanSpeed >= 20.0) {
                roll20StartMs = interpolateThresholdTimeMs(pTime, pSpeed, timestampMs, cleanSpeed, 20.0)
            } else if (cleanSpeed < 18.0) {
                roll20StartMs = null
            }
            val start20 = roll20StartMs
            if (start20 != null && pSpeed < 40.0 && cleanSpeed >= 40.0) {
                val hitMs = interpolateThresholdTimeMs(pTime, pSpeed, timestampMs, cleanSpeed, 40.0)
                val sec = (hitMs - start20) / 1_000.0
                if (sec in MIN_VALID_TIME_SEC..25.0) {
                    newRecords.add(
                        emitRecord(PerformanceMetricType.TWENTY_TO_40, sec, 20.0, 40.0, cleanSpeed, hitMs, tripSessionId)
                    )
                }
                roll20StartMs = null
            }

            if (pSpeed < 30.0 && cleanSpeed >= 30.0) {
                roll30StartMs = interpolateThresholdTimeMs(pTime, pSpeed, timestampMs, cleanSpeed, 30.0)
            } else if (cleanSpeed < 28.0) {
                roll30StartMs = null
            }
            val start30 = roll30StartMs
            if (start30 != null && pSpeed < 60.0 && cleanSpeed >= 60.0) {
                val hitMs = interpolateThresholdTimeMs(pTime, pSpeed, timestampMs, cleanSpeed, 60.0)
                val sec = (hitMs - start30) / 1_000.0
                if (sec in MIN_VALID_TIME_SEC..30.0) {
                    newRecords.add(
                        emitRecord(PerformanceMetricType.THIRTY_TO_60, sec, 30.0, 60.0, cleanSpeed, hitMs, tripSessionId)
                    )
                }
                roll30StartMs = null
            }

            // ── 3. Braking Distance (hard deceleration from >= 25 mph to full stop) ──
            if (!brakingActive && pSpeed >= BRAKING_MIN_START_MPH && accelMphPerSec <= -BRAKING_DECEL_TRIGGER_MPH_PER_SEC) {
                brakingActive = true
                brakingStartMs = pTime
                brakingStartSpeedMph = pSpeed
                brakingDistanceFeet = stepFeet
            } else if (brakingActive) {
                val brakeElapsed = (timestampMs - brakingStartMs) / 1_000.0
                if (brakeElapsed > MAX_BRAKING_DURATION_SEC || accelMphPerSec > 2.0) {
                    brakingActive = false
                    brakingDistanceFeet = 0.0
                } else {
                    brakingDistanceFeet += stepFeet
                }
            }
        }

        return newRecords to buildSummary()
    }

    private fun interpolateThresholdTimeMs(
        t0: Long,
        v0: Double,
        t1: Long,
        v1: Double,
        target: Double
    ): Long {
        val dv = v1 - v0
        if (dv <= 0.001) return t1
        val frac = ((target - v0) / dv).coerceIn(0.0, 1.0)
        return t0 + ((t1 - t0) * frac).toLong()
    }

    private fun emitRecord(
        metricType: PerformanceMetricType,
        value: Double,
        startSpeed: Double,
        endSpeed: Double,
        peakSpeed: Double,
        timestampMs: Long,
        tripSessionId: String
    ): PerformanceRunRecord {
        val rec = PerformanceRunRecord(
            id = "perf_${metricType.name}_${UUID.randomUUID()}",
            metricType = metricType,
            value = value,
            startSpeedMph = startSpeed,
            endSpeedMph = endSpeed,
            peakSpeedMph = peakSpeed,
            recordedAtMs = timestampMs,
            tripSessionId = tripSessionId
        )
        val bestAll = allTimeBests[metricType]
        if (bestAll == null || rec.value < bestAll.value) {
            allTimeBests[metricType] = rec
        }
        val bestTrip = tripBests[metricType]
        if (bestTrip == null || rec.value < bestTrip.value) {
            tripBests[metricType] = rec
        }
        if (tripSessionId.isNotBlank()) {
            currentTripSessionId = tripSessionId
        }
        isHoldingLastTrip = false
        pendingResetOnNextTrip = false
        recentRuns.addFirst(rec)
        while (recentRuns.size > 40) {
            recentRuns.removeLast()
        }
        return rec
    }

    fun buildSummary(): PerformanceSummaryState {
        val status = when {
            brakingActive -> "Measuring Braking Distance (${brakingDistanceFeet.toInt()} ft)..."
            launchActive -> "Timing Standing Launch (${launchDistanceFeet.toInt()} ft)..."
            launchArmed -> "Launch Armed (0 mph — Accelerate to Time)"
            roll30StartMs != null -> "Timing 30–60 mph Rolling Pull..."
            roll20StartMs != null -> "Timing 20–40 mph Rolling Pull..."
            isHoldingLastTrip && tripBests.isNotEmpty() -> "Showing Last Trip Results — Resets on Next Trip"
            else -> "Ready — Stop for 0–60 / 1/4 Mi or Roll 20–40 / 30–60"
        }
        return PerformanceSummaryState(
            allTimeBests = allTimeBests.toMap(),
            tripBests = tripBests.toMap(),
            recentRuns = recentRuns.toList(),
            liveRunStatus = status,
            isLaunchArmed = launchArmed || launchActive,
            isBrakingActive = brakingActive,
            tripSessionId = currentTripSessionId,
            isHoldingLastTrip = isHoldingLastTrip && tripBests.isNotEmpty()
        )
    }
}
