package com.example.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Snapshot of IMU linear-acceleration and gyroscope state used to gate dead reckoning
 * during GPS dropouts (braking/red-light stop detection and overpass turn yaw tracking).
 */
data class ImuMotionSnapshot(
    val hasAccelSignal: Boolean = false,
    val hasGyroSignal: Boolean = false,
    val isMotionConfirmed: Boolean = false,
    val isBrakingOrStopped: Boolean = false,
    val accelVariance: Double = 0.0,
    val estimatedSpeedMps: Double? = null,
    val pendingYawDeltaDeg: Double = 0.0
)

/**
 * Reads Android's linear accelerometer ([Sensor.TYPE_LINEAR_ACCELERATION]) and gyroscope
 * ([Sensor.TYPE_GYROSCOPE]) without requiring runtime permissions to:
 * 1. Detect vehicle stops via braking deceleration or lack of forward motion variance (< 2 mph).
 * 2. Confirm active vehicle movement after the 4-second GPS-loss hold grace window.
 * 3. Integrate `z`-axis gyroscope yaw rate to update predicted heading during turns under overpasses.
 */
class ImuMotionTracker : SensorEventListener {

    private data class AccelSample(
        val timestampMs: Long,
        val magnitudeMps2: Double,
        val longitudinalMps2: Double
    )

    private var sensorManager: SensorManager? = null
    private var linearAccelSensor: Sensor? = null
    private var gyroSensor: Sensor? = null
    private var isRegistered: Boolean = false

    private val accelWindow = ArrayDeque<AccelSample>()
    private var lastAccelMs: Long = 0L
    private var lastGyroMs: Long = 0L
    private var lowVarianceSinceMs: Long? = null
    private var integratedSpeedMps: Double? = null
    private var accumulatedYawDeltaDeg: Double = 0.0
    private var isInDropoutMode: Boolean = false
    private var brakingStoppedLatched: Boolean = false

    @Synchronized
    fun start(context: Context) {
        if (isRegistered) return
        val mgr = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        sensorManager = mgr
        linearAccelSensor = mgr.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        gyroSensor = mgr.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        val registeredAccel = linearAccelSensor?.let {
            runCatching { mgr.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }.getOrDefault(false)
        } ?: false
        val registeredGyro = gyroSensor?.let {
            runCatching { mgr.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }.getOrDefault(false)
        } ?: false
        isRegistered = registeredAccel || registeredGyro
    }

    @Synchronized
    fun isSensorRegistered(): Boolean = isRegistered

    @Synchronized
    fun stop() {
        if (isRegistered) {
            runCatching { sensorManager?.unregisterListener(this) }
            isRegistered = false
        }
        reset()
    }

    @Synchronized
    fun reset() {
        accelWindow.clear()
        lastAccelMs = 0L
        lastGyroMs = 0L
        lowVarianceSinceMs = null
        integratedSpeedMps = null
        accumulatedYawDeltaDeg = 0.0
        isInDropoutMode = false
        brakingStoppedLatched = false
    }

