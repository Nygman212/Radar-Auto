package com.example.service

import com.example.state.PerformanceBenchmarkCategory
import com.example.state.PerformanceMetricType
import com.example.state.PerformanceRunRecord
import com.example.state.PerformanceSummaryState
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Deterministic real-time vehicle performance telemetry calculator driven strictly by
 * GPS Doppler / vehicle speed telemetry (Uniden R8 primary or GPS fallback — no phone
 * accelerometer integration).
 *
 * Measures with linear timestamp interpolation at threshold crossings and trapezoidal
 * speed-to-distance integration:
 * - Standing Acceleration:
 *   - Imperial: 0–30, 0–40, 0–55, 0–60, 0–75, 0–80, 0–100 mph
 *   - Metric:   0–50, 0–65, 0–90, 0–100, 0–120, 0–130, 0–160 km/h
 * - Rolling / Mid-Range:
 *   - Imperial: 5–60, 15–35, 20–40, 20–50, 30–60, 40–70 mph
 *   - Metric:   8–100, 25–55, 30–65, 30–80, 50–100, 65–115 km/h
 * - Distance Runs (elapsed time + trap speed; strictly excludes 1,000 m and 2,500 m):
 *   - Imperial: 1/8 Mile (201.168 m), 1/4 Mile (402.336 m), 500 m
 *   - Metric:   200 m, 400 m, 500 m
 * - Personal Bests: Independent per-benchmark All-Time Bests (persisted in Room) + Current Trip Bests
 */
class PerformanceTelemetryEngine {

    companion object {
        const val LAUNCH_STANDSTILL_MPH: Double = 2.0
        const val LAUNCH_START_MPH: Double = 3.0
        const val MPH_TO_METERS_PER_SEC: Double = 0.44704
        const val METERS_TO_FEET: Double = 3.2808399
        const val MAX_DISTANCE_RUN_METERS: Double = 500.0
        private const val MAX_STANDING_DURATION_SEC: Double = 45.0
        private const val MAX_ROLLING_DURATION_SEC: Double = 35.0
        private const val MIN_VALID_SPEED_RUN_SEC: Double = 0.5
        private const val MIN_VALID_DISTANCE_RUN_SEC: Double = 3.5
        private const val MAX_SAMPLE_GAP_SEC: Double = 3.0
        private const val ROLLING_HYSTERESIS_MPH: Double = 2.0
        private const val MAX_RECENT_RUNS: Int = 60
    }

    private var useMetricUnits: Boolean = false
    private var prevSpeedMph: Double? = null
    private var prevTimeMs: Long = 0L

    // Standing launch & distance state (0-55..0-100 / 0-90..0-160, 1/8 mi / 200 m, 1/4 mi / 400 m, 500 m)
    private var launchArmed: Boolean = false
    private var launchActive: Boolean = false
    private var launchStartMs: Long = 0L
    private var launchDistanceMeters: Double = 0.0
    private var launchPeakSpeedMph: Double = 0.0
    private val recordedLaunchMetrics = mutableSetOf<PerformanceMetricType>()

    // Independent rolling / mid-range trackers keyed by active-unit metric
    private val rollingStartTimesMs = mutableMapOf<PerformanceMetricType, Long>()

    private val allTimeBests = mutableMapOf<PerformanceMetricType, PerformanceRunRecord>()
    private val tripBests = mutableMapOf<PerformanceMetricType, PerformanceRunRecord>()
    private val recentRuns = ArrayDeque<PerformanceRunRecord>()
    private var currentTripSessionId: String = ""
    private var isHoldingLastTrip: Boolean = false
    private var pendingResetOnNextTrip: Boolean = false

    fun setUseMetricUnits(metric: Boolean) {
        if (useMetricUnits == metric) return
        useMetricUnits = metric
        // Clear any in-flight opposite-unit rolling timers cleanly on unit switch
        rollingStartTimesMs.keys.removeAll { !it.matchesUnits(metric) }
    }

