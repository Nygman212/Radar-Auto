package com.example.service

import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.UnidenAlert
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Formats live vehicle travel direction ("Now traveling N on I-5") and computes
 * normalized progress toward the upcoming turn maneuver.
 */
object DirectionProgressFormatter {

    private val CARDINALS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    fun cardinalDirectionFromBearing(bearingDeg: Double?): String? {
        val raw = bearingDeg ?: return null
        if (!raw.isFinite()) return null
        val normalized = ((raw % 360.0) + 360.0) % 360.0
        val idx = (((normalized + 22.5) / 45.0).toInt()) % CARDINALS.size
        return CARDINALS[idx]
    }

    fun formatNowTraveling(bearingDeg: Double?, roadName: String?): String {
        val cardinal = cardinalDirectionFromBearing(bearingDeg)
        val cleanedRoad = roadName?.trim()?.takeIf { it.isNotBlank() }
        return when {
            cardinal != null && cleanedRoad != null -> "Now traveling $cardinal on $cleanedRoad"
            cleanedRoad != null -> "Now traveling on $cleanedRoad"
            cardinal != null -> "Now traveling $cardinal"
            else -> "Now traveling"
        }
    }

    fun computeStepProgress(remainingMeters: Int, initialStepMeters: Int): Float {
        if (remainingMeters <= 0) return 1f
        val baseline = maxOf(initialStepMeters, remainingMeters, 150)
        val fraction = 1f - (remainingMeters.toFloat() / baseline.toFloat())
        return fraction.coerceIn(0.05f, 1f)
    }
}

/**
 * Computes speed-based auto-zoom targets with EMA speed smoothing, turn anticipation,
 * jitter suppression, and immediate pause on manual zoom/pan until recenter.
 */
class SpeedAutoZoomController {