    /**
     * Seeds the IMU speed integrator when a GPS dropout starts so braking deceleration
     * can accurately bring dead-reckoning velocity to 0 (< 2 mph).
     */
    @Synchronized
    fun onDropoutStateChanged(inDropout: Boolean, seedSpeedMps: Double, nowMs: Long = System.currentTimeMillis()) {
        if (inDropout && !isInDropoutMode) {
            isInDropoutMode = true
            integratedSpeedMps = seedSpeedMps.coerceAtLeast(0.0)
            brakingStoppedLatched = seedSpeedMps < STOP_SPEED_MPS
            // Preserve yaw accumulated since the last healthy GNSS fix so turns begun
            // during the initial 1.5s stale-fix window are not lost.
        } else if (!inDropout) {
            isInDropoutMode = false
            integratedSpeedMps = null
            brakingStoppedLatched = false
            accumulatedYawDeltaDeg = 0.0
        } else if (inDropout && integratedSpeedMps == null) {
            integratedSpeedMps = seedSpeedMps.coerceAtLeast(0.0)
            if (seedSpeedMps < STOP_SPEED_MPS) {
                brakingStoppedLatched = true
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        event ?: return
        val nowMs = System.currentTimeMillis()
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (event.values.size >= 3) {
                    onLinearAccelerationSample(
                        ax = event.values[0].toDouble(),
                        ay = event.values[1].toDouble(),
                        az = event.values[2].toDouble(),
                        nowMs = nowMs
                    )
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (event.values.size >= 3) {
                    onGyroscopeSample(
                        wxRadPerSec = event.values[0].toDouble(),
                        wyRadPerSec = event.values[1].toDouble(),
                        wzRadPerSec = event.values[2].toDouble(),
                        nowMs = nowMs
                    )
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /**
     * Processes a linear acceleration sample (m/s², gravity removed).
     * Negative `ay` or `az` strong deceleration pulses during a dropout reduce the estimated
     * speed; sustained low motion variance flags a stationary vehicle (< 2 mph).
     */
    @Synchronized
    fun onLinearAccelerationSample(
        ax: Double,
        ay: Double,
        az: Double,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!ax.isFinite() || !ay.isFinite() || !az.isFinite()) return

        val dtSec = if (lastAccelMs > 0L) {
            ((nowMs - lastAccelMs).coerceIn(0L, MAX_SAMPLE_DT_MS)) / 1000.0
        } else {
            0.0
        }
        lastAccelMs = nowMs

        val mag = sqrt(ax * ax + ay * ay + az * az)
        // Phone mounted in car (portrait or landscape): longitudinal axis is typically Y or Z
        val longitudinal = if (abs(ay) >= abs(az)) ay else az

        accelWindow.addLast(AccelSample(nowMs, mag, longitudinal))
        val cutoff = nowMs - ACCEL_WINDOW_MS
        while (accelWindow.isNotEmpty() && accelWindow.first().timestampMs < cutoff) {
            accelWindow.removeFirst()
        }

        val variance = computeMagnitudeVariance()
        val meanMag = computeMeanMagnitude()
        val looksStill = variance < STATIONARY_VARIANCE_THRESHOLD && meanMag < STATIONARY_MEAN_MAG_THRESHOLD
        if (looksStill) {
            if (lowVarianceSinceMs == null) {
                lowVarianceSinceMs = nowMs
            }
        } else {
            lowVarianceSinceMs = null
        }

        // Integrate strong braking deceleration / re-acceleration while in GPS dropout
        if (isInDropoutMode && dtSec > 0.0) {
            val currentEst = integratedSpeedMps ?: 0.0
            when {
                longitudinal <= -BRAKING_DECEL_THRESHOLD_MPS2 -> {
                    val nextSpeed = (currentEst + longitudinal * dtSec).coerceAtLeast(0.0)
                    integratedSpeedMps = nextSpeed
                    if (nextSpeed < STOP_SPEED_MPS) {
                        brakingStoppedLatched = true
                        integratedSpeedMps = 0.0
                    }
                }
                brakingStoppedLatched && longitudinal >= LAUNCH_ACCEL_THRESHOLD_MPS2 -> {
                    val nextSpeed = (currentEst + longitudinal * dtSec).coerceAtLeast(0.0)
                    integratedSpeedMps = nextSpeed
                    if (nextSpeed >= STOP_SPEED_MPS) {
                        brakingStoppedLatched = false
                    }
                }
                looksStill && isSustainedStationary(nowMs) -> {
                    brakingStoppedLatched = true
                    integratedSpeedMps = 0.0
                }
            }
        }
    }

    /**
     * Processes a gyroscope sample (rad/s). Integrates `z`-axis yaw rate into compass heading
     * delta (degrees) with noise deadband filtering.
     */
    @Synchronized
    fun onGyroscopeSample(
        wxRadPerSec: Double,
        wyRadPerSec: Double,
        wzRadPerSec: Double,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!wxRadPerSec.isFinite() || !wyRadPerSec.isFinite() || !wzRadPerSec.isFinite()) return

        val dtSec = if (lastGyroMs > 0L) {
            ((nowMs - lastGyroMs).coerceIn(0L, MAX_SAMPLE_DT_MS)) / 1000.0
        } else {
            0.0
        }
        lastGyroMs = nowMs

        if (dtSec <= 0.0) return
        if (abs(wzRadPerSec) < GYRO_YAW_DEADBAND_RAD_PER_SEC) return

        // Android right-hand Z-axis positive = counter-clockwise (left turn) = decreasing compass bearing
        val deltaBearingDeg = -Math.toDegrees(wzRadPerSec * dtSec)
        accumulatedYawDeltaDeg += deltaBearingDeg
    }

    /**
     * Builds the current IMU motion snapshot and consumes any accumulated gyroscope yaw delta.
     */
    @Synchronized
    fun sampleAndConsumeYaw(nowMs: Long = System.currentTimeMillis()): ImuMotionSnapshot {
        val cutoff = nowMs - ACCEL_WINDOW_MS
        while (accelWindow.isNotEmpty() && accelWindow.first().timestampMs < cutoff) {
            accelWindow.removeFirst()
        }

        val hasAccel = lastAccelMs > 0L && (nowMs - lastAccelMs) <= SENSOR_STALE_MS
        val hasGyro = lastGyroMs > 0L && (nowMs - lastGyroMs) <= SENSOR_STALE_MS

        val variance = if (hasAccel) computeMagnitudeVariance() else 0.0
        val meanMag = if (hasAccel) computeMeanMagnitude() else 0.0
        val sustainedStationary = hasAccel && isSustainedStationary(nowMs)
        val estSpeed = if (hasAccel) integratedSpeedMps else null
        val speedBelowStop = estSpeed != null && estSpeed < STOP_SPEED_MPS
        val stopped = hasAccel && (brakingStoppedLatched || sustainedStationary || speedBelowStop)
        val activeMotion = hasAccel &&
            !stopped &&
            accelWindow.size >= MIN_SAMPLES_FOR_MOTION_CONFIRM &&
            (variance >= ACTIVE_MOTION_VARIANCE_THRESHOLD || meanMag >= ACTIVE_MOTION_MEAN_MAG_THRESHOLD)

        val yawDelta = if (hasGyro) accumulatedYawDeltaDeg else 0.0
        accumulatedYawDeltaDeg = 0.0

        return ImuMotionSnapshot(
            hasAccelSignal = hasAccel,
            hasGyroSignal = hasGyro,
            isMotionConfirmed = activeMotion,
            isBrakingOrStopped = stopped,
            accelVariance = variance,
            estimatedSpeedMps = if (stopped) 0.0 else estSpeed,
            pendingYawDeltaDeg = yawDelta
        )
    }

    private fun isSustainedStationary(nowMs: Long): Boolean {
        val since = lowVarianceSinceMs ?: return false
        return (nowMs - since) >= STATIONARY_DWELL_MS
    }

    private fun computeMeanMagnitude(): Double {
        if (accelWindow.isEmpty()) return 0.0
        var sum = 0.0
        for (s in accelWindow) sum += s.magnitudeMps2
        return sum / accelWindow.size
    }

    private fun computeMagnitudeVariance(): Double {
        if (accelWindow.size < 2) return 0.0
        val mean = computeMeanMagnitude()
        var sqSum = 0.0
        for (s in accelWindow) {
            val diff = s.magnitudeMps2 - mean
            sqSum += diff * diff
        }
        return sqSum / accelWindow.size
    }

    companion object {
        const val STOP_SPEED_MPS: Double = 0.89408 // 2.0 mph
        const val ACCEL_WINDOW_MS: Long = 1_500L
        const val SENSOR_STALE_MS: Long = 2_500L
        const val STATIONARY_DWELL_MS: Long = 900L
        private const val MAX_SAMPLE_DT_MS: Long = 500L
        private const val MIN_SAMPLES_FOR_MOTION_CONFIRM: Int = 3
        private const val STATIONARY_VARIANCE_THRESHOLD: Double = 0.025
        private const val STATIONARY_MEAN_MAG_THRESHOLD: Double = 0.16
        private const val ACTIVE_MOTION_VARIANCE_THRESHOLD: Double = 0.035
        private const val ACTIVE_MOTION_MEAN_MAG_THRESHOLD: Double = 0.25
        private const val BRAKING_DECEL_THRESHOLD_MPS2: Double = 1.1
        private const val LAUNCH_ACCEL_THRESHOLD_MPS2: Double = 0.8
        private const val GYRO_YAW_DEADBAND_RAD_PER_SEC: Double = 0.03 // ~1.7 deg/s bias filter
    }
}
