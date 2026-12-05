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
 * - Standing Acceleration (recorded simultaneously in both unit systems):
 *   - Imperial: 0–30, 0–40, 0–55, 0–60, 0–75, 0–80, 0–100 mph
 *   - Metric:   0–50, 0–65, 0–90, 0–100, 0–120, 0–130, 0–160 km/h
 * - Rolling / Mid-Range (recorded simultaneously in both unit systems):
 *   - Imperial: 5–60, 15–35, 20–40, 20–50, 30–60, 40–70 mph
 *   - Metric:   10–100, 25–55, 30–65, 30–80, 50–100, 65–115 km/h
 * - Distance Runs (elapsed time + trap speed; strictly excludes 1,000 m and 2,500 m):
 *   - Imperial: 1/8 Mile (201.168 m), 1/4 Mile (402.336 m), 500 m
 *   - Metric:   200 m, 400 m, 500 m
 * - Personal Bests: Independent per-benchmark All-Time Bests (persisted in Room) + Current Trip Bests
 */
class PerformanceTelemetryEngine {

    companion object {
        const val LAUNCH_STANDSTILL_MPH: Double = 2.0
        const val LAUNCH_START_MPH: Double = 3.0
        const val ACCEL_BRAKE_STANDSTILL_MPH: Double = 1.0
        const val ACCEL_BRAKE_MAX_OVERSHOOT_SEC: Double = 20.0
        const val ACCEL_BRAKE_REACCEL_ABORT_MPH: Double = 5.0
        const val MPH_TO_METERS_PER_SEC: Double = 0.44704
        const val METERS_TO_FEET: Double = 3.2808399
        const val MAX_DISTANCE_RUN_METERS: Double = 500.0
        private const val MAX_STANDING_DURATION_SEC: Double = 45.0
        private const val MAX_ROLLING_DURATION_SEC: Double = 35.0
        private const val MAX_ACCEL_BRAKE_DECEL_SEC: Double = 45.0
        private const val MIN_VALID_SPEED_RUN_SEC: Double = 0.5
        private const val MIN_VALID_DECEL_RUN_SEC: Double = 0.4
        private const val MIN_VALID_DISTANCE_RUN_SEC: Double = 3.5
        private const val MAX_SAMPLE_GAP_SEC: Double = 3.0
        private const val ROLLING_HYSTERESIS_MPH: Double = 2.0
        private const val MAX_RECENT_RUNS: Int = 120
        private const val MAX_RETAINED_RUNS: Int = 2_000

        private val ALL_STANDING_METRICS: List<PerformanceMetricType> =
            PerformanceMetricType.entries.filter { it.category == PerformanceBenchmarkCategory.STANDING }
        private val ALL_DISTANCE_METRICS: List<PerformanceMetricType> =
            PerformanceMetricType.entries.filter { it.category == PerformanceBenchmarkCategory.DISTANCE }
        private val ALL_ROLLING_METRICS: List<PerformanceMetricType> =
            PerformanceMetricType.entries.filter { it.category == PerformanceBenchmarkCategory.ROLLING }
        private val ALL_ACCEL_BRAKE_METRICS: List<PerformanceMetricType> =
            PerformanceMetricType.entries.filter { it.category == PerformanceBenchmarkCategory.ACCEL_BRAKE }
    }

    private enum class AccelBrakePhase {
        ACCEL,
        OVERSHOOT,
        DECEL
    }

    private data class AccelBrakeTierState(
        val phase: AccelBrakePhase,
        val t0Ms: Long,
        val t1Ms: Long = 0L,
        val t2Ms: Long = 0L,
        val peakSpeedMph: Double = 0.0,
        val minDecelSpeedMph: Double = 0.0
    )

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

    // 3-phase Accel-Brake (0–X–0) state machine trackers
    private var accelBrakeArmed: Boolean = false
    private var accelBrakeT0Ms: Long = 0L
    private var accelBrakePeakSpeedMph: Double = 0.0
    private val accelBrakeTiers = mutableMapOf<PerformanceMetricType, AccelBrakeTierState>()

