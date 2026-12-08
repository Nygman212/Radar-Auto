package com.example.overlays

import android.location.Location
import com.example.state.MachEHeadlightMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.tan

/**
 * Pure offline NOAA solar sunrise/sunset calculator and Mach-E headlight state resolver.
 *
 * - **Sunrise / Sunset mode (Default):**
 *   Daytime (headlights OFF, subtle nose DRLs only): `[sunrise + offset, sunset - offset)`.
 *   Nighttime (headlights ON, twin LED cones + glow): outside that window.
 * - **Auto (Android Auto Dark Mode):**
 *   Mirrors `CarContext.isDarkMode()` directly.
 */
object MachEHeadlightController {

    const val MIN_OFFSET_MINUTES: Int = 0
    const val MAX_OFFSET_MINUTES: Int = 100
    const val DEFAULT_OFFSET_MINUTES: Int = 60
    const val SOLAR_REFRESH_INTERVAL_MS: Long = 120_000L // Re-evaluate every 2 minutes
    const val MAX_VALID_GPS_ACCURACY_METERS: Float = 500f

    private const val OFFICIAL_SUNRISE_ZENITH_DEG = 90.833
    private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    /**
     * Represents the computed local solar sunrise/sunset window for a calendar date.
     * For extreme polar latitudes, [isPolarDay] or [isPolarNight] may be set with null timestamps.
     */
    data class SolarWindow(
        val sunrise: ZonedDateTime?,
        val sunset: ZonedDateTime?,
        val isPolarDay: Boolean = false,
        val isPolarNight: Boolean = false,
        val usedGpsCoordinates: Boolean = true
    )

    /**
     * Returns true if ([latitude], [longitude]) is finite, within valid WGS84 bounds,
     * and NOT Null Island `(0.0, 0.0)`.
     */
    fun isValidGpsCoordinates(latitude: Double?, longitude: Double?): Boolean {
        if (latitude == null || longitude == null) return false
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
        if (abs(latitude) < 1e-5 && abs(longitude) < 1e-5) return false
        return true
    }

    /**
     * Returns true if [location] has valid non-Null-Island coordinates and acceptable accuracy
     * (`accuracy < 500m`, when accuracy is reported).
     */
    fun isValidGpsFix(location: Location?): Boolean {
        if (location == null) return false
        if (!isValidGpsCoordinates(location.latitude, location.longitude)) return false
        if (location.hasAccuracy() && (location.accuracy <= 0f || location.accuracy >= MAX_VALID_GPS_ACCURACY_METERS)) {
            return false
        }
        return true
    }

    /**
     * Evaluates whether the blue Mach-E map icon should render with headlights ON (nighttime)
     * or OFF (daytime, subtle nose DRLs only).
     *
     * Rain-activated headlights ("wipers on, lights on"): whenever [isPrecipitating] is `true`,
     * forces `headlightsOn = true` across BOTH [MachEHeadlightMode.SUNRISE_SUNSET] and
     * [MachEHeadlightMode.AUTO_CAR_DARK_MODE], returning to normal solar/dark-mode evaluation
     * once precipitation clears.
     *
     * Cold-boot safety: rejects `(0.0, 0.0)` and coarse fixes (`accuracy >= 500m`), falls back to
     * persisted last valid GPS coordinates if available, and otherwise strictly defaults to
     * `headlightsOn = true` (nighttime mode) to prevent daytime cold-boot flashes.
     */
    fun shouldEnableHeadlights(
        mode: MachEHeadlightMode,
        offsetMinutes: Int,
        location: Location?,
        carIsDarkMode: Boolean,
        now: ZonedDateTime = ZonedDateTime.now(),
        persistedLatitude: Double? = null,
        persistedLongitude: Double? = null,
        isPrecipitating: Boolean = false
    ): Boolean {
        val validLive = if (isValidGpsFix(location)) location else null
        return shouldEnableHeadlights(
            mode = mode,
            offsetMinutes = offsetMinutes,
            latitude = validLive?.latitude,
            longitude = validLive?.longitude,
            carIsDarkMode = carIsDarkMode,
            now = now,
            persistedLatitude = persistedLatitude,
            persistedLongitude = persistedLongitude,
            isPrecipitating = isPrecipitating
        )
    }