    companion object {
        const val MIN_ZOOM: Double = 12.0
        const val MAX_ZOOM: Double = 17.6
        const val STATIONARY_SPEED_THRESHOLD_MPH: Double = 3.0
        const val STATIONARY_DEFAULT_ZOOM: Double = 17.0
        const val SATELLITE_MAX_ZOOM: Double = 17.5
        const val COMPACT_LOW_DPI_ZOOM_OFFSET: Double = -0.6
        const val COMPACT_LOW_SPEED_MAX_MPH: Double = 5.0
        const val COMPACT_LOW_DPI_STATIONARY_ZOOM: Double = 17.5
        const val COMPACT_OFFSET_TAPER_START_MPH: Double = 15.0
        const val COMPACT_OFFSET_TAPER_END_MPH: Double = 30.0
        const val TURN_ANTICIPATION_METERS: Int = 563 // ~0.35 mi
        const val MIN_ZOOM_DELTA: Double = 0.12
        const val MIN_UPDATE_INTERVAL_MS: Long = 900L

        /**
         * Returns the effective zoom offset for [speedMph].
         * Strictly inside the compact/low-DPI branch (`<= 520px` short edge or `<= 160 dpi`),
         * zero offset is applied at 0–15 mph so stopped and neighborhood driving stays tight at
         * street level, then the negative horizon offset (`-0.6`) tapers in linearly across
         * 15–30 mph. Standard / SYNC 4A displays remain completely unchanged.
         */
        fun effectiveZoomOffsetForSpeed(
            speedMph: Double,
            zoomOffset: Double,
            isCompactLowDpi: Boolean
        ): Double {
            if (!isCompactLowDpi) return zoomOffset
            val clampedSpeed = speedMph.coerceIn(0.0, 120.0)
            if (clampedSpeed <= COMPACT_OFFSET_TAPER_START_MPH) return 0.0
            val taper = ((clampedSpeed - COMPACT_OFFSET_TAPER_START_MPH) /
                (COMPACT_OFFSET_TAPER_END_MPH - COMPACT_OFFSET_TAPER_START_MPH))
                .coerceIn(0.0, 1.0)
            return zoomOffset * taper
        }

        /**
         * Piecewise-linear speed-to-zoom curve with stationary cap, Satellite ceiling, and
         * strictly gated compact/low-DPI street-level zoom rules:
         * Standard / SYNC 4A (`isCompactLowDpi == false`, untouched baseline):
         *  < 3 mph (stationary) -> 17.0
         *  3–12 mph             -> 17.0..17.2
         *  30 mph               -> 16.0 (urban street)
         *  50 mph               -> 14.8 (arterial)
         *  70 mph               -> 13.6 (highway)
         *  90+ mph              -> 12.6 (fast interstate horizon)
         *
         * Compact / Low-DPI (`isCompactLowDpi == true`, e.g., 800x480 SYNC 3):
         *  0–5 mph              -> 17.5 street-level minimum (satellite max; zero -0.6 pull-out)
         *  5–15 mph             -> 17.5..17.0 (zero -0.6 offset)
         *  15–30 mph            -> smoothly tapers -0.6 horizon offset into urban/highway curve
         */
        fun targetZoomForSpeed(
            speedMph: Double,
            distanceToNextTurnMeters: Int? = null,
            isSatelliteMode: Boolean = false,
            zoomOffset: Double = 0.0,
            isCompactLowDpi: Boolean = false
        ): Double {
            val clampedSpeed = speedMph.coerceIn(0.0, 120.0)
            val modeCeiling = if (isSatelliteMode) minOf(MAX_ZOOM, SATELLITE_MAX_ZOOM) else MAX_ZOOM

            if (isCompactLowDpi) {
                val isCompactLowSpeed = clampedSpeed <= COMPACT_LOW_SPEED_MAX_MPH
                val baseZoom = when {
                    isCompactLowSpeed -> COMPACT_LOW_DPI_STATIONARY_ZOOM
                    clampedSpeed <= COMPACT_OFFSET_TAPER_START_MPH -> lerp(
                        COMPACT_LOW_DPI_STATIONARY_ZOOM,
                        17.0,
                        (clampedSpeed - COMPACT_LOW_SPEED_MAX_MPH) /
                            (COMPACT_OFFSET_TAPER_START_MPH - COMPACT_LOW_SPEED_MAX_MPH)
                    )
                    clampedSpeed <= 30.0 -> lerp(17.0, 16.0, (clampedSpeed - 15.0) / 15.0)
                    clampedSpeed <= 50.0 -> lerp(16.0, 14.8, (clampedSpeed - 30.0) / 20.0)
                    clampedSpeed <= 70.0 -> lerp(14.8, 13.6, (clampedSpeed - 50.0) / 20.0)
                    clampedSpeed <= 90.0 -> lerp(13.6, 12.6, (clampedSpeed - 70.0) / 20.0)
                    else -> 12.6
                }
                val turnBoost = if (!isCompactLowSpeed && distanceToNextTurnMeters != null && distanceToNextTurnMeters in 1..TURN_ANTICIPATION_METERS) {
                    val closeness = 1.0 - (distanceToNextTurnMeters.toDouble() / TURN_ANTICIPATION_METERS.toDouble())
                    (0.95 * closeness).coerceIn(0.0, 0.95)
                } else {
                    0.0
                }
                val taperedOffset = effectiveZoomOffsetForSpeed(
                    speedMph = clampedSpeed,
                    zoomOffset = zoomOffset,
                    isCompactLowDpi = true
                )
                val rawTarget = baseZoom + turnBoost + taperedOffset
                val compactLowSpeedFloor = if (isCompactLowSpeed) {
                    minOf(COMPACT_LOW_DPI_STATIONARY_ZOOM, modeCeiling)
                } else {
                    MIN_ZOOM
                }
                return rawTarget.coerceIn(compactLowSpeedFloor, modeCeiling)
            }

            val isStationary = clampedSpeed < STATIONARY_SPEED_THRESHOLD_MPH
            val baseZoom = when {
                isStationary -> STATIONARY_DEFAULT_ZOOM
                clampedSpeed <= 12.0 -> lerp(STATIONARY_DEFAULT_ZOOM, 17.2, (clampedSpeed - STATIONARY_SPEED_THRESHOLD_MPH) / (12.0 - STATIONARY_SPEED_THRESHOLD_MPH))
                clampedSpeed <= 30.0 -> lerp(17.2, 16.0, (clampedSpeed - 12.0) / 18.0)
                clampedSpeed <= 50.0 -> lerp(16.0, 14.8, (clampedSpeed - 30.0) / 20.0)
                clampedSpeed <= 70.0 -> lerp(14.8, 13.6, (clampedSpeed - 50.0) / 20.0)
                clampedSpeed <= 90.0 -> lerp(13.6, 12.6, (clampedSpeed - 70.0) / 20.0)
                else -> 12.6
            }
            val turnBoost = if (!isStationary && distanceToNextTurnMeters != null && distanceToNextTurnMeters in 1..TURN_ANTICIPATION_METERS) {
                val closeness = 1.0 - (distanceToNextTurnMeters.toDouble() / TURN_ANTICIPATION_METERS.toDouble())
                (0.95 * closeness).coerceIn(0.0, 0.95)
            } else {
                0.0
            }
            val rawTarget = (baseZoom + turnBoost + zoomOffset)
            val effectiveCeiling = if (isStationary) {
                minOf(modeCeiling, STATIONARY_DEFAULT_ZOOM + zoomOffset.coerceAtMost(0.0))
            } else {
                modeCeiling
            }
            return rawTarget.coerceIn(MIN_ZOOM, effectiveCeiling)
        }

        private fun lerp(start: Double, end: Double, t: Double): Double {
            val f = t.coerceIn(0.0, 1.0)
            return start + (end - start) * f
        }
    }

    private var smoothedSpeedMph: Double? = null
    private var lastAppliedZoom: Double? = null
    private var lastAppliedAtMs: Long = 0L

    var isPausedByUser: Boolean = false
        private set

    fun pauseForManualZoom() {
        isPausedByUser = true
    }

    fun resumeAutoZoom() {
        isPausedByUser = false
        lastAppliedAtMs = 0L
    }

    fun reset() {
        smoothedSpeedMph = null
        lastAppliedZoom = null
        lastAppliedAtMs = 0L
        isPausedByUser = false
    }

    /**
     * Returns the next zoom level to apply, or null if paused, disabled, or within jitter threshold.
     */
    fun computeNextZoom(
        rawSpeedMph: Double,
        enabled: Boolean,
        distanceToNextTurnMeters: Int? = null,
        nowMs: Long = System.currentTimeMillis(),
        force: Boolean = false,
        isSatelliteMode: Boolean = false,
        zoomOffset: Double = 0.0,
        isCompactLowDpi: Boolean = false
    ): Double? {
        if (!enabled) return null
        if (isPausedByUser && !force) return null

        val speed = rawSpeedMph.coerceIn(0.0, 140.0)
        val prevSmoothed = smoothedSpeedMph
        val nextSmoothed = if (prevSmoothed == null || force) {
            speed
        } else {
            prevSmoothed * 0.72 + speed * 0.28
        }
        smoothedSpeedMph = nextSmoothed

        val target = targetZoomForSpeed(
            speedMph = nextSmoothed,
            distanceToNextTurnMeters = distanceToNextTurnMeters,
            isSatelliteMode = isSatelliteMode,
            zoomOffset = zoomOffset,
            isCompactLowDpi = isCompactLowDpi
        )
        val prevZoom = lastAppliedZoom
        if (!force && prevZoom != null) {
            if (abs(target - prevZoom) < MIN_ZOOM_DELTA) return null
            if ((nowMs - lastAppliedAtMs) < MIN_UPDATE_INTERVAL_MS) return null
        }

        lastAppliedZoom = target
        lastAppliedAtMs = nowMs
        return target
    }
}

