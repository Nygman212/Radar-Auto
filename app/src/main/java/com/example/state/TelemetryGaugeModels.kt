package com.example.state

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Four-state display configuration for the single telemetry gauge slot beside the speedometer.
 */
enum class TelemetrySlotMode(
    val displayName: String,
    val shortLabel: String
) {
    ALTIMETER_ONLY("Altimeter only", "Altimeter"),
    G_FORCE_ONLY("G-force only", "G-Force"),
    BOTH("Both", "Both"),
    NONE("None", "None");

    val isEnabled: Boolean
        get() = this != NONE

    val tracksGForce: Boolean
        get() = this == G_FORCE_ONLY || this == BOTH

    val tracksAltimeter: Boolean
        get() = this == ALTIMETER_ONLY || this == BOTH

    val supportsTapSwap: Boolean
        get() = this == BOTH

    companion object {
        fun fromStorageName(raw: String?): TelemetrySlotMode =
            entries.firstOrNull { it.name == raw } ?: BOTH
    }
}

/**
 * Active gauge face rendered inside the single telemetry slot when [TelemetrySlotMode.BOTH] is selected.
 */
enum class ActiveTelemetryGauge(
    val label: String,
    val shortLabel: String
) {
    G_FORCE("G-Force", "G"),
    ALTIMETER("Altimeter", "ALT");

    fun toggled(): ActiveTelemetryGauge = when (this) {
        G_FORCE -> ALTIMETER
        ALTIMETER -> G_FORCE
    }

    fun resolveForMode(mode: TelemetrySlotMode): ActiveTelemetryGauge? = when (mode) {
        TelemetrySlotMode.NONE -> null
        TelemetrySlotMode.G_FORCE_ONLY -> G_FORCE
        TelemetrySlotMode.ALTIMETER_ONLY -> ALTIMETER
        TelemetrySlotMode.BOTH -> this
    }

    companion object {
        fun fromStorageName(raw: String?): ActiveTelemetryGauge =
            entries.firstOrNull { it.name == raw } ?: G_FORCE
    }
}

/**
 * Shared trip accumulator selector across both G-Force and Altimeter gauges.
 * - `L` (Live): clears automatically 10 seconds after a real trip end (never during traffic stops).
 * - `1` (Trip 1) and `2` (Trip 2): persist across mode switches and app restarts; reset via
 *   press-and-hold in the phone app.
 */
enum class TelemetryTripMode(
    val code: String,
    val label: String
) {
    LIVE("L", "Live"),
    TRIP_1("1", "Trip 1"),
    TRIP_2("2", "Trip 2");

    val supportsHoldReset: Boolean
        get() = this == TRIP_1 || this == TRIP_2

    companion object {
        fun fromStorageName(raw: String?): TelemetryTripMode =
            entries.firstOrNull { it.name == raw } ?: LIVE
    }
}

/**
 * Strict trip-end triggers eligible to start the 10-second `L` (Live) auto-clear countdown.
 * Temporary vehicle stops in traffic (`speed == 0`) are intentionally excluded.
 */
enum class TelemetryTripEndReason(val label: String) {
    ANDROID_AUTO_DISCONNECT("Android Auto disconnected"),
    TRUSTED_VEHICLE_BT_DISCONNECT("Trusted vehicle Bluetooth disconnected"),
    END_TRIP_ACTION("Trip ended"),
    DESTINATION_ARRIVAL("Arrived at destination")
}

/**
 * Accumulated G-Force (4-way directional + combined peak holds) and Altimeter elevation metrics
 * for a single trip bucket (`L`, `1`, or `2`).
 */
data class TelemetryGaugeBucket(
    val peakCombinedG: Double = 0.0,
    val peakLateralG: Double = 0.0,
    val peakLeftG: Double = 0.0,
    val peakRightG: Double = 0.0,
    val peakAccelG: Double = 0.0,
    val peakBrakeG: Double = 0.0,
    val startAltitudeMeters: Double? = null,
    val latestAltitudeMeters: Double? = null,
    val minAltitudeMeters: Double? = null,
    val maxAltitudeMeters: Double? = null,
    val totalClimbMeters: Double = 0.0,
    val totalDescentMeters: Double = 0.0,
    val elevationProfileMeters: List<Float> = emptyList(),
    val gSampleCount: Int = 0,
    val altSampleCount: Int = 0,
    val lastUpdatedMs: Long = 0L
) {
    val hasGForceData: Boolean
        get() = gSampleCount > 0 || peakCombinedG > 0.0

    val hasAltimeterData: Boolean
        get() = altSampleCount > 0 || (minAltitudeMeters != null && maxAltitudeMeters != null)

    val netElevationDeltaMeters: Double
        get() {
            val start = startAltitudeMeters
            val latest = latestAltitudeMeters
            return if (start != null && latest != null && start.isFinite() && latest.isFinite()) {
                latest - start
            } else {
                0.0
            }
        }

    fun isEmpty(): Boolean =
        !hasGForceData && !hasAltimeterData && totalClimbMeters <= 0.0 && totalDescentMeters <= 0.0
}