    /**
     * Coordinate overload for deterministic unit testing and background evaluation without an
     * Android [Location] instance.
     */
    fun shouldEnableHeadlights(
        mode: MachEHeadlightMode,
        offsetMinutes: Int,
        latitude: Double?,
        longitude: Double?,
        carIsDarkMode: Boolean,
        now: ZonedDateTime = ZonedDateTime.now(),
        persistedLatitude: Double? = null,
        persistedLongitude: Double? = null,
        isPrecipitating: Boolean = false
    ): Boolean {
        if (isPrecipitating) {
            return true
        }
        if (mode == MachEHeadlightMode.AUTO_CAR_DARK_MODE) {
            return carIsDarkMode
        }

        val resolvedCoords: Pair<Double, Double> = when {
            isValidGpsCoordinates(latitude, longitude) -> latitude!! to longitude!!
            isValidGpsCoordinates(persistedLatitude, persistedLongitude) -> persistedLatitude!! to persistedLongitude!!
            else -> return true // Safe cold-boot fallback: stay in nighttime headlights-ON mode
        }

        val clampedOffset = offsetMinutes.coerceIn(MIN_OFFSET_MINUTES, MAX_OFFSET_MINUTES).toLong()
        val window = computeSolarWindow(resolvedCoords.first, resolvedCoords.second, now.toLocalDate(), now.zone)

        if (window.isPolarNight) return true
        if (window.isPolarDay) return false

        val sunrise = window.sunrise ?: return true
        val sunset = window.sunset ?: return true

        val dayStart = sunrise.plusMinutes(clampedOffset)
        val dayEnd = sunset.minusMinutes(clampedOffset)

        // If the offset shrinks the daytime window to zero or negative length (high-latitude winter),
        // stay in nighttime headlight mode continuously.
        if (!dayStart.isBefore(dayEnd)) return true

        val isDaytime = !now.isBefore(dayStart) && now.isBefore(dayEnd)
        return !isDaytime
    }

    /**
     * Computes local sunrise and sunset using the NOAA / Almanac spherical solar algorithm.
     * Accurate to within ~1-2 minutes across mid-latitudes with zero network dependency.
     */
    fun computeSolarWindow(
        latitude: Double,
        longitude: Double,
        date: LocalDate,
        zoneId: ZoneId
    ): SolarWindow {
        val dayOfYear = date.dayOfYear
        val lngHour = longitude / 15.0

        val sunriseResult = computeSolarEventUtcHours(
            dayOfYear = dayOfYear,
            latitude = latitude,
            lngHour = lngHour,
            isSunrise = true
        )
        val sunsetResult = computeSolarEventUtcHours(
            dayOfYear = dayOfYear,
            latitude = latitude,
            lngHour = lngHour,
            isSunrise = false
        )

        if (sunriseResult is SolarEventResult.NeverRises || sunsetResult is SolarEventResult.NeverRises) {
            return SolarWindow(sunrise = null, sunset = null, isPolarNight = true, usedGpsCoordinates = true)
        }
        if (sunriseResult is SolarEventResult.NeverSets || sunsetResult is SolarEventResult.NeverSets) {
            return SolarWindow(sunrise = null, sunset = null, isPolarDay = true, usedGpsCoordinates = true)
        }

        val sunriseUtcHours = (sunriseResult as SolarEventResult.UtcHours).hours
        val sunsetUtcHours = (sunsetResult as SolarEventResult.UtcHours).hours

        val noonZdt = date.atTime(12, 0).atZone(zoneId)
        val tzOffsetHours = noonZdt.offset.totalSeconds / 3600.0

        val sunriseLocalHours = normalizeHours(sunriseUtcHours + tzOffsetHours)
        val sunsetLocalHours = normalizeHours(sunsetUtcHours + tzOffsetHours)

        val startOfDay = date.atStartOfDay(zoneId)
        val sunriseZdt = startOfDay.plusSeconds((sunriseLocalHours * 3600.0).roundToLong())
        var sunsetZdt = startOfDay.plusSeconds((sunsetLocalHours * 3600.0).roundToLong())
        if (!sunsetZdt.isAfter(sunriseZdt)) {
            sunsetZdt = sunsetZdt.plusDays(1)
        }

        return SolarWindow(
            sunrise = sunriseZdt,
            sunset = sunsetZdt,
            isPolarDay = false,
            isPolarNight = false,
            usedGpsCoordinates = true
        )
    }