/**
 * Stabilizes remaining ETA seconds so instantaneous GPS speed spikes or red-light stops
 * never cause erratic ETA swings, and enforces the rule that "0 min" is NEVER shown
 * until the vehicle is within 500 feet (152.4 meters) of the destination.
 */
class EtaStabilizer {

    companion object {
        const val FIVE_HUNDRED_FEET_METERS: Double = 152.4
        const val MIN_SECONDS_OUTSIDE_500_FT: Int = 60

        fun clampRemainingSeconds(remainingSeconds: Int, remainingMeters: Double): Int {
            val nonNegative = remainingSeconds.coerceAtLeast(0)
            return if (remainingMeters > FIVE_HUNDRED_FEET_METERS) {
                nonNegative.coerceAtLeast(MIN_SECONDS_OUTSIDE_500_FT)
            } else {
                nonNegative
            }
        }

        fun formatRemainingMinutes(remainingSeconds: Int, remainingMeters: Int): String {
            val clampedSec = clampRemainingSeconds(remainingSeconds, remainingMeters.toDouble())
            if (remainingMeters <= FIVE_HUNDRED_FEET_METERS) {
                return if (clampedSec < 30) "0 min" else "1 min"
            }
            val mins = ((clampedSec + 30) / 60).coerceAtLeast(1)
            return if (mins >= 60) {
                "${mins / 60}h ${mins % 60}m"
            } else {
                "$mins min"
            }
        }

        /**
         * Formats the estimated local arrival clock time (e.g. `7:15 AM` or `19:15` in 24-hour mode)
         * from the stabilized remaining duration and current epoch time.
         */
        fun formatArrivalClockTime(
            remainingSeconds: Int,
            remainingMeters: Int,
            nowEpochMs: Long = System.currentTimeMillis(),
            is24Hour: Boolean = false,
            zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault()
        ): String {
            val clampedSec = clampRemainingSeconds(remainingSeconds, remainingMeters.toDouble())
            val arrivalInstant = java.time.Instant.ofEpochMilli(nowEpochMs + clampedSec * 1000L)
            val localArrival = arrivalInstant.atZone(zoneId)
            val pattern = if (is24Hour) "HH:mm" else "h:mm a"
            val formatter = java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.US)
            return localArrival.format(formatter)
        }

        /**
         * Formats remaining distance to destination respecting Imperial (miles/feet default)
         * or Metric (km/m) unit settings.
         */
        fun formatRemainingDistance(
            remainingMeters: Int,
            useMetricUnits: Boolean = false
        ): String {
            val meters = remainingMeters.coerceAtLeast(0)
            if (meters == 0) return if (useMetricUnits) "0 m" else "0 ft"
            return if (useMetricUnits) {
                if (meters < 1_000) {
                    val rounded = when {
                        meters < 50 -> 50
                        meters < 200 -> ((meters + 5) / 10) * 10
                        else -> ((meters + 25) / 50) * 50
                    }
                    if (meters < 50) "< 50 m" else "$rounded m"
                } else {
                    val km = meters / 1_000.0
                    if (km >= 100.0) {
                        String.format(java.util.Locale.US, "%.0f km", km)
                    } else {
                        String.format(java.util.Locale.US, "%.1f km", km)
                    }
                }
            } else {
                val feetSwitchMeters = 322 // ~0.20 mi
                if (meters < feetSwitchMeters) {
                    val rawFeet = (meters * 3.2808399).roundToInt()
                    when {
                        rawFeet < 50 -> "< 50 ft"
                        rawFeet < 150 -> "${((rawFeet + 5) / 10) * 10} ft"
                        rawFeet < 500 -> "${((rawFeet + 12) / 25) * 25} ft"
                        else -> "${((rawFeet + 25) / 50) * 50} ft"
                    }
                } else {
                    val miles = meters / 1609.344
                    if (miles >= 100.0) {
                        String.format(java.util.Locale.US, "%.0f mi", miles)
                    } else {
                        String.format(java.util.Locale.US, "%.1f mi", miles)
                    }
                }
            }
        }
    }

    private var lastEstimatedSeconds: Int? = null

    fun reset() {
        lastEstimatedSeconds = null
    }

    /**
     * Stabilizes TomTom's traffic-aware remaining duration (live + historical traffic) without
     * overriding it with instantaneous vehicle speed heuristics. Applies gentle per-tick jitter
     * damping and guarantees >= 60 seconds whenever remainingMeters > 152.4 m (500 ft).
     */
    fun stabilizeTrafficAwareSeconds(
        routedRemainingSeconds: Int,
        remainingMeters: Double,
        forceImmediate: Boolean = false
    ): Int {
        val safeRemaining = remainingMeters.coerceAtLeast(0.0)
        if (safeRemaining <= 25.0) {
            lastEstimatedSeconds = 0
            return 0
        }
        val target = routedRemainingSeconds.coerceAtLeast(0)
        val prevSec = lastEstimatedSeconds
        val smoothedSec = if (!forceImmediate && prevSec != null && prevSec > 0) {
            val maxStep = maxOf(25, (prevSec * 0.15).roundToInt())
            target.coerceIn(prevSec - maxStep, prevSec + maxStep)
        } else {
            target
        }
        val clamped = clampRemainingSeconds(smoothedSec, safeRemaining)
        lastEstimatedSeconds = clamped
        return clamped
    }

    /**
     * Traffic-aware ETA estimator anchored to TomTom's routed live + historical travel time
     * (scaled by remaining route distance when per-segment traffic times are unavailable),
     * avoiding instantaneous speed spike distortion while guaranteeing >= 60 seconds outside 500 ft.
     */
    fun estimateRemainingSeconds(
        remainingMeters: Double,
        totalRouteDistanceMeters: Int,
        totalRouteDurationSeconds: Int,
        @Suppress("UNUSED_PARAMETER") instantaneousSpeedMps: Double?
    ): Int {
        val safeRemaining = remainingMeters.coerceAtLeast(0.0)
        if (safeRemaining <= 25.0) {
            lastEstimatedSeconds = 0
            return 0
        }
        val routeAverageSpeedMps = if (totalRouteDistanceMeters > 0 && totalRouteDurationSeconds > 0) {
            (totalRouteDistanceMeters.toDouble() / totalRouteDurationSeconds.toDouble()).coerceIn(2.0, 42.0)
        } else {
            13.4 // ~30 mph fallback when route metadata is unavailable
        }
        val routedRemainingSec = (safeRemaining / routeAverageSpeedMps).roundToInt()
        return stabilizeTrafficAwareSeconds(
            routedRemainingSeconds = routedRemainingSec,
            remainingMeters = safeRemaining
        )
    }
}

