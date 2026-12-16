package com.example.state

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Fixed-capacity primitive circular buffer storing recent G-force `(latG, longG, timestampMs)` samples
 * for zero-allocation 60 fps comet-tail rendering (capacity 256 covers >5.0s at 50 Hz SENSOR_DELAY_GAME).
 */
class TelemetryCometTrailBuffer(val capacity: Int = 256) {
    private val latBuf = FloatArray(capacity)
    private val longBuf = FloatArray(capacity)
    private val timeBuf = LongArray(capacity)
    private var head: Int = 0
    private var count: Int = 0

    @Synchronized
    fun record(latG: Float, longG: Float, timestampMs: Long) {
        latBuf[head] = latG
        longBuf[head] = longG
        timeBuf[head] = timestampMs
        head = (head + 1) % capacity
        if (count < capacity) count++
    }

    @Synchronized
    fun clear() {
        head = 0
        count = 0
    }

    @Synchronized
    fun size(): Int = count

    /**
     * Copies visible trail samples within `[nowMs - windowMs, nowMs]` (oldest -> newest) directly
     * into caller-owned pre-allocated arrays. Performs zero heap allocations per frame.
     */
    @Synchronized
    fun copyVisibleInto(
        outLatG: FloatArray,
        outLongG: FloatArray,
        outAgeFraction: FloatArray,
        nowMs: Long,
        windowMs: Long
    ): Int {
        if (count == 0 || windowMs <= 0L) return 0
        val maxOut = minOf(outLatG.size, outLongG.size, outAgeFraction.size)
        if (maxOut == 0) return 0
        val startIdx = (head - count + capacity) % capacity
        var written = 0
        val invWindow = 1f / windowMs.toFloat()
        for (i in 0 until count) {
            val idx = (startIdx + i) % capacity
            val ageMs = nowMs - timeBuf[idx]
            if (ageMs in 0L..windowMs) {
                if (written >= maxOut) break
                outLatG[written] = latBuf[idx]
                outLongG[written] = longBuf[idx]
                outAgeFraction[written] = (ageMs.toFloat() * invWindow).coerceIn(0f, 1f)
                written++
            }
        }
        return written
    }
}

/**
 * Fixed-capacity primitive elevation profile buffer that automatically compresses horizontally (2:1)
 * as trip duration grows, preserving overall climb/descent shape in O(1) memory with zero
 * per-frame allocations during canvas drawing.
 */
class TelemetryElevationSeriesBuffer(val maxPoints: Int = 96) {
    private val points = FloatArray(maxPoints)
    private var count: Int = 0
    private var stride: Int = 1
    private var pendingSum: Float = 0f
    private var pendingCount: Int = 0

    @Synchronized
    fun append(altitudeMeters: Float) {
        if (!altitudeMeters.isFinite()) return
        if (count == 0) {
            points[0] = altitudeMeters
            count = 1
            return
        }
        pendingSum += altitudeMeters
        pendingCount++
        if (pendingCount < stride) {
            // Keep the live tail tip responsive to the latest sample without adding a new point yet
            points[count - 1] = altitudeMeters
            return
        }
        val averaged = pendingSum / pendingCount.toFloat()
        pendingSum = 0f
        pendingCount = 0

        if (count >= maxPoints) {
            compressTwoToOne()
        }
        points[count] = averaged
        count++
    }

    private fun compressTwoToOne() {
        val half = count / 2
        for (i in 0 until half) {
            val a = points[i * 2]
            val b = points[i * 2 + 1]
            // Preserve local extrema slightly by averaging pairs cleanly
            points[i] = (a + b) * 0.5f
        }
        if (count % 2 == 1 && half < maxPoints) {
            points[half] = points[count - 1]
            count = half + 1
        } else {
            count = half
        }
        stride = (stride * 2).coerceAtMost(64)
    }

    @Synchronized
    fun clear() {
        count = 0
        stride = 1
        pendingSum = 0f
        pendingCount = 0
    }

    @Synchronized
    fun size(): Int = count

    @Synchronized
    fun seedFrom(list: List<Float>) {
        clear()
        if (list.isEmpty()) return
        if (list.size <= maxPoints) {
            for (v in list) {
                if (v.isFinite()) {
                    points[count++] = v
                }
            }
        } else {
            val step = list.size.toFloat() / maxPoints.toFloat()
            for (i in 0 until maxPoints) {
                val idx = (i * step).toInt().coerceIn(0, list.lastIndex)
                val v = list[idx]
                if (v.isFinite()) {
                    points[count++] = v
                }
            }
        }
    }