    /**
     * Formats a concise status summary showing the active Daytime (No Headlights) window
     * for Phone and Android Auto Settings UI.
     */
    fun formatDaytimeWindowSummary(
        latitude: Double?,
        longitude: Double?,
        offsetMinutes: Int,
        now: ZonedDateTime = ZonedDateTime.now(),
        persistedLatitude: Double? = null,
        persistedLongitude: Double? = null
    ): String {
        val clamped = offsetMinutes.coerceIn(MIN_OFFSET_MINUTES, MAX_OFFSET_MINUTES).toLong()
        val (resolvedLat, resolvedLng, sourceTag) = when {
            isValidGpsCoordinates(latitude, longitude) -> Triple(latitude!!, longitude!!, "GPS")
            isValidGpsCoordinates(persistedLatitude, persistedLongitude) ->
                Triple(persistedLatitude!!, persistedLongitude!!, "Saved GPS")
            else -> return "Awaiting GPS fix • Headlights ON (Night fallback)"
        }
        val window = computeSolarWindow(resolvedLat, resolvedLng, now.toLocalDate(), now.zone)

        if (window.isPolarNight) return "Polar night: Headlights stay ON"
        if (window.isPolarDay) return "Polar day: Daytime (No Headlights)"
        val sunrise = window.sunrise ?: return "Headlights ON"
        val sunset = window.sunset ?: return "Headlights ON"
        val dayStart = sunrise.plusMinutes(clamped)
        val dayEnd = sunset.minusMinutes(clamped)
        if (!dayStart.isBefore(dayEnd)) {
            return "Offset exceeds daylight span • Headlights stay ON"
        }
        return "Daytime ($sourceTag): ${dayStart.format(TIME_FORMATTER)} – ${dayEnd.format(TIME_FORMATTER)}"
    }

    private sealed interface SolarEventResult {
        data class UtcHours(val hours: Double) : SolarEventResult
        data object NeverRises : SolarEventResult
        data object NeverSets : SolarEventResult
    }

    /**
     * Standard U.S. Naval Observatory / NOAA Almanac solar event calculation.
     */
    private fun computeSolarEventUtcHours(
        dayOfYear: Int,
        latitude: Double,
        lngHour: Double,
        isSunrise: Boolean
    ): SolarEventResult {
        val t = dayOfYear + ((if (isSunrise) 6.0 else 18.0) - lngHour) / 24.0
        val meanAnomaly = (0.9856 * t) - 3.289

        var sunTrueLng = meanAnomaly +
            (1.916 * sin(Math.toRadians(meanAnomaly))) +
            (0.020 * sin(Math.toRadians(2.0 * meanAnomaly))) +
            282.634
        sunTrueLng = normalizeDegrees(sunTrueLng)

        var rightAscension = Math.toDegrees(
            kotlin.math.atan(0.91764 * tan(Math.toRadians(sunTrueLng)))
        )
        rightAscension = normalizeDegrees(rightAscension)

        val lQuadrant = floor(sunTrueLng / 90.0) * 90.0
        val raQuadrant = floor(rightAscension / 90.0) * 90.0
        rightAscension = (rightAscension + (lQuadrant - raQuadrant)) / 15.0

        val sinDec = 0.39782 * sin(Math.toRadians(sunTrueLng))
        val cosDec = cos(asin(sinDec))

        val latRad = Math.toRadians(latitude)
        val cosH = (cos(Math.toRadians(OFFICIAL_SUNRISE_ZENITH_DEG)) - (sinDec * sin(latRad))) /
            (cosDec * cos(latRad))

        if (cosH > 1.0) return SolarEventResult.NeverRises
        if (cosH < -1.0) return SolarEventResult.NeverSets

        val localHourAngle = if (isSunrise) {
            (360.0 - Math.toDegrees(acos(cosH))) / 15.0
        } else {
            Math.toDegrees(acos(cosH)) / 15.0
        }

        val localMeanTime = localHourAngle + rightAscension - (0.06571 * t) - 6.622
        val utcHours = normalizeHours(localMeanTime - lngHour)
        return SolarEventResult.UtcHours(utcHours)
    }

    private fun normalizeDegrees(deg: Double): Double {
        var d = deg % 360.0
        if (d < 0.0) d += 360.0
        return d
    }

    private fun normalizeHours(hours: Double): Double {
        var h = hours % 24.0
        if (h < 0.0) h += 24.0
        return h
    }
}