enum class DrivingEnvironmentMode(val displayName: String, val shortCode: String) {
    HIGHWAY("Highway Mode", "HWY"),
    CITY("City Mode", "CITY")
}

data class DrivingEnvironmentProfile(
    val mode: DrivingEnvironmentMode,
    val recommendedLookaheadMiles: Double,
    val recommendedAlertThresholdMiles: Double,
    val recommendedCorridorWidthMeters: Double,
    val recommendedSabrePollSec: Int,
    val reason: String
)

/**
 * Classifies driving environment as HIGHWAY or CITY based primarily on location/road metadata
 * (TomTom Reverse Geocode roadUse tags, highway route shields/street names, posted speed limit),
 * falling back to vehicle speed when road metadata is unavailable, with dwell hysteresis so
 * momentary highway traffic slowdowns do not prematurely switch into City Mode.
 */
class LocationDrivingModeClassifier(
    initialMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY
) {
    companion object {
        const val HIGHWAY_TO_CITY_DWELL_MS: Long = 10_000L
        const val CITY_TO_HIGHWAY_DWELL_MS: Long = 3_000L
        const val SLOW_HIGHWAY_TRAFFIC_MAX_MPH: Double = 15.0

        private val STRICT_HIGHWAY_ROAD_USE_TAGS = setOf(
            "limitedaccess",
            "motorway",
            "freeway",
            "expressway"
        )

        private val HIGHWAY_ROAD_USE_TAGS = setOf(
            "limitedaccess",
            "motorway",
            "highway",
            "freeway",
            "expressway",
            "ramp"
        )

        private val CITY_ROAD_USE_TAGS = setOf(
            "localstreet",
            "neighborhood",
            "minorlocal",
            "residential",
            "terminal"
        )

        private val STRICT_FREEWAY_NAME_REGEX = Regex(
            pattern = """(^|\b)(I-\d+|INTERSTATE|FREEWAY|FWY|EXPRESSWAY|EXPY|TURNPIKE|TPKE|BELTWAY|PARKWAY|PKWY|PARKWA|BRP|THRUWAY|MOTORWAY|TOLLWAY)(\b|$)""",
            option = RegexOption.IGNORE_CASE
        )

        private val NUMBERED_SURFACE_ROUTE_REGEX = Regex(
            pattern = """(^|\b)(US-\d+|SR-\d+|NY-\d+[A-Z]?|NJ-\d+|CT-\d+|RT\s*\d+|ROUTE\s+\d+|HIGHWAY|HWY)(\b|$)""",
            option = RegexOption.IGNORE_CASE
        )

        private val HIGHWAY_NAME_REGEX = Regex(
            pattern = """(^|\b)(I-\d+|US-\d+|SR-\d+|NY-\d+[A-Z]?|NJ-\d+|CT-\d+|RT\s*\d+|ROUTE\s+\d+|INTERSTATE|FREEWAY|FWY|HIGHWAY|HWY|EXPRESSWAY|EXPY|TURNPIKE|TPKE|BELTWAY|PARKWAY|PKWY|PARKWA|BRP|THRUWAY|MOTORWAY|TOLLWAY)(\b|$)""",
            option = RegexOption.IGNORE_CASE
        )

        fun isExplicitHighwayMetadata(
            roadName: String?,
            roadUseTags: List<String>
        ): Boolean {
            val normalizedTags = roadUseTags.map { it.trim().lowercase() }
            if (normalizedTags.any { tag -> STRICT_HIGHWAY_ROAD_USE_TAGS.any { tag.contains(it) } }) {
                return true
            }
            val cleanedName = roadName?.trim().orEmpty()
            return cleanedName.isNotEmpty() && STRICT_FREEWAY_NAME_REGEX.containsMatchIn(cleanedName)
        }

        fun isExplicitCityMetadata(
            roadName: String?,
            roadUseTags: List<String>
        ): Boolean {
            if (isExplicitHighwayMetadata(roadName, roadUseTags)) return false
            val normalizedTags = roadUseTags.map { it.trim().lowercase() }
            return normalizedTags.any { tag -> CITY_ROAD_USE_TAGS.any { tag.contains(it) } }
        }

        fun inferInstantCandidate(
            roadName: String?,
            roadUseTags: List<String>,
            speedLimitMph: Int?,
            speedMph: Double,
            driverMode: DriverMode = RadarAppState.driverMode.value,
            settings: RadarHudSettings = RadarAppState.settings.value
        ): Pair<DrivingEnvironmentMode, String>? {
            val hwyMin = if (driverMode == DriverMode.STANDARD) {
                DriverModeSilo.STANDARD_LOCKED_HIGHWAY_MIN_MPH.toDouble()
            } else {
                DriverModeSilo.effectiveHighwayMinMph(driverMode, settings).toDouble()
            }
            val cityMax = if (driverMode == DriverMode.STANDARD) {
                DriverModeSilo.STANDARD_LOCKED_CITY_MAX_MPH.toDouble()
            } else {
                DriverModeSilo.effectiveCityMaxMph(driverMode, settings).toDouble()
            }

            val normalizedTags = roadUseTags.map { it.trim().lowercase() }
            val cleanedName = roadName?.trim().orEmpty()
            val hasStrictHighwayTag = normalizedTags.any { tag ->
                STRICT_HIGHWAY_ROAD_USE_TAGS.any { tag.contains(it) }
            }
            val hasAnyHighwayTag = normalizedTags.any { tag ->
                HIGHWAY_ROAD_USE_TAGS.any { tag.contains(it) }
            }
            val hasExplicitCityTag = normalizedTags.any { tag ->
                CITY_ROAD_USE_TAGS.any { tag.contains(it) }
            }
            val hasStrictFreewayName = cleanedName.isNotEmpty() &&
                STRICT_FREEWAY_NAME_REGEX.containsMatchIn(cleanedName)
            val hasNumberedSurfaceRouteName = cleanedName.isNotEmpty() &&
                !hasStrictFreewayName &&
                NUMBERED_SURFACE_ROUTE_REGEX.containsMatchIn(cleanedName)
            val isConfirmedControlledHighway = hasStrictHighwayTag ||
                (hasStrictFreewayName && !(hasExplicitCityTag && speedLimitMph != null && speedLimitMph <= 45))

            val isLowPostedSurfaceZone = speedLimitMph != null && speedLimitMph in 1..40
            val isAtOrBelowCityMax = speedMph.isFinite() && speedMph >= 0.0 && speedMph <= cityMax

            // Surface-street downshift guard: if the vehicle is at or below cityMax (e.g. <= 40 mph)
            // in a posted <= 40 mph zone, do NOT let stale ramp/highway tags or numbered surface routes
            // (e.g. NY-100 / Route 9 / US-1) trap the vehicle in HIGHWAY mode.
            // Controlled-access highways/parkways (e.g., BRP, I-95) are exempt unless clearly a <= 35 mph local street.
            if (isLowPostedSurfaceZone && isAtOrBelowCityMax && !isConfirmedControlledHighway) {
                return DrivingEnvironmentMode.CITY to "Posted $speedLimitMph mph city road (${speedMph.roundToInt()} mph)"
            }

            // Speed-adaptive highway gate priority: sustained high speed (>= 55 mph in STANDARD mode
            // or >= enthusiastProfile highway threshold in ENTHUSIAST mode) triggers HIGHWAY evaluation.
            if (speedMph.isFinite() && speedMph >= hwyMin) {
                return DrivingEnvironmentMode.HIGHWAY to "Highway speed (${speedMph.roundToInt()} mph)"
            }

            // Explicit controlled-access highway/parkway metadata (limitedaccess/motorway/freeway/Interstate/Parkway/BRP)
            // holds HIGHWAY even during slow stop-and-go ~5 mph traffic when posted limit is highway-grade (>= 40 mph) or unknown.
            if (isConfirmedControlledHighway && (speedLimitMph == null || speedLimitMph >= 40)) {
                val label = when {
                    hasStrictFreewayName -> "Highway route ($cleanedName)"
                    else -> "Limited-access road"
                }
                return DrivingEnvironmentMode.HIGHWAY to label
            }

            // Generic highway/ramp tags or numbered surface routes (e.g., NY-100, US-1, Route 9) only
            // classify as HIGHWAY when moving above cityMax AND not in a <= 45 mph zone.
            if ((hasAnyHighwayTag || hasNumberedSurfaceRouteName) &&
                speedMph.isFinite() &&
                speedMph > cityMax &&
                (speedLimitMph == null || speedLimitMph >= 50)
            ) {
                val label = if (cleanedName.isNotEmpty()) "Highway route ($cleanedName)" else "Highway road"
                return DrivingEnvironmentMode.HIGHWAY to label
            }

            if (speedLimitMph != null && speedLimitMph >= 55 && speedMph > cityMax) {
                return DrivingEnvironmentMode.HIGHWAY to "Posted $speedLimitMph mph highway"
            }

            // Speed-adaptive city gate when vehicle speed is at or below the city threshold
            // (<= 38 mph in STANDARD, <= cityMaxMph default 40 mph in ENTHUSIAST, including 0 mph stops).
            if (isAtOrBelowCityMax) {
                if (hasExplicitCityTag) {
                    return DrivingEnvironmentMode.CITY to "Local city street"
                }
                if (speedLimitMph != null && speedLimitMph in 1..45) {
                    return DrivingEnvironmentMode.CITY to "Posted $speedLimitMph mph city road"
                }
                return DrivingEnvironmentMode.CITY to "City speed (${speedMph.roundToInt()} mph)"
            }

            // Below 45 mph (not cruising at highway speed), allow explicit local-street tags or <= 45 mph posted limits
            // to indicate City mode. Above 45 mph (inside the 41–54 mph hysteresis deadband), preserve current mode.
            if (speedMph <= 45.0) {
                if (hasExplicitCityTag) {
                    return DrivingEnvironmentMode.CITY to "Local city street"
                }
                if (speedLimitMph != null && speedLimitMph in 1..45) {
                    return DrivingEnvironmentMode.CITY to "Posted $speedLimitMph mph city road"
                }
            }

            return null
        }

        fun profileFor(
            mode: DrivingEnvironmentMode,
            reason: String,
            driverMode: DriverMode = RadarAppState.driverMode.value
        ): DrivingEnvironmentProfile {
            return when (mode) {
                DrivingEnvironmentMode.HIGHWAY -> DrivingEnvironmentProfile(
                    mode = DrivingEnvironmentMode.HIGHWAY,
                    recommendedLookaheadMiles = DriverModeSilo.STANDARD_HIGHWAY_LOOKAHEAD_MILES,
                    recommendedAlertThresholdMiles = DriverModeSilo.STANDARD_HIGHWAY_ALERT_THRESHOLD_MILES,
                    recommendedCorridorWidthMeters = DriverModeSilo.STANDARD_HIGHWAY_CORRIDOR_WIDTH_METERS,
                    recommendedSabrePollSec = DriverModeSilo.STANDARD_HIGHWAY_SABRE_POLL_SEC,
                    reason = reason
                )
                DrivingEnvironmentMode.CITY -> DrivingEnvironmentProfile(
                    mode = DrivingEnvironmentMode.CITY,
                    recommendedLookaheadMiles = DriverModeSilo.STANDARD_CITY_LOOKAHEAD_MILES,
                    recommendedAlertThresholdMiles = DriverModeSilo.STANDARD_CITY_ALERT_THRESHOLD_MILES,
                    recommendedCorridorWidthMeters = if (driverMode == DriverMode.STANDARD) {
                        DriverModeSilo.STANDARD_CITY_CORRIDOR_WIDTH_METERS
                    } else {
                        32.0
                    },
                    recommendedSabrePollSec = DriverModeSilo.STANDARD_CITY_SABRE_POLL_SEC,
                    reason = reason
                )
            }
        }
    }

    var currentMode: DrivingEnvironmentMode = initialMode
        private set

    var lastReason: String = if (initialMode == DrivingEnvironmentMode.HIGHWAY) "Highway road" else "City road"
        private set

    private var pendingMode: DrivingEnvironmentMode? = null
    private var pendingSinceMs: Long = 0L
    private var lastConfirmedHighwayCorridor: Boolean = initialMode == DrivingEnvironmentMode.HIGHWAY

    fun evaluate(
        roadName: String?,
        roadUseTags: List<String>,
        speedLimitMph: Int?,
        speedMph: Double,
        nowMs: Long = System.currentTimeMillis(),
        driverMode: DriverMode = RadarAppState.driverMode.value,
        settings: RadarHudSettings = RadarAppState.settings.value
    ): DrivingEnvironmentProfile {
        val cityMax = if (driverMode == DriverMode.STANDARD) {
            DriverModeSilo.STANDARD_LOCKED_CITY_MAX_MPH.toDouble()
        } else {
            DriverModeSilo.effectiveCityMaxMph(driverMode, settings).toDouble()
        }
        val normalizedTags = roadUseTags.map { it.trim().lowercase() }
        val hasStrictHighwayTag = normalizedTags.any { tag ->
            STRICT_HIGHWAY_ROAD_USE_TAGS.any { tag.contains(it) }
        }
        val hasExplicitCityTag = normalizedTags.any { tag ->
            CITY_ROAD_USE_TAGS.any { tag.contains(it) }
        }
        val isLocalPosted45OrUnderWithoutHighwayTag =
            hasExplicitCityTag && !hasStrictHighwayTag && speedLimitMph != null && speedLimitMph <= 45
        val hasExplicitHighwayMeta = isExplicitHighwayMetadata(roadName, roadUseTags) &&
            !isLocalPosted45OrUnderWithoutHighwayTag
        val hasExplicitCityMeta = isExplicitCityMetadata(roadName, roadUseTags) ||
            isLocalPosted45OrUnderWithoutHighwayTag

        val wasConfirmedHighwayCorridor = lastConfirmedHighwayCorridor
        val blockStaleNameCityToHighwayBounce =
            currentMode == DrivingEnvironmentMode.CITY &&
                !wasConfirmedHighwayCorridor &&
                speedMph.isFinite() &&
                speedMph <= cityMax &&
                speedLimitMph != null &&
                speedLimitMph in 1..45 &&
                !hasStrictHighwayTag

        if (hasExplicitHighwayMeta &&
            !blockStaleNameCityToHighwayBounce &&
            (speedLimitMph == null || speedLimitMph >= 40)
        ) {
            lastConfirmedHighwayCorridor = true
        } else if (hasExplicitCityMeta || (speedLimitMph != null && speedLimitMph in 1..35 && !hasExplicitHighwayMeta)) {
            lastConfirmedHighwayCorridor = false
        }

        val candidatePair = inferInstantCandidate(
            roadName = roadName,
            roadUseTags = roadUseTags,
            speedLimitMph = speedLimitMph,
            speedMph = speedMph,
            driverMode = driverMode,
            settings = settings
        )
        if (candidatePair == null) {
            pendingMode = null
            return profileFor(currentMode, lastReason, driverMode)
        }

        val (candidate, reason) = candidatePair
        if (candidate == currentMode) {
            pendingMode = null
            lastReason = reason
            return profileFor(currentMode, lastReason, driverMode)
        }

        // Prevent City -> Highway bounce after exiting onto a posted <= 45 mph arterial while
        // roadName temporarily holds a stale freeway/parkway name without live strict highway tags.
        if (candidate == DrivingEnvironmentMode.HIGHWAY && blockStaleNameCityToHighwayBounce) {
            pendingMode = null
            lastConfirmedHighwayCorridor = false
            lastReason = "Posted $speedLimitMph mph city road"
            return profileFor(currentMode, lastReason, driverMode)
        }

        // Hold HIGHWAY mode during slow stop-and-go traffic (~0..15 mph, e.g. ~5 mph crawl on BRP /
        // highway corridors) when we were confirmed on a controlled highway corridor and have no
        // explicit city-road or <= 35 mph surface-street exit evidence.
        if (currentMode == DrivingEnvironmentMode.HIGHWAY &&
            candidate == DrivingEnvironmentMode.CITY &&
            lastConfirmedHighwayCorridor &&
            !hasExplicitCityMeta &&
            (speedLimitMph == null || speedLimitMph >= 40) &&
            speedMph.isFinite() &&
            speedMph >= 0.0 &&
            speedMph <= SLOW_HIGHWAY_TRAFFIC_MAX_MPH
        ) {
            pendingMode = null
            return profileFor(currentMode, "Highway slow-traffic hold (${speedMph.roundToInt()} mph)", driverMode)
        }

        val requiredDwellMs = when {
            candidate == DrivingEnvironmentMode.HIGHWAY -> {
                if (hasExplicitHighwayMeta) {
                    0L
                } else {
                    // Speed-triggered highway promotion (>= 55 mph in STANDARD or enthusiast threshold)
                    // requires 3 seconds sustained speed to filter brief throttle spikes.
                    DriverModeSilo.STANDARD_HIGHWAY_SUSTAINED_DWELL_MS
                }
            }
            driverMode == DriverMode.STANDARD &&
                !hasExplicitHighwayMeta &&
                !hasExplicitCityMeta &&
                (speedLimitMph == null || speedLimitMph <= 0) &&
                speedMph <= cityMax -> {
                // Locked STANDARD mode falls back to City corridor parameters when <= 38 mph
                0L
            }
            else -> if ((hasExplicitCityMeta || speedMph <= cityMax) && speedMph < 45.0) 2_500L else HIGHWAY_TO_CITY_DWELL_MS
        }

        if (pendingMode != candidate) {
            pendingMode = candidate
            pendingSinceMs = nowMs
            if (requiredDwellMs > 0L) {
                return profileFor(currentMode, lastReason, driverMode)
            }
        }

        if ((nowMs - pendingSinceMs) >= requiredDwellMs) {
            currentMode = candidate
            if (candidate == DrivingEnvironmentMode.CITY) {
                lastConfirmedHighwayCorridor = false
            }
            lastReason = reason
            pendingMode = null
        }

        return profileFor(currentMode, lastReason, driverMode)
    }

    fun reset(mode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY) {
        currentMode = mode
        lastReason = if (mode == DrivingEnvironmentMode.HIGHWAY) "Highway road" else "City road"
        pendingMode = null
        pendingSinceMs = 0L
        lastConfirmedHighwayCorridor = mode == DrivingEnvironmentMode.HIGHWAY
    }
}

