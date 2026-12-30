package com.example.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.location.Location
import android.os.Build
import android.view.Display
import android.view.Surface
import com.example.state.ActiveTelemetryGauge
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetryRenderDataHub
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripEndReason
import com.example.state.TelemetryTripMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Continuous dual-gauge telemetry engine powering the single-slot speedometer gauge
 * (Circular G-Force Meter + Dynamically Scaling Altimeter Graph) across `L`, `1`, and `2` buckets.
 *
 * Phase 5 Step 2 guarantees:
 * 1. **Sensor Lifecycle Hygiene**: Pins accelerometer (`TYPE_LINEAR_ACCELERATION` + `TYPE_GRAVITY`
 *    or `TYPE_ACCELEROMETER` fallback) and barometric pressure (`TYPE_PRESSURE`) listeners strictly
 *    to `SENSOR_DELAY_GAME` (~50 Hz), unregistering all listeners completely whenever the toggle is
 *    `None` or the driving session is idle (no Android Auto, no trusted car Bluetooth, no active
 *    route, and stationary for >= 60s).
 * 2. **Gravity-Vector Leveling & Calibration**: Projects 3D linear acceleration onto the leveled
 *    horizontal vehicle plane using gravity vector + display rotation (compensating for mounting
 *    angle and folded/unfolded posture) and applies persisted parked zero offsets.
 * 3. **Complementary Filter Altimeter + Cold-Start & Spike Gate**: Holds at `ALT --` until GPS
 *    horizontal accuracy settles `< 15m`, rejects single-sample GPS altitude spikes before fusion,
 *    uses `TYPE_PRESSURE` for smooth short-term elevation deltas while slowly re-anchoring to
 *    validated GPS (and optional detector altitude), and falls back cleanly to GPS-only when
 *    barometric hardware is absent.
 */
/**
 * Zero-dependency Mean Sea Level (MSL) orthometric altitude converter:
 * 1. On Android 14+ (API 34+), uses `Location.mslAltitudeMeters` directly when `hasMslAltitude()` is true.
 * 2. Otherwise applies a compact bilinear-interpolated EGM96 geoid-undulation `N(lat, lng)` table
 *    (`msl = wgs84Ellipsoidal - N`, refined across North America and coarse globally) with graceful
 *    degradation so both standalone driving and V1 Gen2 / Uniden R8 agree closely on MSL elevation.
 */
object MslAltitudeConverter {

    // Refined 5-degree CONUS / Southern Canada / Northern Mexico EGM96 geoid undulation N (meters)
    // Rows: lat 25..50 N (step 5° -> 6 rows); Cols: lng -125..-65 (step 5° -> 13 cols)
    private const val CONUS_MIN_LAT = 25.0
    private const val CONUS_MAX_LAT = 50.0
    private const val CONUS_MIN_LNG = -125.0
    private const val CONUS_MAX_LNG = -65.0
    private const val CONUS_STEP = 5.0
    private val CONUS_GEOID_N_METERS: Array<DoubleArray> = arrayOf(
        // lat = 25°N (lng -125 -> -65)
        doubleArrayOf(-38.0, -37.0, -35.0, -32.0, -29.0, -26.0, -25.0, -24.0, -25.0, -27.0, -31.0, -37.0, -45.0),
        // lat = 30°N
        doubleArrayOf(-38.0, -36.0, -33.0, -29.0, -26.0, -25.0, -26.0, -27.0, -28.0, -30.0, -33.0, -38.0, -43.0),
        // lat = 35°N
        doubleArrayOf(-36.0, -34.0, -30.0, -26.0, -22.0, -22.0, -26.0, -29.0, -31.0, -32.0, -34.0, -37.0, -39.0),
        // lat = 40°N (NY/NJ/CT around -75..-70 -> ~ -32m to -30m; Rockies around -105 -> ~ -18m)
        doubleArrayOf(-30.0, -26.0, -22.0, -18.0, -17.0, -22.0, -28.0, -32.0, -34.0, -34.0, -32.0, -31.0, -30.0),
        // lat = 45°N
        doubleArrayOf(-24.0, -20.0, -16.0, -14.0, -16.0, -22.0, -29.0, -34.0, -36.0, -35.0, -30.0, -26.0, -22.0),
        // lat = 50°N
        doubleArrayOf(-18.0, -15.0, -13.0, -14.0, -19.0, -26.0, -33.0, -39.0, -42.0, -40.0, -32.0, -24.0, -16.0)
    )

    // Coarse global 30-degree EGM96 geoid undulation N (meters) fallback outside CONUS
    // Rows: lat -90..90 (step 30° -> 7 rows); Cols: lng -180..180 (step 30° -> 13 cols)
    private val GLOBAL_GEOID_N_METERS: Array<DoubleArray> = arrayOf(
        // -90°
        doubleArrayOf(-30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0),
        // -60°
        doubleArrayOf(-35.0, -30.0, -15.0, 5.0, 15.0, 5.0, -5.0, 10.0, 15.0, -10.0, -30.0, -40.0, -35.0),
        // -30°
        doubleArrayOf(5.0, -5.0, -10.0, 10.0, 15.0, -15.0, -5.0, 25.0, 10.0, -25.0, -10.0, 30.0, 5.0),
        // 0°
        doubleArrayOf(20.0, 5.0, -15.0, 15.0, -5.0, -25.0, 15.0, 5.0, -45.0, -85.0, 30.0, 65.0, 20.0),
        // 30°
        doubleArrayOf(10.0, -15.0, -32.0, -28.0, -38.0, 5.0, 35.0, 25.0, -30.0, -45.0, -5.0, 25.0, 10.0),
        // 60°
        doubleArrayOf(15.0, 10.0, -15.0, -45.0, -15.0, 45.0, 40.0, 15.0, -5.0, -25.0, -10.0, 15.0, 15.0),
        // 90°
        doubleArrayOf(15.0, 15.0, 15.0, 15.0, 15.0, 15.0, 15.0, 15.0, 15.0, 15.0, 15.0, 15.0, 15.0)
    )

    fun estimateGeoidUndulationMeters(latitudeDeg: Double, longitudeDeg: Double): Double {
        if (!latitudeDeg.isFinite() || !longitudeDeg.isFinite()) return 0.0
        val lat = latitudeDeg.coerceIn(-90.0, 90.0)
        var lng = longitudeDeg
        while (lng > 180.0) lng -= 360.0
        while (lng < -180.0) lng += 360.0

        if (lat in CONUS_MIN_LAT..CONUS_MAX_LAT && lng in CONUS_MIN_LNG..CONUS_MAX_LNG) {
            return bilinearSample(
                grid = CONUS_GEOID_N_METERS,
                lat = lat,
                lng = lng,
                minLat = CONUS_MIN_LAT,
                minLng = CONUS_MIN_LNG,
                stepDeg = CONUS_STEP
            )
        }
        return bilinearSample(
            grid = GLOBAL_GEOID_N_METERS,
            lat = lat,
            lng = lng,
            minLat = -90.0,
            minLng = -180.0,
            stepDeg = 30.0
        )
    }

    private fun bilinearSample(
        grid: Array<DoubleArray>,
        lat: Double,
        lng: Double,
        minLat: Double,
        minLng: Double,
        stepDeg: Double
    ): Double {
        val maxRow = grid.lastIndex
        val maxCol = grid[0].lastIndex
        val rPos = ((lat - minLat) / stepDeg).coerceIn(0.0, maxRow.toDouble())
        val cPos = ((lng - minLng) / stepDeg).coerceIn(0.0, maxCol.toDouble())
        val r0 = rPos.toInt().coerceIn(0, maxRow)
        val c0 = cPos.toInt().coerceIn(0, maxCol)
        val r1 = (r0 + 1).coerceAtMost(maxRow)
        val c1 = (c0 + 1).coerceAtMost(maxCol)
        val dr = rPos - r0
        val dc = cPos - c0
        val v00 = grid[r0][c0]
        val v01 = grid[r0][c1]
        val v10 = grid[r1][c0]
        val v11 = grid[r1][c1]
        val top = v00 + (v01 - v00) * dc
        val bottom = v10 + (v11 - v10) * dc
        return top + (bottom - top) * dr
    }

    fun wgs84ToMslMeters(
        wgs84AltitudeMeters: Double,
        latitudeDeg: Double,
        longitudeDeg: Double
    ): Double {
        if (!wgs84AltitudeMeters.isFinite()) return wgs84AltitudeMeters
        val undulationN = estimateGeoidUndulationMeters(latitudeDeg, longitudeDeg)
        return wgs84AltitudeMeters - undulationN
    }

    /**
     * Extracts Mean Sea Level (MSL) orthometric altitude in meters from an Android [Location]:
     * - API 34+: prefers `location.mslAltitudeMeters` when `location.hasMslAltitude()` is true.
     * - Earlier APIs / missing MSL field: converts WGS84 ellipsoidal `location.altitude` via
     *   [wgs84ToMslMeters].
     */
    fun toMslAltitudeMeters(location: Location): Double? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nativeMsl = runCatching {
                if (location.hasMslAltitude()) location.mslAltitudeMeters else null
            }.getOrNull()
            if (nativeMsl != null && nativeMsl.isFinite() && nativeMsl in -500.0..9_500.0) {
                return nativeMsl
            }
        }
        if (!location.hasAltitude() || !location.altitude.isFinite()) return null
        val msl = wgs84ToMslMeters(
            wgs84AltitudeMeters = location.altitude,
            latitudeDeg = location.latitude,
            longitudeDeg = location.longitude
        )
        return msl.takeIf { it.isFinite() && it in -500.0..9_500.0 }
    }
}

/**
 * Diagnostic health classification for the `TYPE_LINEAR_ACCELERATION` sensor lifecycle.
 * Distinguishes confirmed hardware unavailability from intentional idle/paused states
 * (parked vehicle, gauge hidden, or synthetic replay) and active accelerometer fallback streaming
 * so Diagnostics cards never emit false persistent standby warnings.
 */
enum class LinearAccelHealthState(
    val displayLabel: String,
    val isHealthy: Boolean,
    val shouldWarnInDiagnostics: Boolean
) {
    ACTIVE_STREAMING(
        displayLabel = "Streaming",
        isHealthy = true,
        shouldWarnInDiagnostics = false
    ),
    ACCELEROMETER_FALLBACK(
        displayLabel = "Accelerometer fallback",
        isHealthy = true,
        shouldWarnInDiagnostics = false
    ),
    IDLE_PAUSED(
        displayLabel = "Idle / paused",
        isHealthy = true,
        shouldWarnInDiagnostics = false
    ),
    HARDWARE_UNAVAILABLE(
        displayLabel = "Hardware unavailable",
        isHealthy = false,
        shouldWarnInDiagnostics = true
    )
}

data class LinearAccelHealthSnapshot(
    val state: LinearAccelHealthState,
    val reason: String,
    val hardwareProbed: Boolean,
    val hasLinearAccelHardware: Boolean,
    val hasFallbackAccelHardware: Boolean,
    val isListenerRegistered: Boolean,
    val lastSampleMs: Long
)