/**
 * JSON codec for persisting Trip 1 (`1`) and Trip 2 (`2`) buckets in DataStore across restarts.
 */
object TelemetryGaugeBucketCodec {

    fun encode(bucket: TelemetryGaugeBucket): String {
        val obj = JSONObject()
        obj.put("peakCombinedG", bucket.peakCombinedG)
        obj.put("peakLateralG", bucket.peakLateralG)
        obj.put("peakLeftG", bucket.peakLeftG)
        obj.put("peakRightG", bucket.peakRightG)
        obj.put("peakAccelG", bucket.peakAccelG)
        obj.put("peakBrakeG", bucket.peakBrakeG)
        if (bucket.startAltitudeMeters != null && bucket.startAltitudeMeters.isFinite()) {
            obj.put("startAltitudeMeters", bucket.startAltitudeMeters)
        }
        if (bucket.latestAltitudeMeters != null && bucket.latestAltitudeMeters.isFinite()) {
            obj.put("latestAltitudeMeters", bucket.latestAltitudeMeters)
        }
        if (bucket.minAltitudeMeters != null && bucket.minAltitudeMeters.isFinite()) {
            obj.put("minAltitudeMeters", bucket.minAltitudeMeters)
        }
        if (bucket.maxAltitudeMeters != null && bucket.maxAltitudeMeters.isFinite()) {
            obj.put("maxAltitudeMeters", bucket.maxAltitudeMeters)
        }
        obj.put("totalClimbMeters", bucket.totalClimbMeters)
        obj.put("totalDescentMeters", bucket.totalDescentMeters)
        if (bucket.elevationProfileMeters.isNotEmpty()) {
            val arr = JSONArray()
            bucket.elevationProfileMeters.take(64).forEach { v ->
                if (v.isFinite()) {
                    arr.put(((v * 10f).roundToInt()) / 10.0)
                }
            }
            obj.put("elevationProfileMeters", arr)
        }
        obj.put("gSampleCount", bucket.gSampleCount)
        obj.put("altSampleCount", bucket.altSampleCount)
        obj.put("lastUpdatedMs", bucket.lastUpdatedMs)
        return obj.toString()
    }