/**
 * Central voice alert gating policy:
 * - Speed threshold suppression (at or below speedLimit + margin%, defaulting to 30 mph if unavailable)
 * - Direction/behind-vehicle filtering for road alerts & hotspots
 * - Rear radar policy: preserves Rear Ka, Laser, MRCD, and POP voice alerts while suppressing rear K/X chatter
 */
object VoiceAlertPolicy {

    const val DEFAULT_UNKNOWN_SPEED_LIMIT_MPH: Int = 30
    const val DEFAULT_MARGIN_PERCENT: Int = 3
    const val MIN_MARGIN_PERCENT: Int = -15
    const val MAX_MARGIN_PERCENT: Int = 25
    const val MAX_MUTE_DURATION_MS: Long = 30_000L

    fun effectiveVoiceThresholdMph(speedLimitMph: Int?, marginPercent: Int): Double {
        val baseLimit = speedLimitMph?.takeIf { it > 0 } ?: DEFAULT_UNKNOWN_SPEED_LIMIT_MPH
        val clampedMargin = marginPercent.coerceIn(MIN_MARGIN_PERCENT, MAX_MARGIN_PERCENT)
        return baseLimit.toDouble() * (1.0 + clampedMargin / 100.0)
    }

    fun shouldSuppressVoiceForSpeed(
        currentSpeedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings
    ): Boolean {
        if (!settings.speedThresholdSuppressionEnabled) return false
        if ((settings.quietBelowSpeedLimit || settings.muteAllAlertsUnderSpeedLimit) &&
            com.example.state.SpeedLimitEvaluator.isOverPostedLimit(currentSpeedMph, speedLimitMph)
        ) {
            return false
        }
        val threshold = effectiveVoiceThresholdMph(speedLimitMph, settings.speedThresholdMarginPercent)
        return currentSpeedMph <= threshold
    }