    @Synchronized
    fun exportSnapshot(maxExportPoints: Int = 64): List<Float> {
        if (count == 0) return emptyList()
        if (count <= maxExportPoints) {
            return List(count) { points[it] }
        }
        val step = (count - 1).toFloat() / (maxExportPoints - 1).toFloat()
        return List(maxExportPoints) { i ->
            val idx = (i * step).toInt().coerceIn(0, count - 1)
            points[idx]
        }
    }

    /**
     * Zero-allocation copy of current elevation series into a renderer-owned [FloatArray].
     */
    @Synchronized
    fun copyInto(outMeters: FloatArray): Int {
        val n = min(count, outMeters.size)
        if (n > 0) {
            System.arraycopy(points, 0, outMeters, 0, n)
        }
        return n
    }
}

/**
 * Shared high-frequency render data hub bridging [com.example.service.TelemetryGaugeTracker]
 * with both Phone and Android Auto hardware-accelerated canvas views.
 *
 * Keeps 50 Hz G-force updates, comet trails, and dynamically scaling elevation curves in
 * pre-allocated primitive buffers so UI frames never allocate heap objects or trigger
 * unnecessary Jetpack Compose recompositions.
 */
object TelemetryRenderDataHub {

    val cometTrail = TelemetryCometTrailBuffer(capacity = 256)
    private val liveElevationSeries = TelemetryElevationSeriesBuffer(maxPoints = 96)
    private val trip1ElevationSeries = TelemetryElevationSeriesBuffer(maxPoints = 96)
    private val trip2ElevationSeries = TelemetryElevationSeriesBuffer(maxPoints = 96)

    @Volatile var liveLatG: Float = 0f
        private set
    @Volatile var liveLongG: Float = 0f
        private set
    @Volatile var liveCombinedG: Float = 0f
        private set
    @Volatile var lastGUpdateMs: Long = 0L
        private set

    fun interface FrameInvalidationListener {
        fun onTelemetryFrameReady()
    }

    private val listeners = CopyOnWriteArrayList<FrameInvalidationListener>()