    // Independent rolling / mid-range trackers keyed by active-unit metric
    private val rollingStartTimesMs = mutableMapOf<PerformanceMetricType, Long>()

    private val allTimeBests = mutableMapOf<PerformanceMetricType, PerformanceRunRecord>()
    private val tripBests = mutableMapOf<PerformanceMetricType, PerformanceRunRecord>()
    private val perVehicleAllTimeBests =
        mutableMapOf<String, MutableMap<PerformanceMetricType, PerformanceRunRecord>>()
    private val perVehicleTripBests =
        mutableMapOf<String, MutableMap<PerformanceMetricType, PerformanceRunRecord>>()
    private val allHistoryRuns = mutableListOf<PerformanceRunRecord>()
    private val recentRuns = ArrayDeque<PerformanceRunRecord>()
    private var currentTripSessionId: String = ""
    private var isHoldingLastTrip: Boolean = false
    private var pendingResetOnNextTrip: Boolean = false

    fun setUseMetricUnits(metric: Boolean) {
        if (useMetricUnits == metric) return
        useMetricUnits = metric
        // Both Imperial and Metric benchmarks track continuously in the background;
        // do not cancel in-flight rolling timers when preferred display units change.
    }

    fun seedPersistedRuns(
        runs: List<PerformanceRunRecord>,
        lastTripSessionId: String? = null,
        holdAsLastTrip: Boolean = false
    ) {
        allTimeBests.clear()
        perVehicleAllTimeBests.clear()
        allHistoryRuns.clear()
        recentRuns.clear()

        val sorted = runs
            .map { run ->
                val (resolvedId, resolvedName) = PerformanceRunRecord.resolveTag(run.vehicleId, run.vehicleName)
                if (resolvedId == run.vehicleId && resolvedName == run.vehicleName) {
                    run
                } else {
                    run.copy(vehicleId = resolvedId, vehicleName = resolvedName)
                }
            }
            .sortedByDescending { it.recordedAtMs }

        for (run in sorted) {
            if (allHistoryRuns.size < MAX_RETAINED_RUNS) {
                allHistoryRuns.add(run)
            }
            if (recentRuns.size < MAX_RECENT_RUNS) {
                recentRuns.addLast(run)
            }
            val existing = allTimeBests[run.metricType]
            if (existing == null || run.value < existing.value) {
                allTimeBests[run.metricType] = run
            }
            val vehicleMap = perVehicleAllTimeBests.getOrPut(run.vehicleId) { mutableMapOf() }
            val existingVehicleBest = vehicleMap[run.metricType]
            if (existingVehicleBest == null || run.value < existingVehicleBest.value) {
                vehicleMap[run.metricType] = run
            }
        }

        // Restore the last completed/recorded trip's bests across app restarts
        // and hold them visible until a new trip is initiated.
        val resolvedSessionId = if (holdAsLastTrip) {
            lastTripSessionId?.takeIf { it.isNotBlank() }
                ?: sorted.firstOrNull { it.tripSessionId.isNotBlank() }?.tripSessionId
        } else {
            null
        }
        tripBests.clear()
        perVehicleTripBests.clear()
        if (holdAsLastTrip && !resolvedSessionId.isNullOrBlank()) {
            for (run in sorted) {
                if (run.tripSessionId == resolvedSessionId) {
                    val existing = tripBests[run.metricType]
                    if (existing == null || run.value < existing.value) {
                        tripBests[run.metricType] = run
                    }
                    val vehicleTripMap = perVehicleTripBests.getOrPut(run.vehicleId) { mutableMapOf() }
                    val existingVehTrip = vehicleTripMap[run.metricType]
                    if (existingVehTrip == null || run.value < existingVehTrip.value) {
                        vehicleTripMap[run.metricType] = run
                    }
                }
            }
            currentTripSessionId = resolvedSessionId
            isHoldingLastTrip = tripBests.isNotEmpty()
            pendingResetOnNextTrip = tripBests.isNotEmpty()
        } else {
            currentTripSessionId = ""
            isHoldingLastTrip = false
            pendingResetOnNextTrip = false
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
        perVehicleTripBests.clear()
        currentTripSessionId = newSessionId
        isHoldingLastTrip = false
        pendingResetOnNextTrip = false
        resetActiveTrackers()
    }

    /**
     * Resets an individual benchmark's All-Time Best, Current Trip Best, and matching run history.
     *
     * When [vehicleId] is provided, clears ONLY that vehicle's records for [metricType] and
     * immediately recalculates aggregate All-Time / Trip bests from remaining vehicles.
     * When [vehicleId] is null, clears [metricType] across all vehicles.
     */
    fun resetMetric(metricType: PerformanceMetricType, vehicleId: String? = null) {
        if (vehicleId == null) {
            allTimeBests.remove(metricType)
            tripBests.remove(metricType)
            perVehicleAllTimeBests.values.forEach { it.remove(metricType) }
            perVehicleAllTimeBests.entries.removeAll { it.value.isEmpty() }
            perVehicleTripBests.values.forEach { it.remove(metricType) }
            perVehicleTripBests.entries.removeAll { it.value.isEmpty() }
            allHistoryRuns.removeAll { it.metricType == metricType }
            recentRuns.removeAll { it.metricType == metricType }
            recordedLaunchMetrics.remove(metricType)
            rollingStartTimesMs.remove(metricType)
            accelBrakeTiers.remove(metricType)
        } else {
            val (normalizedId, _) = PerformanceRunRecord.resolveTag(vehicleId, null)
            perVehicleAllTimeBests[normalizedId]?.remove(metricType)
            if (perVehicleAllTimeBests[normalizedId]?.isEmpty() == true) {
                perVehicleAllTimeBests.remove(normalizedId)
            }
            perVehicleTripBests[normalizedId]?.remove(metricType)
            if (perVehicleTripBests[normalizedId]?.isEmpty() == true) {
                perVehicleTripBests.remove(normalizedId)
            }
            allHistoryRuns.removeAll { it.metricType == metricType && it.vehicleId == normalizedId }
            recentRuns.removeAll { it.metricType == metricType && it.vehicleId == normalizedId }
            recomputeAggregateBestForMetric(metricType)
        }
        if (tripBests.isEmpty()) {
            isHoldingLastTrip = false
            pendingResetOnNextTrip = false
        }
    }

    /**
     * Clears all stored records, all-time bests, and trip bests for the given [vehicleIds],
     * preserving all other vehicles and recalculating aggregate leaderboards cleanly.
     */
    fun clearRecordsForVehicles(vehicleIds: Set<String>) {
        if (vehicleIds.isEmpty()) return
        val normalizedIds = vehicleIds.map { PerformanceRunRecord.resolveTag(it, null).first }.toSet()
        normalizedIds.forEach { id ->
            perVehicleAllTimeBests.remove(id)
            perVehicleTripBests.remove(id)
        }
        allHistoryRuns.removeAll { it.vehicleId in normalizedIds }
        recentRuns.clear()
        for (run in allHistoryRuns) {
            if (recentRuns.size >= MAX_RECENT_RUNS) break
            recentRuns.addLast(run)
        }
        rebuildAggregateBestsFromPerVehicle()
        if (tripBests.isEmpty()) {
            isHoldingLastTrip = false
            pendingResetOnNextTrip = false
        }
    }

    fun clearAllRecords() {
        allTimeBests.clear()
        tripBests.clear()
        perVehicleAllTimeBests.clear()
        perVehicleTripBests.clear()
        allHistoryRuns.clear()
        recentRuns.clear()
        currentTripSessionId = ""
        isHoldingLastTrip = false
        pendingResetOnNextTrip = false
        resetActiveTrackers()
    }

    private fun recomputeAggregateBestForMetric(metricType: PerformanceMetricType) {
        val nextAllTime = perVehicleAllTimeBests.values
            .mapNotNull { it[metricType] }
            .minByOrNull { it.value }
        if (nextAllTime != null) {
            allTimeBests[metricType] = nextAllTime
        } else {
            allTimeBests.remove(metricType)
        }

        val nextTrip = perVehicleTripBests.values
            .mapNotNull { it[metricType] }
            .minByOrNull { it.value }
        if (nextTrip != null) {
            tripBests[metricType] = nextTrip
        } else {
            tripBests.remove(metricType)
        }
    }

    private fun rebuildAggregateBestsFromPerVehicle() {
        allTimeBests.clear()
        for (vehicleMap in perVehicleAllTimeBests.values) {
            for ((metric, rec) in vehicleMap) {
                val existing = allTimeBests[metric]
                if (existing == null || rec.value < existing.value) {
                    allTimeBests[metric] = rec
                }
            }
        }
        tripBests.clear()
        for (vehicleMap in perVehicleTripBests.values) {
            for ((metric, rec) in vehicleMap) {
                val existing = tripBests[metric]
                if (existing == null || rec.value < existing.value) {
                    tripBests[metric] = rec
                }
            }
        }
    }

    private fun resetActiveTrackers() {
        launchArmed = false
        launchActive = false
        launchStartMs = 0L
        launchDistanceMeters = 0.0
        launchPeakSpeedMph = 0.0
        recordedLaunchMetrics.clear()
        rollingStartTimesMs.clear()
        accelBrakeArmed = false
        accelBrakeT0Ms = 0L
        accelBrakePeakSpeedMph = 0.0
        accelBrakeTiers.clear()
    }

    /**
     * Feeds a GPS Doppler / vehicle speed sample (mph) at [timestampMs] and returns newly
     * completed [PerformanceRunRecord]s along with the updated [PerformanceSummaryState].
     */
    fun onSpeedSample(
        speedMph: Double,
        timestampMs: Long,
        tripSessionId: String = "",
        useMetricUnits: Boolean = this.useMetricUnits,
        vehicleId: String = PerformanceRunRecord.UNASSIGNED_VEHICLE_ID,
        vehicleName: String = PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME
    ): Pair<List<PerformanceRunRecord>, PerformanceSummaryState> {
        setUseMetricUnits(useMetricUnits)
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            resetActiveTrackers()
            return emptyList<PerformanceRunRecord>() to buildSummary()
        }
        val (resolvedVehicleId, resolvedVehicleName) = PerformanceRunRecord.resolveTag(vehicleId, vehicleName)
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
            if (cleanSpeed < ACCEL_BRAKE_STANDSTILL_MPH) {
                accelBrakeArmed = true
                accelBrakeT0Ms = timestampMs
            }
            return newRecords to buildSummary()
        }