    /**
     * Strict Speed-Limit Override: returns true whenever speed-limit Quiet Ride awareness is
     * enabled (`Quiet <= Speed Limit`, `Mute All Under Limit`, or `Voice Speed Threshold`) and
     * current vehicle speed exceeds the active limit threshold.
     *
     * When `quietBelowSpeedLimit` or `muteAllAlertsUnderSpeedLimit` is enabled, aligns directly
     * with [com.example.state.SpeedLimitEvaluator.isOverPostedLimit] (matching the speedometer's
     * over-limit threshold, e.g., 31/32 mph in a 30 mph zone) so `MUTED · <= LIMIT` never stays
     * latched once the vehicle exceeds the posted limit.
     */
    fun isOverSpeedLimitThreshold(
        currentSpeedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings
    ): Boolean {
        val speedLimitQuietEnabled = settings.speedThresholdSuppressionEnabled ||
            settings.quietBelowSpeedLimit ||
            settings.muteAllAlertsUnderSpeedLimit
        if (!speedLimitQuietEnabled) return false
        val limit = speedLimitMph?.takeIf { it > 0 } ?: return false
        if (settings.quietBelowSpeedLimit || settings.muteAllAlertsUnderSpeedLimit) {
            return com.example.state.SpeedLimitEvaluator.isOverPostedLimit(currentSpeedMph, limit)
        }
        val threshold = effectiveVoiceThresholdMph(limit, settings.speedThresholdMarginPercent)
        return currentSpeedMph > threshold
    }