    fun seedPersistedRuns(
        runs: List<PerformanceRunRecord>,
        lastTripSessionId: String? = null,
        holdAsLastTrip: Boolean = false
    ) {
        allTimeBests.clear()
        recentRuns.clear()
        val sorted = runs.sortedByDescending { it.recordedAtMs }
        for (run in sorted) {
            if (recentRuns.size < MAX_RECENT_RUNS) {
                recentRuns.addLast(run)
            }
            val existing = allTimeBests[run.metricType]
            if (existing == null || run.value < existing.value) {
                allTimeBests[run.metricType] = run
            }
        }

        // Restore the last completed/recorded trip's bests across app restarts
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

    /**
     * Resets an individual benchmark's All-Time Best, Current Trip Best, and matching run history.
     */
    fun resetMetric(metricType: PerformanceMetricType) {
        allTimeBests.remove(metricType)
        tripBests.remove(metricType)
        recentRuns.removeAll { it.metricType == metricType }
        recordedLaunchMetrics.remove(metricType)
        rollingStartTimesMs.remove(metricType)
        if (tripBests.isEmpty()) {
            isHoldingLastTrip = false
            pendingResetOnNextTrip = false
        }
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
        launchDistanceMeters = 0.0
        launchPeakSpeedMph = 0.0
        recordedLaunchMetrics.clear()
        rollingStartTimesMs.clear()
    }

    /**
     * Feeds a GPS Doppler / vehicle speed sample (mph) at [timestampMs] and returns newly
     * completed [PerformanceRunRecord]s along with the updated [PerformanceSummaryState].
     */
    fun onSpeedSample(
        speedMph: Double,
        timestampMs: Long,
        tripSessionId: String = "",
        useMetricUnits: Boolean = this.useMetricUnits
    ): Pair<List<PerformanceRunRecord>, PerformanceSummaryState> {
        setUseMetricUnits(useMetricUnits)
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

        val avgSpeedMps = ((pSpeed + cleanSpeed) * 0.5) * MPH_TO_METERS_PER_SEC
        val stepMeters = avgSpeedMps * dtSec
        val accelMphPerSec = (cleanSpeed - pSpeed) / dtSec

        // ── 1. Standing Launch & Distance Detection (GPS / vehicle speed threshold crossing) ──
        if (cleanSpeed <= LAUNCH_STANDSTILL_MPH) {
            launchActive = false
            launchArmed = true
            launchDistanceMeters = 0.0
            launchPeakSpeedMph = 0.0
            recordedLaunchMetrics.clear()
            rollingStartTimesMs.clear()
        } else {
            val activeStanding = PerformanceMetricType.forCategoryAndUnits(
                PerformanceBenchmarkCategory.STANDING,
                this.useMetricUnits
            )
            val activeDistances = PerformanceMetricType.forCategoryAndUnits(
                PerformanceBenchmarkCategory.DISTANCE,
                this.useMetricUnits
            )

            if (launchArmed && !launchActive && cleanSpeed >= LAUNCH_START_MPH) {
                launchArmed = false
                launchActive = true
                launchStartMs = interpolateThresholdTimeMs(
                    pTime,
                    pSpeed,
                    timestampMs,
                    cleanSpeed,
                    LAUNCH_STANDSTILL_MPH
                )
                launchDistanceMeters = stepMeters
                launchPeakSpeedMph = cleanSpeed
                recordedLaunchMetrics.clear()
            } else if (launchActive) {
                val elapsedSec = (timestampMs - launchStartMs) / 1_000.0
                if (elapsedSec > MAX_STANDING_DURATION_SEC || accelMphPerSec < -6.0) {
                    launchActive = false
                } else {
                    val prevDistMeters = launchDistanceMeters
                    launchDistanceMeters += stepMeters
                    if (cleanSpeed > launchPeakSpeedMph) launchPeakSpeedMph = cleanSpeed

                    // Standing speed benchmarks (0-55/60/75/80/100 mph or 0-90/100/120/130/160 km/h)
                    for (metric in activeStanding) {
                        if (metric !in recordedLaunchMetrics &&
                            pSpeed < metric.targetSpeedMph &&
                            cleanSpeed >= metric.targetSpeedMph
                        ) {
                            val hitMs = interpolateThresholdTimeMs(
                                pTime,
                                pSpeed,
                                timestampMs,
                                cleanSpeed,
                                metric.targetSpeedMph
                            )
                            val sec = (hitMs - launchStartMs) / 1_000.0
                            if (sec in MIN_VALID_SPEED_RUN_SEC..MAX_STANDING_DURATION_SEC) {
                                recordedLaunchMetrics.add(metric)
                                newRecords.add(
                                    emitRecord(
                                        metricType = metric,
                                        value = sec,
                                        startSpeed = 0.0,
                                        endSpeed = metric.targetSpeedMph,
                                        peakSpeed = launchPeakSpeedMph,
                                        timestampMs = hitMs,
                                        tripSessionId = tripSessionId
                                    )
                                )
                            }
                        }
                    }

                    // Distance benchmarks (1/8 mi / 200 m, 1/4 mi / 400 m, 500 m — elapsed + trap speed)
                    for (metric in activeDistances) {
                        val targetMeters = metric.targetDistanceMeters
                        if (targetMeters <= 0.0 || targetMeters > MAX_DISTANCE_RUN_METERS) continue
                        if (metric !in recordedLaunchMetrics &&
                            prevDistMeters < targetMeters &&
                            launchDistanceMeters >= targetMeters
                        ) {
                            val deltaDist = (launchDistanceMeters - prevDistMeters).coerceAtLeast(0.01)
                            val frac = ((targetMeters - prevDistMeters) / deltaDist).coerceIn(0.0, 1.0)
                            val hitMs = pTime + ((timestampMs - pTime) * frac).toLong()
                            val trapSpeedMph = pSpeed + (cleanSpeed - pSpeed) * frac
                            val sec = (hitMs - launchStartMs) / 1_000.0
                            if (sec in MIN_VALID_DISTANCE_RUN_SEC..MAX_STANDING_DURATION_SEC) {
                                recordedLaunchMetrics.add(metric)
                                newRecords.add(
                                    emitRecord(
                                        metricType = metric,
                                        value = sec,
                                        startSpeed = 0.0,
                                        endSpeed = trapSpeedMph,
                                        peakSpeed = maxOf(launchPeakSpeedMph, trapSpeedMph),
                                        timestampMs = hitMs,
                                        tripSessionId = tripSessionId
                                    )
                                )
                            }
                        }
                    }

                    val allStandingDone = activeStanding.all { it in recordedLaunchMetrics }
                    val allDistancesDone = activeDistances.all { it in recordedLaunchMetrics }
                    if ((allStandingDone && allDistancesDone) ||
                        (allDistancesDone && launchDistanceMeters >= MAX_DISTANCE_RUN_METERS + 50.0)
                    ) {
                        launchActive = false
                    }
                }
            }

            // ── 2. Rolling / Mid-Range Pulls (speed threshold crossing) ──
            val activeRolling = PerformanceMetricType.forCategoryAndUnits(
                PerformanceBenchmarkCategory.ROLLING,
                this.useMetricUnits
            )
            for (metric in activeRolling) {
                val startTarget = metric.startSpeedMph
                val endTarget = metric.targetSpeedMph
                val hysteresisFloor = (startTarget - ROLLING_HYSTERESIS_MPH).coerceAtLeast(1.0)

                if (pSpeed < startTarget && cleanSpeed >= startTarget) {
                    rollingStartTimesMs[metric] = interpolateThresholdTimeMs(
                        pTime,
                        pSpeed,
                        timestampMs,
                        cleanSpeed,
                        startTarget
                    )
                } else if (cleanSpeed < hysteresisFloor || accelMphPerSec < -5.5) {
                    rollingStartTimesMs.remove(metric)
                }

                val startMs = rollingStartTimesMs[metric] ?: continue
                val rollingElapsed = (timestampMs - startMs) / 1_000.0
                if (rollingElapsed > MAX_ROLLING_DURATION_SEC) {
                    rollingStartTimesMs.remove(metric)
                    continue
                }

                if (pSpeed < endTarget && cleanSpeed >= endTarget) {
                    val hitMs = interpolateThresholdTimeMs(
                        pTime,
                        pSpeed,
                        timestampMs,
                        cleanSpeed,
                        endTarget
                    )
                    val sec = (hitMs - startMs) / 1_000.0
                    if (sec in MIN_VALID_SPEED_RUN_SEC..MAX_ROLLING_DURATION_SEC) {
                        newRecords.add(
                            emitRecord(
                                metricType = metric,
                                value = sec,
                                startSpeed = startTarget,
                                endSpeed = endTarget,
                                peakSpeed = cleanSpeed,
                                timestampMs = hitMs,
                                tripSessionId = tripSessionId
                            )
                        )
                    }
                    rollingStartTimesMs.remove(metric)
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
        while (recentRuns.size > MAX_RECENT_RUNS) {
            recentRuns.removeLast()
        }
        return rec
    }

    fun buildSummary(): PerformanceSummaryState {
        val activeRollMetric = rollingStartTimesMs.entries
            .maxByOrNull { it.key.targetSpeedMph }
            ?.key
        val status = when {
            launchActive -> {
                val distLabel = if (useMetricUnits) {
                    "${launchDistanceMeters.roundToInt()} m"
                } else {
                    "${(launchDistanceMeters * METERS_TO_FEET).roundToInt()} ft"
                }
                "Timing Standing / Distance Launch ($distLabel)..."
            }
            launchArmed -> {
                if (useMetricUnits) {
                    "Launch Armed (0 km/h — Accelerate to Time)"
                } else {
                    "Launch Armed (0 mph — Accelerate to Time)"
                }
            }
            activeRollMetric != null -> "Timing ${activeRollMetric.label} Rolling Pull..."
            isHoldingLastTrip && tripBests.isNotEmpty() -> "Showing Last Trip Results — Resets on Next Trip"
            useMetricUnits -> "Ready — Stop for 0–100 / 400 m / 500 m or Roll Mid-Range"
            else -> "Ready — Stop for 0–60 / 1/4 Mi / 500 m or Roll Mid-Range"
        }
        return PerformanceSummaryState(
            allTimeBests = allTimeBests.toMap(),
            tripBests = tripBests.toMap(),
            recentRuns = recentRuns.toList(),
            liveRunStatus = status,
            isLaunchArmed = launchArmed || launchActive,
            tripSessionId = currentTripSessionId,
            isHoldingLastTrip = isHoldingLastTrip && tripBests.isNotEmpty()
        )
    }
}