        val dtSec = (timestampMs - pTime) / 1_000.0
        if (dtSec > MAX_SAMPLE_GAP_SEC) {
            resetActiveTrackers()
            if (cleanSpeed <= LAUNCH_STANDSTILL_MPH) launchArmed = true
            if (cleanSpeed < ACCEL_BRAKE_STANDSTILL_MPH) {
                accelBrakeArmed = true
                accelBrakeT0Ms = timestampMs
            }
            return newRecords to buildSummary()
        }

        val avgSpeedMps = ((pSpeed + cleanSpeed) * 0.5) * MPH_TO_METERS_PER_SEC
        val stepMeters = avgSpeedMps * dtSec
        val accelMphPerSec = (cleanSpeed - pSpeed) / dtSec

        // ── 0. 3-Phase Accel-Brake (0–X–0) State Machine (Imperial mph + rounded Metric km/h) ──
        updateAccelBrakeTrackers(
            pTime = pTime,
            pSpeed = pSpeed,
            timestampMs = timestampMs,
            cleanSpeed = cleanSpeed,
            tripSessionId = tripSessionId,
            resolvedVehicleId = resolvedVehicleId,
            resolvedVehicleName = resolvedVehicleName,
            newRecords = newRecords
        )

        // ── 1. Standing Launch & Distance Detection (GPS / vehicle speed threshold crossing) ──
        if (cleanSpeed <= LAUNCH_STANDSTILL_MPH) {
            launchActive = false
            launchArmed = true
            launchDistanceMeters = 0.0
            launchPeakSpeedMph = 0.0
            recordedLaunchMetrics.clear()
            rollingStartTimesMs.clear()
        } else {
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

                    // Dual-unit standing speed benchmarks (Imperial mph + rounded Metric km/h simultaneously)
                    for (metric in ALL_STANDING_METRICS) {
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
                                        tripSessionId = tripSessionId,
                                        vehicleId = resolvedVehicleId,
                                        vehicleName = resolvedVehicleName
                                    )
                                )
                            }
                        }
                    }

                    // Dual-unit distance benchmarks (1/8 mi, 200 m, 1/4 mi, 400 m, 500 m simultaneously)
                    for (metric in ALL_DISTANCE_METRICS) {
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
                                        tripSessionId = tripSessionId,
                                        vehicleId = resolvedVehicleId,
                                        vehicleName = resolvedVehicleName
                                    )
                                )
                            }
                        }
                    }

                    val allStandingDone = ALL_STANDING_METRICS.all { it in recordedLaunchMetrics }
                    val allDistancesDone = ALL_DISTANCE_METRICS.all { it in recordedLaunchMetrics }
                    if ((allStandingDone && allDistancesDone) ||
                        (allDistancesDone && launchDistanceMeters >= MAX_DISTANCE_RUN_METERS + 50.0)
                    ) {
                        launchActive = false
                    }
                }
            }

            // ── 2. Dual-Unit Rolling / Mid-Range Pulls (Imperial mph + rounded Metric km/h simultaneously) ──
            for (metric in ALL_ROLLING_METRICS) {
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
                                tripSessionId = tripSessionId,
                                vehicleId = resolvedVehicleId,
                                vehicleName = resolvedVehicleName
                            )
                        )
                    }
                    rollingStartTimesMs.remove(metric)
                }
            }
        }

        return newRecords to buildSummary()
    }

    /**
     * Evaluates the 3-phase timing state machine per `0–X–0` target speed:
     * a) Accel (`0 -> Target`): Records launch timestamp `t0` (`< 1.0 mph`) and upward target
     *    crossing `t1` (`T_accel = t1 - t0`).
     * b) Overshoot Exclusion (`Target -> Peak -> Target`): Ignores elapsed time while above
     *    `Target` after upward crossing; records downward target crossing `t2` as braking passes
     *    back through `Target`. Auto-aborts if speed stays above `Target` for `> 20s`.
     * c) Decel (`Target -> 0`): Records standstill timestamp `t3` (`<= 1.0 mph`,
     *    `T_decel = t3 - t2`) and total run time `T_total = T_accel + T_decel`. Auto-aborts if
     *    vehicle re-accelerates `> 5 mph` above its minimum deceleration speed before reaching `0`.
     */
    private fun updateAccelBrakeTrackers(
        pTime: Long,
        pSpeed: Double,
        timestampMs: Long,
        cleanSpeed: Double,
        tripSessionId: String,
        resolvedVehicleId: String,
        resolvedVehicleName: String,
        newRecords: MutableList<PerformanceRunRecord>
    ) {
        // 1. Check if we started from standstill (< 1.0 mph) and crossed upward past 1.0 mph
        if (pSpeed < ACCEL_BRAKE_STANDSTILL_MPH) {
            accelBrakeArmed = true
            accelBrakeT0Ms = pTime
        }
        if (accelBrakeArmed && pSpeed < ACCEL_BRAKE_STANDSTILL_MPH && cleanSpeed >= ACCEL_BRAKE_STANDSTILL_MPH) {
            val t0 = interpolateThresholdTimeMs(
                t0 = pTime,
                v0 = pSpeed,
                t1 = timestampMs,
                v1 = cleanSpeed,
                target = ACCEL_BRAKE_STANDSTILL_MPH
            )
            accelBrakeT0Ms = t0
            accelBrakeArmed = false
            accelBrakePeakSpeedMph = cleanSpeed
            accelBrakeTiers.clear()
            for (metric in ALL_ACCEL_BRAKE_METRICS) {
                accelBrakeTiers[metric] = AccelBrakeTierState(
                    phase = AccelBrakePhase.ACCEL,
                    t0Ms = t0,
                    peakSpeedMph = cleanSpeed
                )
            }
        }

        if (cleanSpeed > accelBrakePeakSpeedMph) {
            accelBrakePeakSpeedMph = cleanSpeed
        }

        if (accelBrakeTiers.isNotEmpty()) {
            for (metric in ALL_ACCEL_BRAKE_METRICS) {
                var state = accelBrakeTiers[metric] ?: continue
                val target = metric.targetSpeedMph
                val updatedPeak = maxOf(state.peakSpeedMph, cleanSpeed)

                // Phase a -> b: Upward crossing through Target during ACCEL
                if (state.phase == AccelBrakePhase.ACCEL) {
                    val accelElapsedSec = (timestampMs - state.t0Ms) / 1_000.0
                    if (accelElapsedSec > MAX_STANDING_DURATION_SEC) {
                        accelBrakeTiers.remove(metric)
                        continue
                    }
                    if (pSpeed < target && cleanSpeed >= target) {
                        val t1 = interpolateThresholdTimeMs(
                            t0 = pTime,
                            v0 = pSpeed,
                            t1 = timestampMs,
                            v1 = cleanSpeed,
                            target = target
                        )
                        val accelSec = (t1 - state.t0Ms) / 1_000.0
                        if (accelSec !in MIN_VALID_SPEED_RUN_SEC..MAX_STANDING_DURATION_SEC) {
                            accelBrakeTiers.remove(metric)
                            continue
                        }
                        state = state.copy(
                            phase = AccelBrakePhase.OVERSHOOT,
                            t1Ms = t1,
                            peakSpeedMph = updatedPeak
                        )
                        accelBrakeTiers[metric] = state
                    } else if (cleanSpeed <= ACCEL_BRAKE_STANDSTILL_MPH && pSpeed >= ACCEL_BRAKE_STANDSTILL_MPH) {
                        // Returned to standstill before ever reaching Target
                        accelBrakeTiers.remove(metric)
                        continue
                    } else {
                        accelBrakeTiers[metric] = state.copy(peakSpeedMph = updatedPeak)
                    }
                }

                // Phase b -> c: Overshoot above Target until downward crossing back through Target
                if (state.phase == AccelBrakePhase.OVERSHOOT) {
                    if (pSpeed >= target && cleanSpeed <= target) {
                        val t2 = interpolateDownwardThresholdTimeMs(
                            t0 = pTime,
                            v0 = pSpeed,
                            t1 = timestampMs,
                            v1 = cleanSpeed,
                            target = target
                        )
                        val overshootSec = (t2 - state.t1Ms) / 1_000.0
                        if (overshootSec > ACCEL_BRAKE_MAX_OVERSHOOT_SEC) {
                            accelBrakeTiers.remove(metric)
                            continue
                        }
                        state = state.copy(
                            phase = AccelBrakePhase.DECEL,
                            t2Ms = t2,
                            peakSpeedMph = updatedPeak,
                            minDecelSpeedMph = minOf(target, cleanSpeed)
                        )
                        accelBrakeTiers[metric] = state
                    } else {
                        val overshootSec = (timestampMs - state.t1Ms) / 1_000.0
                        if (overshootSec > ACCEL_BRAKE_MAX_OVERSHOOT_SEC) {
                            accelBrakeTiers.remove(metric)
                            continue
                        }
                        accelBrakeTiers[metric] = state.copy(peakSpeedMph = updatedPeak)
                    }
                }

                // Phase c: Deceleration from Target down to standstill (<= 1.0 mph)
                if (state.phase == AccelBrakePhase.DECEL) {
                    val prevMinSpeed = state.minDecelSpeedMph
                    // Auto-abort if vehicle re-accelerates > 5 mph before reaching 0
                    if (cleanSpeed - prevMinSpeed > ACCEL_BRAKE_REACCEL_ABORT_MPH) {
                        accelBrakeTiers.remove(metric)
                        continue
                    }
                    val nextMinSpeed = minOf(prevMinSpeed, cleanSpeed)

                    if (cleanSpeed <= ACCEL_BRAKE_STANDSTILL_MPH) {
                        val t3 = if (pSpeed > ACCEL_BRAKE_STANDSTILL_MPH) {
                            maxOf(
                                state.t2Ms,
                                interpolateDownwardThresholdTimeMs(
                                    t0 = pTime,
                                    v0 = pSpeed,
                                    t1 = timestampMs,
                                    v1 = cleanSpeed,
                                    target = ACCEL_BRAKE_STANDSTILL_MPH
                                )
                            )
                        } else {
                            maxOf(state.t2Ms, timestampMs)
                        }
                        val tAccelSec = (state.t1Ms - state.t0Ms) / 1_000.0
                        val tDecelSec = (t3 - state.t2Ms) / 1_000.0
                        val tTotalSec = tAccelSec + tDecelSec
                        if (tAccelSec >= MIN_VALID_SPEED_RUN_SEC &&
                            tDecelSec in MIN_VALID_DECEL_RUN_SEC..MAX_ACCEL_BRAKE_DECEL_SEC
                        ) {
                            newRecords.add(
                                emitRecord(
                                    metricType = metric,
                                    value = tTotalSec,
                                    startSpeed = 0.0,
                                    endSpeed = 0.0,
                                    peakSpeed = updatedPeak,
                                    timestampMs = t3,
                                    tripSessionId = tripSessionId,
                                    vehicleId = resolvedVehicleId,
                                    vehicleName = resolvedVehicleName,
                                    accelSplitSeconds = tAccelSec,
                                    decelSplitSeconds = tDecelSec
                                )
                            )
                        }
                        accelBrakeTiers.remove(metric)
                    } else {
                        val decelElapsedSec = (timestampMs - state.t2Ms) / 1_000.0
                        if (decelElapsedSec > MAX_ACCEL_BRAKE_DECEL_SEC) {
                            accelBrakeTiers.remove(metric)
                        } else {
                            accelBrakeTiers[metric] = state.copy(
                                peakSpeedMph = updatedPeak,
                                minDecelSpeedMph = nextMinSpeed
                            )
                        }
                    }
                }
            }
        }

        // Re-arm for next 0–X–0 run whenever vehicle is at standstill (< 1.0 mph)
        if (cleanSpeed < ACCEL_BRAKE_STANDSTILL_MPH) {
            accelBrakeTiers.clear()
            accelBrakeArmed = true
            accelBrakeT0Ms = timestampMs
            accelBrakePeakSpeedMph = 0.0
        } else if (cleanSpeed <= ACCEL_BRAKE_STANDSTILL_MPH && accelBrakeTiers.isEmpty()) {
            accelBrakeArmed = true
            accelBrakeT0Ms = timestampMs
            accelBrakePeakSpeedMph = 0.0
        }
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

    private fun interpolateDownwardThresholdTimeMs(
        t0: Long,
        v0: Double,
        t1: Long,
        v1: Double,
        target: Double
    ): Long {
        val dv = v0 - v1
        if (dv <= 0.001) return t1
        val frac = ((v0 - target) / dv).coerceIn(0.0, 1.0)
        return t0 + ((t1 - t0) * frac).toLong()
    }

    private fun emitRecord(
        metricType: PerformanceMetricType,
        value: Double,
        startSpeed: Double,
        endSpeed: Double,
        peakSpeed: Double,
        timestampMs: Long,
        tripSessionId: String,
        vehicleId: String,
        vehicleName: String,
        accelSplitSeconds: Double? = null,
        decelSplitSeconds: Double? = null
    ): PerformanceRunRecord {
        val rec = PerformanceRunRecord(
            id = "perf_${metricType.name}_${UUID.randomUUID()}",
            metricType = metricType,
            value = value,
            startSpeedMph = startSpeed,
            endSpeedMph = endSpeed,
            peakSpeedMph = peakSpeed,
            recordedAtMs = timestampMs,
            tripSessionId = tripSessionId,
            vehicleId = vehicleId,
            vehicleName = vehicleName,
            accelSplitSeconds = accelSplitSeconds,
            decelSplitSeconds = decelSplitSeconds
        )
        val bestAll = allTimeBests[metricType]
        if (bestAll == null || rec.value < bestAll.value) {
            allTimeBests[metricType] = rec
        }
        val vehAllMap = perVehicleAllTimeBests.getOrPut(vehicleId) { mutableMapOf() }
        val vehBestAll = vehAllMap[metricType]
        if (vehBestAll == null || rec.value < vehBestAll.value) {
            vehAllMap[metricType] = rec
        }

        val bestTrip = tripBests[metricType]
        if (bestTrip == null || rec.value < bestTrip.value) {
            tripBests[metricType] = rec
        }
        val vehTripMap = perVehicleTripBests.getOrPut(vehicleId) { mutableMapOf() }
        val vehBestTrip = vehTripMap[metricType]
        if (vehBestTrip == null || rec.value < vehBestTrip.value) {
            vehTripMap[metricType] = rec
        }

        if (tripSessionId.isNotBlank()) {
            currentTripSessionId = tripSessionId
        }
        isHoldingLastTrip = false
        pendingResetOnNextTrip = false
        allHistoryRuns.add(0, rec)
        while (allHistoryRuns.size > MAX_RETAINED_RUNS) {
            allHistoryRuns.removeAt(allHistoryRuns.lastIndex)
        }
        recentRuns.addFirst(rec)
        while (recentRuns.size > MAX_RECENT_RUNS) {
            recentRuns.removeLast()
        }
        return rec
    }

    private fun buildStatusForUnits(metricUnits: Boolean): String {
        val activeDecelMetric = accelBrakeTiers.entries
            .filter { (metric, state) ->
                metric.matchesUnits(metricUnits) &&
                    (state.phase == AccelBrakePhase.OVERSHOOT || state.phase == AccelBrakePhase.DECEL)
            }
            .maxByOrNull { it.key.targetSpeedMph }
            ?.key
        val activeRollMetric = rollingStartTimesMs.keys
            .filter { it.matchesUnits(metricUnits) }
            .maxByOrNull { it.targetSpeedMph }
        return when {
            activeDecelMetric != null -> "Timing ${activeDecelMetric.label} Braking Leg to 0..."
            launchActive -> {
                val distLabel = if (metricUnits) {
                    "${launchDistanceMeters.roundToInt()} m"
                } else {
                    "${(launchDistanceMeters * METERS_TO_FEET).roundToInt()} ft"
                }
                "Timing Standing / Distance Launch ($distLabel)..."
            }
            launchArmed -> {
                if (metricUnits) {
                    "Launch Armed (0 km/h — Accelerate to Time)"
                } else {
                    "Launch Armed (0 mph — Accelerate to Time)"
                }
            }
            activeRollMetric != null -> "Timing ${activeRollMetric.label} Rolling Pull..."
            isHoldingLastTrip && tripBests.isNotEmpty() -> "Showing Last Trip Results — Resets on Next Trip"
            metricUnits -> "Ready — Stop for 0–100 / 0–100–0 / 400 m or Roll Mid-Range"
            else -> "Ready — Stop for 0–60 / 0–60–0 / 1/4 Mi or Roll Mid-Range"
        }
    }

    fun buildSummary(): PerformanceSummaryState {
        val statusImperial = buildStatusForUnits(metricUnits = false)
        val statusMetric = buildStatusForUnits(metricUnits = true)
        return PerformanceSummaryState(
            allTimeBests = allTimeBests.toMap(),
            tripBests = tripBests.toMap(),
            recentRuns = recentRuns.toList(),
            liveRunStatus = if (useMetricUnits) statusMetric else statusImperial,
            isLaunchArmed = launchArmed || launchActive,
            tripSessionId = currentTripSessionId,
            isHoldingLastTrip = isHoldingLastTrip && tripBests.isNotEmpty(),
            liveRunStatusImperial = statusImperial,
            liveRunStatusMetric = statusMetric,
            perVehicleAllTimeBests = perVehicleAllTimeBests.mapValues { it.value.toMap() },
            perVehicleTripBests = perVehicleTripBests.mapValues { it.value.toMap() },
            allRuns = allHistoryRuns.toList()
        )
    }
}