    fun formatSpeedSuppressionReason(speedLimitMph: Int?, marginPercent: Int): String {
        val threshold = effectiveVoiceThresholdMph(speedLimitMph, marginPercent)
        val sign = if (marginPercent >= 0) "+$marginPercent%" else "$marginPercent%"
        val limitTag = speedLimitMph?.takeIf { it > 0 }?.let { "$it mph" } ?: "${DEFAULT_UNKNOWN_SPEED_LIMIT_MPH} mph default"
        return "Quiet <= ${threshold.roundToInt()} mph ($limitTag $sign)"
    }

    /**
     * Keeps Rear Uniden R8 Ka, Laser, MRCD, and POP voice alerts active per user preference,
     * while silencing Rear K and X band chatter.
     */
    fun shouldSuppressRearRadarVoice(alert: UnidenAlert): Boolean {
        if (alert.direction != RadarDirection.REAR) return false
        return when (alert.band) {
            RadarBand.KA, RadarBand.LASER, RadarBand.MRCD, RadarBand.GATSO, RadarBand.POP -> false
            RadarBand.K, RadarBand.X, RadarBand.UNKNOWN -> true
        }
    }

    /**
     * Checks whether a target coordinate lies strictly ahead of the vehicle's current heading
     * (within ±maxHalfAngleDeg and at least minForwardMeters away).
     */
    fun isPointAheadOfVehicle(
        carLat: Double,
        carLng: Double,
        bearingDeg: Double,
        targetLat: Double,
        targetLng: Double,
        maxHalfAngleDeg: Double = 75.0,
        minForwardMeters: Double = 20.0
    ): Boolean {
        val distMeters = haversineMeters(carLat, carLng, targetLat, targetLng)
        if (distMeters < minForwardMeters) return false
        val bearingToTarget = initialBearingDegrees(carLat, carLng, targetLat, targetLng)
        val delta = angularDeltaDegrees(bearingDeg, bearingToTarget)
        return delta <= maxHalfAngleDeg
    }