    fun addFrameListener(listener: FrameInvalidationListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeFrameListener(listener: FrameInvalidationListener) {
        listeners.remove(listener)
    }

    const val NEAR_ZERO_G_DEADBAND: Float = 0.03f
    const val MAX_PLAUSIBLE_VEHICLE_G: Float = 2.5f

    fun sanitizeAxisG(value: Float): Float {
        if (!value.isFinite()) return 0f
        val absV = abs(value)
        // Reject raw un-leveled gravity leaks (e.g. ~9.78 - 9.81 m/s²) and sub-deadband (< 0.03G) idle noise
        if (absV < NEAR_ZERO_G_DEADBAND || absV > MAX_PLAUSIBLE_VEHICLE_G) return 0f
        return value
    }

    fun sanitizeCombinedG(latG: Float, longG: Float, rawCombinedG: Float): Float {
        val cleanLat = sanitizeAxisG(latG)
        val cleanLong = sanitizeAxisG(longG)
        if (cleanLat == 0f && cleanLong == 0f) {
            return if (rawCombinedG.isFinite() && rawCombinedG in NEAR_ZERO_G_DEADBAND..MAX_PLAUSIBLE_VEHICLE_G && latG == 0f && longG == 0f) {
                rawCombinedG
            } else {
                0f
            }
        }
        val computed = kotlin.math.hypot(cleanLat.toDouble(), cleanLong.toDouble()).toFloat()
        val candidate = if (rawCombinedG.isFinite() && rawCombinedG in 0f..MAX_PLAUSIBLE_VEHICLE_G) {
            min(rawCombinedG, computed.coerceAtMost(MAX_PLAUSIBLE_VEHICLE_G))
        } else {
            computed
        }
        return if (candidate < NEAR_ZERO_G_DEADBAND || candidate > MAX_PLAUSIBLE_VEHICLE_G) 0f else candidate
    }

    fun formatClampedGForceText(
        latG: Double,
        longG: Double,
        combinedG: Double
    ): String {
        val cleanG = sanitizeCombinedG(
            latG = latG.toFloat(),
            longG = longG.toFloat(),
            rawCombinedG = combinedG.toFloat()
        )
        return String.format(java.util.Locale.US, "%.2fG", cleanG)
    }

    fun recordGForceSample(latG: Float, longG: Float, combinedG: Float, timestampMs: Long) {
        val cleanLat = sanitizeAxisG(latG)
        val cleanLong = sanitizeAxisG(longG)
        val cleanCombined = if (cleanLat == 0f && cleanLong == 0f) {
            0f
        } else {
            sanitizeCombinedG(cleanLat, cleanLong, combinedG)
        }
        liveLatG = cleanLat
        liveLongG = cleanLong
        liveCombinedG = cleanCombined
        lastGUpdateMs = timestampMs
        cometTrail.record(cleanLat, cleanLong, timestampMs)
        notifyListeners()
    }

    fun clearLiveGForceMotion() {
        liveLatG = 0f
        liveLongG = 0f
        liveCombinedG = 0f
        lastGUpdateMs = 0L
        cometTrail.clear()
        notifyListeners()
    }

    fun elevationBufferFor(mode: TelemetryTripMode): TelemetryElevationSeriesBuffer = when (mode) {
        TelemetryTripMode.LIVE -> liveElevationSeries
        TelemetryTripMode.TRIP_1 -> trip1ElevationSeries
        TelemetryTripMode.TRIP_2 -> trip2ElevationSeries
    }

    fun recordAltitudeAcrossBuckets(altitudeMeters: Float) {
        liveElevationSeries.append(altitudeMeters)
        trip1ElevationSeries.append(altitudeMeters)
        trip2ElevationSeries.append(altitudeMeters)
        notifyListeners()
    }

    /**
     * Appends live altitude strictly to the Live (`L`) and active current-trip (`1`) elevation
     * buffers while preserving the prior completed trip (`2`) elevation curve intact.
     */
    fun recordAltitudeForActiveTrip(altitudeMeters: Float) {
        liveElevationSeries.append(altitudeMeters)
        trip1ElevationSeries.append(altitudeMeters)
        notifyListeners()
    }

    /**
     * Rolls the completed Trip 1 elevation curve into Trip 2 and clears Trip 1 for a new drive.
     */
    fun rolloverTrip1ElevationToTrip2() {
        val snapshot = trip1ElevationSeries.exportSnapshot(maxExportPoints = 96)
        trip2ElevationSeries.clear()
        if (snapshot.isNotEmpty()) {
            trip2ElevationSeries.seedFrom(snapshot)
        }
        trip1ElevationSeries.clear()
        notifyListeners()
    }

    fun seedPersistedElevationProfiles(
        trip1Profile: List<Float>,
        trip2Profile: List<Float>
    ) {
        if (trip1ElevationSeries.size() == 0 && trip1Profile.isNotEmpty()) {
            trip1ElevationSeries.seedFrom(trip1Profile)
        }
        if (trip2ElevationSeries.size() == 0 && trip2Profile.isNotEmpty()) {
            trip2ElevationSeries.seedFrom(trip2Profile)
        }
        notifyListeners()
    }

    fun clearElevationBucket(mode: TelemetryTripMode) {
        elevationBufferFor(mode).clear()
        notifyListeners()
    }

    fun notifyListeners() {
        for (listener in listeners) {
            listener.onTelemetryFrameReady()
        }
    }

    /**
     * Resolves the circular G-force dial outer ring max (`1.0G` default, auto-expanding to `1.5G`
     * whenever live or active-bucket peak G exceeds `1.0G`).
     */
    fun resolveAutoScaleMaxG(
        liveCombinedG: Float,
        bucket: TelemetryGaugeBucket
    ): Float {
        fun cleanPeak(v: Double): Double =
            if (v.isFinite() && v in NEAR_ZERO_G_DEADBAND.toDouble()..MAX_PLAUSIBLE_VEHICLE_G.toDouble()) v else 0.0
        val cleanLive = sanitizeAxisG(liveCombinedG).toDouble()
        val peak = max(
            abs(cleanLive),
            max(
                cleanPeak(bucket.peakCombinedG),
                max(
                    max(cleanPeak(bucket.peakLeftG), cleanPeak(bucket.peakRightG)),
                    max(cleanPeak(bucket.peakAccelG), cleanPeak(bucket.peakBrakeG))
                )
            )
        )
        return if (peak > 1.0) {
            TelemetryGaugeState.G_DIAL_EXPANDED_MAX
        } else {
            TelemetryGaugeState.G_DIAL_BASE_MAX
        }
    }
}