class TelemetryGaugeTracker(
    private val onStateChanged: ((TelemetryGaugeState) -> Unit)? = null,
    private val onDownsampledSample: ((TelemetryLogSample) -> Unit)? = null,
    private val onTripSlotsRolledOver: ((trip1: TelemetryGaugeBucket, trip2: TelemetryGaugeBucket, windows: TelemetryTripSlotWindows) -> Unit)? = null
) : SensorEventListener {

    private var appContext: Context? = null
    private var sensorManager: SensorManager? = null
    private var linearAccelSensor: Sensor? = null
    private var gravitySensor: Sensor? = null
    private var fallbackAccelSensor: Sensor? = null
    private var pressureSensor: Sensor? = null
    private var isRegistered: Boolean = false
    private var hasBarometerHardware: Boolean = false
    private var linearAccelHardwareProbed: Boolean = false
    private var hasLinearAccelHardware: Boolean = false
    private var hasFallbackAccelHardware: Boolean = false
    private var isLinearAccelRegistered: Boolean = false
    private var isFallbackAccelRegistered: Boolean = false
    private var lastLinearAccelSampleMs: Long = 0L
    private var lastFallbackAccelSampleMs: Long = 0L

    private var state: TelemetryGaugeState = TelemetryGaugeState()

    // Idle lifecycle tracking (no car session, no trusted BT, no active route, stationary >= 60s)
    private var stationarySinceMs: Long? = null
    private var isSessionIdle: Boolean = false

    // Gravity-vector leveling state (m/s² in device frame)
    private var gravX: Double = 0.0
    private var gravY: Double = 0.0
    private var gravZ: Double = 0.0
    private var hasGravityFix: Boolean = false
    private var mountGravX: Double = 0.0
    private var mountGravY: Double = 0.0
    private var mountGravZ: Double = 0.0
    private var lastRawGravX: Double = 0.0
    private var lastRawGravY: Double = 0.0
    private var lastRawGravZ: Double = 0.0
    private var hasMountGravityBaseline: Boolean = false
    private var latestGravityTiltDeltaDeg: Double = 0.0
    private var lastLargeTiltSwingAtMs: Long = 0L

    // Live vehicle driving context for parked/unprojected & tilt-swing peak G-force gating
    private var hasVehicleDrivingContext: Boolean = false
    private var contextSpeedMph: Double = 0.0
    private var contextIsAaProjected: Boolean = false
    private var contextHasActiveVehicleBtLink: Boolean = false

    // Smoothed linear G state (pre-calibration leveled estimate + calibrated output)
    private var filteredUncalLatG: Double = 0.0
    private var filteredUncalLongG: Double = 0.0
    private var filteredLatG: Double = 0.0
    private var filteredLongG: Double = 0.0
    private var lastStatePublishMs: Long = 0L

    // Complementary filter altimeter + cold-start (<15m) & garage-exit spike gate state
    private var isAltitudeLocked: Boolean = false
    private var fusedAltitudeMeters: Double? = null
    private var climbAnchorAltitudeMeters: Double? = null
    private var lastBaroIsaAltitudeMeters: Double? = null
    private var lastBaroTimestampMs: Long = 0L
    private var pendingBaroSeedAnchor: Boolean = false
    private var lastValidatedGpsAltMeters: Double? = null
    private var lastValidatedGpsTimestampMs: Long = 0L
    private var pendingSpikeCandidateMeters: Double? = null
    private var pendingSpikeCandidateTimeMs: Long = 0L
    private var pendingColdStartNegAltMeters: Double? = null
    private var pendingColdStartNegAltTimeMs: Long = 0L
    private var altJumpWindowAnchorMeters: Double? = null
    private var altJumpWindowAnchorMs: Long = 0L
    private var lastAltCommitMs: Long = 0L
    private var lastProfileAppendAltMeters: Double? = null
    private var lastProfileAppendMs: Long = 0L

    // 2-second downsampling accumulator (primitive fields for zero allocation at 50 Hz)
    private var downsampleWindowStartMs: Long = 0L
    private var downsampleWindowSlot: TelemetryTripMode = TelemetryTripMode.TRIP_1
    private var downsampleSampleCount: Int = 0
    private var downsampleSumLongG: Double = 0.0
    private var downsampleSumLatG: Double = 0.0
    private var downsamplePeakLongG: Double = 0.0
    private var downsamplePeakLatG: Double = 0.0
    private var downsampleHasAltitude: Boolean = false
    private var downsampleLatestAltitudeM: Double = 0.0

    // Persistence & rollover window tracking for Trip 1 (active/latest) & Trip 2 (prior completed)
    private var trip1StartMs: Long = 0L
    private var trip2StartMs: Long = 0L
    private var trip2EndMs: Long = 0L
    private var pendingTripRollover: Boolean = false
    private var bucketsDirty: Boolean = false
    private var lastPersistedMs: Long = 0L

    @Synchronized
    fun snapshot(): TelemetryGaugeState = state

    @Synchronized
    fun isSensorRegistered(): Boolean = isRegistered

    @Synchronized
    fun linearAccelHealthSnapshot(nowMs: Long = System.currentTimeMillis()): LinearAccelHealthSnapshot =
        buildLinearAccelHealthLocked(nowMs = nowMs)

    private fun buildLinearAccelHealthLocked(
        slotMode: TelemetrySlotMode = state.slotMode,
        sessionIdle: Boolean = isSessionIdle,
        nowMs: Long = System.currentTimeMillis()
    ): LinearAccelHealthSnapshot {
        val isSynthetic = com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        return evaluateLinearAccelHealth(
            hardwareProbed = linearAccelHardwareProbed,
            hasLinearAccelHardware = hasLinearAccelHardware,
            hasFallbackAccelHardware = hasFallbackAccelHardware,
            isLinearAccelRegistered = isLinearAccelRegistered,
            isFallbackAccelRegistered = isFallbackAccelRegistered,
            slotMode = slotMode,
            isSessionIdle = sessionIdle,
            isSyntheticReplayActive = isSynthetic,
            lastLinearAccelSampleMs = lastLinearAccelSampleMs,
            lastFallbackAccelSampleMs = lastFallbackAccelSampleMs,
            nowMs = nowMs
        )
    }

    private fun probeAccelHardwareLocked(context: Context) {
        val mgr = sensorManager
            ?: (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)
            ?: return
        sensorManager = mgr
        val lin = runCatching { mgr.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) }.getOrNull()
        val acc = runCatching { mgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }.getOrNull()
        linearAccelHardwareProbed = true
        hasLinearAccelHardware = lin != null
        hasFallbackAccelHardware = acc != null
    }

    @Synchronized
    private fun recordHardwareAccelSampleTimestamp(isLinear: Boolean, nowMs: Long) {
        if (isLinear) {
            lastLinearAccelSampleMs = nowMs
        } else {
            lastFallbackAccelSampleMs = nowMs
        }
    }

    @Synchronized
    fun startSensors(context: Context) {
        appContext = context.applicationContext
        probeAccelHardwareLocked(context)
        if (isRegistered || !state.slotMode.isEnabled || isSessionIdle) {
            val health = buildLinearAccelHealthLocked()
            if (state.linearAccelHealth != health) {
                val next = state.copy(linearAccelHealth = health)
                state = next
                notifyListener(next)
            }
            return
        }
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            val health = buildLinearAccelHealthLocked()
            if (state.linearAccelHealth != health) {
                val next = state.copy(linearAccelHealth = health)
                state = next
                notifyListener(next)
            }
            return
        }
        val mgr = sensorManager
            ?: (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)
            ?: return
        sensorManager = mgr
        linearAccelSensor = mgr.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        gravitySensor = mgr.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val rawAccelSensor = mgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        linearAccelHardwareProbed = true
        hasLinearAccelHardware = linearAccelSensor != null
        hasFallbackAccelHardware = rawAccelSensor != null
        fallbackAccelSensor = if (gravitySensor == null || linearAccelSensor == null) {
            rawAccelSensor
        } else {
            null
        }
        pressureSensor = mgr.getDefaultSensor(Sensor.TYPE_PRESSURE)
        hasBarometerHardware = pressureSensor != null

        var anyRegistered = false
        var linearReg = false
        var fallbackReg = false
        linearAccelSensor?.let {
            if (runCatching { mgr.registerListener(this, it, SENSOR_RATE) }.getOrDefault(false)) {
                anyRegistered = true
                linearReg = true
            }
        }
        gravitySensor?.let {
            if (runCatching { mgr.registerListener(this, it, SENSOR_RATE) }.getOrDefault(false)) {
                anyRegistered = true
            }
        }
        fallbackAccelSensor?.let {
            if (runCatching { mgr.registerListener(this, it, SENSOR_RATE) }.getOrDefault(false)) {
                anyRegistered = true
                fallbackReg = true
            }
        }
        pressureSensor?.let {
            if (runCatching { mgr.registerListener(this, it, SENSOR_RATE) }.getOrDefault(false)) {
                anyRegistered = true
            }
        }

        isRegistered = anyRegistered
        isLinearAccelRegistered = linearReg
        isFallbackAccelRegistered = fallbackReg
        val next = state.copy(
            sensorsActive = isRegistered,
            hasBarometerHardware = hasBarometerHardware,
            isSessionIdle = isSessionIdle,
            linearAccelHealth = buildLinearAccelHealthLocked()
        )
        if (next != state) {
            state = next
            notifyListener(next)
        }
    }

    @Synchronized
    fun stopSensors() {
        flushDownsampleWindowLocked(System.currentTimeMillis())
        if (isRegistered) {
            runCatching { sensorManager?.unregisterListener(this) }
            isRegistered = false
        }
        isLinearAccelRegistered = false
        isFallbackAccelRegistered = false
        hasGravityFix = false
        gravX = 0.0
        gravY = 0.0
        gravZ = 0.0
        hasMountGravityBaseline = false
        mountGravX = 0.0
        mountGravY = 0.0
        mountGravZ = 0.0
        lastRawGravX = 0.0
        lastRawGravY = 0.0
        lastRawGravZ = 0.0
        latestGravityTiltDeltaDeg = 0.0
        lastLargeTiltSwingAtMs = 0L
        filteredLatG = 0.0
        filteredLongG = 0.0
        filteredUncalLatG = 0.0
        filteredUncalLongG = 0.0
        lastBaroIsaAltitudeMeters = null
        TelemetryRenderDataHub.clearLiveGForceMotion()
        val next = state.copy(
            sensorsActive = false,
            currentLateralG = 0.0,
            currentLongitudinalG = 0.0,
            currentCombinedG = 0.0,
            hasGForceSignal = false,
            isSessionIdle = isSessionIdle,
            linearAccelHealth = buildLinearAccelHealthLocked()
        )
        if (next != state) {
            state = next
            notifyListener(next)
        }
    }

    /**
     * Clears live G-force motion buffers and resets filtered G accumulators cleanly on synthetic
     * replay start, arrival hold, or session stop so stale hardware accelerometer readings can
     * never bleed into idle `0.00G` states.
     */
    @Synchronized
    fun clearLiveMotionState(): TelemetryGaugeState {
        filteredLatG = 0.0
        filteredLongG = 0.0
        filteredUncalLatG = 0.0
        filteredUncalLongG = 0.0
        TelemetryRenderDataHub.clearLiveGForceMotion()
        val next = state.copy(
            currentLateralG = 0.0,
            currentLongitudinalG = 0.0,
            currentCombinedG = 0.0,
            hasGForceSignal = false
        )
        if (next != state) {
            state = next
            notifyListener(next)
        }
        return state
    }

    /**
     * Evaluates sensor lifecycle hygiene based on the confirmed idle rule:
     * Unregisters all `SENSOR_DELAY_GAME` listeners completely whenever `slotMode == NONE` OR
     * `!isDrivingSessionActive && !isMoving` for `>= 60s`. Re-registers immediately on activity.
     */
    @Synchronized
    fun evaluateSensorLifecycle(
        context: Context,
        isDrivingSessionActive: Boolean,
        isMoving: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        appContext = context.applicationContext
        if (!linearAccelHardwareProbed) {
            probeAccelHardwareLocked(context)
        }
        if (!state.slotMode.isEnabled) {
            isSessionIdle = false
            stationarySinceMs = null
            stopSensors()
            return false
        }

        if (isDrivingSessionActive || isMoving) {
            stationarySinceMs = null
            isSessionIdle = false
            if (!isRegistered) {
                startSensors(context)
            } else {
                val health = buildLinearAccelHealthLocked(nowMs = nowMs)
                if (state.isSessionIdle || state.linearAccelHealth != health) {
                    val next = state.copy(
                        isSessionIdle = false,
                        sensorsActive = isRegistered,
                        linearAccelHealth = health
                    )
                    state = next
                    notifyListener(next)
                }
            }
            return isRegistered
        }

        // No active car/BT/route session and stationary: count up to 60 seconds before unregistering
        val since = stationarySinceMs
        if (since == null) {
            stationarySinceMs = nowMs
            val health = buildLinearAccelHealthLocked(nowMs = nowMs)
            if (state.linearAccelHealth != health) {
                val next = state.copy(linearAccelHealth = health)
                state = next
                notifyListener(next)
            }
            return isRegistered
        }
        if (nowMs - since >= IDLE_UNREGISTER_DELAY_MS) {
            isSessionIdle = true
            stopSensors()
            return false
        }
        return isRegistered
    }

    @Synchronized
    fun syncSettings(
        slotMode: TelemetrySlotMode,
        activeGauge: ActiveTelemetryGauge,
        tripMode: TelemetryTripMode,
        showOnAndroidAuto: Boolean,
        cometTailSeconds: Float = state.cometTailSeconds,
        calibrationLatOffsetG: Double = state.calibrationLatOffsetG,
        calibrationLongOffsetG: Double = state.calibrationLongOffsetG
    ): TelemetryGaugeState {
        val clampedTail = cometTailSeconds.coerceIn(
            TelemetryGaugeState.MIN_COMET_TAIL_SECONDS,
            TelemetryGaugeState.MAX_COMET_TAIL_SECONDS
        )
        val cleanLatOff = calibrationLatOffsetG.takeIf { it.isFinite() }?.coerceIn(-1.5, 1.5) ?: 0.0
        val cleanLongOff = calibrationLongOffsetG.takeIf { it.isFinite() }?.coerceIn(-1.5, 1.5) ?: 0.0
        val next = state.copy(
            slotMode = slotMode,
            activeGauge = activeGauge,
            tripMode = tripMode,
            showOnAndroidAuto = showOnAndroidAuto,
            cometTailSeconds = clampedTail,
            calibrationLatOffsetG = cleanLatOff,
            calibrationLongOffsetG = cleanLongOff,
            linearAccelHealth = buildLinearAccelHealthLocked(slotMode = slotMode)
        )
        if (next != state) {
            state = next
            notifyListener(next)
            TelemetryRenderDataHub.notifyListeners()
        }
        return state
    }

    @Synchronized
    fun currentTripSlotWindows(): TelemetryTripSlotWindows = TelemetryTripSlotWindows(
        trip1StartMs = trip1StartMs,
        trip2StartMs = trip2StartMs,
        trip2EndMs = trip2EndMs,
        pendingRollover = pendingTripRollover
    )

    @Synchronized
    fun seedPersistedBuckets(
        trip1: TelemetryGaugeBucket,
        trip2: TelemetryGaugeBucket,
        windows: TelemetryTripSlotWindows? = null,
        nowMs: Long = System.currentTimeMillis()
    ): TelemetryGaugeState {
        if (windows != null && windows.hasActiveWindows) {
            trip1StartMs = windows.trip1StartMs
            trip2StartMs = windows.trip2StartMs
            trip2EndMs = windows.trip2EndMs
            pendingTripRollover = windows.pendingRollover
        } else {
            trip1StartMs = if (!trip1.isEmpty() && trip1.lastUpdatedMs > 0L) trip1.lastUpdatedMs else 0L
            trip2StartMs = 0L
            trip2EndMs = 0L
            pendingTripRollover = false
        }
        if (!trip1.isEmpty() &&
            trip1.lastUpdatedMs > 0L &&
            nowMs > trip1.lastUpdatedMs &&
            (nowMs - trip1.lastUpdatedMs) >= TRIP_IDLE_ROLLOVER_GAP_MS
        ) {
            pendingTripRollover = true
        }
        val next = state.copy(
            trip1Bucket = trip1,
            trip2Bucket = trip2
        )
        state = next
        bucketsDirty = false
        TelemetryRenderDataHub.seedPersistedElevationProfiles(
            trip1Profile = trip1.elevationProfileMeters,
            trip2Profile = trip2.elevationProfileMeters
        )
        notifyListener(next)
        return state
    }

    /**
     * Ensures the previous completed trip (`TRIP_1`) cleanly rolls over into `TRIP_2` before
     * recording samples of a newly started drive (either after an explicit [onTripEnded] or an
     * idle gap >= [TRIP_IDLE_ROLLOVER_GAP_MS]).
     */
    private fun maybeRolloverBeforeActiveDriveSampleLocked(nowMs: Long) {
        val currentT1 = state.trip1Bucket
        val idleGapExceeded = !currentT1.isEmpty() &&
            currentT1.lastUpdatedMs > 0L &&
            nowMs > currentT1.lastUpdatedMs &&
            (nowMs - currentT1.lastUpdatedMs) >= TRIP_IDLE_ROLLOVER_GAP_MS

        if (pendingTripRollover || idleGapExceeded) {
            if (!currentT1.isEmpty()) {
                rolloverTrip1ToTrip2Locked(nowMs)
            } else {
                pendingTripRollover = false
                if (trip1StartMs == 0L) {
                    trip1StartMs = nowMs
                }
            }
        } else if (trip1StartMs == 0L) {
            trip1StartMs = nowMs
        }
    }

    private fun rolloverTrip1ToTrip2Locked(nowMs: Long) {
        flushDownsampleWindowLocked(
            state.trip1Bucket.lastUpdatedMs.takeIf { it > 0L && it < nowMs } ?: (nowMs - 1L).coerceAtLeast(0L)
        )
        val oldTrip1 = state.trip1Bucket
        val oldTrip1End = oldTrip1.lastUpdatedMs.takeIf { it > 0L && it < nowMs } ?: (nowMs - 1L).coerceAtLeast(1L)
        val oldTrip1Start = when {
            trip1StartMs in 1L..oldTrip1End -> trip1StartMs
            else -> oldTrip1End
        }
        val rolledTrip2 = oldTrip1.copy(
            elevationProfileMeters = TelemetryRenderDataHub
                .elevationBufferFor(TelemetryTripMode.TRIP_1)
                .exportSnapshot(maxExportPoints = 64)
        )
        TelemetryRenderDataHub.rolloverTrip1ElevationToTrip2()

        trip2StartMs = oldTrip1Start
        trip2EndMs = oldTrip1End
        trip1StartMs = nowMs
        pendingTripRollover = false
        climbAnchorAltitudeMeters = fusedAltitudeMeters ?: state.currentAltitudeMeters

        val freshTrip1 = TelemetryGaugeBucket()
        val next = state.copy(
            trip1Bucket = freshTrip1,
            trip2Bucket = rolledTrip2
        )
        state = next
        bucketsDirty = true
        lastPersistedMs = nowMs
        val windowsSnapshot = currentTripSlotWindows()
        onTripSlotsRolledOver?.invoke(freshTrip1, rolledTrip2, windowsSnapshot)
    }

    /**
     * One-tap parked "Zero / Calibrate" action from Phone Settings.
     * Refuses calibration if moving (`>= 2.0 mph`); while parked, captures current gravity-leveled
     * resting G offsets so resting dot centers at `(0.00g, 0.00g)`.
     *
     * Returns `(latOffsetG, longOffsetG, feedbackMessage)` on success, or `null` if moving.
     */
    @Synchronized
    fun calibrateZeroWhileParked(
        currentSpeedMph: Double,
        nowMs: Long = System.currentTimeMillis()
    ): Triple<Double, Double, String>? {
        if (currentSpeedMph.isFinite() && currentSpeedMph >= PARKED_CALIBRATION_MAX_MPH) {
            val next = state.copy(
                calibrationFeedback = "Park vehicle (< 2 mph) before calibrating G-force"
            )
            state = next
            notifyListener(next)
            return null
        }
        val latOff = filteredUncalLatG.coerceIn(-1.0, 1.0)
        val longOff = filteredUncalLongG.coerceIn(-1.0, 1.0)
        filteredLatG = 0.0
        filteredLongG = 0.0
        TelemetryRenderDataHub.clearLiveGForceMotion()
        val feedback = String.format(
            Locale.US,
            "Zeroed resting offset (Lat %+.2fg, Long %+.2fg)",
            latOff,
            longOff
        )
        val next = state.copy(
            calibrationLatOffsetG = latOff,
            calibrationLongOffsetG = longOff,
            lastCalibratedAtMs = nowMs,
            calibrationFeedback = feedback,
            currentLateralG = 0.0,
            currentLongitudinalG = 0.0,
            currentCombinedG = 0.0
        )
        state = next
        notifyListener(next)
        return Triple(latOff, longOff, feedback)
    }

    /**
     * Updates the live vehicle driving context (`speedMph`, active Android Auto projection state,
     * and active trusted-vehicle Bluetooth link state) used by [shouldGatePeakGForceUpdate] to
     * block parked/unprojected indoor phone-handling G-force peaks while preserving real `0 mph`
     * launch and hard-stop braking peaks whenever Android Auto or vehicle Bluetooth is linked.
     */
    @Synchronized
    fun updateVehicleDrivingContext(
        speedMph: Double,
        isAaProjected: Boolean,
        hasActiveVehicleBtLink: Boolean
    ) {
        hasVehicleDrivingContext = true
        contextSpeedMph = speedMph
        contextIsAaProjected = isAaProjected
        contextHasActiveVehicleBtLink = hasActiveVehicleBtLink
    }

    /**
     * Returns the effective live gravity-vector tilt swing angle (degrees), holding at least
     * [PEAK_G_GATE_MAX_TILT_SWING_DEG] across [PEAK_G_GATE_TILT_SETTLE_WINDOW_MS] after a major
     * device orientation swing so filter decay after handling cannot leak a fake G-force peak.
     */
    @Synchronized
    fun currentGravityTiltDeltaDeg(nowMs: Long = System.currentTimeMillis()): Double {
        val recentSwingHoldActive = lastLargeTiltSwingAtMs > 0L &&
            nowMs >= lastLargeTiltSwingAtMs &&
            (nowMs - lastLargeTiltSwingAtMs) <= PEAK_G_GATE_TILT_SETTLE_WINDOW_MS
        return if (recentSwingHoldActive) {
            max(latestGravityTiltDeltaDeg, PEAK_G_GATE_MAX_TILT_SWING_DEG)
        } else {
            latestGravityTiltDeltaDeg
        }
    }

    /**
     * Updates the gravity reference vector `(gx, gy, gz)` in m/s² for phone mount & orientation
     * leveling and tracks large device-tilt / orientation swings for [shouldGatePeakGForceUpdate].
     */
    @Synchronized
    @JvmOverloads
    fun onGravityVectorSample(
        gxMps2: Double,
        gyMps2: Double,
        gzMps2: Double,
        nowMs: Long = System.currentTimeMillis(),
        isRawAccelerometerFallback: Boolean = false
    ) {
        if (!gxMps2.isFinite() || !gyMps2.isFinite() || !gzMps2.isFinite()) return
        val mag = sqrt(gxMps2 * gxMps2 + gyMps2 * gyMps2 + gzMps2 * gzMps2)
        if (mag < 2.0 || mag > 20.0) return
        if (!hasGravityFix) {
            gravX = gxMps2
            gravY = gyMps2
            gravZ = gzMps2
            hasGravityFix = true
            mountGravX = gxMps2
            mountGravY = gyMps2
            mountGravZ = gzMps2
            lastRawGravX = gxMps2
            lastRawGravY = gyMps2
            lastRawGravZ = gzMps2
            hasMountGravityBaseline = true
            latestGravityTiltDeltaDeg = 0.0
        } else {
            val canEvaluateTilt = !isRawAccelerometerFallback ||
                mag in RAW_ACCEL_TILT_EVAL_MIN_MPS2..RAW_ACCEL_TILT_EVAL_MAX_MPS2
            if (canEvaluateTilt) {
                val rawStepTiltDeg = computeGravityTiltDeltaDeg(
                    prevGxMps2 = lastRawGravX,
                    prevGyMps2 = lastRawGravY,
                    prevGzMps2 = lastRawGravZ,
                    nextGxMps2 = gxMps2,
                    nextGyMps2 = gyMps2,
                    nextGzMps2 = gzMps2
                )
                lastRawGravX = gxMps2
                lastRawGravY = gyMps2
                lastRawGravZ = gzMps2

                val settledInNewMountAfterSwing = rawStepTiltDeg <= MOUNT_GRAVITY_SETTLED_STEP_MAX_DEG &&
                    lastLargeTiltSwingAtMs > 0L &&
                    nowMs > lastLargeTiltSwingAtMs &&
                    (nowMs - lastLargeTiltSwingAtMs) > PEAK_G_GATE_TILT_SETTLE_WINDOW_MS
                if (settledInNewMountAfterSwing) {
                    gravX = gxMps2
                    gravY = gyMps2
                    gravZ = gzMps2
                    mountGravX = gxMps2
                    mountGravY = gyMps2
                    mountGravZ = gzMps2
                    hasMountGravityBaseline = true
                    latestGravityTiltDeltaDeg = rawStepTiltDeg
                    return
                }

                val deltaFromFiltered = computeGravityTiltDeltaDeg(
                    prevGxMps2 = gravX,
                    prevGyMps2 = gravY,
                    prevGzMps2 = gravZ,
                    nextGxMps2 = gxMps2,
                    nextGyMps2 = gyMps2,
                    nextGzMps2 = gzMps2
                )
                val deltaFromMount = if (hasMountGravityBaseline) {
                    computeGravityTiltDeltaDeg(
                        prevGxMps2 = mountGravX,
                        prevGyMps2 = mountGravY,
                        prevGzMps2 = mountGravZ,
                        nextGxMps2 = gxMps2,
                        nextGyMps2 = gyMps2,
                        nextGzMps2 = gzMps2
                    )
                } else {
                    deltaFromFiltered
                }
                val effectiveTiltDeg = max(deltaFromFiltered, deltaFromMount)
                latestGravityTiltDeltaDeg = effectiveTiltDeg
                if (effectiveTiltDeg >= PEAK_G_GATE_MAX_TILT_SWING_DEG) {
                    lastLargeTiltSwingAtMs = nowMs
                }
                if (!hasMountGravityBaseline) {
                    mountGravX = gxMps2
                    mountGravY = gyMps2
                    mountGravZ = gzMps2
                    hasMountGravityBaseline = true
                } else {
                    mountGravX += (gxMps2 - mountGravX) * MOUNT_GRAVITY_BASELINE_ALPHA
                    mountGravY += (gyMps2 - mountGravY) * MOUNT_GRAVITY_BASELINE_ALPHA
                    mountGravZ += (gzMps2 - mountGravZ) * MOUNT_GRAVITY_BASELINE_ALPHA
                }
            }
            gravX += (gxMps2 - gravX) * GRAVITY_LOW_PASS_ALPHA
            gravY += (gyMps2 - gravY) * GRAVITY_LOW_PASS_ALPHA
            gravZ += (gzMps2 - gravZ) * GRAVITY_LOW_PASS_ALPHA
        }
    }

    /**
     * Projects 3D linear acceleration `(ax, ay, az)` onto the gravity-leveled horizontal plane
     * compensated for current display rotation (`Surface.ROTATION_0/90/180/270`), strictly
     * subtracting any Earth gravity component and dividing `m/s²` by `9.80665f` before returning
     * `(lateralG, longitudinalG)` in units of standard gravity (`G`).
     */
    internal fun projectGravityLeveledHorizontalG(
        axMps2: Double,
        ayMps2: Double,
        azMps2: Double,
        displayRotation: Int = resolveDisplayRotation()
    ): Pair<Double, Double> {
        val gravityDivisor = STANDARD_GRAVITY_MPS2_F.toDouble()
        val gMag = sqrt(gravX * gravX + gravY * gravY + gravZ * gravZ)
        if (!hasGravityFix || gMag < 2.0) {
            // Fallback before first gravity sample arrives: if an un-subtracted Earth gravity
            // vector (~9.78 - 9.81 m/s²) leaks along a vertical device axis while stationary,
            // subtract gravity first so 9.78 m/s² never leaks into longitudinal/lateral G.
            val vecMag = sqrt(axMps2 * axMps2 + ayMps2 * ayMps2 + azMps2 * azMps2)
            val isUnleveledGravityLeak = vecMag in 9.2..10.4 &&
                (abs(ayMps2) >= 9.0 || abs(azMps2) >= 9.0) &&
                abs(axMps2) < 0.6
            val cleanAx = if (isUnleveledGravityLeak) 0.0 else axMps2
            val cleanAy = if (isUnleveledGravityLeak && abs(ayMps2) >= 9.0) {
                ayMps2 - kotlin.math.sign(ayMps2) * gravityDivisor
            } else {
                ayMps2
            }
            val cleanAz = if (isUnleveledGravityLeak && abs(azMps2) >= 9.0) {
                azMps2 - kotlin.math.sign(azMps2) * gravityDivisor
            } else {
                azMps2
            }
            val (rx, ry) = remapScreenAxes(cleanAx, cleanAy, displayRotation)
            val rawLong = if (abs(ry) >= abs(cleanAz)) ry else -cleanAz
            return (rx / gravityDivisor) to (rawLong / gravityDivisor)
        }

        // Explicitly subtract any raw gravity vector if the incoming sample still includes (gravX, gravY, gravZ)
        val gx = gravX / gMag
        val gy = gravY / gMag
        val gz = gravZ / gMag
        val rawDotG = axMps2 * gx + ayMps2 * gy + azMps2 * gz
        val linAx = if (abs(rawDotG - gMag) < 1.5) axMps2 - gravX else axMps2
        val linAy = if (abs(rawDotG - gMag) < 1.5) ayMps2 - gravY else ayMps2
        val linAz = if (abs(rawDotG - gMag) < 1.5) azMps2 - gravZ else azMps2

        // Remove vertical (gravity-aligned) acceleration so road bumps/tilt don't bleed into horizontal G
        val aDotG = linAx * gx + linAy * gy + linAz * gz
        val hx = linAx - aDotG * gx
        val hy = linAy - aDotG * gy
        val hz = linAz - aDotG * gz

        // Choose nominal screen-right vector based on display rotation (handles portrait, landscape, folded/unfolded)
        val (refRx, refRy, refRz) = when (displayRotation) {
            Surface.ROTATION_90 -> Triple(0.0, -1.0, 0.0)
            Surface.ROTATION_180 -> Triple(-1.0, 0.0, 0.0)
            Surface.ROTATION_270 -> Triple(0.0, 1.0, 0.0)
            else -> Triple(1.0, 0.0, 0.0)
        }

        // Orthogonalize screen-right against gravity to form horizontal lateral basis vector `rightHat`
        var rDotG = refRx * gx + refRy * gy + refRz * gz
        var rx = refRx - rDotG * gx
        var ry = refRy - rDotG * gy
        var rz = refRz - rDotG * gz
        var rMag = sqrt(rx * rx + ry * ry + rz * rz)
        if (rMag < 0.15) {
            // Device lying sideways along reference axis — fall back to screen-up axis
            val altX = 0.0
            val altY = 1.0
            val altZ = 0.0
            rDotG = altX * gx + altY * gy + altZ * gz
            rx = altX - rDotG * gx
            ry = altY - rDotG * gy
            rz = altZ - rDotG * gz
            rMag = sqrt(rx * rx + ry * ry + rz * rz).coerceAtLeast(1e-6)
        }
        rx /= rMag
        ry /= rMag
        rz /= rMag

        // Horizontal forward basis vector `forwardHat = cross(gHat, rightHat)` (orthogonal to both gravity & lateral)
        val fx = gy * rz - gz * ry
        val fy = gz * rx - gx * rz
        val fz = gx * ry - gy * rx

        val latG = (hx * rx + hy * ry + hz * rz) / gravityDivisor
        val longG = (hx * fx + hy * fy + hz * fz) / gravityDivisor
        return latG to longG
    }

    private fun remapScreenAxes(ax: Double, ay: Double, rotation: Int): Pair<Double, Double> = when (rotation) {
        Surface.ROTATION_90 -> (-ay) to ax
        Surface.ROTATION_180 -> (-ax) to (-ay)
        Surface.ROTATION_270 -> ay to (-ax)
        else -> ax to ay
    }

    private fun resolveDisplayRotation(): Int {
        val ctx = appContext ?: return Surface.ROTATION_0
        return runCatching {
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        }.getOrDefault(Surface.ROTATION_0)
    }

    /**
     * Ingests a linear acceleration sample (m/s², gravity removed) and updates:
     * - Gravity-leveled, low-pass filtered, calibration-adjusted live `(latG, longG)`
     * - High-frequency zero-alloc [TelemetryRenderDataHub] comet trail
     * - All three trip buckets (`L`, `1`, `2`) including 4-way peak-hold markers when not gated
     *   by [shouldGatePeakGForceUpdate] (parked & unprojected or undergoing a large tilt swing)
     */
    @Synchronized
    fun onLinearAccelerationSample(
        axMps2: Double,
        ayMps2: Double,
        azMps2: Double,
        nowMs: Long = System.currentTimeMillis(),
        displayRotation: Int = resolveDisplayRotation(),
        speedMph: Double? = null,
        isAaProjected: Boolean? = null,
        hasActiveVehicleBtLink: Boolean? = null,
        gravityTiltDeltaDeg: Double? = null
    ): TelemetryGaugeState {
        if (!state.slotMode.isEnabled) return state
        if (!axMps2.isFinite() || !ayMps2.isFinite() || !azMps2.isFinite()) return state

        val (rawLatG, rawLongG) = projectGravityLeveledHorizontalG(axMps2, ayMps2, azMps2, displayRotation)
        val clampedRawLat = rawLatG.coerceIn(-MAX_VALID_G, MAX_VALID_G)
        val clampedRawLong = rawLongG.coerceIn(-MAX_VALID_G, MAX_VALID_G)

        if (!state.hasGForceSignal) {
            filteredUncalLatG = clampedRawLat
            filteredUncalLongG = clampedRawLong
        } else {
            filteredUncalLatG += (clampedRawLat - filteredUncalLatG) * G_LOW_PASS_ALPHA
            filteredUncalLongG += (clampedRawLong - filteredUncalLongG) * G_LOW_PASS_ALPHA
        }

        val calLat = (filteredUncalLatG - state.calibrationLatOffsetG).coerceIn(-MAX_VALID_G, MAX_VALID_G)
        val calLong = (filteredUncalLongG - state.calibrationLongOffsetG).coerceIn(-MAX_VALID_G, MAX_VALID_G)
        filteredLatG = calLat
        filteredLongG = calLong

        val effLatG = if (abs(calLat) < G_NOISE_DEADBAND) 0.0 else calLat
        val effLongG = if (abs(calLong) < G_NOISE_DEADBAND) 0.0 else calLong
        val combinedG = hypot(effLatG, effLongG).coerceIn(0.0, MAX_VALID_G)

        // Push every 50 Hz sample into zero-allocation render hub for smooth 60 fps comet tail
        TelemetryRenderDataHub.recordGForceSample(
            latG = effLatG.toFloat(),
            longG = effLongG.toFloat(),
            combinedG = combinedG.toFloat(),
            timestampMs = nowMs
        )

        val isEphemeralSim = com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        val effectiveTiltDeltaDeg = gravityTiltDeltaDeg ?: currentGravityTiltDeltaDeg(nowMs)
        val hasDrivingContext = hasVehicleDrivingContext ||
            speedMph != null ||
            isAaProjected != null ||
            hasActiveVehicleBtLink != null
        val peakUpdateGated = if (hasDrivingContext) {
            shouldGatePeakGForceUpdate(
                speedMph = speedMph ?: contextSpeedMph,
                isAaProjected = isAaProjected ?: contextIsAaProjected,
                hasActiveVehicleBtLink = hasActiveVehicleBtLink ?: contextHasActiveVehicleBtLink,
                gravityTiltDeltaDeg = effectiveTiltDeltaDeg
            )
        } else {
            shouldGatePeakGForceUpdate(
                speedMph = PEAK_G_GATE_MIN_MOVING_SPEED_MPH,
                isAaProjected = false,
                hasActiveVehicleBtLink = false,
                gravityTiltDeltaDeg = effectiveTiltDeltaDeg
            )
        }

        // Fold into ~2-second downsampled persistence window only for real non-gated driving
        if (!isEphemeralSim && !peakUpdateGated) {
            maybeRolloverBeforeActiveDriveSampleLocked(nowMs)
            accumulateDownsampleGForceLocked(
                latG = effLatG,
                longG = effLongG,
                nowMs = nowMs
            )
        }

        val nextLive = if (peakUpdateGated) {
            state.liveBucket
        } else {
            updateBucketWithGForce(state.liveBucket, effLatG, effLongG, combinedG, nowMs)
        }
        // Accumulate continuously into Live, Trip 1, and Trip 2 regardless of active display tab (L / 1 / 2)
        val nextTrip1 = if (isEphemeralSim || peakUpdateGated) {
            state.trip1Bucket
        } else {
            updateBucketWithGForce(state.trip1Bucket, effLatG, effLongG, combinedG, nowMs)
        }
        val nextTrip2 = if (isEphemeralSim || peakUpdateGated) {
            state.trip2Bucket
        } else {
            updateBucketWithGForce(state.trip2Bucket, effLatG, effLongG, combinedG, nowMs)
        }

        if (!isEphemeralSim && (nextTrip1 != state.trip1Bucket || nextTrip2 != state.trip2Bucket)) {
            bucketsDirty = true
        }

        val shouldPublish = nowMs - lastStatePublishMs >= STATE_PUBLISH_INTERVAL_MS
        val nextHealth = if (shouldPublish || state.linearAccelHealth == null) {
            buildLinearAccelHealthLocked(nowMs = nowMs)
        } else {
            state.linearAccelHealth
        }
        val next = state.copy(
            currentLateralG = effLatG,
            currentLongitudinalG = effLongG,
            currentCombinedG = combinedG,
            hasGForceSignal = true,
            liveBucket = nextLive,
            trip1Bucket = nextTrip1,
            trip2Bucket = nextTrip2,
            linearAccelHealth = nextHealth
        )
        state = next
        if (shouldPublish) {
            lastStatePublishMs = nowMs
            notifyListener(next)
        }
        return state
    }

    /**
     * Ingests a barometric pressure sample (hPa) at `SENSOR_DELAY_GAME`.
     * Drives smooth short-term elevation deltas ONLY once the GPS `< 15m` cold-start lock has
     * been established so pre-lock barometer readings never plot bogus unanchored curves.
     */
    @Synchronized
    fun onBarometricPressureSample(
        pressureHpa: Float,
        nowMs: Long = System.currentTimeMillis()
    ): TelemetryGaugeState {
        if (!state.slotMode.isEnabled) return state
        if (!pressureHpa.isFinite() || pressureHpa !in 300f..1100f) return state
        hasBarometerHardware = true

        val isaAltMeters = SensorManager.getAltitude(
            SensorManager.PRESSURE_STANDARD_ATMOSPHERE,
            pressureHpa
        ).toDouble()
        if (!isaAltMeters.isFinite()) return state

        val prevIsa = lastBaroIsaAltitudeMeters
        lastBaroIsaAltitudeMeters = isaAltMeters
        lastBaroTimestampMs = nowMs

        // First barometer sample after a pre-barometer parked-pin altitude seed latches the
        // pressure baseline cleanly to the seeded altitude without emitting a jump step.
        if (pendingBaroSeedAnchor) {
            pendingBaroSeedAnchor = false
            val next = state.copy(
                hasBarometerHardware = true,
                isBarometricAltitude = isAltitudeLocked
            )
            if (next != state) {
                state = next
                notifyListener(next)
            }
            return state
        }

        // Hold off plotting until GPS horizontal accuracy settles strictly < 15m (or parked-pin seed locks)
        if (!isAltitudeLocked || fusedAltitudeMeters == null || prevIsa == null) {
            return state
        }

        val rawDelta = isaAltMeters - prevIsa
        // Reject impossible single-frame barometric glitches (e.g., slamming a car door / cabin pressure pulse)
        if (!rawDelta.isFinite() || abs(rawDelta) > MAX_BARO_STEP_METERS) {
            return state
        }
        // Smooth barometric micro-jitter while preserving real grade changes
        val smoothedDelta = rawDelta * BARO_DELTA_SMOOTH_ALPHA
        val currentFused = fusedAltitudeMeters!!
        val nextFused = (currentFused + smoothedDelta).coerceIn(-500.0, 9_500.0)
        // Clamp impossible cumulative garage-exit / pressure-pulse jumps (> 12 m within <= 2 s)
        if (exceedsShortWindowJumpClampLocked(nextFused, currentFused, nowMs)) {
            return state
        }
        fusedAltitudeMeters = nextFused

        return commitFusedAltitudeMeters(
            altitudeMeters = nextFused,
            isBarometric = true,
            nowMs = nowMs
        )
    }

    /**
     * Seeds the barometric altimeter baseline from a saved [com.example.state.ParkedVehiclePin]
     * altitude so zero-GPS concrete garage departures report valid floor-by-floor elevation from
     * second 0 instead of holding `ALT --` / `NaN` until outdoor `< 15 m` GNSS acquisition.
     *
     * - Returns `false` if [altitudeMeters] is non-finite or outside `-500.0..6000.0` m, or if
     *   altitude is already locked with a finite reading (protecting active GNSS/barometer locks).
     * - If a fresh barometric pressure reading is already present, anchors to it immediately;
     *   otherwise arms a one-shot pending pressure anchor so the very first barometer sample
     *   latches seamlessly to [altitudeMeters].
     * - Leaves `lastValidatedGpsAltMeters` unset so the first real outdoor `< 15 m` GNSS fix
     *   reconciles smoothly through the complementary filter without false spike rejection.
     */
    @Synchronized
    fun seedBarometerAltitudeFromParkedPin(
        altitudeMeters: Double,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!altitudeMeters.isFinite() ||
            altitudeMeters !in PARKED_PIN_ALTITUDE_MIN_METERS..PARKED_PIN_ALTITUDE_MAX_METERS
        ) {
            return false
        }
        val alreadyLockedFinite = isAltitudeLocked &&
            (fusedAltitudeMeters?.isFinite() == true || state.currentAltitudeMeters?.isFinite() == true)
        if (alreadyLockedFinite) {
            return false
        }

        val hasFreshBaro = lastBaroIsaAltitudeMeters != null &&
            lastBaroTimestampMs > 0L &&
            (nowMs - lastBaroTimestampMs) in 0L until BARO_FRESH_WINDOW_MS
        if (hasFreshBaro) {
            pendingBaroSeedAnchor = false
        } else {
            lastBaroIsaAltitudeMeters = null
            pendingBaroSeedAnchor = true
        }

        pendingColdStartNegAltMeters = null
        pendingColdStartNegAltTimeMs = 0L
        pendingSpikeCandidateMeters = null
        pendingSpikeCandidateTimeMs = 0L
        isAltitudeLocked = true
        fusedAltitudeMeters = altitudeMeters
        climbAnchorAltitudeMeters = altitudeMeters
        altJumpWindowAnchorMeters = altitudeMeters
        altJumpWindowAnchorMs = nowMs
        lastAltCommitMs = nowMs

        commitFusedAltitudeMeters(
            altitudeMeters = altitudeMeters,
            isBarometric = hasFreshBaro || hasBarometerHardware,
            nowMs = nowMs,
            forcePlot = true
        )
        return true
    }

    /**
     * Convenience entry point that converts raw WGS84 ellipsoidal [Location.altitude] into Mean Sea
     * Level (MSL) orthometric altitude (via API 34+ `mslAltitudeMeters` or local geoid undulation)
     * before feeding the barometer + GPS complementary filter.
     */
    @Synchronized
    fun onGpsLocationFix(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        speedMph: Double? = if (location.hasSpeed()) location.speed * 2.23693629 else null
    ): TelemetryGaugeState {
        val mslMeters = MslAltitudeConverter.toMslAltitudeMeters(location)
        return onGpsAltitudeFix(
            hasAltitude = mslMeters != null,
            altitudeMeters = mslMeters ?: Double.NaN,
            hasAccuracy = location.hasAccuracy(),
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else Float.MAX_VALUE,
            nowMs = nowMs,
            speedMph = speedMph
        )
    }

    /**
     * Ingests a Mean Sea Level (MSL) GPS altitude fix with horizontal accuracy gating (`< 15m`
     * cold-start gate), urban-canyon spike damping (`accuracy > 8.0m` or `speed < 5 mph`), and
     * single-sample outlier spike rejection before fusing with barometric pressure deltas.
     * Runs even when [TelemetrySlotMode.NONE] is selected so the fused MSL altitude remains the
     * single canonical altitude source for both Free-Drive HUD and gauge.
     */
    @Synchronized
    fun onGpsAltitudeFix(
        hasAltitude: Boolean,
        altitudeMeters: Double,
        hasAccuracy: Boolean,
        accuracyMeters: Float,
        nowMs: Long = System.currentTimeMillis(),
        speedMph: Double? = null
    ): TelemetryGaugeState {
        if (!hasAltitude || !altitudeMeters.isFinite() || altitudeMeters !in -500.0..9_500.0) {
            return state
        }

        val accuracyValid = hasAccuracy &&
            accuracyMeters.isFinite() &&
            accuracyMeters > 0f &&
            accuracyMeters < GPS_ALTITUDE_LOCK_ACCURACY_METERS

        if (!isAltitudeLocked) {
            // Cold-start gate: strictly wait until horizontal accuracy < 15m (displaying "ALT --")
            if (!accuracyValid) return state
            // Guard against wild negative cold-start geoid spikes and garage-exit negative-meter drift
            if (altitudeMeters < -150.0) return state
            if (altitudeMeters < NEGATIVE_DRIFT_FLOOR_METERS) {
                val isStoppedOrCrawling = speedMph != null &&
                    speedMph.isFinite() &&
                    speedMph < URBAN_CANYON_LOW_SPEED_MPH
                val requiredAcc = if (isStoppedOrCrawling) 6.0f else GARAGE_NEGATIVE_LOCK_MAX_ACCURACY_METERS
                if (accuracyMeters > requiredAcc) {
                    return state
                }
                val prevNeg = pendingColdStartNegAltMeters
                val prevNegAgeMs = nowMs - pendingColdStartNegAltTimeMs
                if (prevNeg == null ||
                    prevNegAgeMs !in 200L..12_000L ||
                    abs(altitudeMeters - prevNeg) > NEGATIVE_COLD_START_CONFIRM_TOLERANCE_METERS
                ) {
                    pendingColdStartNegAltMeters = altitudeMeters
                    pendingColdStartNegAltTimeMs = nowMs
                    return state
                }
            }
            pendingColdStartNegAltMeters = null
            pendingColdStartNegAltTimeMs = 0L
            pendingBaroSeedAnchor = false
            isAltitudeLocked = true
            fusedAltitudeMeters = altitudeMeters
            climbAnchorAltitudeMeters = altitudeMeters
            lastValidatedGpsAltMeters = altitudeMeters
            lastValidatedGpsTimestampMs = nowMs
            altJumpWindowAnchorMeters = altitudeMeters
            altJumpWindowAnchorMs = nowMs
            lastAltCommitMs = nowMs
            pendingSpikeCandidateMeters = null
            pendingSpikeCandidateTimeMs = 0L
            return commitFusedAltitudeMeters(
                altitudeMeters = altitudeMeters,
                isBarometric = hasBarometerHardware && (nowMs - lastBaroTimestampMs) < BARO_FRESH_WINDOW_MS,
                nowMs = nowMs,
                forcePlot = true
            )
        }

        // Ignore degraded fixes (> 25m accuracy) while locked so garage exits don't corrupt fusion
        if (hasAccuracy && accuracyMeters.isFinite() && accuracyMeters > GPS_DEGRADED_ACCURACY_METERS) {
            return state
        }

        val horizontalAccuracy = if (hasAccuracy && accuracyMeters.isFinite() && accuracyMeters > 0f) {
            accuracyMeters
        } else {
            null
        }
        return ingestValidatedReferenceAltitude(
            referenceAltMeters = altitudeMeters,
            nowMs = nowMs,
            horizontalAccuracyMeters = horizontalAccuracy,
            speedMph = speedMph
        )
    }

    /**
     * Backward-compatible GPS altitude entry point for already-locked altitude fixes (e.g., tests or
     * pre-validated fixtures).
     */
    @Synchronized
    fun onGpsAltitudeSample(
        altitudeMeters: Double,
        nowMs: Long = System.currentTimeMillis()
    ): TelemetryGaugeState = onGpsAltitudeFix(
        hasAltitude = true,
        altitudeMeters = altitudeMeters,
        hasAccuracy = true,
        accuracyMeters = 5.0f,
        nowMs = nowMs
    )

    /**
     * Optional detector MSL altitude hook (e.g., Uniden R8 GPS/POI channel when altitude is exposed).
     * Participates in the same spike gate and slow complementary-filter re-anchor.
     */
    @Synchronized
    fun onDetectorAltitudeSample(
        altitudeMeters: Double,
        nowMs: Long = System.currentTimeMillis()
    ): TelemetryGaugeState {
        if (!altitudeMeters.isFinite() || altitudeMeters !in -500.0..9_500.0) return state
        if (!isAltitudeLocked) {
            // Detector altitude can also establish initial lock only if plausible (above -150m)
            if (altitudeMeters < -150.0) return state
            pendingBaroSeedAnchor = false
            isAltitudeLocked = true
            fusedAltitudeMeters = altitudeMeters
            climbAnchorAltitudeMeters = altitudeMeters
            lastValidatedGpsAltMeters = altitudeMeters
            lastValidatedGpsTimestampMs = nowMs
            return commitFusedAltitudeMeters(
                altitudeMeters = altitudeMeters,
                isBarometric = hasBarometerHardware && (nowMs - lastBaroTimestampMs) < BARO_FRESH_WINDOW_MS,
                nowMs = nowMs,
                forcePlot = true
            )
        }
        return ingestValidatedReferenceAltitude(referenceAltMeters = altitudeMeters, nowMs = nowMs)
    }

    private fun exceedsShortWindowJumpClampLocked(
        candidateAltitudeMeters: Double,
        previousAltitudeMeters: Double?,
        nowMs: Long
    ): Boolean {
        if (previousAltitudeMeters != null &&
            lastAltCommitMs > 0L &&
            (nowMs - lastAltCommitMs) in 0L..GARAGE_EXIT_WINDOW_MS &&
            abs(candidateAltitudeMeters - previousAltitudeMeters) > GARAGE_EXIT_MAX_JUMP_METERS
        ) {
            return true
        }
        val anchor = altJumpWindowAnchorMeters
        if (anchor != null &&
            altJumpWindowAnchorMs > 0L &&
            (nowMs - altJumpWindowAnchorMs) in 0L..GARAGE_EXIT_WINDOW_MS &&
            abs(candidateAltitudeMeters - anchor) > GARAGE_EXIT_MAX_JUMP_METERS
        ) {
            return true
        }
        return false
    }

    /**
     * Rejects single-sample altitude outliers before applying complementary-filter GPS re-anchoring
     * (when barometer is active) or smooth GPS-only filtering (when barometer is absent).
     * Heavily damps GPS vertical re-anchoring when horizontal GPS accuracy is degraded (`> 8.0m`)
     * or vehicle speed is `< 5 mph`, rejects uncalibrated negative-meter drift under degraded
     * accuracy, and clamps impossible garage-exit jumps (`> 12 m` within `<= 2 s`) so settled
     * barometric altitude and `totalClimbM`/`totalDescentM` stay accurate.
     */
    private fun ingestValidatedReferenceAltitude(
        referenceAltMeters: Double,
        nowMs: Long,
        horizontalAccuracyMeters: Float? = null,
        speedMph: Double? = null
    ): TelemetryGaugeState {
        val degradedHorizontalAccuracy = horizontalAccuracyMeters != null &&
            horizontalAccuracyMeters.isFinite() &&
            horizontalAccuracyMeters > URBAN_CANYON_DEGRADED_ACCURACY_METERS
        val isStoppedOrCrawling = speedMph != null &&
            speedMph.isFinite() &&
            speedMph < URBAN_CANYON_LOW_SPEED_MPH
        val applyUrbanCanyonDamping = degradedHorizontalAccuracy || isStoppedOrCrawling

        val curFused = fusedAltitudeMeters
        // Reject uncalibrated negative-meter GNSS drift under degraded accuracy / garage re-acquisition
        if (curFused != null &&
            curFused > 0.0 &&
            referenceAltMeters < NEGATIVE_DRIFT_FLOOR_METERS &&
            (degradedHorizontalAccuracy || horizontalAccuracyMeters == null || isStoppedOrCrawling)
        ) {
            return state
        }

        val prevRef = lastValidatedGpsAltMeters
        val prevTime = lastValidatedGpsTimestampMs
        val refDeltaMs = if (prevTime > 0L) (nowMs - prevTime).coerceAtLeast(0L) else Long.MAX_VALUE
        val commitDeltaMs = if (lastAltCommitMs > 0L) (nowMs - lastAltCommitMs).coerceAtLeast(0L) else Long.MAX_VALUE

        // Hard garage-exit re-acquisition clamp: reject > 12 m GNSS jumps arriving within <= 2 s
        if (curFused != null &&
            commitDeltaMs <= GARAGE_EXIT_WINDOW_MS &&
            abs(referenceAltMeters - curFused) > GARAGE_EXIT_MAX_JUMP_METERS
        ) {
            pendingSpikeCandidateMeters = referenceAltMeters
            pendingSpikeCandidateTimeMs = nowMs
            return state
        }

        if (prevRef != null && prevTime > 0L) {
            val dtSec = ((nowMs - prevTime).coerceAtLeast(100L)) / 1000.0
            val jump = abs(referenceAltMeters - prevRef)
            val maxAllowedJump = when {
                refDeltaMs <= GARAGE_EXIT_WINDOW_MS -> GARAGE_EXIT_MAX_JUMP_METERS
                isStoppedOrCrawling && dtSec <= 30.0 -> DAMPED_MAX_GPS_SINGLE_STEP_METERS
                else -> max(
                    MAX_GPS_SINGLE_STEP_METERS,
                    dtSec * MAX_VERTICAL_SPEED_MPS
                )
            }
            if (jump > maxAllowedJump) {
                // Single-sample spike gate: require a confirming second sample within 15m AFTER > 2s
                val pending = pendingSpikeCandidateMeters
                val pendingAgeMs = nowMs - pendingSpikeCandidateTimeMs
                if (refDeltaMs > GARAGE_EXIT_WINDOW_MS &&
                    pending != null &&
                    pendingAgeMs in (GARAGE_EXIT_WINDOW_MS + 1L)..12_000L &&
                    abs(referenceAltMeters - pending) <= SPIKE_CONFIRM_TOLERANCE_METERS
                ) {
                    // Two consistent readings confirm a genuine elevation shift (e.g., tunnel exit)
                    pendingSpikeCandidateMeters = null
                    pendingSpikeCandidateTimeMs = 0L
                } else {
                    pendingSpikeCandidateMeters = referenceAltMeters
                    pendingSpikeCandidateTimeMs = nowMs
                    return state
                }
            } else {
                pendingSpikeCandidateMeters = null
                pendingSpikeCandidateTimeMs = 0L
            }
        }

        lastValidatedGpsAltMeters = referenceAltMeters
        lastValidatedGpsTimestampMs = nowMs

        val baroActive = hasBarometerHardware &&
            lastBaroIsaAltitudeMeters != null &&
            (nowMs - lastBaroTimestampMs) < BARO_FRESH_WINDOW_MS

        val gpsAnchorAlpha = if (applyUrbanCanyonDamping) {
            DAMPED_COMPLEMENTARY_GPS_ANCHOR_ALPHA
        } else {
            COMPLEMENTARY_GPS_ANCHOR_ALPHA
        }
        val gpsOnlyAlpha = if (applyUrbanCanyonDamping) {
            DAMPED_GPS_ONLY_SMOOTH_ALPHA
        } else {
            GPS_ONLY_SMOOTH_ALPHA
        }

        val rawNextFused = if (curFused == null) {
            referenceAltMeters
        } else if (baroActive) {
            // Complementary filter: barometer drives smooth short-term deltas; GPS slowly re-anchors
            // to cancel long-term weather-driven barometric drift across Trip 1 / Trip 2 drives.
            curFused + (referenceAltMeters - curFused) * gpsAnchorAlpha
        } else {
            // Clean GPS-only fallback when TYPE_PRESSURE hardware is absent
            curFused + (referenceAltMeters - curFused) * gpsOnlyAlpha
        }

        // Preserve settled barometer/fused altitude if fusion would jump > 12 m within <= 2 s
        if (curFused != null && exceedsShortWindowJumpClampLocked(rawNextFused, curFused, nowMs)) {
            return state
        }
        fusedAltitudeMeters = rawNextFused

        return commitFusedAltitudeMeters(
            altitudeMeters = rawNextFused,
            isBarometric = baroActive,
            nowMs = nowMs
        )
    }

    private fun commitFusedAltitudeMeters(
        altitudeMeters: Double,
        isBarometric: Boolean,
        nowMs: Long,
        forcePlot: Boolean = false
    ): TelemetryGaugeState {
        val prevAlt = state.currentAltitudeMeters
        if (prevAlt != null && state.isAltitudeLocked &&
            exceedsShortWindowJumpClampLocked(altitudeMeters, prevAlt, nowMs)
        ) {
            fusedAltitudeMeters = prevAlt
            return state
        }

        // Hysteresis elevation delta: hold anchor across smooth 50 Hz barometric / 1 Hz GPS
        // micro-steps until net displacement reaches >= 1.2 m so smooth climbs/descents never
        // drop to 0.0 m while small stationary jitter remains suppressed.
        val effectiveDelta = if (state.isAltitudeLocked) {
            val (creditedDelta, nextAnchor) = accumulateHysteresisAltitudeDelta(
                anchorAltitudeMeters = climbAnchorAltitudeMeters ?: prevAlt,
                currentAltitudeMeters = altitudeMeters
            )
            climbAnchorAltitudeMeters = nextAnchor
            creditedDelta
        } else {
            climbAnchorAltitudeMeters = altitudeMeters
            0.0
        }

        if (altJumpWindowAnchorMeters == null ||
            altJumpWindowAnchorMs == 0L ||
            (nowMs - altJumpWindowAnchorMs) > GARAGE_EXIT_WINDOW_MS
        ) {
            altJumpWindowAnchorMeters = altitudeMeters
            altJumpWindowAnchorMs = nowMs
        }
        lastAltCommitMs = nowMs

        val isEphemeralSim = com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()

        if (!isEphemeralSim) {
            maybeRolloverBeforeActiveDriveSampleLocked(nowMs)
        }

        // Append to zero-allocation auto-compressing elevation profile buffers
        val shouldAppendPlot = forcePlot ||
            lastProfileAppendAltMeters == null ||
            abs(altitudeMeters - lastProfileAppendAltMeters!!) >= PLOT_SAMPLE_MIN_DELTA_METERS ||
            (nowMs - lastProfileAppendMs) >= PLOT_SAMPLE_INTERVAL_MS
        if (shouldAppendPlot) {
            lastProfileAppendAltMeters = altitudeMeters
            lastProfileAppendMs = nowMs
            if (isEphemeralSim) {
                TelemetryRenderDataHub.elevationBufferFor(TelemetryTripMode.LIVE).append(altitudeMeters.toFloat())
                TelemetryRenderDataHub.notifyListeners()
            } else {
                TelemetryRenderDataHub.recordAltitudeForActiveTrip(altitudeMeters.toFloat())
                TelemetryRenderDataHub.elevationBufferFor(TelemetryTripMode.TRIP_2).append(altitudeMeters.toFloat())
            }
        }

        // Update ~2-second downsampled persistence window with locked altitude only for real driving
        if (!isEphemeralSim) {
            accumulateDownsampleAltitudeLocked(altitudeMeters = altitudeMeters, nowMs = nowMs)
        }

        // Accumulate climb/descent and altitude bounds continuously across Live, Trip 1, and Trip 2
        // regardless of which display tab (L / 1 / 2) is currently selected.
        val nextLive = updateBucketWithAltitude(state.liveBucket, altitudeMeters, effectiveDelta, nowMs)
        val nextTrip1 = if (isEphemeralSim) state.trip1Bucket else updateBucketWithAltitude(state.trip1Bucket, altitudeMeters, effectiveDelta, nowMs)
        val nextTrip2 = if (isEphemeralSim) state.trip2Bucket else updateBucketWithAltitude(state.trip2Bucket, altitudeMeters, effectiveDelta, nowMs)

        if (!isEphemeralSim && (nextTrip1 != state.trip1Bucket || nextTrip2 != state.trip2Bucket)) {
            bucketsDirty = true
        }

        val next = state.copy(
            currentAltitudeMeters = altitudeMeters,
            isAltitudeLocked = isAltitudeLocked,
            isBarometricAltitude = isBarometric,
            hasBarometerHardware = hasBarometerHardware,
            liveBucket = nextLive,
            trip1Bucket = nextTrip1,
            trip2Bucket = nextTrip2
        )
        state = next
        if (forcePlot || nowMs - lastStatePublishMs >= STATE_PUBLISH_INTERVAL_MS || prevAlt == null) {
            lastStatePublishMs = nowMs
            notifyListener(next)
        }
        return state
    }

    /**
     * Schedules the strict 10-second `L` (Live) auto-clear countdown after a real trip end,
     * arms `TRIP_1 -> TRIP_2` rollover for when the next drive begins, and immediately clears
     * live G-force motion buffers so arrival hold starts at `0.00G`.
     * NEVER call this for temporary traffic stops (`speed == 0`).
     */
    @Synchronized
    fun onTripEnded(
        reason: TelemetryTripEndReason,
        nowMs: Long = System.currentTimeMillis()
    ): TelemetryGaugeState {
        flushDownsampleWindowLocked(nowMs)
        val isEphemeralSim = com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        if (!isEphemeralSim && !state.trip1Bucket.isEmpty()) {
            pendingTripRollover = true
            bucketsDirty = true
        }
        filteredLatG = 0.0
        filteredLongG = 0.0
        filteredUncalLatG = 0.0
        filteredUncalLongG = 0.0
        TelemetryRenderDataHub.clearLiveGForceMotion()
        val deadline = nowMs + TelemetryGaugeState.LIVE_AUTO_CLEAR_DELAY_MS
        val next = state.copy(
            currentLateralG = 0.0,
            currentLongitudinalG = 0.0,
            currentCombinedG = 0.0,
            liveAutoClearDeadlineMs = deadline,
            liveAutoClearReason = reason
        )
        state = next
        notifyListener(next)
        return state
    }

    @Synchronized
    fun onTripResumed(nowMs: Long = System.currentTimeMillis()): TelemetryGaugeState {
        val isEphemeralSim = com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        if (!isEphemeralSim && pendingTripRollover && !state.trip1Bucket.isEmpty()) {
            rolloverTrip1ToTrip2Locked(nowMs)
        }
        if (state.liveAutoClearDeadlineMs == null && state.liveAutoClearReason == null) {
            return state
        }
        val next = state.copy(
            liveAutoClearDeadlineMs = null,
            liveAutoClearReason = null
        )
        state = next
        notifyListener(next)
        return state
    }

    @Synchronized
    fun tickAutoClear(nowMs: Long = System.currentTimeMillis()): Boolean {
        val deadline = state.liveAutoClearDeadlineMs ?: return false
        if (nowMs < deadline) return false

        TelemetryRenderDataHub.clearElevationBucket(TelemetryTripMode.LIVE)
        TelemetryRenderDataHub.cometTrail.clear()
        val next = state.copy(
            liveBucket = TelemetryGaugeBucket(),
            liveAutoClearDeadlineMs = null,
            liveAutoClearReason = null
        )
        state = next
        notifyListener(next)
        return true
    }

    @Synchronized
    fun resetTripBucket(
        mode: TelemetryTripMode,
        nowMs: Long = System.currentTimeMillis()
    ): TelemetryGaugeState {
        TelemetryRenderDataHub.clearElevationBucket(mode)
        climbAnchorAltitudeMeters = fusedAltitudeMeters ?: state.currentAltitudeMeters
        val cleared = TelemetryGaugeBucket()
        val next = when (mode) {
            TelemetryTripMode.LIVE -> state.copy(
                liveBucket = cleared,
                liveAutoClearDeadlineMs = null,
                liveAutoClearReason = null,
                lastResetFeedback = "Live (L) gauge stats cleared",
                lastResetFeedbackMs = nowMs
            )
            TelemetryTripMode.TRIP_1 -> {
                flushDownsampleWindowLocked(nowMs)
                trip1StartMs = nowMs
                pendingTripRollover = false
                bucketsDirty = true
                state.copy(
                    trip1Bucket = cleared,
                    lastResetFeedback = "Trip 1 reset across G-Force & Altimeter",
                    lastResetFeedbackMs = nowMs
                )
            }
            TelemetryTripMode.TRIP_2 -> {
                trip2StartMs = 0L
                trip2EndMs = 0L
                bucketsDirty = true
                state.copy(
                    trip2Bucket = cleared,
                    lastResetFeedback = "Trip 2 reset across G-Force & Altimeter",
                    lastResetFeedbackMs = nowMs
                )
            }
        }
        state = next
        notifyListener(next)
        return state
    }

    @Synchronized
    fun consumeBucketsToPersist(
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<TelemetryGaugeBucket, TelemetryGaugeBucket>? {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return null
        }
        if (!bucketsDirty && !force) return null
        if (!force && lastPersistedMs > 0L && (nowMs - lastPersistedMs) < PERSIST_THROTTLE_MS) {
            return null
        }
        bucketsDirty = false
        lastPersistedMs = nowMs
        val t1WithProfile = state.trip1Bucket.copy(
            elevationProfileMeters = TelemetryRenderDataHub
                .elevationBufferFor(TelemetryTripMode.TRIP_1)
                .exportSnapshot(maxExportPoints = 64)
        )
        val t2WithProfile = state.trip2Bucket.copy(
            elevationProfileMeters = TelemetryRenderDataHub
                .elevationBufferFor(TelemetryTripMode.TRIP_2)
                .exportSnapshot(maxExportPoints = 64)
        )
        return t1WithProfile to t2WithProfile
    }

    override fun onSensorChanged(event: SensorEvent?) {
        event ?: return
        // Suppress live hardware sensor frames whenever synthetic replay or simulation loop is active
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        val nowMs = System.currentTimeMillis()
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                if (event.values.size >= 3) {
                    onGravityVectorSample(
                        gxMps2 = event.values[0].toDouble(),
                        gyMps2 = event.values[1].toDouble(),
                        gzMps2 = event.values[2].toDouble(),
                        nowMs = nowMs,
                        isRawAccelerometerFallback = false
                    )
                }
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (event.values.size >= 3) {
                    recordHardwareAccelSampleTimestamp(isLinear = true, nowMs = nowMs)
                    val ax = event.values[0].toDouble()
                    val ay = event.values[1].toDouble()
                    val az = event.values[2].toDouble()
                    val mag = sqrt(ax * ax + ay * ay + az * az)
                    if (!hasGravityFix && mag in 8.8..10.8) {
                        onGravityVectorSample(ax, ay, az, nowMs = nowMs)
                    }
                    onLinearAccelerationSample(
                        axMps2 = if (hasGravityFix && mag in 8.8..10.8) ax - gravX else ax,
                        ayMps2 = if (hasGravityFix && mag in 8.8..10.8) ay - gravY else ay,
                        azMps2 = if (hasGravityFix && mag in 8.8..10.8) az - gravZ else az,
                        nowMs = nowMs
                    )
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (event.values.size >= 3) {
                    val ax = event.values[0].toDouble()
                    val ay = event.values[1].toDouble()
                    val az = event.values[2].toDouble()
                    onGravityVectorSample(
                        gxMps2 = ax,
                        gyMps2 = ay,
                        gzMps2 = az,
                        nowMs = nowMs,
                        isRawAccelerometerFallback = true
                    )
                    if (linearAccelSensor == null) {
                        recordHardwareAccelSampleTimestamp(isLinear = false, nowMs = nowMs)
                        onLinearAccelerationSample(
                            axMps2 = ax - gravX,
                            ayMps2 = ay - gravY,
                            azMps2 = az - gravZ,
                            nowMs = nowMs
                        )
                    }
                }
            }
            Sensor.TYPE_PRESSURE -> {
                if (event.values.isNotEmpty()) {
                    onBarometricPressureSample(
                        pressureHpa = event.values[0],
                        nowMs = nowMs
                    )
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun updateBucketWithGForce(
        bucket: TelemetryGaugeBucket,
        lateralG: Double,
        longitudinalG: Double,
        combinedG: Double,
        nowMs: Long
    ): TelemetryGaugeBucket {
        val cleanLat = if (lateralG.isFinite() && abs(lateralG) in G_NOISE_DEADBAND..MAX_VALID_G) lateralG else 0.0
        val cleanLong = if (longitudinalG.isFinite() && abs(longitudinalG) in G_NOISE_DEADBAND..MAX_VALID_G) longitudinalG else 0.0
        val cleanCombined = if (combinedG.isFinite() && combinedG in G_NOISE_DEADBAND..MAX_VALID_G) {
            combinedG
        } else {
            hypot(cleanLat, cleanLong).let { if (it in G_NOISE_DEADBAND..MAX_VALID_G) it else 0.0 }
        }
        val absLat = abs(cleanLat)
        val leftG = (-cleanLat).coerceAtLeast(0.0)
        val rightG = cleanLat.coerceAtLeast(0.0)
        val accelG = cleanLong.coerceAtLeast(0.0)
        val brakeG = (-cleanLong).coerceAtLeast(0.0)
        return bucket.copy(
            peakCombinedG = max(bucket.peakCombinedG.takeIf { it <= MAX_VALID_G } ?: 0.0, cleanCombined),
            peakLateralG = max(bucket.peakLateralG.takeIf { it <= MAX_VALID_G } ?: 0.0, absLat),
            peakLeftG = max(bucket.peakLeftG.takeIf { it <= MAX_VALID_G } ?: 0.0, leftG),
            peakRightG = max(bucket.peakRightG.takeIf { it <= MAX_VALID_G } ?: 0.0, rightG),
            peakAccelG = max(bucket.peakAccelG.takeIf { it <= MAX_VALID_G } ?: 0.0, accelG),
            peakBrakeG = max(bucket.peakBrakeG.takeIf { it <= MAX_VALID_G } ?: 0.0, brakeG),
            gSampleCount = bucket.gSampleCount + 1,
            lastUpdatedMs = nowMs
        )
    }

    private fun updateBucketWithAltitude(
        bucket: TelemetryGaugeBucket,
        altitudeMeters: Double,
        effectiveDeltaMeters: Double,
        nowMs: Long
    ): TelemetryGaugeBucket {
        val nextStart = bucket.startAltitudeMeters ?: altitudeMeters
        val nextMin = bucket.minAltitudeMeters?.let { min(it, altitudeMeters) } ?: altitudeMeters
        val nextMax = bucket.maxAltitudeMeters?.let { max(it, altitudeMeters) } ?: altitudeMeters
        val climbAdd = if (effectiveDeltaMeters > 0.0) effectiveDeltaMeters else 0.0
        val descentAdd = if (effectiveDeltaMeters < 0.0) -effectiveDeltaMeters else 0.0
        return bucket.copy(
            startAltitudeMeters = nextStart,
            latestAltitudeMeters = altitudeMeters,
            minAltitudeMeters = nextMin,
            maxAltitudeMeters = nextMax,
            totalClimbMeters = bucket.totalClimbMeters + climbAdd,
            totalDescentMeters = bucket.totalDescentMeters + descentAdd,
            altSampleCount = bucket.altSampleCount + 1,
            lastUpdatedMs = nowMs
        )
    }

    /**
     * Explicitly flushes any accumulated partial ~2-second downsampling window (e.g. before export
     * or graceful service shutdown).
     */
    @Synchronized
    fun flushDownsampleWindow(nowMs: Long = System.currentTimeMillis()): TelemetryLogSample? {
        return flushDownsampleWindowLocked(nowMs)
    }

    private fun accumulateDownsampleGForceLocked(
        latG: Double,
        longG: Double,
        nowMs: Long
    ) {
        if (onDownsampledSample == null) return
        // Active real-drive samples always record into TRIP_1 regardless of which HUD gauge tab
        // (L / 1 / 2) is currently displayed, and roll cleanly to TRIP_2 on next drive.
        if (downsampleWindowStartMs == 0L) {
            downsampleWindowStartMs = nowMs
            downsampleWindowSlot = TelemetryTripMode.TRIP_1
        } else if (downsampleWindowSlot != TelemetryTripMode.TRIP_1) {
            flushDownsampleWindowLocked(nowMs)
            downsampleWindowStartMs = nowMs
            downsampleWindowSlot = TelemetryTripMode.TRIP_1
        }

        downsampleSumLongG += longG
        downsampleSumLatG += latG
        if (abs(longG) > abs(downsamplePeakLongG)) {
            downsamplePeakLongG = longG
        }
        if (abs(latG) > abs(downsamplePeakLatG)) {
            downsamplePeakLatG = latG
        }
        downsampleSampleCount++

        val curAlt = fusedAltitudeMeters
        if (isAltitudeLocked && curAlt != null && curAlt.isFinite()) {
            downsampleHasAltitude = true
            downsampleLatestAltitudeM = curAlt
        }

        if (nowMs - downsampleWindowStartMs >= TelemetryLogRepository.DOWNSAMPLE_INTERVAL_MS) {
            flushDownsampleWindowLocked(nowMs)
        }
    }

    private fun accumulateDownsampleAltitudeLocked(
        altitudeMeters: Double,
        nowMs: Long
    ) {
        if (onDownsampledSample == null) return
        if (!isAltitudeLocked || !altitudeMeters.isFinite()) return
        if (downsampleWindowStartMs == 0L) {
            downsampleWindowStartMs = nowMs
            downsampleWindowSlot = TelemetryTripMode.TRIP_1
        }
        downsampleHasAltitude = true
        downsampleLatestAltitudeM = altitudeMeters

        if (nowMs - downsampleWindowStartMs >= TelemetryLogRepository.DOWNSAMPLE_INTERVAL_MS) {
            flushDownsampleWindowLocked(nowMs)
        }
    }

    private fun flushDownsampleWindowLocked(nowMs: Long): TelemetryLogSample? {
        val listener = onDownsampledSample ?: return null
        if (downsampleWindowStartMs == 0L) return null
        if (downsampleSampleCount <= 0 && !downsampleHasAltitude) {
            resetDownsampleAccumulatorLocked()
            return null
        }

        val count = downsampleSampleCount
        val avgLong = if (count > 0) downsampleSumLongG / count else 0.0
        val avgLat = if (count > 0) downsampleSumLatG / count else 0.0
        val peakLong = if (count > 0) downsamplePeakLongG else 0.0
        val peakLat = if (count > 0) downsamplePeakLatG else 0.0
        val alt: Double? = if (downsampleHasAltitude && downsampleLatestAltitudeM.isFinite()) {
            downsampleLatestAltitudeM
        } else if (isAltitudeLocked && fusedAltitudeMeters?.isFinite() == true) {
            fusedAltitudeMeters
        } else {
            null
        }
        val sample = TelemetryLogSample(
            timestamp = nowMs,
            avgLongitudinalG = avgLong,
            peakLongitudinalG = peakLong,
            avgLateralG = avgLat,
            peakLateralG = peakLat,
            altitude = alt,
            tripSlot = downsampleWindowSlot
        )
        resetDownsampleAccumulatorLocked()
        listener.invoke(sample)
        return sample
    }

    private fun resetDownsampleAccumulatorLocked() {
        downsampleWindowStartMs = 0L
        downsampleWindowSlot = TelemetryTripMode.TRIP_1
        downsampleSampleCount = 0
        downsampleSumLongG = 0.0
        downsampleSumLatG = 0.0
        downsamplePeakLongG = 0.0
        downsamplePeakLatG = 0.0
        downsampleHasAltitude = false
        downsampleLatestAltitudeM = 0.0
    }

    private fun notifyListener(snapshot: TelemetryGaugeState) {
        onStateChanged?.invoke(snapshot)
    }

    companion object {
        const val SENSOR_RATE: Int = SensorManager.SENSOR_DELAY_GAME
        const val IDLE_UNREGISTER_DELAY_MS: Long = 60_000L
        const val PARKED_CALIBRATION_MAX_MPH: Double = 2.0
        const val IDLE_MOVING_THRESHOLD_MPH: Double = 1.5
        const val STANDARD_GRAVITY_MPS2_F: Float = 9.80665f
        const val STANDARD_GRAVITY_MPS2: Double = 9.80665
        const val GRAVITY_LOW_PASS_ALPHA: Double = 0.08
        const val MOUNT_GRAVITY_BASELINE_ALPHA: Double = 0.02
        const val G_LOW_PASS_ALPHA: Double = 0.22
        const val G_NOISE_DEADBAND: Double = 0.03
        const val MAX_VALID_G: Double = 2.5
        const val PEAK_G_GATE_MIN_MOVING_SPEED_MPH: Double = 2.5
        const val PEAK_G_GATE_MAX_TILT_SWING_DEG: Double = 18.0
        const val PEAK_G_GATE_TILT_SETTLE_WINDOW_MS: Long = 600L
        private const val RAW_ACCEL_TILT_EVAL_MIN_MPS2: Double = 8.0
        private const val RAW_ACCEL_TILT_EVAL_MAX_MPS2: Double = 11.5
        private const val MOUNT_GRAVITY_SETTLED_STEP_MAX_DEG: Double = 3.0

        /**
         * Pure-JVM 3D angular delta (in degrees `0..180`) between two gravity vectors.
         */
        fun computeGravityTiltDeltaDeg(
            prevGxMps2: Double,
            prevGyMps2: Double,
            prevGzMps2: Double,
            nextGxMps2: Double,
            nextGyMps2: Double,
            nextGzMps2: Double
        ): Double {
            if (!prevGxMps2.isFinite() || !prevGyMps2.isFinite() || !prevGzMps2.isFinite() ||
                !nextGxMps2.isFinite() || !nextGyMps2.isFinite() || !nextGzMps2.isFinite()
            ) {
                return 0.0
            }
            val prevMag = sqrt(prevGxMps2 * prevGxMps2 + prevGyMps2 * prevGyMps2 + prevGzMps2 * prevGzMps2)
            val nextMag = sqrt(nextGxMps2 * nextGxMps2 + nextGyMps2 * nextGyMps2 + nextGzMps2 * nextGzMps2)
            if (prevMag < 2.0 || nextMag < 2.0) return 0.0
            val cosTheta = ((prevGxMps2 * nextGxMps2 + prevGyMps2 * nextGyMps2 + prevGzMps2 * nextGzMps2) /
                (prevMag * nextMag)).coerceIn(-1.0, 1.0)
            return Math.toDegrees(acos(cosTheta))
        }

        /**
         * Pure-JVM peak G-force gate blocking `TRIP_1` / `TRIP_2` (and `LIVE` peak-hold) peak
         * G-force updates whenever:
         * (a) the vehicle is stationary and unprojected (`!speedMph.isFinite() || speedMph < minMovingSpeedMph`
         *     AND `!isAaProjected` AND `!hasActiveVehicleBtLink`), OR
         * (b) the phone is undergoing a large device-tilt / gravity-vector orientation swing
         *     (`abs(gravityTiltDeltaDeg) >= maxTiltSwingDeg`) from picking up or rotating the phone.
         *
         * Preserves real `0 mph` launch and hard-stop braking peaks whenever Android Auto or
         * trusted-vehicle Bluetooth is actively linked and the device remains steadily mounted.
         */
        fun shouldGatePeakGForceUpdate(
            speedMph: Double,
            isAaProjected: Boolean,
            hasActiveVehicleBtLink: Boolean,
            gravityTiltDeltaDeg: Double = 0.0,
            minMovingSpeedMph: Double = PEAK_G_GATE_MIN_MOVING_SPEED_MPH,
            maxTiltSwingDeg: Double = PEAK_G_GATE_MAX_TILT_SWING_DEG
        ): Boolean {
            val safeMinSpeedMph = if (minMovingSpeedMph.isFinite()) {
                minMovingSpeedMph.coerceAtLeast(0.0)
            } else {
                PEAK_G_GATE_MIN_MOVING_SPEED_MPH
            }
            val safeMaxTiltDeg = if (maxTiltSwingDeg.isFinite()) {
                maxTiltSwingDeg.coerceAtLeast(0.0)
            } else {
                PEAK_G_GATE_MAX_TILT_SWING_DEG
            }
            val isStationaryAndUnprojected = (!speedMph.isFinite() || speedMph < safeMinSpeedMph) &&
                !isAaProjected &&
                !hasActiveVehicleBtLink
            if (isStationaryAndUnprojected) {
                return true
            }
            if (!gravityTiltDeltaDeg.isFinite()) {
                return true
            }
            val absTiltDeg = abs(gravityTiltDeltaDeg)
            return if (safeMaxTiltDeg > 0.0) {
                absTiltDeg >= safeMaxTiltDeg
            } else {
                absTiltDeg > 0.0
            }
        }

        // Altimeter fusion & spike gate constants
        const val PARKED_PIN_ALTITUDE_MIN_METERS: Double = -500.0
        const val PARKED_PIN_ALTITUDE_MAX_METERS: Double = 6_000.0
        const val GPS_ALTITUDE_LOCK_ACCURACY_METERS: Float = 15.0f
        const val GPS_DEGRADED_ACCURACY_METERS: Float = 25.0f
        const val URBAN_CANYON_DEGRADED_ACCURACY_METERS: Float = 8.0f
        const val URBAN_CANYON_LOW_SPEED_MPH: Double = 5.0
        const val MAX_GPS_SINGLE_STEP_METERS: Double = 45.0
        const val DAMPED_MAX_GPS_SINGLE_STEP_METERS: Double = 4.5
        const val MAX_VERTICAL_SPEED_MPS: Double = 18.0
        const val SPIKE_CONFIRM_TOLERANCE_METERS: Double = 15.0
        const val MAX_BARO_STEP_METERS: Double = 8.0
        const val BARO_DELTA_SMOOTH_ALPHA: Double = 0.65
        const val BARO_FRESH_WINDOW_MS: Long = 5_000L
        const val COMPLEMENTARY_GPS_ANCHOR_ALPHA: Double = 0.08
        const val DAMPED_COMPLEMENTARY_GPS_ANCHOR_ALPHA: Double = 0.005
        const val GPS_ONLY_SMOOTH_ALPHA: Double = 0.30
        const val DAMPED_GPS_ONLY_SMOOTH_ALPHA: Double = 0.04
        const val ALTITUDE_DELTA_DEADBAND_METERS: Double = 1.2
        const val MAX_STEP_ALT_DELTA_METERS: Double = 60.0
        const val GARAGE_EXIT_MAX_JUMP_METERS: Double = 12.0
        const val GARAGE_EXIT_WINDOW_MS: Long = 2_000L
        const val NEGATIVE_DRIFT_FLOOR_METERS: Double = -5.0
        const val GARAGE_NEGATIVE_LOCK_MAX_ACCURACY_METERS: Float = 8.0f
        const val NEGATIVE_COLD_START_CONFIRM_TOLERANCE_METERS: Double = 5.0
        const val TRIP_IDLE_ROLLOVER_GAP_MS: Long = 20L * 60_000L
        const val PLOT_SAMPLE_MIN_DELTA_METERS: Double = 0.6
        const val PLOT_SAMPLE_INTERVAL_MS: Long = 2_000L
        const val STATE_PUBLISH_INTERVAL_MS: Long = 100L
        const val PERSIST_THROTTLE_MS: Long = 10_000L
        const val LINEAR_ACCEL_STALE_STREAM_MS: Long = 10_000L

        /**
         * Pure-JVM hysteresis elevation accumulator: keeps [anchorAltitudeMeters] fixed across
         * sub-deadband barometric (50 Hz) or smoothed GPS (1 Hz) micro-steps until cumulative
         * vertical displacement reaches at least [deadbandMeters] (1.2 m), then credits the full
         * bounded delta (`<= maxStepMeters`) and advances the anchor.
         *
         * Returns `(creditedDeltaMeters, nextAnchorAltitudeMeters)`.
         */
        fun accumulateHysteresisAltitudeDelta(
            anchorAltitudeMeters: Double?,
            currentAltitudeMeters: Double,
            deadbandMeters: Double = ALTITUDE_DELTA_DEADBAND_METERS,
            maxStepMeters: Double = MAX_STEP_ALT_DELTA_METERS
        ): Pair<Double, Double?> {
            if (!currentAltitudeMeters.isFinite()) return 0.0 to anchorAltitudeMeters
            if (anchorAltitudeMeters == null || !anchorAltitudeMeters.isFinite()) {
                return 0.0 to currentAltitudeMeters
            }
            val netDelta = currentAltitudeMeters - anchorAltitudeMeters
            val absDelta = abs(netDelta)
            if (absDelta < deadbandMeters) {
                return 0.0 to anchorAltitudeMeters
            }
            if (absDelta > maxStepMeters) {
                return 0.0 to currentAltitudeMeters
            }
            return netDelta to currentAltitudeMeters
        }

        /**
         * Pure-JVM evaluator classifying `TYPE_LINEAR_ACCELERATION` sensor health into four
         * unambiguous states: [LinearAccelHealthState.HARDWARE_UNAVAILABLE],
         * [LinearAccelHealthState.IDLE_PAUSED], [LinearAccelHealthState.ACCELEROMETER_FALLBACK],
         * and [LinearAccelHealthState.ACTIVE_STREAMING].
         */
        fun evaluateLinearAccelHealth(
            hardwareProbed: Boolean,
            hasLinearAccelHardware: Boolean,
            hasFallbackAccelHardware: Boolean,
            isLinearAccelRegistered: Boolean,
            isFallbackAccelRegistered: Boolean,
            slotMode: TelemetrySlotMode,
            isSessionIdle: Boolean,
            isSyntheticReplayActive: Boolean = false,
            lastLinearAccelSampleMs: Long = 0L,
            lastFallbackAccelSampleMs: Long = 0L,
            nowMs: Long = 0L,
            staleStreamWindowMs: Long = LINEAR_ACCEL_STALE_STREAM_MS
        ): LinearAccelHealthSnapshot {
            val anyRegistered = isLinearAccelRegistered || isFallbackAccelRegistered
            val latestSampleMs = max(lastLinearAccelSampleMs, lastFallbackAccelSampleMs)

            if (hardwareProbed && !hasLinearAccelHardware && !hasFallbackAccelHardware) {
                return LinearAccelHealthSnapshot(
                    state = LinearAccelHealthState.HARDWARE_UNAVAILABLE,
                    reason = "No linear acceleration or accelerometer sensor present",
                    hardwareProbed = true,
                    hasLinearAccelHardware = false,
                    hasFallbackAccelHardware = false,
                    isListenerRegistered = false,
                    lastSampleMs = latestSampleMs
                )
            }

            if (!slotMode.isEnabled) {
                return LinearAccelHealthSnapshot(
                    state = LinearAccelHealthState.IDLE_PAUSED,
                    reason = "Telemetry gauge hidden (${slotMode.shortLabel})",
                    hardwareProbed = hardwareProbed,
                    hasLinearAccelHardware = hasLinearAccelHardware,
                    hasFallbackAccelHardware = hasFallbackAccelHardware,
                    isListenerRegistered = anyRegistered,
                    lastSampleMs = latestSampleMs
                )
            }

            if (isSyntheticReplayActive) {
                return LinearAccelHealthSnapshot(
                    state = LinearAccelHealthState.IDLE_PAUSED,
                    reason = "Paused during synthetic drive replay",
                    hardwareProbed = hardwareProbed,
                    hasLinearAccelHardware = hasLinearAccelHardware,
                    hasFallbackAccelHardware = hasFallbackAccelHardware,
                    isListenerRegistered = anyRegistered,
                    lastSampleMs = latestSampleMs
                )
            }

            if (isSessionIdle) {
                return LinearAccelHealthSnapshot(
                    state = LinearAccelHealthState.IDLE_PAUSED,
                    reason = "Paused while parked/idle",
                    hardwareProbed = hardwareProbed,
                    hasLinearAccelHardware = hasLinearAccelHardware,
                    hasFallbackAccelHardware = hasFallbackAccelHardware,
                    isListenerRegistered = anyRegistered,
                    lastSampleMs = latestSampleMs
                )
            }

            if (!anyRegistered) {
                return LinearAccelHealthSnapshot(
                    state = LinearAccelHealthState.IDLE_PAUSED,
                    reason = if (!hardwareProbed) {
                        "Standby until driving session starts"
                    } else {
                        "Sensor listener paused while inactive"
                    },
                    hardwareProbed = hardwareProbed,
                    hasLinearAccelHardware = hasLinearAccelHardware,
                    hasFallbackAccelHardware = hasFallbackAccelHardware,
                    isListenerRegistered = false,
                    lastSampleMs = latestSampleMs
                )
            }

            if (hasLinearAccelHardware && isLinearAccelRegistered) {
                val isStale = lastLinearAccelSampleMs > 0L &&
                    nowMs > 0L &&
                    (nowMs - lastLinearAccelSampleMs) > staleStreamWindowMs
                return if (isStale) {
                    LinearAccelHealthSnapshot(
                        state = LinearAccelHealthState.IDLE_PAUSED,
                        reason = "TYPE_LINEAR_ACCELERATION idle between frames",
                        hardwareProbed = hardwareProbed,
                        hasLinearAccelHardware = true,
                        hasFallbackAccelHardware = hasFallbackAccelHardware,
                        isListenerRegistered = true,
                        lastSampleMs = lastLinearAccelSampleMs
                    )
                } else {
                    LinearAccelHealthSnapshot(
                        state = LinearAccelHealthState.ACTIVE_STREAMING,
                        reason = if (lastLinearAccelSampleMs > 0L) {
                            "TYPE_LINEAR_ACCELERATION streaming"
                        } else {
                            "TYPE_LINEAR_ACCELERATION active"
                        },
                        hardwareProbed = hardwareProbed,
                        hasLinearAccelHardware = true,
                        hasFallbackAccelHardware = hasFallbackAccelHardware,
                        isListenerRegistered = true,
                        lastSampleMs = lastLinearAccelSampleMs
                    )
                }
            }

            if (!hasLinearAccelHardware && hasFallbackAccelHardware && isFallbackAccelRegistered) {
                return LinearAccelHealthSnapshot(
                    state = LinearAccelHealthState.ACCELEROMETER_FALLBACK,
                    reason = "Streaming via TYPE_ACCELEROMETER gravity-separated fallback",
                    hardwareProbed = hardwareProbed,
                    hasLinearAccelHardware = false,
                    hasFallbackAccelHardware = true,
                    isListenerRegistered = true,
                    lastSampleMs = lastFallbackAccelSampleMs
                )
            }

            return LinearAccelHealthSnapshot(
                state = LinearAccelHealthState.IDLE_PAUSED,
                reason = "Sensor standby",
                hardwareProbed = hardwareProbed,
                hasLinearAccelHardware = hasLinearAccelHardware,
                hasFallbackAccelHardware = hasFallbackAccelHardware,
                isListenerRegistered = anyRegistered,
                lastSampleMs = latestSampleMs
            )
        }

        private fun bucketHasAnyData(bucket: TelemetryGaugeBucket): Boolean =
            !bucket.isEmpty() ||
                bucket.peakAccelG > 0.0 ||
                bucket.peakBrakeG > 0.0 ||
                bucket.peakLeftG > 0.0 ||
                bucket.peakRightG > 0.0 ||
                bucket.peakLateralG > 0.0 ||
                bucket.peakCombinedG > 0.0 ||
                bucket.totalClimbMeters > 0.0 ||
                bucket.totalDescentMeters > 0.0

        private fun cleanNonNegative(value: Double): Double =
            value.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0

        /**
         * Merges DataStore-persisted bucket with sidecar `trip_peaks_meta.json` so restarts never
         * flatten exact 4-way peak holds (`peakAccelG`, `peakBrakeG`, `peakLeftG`, `peakRightG`)
         * or accumulated `totalClimbMeters` / `totalDescentMeters`, while strictly honoring trip
         * rollovers and explicit resets (`tripStartMs` strictly newer than DataStore `lastUpdatedMs`).
         */
        fun mergePersistedBucketWithMetadata(
            dataStoreBucket: TelemetryGaugeBucket,
            sidecarMeta: TelemetryTripPeakMetadata
        ): TelemetryGaugeBucket {
            val dsHasData = bucketHasAnyData(dataStoreBucket)
            if (sidecarMeta.tripStartMs > 0L &&
                dataStoreBucket.lastUpdatedMs in 1L until sidecarMeta.tripStartMs
            ) {
                return if (sidecarMeta.hasData) sidecarMeta.toBucket() else TelemetryGaugeBucket()
            }
            if (!dsHasData && !sidecarMeta.hasData) return dataStoreBucket
            if (!dsHasData && sidecarMeta.hasData) {
                return sidecarMeta.toBucket()
            }
            if (!sidecarMeta.hasData) {
                return dataStoreBucket
            }

            val mergedLeft = max(cleanNonNegative(dataStoreBucket.peakLeftG), cleanNonNegative(sidecarMeta.peakLeftG))
            val mergedRight = max(cleanNonNegative(dataStoreBucket.peakRightG), cleanNonNegative(sidecarMeta.peakRightG))
            val mergedLateral = max(
                max(cleanNonNegative(dataStoreBucket.peakLateralG), cleanNonNegative(sidecarMeta.peakLateralG)),
                max(mergedLeft, mergedRight)
            )
            return dataStoreBucket.copy(
                peakCombinedG = max(cleanNonNegative(dataStoreBucket.peakCombinedG), cleanNonNegative(sidecarMeta.peakCombinedG)),
                peakLateralG = mergedLateral,
                peakLeftG = mergedLeft,
                peakRightG = mergedRight,
                peakAccelG = max(cleanNonNegative(dataStoreBucket.peakAccelG), cleanNonNegative(sidecarMeta.peakAccelG)),
                peakBrakeG = max(cleanNonNegative(dataStoreBucket.peakBrakeG), cleanNonNegative(sidecarMeta.peakBrakeG)),
                startAltitudeMeters = dataStoreBucket.startAltitudeMeters ?: sidecarMeta.startAltitudeMeters,
                latestAltitudeMeters = if (sidecarMeta.lastUpdatedMs > dataStoreBucket.lastUpdatedMs) {
                    sidecarMeta.latestAltitudeMeters ?: dataStoreBucket.latestAltitudeMeters
                } else {
                    dataStoreBucket.latestAltitudeMeters ?: sidecarMeta.latestAltitudeMeters
                },
                minAltitudeMeters = listOfNotNull(dataStoreBucket.minAltitudeMeters, sidecarMeta.minAltitudeMeters).minOrNull(),
                maxAltitudeMeters = listOfNotNull(dataStoreBucket.maxAltitudeMeters, sidecarMeta.maxAltitudeMeters).maxOrNull(),
                totalClimbMeters = max(cleanNonNegative(dataStoreBucket.totalClimbMeters), cleanNonNegative(sidecarMeta.totalClimbMeters)),
                totalDescentMeters = max(cleanNonNegative(dataStoreBucket.totalDescentMeters), cleanNonNegative(sidecarMeta.totalDescentMeters)),
                gSampleCount = max(dataStoreBucket.gSampleCount, sidecarMeta.gSampleCount),
                altSampleCount = max(dataStoreBucket.altSampleCount, sidecarMeta.altSampleCount),
                lastUpdatedMs = max(dataStoreBucket.lastUpdatedMs, sidecarMeta.lastUpdatedMs)
            )
        }
    }
}