    fun angularDeltaDegrees(a: Double, b: Double): Double {
        var diff = ((b - a) % 360.0 + 360.0) % 360.0
        if (diff > 180.0) diff = 360.0 - diff
        return diff
    }

    fun initialBearingDegrees(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val dLng = Math.toRadians(lng2 - lng1)
        val y = sin(dLng) * cos(rLat2)
        val x = cos(rLat1) * sin(rLat2) - sin(rLat1) * cos(rLat2) * cos(dLng)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLng / 2.0) * sin(dLng / 2.0)
        val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
        return r * c
    }
}

/**
 * Tracks closest approach to road/hotspot alerts and latches them as "passed" once the vehicle
 * moves past them so they never re-trigger voice announcements behind the vehicle.
 */
class PassedAlertTracker {

    private data class AlertApproachState(
        var minDistanceMeters: Double,
        var passedAtMs: Long? = null,
        var lastSeenMs: Long
    )

    private val tracked = LinkedHashMap<String, AlertApproachState>()

    companion object {
        const val PASS_CLOSE_THRESHOLD_METERS: Double = 70.0
        const val PASS_RECEDE_DELTA_METERS: Double = 25.0
        const val RETENTION_MS: Long = 300_000L // 5 minutes
    }

    @Synchronized
    fun updateAndCheckPassed(
        alertId: String,
        distanceMeters: Double,
        isAhead: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        prune(nowMs)
        val existing = tracked[alertId]
        if (existing == null) {
            val state = AlertApproachState(
                minDistanceMeters = distanceMeters,
                passedAtMs = if (!isAhead) nowMs else null,
                lastSeenMs = nowMs
            )
            tracked[alertId] = state
            return state.passedAtMs != null
        }

        existing.lastSeenMs = nowMs
        if (existing.passedAtMs != null) return true

        if (distanceMeters < existing.minDistanceMeters) {
            existing.minDistanceMeters = distanceMeters
        }

        val recededAfterClosePass = existing.minDistanceMeters <= PASS_CLOSE_THRESHOLD_METERS &&
            (distanceMeters - existing.minDistanceMeters) >= PASS_RECEDE_DELTA_METERS

        if (!isAhead || recededAfterClosePass) {
            existing.passedAtMs = nowMs
            return true
        }
        return false
    }

    @Synchronized
    fun isMarkedPassed(alertId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        prune(nowMs)
        return tracked[alertId]?.passedAtMs != null
    }

    @Synchronized
    fun clear() {
        tracked.clear()
    }

    private fun prune(nowMs: Long) {
        val iterator = tracked.entries.iterator()
        while (iterator.hasNext()) {
            if ((nowMs - iterator.next().value.lastSeenMs) > RETENTION_MS) {
                iterator.remove()
            }
        }
    }
}