    fun decode(raw: String?): TelemetryGaugeBucket {
        if (raw.isNullOrBlank()) return TelemetryGaugeBucket()
        return runCatching {
            val obj = JSONObject(raw)
            val peakLat = obj.optDouble("peakLateralG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val peakLeft = obj.optDouble("peakLeftG", peakLat).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val peakRight = obj.optDouble("peakRightG", peakLat).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val profile = buildList {
                val arr = obj.optJSONArray("elevationProfileMeters")
                if (arr != null) {
                    val len = arr.length().coerceAtMost(64)
                    for (i in 0 until len) {
                        val v = arr.optDouble(i, Double.NaN)
                        if (v.isFinite()) add(v.toFloat())
                    }
                }
            }
            TelemetryGaugeBucket(
                peakCombinedG = obj.optDouble("peakCombinedG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                peakLateralG = peakLat,
                peakLeftG = peakLeft,
                peakRightG = peakRight,
                peakAccelG = obj.optDouble("peakAccelG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                peakBrakeG = obj.optDouble("peakBrakeG", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                startAltitudeMeters = if (obj.has("startAltitudeMeters") && !obj.isNull("startAltitudeMeters")) {
                    obj.optDouble("startAltitudeMeters").takeIf { it.isFinite() }
                } else {
                    profile.firstOrNull()?.toDouble()
                },
                latestAltitudeMeters = if (obj.has("latestAltitudeMeters") && !obj.isNull("latestAltitudeMeters")) {
                    obj.optDouble("latestAltitudeMeters").takeIf { it.isFinite() }
                } else {
                    profile.lastOrNull()?.toDouble()
                },
                minAltitudeMeters = if (obj.has("minAltitudeMeters") && !obj.isNull("minAltitudeMeters")) {
                    obj.optDouble("minAltitudeMeters").takeIf { it.isFinite() }
                } else {
                    null
                },
                maxAltitudeMeters = if (obj.has("maxAltitudeMeters") && !obj.isNull("maxAltitudeMeters")) {
                    obj.optDouble("maxAltitudeMeters").takeIf { it.isFinite() }
                } else {
                    null
                },
                totalClimbMeters = obj.optDouble("totalClimbMeters", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                totalDescentMeters = obj.optDouble("totalDescentMeters", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                elevationProfileMeters = profile,
                gSampleCount = obj.optInt("gSampleCount", 0).coerceAtLeast(0),
                altSampleCount = obj.optInt("altSampleCount", 0).coerceAtLeast(0),
                lastUpdatedMs = obj.optLong("lastUpdatedMs", 0L).coerceAtLeast(0L)
            )
        }.getOrDefault(TelemetryGaugeBucket())
    }
}

/**
 * Unified snapshot of the single-slot telemetry gauge system shared between
 * [com.example.service.TelemetryGaugeTracker], Phone Compose UI, and Android Auto HUD.
 */
data class TelemetryGaugeState(
    val slotMode: TelemetrySlotMode = TelemetrySlotMode.BOTH,
    val activeGauge: ActiveTelemetryGauge = ActiveTelemetryGauge.G_FORCE,
    val tripMode: TelemetryTripMode = TelemetryTripMode.LIVE,
    val showOnAndroidAuto: Boolean = true,
    val cometTailSeconds: Float = DEFAULT_COMET_TAIL_SECONDS,
    val calibrationLatOffsetG: Double = 0.0,
    val calibrationLongOffsetG: Double = 0.0,
    val lastCalibratedAtMs: Long = 0L,
    val calibrationFeedback: String? = null,
    val currentLateralG: Double = 0.0,
    val currentLongitudinalG: Double = 0.0,
    val currentCombinedG: Double = 0.0,
    val hasGForceSignal: Boolean = false,
    val currentAltitudeMeters: Double? = null,
    val isAltitudeLocked: Boolean = false,
    val isBarometricAltitude: Boolean = false,
    val hasBarometerHardware: Boolean = false,
    val sensorsActive: Boolean = false,
    val isSessionIdle: Boolean = false,
    val liveBucket: TelemetryGaugeBucket = TelemetryGaugeBucket(),
    val trip1Bucket: TelemetryGaugeBucket = TelemetryGaugeBucket(),
    val trip2Bucket: TelemetryGaugeBucket = TelemetryGaugeBucket(),
    val liveAutoClearDeadlineMs: Long? = null,
    val liveAutoClearReason: TelemetryTripEndReason? = null,
    val lastResetFeedback: String? = null,
    val lastResetFeedbackMs: Long = 0L
) {
    val visibleGauge: ActiveTelemetryGauge?
        get() = activeGauge.resolveForMode(slotMode)

    val activeBucket: TelemetryGaugeBucket
        get() = bucketFor(tripMode)

    val isVisibleOnPhone: Boolean
        get() = slotMode.isEnabled

    val isVisibleOnAndroidAuto: Boolean
        get() = slotMode.isEnabled && showOnAndroidAuto

    fun bucketFor(mode: TelemetryTripMode): TelemetryGaugeBucket = when (mode) {
        TelemetryTripMode.LIVE -> liveBucket
        TelemetryTripMode.TRIP_1 -> trip1Bucket
        TelemetryTripMode.TRIP_2 -> trip2Bucket
    }

    fun formatPrimaryValue(useMetricUnits: Boolean): String = when (visibleGauge) {
        ActiveTelemetryGauge.G_FORCE -> {
            String.format(Locale.US, "%.2fg", currentCombinedG.coerceIn(0.0, 9.99))
        }
        ActiveTelemetryGauge.ALTIMETER -> {
            val altM = currentAltitudeMeters
            if (!isAltitudeLocked || altM == null || !altM.isFinite()) {
                "ALT --"
            } else if (useMetricUnits) {
                String.format(Locale.US, "%,d m", altM.roundToInt())
            } else {
                String.format(Locale.US, "%,d ft", (altM * METERS_TO_FEET).roundToInt())
            }
        }
        null -> "--"
    }

    fun formatSignedNetElevation(useMetricUnits: Boolean): String {
        if (!isAltitudeLocked) return "--"
        val bucket = activeBucket
        val deltaM = bucket.netElevationDeltaMeters
        return if (useMetricUnits) {
            val rounded = deltaM.roundToInt()
            val prefix = if (rounded > 0) "+" else ""
            "$prefix${String.format(Locale.US, "%,d", rounded)} m"
        } else {
            val roundedFt = (deltaM * METERS_TO_FEET).roundToInt()
            val prefix = if (roundedFt > 0) "+" else ""
            "$prefix${String.format(Locale.US, "%,d", roundedFt)} ft"
        }
    }

    fun formatSecondarySummary(useMetricUnits: Boolean): String {
        val bucket = activeBucket
        return when (visibleGauge) {
            ActiveTelemetryGauge.G_FORCE -> {
                String.format(Locale.US, "PK %.2fg", bucket.peakCombinedG.coerceIn(0.0, 9.99))
            }
            ActiveTelemetryGauge.ALTIMETER -> {
                if (!isAltitudeLocked || currentAltitudeMeters == null) {
                    "GPS <15m"
                } else {
                    "NET ${formatSignedNetElevation(useMetricUnits)}"
                }
            }
            null -> ""
        }
    }

    companion object {
        const val METERS_TO_FEET: Double = 3.2808399
        const val LIVE_AUTO_CLEAR_DELAY_MS: Long = 10_000L
        const val DEFAULT_COMET_TAIL_SECONDS: Float = 2.0f
        const val MIN_COMET_TAIL_SECONDS: Float = 0.0f
        const val MAX_COMET_TAIL_SECONDS: Float = 5.0f
        const val G_DIAL_BASE_MAX: Float = 1.0f
        const val G_DIAL_EXPANDED_MAX: Float = 1.5f
        const val ALTIMETER_MIN_SPAN_FEET: Double = 100.0
        const val ALTIMETER_MIN_SPAN_METERS: Double = 30.0
    }
}
