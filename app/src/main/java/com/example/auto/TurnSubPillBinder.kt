package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.service.AddressDisplayFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.FormattedRoadDisplay
import com.example.service.RoadRenderToken
import com.example.service.UniversalRoadFormatter
import com.example.state.ActiveNavigationState
import com.example.state.AmbientWeatherSnapshot
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.EvEfficiencyUnit
import com.example.state.EvRangeAlertTier
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.legDistanceMeters
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Shared fixed-distance formatting, concise action badge labels, and Free-Drive telemetry
 * formatters used by [TurnManeuverHudView], [CascadingTurnPreviewEvaluator], and the
 * `NEXT` / `THEN` / Waze hazard sub-pill stack.
 */
internal object TurnSubPillBinder {
    private const val METERS_PER_MILE = 1609.344
    private const val METERS_PER_KM = 1000.0
    private const val METRIC_METERS_SWITCH_THRESHOLD = 300
    private const val FEET_PER_METER = 3.2808399

    fun conciseActionBadgeLabel(direction: ManeuverDirection): String = when (direction) {
        ManeuverDirection.LEFT -> "LEFT"
        ManeuverDirection.RIGHT -> "RIGHT"
        ManeuverDirection.SLIGHT_LEFT -> "SLIGHT L"
        ManeuverDirection.SLIGHT_RIGHT -> "SLIGHT R"
        ManeuverDirection.SHARP_LEFT -> "SHARP L"
        ManeuverDirection.SHARP_RIGHT -> "SHARP R"
        ManeuverDirection.U_TURN -> "U-TURN"
        ManeuverDirection.RAMP_LEFT -> "EXIT L"
        ManeuverDirection.RAMP_RIGHT -> "EXIT R"
        ManeuverDirection.FORK_LEFT -> "KEEP L"
        ManeuverDirection.FORK_RIGHT -> "KEEP R"
        ManeuverDirection.MERGE_LEFT -> "MERGE L"
        ManeuverDirection.MERGE_RIGHT -> "MERGE R"
        ManeuverDirection.MERGE -> "MERGE"
        ManeuverDirection.ROUNDABOUT -> "RNDABOUT"
        ManeuverDirection.ARRIVE -> "ARRIVE"
        ManeuverDirection.DEPART -> "DEPART"
        ManeuverDirection.STRAIGHT -> "STRAIGHT"
    }

    fun normalizeConciseActionLabel(rawLabel: String): String {
        return when (val upper = rawLabel.trim().uppercase(Locale.US)) {
            "TURN LEFT" -> "LEFT"
            "TURN RIGHT" -> "RIGHT"
            "BEAR LEFT", "SLIGHT LEFT" -> "SLIGHT L"
            "BEAR RIGHT", "SLIGHT RIGHT" -> "SLIGHT R"
            "SHARP LEFT" -> "SHARP L"
            "SHARP RIGHT" -> "SHARP R"
            "EXIT LEFT" -> "EXIT L"
            "EXIT RIGHT" -> "EXIT R"
            "KEEP LEFT" -> "KEEP L"
            "KEEP RIGHT" -> "KEEP R"
            "MERGE LEFT" -> "MERGE L"
            "MERGE RIGHT" -> "MERGE R"
            "ROUNDABOUT" -> "RNDABOUT"
            else -> upper
        }
    }

    fun formatCountdownDistance(distanceMeters: Int, useMetricUnits: Boolean = false): String {
        val meters = distanceMeters.coerceAtLeast(0)
        if (useMetricUnits) {
            return if (meters >= METRIC_METERS_SWITCH_THRESHOLD) {
                val km = meters / METERS_PER_KM
                String.format(Locale.US, "%.1f km", km)
            } else {
                when {
                    meters < 12 -> "NOW"
                    meters < 50 -> "${((meters + 2) / 5) * 5} m"
                    meters < 150 -> "${((meters + 5) / 10) * 10} m"
                    else -> "${((meters + 12) / 25) * 25} m"
                }
            }
        }
        val rawFeet = (meters * FEET_PER_METER).roundToInt()
        return if (rawFeet >= 1_000) {
            val miles = meters / METERS_PER_MILE
            String.format(Locale.US, "%.1f mi", miles.coerceAtLeast(0.1))
        } else {
            when {
                rawFeet < 40 -> "NOW"
                rawFeet < 150 -> "${((rawFeet + 5) / 10) * 10} ft"
                rawFeet < 500 -> "${((rawFeet + 12) / 25) * 25} ft"
                else -> "${((rawFeet + 25) / 50) * 50} ft"
            }
        }
    }

    fun formatRemainingTripDistance(remainingMeters: Int, useMetricUnits: Boolean = false): String {
        if (remainingMeters <= 0) return ""
        if (useMetricUnits) {
            return if (remainingMeters < METRIC_METERS_SWITCH_THRESHOLD) {
                formatCountdownDistance(remainingMeters, useMetricUnits = true)
            } else {
                val km = remainingMeters / METERS_PER_KM
                if (km >= 100.0) {
                    String.format(Locale.US, "%.0f km", km)
                } else {
                    String.format(Locale.US, "%.1f km", km)
                }
            }
        }
        val rawFeet = (remainingMeters * FEET_PER_METER).roundToInt()
        return if (rawFeet < 1_000) {
            formatCountdownDistance(remainingMeters, useMetricUnits = false)
        } else {
            val miles = remainingMeters / METERS_PER_MILE
            if (miles >= 100.0) {
                String.format(Locale.US, "%.0f mi", miles)
            } else {
                String.format(Locale.US, "%.1f mi", miles.coerceAtLeast(0.1))
            }
        }
    }

    /**
     * Resolves the unified Free-Drive altitude in meters from the barometer + GPS complementary-filtered
     * `TelemetryGaugeTracker` / `RadarAppState.telemetryGaugeState.value.currentAltitudeMeters` so the
     * top-left Free-Drive `ALT` badge and bottom-right Altimeter match to the exact foot/meter with zero
     * 2–10 ft divergence. Falls back to `freeDriveLocationInfo.altitudeFeet` or raw `Location.altitude`
     * only when `barometerFilteredAltitudeMeters == null` and GPS accuracy is `< 15m`.
     */
    fun resolveUnifiedFreeDriveAltitudeMeters(
        barometerFilteredAltitudeMeters: Double?,
        isBarometerAltitudeLocked: Boolean = barometerFilteredAltitudeMeters != null,
        rawLocationAltitudeMeters: Double? = null,
        freeDriveLocationAltitudeFeet: Int? = null,
        gpsAccuracyMeters: Float? = null
    ): Double? {
        val baroAlt = barometerFilteredAltitudeMeters?.takeIf { it.isFinite() }
        if (baroAlt != null && isBarometerAltitudeLocked) {
            return baroAlt
        }
        val accuracyLocked = gpsAccuracyMeters != null &&
            gpsAccuracyMeters.isFinite() &&
            gpsAccuracyMeters > 0f &&
            gpsAccuracyMeters < TurnManeuverHudView.HDOP_ALTITUDE_GATE_MAX_ACCURACY_METERS
        if (!accuracyLocked) return null
        val fallbackFeetMeters = freeDriveLocationAltitudeFeet?.let { it / FEET_PER_METER }?.takeIf { it.isFinite() }
        val fallbackRawMeters = rawLocationAltitudeMeters?.takeIf { it.isFinite() }
        return fallbackFeetMeters ?: fallbackRawMeters
    }

    fun formatFreeDriveAltitude(
        altitudeMeters: Double?,
        gpsAccuracyMeters: Float?,
        useMetricUnits: Boolean = false,
        isBarometerAltitudeLocked: Boolean = false
    ): String {
        val accuracyLocked = isBarometerAltitudeLocked || (
            gpsAccuracyMeters != null &&
                gpsAccuracyMeters.isFinite() &&
                gpsAccuracyMeters > 0f &&
                gpsAccuracyMeters < TurnManeuverHudView.HDOP_ALTITUDE_GATE_MAX_ACCURACY_METERS
            )
        if (!accuracyLocked || altitudeMeters == null || !altitudeMeters.isFinite()) {
            return "ALT --"
        }
        return if (useMetricUnits) {
            "ALT ${altitudeMeters.roundToInt()} m"
        } else {
            "ALT ${(altitudeMeters * FEET_PER_METER).roundToInt()} ft"
        }
    }

    fun formatFreeDriveAmbientTemp(
        ambientWeather: AmbientWeatherSnapshot?,
        useMetricUnits: Boolean = false
    ): String {
        if (ambientWeather == null || !ambientWeather.temperatureF.isFinite()) return ""
        return if (useMetricUnits) {
            val c = ((ambientWeather.temperatureF - 32.0) * 5.0 / 9.0).roundToInt()
            "${c}°C"
        } else {
            "${ambientWeather.temperatureF.roundToInt()}°F"
        }
    }

    private const val KM_PER_MILE = 1.609344
    const val EV_RED_RANGE_MILES: Double = 20.0
    const val EV_AMBER_RANGE_MILES: Double = 50.0
    const val EV_RED_RANGE_KM: Double = 32.0
    const val EV_AMBER_RANGE_KM: Double = 80.0
    const val EV_TELEMETRY_STALE_WINDOW_MS: Long = 15L * 60L * 1_000L
    val EV_ALERT_RED_COLOR_ARGB: Int = 0xFFEF4444.toInt()        // #EF4444
    val EV_ALERT_AMBER_COLOR_ARGB: Int = 0xFFF59E0B.toInt()     // #F59E0B
    val EV_NORMAL_NIGHT_COLOR_ARGB: Int = 0xFFE2E8F0.toInt()   // #E2E8F0
    val EV_NORMAL_DAY_COLOR_ARGB: Int = 0xFF0F172A.toInt()        // #0F172A

    private fun hasAnyLiveEvEnergySignal(evTelemetry: EvTelemetryState): Boolean =
        (evTelemetry.batteryPercent?.let { it.isFinite() && it >= 0f } == true) ||
            (evTelemetry.currentRangeMiles?.let { it.isFinite() && it >= 0.0 } == true) ||
            (evTelemetry.tripAvgMiPerKwh?.let { it.isFinite() && it > 0.0 } == true) ||
            (evTelemetry.recentWindowMiPerKwh?.let { it.isFinite() && it > 0.0 } == true)

    fun isEvTelemetryFresh(
        evTelemetry: EvTelemetryState?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (evTelemetry == null || !evTelemetry.isElectricSourceActive) return false
        val updatedAt = evTelemetry.updatedAtMs
        if (updatedAt <= 0L) return hasAnyLiveEvEnergySignal(evTelemetry)
        val ageMs = nowMs - updatedAt
        return ageMs <= EV_TELEMETRY_STALE_WINDOW_MS
    }

    /**
     * Returns true only when [evTelemetry] has `isElectricSourceActive == true`, supplies at least
     * one valid live vehicle energy signal (`batteryPercent`, `currentRangeMiles`,
     * `tripAvgMiPerKwh`, or `recentWindowMiPerKwh`), and passes [isEvTelemetryFresh].
     */
    fun hasLiveEvEnergyFeed(
        evTelemetry: EvTelemetryState?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (evTelemetry == null || !evTelemetry.isElectricSourceActive) return false
        if (!hasAnyLiveEvEnergySignal(evTelemetry)) return false
        return isEvTelemetryFresh(evTelemetry, nowMs)
    }

    const val EV_EFFICIENCY_PLACEHOLDER: String = "-.-"

    /**
     * Formats Trip Average and Instant rolling EV efficiency (`Avg: 2.5 • Ins: 2.3`, 1 decimal,
     * no unit suffix) using the active vehicle's [EvEfficiencyUnit] via
     * [EvRangeEstimator.formatEfficiencyOneDecimal].
     *
     * Whenever a live EV energy feed is active ([hasLiveEvEnergyFeed]), always renders both slots
     * using [EV_EFFICIENCY_PLACEHOLDER] (`"-.-"`) for any metric that has not yet registered so
     * Line 3 remains mounted from `0.0 mi` with zero mid-drive layout bounce. Returns `""` when
     * not driving an EV, when no live energy signal is present, or when telemetry is stale.
     */
    fun formatEvEfficiencySummary(
        evTelemetry: EvTelemetryState?,
        useMetricUnits: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        efficiencyUnit: EvEfficiencyUnit = RadarAppState.resolveActiveEvEfficiencyUnit(useMetricUnits)
    ): String {
        if (!hasLiveEvEnergyFeed(evTelemetry, nowMs)) return ""
        val state = evTelemetry ?: return ""
        val resolvedUnit = EvEfficiencyUnit.resolve(efficiencyUnit, useMetricUnits)
        val tripAvgValue = state.tripAvgMiPerKwh
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { raw ->
                EvRangeEstimator.formatEfficiencyOneDecimal(raw, resolvedUnit)
                    .takeUnless { it == "--" }
            }
            ?: EV_EFFICIENCY_PLACEHOLDER
        val recentValue = state.recentWindowMiPerKwh
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { raw ->
                EvRangeEstimator.formatEfficiencyOneDecimal(raw, resolvedUnit)
                    .takeUnless { it == "--" }
            }
            ?: EV_EFFICIENCY_PLACEHOLDER
        return "Avg: $tripAvgValue • Ins: $recentValue"
    }

    /**
     * Returns true whenever a live EV energy feed is active ([hasLiveEvEnergyFeed]) so Line 3
     * (`Avg: -.- • Ins: -.-`) stays mounted from `0.0 mi` with zero mid-drive layout bounce on
     * both Free Drive and Active Nav, while returning `false` on ICE/hybrid vehicles, unpermitted
     * or empty energy feeds, or stale telemetry.
     */
    fun hasActiveEvEfficiencyReadout(
        evTelemetry: EvTelemetryState?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = hasLiveEvEnergyFeed(evTelemetry, nowMs)

    /**
     * Formats the primary Free-Drive EV telemetry row (`⚡ 86% • 208 mi` or `km` in Metric).
     * Trip `Avg:` and `Ins:` efficiency render on a separate stacked row directly below via
     * [formatEvEfficiencySummary].
     * Returns an empty string when not driving an EV (`!isElectricSourceActive`), when telemetry
     * is stale, or when neither live battery % nor range is available.
     */
    fun formatFreeDriveEvTelemetry(
        evTelemetry: EvTelemetryState?,
        useMetricUnits: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        if (!isEvTelemetryFresh(evTelemetry, nowMs)) return ""
        val state = evTelemetry ?: return ""
        val battText = state.batteryPercent
            ?.takeIf { it.isFinite() && it >= 0f }
            ?.roundToInt()
            ?.coerceIn(0, 100)
            ?.let { "$it%" }
        val rangeText = state.currentRangeMiles
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?.let { rangeMiles ->
                if (useMetricUnits) {
                    "${(rangeMiles * KM_PER_MILE).roundToInt().coerceAtLeast(0)} km"
                } else {
                    "${rangeMiles.roundToInt().coerceAtLeast(0)} mi"
                }
            }
        val body = listOfNotNull(battText, rangeText).joinToString(" • ")
        if (body.isEmpty()) return ""
        return "⚡ $body"
    }

    /**
     * Resolves the Free-Drive EV range alert color tier:
     * - RED (`#EF4444`) if remaining range is `< 20 mi` (`< 32 km`),
     * - AMBER (`#F59E0B`) if remaining range is `< 50 mi` (`< 80 km`) or `isLowEnergy == true`
     *   (escalating NORMAL -> AMBER while preserving RED),
     * - NORMAL otherwise.
     */
    fun resolveFreeDriveEvAlertTier(
        evTelemetry: EvTelemetryState?,
        useMetricUnits: Boolean = false,
        isLowEnergy: Boolean = false
    ): EvRangeAlertTier {
        if (evTelemetry == null || !evTelemetry.isElectricSourceActive) return EvRangeAlertTier.NORMAL
        val rangeMiles = evTelemetry.currentRangeMiles?.takeIf { it.isFinite() && it >= 0.0 }
        val rangeTier = when {
            rangeMiles == null -> EvRangeAlertTier.NORMAL
            useMetricUnits -> {
                val rangeKm = rangeMiles * KM_PER_MILE
                when {
                    rangeKm < EV_RED_RANGE_KM -> EvRangeAlertTier.RED
                    rangeKm < EV_AMBER_RANGE_KM -> EvRangeAlertTier.AMBER
                    else -> EvRangeAlertTier.NORMAL
                }
            }
            else -> when {
                rangeMiles < EV_RED_RANGE_MILES -> EvRangeAlertTier.RED
                rangeMiles < EV_AMBER_RANGE_MILES -> EvRangeAlertTier.AMBER
                else -> EvRangeAlertTier.NORMAL
            }
        }
        return when {
            rangeTier == EvRangeAlertTier.RED || evTelemetry.freeDriveAlertTier == EvRangeAlertTier.RED ->
                EvRangeAlertTier.RED
            rangeTier == EvRangeAlertTier.AMBER ||
                isLowEnergy ||
                evTelemetry.freeDriveAlertTier == EvRangeAlertTier.AMBER ->
                EvRangeAlertTier.AMBER
            else -> EvRangeAlertTier.NORMAL
        }
    }

    /**
     * Formats the compact inline Active-Trip estimated arrival EV battery segment (`"⚡ 76%"`, or
     * `"⚡ ~76%"` when estimated from fallback/cached SoC rather than a live battery reading).
     * Stacked `Avg:` and `Ins:` efficiency render separately via [formatEvEfficiencySummary].
     */
    fun formatActiveTripArrivalEvPercent(
        evTelemetry: EvTelemetryState?,
        nowMs: Long = System.currentTimeMillis(),
        useMetricUnits: Boolean = false
    ): String {
        if (!isEvTelemetryFresh(evTelemetry, nowMs)) return ""
        val state = evTelemetry ?: return ""
        val arrivalPct = state.estimatedArrivalPercent?.coerceIn(0, 99) ?: return ""
        val isFallbackSoc = state.batteryPercent == null
        val prefix = if (isFallbackSoc) "~" else ""
        return "⚡ $prefix$arrivalPct%"
    }

    /**
     * Resolves the Active-Trip arrival EV alert tier:
     * - RED (`#EF4444`) if `estimatedArrivalRangeMiles < 20.0`,
     * - AMBER (`#F59E0B`) if `estimatedArrivalRangeMiles < 50.0`,
     * - NORMAL otherwise.
     */
    fun resolveArrivalEvAlertTier(evTelemetry: EvTelemetryState?): EvRangeAlertTier {
        if (evTelemetry == null || !evTelemetry.isElectricSourceActive) return EvRangeAlertTier.NORMAL
        val arrivalRangeMi = evTelemetry.estimatedArrivalRangeMiles?.takeIf { it.isFinite() }
        val rangeTier = when {
            arrivalRangeMi == null -> EvRangeAlertTier.NORMAL
            arrivalRangeMi < EV_RED_RANGE_MILES -> EvRangeAlertTier.RED
            arrivalRangeMi < EV_AMBER_RANGE_MILES -> EvRangeAlertTier.AMBER
            else -> EvRangeAlertTier.NORMAL
        }
        return when {
            rangeTier == EvRangeAlertTier.RED || evTelemetry.arrivalAlertTier == EvRangeAlertTier.RED ->
                EvRangeAlertTier.RED
            rangeTier == EvRangeAlertTier.AMBER || evTelemetry.arrivalAlertTier == EvRangeAlertTier.AMBER ->
                EvRangeAlertTier.AMBER
            else -> EvRangeAlertTier.NORMAL
        }
    }

    fun resolveEvTintColorArgb(
        tier: EvRangeAlertTier,
        isNight: Boolean,
        isBandit: Boolean = false
    ): Int = when (tier) {
        EvRangeAlertTier.RED -> EV_ALERT_RED_COLOR_ARGB
        EvRangeAlertTier.AMBER -> EV_ALERT_AMBER_COLOR_ARGB
        EvRangeAlertTier.NORMAL -> if (isNight || isBandit) {
            EV_NORMAL_NIGHT_COLOR_ARGB
        } else {
            EV_NORMAL_DAY_COLOR_ARGB
        }
    }

    const val FINAL_ARRIVAL_THEN_ECHO_MAX_FEET: Int = 500
    const val DEFAULT_FINAL_ARRIVAL_DESTINATION_LABEL: String = "Destination"

    private val ARRIVAL_LEAD_IN_PREFIX_REGEX = Regex(
        """^(?:you\s+have\s+arrived(?:\s+at|\s+on)?|arriving\s+(?:at|on)|arrive\s+(?:at|on)|destination\s+(?:is\s+)?(?:at|on)|destination:|arrive:)\s*""",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_ARRIVAL_ONLY_REGEX = Regex(
        """^(?:you\s+have\s+arrived|(?:your\s+)?destination(?:\s+(?:is\s+)?on\s+the\s+(?:left|right))?|arrived|arrival)$""",
        RegexOption.IGNORE_CASE
    )
    private val INTERSECTION_CROSS_SPLIT_REGEX = Regex(
        """\s*(?:&|@|\band\b)\s*""",
        RegexOption.IGNORE_CASE
    )

    internal fun cleanArrivalCandidateText(raw: String?): String {
        val withoutDestClause = AddressDisplayFormatter.stripTrailingDestinationClause(raw?.trim().orEmpty())
        val strippedPrefix = ARRIVAL_LEAD_IN_PREFIX_REGEX.replace(withoutDestClause, "").trim()
        val withoutDangling = AddressDisplayFormatter.stripDanglingManeuverPreposition(strippedPrefix)
            .trim()
            .trimEnd('.', ',', ';', ':')
        if (withoutDangling.isEmpty() || GENERIC_ARRIVAL_ONLY_REGEX.matches(withoutDangling)) {
            return ""
        }
        return withoutDangling
    }

    /**
     * Pure-JVM helper returning `true` when an `ARRIVE` sub-pill carries an explicit leading
     * house-number target (e.g., `"18 Vermont Ave"`) that should be preserved when rendering
     * non-echo arrival targets.
     */
    fun shouldPreserveSubPillArrivalHouseNumber(
        maneuverDirection: ManeuverDirection,
        rawTargetText: String?
    ): Boolean {
        if (maneuverDirection != ManeuverDirection.ARRIVE) return false
        val cleaned = cleanArrivalCandidateText(rawTargetText)
        if (cleaned.isEmpty()) return false
        return AddressDisplayFormatter.hasLeadingHouseNumber(cleaned)
    }

    /**
     * Extracts canonical house-number-stripped, shield-normalized street keys (splitting
     * co-signed `•` segments and `&` intersections) for back-to-back arrival street-echo checks.
     * Prefers named common-street keys when present so co-signed labels like
     * `"Tarrytown Rd • NY-119"` and `"Tarrytown Rd"` resolve to the same normalized street key
     * (`"tarrytown rd"`), while distinct cross-streets (`"W 84th St & Madison Ave"`) retain both keys.
     */
    fun extractNormalizedStreetKeysForDedupe(raw: String?): Set<String> {
        val cleaned = cleanArrivalCandidateText(raw)
        if (cleaned.isEmpty() || AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleaned)) {
            return emptySet()
        }
        val formattedPlain = UniversalRoadFormatter.formatRoad(
            raw = cleaned,
            supportsRouteShields = false,
            preserveHouseNumber = false
        ).plainText.ifBlank { cleaned }

        val namedStreetKeys = LinkedHashSet<String>()
        val fallbackRouteKeys = LinkedHashSet<String>()

        for (bulletPart in formattedPlain.split('•', '|')) {
            val partTrimmed = bulletPart.trim()
            if (partTrimmed.isEmpty()) continue
            for (crossPart in INTERSECTION_CROSS_SPLIT_REGEX.split(partTrimmed)) {
                val seg = crossPart.substringBefore(',').trim()
                if (seg.isEmpty() || GENERIC_ARRIVAL_ONLY_REGEX.matches(seg)) continue
                val strippedHouse = AddressDisplayFormatter.stripHouseNumber(seg).ifBlank { seg }
                val key = ActiveNavigationState.roadNameComparisonKey(strippedHouse)
                if (key.isEmpty() || key == "destination") continue
                if (UniversalRoadFormatter.hasNamedStreetSegment(strippedHouse, preserveHouseNumber = false)) {
                    namedStreetKeys.add(key)
                } else {
                    fallbackRouteKeys.add(key)
                }
            }
        }
        return if (namedStreetKeys.isNotEmpty()) namedStreetKeys else fallbackRouteKeys
    }

    /**
     * Pure-JVM comparator returning `true` when [candidate] lies on the exact same normalized
     * street (with zero distinct cross-street) already shown in [precedingStreetLabel], even across
     * house-numbered arrival holds (`"18 Vermont Ave"` vs `"Vermont Ave"`), street-suffix
     * variants (`"Vermont Avenue"` vs `"Vermont Ave"`), or co-signed state routes
     * (`"(885) Tarrytown Rd"` / `"Tarrytown Rd"` vs `"Tarrytown Rd • NY-119"`).
     */
    fun isSameNormalizedStreetForArrival(
        precedingStreetLabel: String?,
        candidate: String?
    ): Boolean {
        val precedingKeys = extractNormalizedStreetKeysForDedupe(precedingStreetLabel)
        if (precedingKeys.isEmpty()) return false
        val candidateKeys = extractNormalizedStreetKeysForDedupe(candidate)
        if (candidateKeys.isEmpty()) return false
        return candidateKeys.all { it in precedingKeys }
    }

    /**
     * Pure-JVM predicate returning `true` when `THEN` is the final arrival step (`<= 500 ft`) on
     * the exact same normalized street already shown in `NEXT`.
     */
    fun isFinalArrivalThenSameStreetEcho(
        nextRoadOrExitText: String?,
        thenRoadName: String?,
        thenInstruction: String? = null,
        thenManeuverDirection: ManeuverDirection,
        thenDistanceMeters: Int,
        isFinalStep: Boolean = true,
        maxArrivalFeet: Int = FINAL_ARRIVAL_THEN_ECHO_MAX_FEET
    ): Boolean {
        if (!isFinalStep || thenManeuverDirection != ManeuverDirection.ARRIVE) return false
        val distanceFeet = (thenDistanceMeters.coerceAtLeast(0) * FEET_PER_METER).roundToInt()
        if (distanceFeet > maxArrivalFeet) return false
        if (isSameNormalizedStreetForArrival(nextRoadOrExitText, thenRoadName)) return true
        val extractedFromInstr = UniversalRoadFormatter.extractForkOrManeuverTargetRoad(thenInstruction)
            .ifBlank { cleanArrivalCandidateText(thenInstruction) }
        if (extractedFromInstr.isNotEmpty() &&
            isSameNormalizedStreetForArrival(nextRoadOrExitText, extractedFromInstr)
        ) {
            return true
        }
        return false
    }

    /**
     * Pure-JVM formatter producing a clean destination arrival label for `THEN` when a `<= 500 ft`
     * final arrival step lands on the exact same normalized street already displayed in `NEXT`:
     * - Surfaces a distinct named POI / Favorite label (e.g., `"Home"`, `"Work"`, `"Whole Foods"`)
     *   when [destinationName] is a non-street title distinct from `NEXT` and `Primary`.
     * - Surfaces a distinct cross-street if an intersection target contains one.
     * - Otherwise returns `"Destination"`, eliminating redundant street-name echoes (`"Vermont Ave"`
     *   under `"Vermont Ave"`, or `"Tarrytown Rd"` under `"Tarrytown Rd • NY-119"`).
     */
    fun resolveFinalArrivalThenLabel(
        nextRoadOrExitText: String?,
        thenRoadName: String?,
        thenInstruction: String? = null,
        destinationName: String? = null,
        primaryRoadOrExitText: String? = null
    ): String {
        val nextKeys = extractNormalizedStreetKeysForDedupe(nextRoadOrExitText)
        val primaryKeys = extractNormalizedStreetKeysForDedupe(primaryRoadOrExitText)
        val forbiddenKeys = nextKeys + primaryKeys

        fun extractDistinctCrossStreet(source: String?): String? {
            val cleaned = cleanArrivalCandidateText(source)
            if (cleaned.isEmpty()) return null
            val parts = INTERSECTION_CROSS_SPLIT_REGEX.split(cleaned)
                .map { it.substringBefore(',').trim() }
                .filter { it.isNotEmpty() }
            if (parts.size < 2) return null
            val distinctPart = parts.firstOrNull { part ->
                val partKeys = extractNormalizedStreetKeysForDedupe(part)
                partKeys.isNotEmpty() && partKeys.none { it in forbiddenKeys }
            } ?: return null
            return UniversalRoadFormatter.formatRoad(
                raw = distinctPart,
                supportsRouteShields = false,
                preserveHouseNumber = false
            ).plainText.ifBlank { distinctPart }
        }

        extractDistinctCrossStreet(thenInstruction)?.let { return it }
        extractDistinctCrossStreet(thenRoadName)?.let { return it }

        val cleanDest = cleanArrivalCandidateText(destinationName)
            .substringBefore(',')
            .trim()
        if (cleanDest.isNotEmpty() &&
            !AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanDest) &&
            !isSameNormalizedStreetForArrival(nextRoadOrExitText, cleanDest) &&
            !isSameNormalizedStreetForArrival(primaryRoadOrExitText, cleanDest)
        ) {
            val destKeys = extractNormalizedStreetKeysForDedupe(cleanDest)
            if (destKeys.none { it in forbiddenKeys }) {
                return UniversalRoadFormatter.rewriteTappanZeeAliases(cleanDest).trim()
                    .ifBlank { DEFAULT_FINAL_ARRIVAL_DESTINATION_LABEL }
            }
        }

        return DEFAULT_FINAL_ARRIVAL_DESTINATION_LABEL
    }
}

/**
 * Mode for the compact secondary turn preview pills (`NEXT` for `activeStepIndex + 1`,
 * `THEN` for `activeStepIndex + 2`) rendered directly beneath the top-left primary turn card.
 */
enum class SecondaryTurnPillMode(
    val badgeLabel: String,
    val borderColorArgb: Int,
    val badgeBackgroundArgb: Int
) {
    /**
     * Immediate subsequent maneuver (`activeStepIndex + 1`) or pre-gate lookahead preview.
     */
    NEXT(
        badgeLabel = "NEXT",
        borderColorArgb = 0xFF38BDF8.toInt(), // #38BDF8
        badgeBackgroundArgb = 0xFF0284C7.toInt()
    ),

    /**
     * Second subsequent maneuver (`activeStepIndex + 2`) or compound-turn cascade preview.
     */
    THEN(
        badgeLabel = "THEN",
        borderColorArgb = 0xFF475569.toInt(), // #475569
        badgeBackgroundArgb = 0xFF334155.toInt()
    )
}

/**
 * Cascading visibility stage for the top-left Android Auto navigation stack.
 */
enum class CascadingTurnHudStage {
    /** Stage 0: Far cruise (> pre-gate lookahead) or no active route. */
    STAGE_0_HIDDEN,

    /** Stage 1: Within pre-gate lookahead window but outside primary gate. */
    STAGE_1_PRE_GATE_NEXT,

    /** Stage 2A: Primary Turn Card active without secondary pill. */
    STAGE_2_PRIMARY_ONLY,

    /** Stage 2B: Primary Turn Card active with secondary `THEN` (or `NEXT` + `THEN`) sub-pills. */
    STAGE_2_PRIMARY_WITH_THEN
}

/**
 * Immutable UI state for a compact secondary turn preview pill (`NEXT` or `THEN`).
 * Strictly decoupled from Waze IPC hazards so only route steps populate `NEXT` and `THEN`.
 */
data class SecondaryTurnPillState(
    val mode: SecondaryTurnPillMode,
    val badgeLabel: String = mode.badgeLabel,
    val maneuverDirection: ManeuverDirection,
    val distanceText: String,
    val distanceMeters: Int,
    val roadOrExitText: String,
    val exitNumber: String? = null,
    val isHighwayContext: Boolean = false
)

/**
 * Deterministic cascading evaluation result for the top-left Android Auto turn stack.
 */
data class CascadingTurnHudDecision(
    val stage: CascadingTurnHudStage,
    val showPrimaryBanner: Boolean,
    val secondaryPill: SecondaryTurnPillState?,
    val isHighwayContext: Boolean,
    val primaryGateMeters: Int,
    val preGateLookaheadMeters: Int,
    val compoundGapMeters: Int,
    val nextPill: SecondaryTurnPillState? = secondaryPill,
    val thenPill: SecondaryTurnPillState? = null
) {
    val showSecondaryPill: Boolean get() = secondaryPill != null || nextPill != null || thenPill != null
    val isAnyBoxVisible: Boolean get() = showPrimaryBanner || showSecondaryPill
}

/**
 * Pure, deterministic evaluator for the top-left Android Auto turn stack.
 */
object CascadingTurnPreviewEvaluator {
    private const val METERS_PER_MILE = 1609.344
    private const val FEET_PER_METER = 3.2808399
    private const val METERS_PER_KM = 1000.0
    private const val METRIC_METERS_SWITCH_THRESHOLD = 300

    fun isHighwayManeuverContext(
        step: NavStepPreview,
        drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY
    ): Boolean {
        if (step.isHighwayRoad) return true
        if (drivingEnvironmentMode == DrivingEnvironmentMode.HIGHWAY) return true
        if (!step.exitNumber.isNullOrBlank()) return true
        return when (step.maneuverDirection) {
            ManeuverDirection.RAMP_LEFT,
            ManeuverDirection.RAMP_RIGHT,
            ManeuverDirection.MERGE,
            ManeuverDirection.MERGE_LEFT,
            ManeuverDirection.MERGE_RIGHT -> true
            else -> false
        }
    }

    fun isHighwayTurnPreviewContext(
        navState: ActiveNavigationState,
        drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY
    ): Boolean {
        if (drivingEnvironmentMode == DrivingEnvironmentMode.HIGHWAY) return true
        val preview = navState.activeStepPreview
        if (preview != null && isHighwayManeuverContext(preview, drivingEnvironmentMode)) return true
        val primary = navState.primaryStep
        if (primary != null) {
            if (primary.isHighwayApproach) return true
            if (!primary.exitNumber.isNullOrBlank()) return true
            when (primary.maneuverDirection) {
                ManeuverDirection.RAMP_LEFT,
                ManeuverDirection.RAMP_RIGHT,
                ManeuverDirection.MERGE,
                ManeuverDirection.MERGE_LEFT,
                ManeuverDirection.MERGE_RIGHT -> return true
                else -> Unit
            }
        }
        return false
    }

    /**
     * Evaluates whether the `NEXT` (`activeStepIndex + 1`) preview should be rendered.
     * - If the active Highway/City Early "NEXT" setting equals [RadarHudSettings.TURN_PREVIEW_ALWAYS],
     *   returns `true` unconditionally.
     * - Otherwise returns `true` only when the vehicle's live distance to `activeStepIndex + 1`
     *   is `<=` the active slider threshold.
     */
    fun shouldShowNextTurnPreview(
        distanceToNextStepMeters: Int,
        isHighwayContext: Boolean,
        driverMode: DriverMode = DriverMode.STANDARD,
        settings: RadarHudSettings = RadarHudSettings()
    ): Boolean {
        val tolerances = DriverModeSilo.resolveEffectiveTurnPreviewTolerances(
            mode = driverMode,
            settings = settings
        )
        val thresholdMiles = if (isHighwayContext) {
            tolerances.highwayPreGateLookaheadMiles
        } else {
            tolerances.cityPreGateLookaheadMiles
        }
        if (RadarHudSettings.isTurnPreviewAlways(thresholdMiles)) return true
        val thresholdMeters = (thresholdMiles * METERS_PER_MILE).roundToInt().coerceAtLeast(1)
        return distanceToNextStepMeters.coerceAtLeast(0) <= thresholdMeters
    }

    /**
     * Evaluates whether the `THEN` (`activeStepIndex + 2`) sub-pill should be rendered.
     * - Never renders orphaned (`!isNextVisible`) and always respects the SYNC 3 / compact
     *   viewport 1-sub-pill cap (`isCompactViewport`).
     * - If the active Highway/City Back-to-Back ("THEN") setting equals [RadarHudSettings.TURN_PREVIEW_ALWAYS],
     *   returns `true`.
     * - Otherwise returns `true` only when the step-to-step gap between `NEXT` and `THEN`
     *   is `<=` the active slider threshold.
     */
    fun shouldShowThenTurnPreview(
        isNextVisible: Boolean,
        isCompactViewport: Boolean,
        stepToStepGapMeters: Int,
        isHighwayContext: Boolean,
        driverMode: DriverMode = DriverMode.STANDARD,
        settings: RadarHudSettings = RadarHudSettings()
    ): Boolean {
        if (!isNextVisible || isCompactViewport) return false
        val tolerances = DriverModeSilo.resolveEffectiveTurnPreviewTolerances(
            mode = driverMode,
            settings = settings
        )
        val thresholdMiles = if (isHighwayContext) {
            tolerances.highwayCompoundTurnGapMiles
        } else {
            tolerances.cityCompoundTurnGapMiles
        }
        if (RadarHudSettings.isTurnPreviewAlways(thresholdMiles)) return true
        val thresholdMeters = (thresholdMiles * METERS_PER_MILE).roundToInt().coerceAtLeast(1)
        return stepToStepGapMeters.coerceAtLeast(0) <= thresholdMeters
    }

    fun formatGapDistance(distanceMeters: Int, useMetricUnits: Boolean = false): String {
        val meters = distanceMeters.coerceAtLeast(0)
        if (useMetricUnits) {
            return if (meters >= METRIC_METERS_SWITCH_THRESHOLD) {
                val km = meters / METERS_PER_KM
                String.format(Locale.US, "in %.1f km", km)
            } else {
                val roundedMeters = when {
                    meters < 20 -> maxOf(10, ((meters + 5) / 10) * 10)
                    meters < 100 -> ((meters + 5) / 10) * 10
                    else -> ((meters + 12) / 25) * 25
                }
                "in $roundedMeters m"
            }
        }
        return if (meters >= TurnManeuverHudView.FEET_SWITCH_THRESHOLD_METERS) {
            val miles = meters / METERS_PER_MILE
            String.format(Locale.US, "in %.1f mi", miles)
        } else {
            val rawFeet = (meters * FEET_PER_METER).roundToInt()
            val roundedFeet = when {
                rawFeet < 40 -> maxOf(10, ((rawFeet + 5) / 10) * 10)
                rawFeet < 150 -> ((rawFeet + 5) / 10) * 10
                rawFeet < 500 -> ((rawFeet + 12) / 25) * 25
                else -> ((rawFeet + 25) / 50) * 50
            }
            "in $roundedFeet ft"
        }
    }

    private val ARRIVE_TARGET_EXTRACT_REGEX = Regex(
        """^(?:you\s+have\s+arrived\s+(?:at|on)|arriving\s+(?:at|on)|arrive\s+(?:at|on))\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val GENERIC_NON_ROAD_INSTRUCTION_TARGET_REGEX = Regex(
        """^(?:the\s+)?(?:ramp|slip\s+road|fork|roundabout|traffic\s+circle|highway|freeway|motorway|route|exit|ferry|(?:left|right|middle|center)(?:\s+(?:lane|lanes|fork|ramp|side))?|(?:your\s+)?destination)\b.*$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Pure-JVM helper extracting the target street/route phrase from a full maneuver instruction
     * (e.g., `"Turn right onto Westchester Ave"` -> `"Westchester Ave"`,
     * `"Keep left onto NY-119 / Westchester Ave"` -> `"NY-119 / Westchester Ave"`,
     * `"Keep the right onto (885) Tarrytown Rd"` -> `"Tarrytown Rd • NY-119"`), returning `""`
     * when the instruction has no specific target road (e.g., `"Turn right"`, `"Keep on the right"`).
     */
    fun extractTargetRoadFromInstruction(instruction: String?): String {
        val forkExtracted = UniversalRoadFormatter.extractForkOrManeuverTargetRoad(instruction)
        if (forkExtracted.isNotEmpty()) {
            return forkExtracted
        }
        val withoutDest = AddressDisplayFormatter.stripTrailingDestinationClause(instruction?.trim().orEmpty())
        val cleaned = AddressDisplayFormatter.stripDanglingManeuverPreposition(withoutDest)
        if (cleaned.isEmpty()) return ""
        val arriveMatch = ARRIVE_TARGET_EXTRACT_REGEX.matchEntire(cleaned) ?: return ""
        val extracted = AddressDisplayFormatter.stripDanglingManeuverPreposition(
            arriveMatch.groupValues[1].trim().trimEnd('.', ',', ';', ':')
        )
        if (extracted.isEmpty() || GENERIC_NON_ROAD_INSTRUCTION_TARGET_REGEX.matches(extracted)) {
            return ""
        }
        return UniversalRoadFormatter.cleanLeakedParenthesizedSignageAndCoSignedRoutes(
            UniversalRoadFormatter.rewriteTappanZeeAliases(extracted)
        ).ifBlank { extracted }
    }

    /**
     * Pure-JVM helper combining [roadName] and [instruction] so a shield-only [roadName]
     * (e.g., `"NY-119"`, `"119"`, `"CH-153"`) never drops the named street present in [instruction]
     * (e.g., `"Turn right onto Westchester Ave"` -> `"NY-119 • Westchester Ave"` -> formatted as
     * `"Westchester Ave • [NY] 119"`).
     */
    fun resolveCombinedStepRoadText(
        roadName: String?,
        instruction: String?
    ): String {
        val rawRoadTrimmed = AddressDisplayFormatter.stripDanglingManeuverPreposition(
            AddressDisplayFormatter.stripTrailingDestinationClause(roadName?.trim().orEmpty())
        )
        val cleanRoadCandidate = if (rawRoadTrimmed.isNotEmpty()) {
            UniversalRoadFormatter.sanitizeForkAndManeuverPhrase(rawRoadTrimmed)
                .ifBlank { rawRoadTrimmed }
        } else {
            ""
        }
        val rawInstructionTrimmed = AddressDisplayFormatter.stripDanglingManeuverPreposition(
            AddressDisplayFormatter.stripTrailingDestinationClause(instruction?.trim().orEmpty())
        )
        val extractedInstructionRoad = extractTargetRoadFromInstruction(instruction)
        if (cleanRoadCandidate.isBlank()) {
            if (extractedInstructionRoad.isNotBlank()) return extractedInstructionRoad
            val cleanedArrival = TurnSubPillBinder.cleanArrivalCandidateText(rawInstructionTrimmed)
            if (rawInstructionTrimmed.isNotBlank() && cleanedArrival.isEmpty()) {
                return TurnSubPillBinder.DEFAULT_FINAL_ARRIVAL_DESTINATION_LABEL
            }
            return UniversalRoadFormatter.sanitizeForkAndManeuverPhrase(rawInstructionTrimmed)
                .ifBlank { rawInstructionTrimmed }
        }
        if (!UniversalRoadFormatter.hasNamedStreetSegment(cleanRoadCandidate) &&
            extractedInstructionRoad.isNotBlank() &&
            UniversalRoadFormatter.hasNamedStreetSegment(extractedInstructionRoad)
        ) {
            return "$cleanRoadCandidate • $extractedInstructionRoad"
        }
        return cleanRoadCandidate
    }

    fun formatSecondaryTargetDisplay(
        roadName: String,
        instruction: String,
        exitNumber: String?,
        maneuverDirection: ManeuverDirection,
        supportsRouteShields: Boolean = true
    ): FormattedRoadDisplay {
        val cleanExit = exitNumber?.trim()?.takeIf { it.isNotBlank() }
        val rawRoad = resolveCombinedStepRoadText(
            roadName = roadName,
            instruction = instruction
        )
        val preserveHouse = TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
            maneuverDirection = maneuverDirection,
            rawTargetText = rawRoad
        )
        val normalizedRoad = AddressDisplayFormatter.stripDanglingManeuverPreposition(
            AddressDisplayFormatter.normalizeTriStateRoadName(rawRoad)
        )
        val cleanRoad = TurnManeuverHudView.deduplicateRoadDisplay(normalizedRoad)
            .ifBlank { normalizedRoad.trim() }
            .ifBlank { rawRoad.trim() }
        val fallbackLabel = cleanExit?.let { "Exit ${it.uppercase(Locale.US)}" }
            ?: if (maneuverDirection == ManeuverDirection.ARRIVE) {
                TurnSubPillBinder.DEFAULT_FINAL_ARRIVAL_DESTINATION_LABEL
            } else {
                TurnManeuverHudView.conciseActionBadgeLabel(maneuverDirection)
            }
        val targetText = cleanRoad.ifBlank { fallbackLabel }
        val formatted = UniversalRoadFormatter.formatRoad(
            raw = targetText,
            supportsRouteShields = supportsRouteShields,
            preserveHouseNumber = preserveHouse
        )
        if (formatted.plainText.isNotBlank()) {
            return formatted
        }
        val guaranteedNonBlank = targetText.ifBlank { fallbackLabel }
        return FormattedRoadDisplay(
            plainText = guaranteedNonBlank,
            tokens = listOf(RoadRenderToken.Text(guaranteedNonBlank)),
            badges = emptyList()
        )
    }

    fun formatSecondaryTargetText(
        roadName: String,
        instruction: String,
        exitNumber: String?,
        maneuverDirection: ManeuverDirection
    ): String = formatSecondaryTargetDisplay(
        roadName = roadName,
        instruction = instruction,
        exitNumber = exitNumber,
        maneuverDirection = maneuverDirection,
        supportsRouteShields = true
    ).plainText

    fun formatSecondaryTargetSpannable(
        context: Context,
        roadName: String,
        instruction: String,
        exitNumber: String?,
        maneuverDirection: ManeuverDirection,
        textSizePx: Float,
        isSatelliteHalo: Boolean = false
    ): CharSequence {
        val display = formatSecondaryTargetDisplay(
            roadName = roadName,
            instruction = instruction,
            exitNumber = exitNumber,
            maneuverDirection = maneuverDirection,
            supportsRouteShields = true
        )
        return if (display.badges.isNotEmpty()) {
            RouteShieldDrawableFactory.buildAaSpannable(
                context = context,
                display = display,
                textSizePx = textSizePx,
                isSatelliteHalo = isSatelliteHalo
            )
        } else {
            display.plainText
        }
    }

    /**
     * Builds a dedicated `NEXT` (`activeStepIndex + 1`) or `THEN` (`activeStepIndex + 2`) sub-pill
     * state strictly from an immutable [OpenRouteStep] and its fixed route leg length
     * (`step.legDistanceMeters` or [fixedLegDistanceMetersOverride]), completely isolated from
     * live GPS-to-vertex straight-line jitter and Waze IPC hazards.
     */
    fun buildSubPillFromRouteStep(
        step: OpenRouteStep?,
        mode: SecondaryTurnPillMode,
        useMetricUnits: Boolean = false,
        fixedLegDistanceMetersOverride: Int? = null
    ): SecondaryTurnPillState? {
        if (step == null) return null
        val cleanExit = step.exitNumber?.trim()?.takeIf { it.isNotBlank() }
        val resolvedFixedLegMeters = (fixedLegDistanceMetersOverride?.takeIf { it > 0 }
            ?: step.legDistanceMeters).coerceAtLeast(0)
        val hasRoadOrInstruction =
            step.roadName.isNotBlank() || step.instruction.isNotBlank() || cleanExit != null
        if (!hasRoadOrInstruction && resolvedFixedLegMeters <= 0) return null
        return SecondaryTurnPillState(
            mode = mode,
            badgeLabel = mode.badgeLabel,
            maneuverDirection = step.maneuverDirection,
            distanceText = TurnManeuverHudView.formatCountdownDistance(resolvedFixedLegMeters, useMetricUnits),
            distanceMeters = resolvedFixedLegMeters,
            roadOrExitText = formatSecondaryTargetText(
                roadName = step.roadName,
                instruction = step.instruction,
                exitNumber = cleanExit,
                maneuverDirection = step.maneuverDirection
            ),
            exitNumber = cleanExit,
            isHighwayContext = step.isHighwayApproach
        )
    }

    fun resolveNextStep(
        step: NavStepPreview,
        activeRoutePlan: OpenRoutePlan? = null,
        activeRouteStepIndex: Int = 0
    ): NextNavStepPreview? {
        val primaryRoadText = step.roadName.ifBlank { step.instruction }
        val primaryRoadKey = ActiveNavigationState.roadNameComparisonKey(primaryRoadText)
        val destinationName = activeRoutePlan?.destination?.name

        val direct = step.nextStep
        if (direct != null &&
            (direct.roadName.isNotBlank() ||
                direct.instruction.isNotBlank() ||
                !direct.exitNumber.isNullOrBlank())
        ) {
            val directRoadText = direct.roadName.ifBlank { direct.instruction }
            if (ActiveNavigationState.isSameRoadName(directRoadText, primaryRoadText)) {
                if (direct.maneuverDirection == ManeuverDirection.ARRIVE) {
                    val disambiguated = ActiveNavigationState.disambiguateArrivalRoadName(
                        roadName = direct.roadName,
                        instruction = direct.instruction,
                        destinationName = destinationName,
                        precedingRoadKeys = setOfNotNull(primaryRoadKey.ifEmpty { null })
                    )
                    return direct.copy(roadName = disambiguated)
                }
                // Redundant continuation on the same street: try advancing via activeRoutePlan
            } else {
                return direct
            }
        }
        val steps = activeRoutePlan?.steps ?: return null
        val normalizedSteps = ActiveNavigationState.normalizeStepLegDistances(steps)
        val primaryStep = normalizedSteps.getOrNull(activeRouteStepIndex)
        val resolved = ActiveNavigationState.resolveDistinctLookaheadStep(
            steps = normalizedSteps,
            anchorIndex = activeRouteStepIndex,
            anchorStep = primaryStep,
            immediatePrecedingRoadKey = primaryRoadKey.ifEmpty {
                ActiveNavigationState.roadNameComparisonKey(primaryStep?.roadName?.ifBlank { primaryStep.instruction })
            },
            forbiddenArrivalRoadKeys = setOfNotNull(
                primaryRoadKey.ifEmpty { null },
                ActiveNavigationState.roadNameComparisonKey(primaryStep?.roadName).ifEmpty { null }
            ),
            destinationName = destinationName
        ) ?: return null
        val fallbackStep = resolved.second
        if (fallbackStep.roadName.isBlank() &&
            fallbackStep.instruction.isBlank() &&
            fallbackStep.exitNumber.isNullOrBlank()
        ) {
            return null
        }
        return NextNavStepPreview(
            instruction = fallbackStep.instruction,
            roadName = fallbackStep.roadName,
            distanceMeters = fallbackStep.legDistanceMeters,
            maneuverDirection = fallbackStep.maneuverDirection,
            exitNumber = fallbackStep.exitNumber,
            isHighwayRoad = fallbackStep.isHighwayApproach
        )
    }

    fun evaluate(
        step: NavStepPreview?,
        hasActiveRoute: Boolean = step != null,
        drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
        driverMode: DriverMode = DriverMode.STANDARD,
        settings: RadarHudSettings = RadarHudSettings(),
        highwayPrimaryGateMiles: Float = settings.tbtHighwayAdvanceMiles,
        cityPrimaryGateFeet: Int = settings.tbtSurfaceAdvanceFeet,
        activeRoutePlan: OpenRoutePlan? = null,
        activeRouteStepIndex: Int = 0
    ): CascadingTurnHudDecision {
        val tolerances = DriverModeSilo.resolveEffectiveTurnPreviewTolerances(
            mode = driverMode,
            settings = settings
        )
        val isHighway = if (step != null) {
            isHighwayManeuverContext(step, drivingEnvironmentMode)
        } else {
            drivingEnvironmentMode == DrivingEnvironmentMode.HIGHWAY
        }
        val primaryGateMeters = TurnManeuverHudView.laneGuidanceThresholdMeters(
            isHighwayRoad = isHighway,
            highwayAdvanceMiles = highwayPrimaryGateMiles,
            surfaceAdvanceFeet = cityPrimaryGateFeet
        )
        val preGateLookaheadMiles = if (isHighway) {
            tolerances.highwayPreGateLookaheadMiles
        } else {
            tolerances.cityPreGateLookaheadMiles
        }
        val preGateLookaheadMeters = if (RadarHudSettings.isTurnPreviewAlways(preGateLookaheadMiles)) {
            Int.MAX_VALUE
        } else {
            (preGateLookaheadMiles * METERS_PER_MILE)
                .roundToInt()
                .coerceAtLeast(primaryGateMeters)
        }
        val compoundGapMiles = if (isHighway) {
            tolerances.highwayCompoundTurnGapMiles
        } else {
            tolerances.cityCompoundTurnGapMiles
        }
        val compoundGapMeters = if (RadarHudSettings.isTurnPreviewAlways(compoundGapMiles)) {
            Int.MAX_VALUE
        } else {
            (compoundGapMiles * METERS_PER_MILE)
                .roundToInt()
                .coerceAtLeast(1)
        }

        if (!hasActiveRoute || step == null) {
            return CascadingTurnHudDecision(
                stage = CascadingTurnHudStage.STAGE_0_HIDDEN,
                showPrimaryBanner = false,
                secondaryPill = null,
                isHighwayContext = isHighway,
                primaryGateMeters = primaryGateMeters,
                preGateLookaheadMeters = preGateLookaheadMeters,
                compoundGapMeters = compoundGapMeters
            )
        }

        if (step.isRecalculating) {
            return CascadingTurnHudDecision(
                stage = CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY,
                showPrimaryBanner = true,
                secondaryPill = null,
                isHighwayContext = isHighway,
                primaryGateMeters = primaryGateMeters,
                preGateLookaheadMeters = preGateLookaheadMeters,
                compoundGapMeters = compoundGapMeters
            )
        }

        val distanceMeters = step.distanceMeters.coerceAtLeast(0)

        if (distanceMeters > preGateLookaheadMeters) {
            return CascadingTurnHudDecision(
                stage = CascadingTurnHudStage.STAGE_0_HIDDEN,
                showPrimaryBanner = false,
                secondaryPill = null,
                isHighwayContext = isHighway,
                primaryGateMeters = primaryGateMeters,
                preGateLookaheadMeters = preGateLookaheadMeters,
                compoundGapMeters = compoundGapMeters
            )
        }

        if (distanceMeters > primaryGateMeters) {
            val cleanExit = step.exitNumber?.trim()?.takeIf { it.isNotBlank() }
            val nextPill = SecondaryTurnPillState(
                mode = SecondaryTurnPillMode.NEXT,
                badgeLabel = SecondaryTurnPillMode.NEXT.badgeLabel,
                maneuverDirection = step.maneuverDirection,
                distanceText = TurnManeuverHudView.formatCountdownDistance(distanceMeters, settings.useMetricUnits),
                distanceMeters = distanceMeters,
                roadOrExitText = formatSecondaryTargetText(
                    roadName = step.roadName,
                    instruction = step.instruction,
                    exitNumber = cleanExit,
                    maneuverDirection = step.maneuverDirection
                ),
                exitNumber = cleanExit,
                isHighwayContext = isHighway
            )
            return CascadingTurnHudDecision(
                stage = CascadingTurnHudStage.STAGE_1_PRE_GATE_NEXT,
                showPrimaryBanner = false,
                secondaryPill = nextPill,
                isHighwayContext = isHighway,
                primaryGateMeters = primaryGateMeters,
                preGateLookaheadMeters = preGateLookaheadMeters,
                compoundGapMeters = compoundGapMeters,
                nextPill = nextPill,
                thenPill = null
            )
        }

        val nextStep = resolveNextStep(
            step = step,
            activeRoutePlan = activeRoutePlan,
            activeRouteStepIndex = activeRouteStepIndex
        )
        if (nextStep != null) {
            val stepGapMeters = nextStep.distanceMeters.coerceAtLeast(0)
            if (stepGapMeters <= compoundGapMeters) {
                val cleanNextExit = nextStep.exitNumber?.trim()?.takeIf { it.isNotBlank() }
                val primaryTargetText = formatSecondaryTargetText(
                    roadName = step.roadName,
                    instruction = step.instruction,
                    exitNumber = step.exitNumber?.trim()?.takeIf { it.isNotBlank() },
                    maneuverDirection = step.maneuverDirection
                )
                val rawThenTargetText = formatSecondaryTargetText(
                    roadName = nextStep.roadName,
                    instruction = nextStep.instruction,
                    exitNumber = cleanNextExit,
                    maneuverDirection = nextStep.maneuverDirection
                )
                val isFinalArriveEcho = TurnSubPillBinder.isFinalArrivalThenSameStreetEcho(
                    nextRoadOrExitText = primaryTargetText,
                    thenRoadName = nextStep.roadName,
                    thenInstruction = nextStep.instruction,
                    thenManeuverDirection = nextStep.maneuverDirection,
                    thenDistanceMeters = stepGapMeters,
                    isFinalStep = activeRoutePlan?.steps?.let { planSteps ->
                        planSteps.isEmpty() || planSteps.last().maneuverDirection == ManeuverDirection.ARRIVE
                    } ?: true
                )
                val resolvedThenTargetText = when {
                    isFinalArriveEcho -> TurnSubPillBinder.resolveFinalArrivalThenLabel(
                        nextRoadOrExitText = primaryTargetText,
                        thenRoadName = nextStep.roadName,
                        thenInstruction = nextStep.instruction,
                        destinationName = activeRoutePlan?.destination?.name
                    )
                    ActiveNavigationState.isSameRoadName(rawThenTargetText, primaryTargetText) -> {
                        if (nextStep.maneuverDirection == ManeuverDirection.ARRIVE) {
                            val primaryKey = ActiveNavigationState.roadNameComparisonKey(primaryTargetText)
                            ActiveNavigationState.disambiguateArrivalRoadName(
                                roadName = nextStep.roadName,
                                instruction = nextStep.instruction,
                                destinationName = activeRoutePlan?.destination?.name,
                                precedingRoadKeys = setOfNotNull(primaryKey.ifEmpty { null })
                            )
                        } else {
                            null
                        }
                    }
                    else -> rawThenTargetText
                }
                if (resolvedThenTargetText != null) {
                    val thenPill = SecondaryTurnPillState(
                        mode = SecondaryTurnPillMode.THEN,
                        badgeLabel = SecondaryTurnPillMode.THEN.badgeLabel,
                        maneuverDirection = nextStep.maneuverDirection,
                        distanceText = formatGapDistance(stepGapMeters, settings.useMetricUnits),
                        distanceMeters = stepGapMeters,
                        roadOrExitText = resolvedThenTargetText,
                        exitNumber = cleanNextExit,
                        isHighwayContext = nextStep.isHighwayRoad ?: isHighway
                    )
                    return CascadingTurnHudDecision(
                        stage = CascadingTurnHudStage.STAGE_2_PRIMARY_WITH_THEN,
                        showPrimaryBanner = true,
                        secondaryPill = thenPill,
                        isHighwayContext = isHighway,
                        primaryGateMeters = primaryGateMeters,
                        preGateLookaheadMeters = preGateLookaheadMeters,
                        compoundGapMeters = compoundGapMeters,
                        nextPill = thenPill,
                        thenPill = null
                    )
                }
            }
        }

        return CascadingTurnHudDecision(
            stage = CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY,
            showPrimaryBanner = true,
            secondaryPill = null,
            isHighwayContext = isHighway,
            primaryGateMeters = primaryGateMeters,
            preGateLookaheadMeters = preGateLookaheadMeters,
            compoundGapMeters = compoundGapMeters
        )
    }
}

/**
 * Compact secondary turn preview pill (`NEXT` for `activeStepIndex + 1`, or `THEN` for
 * `activeStepIndex + 2`) rendered directly beneath the top-left Primary Turn Card.
 *
 * Styling & Isolation:
 * - Strictly decoupled from Waze IPC hazards (`Heavy Traffic`, `Police`, `Road Hazard`).
 * - Dedicated directional turn-arrow container (`ManeuverArrowView`) and exact route-step distance.
 * - Non-crushing stage badge width so `NEXT` never clips off the left edge (`EXT`).
 */
class SecondaryTurnPreviewHudView(context: Context) : LinearLayout(context) {

    companion object {
        val BACKGROUND_COLOR_ARGB: Int = Color.argb(230, 15, 23, 42) // rgba(15, 23, 42, 0.90)
        val NEXT_BORDER_COLOR_ARGB: Int = Color.rgb(56, 189, 248)    // #38BDF8
        val THEN_BORDER_COLOR_ARGB: Int = Color.rgb(71, 85, 105)     // #475569
        val ROAD_TEXT_COLOR_ARGB: Int = Color.rgb(241, 245, 249)     // #F1F5F9
        val LIGHT_BACKGROUND_COLOR_ARGB: Int = Color.argb(246, 248, 250, 252) // #F8FAFC (matches Primary Turn Card)
        val LIGHT_NEXT_BORDER_COLOR_ARGB: Int = Color.rgb(3, 105, 161)        // #0369A1
        val LIGHT_THEN_BORDER_COLOR_ARGB: Int = Color.rgb(148, 163, 184)      // #94A3B8
        val LIGHT_ROAD_TEXT_COLOR_ARGB: Int = Color.rgb(15, 23, 42)           // #0F172A
        const val ROAD_TEXT_SIZE_SP: Float = 14f
        const val BORDER_STROKE_DP: Float = 1f
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private val badgeView: TextView
    private val arrowView: TurnManeuverHudView.ManeuverArrowView
    private val distanceView: TextView
    private val exitBadgeView: TextView
    private val roadView: TextView

    private var currentMode: SecondaryTurnPillMode? = null
    private var currentDirection: ManeuverDirection = ManeuverDirection.STRAIGHT
    private var isCompactLowDpiMode: Boolean = false
    private var topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE
    private var lastIsNight: Boolean = true
    private var isSatelliteHalo: Boolean = false
    private var lastRoadRawText: String = ""
    private var lastRenderedRoadPlainText: String = ""
    private var lastRoadShieldRenderKey: String = ""
    private var appliedBackgroundColorArgb: Int = BACKGROUND_COLOR_ARGB
    private var appliedBorderColorArgb: Int = NEXT_BORDER_COLOR_ARGB
    private var appliedBorderStrokeWidthPx: Int = dp(BORDER_STROKE_DP).coerceAtLeast(1)

    private val pillBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(12f).toFloat()
    }
    private val modeBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(5f).toFloat()
    }
    private val exitBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(5f).toFloat()
        setColor(Color.rgb(4, 120, 87))
        setStroke(dp(1f).coerceAtLeast(1), Color.rgb(167, 243, 208))
    }

    val pillMode: SecondaryTurnPillMode? get() = currentMode
    val badgeText: String get() = badgeView.text.toString()
    val distanceText: String get() = distanceView.text.toString()
    val exitBadgeText: String get() = exitBadgeView.text.toString()
    val isExitBadgeVisible: Boolean get() = exitBadgeView.visibility == View.VISIBLE
    val roadText: String get() = roadView.text.toString()
    val roadRenderedText: CharSequence get() = roadView.text
    val roadPlainText: String get() = lastRenderedRoadPlainText
    val isSatelliteHaloEnabled: Boolean get() = isSatelliteHalo
    val roadTextSizeSp: Float
        get() {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f)
            return roadView.textSize / (dm.density * fontScale)
        }
    val roadTextColorArgb: Int get() = roadView.currentTextColor
    val distanceTextColorArgb: Int get() = distanceView.currentTextColor
    val arrowColorArgb: Int get() = arrowView.currentArrowColorArgb
    val roadMaxLines: Int get() = roadView.maxLines
    val roadEllipsize: TextUtils.TruncateAt? get() = roadView.ellipsize
    val backgroundColorArgb: Int get() = appliedBackgroundColorArgb
    val borderColorArgb: Int get() = appliedBorderColorArgb
    val borderStrokeWidthPx: Int get() = appliedBorderStrokeWidthPx
    val borderStrokeWidthDp: Float get() = BORDER_STROKE_DP
    val maneuverDirection: ManeuverDirection get() = currentDirection
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val currentTopHudFontScale: Float get() = topHudFontScale

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(9f), dp(5f), dp(10f), dp(5f))
        elevation = dp(4f).toFloat()

        badgeView = TextView(context).apply {
            text = "NEXT"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = modeBadgeDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6f)
            }
        }
        AutoHudTextFit.applyNonCrushingTurnStageBadge(
            textView = badgeView,
            stageLabel = "NEXT",
            baseSp = 11f,
            density = density,
            minStageDp = 44f,
            topHudFontScale = topHudFontScale,
            isCompactLowDpi = isCompactLowDpiMode
        )

        arrowView = TurnManeuverHudView.ManeuverArrowView(context).apply {
            layoutParams = LayoutParams(dp(24f), dp(24f)).apply {
                marginEnd = dp(6f)
            }
        }

        distanceView = TextView(context).apply {
            text = "2.5 mi"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(NEXT_BORDER_COLOR_ARGB)
            maxLines = 1
            isSingleLine = true
            includeFontPadding = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6f)
            }
        }

        exitBadgeView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
            includeFontPadding = false
            minWidth = dp(52f)
            minimumWidth = dp(52f)
            setPadding(dp(6f), dp(1.5f), dp(6f), dp(1.5f))
            background = exitBadgeDrawable
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6f)
            }
        }

        roadView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, ROAD_TEXT_SIZE_SP)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ROAD_TEXT_COLOR_ARGB)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        background = pillBackgroundDrawable
        addView(badgeView)
        addView(arrowView)
        addView(distanceView)
        addView(exitBadgeView)
        addView(roadView)

        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        applyPillTypography()
        applyPillChrome(mode = SecondaryTurnPillMode.NEXT, isNight = lastIsNight)
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        if (enabled) {
            setPadding(dp(7f), dp(3.5f), dp(7f), dp(3.5f))
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(21f)
                height = dp(21f)
                marginEnd = dp(4.5f)
            }
            (badgeView.layoutParams as? LayoutParams)?.marginEnd = dp(4.5f)
            (distanceView.layoutParams as? LayoutParams)?.marginEnd = dp(4.5f)
            (exitBadgeView.layoutParams as? LayoutParams)?.marginEnd = dp(4.5f)
        } else {
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(23f)
                height = dp(23f)
                marginEnd = dp(5f)
            }
            (badgeView.layoutParams as? LayoutParams)?.marginEnd = dp(5f)
            (distanceView.layoutParams as? LayoutParams)?.marginEnd = dp(5f)
            (exitBadgeView.layoutParams as? LayoutParams)?.marginEnd = dp(5f)
        }
        applyPillTypography()
        if (lastRoadRawText.isNotEmpty()) {
            lastRoadShieldRenderKey = ""
            renderRoadWithShields(lastRoadRawText)
        }
        applyPillChrome(mode = currentMode ?: SecondaryTurnPillMode.NEXT, isNight = lastIsNight)
        requestLayout()
    }

    fun setTopHudFontScale(scale: Float) {
        val snapped = com.example.state.TopHudFontScale.snap(scale)
        topHudFontScale = snapped
        applyPillTypography()
        if (lastRoadRawText.isNotEmpty()) {
            lastRoadShieldRenderKey = ""
            renderRoadWithShields(lastRoadRawText)
        }
        requestLayout()
    }

    fun setSatelliteHaloEnabled(enabled: Boolean) {
        if (isSatelliteHalo == enabled) return
        isSatelliteHalo = enabled
        lastRoadShieldRenderKey = ""
        if (lastRoadRawText.isNotEmpty()) {
            renderRoadWithShields(lastRoadRawText)
        }
    }

    private fun applyPillTypography() {
        AutoHudTextFit.applyNonCrushingTurnStageBadge(
            textView = badgeView,
            stageLabel = badgeView.text.toString().ifBlank { "NEXT" },
            baseSp = 11f,
            density = density,
            minStageDp = if (isCompactLowDpiMode) 42f else 44f,
            topHudFontScale = topHudFontScale,
            isCompactLowDpi = isCompactLowDpiMode
        )
        AutoHudTextFit.applyScaledSingleLineText(
            textView = distanceView,
            baseSp = 13.5f,
            isCompactLowDpi = isCompactLowDpiMode,
            topHudFontScale = topHudFontScale
        )
        if (exitBadgeView.visibility == View.VISIBLE && exitBadgeView.text.isNotEmpty()) {
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = exitBadgeView,
                badgeText = exitBadgeView.text.toString(),
                baseSp = 11f,
                isCompactLowDpi = isCompactLowDpiMode,
                density = density,
                minBadgeDp = 50f,
                topHudFontScale = topHudFontScale
            )
        }
        AutoHudTextFit.applyScaledSingleLineText(
            textView = roadView,
            baseSp = ROAD_TEXT_SIZE_SP,
            isCompactLowDpi = isCompactLowDpiMode,
            topHudFontScale = topHudFontScale
        )
    }

    fun refreshTheme(isNight: Boolean) {
        lastIsNight = isNight
        applyPillChrome(mode = currentMode ?: SecondaryTurnPillMode.NEXT, isNight = isNight)
    }

    fun updatePill(
        state: SecondaryTurnPillState,
        isNight: Boolean = true,
        isSatelliteHalo: Boolean = this.isSatelliteHalo
    ) {
        this.isSatelliteHalo = isSatelliteHalo
        currentMode = state.mode
        currentDirection = state.maneuverDirection
        lastIsNight = isNight
        if (badgeView.text != state.badgeLabel) {
            badgeView.text = state.badgeLabel
        }
        AutoHudTextFit.applyNonCrushingTurnStageBadge(
            textView = badgeView,
            stageLabel = state.badgeLabel,
            baseSp = 11f,
            density = density,
            minStageDp = if (isCompactLowDpiMode) 42f else 44f,
            topHudFontScale = topHudFontScale,
            isCompactLowDpi = isCompactLowDpiMode
        )
        arrowView.setDirection(state.maneuverDirection)
        if (distanceView.text != state.distanceText) {
            distanceView.text = state.distanceText
        }
        AutoHudTextFit.applyScaledSingleLineText(
            textView = distanceView,
            baseSp = 13.5f,
            isCompactLowDpi = isCompactLowDpiMode,
            topHudFontScale = topHudFontScale
        )

        val cleanExit = state.exitNumber?.trim()?.takeIf { it.isNotBlank() }
        if (cleanExit != null) {
            val formattedExit = "EXIT ${cleanExit.uppercase(Locale.US)}"
            if (exitBadgeView.text != formattedExit) {
                exitBadgeView.text = formattedExit
            }
            AutoHudTextFit.applyNonCrushingShieldOrExitBadge(
                textView = exitBadgeView,
                badgeText = formattedExit,
                baseSp = 11f,
                isCompactLowDpi = isCompactLowDpiMode,
                density = density,
                minBadgeDp = 50f,
                topHudFontScale = topHudFontScale
            )
            if (exitBadgeView.visibility != View.VISIBLE) {
                exitBadgeView.visibility = View.VISIBLE
            }
        } else {
            if (exitBadgeView.text.isNotEmpty()) {
                exitBadgeView.text = ""
            }
            if (exitBadgeView.visibility != View.GONE) {
                exitBadgeView.visibility = View.GONE
            }
        }

        val normalizedRoadOrExit = AddressDisplayFormatter.stripDanglingManeuverPreposition(
            AddressDisplayFormatter.normalizeTriStateRoadName(state.roadOrExitText)
        ).ifBlank { AddressDisplayFormatter.stripDanglingManeuverPreposition(state.roadOrExitText) }
            .ifBlank { state.roadOrExitText }
        AutoHudTextFit.applyScaledSingleLineText(
            textView = roadView,
            baseSp = ROAD_TEXT_SIZE_SP,
            isCompactLowDpi = isCompactLowDpiMode,
            topHudFontScale = topHudFontScale
        )
        renderRoadWithShields(normalizedRoadOrExit)

        applyPillChrome(mode = state.mode, isNight = isNight)
    }

    private fun renderRoadWithShields(normalizedRoadOrExit: String) {
        lastRoadRawText = normalizedRoadOrExit
        val preserveHouse = TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
            maneuverDirection = currentDirection,
            rawTargetText = normalizedRoadOrExit
        )
        val rawFormatted = UniversalRoadFormatter.formatRoad(
            raw = normalizedRoadOrExit,
            supportsRouteShields = true,
            preserveHouseNumber = preserveHouse
        )
        val formatted = if (rawFormatted.plainText.isBlank() && normalizedRoadOrExit.isNotBlank()) {
            val fallback = normalizedRoadOrExit.trim()
            FormattedRoadDisplay(
                plainText = fallback,
                tokens = listOf(RoadRenderToken.Text(fallback)),
                badges = emptyList()
            )
        } else {
            rawFormatted
        }
        lastRenderedRoadPlainText = formatted.plainText
        val textSizePx = roadView.textSize.coerceAtLeast(12f)
        val renderKey = "${formatted.plainText}|${formatted.badges.size}|${isSatelliteHalo}|${preserveHouse}|${textSizePx.roundToInt()}"
        if (renderKey != lastRoadShieldRenderKey || (roadView.text.isEmpty() && formatted.plainText.isNotEmpty())) {
            val rendered: CharSequence = if (formatted.badges.isNotEmpty()) {
                RouteShieldDrawableFactory.buildAaSpannable(
                    context = context,
                    display = formatted,
                    textSizePx = textSizePx,
                    isSatelliteHalo = isSatelliteHalo
                )
            } else {
                formatted.plainText
            }
            val nonBlankRendered = if (rendered.isEmpty() && formatted.plainText.isNotEmpty()) {
                formatted.plainText
            } else {
                rendered
            }
            AutoHudTextFit.applyScaledSingleLineText(
                textView = roadView,
                text = nonBlankRendered,
                baseSp = ROAD_TEXT_SIZE_SP,
                isCompactLowDpi = isCompactLowDpiMode,
                topHudFontScale = topHudFontScale
            )
            lastRoadShieldRenderKey = renderKey
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val hasRoadText = roadView.visibility == View.VISIBLE && roadView.text.isNotEmpty()
        val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        var fixedBeforeExitPx = paddingLeft + paddingRight
        fun measureFixedChildWidth(child: View): Int {
            if (child.visibility == View.GONE) return 0
            val lp = child.layoutParams as? MarginLayoutParams
            val hMargins = (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
            val childWSpec = if (lp != null && lp.width > 0) {
                MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY)
            } else {
                unspec
            }
            child.measure(childWSpec, unspec)
            return child.measuredWidth + hMargins
        }

        if (hasRoadText) {
            fixedBeforeExitPx += measureFixedChildWidth(badgeView)
            fixedBeforeExitPx += measureFixedChildWidth(arrowView)
            fixedBeforeExitPx += measureFixedChildWidth(distanceView)

            if (exitBadgeView.visibility == View.VISIBLE) {
                if (widthMode != MeasureSpec.UNSPECIFIED && widthSize > 0) {
                    val exitLp = exitBadgeView.layoutParams as? MarginLayoutParams
                    val exitMargins = (exitLp?.leftMargin ?: 0) + (exitLp?.rightMargin ?: 0)
                    val minRoadFloorPx = minOf(
                        dp(if (isCompactLowDpiMode) 68f else 80f),
                        (widthSize * 0.36f).roundToInt().coerceAtLeast(dp(44f))
                    )
                    val maxAllowedExitPx =
                        (widthSize - fixedBeforeExitPx - exitMargins - minRoadFloorPx).coerceAtLeast(dp(38f))
                    if (exitBadgeView.minWidth > maxAllowedExitPx) {
                        exitBadgeView.minWidth = maxAllowedExitPx
                        exitBadgeView.minimumWidth = maxAllowedExitPx
                    }
                    exitBadgeView.maxWidth = maxAllowedExitPx
                    exitBadgeView.ellipsize = TextUtils.TruncateAt.END
                } else {
                    exitBadgeView.maxWidth = Int.MAX_VALUE
                    exitBadgeView.ellipsize = null
                }
            }
        }

        if (widthMode != MeasureSpec.EXACTLY && hasRoadText) {
            val exitTotalPx = if (exitBadgeView.visibility == View.VISIBLE) {
                measureFixedChildWidth(exitBadgeView)
            } else {
                0
            }
            val roadLp = roadView.layoutParams as? MarginLayoutParams
            val roadMargins = (roadLp?.leftMargin ?: 0) + (roadLp?.rightMargin ?: 0)
            val spanWidthPx = kotlin.math.ceil(
                AutoHudTextFit.measureSpanAwareTextWidthPx(roadView.paint, roadView.text).toDouble()
            ).toInt()
            val desiredRoadPx = (spanWidthPx + roadView.compoundPaddingLeft + roadView.compoundPaddingRight + dp(4f))
                .coerceAtLeast(dp(if (isCompactLowDpiMode) 68f else 80f)) + roadMargins
            val desiredTotalPx = fixedBeforeExitPx + exitTotalPx + desiredRoadPx
            val resolvedWidthPx = if (widthMode == MeasureSpec.AT_MOST && widthSize > 0) {
                minOf(widthSize, desiredTotalPx)
            } else {
                desiredTotalPx
            }
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(resolvedWidthPx.coerceAtLeast(1), MeasureSpec.EXACTLY),
                heightMeasureSpec
            )
            return
        }

        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun applyPillChrome(mode: SecondaryTurnPillMode, isNight: Boolean) {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        val effectiveNight = isNight || isBandit
        val banditGold = Color.rgb(212, 175, 55)          // #D4AF37
        val banditGlossBlack = Color.argb(242, 9, 9, 11) // #09090B
        val strokeDp = if (isBandit) 2.5f else BORDER_STROKE_DP

        appliedBackgroundColorArgb = when {
            isBandit -> banditGlossBlack
            effectiveNight -> BACKGROUND_COLOR_ARGB
            else -> LIGHT_BACKGROUND_COLOR_ARGB
        }
        appliedBorderColorArgb = when {
            isBandit -> banditGold
            effectiveNight -> mode.borderColorArgb
            mode == SecondaryTurnPillMode.NEXT -> LIGHT_NEXT_BORDER_COLOR_ARGB
            else -> LIGHT_THEN_BORDER_COLOR_ARGB
        }
        appliedBorderStrokeWidthPx = dp(strokeDp).coerceAtLeast(1)

        pillBackgroundDrawable.setColor(appliedBackgroundColorArgb)
        pillBackgroundDrawable.setStroke(appliedBorderStrokeWidthPx, appliedBorderColorArgb)

        if (isBandit) {
            modeBadgeDrawable.setColor(Color.rgb(43, 34, 10))
            modeBadgeDrawable.setStroke(dp(1f).coerceAtLeast(1), banditGold)
            badgeView.setTextColor(banditGold)
        } else if (effectiveNight) {
            modeBadgeDrawable.setColor(mode.badgeBackgroundArgb)
            modeBadgeDrawable.setStroke(0, Color.TRANSPARENT)
            badgeView.setTextColor(Color.WHITE)
        } else {
            val lightBadgeBg = if (mode == SecondaryTurnPillMode.NEXT) {
                Color.rgb(3, 105, 161)
            } else {
                Color.rgb(71, 85, 105)
            }
            modeBadgeDrawable.setColor(lightBadgeBg)
            modeBadgeDrawable.setStroke(0, Color.TRANSPARENT)
            badgeView.setTextColor(Color.WHITE)
        }

        exitBadgeDrawable.setColor(
            if (effectiveNight) Color.rgb(4, 120, 87) else Color.rgb(6, 95, 70)
        )
        exitBadgeDrawable.setStroke(
            dp(1f).coerceAtLeast(1),
            Color.rgb(167, 243, 208)
        )

        distanceView.setTextColor(
            when {
                isBandit -> banditGold
                effectiveNight -> if (mode == SecondaryTurnPillMode.NEXT) NEXT_BORDER_COLOR_ARGB else Color.rgb(226, 232, 240)
                mode == SecondaryTurnPillMode.NEXT -> LIGHT_NEXT_BORDER_COLOR_ARGB
                else -> Color.rgb(30, 41, 59)
            }
        )
        roadView.setTextColor(
            if (effectiveNight) ROAD_TEXT_COLOR_ARGB else LIGHT_ROAD_TEXT_COLOR_ARGB
        )
        arrowView.setColors(
            arrowColor = when {
                isBandit -> banditGold
                effectiveNight -> if (mode == SecondaryTurnPillMode.NEXT) NEXT_BORDER_COLOR_ARGB else ROAD_TEXT_COLOR_ARGB
                mode == SecondaryTurnPillMode.NEXT -> LIGHT_NEXT_BORDER_COLOR_ARGB
                else -> LIGHT_ROAD_TEXT_COLOR_ARGB
            },
            bgColor = when {
                isBandit -> Color.rgb(20, 20, 23)
                effectiveNight -> Color.rgb(22, 33, 52)
                mode == SecondaryTurnPillMode.NEXT -> Color.rgb(224, 242, 254)
                else -> Color.rgb(226, 232, 240)
            }
        )
    }
}

/**
 * Locked 4-slot top-left vertical navigation & hazard stack container on Android Auto:
 * `Primary Card` -> `NEXT` pill -> `THEN` pill -> `Waze Hazard Banner`.
 *
 * Anchored to `maxOf(visibleArea.left, stableArea.left) + 22.dp` and `visibleArea.top + 8.dp` with `4.dp–6.dp` spacing
 * and explicit `maxWidth` constraints so `NEXT` never clips off the left edge (`EXT`):
 * 1. [primaryTurnView] (`TurnManeuverHudView`) — permanently mounted top primary maneuver card
 *    in Active Navigation mode, or Free-Drive Status Card when no destination is active.
 * 2. [nextPillView] (`SecondaryTurnPreviewHudView`) — `NEXT` sub-turn pill strictly bound to
 *    `activeStepIndex + 1` (never hijacked by Waze IPC hazards).
 * 3. [thenPillView] (`SecondaryTurnPreviewHudView`) — `THEN` sub-turn pill strictly bound to
 *    `activeStepIndex + 2` on spacious viewports, automatically capped to 1 sub-pill (`NEXT` only)
 *    on compact/short screens (`min(visibleArea.width, visibleArea.height) <= 520px || surfaceDpi <= 160`).
 * 4. [hazardAlertView] (`TopRightAlertHudView`) — single dedicated on-screen home below `THEN` for
 *    Waze `Heavy Traffic`, `Police`, and `Road Hazard` banners (with R8 radar priority).
 */
class TopLeftCascadingTurnStackView(
    context: Context,
    val primaryTurnView: TurnManeuverHudView = TurnManeuverHudView(context).apply {
        setCompactTopBarMode(true)
        visibility = View.GONE
    },
    val secondaryPillView: SecondaryTurnPreviewHudView = SecondaryTurnPreviewHudView(context).apply {
        visibility = View.GONE
    },
    val hazardAlertView: TopRightAlertHudView = TopRightAlertHudView(context).apply {
        visibility = View.GONE
    },
    val thenPillView: SecondaryTurnPreviewHudView = SecondaryTurnPreviewHudView(context).apply {
        visibility = View.GONE
    },
    val startupChipsView: StartupDestinationChipsHudView = StartupDestinationChipsHudView(context).apply {
        visibility = View.GONE
    }
) : LinearLayout(context) {

    companion object {
        const val BOTTOM_CONTROLS_RESERVE_DP: Float = 56f
        const val MIN_BOTTOM_CLEARANCE_DP: Float = 12f
        const val STACK_GAP_STANDARD_DP: Float = 6f
        const val STACK_GAP_COMPACT_DP: Float = 4f
        const val EV_EFFICIENCY_WIDTH_BONUS_DP: Float = 72f
        const val EV_EFFICIENCY_PLAY_COMPLIANT_BONUS_DP: Float = 48f

        /**
         * Resolves the top-left stack width cap inside [metrics], optionally widening smoothly
         * when EV efficiency telemetry (`Avg` / `Rec mi/kWh`) is active on non-compact displays
         * while strictly preserving `topRightSessionCardMaxWidthPx`, `minCenterGapPx` (`>= 16dp`),
         * `68dp` ActionStrip clearance, `>= 8dp` right-rail gap, `playCompliantAaLayoutEnabled`
         * 1.0x clamping, and compact/low-DPI (`<= 520px || <= 160 dpi`) safety.
         */
        fun resolveConstrainedWidthPx(
            metrics: AutoViewportMetrics,
            expandForEvTelemetry: Boolean = false,
            playCompliantClamp: Boolean = false
        ): Int {
            val effDensity = metrics.surfaceDensity.coerceAtLeast(1f)
            val stableW = metrics.stableRect.width()
            val baseCapPx = if (metrics.topLeftTurnColumnMaxWidthPx > 0) {
                metrics.topLeftTurnColumnMaxWidthPx
            } else if (metrics.topMergedBarMaxWidthPx > 0) {
                metrics.topMergedBarMaxWidthPx.coerceAtLeast((200f * effDensity).roundToInt())
            } else {
                0
            }
            if (baseCapPx <= 0) return 0
            val expandedCapPx = if (expandForEvTelemetry && !metrics.isCompactLowDpi) {
                val safeMaxLeftPx = (
                    metrics.availableTopRowWidthPx -
                        metrics.topRightSessionCardMaxWidthPx -
                        metrics.minCenterGapPx
                    ).coerceAtLeast(baseCapPx)
                val bonusDp = if (playCompliantClamp) {
                    EV_EFFICIENCY_PLAY_COMPLIANT_BONUS_DP
                } else {
                    EV_EFFICIENCY_WIDTH_BONUS_DP
                }
                val desiredExpandedPx = baseCapPx + (bonusDp * effDensity).roundToInt()
                minOf(desiredExpandedPx, safeMaxLeftPx)
            } else {
                baseCapPx
            }
            return if (stableW > 0) expandedCapPx.coerceAtMost(stableW) else expandedCapPx
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    val nextPillView: SecondaryTurnPreviewHudView get() = secondaryPillView

    var maxConstrainedWidthPx: Int = 0
        private set
    var maxConstrainedHeightPx: Int = 0
        private set
    var currentStage: CascadingTurnHudStage = CascadingTurnHudStage.STAGE_0_HIDDEN
        private set
    private var isCompactLowDpiMode: Boolean = false
    private var topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE
    private var isSatelliteHalo: Boolean = false
    var isRenderingFullTurnCard: Boolean = true
        private set
    val isThinNavCollapsed: Boolean
        get() = !isRenderingFullTurnCard
    private var lastComputedNextVisible: Boolean = false
    private var lastComputedThenVisible: Boolean = false
    val currentTopHudFontScale: Float get() = topHudFontScale
    val isSatelliteHaloEnabled: Boolean get() = isSatelliteHalo

    val maxAllowedSubPills: Int
        get() = if (isCompactLowDpiMode) 1 else 2

    val visibleSecondaryBoxCount: Int
        get() {
            var count = 0
            if (nextPillView.visibility == View.VISIBLE) count++
            if (thenPillView.visibility == View.VISIBLE) count++
            return count
        }

    val isHazardAlertVisible: Boolean
        get() = hazardAlertView.visibility == View.VISIBLE

    val isStartupChipsVisible: Boolean
        get() = startupChipsView.visibility == View.VISIBLE

    init {
        orientation = VERTICAL
        gravity = Gravity.START or Gravity.TOP
        setPadding(0, 0, 0, 0)
        clipChildren = false
        clipToPadding = false

        addView(
            primaryTurnView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            startupChipsView,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            nextPillView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            thenPillView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            hazardAlertView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        visibility = View.GONE
    }

    fun setCompactLowDpiMode(enabled: Boolean) {
        isCompactLowDpiMode = enabled
        primaryTurnView.setCompactLowDpiMode(enabled)
        startupChipsView.setCompactLowDpiMode(enabled)
        nextPillView.setCompactLowDpiMode(enabled)
        thenPillView.setCompactLowDpiMode(enabled)
        hazardAlertView.setCompactLowDpiMode(enabled)
        if (enabled && thenPillView.visibility == View.VISIBLE) {
            thenPillView.visibility = View.GONE
        }
        syncChildTopMargins()
        syncStackVisibility()
    }

    fun setTopHudFontScale(scale: Float) {
        val snapped = com.example.state.TopHudFontScale.snap(scale)
        topHudFontScale = snapped
        primaryTurnView.setTopHudFontScale(snapped)
        nextPillView.setTopHudFontScale(snapped)
        thenPillView.setTopHudFontScale(snapped)
        hazardAlertView.setTopHudFontScale(snapped)
        requestLayout()
    }

    fun setSatelliteHaloEnabled(enabled: Boolean) {
        if (isSatelliteHalo == enabled) return
        isSatelliteHalo = enabled
        primaryTurnView.setSatelliteHaloEnabled(enabled)
        nextPillView.setSatelliteHaloEnabled(enabled)
        thenPillView.setSatelliteHaloEnabled(enabled)
    }

    fun refreshTheme(isNight: Boolean) {
        primaryTurnView.refreshTheme(isNight)
        startupChipsView.refreshTheme(isNight)
        nextPillView.refreshTheme(isNight)
        thenPillView.refreshTheme(isNight)
        hazardAlertView.refreshTheme(isNight)
    }

    /**
     * Computes and applies strict width/height ceilings inside [metrics.stableRect] so the
     * stacked top-left container never overflows into the bottom-left control bar (`REPORT`,
     * `RISK`, traffic pill) or SYNC 3 low-DPI margins, and matches the top-left Turn Card
     * column width constraint (`topLeftTurnColumnMaxWidthPx`).
     */
    fun applyViewportConstraints(
        metrics: AutoViewportMetrics,
        measuredBottomControlsHeightPx: Int = 0,
        expandForEvTelemetry: Boolean = false,
        playCompliantClamp: Boolean = false
    ) {
        val effDensity = metrics.surfaceDensity.coerceAtLeast(1f)
        val stableH = metrics.stableRect.height()

        val nextMaxWidth = resolveConstrainedWidthPx(
            metrics = metrics,
            expandForEvTelemetry = expandForEvTelemetry,
            playCompliantClamp = playCompliantClamp
        )

        val nextMaxHeight = if (stableH > 0) {
            val topOffsetInsideStable = (metrics.topContainerTopMarginPx - metrics.stableRect.top)
                .coerceAtLeast((8f * effDensity).roundToInt())
            val stableBottomInset = (metrics.surfaceHeightPx - metrics.stableRect.bottom).coerceAtLeast(0)
            val bottomFloatInsideStable = (metrics.bottomSafeMarginPx - stableBottomInset).coerceAtLeast(0)
            val bottomControlsH = if (measuredBottomControlsHeightPx > 0) {
                measuredBottomControlsHeightPx
            } else {
                (BOTTOM_CONTROLS_RESERVE_DP * effDensity).roundToInt()
            }
            val minClearancePx = (MIN_BOTTOM_CLEARANCE_DP * effDensity).roundToInt()
            val availableAboveBottomControls =
                stableH - topOffsetInsideStable - bottomFloatInsideStable - bottomControlsH - minClearancePx
            availableAboveBottomControls.coerceAtLeast((92f * effDensity).roundToInt())
        } else {
            0
        }
        if (nextMaxWidth == maxConstrainedWidthPx && nextMaxHeight == maxConstrainedHeightPx) {
            return
        }
        maxConstrainedWidthPx = nextMaxWidth
        maxConstrainedHeightPx = nextMaxHeight
        requestLayout()
    }

    /**
     * Binds the locked 4-slot vertical stack (`Primary Card` -> `NEXT` -> `THEN` -> `Waze Hazard`)
     * directly to the immutable [ActiveNavigationState]:
     * - Active Navigation (`navState.isActive == true`):
     *   * Permanently mounts [primaryTurnView] at the top of the stack.
     *   * Populates [nextPillView] (`NEXT`) strictly from `navState.nextStep` (`activeStepIndex + 1`).
     *   * Populates [thenPillView] (`THEN`) strictly from `navState.thenStep` (`activeStepIndex + 2`)
     *     on spacious viewports, capping to 1 sub-pill (`NEXT` only) when [isCompactLowDpiMode] is true.
     * - Free-Drive (`navState.isActive == false`):
     *   * Keeps [primaryTurnView] mounted as the **Free-Drive Status Card** (`street` + heading badge,
     *     `city, state`, `ALT` with `< 15m` HDOP gate + ambient temperature).
     *   * Hides both `NEXT` and `THEN` sub-pills while keeping [hazardAlertView] available below.
     */
    fun bindActiveNavigationState(
        navState: ActiveNavigationState,
        isNight: Boolean,
        bearingDeg: Double? = null,
        fallbackCurrentRoadName: String? = null,
        freeDriveCityState: String? = null,
        altitudeMeters: Double? = null,
        gpsAccuracyMeters: Float? = null,
        ambientWeather: AmbientWeatherSnapshot? = null,
        useMetricUnits: Boolean = false,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750,
        drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
        driverMode: DriverMode = DriverMode.STANDARD,
        settings: RadarHudSettings = RadarHudSettings(),
        evTelemetry: EvTelemetryState? = null,
        isSatelliteHalo: Boolean = this.isSatelliteHalo
    ) {
        this.isSatelliteHalo = isSatelliteHalo
        primaryTurnView.bindActiveNavigationState(
            navState = navState,
            isNight = isNight,
            bearingDeg = bearingDeg,
            fallbackCurrentRoadName = fallbackCurrentRoadName,
            freeDriveCityState = freeDriveCityState,
            altitudeMeters = altitudeMeters,
            gpsAccuracyMeters = gpsAccuracyMeters,
            ambientWeather = ambientWeather,
            useMetricUnits = useMetricUnits,
            highwayAdvanceMiles = highwayAdvanceMiles,
            surfaceAdvanceFeet = surfaceAdvanceFeet,
            evTelemetry = evTelemetry,
            isSatelliteHalo = isSatelliteHalo
        )
        if (primaryTurnView.visibility != View.VISIBLE) {
            primaryTurnView.visibility = View.VISIBLE
        }
        if (navState.isActive && startupChipsView.visibility != View.GONE) {
            startupChipsView.updateStartupChips(emptyList(), isNight = isNight)
        }

        if (navState.isActive && !navState.isRerouting) {
            val primaryStep = navState.primaryStep
                ?: navState.steps.getOrNull(navState.activeStepIndex)
            val destinationName = navState.destination?.name
            val primaryTargetText = if (primaryStep != null) {
                CascadingTurnPreviewEvaluator.formatSecondaryTargetDisplay(
                    roadName = primaryStep.roadName,
                    instruction = primaryStep.instruction,
                    exitNumber = primaryStep.exitNumber?.trim()?.takeIf { it.isNotBlank() },
                    maneuverDirection = primaryStep.maneuverDirection,
                    supportsRouteShields = true
                ).plainText
            } else {
                UniversalRoadFormatter.formatRoad(
                    raw = navState.currentRoad,
                    supportsRouteShields = true,
                    preserveHouseNumber = false
                ).plainText
            }
            val primaryRoadKey = ActiveNavigationState.roadNameComparisonKey(primaryTargetText)

            val candidateNextStep = navState.nextStep
                ?.takeIf { it != primaryStep && !ActiveNavigationState.isDuplicateManeuverSlot(it, primaryStep) }
            var resolvedNextStep: OpenRouteStep? = candidateNextStep
            var resolvedNextIndex: Int = if (candidateNextStep != null && navState.activeStepIndex >= 0) {
                val matchedIdx = navState.steps.indexOfFirst { it == candidateNextStep }
                if (matchedIdx > navState.activeStepIndex) matchedIdx else navState.activeStepIndex + 1
            } else {
                -1
            }
            var nextLegMetersOverride: Int? = navState.nextStepLegDistanceMeters

            var nextState = CascadingTurnPreviewEvaluator.buildSubPillFromRouteStep(
                step = resolvedNextStep,
                mode = SecondaryTurnPillMode.NEXT,
                useMetricUnits = useMetricUnits,
                fixedLegDistanceMetersOverride = nextLegMetersOverride
            )
            val initialNextPlainText = nextState?.let {
                UniversalRoadFormatter.formatRoad(
                    raw = it.roadOrExitText,
                    supportsRouteShields = true,
                    preserveHouseNumber = TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
                        maneuverDirection = it.maneuverDirection,
                        rawTargetText = it.roadOrExitText
                    )
                ).plainText
            }.orEmpty()
            val isNextFinalArriveStep = resolvedNextStep != null &&
                resolvedNextStep.maneuverDirection == ManeuverDirection.ARRIVE &&
                (resolvedNextIndex < 0 || resolvedNextIndex >= navState.steps.lastIndex ||
                    navState.steps.drop(resolvedNextIndex + 1).all { it.maneuverDirection == ManeuverDirection.ARRIVE })
            val isNextFinalArriveEcho = nextState != null && resolvedNextStep != null &&
                TurnSubPillBinder.isFinalArrivalThenSameStreetEcho(
                    nextRoadOrExitText = primaryTargetText,
                    thenRoadName = resolvedNextStep.roadName,
                    thenInstruction = resolvedNextStep.instruction,
                    thenManeuverDirection = resolvedNextStep.maneuverDirection,
                    thenDistanceMeters = nextState.distanceMeters,
                    isFinalStep = isNextFinalArriveStep
                )
            if (nextState != null && resolvedNextStep != null &&
                (isNextFinalArriveEcho || ActiveNavigationState.isSameRoadName(initialNextPlainText, primaryTargetText))
            ) {
                if (resolvedNextStep.maneuverDirection == ManeuverDirection.ARRIVE) {
                    val disambiguated = if (isNextFinalArriveEcho) {
                        TurnSubPillBinder.resolveFinalArrivalThenLabel(
                            nextRoadOrExitText = primaryTargetText,
                            thenRoadName = resolvedNextStep.roadName,
                            thenInstruction = resolvedNextStep.instruction,
                            destinationName = destinationName
                        )
                    } else {
                        ActiveNavigationState.disambiguateArrivalRoadName(
                            roadName = resolvedNextStep.roadName,
                            instruction = resolvedNextStep.instruction,
                            destinationName = destinationName,
                            precedingRoadKeys = setOfNotNull(primaryRoadKey.ifEmpty { null })
                        )
                    }
                    nextState = nextState.copy(roadOrExitText = disambiguated)
                } else {
                    val advanced = ActiveNavigationState.resolveDistinctLookaheadStep(
                        steps = navState.steps,
                        anchorIndex = navState.activeStepIndex,
                        anchorStep = primaryStep,
                        immediatePrecedingRoadKey = primaryRoadKey,
                        forbiddenArrivalRoadKeys = setOfNotNull(primaryRoadKey.ifEmpty { null }),
                        destinationName = destinationName
                    )
                    resolvedNextIndex = advanced?.first ?: -1
                    resolvedNextStep = advanced?.second
                    nextLegMetersOverride = resolvedNextStep?.legDistanceMeters
                    nextState = CascadingTurnPreviewEvaluator.buildSubPillFromRouteStep(
                        step = resolvedNextStep,
                        mode = SecondaryTurnPillMode.NEXT,
                        useMetricUnits = useMetricUnits,
                        fixedLegDistanceMetersOverride = nextLegMetersOverride
                    )
                }
            }

            val isHighwayContext = CascadingTurnPreviewEvaluator.isHighwayTurnPreviewContext(
                navState = navState,
                drivingEnvironmentMode = drivingEnvironmentMode
            )
            val remainingToPrimaryMeters = navState.remainingManeuverDistanceMeters.coerceAtLeast(0)
            val isPrimaryArriveStep = primaryStep?.maneuverDirection == ManeuverDirection.ARRIVE
            val remainingTripMeters = when {
                isPrimaryArriveStep && navState.destinationRemainingMeters > 0 && remainingToPrimaryMeters > 0 ->
                    minOf(navState.destinationRemainingMeters, remainingToPrimaryMeters)
                navState.destinationRemainingMeters > 0 -> navState.destinationRemainingMeters
                isPrimaryArriveStep -> remainingToPrimaryMeters
                else -> Int.MAX_VALUE
            }
            val remainingTripFeet = if (remainingTripMeters == Int.MAX_VALUE) {
                Int.MAX_VALUE
            } else {
                (remainingTripMeters * 3.2808399).roundToInt()
            }
            val suppressSecondaryPillsForArrival =
                remainingTripFeet < TurnManeuverHudView.SECONDARY_PILL_SUPPRESS_REMAINING_FEET

            val distanceToNextStepMeters = remainingToPrimaryMeters + (nextState?.distanceMeters?.coerceAtLeast(0) ?: 0)
            val allowNextByTiming = !suppressSecondaryPillsForArrival &&
                nextState != null &&
                CascadingTurnPreviewEvaluator.shouldShowNextTurnPreview(
                    distanceToNextStepMeters = distanceToNextStepMeters,
                    isHighwayContext = isHighwayContext,
                    driverMode = driverMode,
                    settings = settings
                )

            if (nextState != null && allowNextByTiming) {
                nextPillView.updatePill(
                    state = nextState,
                    isNight = isNight,
                    isSatelliteHalo = isSatelliteHalo
                )
                lastComputedNextVisible = true
                val targetNextVis = if (isRenderingFullTurnCard) View.VISIBLE else View.GONE
                if (nextPillView.visibility != targetNextVis) {
                    nextPillView.visibility = targetNextVis
                }
            } else {
                lastComputedNextVisible = false
                if (nextPillView.visibility != View.GONE) {
                    nextPillView.visibility = View.GONE
                }
            }

            // Hard visibility dependency: if nextStep == null or NEXT pill is not eligible,
            // THEN pill MUST be View.GONE so THEN never renders orphaned directly beneath the primary card.
            val nextTargetText = nextState?.let {
                UniversalRoadFormatter.formatRoad(
                    raw = it.roadOrExitText,
                    supportsRouteShields = true,
                    preserveHouseNumber = TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
                        maneuverDirection = it.maneuverDirection,
                        rawTargetText = it.roadOrExitText
                    )
                ).plainText
            }.orEmpty()
            val nextRoadKey = ActiveNavigationState.roadNameComparisonKey(nextTargetText)
            val rawThenStep = if (resolvedNextStep != null && lastComputedNextVisible) {
                val stateThen = navState.thenStep?.takeIf {
                    it != primaryStep &&
                        it != resolvedNextStep &&
                        !ActiveNavigationState.isDuplicateManeuverSlot(it, primaryStep) &&
                        !ActiveNavigationState.isDuplicateManeuverSlot(it, resolvedNextStep)
                }
                if (stateThen != null && resolvedNextStep == candidateNextStep) {
                    stateThen
                } else if (resolvedNextIndex >= 0) {
                    ActiveNavigationState.resolveDistinctLookaheadStep(
                        steps = navState.steps,
                        anchorIndex = resolvedNextIndex,
                        anchorStep = resolvedNextStep,
                        immediatePrecedingRoadKey = nextRoadKey,
                        forbiddenArrivalRoadKeys = setOfNotNull(
                            nextRoadKey.ifEmpty { null },
                            primaryRoadKey.ifEmpty { null }
                        ),
                        destinationName = destinationName
                    )?.second?.takeIf {
                        it != primaryStep && !ActiveNavigationState.isDuplicateManeuverSlot(it, primaryStep)
                    }
                } else {
                    null
                }
            } else {
                null
            }

            var thenState = if (
                !isCompactLowDpiMode &&
                resolvedNextStep != null &&
                nextState != null &&
                lastComputedNextVisible
            ) {
                val thenLegOverride = if (rawThenStep == navState.thenStep) {
                    navState.thenStepLegDistanceMeters
                } else {
                    rawThenStep?.legDistanceMeters
                }
                CascadingTurnPreviewEvaluator.buildSubPillFromRouteStep(
                    step = rawThenStep,
                    mode = SecondaryTurnPillMode.THEN,
                    useMetricUnits = useMetricUnits,
                    fixedLegDistanceMetersOverride = thenLegOverride
                )
            } else {
                null
            }

            val initialThenPlainText = thenState?.let {
                UniversalRoadFormatter.formatRoad(
                    raw = it.roadOrExitText,
                    supportsRouteShields = true,
                    preserveHouseNumber = TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
                        maneuverDirection = it.maneuverDirection,
                        rawTargetText = it.roadOrExitText
                    )
                ).plainText
            }.orEmpty()
            val isThenFinalArrivalStep = rawThenStep != null &&
                rawThenStep.maneuverDirection == ManeuverDirection.ARRIVE &&
                run {
                    val thenIdx = navState.steps.indexOfLast {
                        ActiveNavigationState.isDuplicateManeuverSlot(it, rawThenStep) ||
                            (it.maneuverDirection == ManeuverDirection.ARRIVE &&
                                it.routeOffsetMeters == rawThenStep.routeOffsetMeters)
                    }
                    thenIdx < 0 ||
                        thenIdx >= navState.steps.lastIndex ||
                        navState.steps.drop(thenIdx + 1).all { it.maneuverDirection == ManeuverDirection.ARRIVE }
                }
            val isThenFinalArriveEcho = thenState != null && rawThenStep != null &&
                TurnSubPillBinder.isFinalArrivalThenSameStreetEcho(
                    nextRoadOrExitText = nextTargetText,
                    thenRoadName = rawThenStep.roadName,
                    thenInstruction = rawThenStep.instruction,
                    thenManeuverDirection = rawThenStep.maneuverDirection,
                    thenDistanceMeters = thenState.distanceMeters,
                    isFinalStep = isThenFinalArrivalStep
                )
            if (thenState != null && rawThenStep != null &&
                (isThenFinalArriveEcho || ActiveNavigationState.isSameRoadName(initialThenPlainText, nextTargetText))
            ) {
                if (rawThenStep.maneuverDirection == ManeuverDirection.ARRIVE) {
                    val disambiguated = if (isThenFinalArriveEcho) {
                        TurnSubPillBinder.resolveFinalArrivalThenLabel(
                            nextRoadOrExitText = nextTargetText,
                            thenRoadName = rawThenStep.roadName,
                            thenInstruction = rawThenStep.instruction,
                            destinationName = destinationName,
                            primaryRoadOrExitText = primaryTargetText
                        )
                    } else {
                        ActiveNavigationState.disambiguateArrivalRoadName(
                            roadName = rawThenStep.roadName,
                            instruction = rawThenStep.instruction,
                            destinationName = destinationName,
                            precedingRoadKeys = setOfNotNull(
                                nextRoadKey.ifEmpty { null },
                                primaryRoadKey.ifEmpty { null }
                            )
                        )
                    }
                    thenState = thenState.copy(roadOrExitText = disambiguated)
                } else {
                    val advancedThen = if (resolvedNextIndex >= 0) {
                        ActiveNavigationState.resolveDistinctLookaheadStep(
                            steps = navState.steps,
                            anchorIndex = resolvedNextIndex,
                            anchorStep = resolvedNextStep,
                            immediatePrecedingRoadKey = nextRoadKey,
                            forbiddenArrivalRoadKeys = setOfNotNull(
                                nextRoadKey.ifEmpty { null },
                                primaryRoadKey.ifEmpty { null }
                            ),
                            destinationName = destinationName
                        )?.second?.takeIf {
                            it != primaryStep && !ActiveNavigationState.isDuplicateManeuverSlot(it, primaryStep)
                        }
                    } else {
                        null
                    }
                    thenState = CascadingTurnPreviewEvaluator.buildSubPillFromRouteStep(
                        step = advancedThen,
                        mode = SecondaryTurnPillMode.THEN,
                        useMetricUnits = useMetricUnits,
                        fixedLegDistanceMetersOverride = advancedThen?.legDistanceMeters
                    )?.takeUnless { candidate ->
                        val candidatePlain = UniversalRoadFormatter.formatRoad(
                            raw = candidate.roadOrExitText,
                            supportsRouteShields = true,
                            preserveHouseNumber = false
                        ).plainText
                        ActiveNavigationState.isSameRoadName(candidatePlain, nextTargetText)
                    }
                }
            }

            val allowThenByTiming = thenState != null && CascadingTurnPreviewEvaluator.shouldShowThenTurnPreview(
                isNextVisible = lastComputedNextVisible,
                isCompactViewport = isCompactLowDpiMode,
                stepToStepGapMeters = thenState.distanceMeters,
                isHighwayContext = isHighwayContext,
                driverMode = driverMode,
                settings = settings
            )

            if (thenState != null && allowThenByTiming && lastComputedNextVisible) {
                thenPillView.updatePill(
                    state = thenState,
                    isNight = isNight,
                    isSatelliteHalo = isSatelliteHalo
                )
                lastComputedThenVisible = true
                val targetThenVis = if (isRenderingFullTurnCard && nextPillView.visibility == View.VISIBLE) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
                if (thenPillView.visibility != targetThenVis) {
                    thenPillView.visibility = targetThenVis
                }
            } else {
                lastComputedThenVisible = false
                if (thenPillView.visibility != View.GONE) {
                    thenPillView.visibility = View.GONE
                }
            }

            currentStage = if (nextPillView.visibility == View.VISIBLE) {
                CascadingTurnHudStage.STAGE_2_PRIMARY_WITH_THEN
            } else {
                CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY
            }
        } else {
            lastComputedNextVisible = false
            lastComputedThenVisible = false
            if (nextPillView.visibility != View.GONE) {
                nextPillView.visibility = View.GONE
            }
            if (thenPillView.visibility != View.GONE) {
                thenPillView.visibility = View.GONE
            }
            currentStage = if (navState.isActive) {
                CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY
            } else {
                CascadingTurnHudStage.STAGE_0_HIDDEN
            }
        }

        syncChildTopMargins()
        syncStackVisibility()
    }

    fun applyCascadingDecision(
        decision: CascadingTurnHudDecision,
        step: NavStepPreview?,
        isNight: Boolean,
        bearingDeg: Double? = null,
        currentRoadName: String? = null,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750,
        isSatelliteHalo: Boolean = this.isSatelliteHalo
    ) {
        this.isSatelliteHalo = isSatelliteHalo
        currentStage = decision.stage

        if (decision.showPrimaryBanner && step != null) {
            primaryTurnView.updateManeuver(
                step = step,
                isNight = isNight,
                bearingDeg = bearingDeg,
                currentRoadName = currentRoadName,
                highwayAdvanceMiles = highwayAdvanceMiles,
                surfaceAdvanceFeet = surfaceAdvanceFeet,
                alwaysShowCurrentRoadBelowProgressBar = true,
                isSatelliteHalo = isSatelliteHalo
            )
            if (primaryTurnView.visibility != View.VISIBLE) {
                primaryTurnView.visibility = View.VISIBLE
            }
        } else {
            if (primaryTurnView.visibility != View.GONE) {
                primaryTurnView.visibility = View.GONE
            }
        }

        val primaryRoadText = if (decision.showPrimaryBanner && step != null) {
            CascadingTurnPreviewEvaluator.formatSecondaryTargetDisplay(
                roadName = step.roadName,
                instruction = step.instruction,
                exitNumber = step.exitNumber?.trim()?.takeIf { it.isNotBlank() },
                maneuverDirection = step.maneuverDirection,
                supportsRouteShields = true
            ).plainText
        } else {
            ""
        }
        val suppressSecondaryPillsForArrival =
            step != null && TurnManeuverHudView.shouldSuppressSecondaryPillsForArrival(step)
        val rawFirstPill = if (suppressSecondaryPillsForArrival) {
            null
        } else {
            decision.nextPill ?: decision.secondaryPill
        }
        val rawFirstPillPlain = rawFirstPill?.let {
            UniversalRoadFormatter.formatRoad(
                raw = it.roadOrExitText,
                supportsRouteShields = true,
                preserveHouseNumber = TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
                    maneuverDirection = it.maneuverDirection,
                    rawTargetText = it.roadOrExitText
                )
            ).plainText
        }.orEmpty()
        val isFirstPillArriveEcho = rawFirstPill != null &&
            primaryRoadText.isNotBlank() &&
            TurnSubPillBinder.isFinalArrivalThenSameStreetEcho(
                nextRoadOrExitText = primaryRoadText,
                thenRoadName = rawFirstPill.roadOrExitText,
                thenInstruction = null,
                thenManeuverDirection = rawFirstPill.maneuverDirection,
                thenDistanceMeters = rawFirstPill.distanceMeters,
                isFinalStep = true
            )
        val firstPillState = if (
            rawFirstPill != null &&
            primaryRoadText.isNotBlank() &&
            (isFirstPillArriveEcho || ActiveNavigationState.isSameRoadName(rawFirstPillPlain, primaryRoadText))
        ) {
            if (rawFirstPill.maneuverDirection == ManeuverDirection.ARRIVE) {
                val resolvedLabel = if (isFirstPillArriveEcho) {
                    TurnSubPillBinder.resolveFinalArrivalThenLabel(
                        nextRoadOrExitText = primaryRoadText,
                        thenRoadName = rawFirstPill.roadOrExitText
                    )
                } else {
                    val primaryKey = ActiveNavigationState.roadNameComparisonKey(primaryRoadText)
                    ActiveNavigationState.disambiguateArrivalRoadName(
                        roadName = rawFirstPill.roadOrExitText,
                        instruction = null,
                        destinationName = null,
                        precedingRoadKeys = setOfNotNull(primaryKey.ifEmpty { null })
                    )
                }
                rawFirstPill.copy(roadOrExitText = resolvedLabel)
            } else {
                null
            }
        } else {
            rawFirstPill
        }

        if (firstPillState != null) {
            nextPillView.updatePill(
                state = firstPillState,
                isNight = isNight,
                isSatelliteHalo = isSatelliteHalo
            )
            lastComputedNextVisible = true
            val targetNextVis = if (isRenderingFullTurnCard) View.VISIBLE else View.GONE
            if (nextPillView.visibility != targetNextVis) {
                nextPillView.visibility = targetNextVis
            }
        } else {
            lastComputedNextVisible = false
            if (nextPillView.visibility != View.GONE) {
                nextPillView.visibility = View.GONE
            }
        }

        // Hard visibility dependency: THEN pill can never be visible if NEXT pill is hidden/null
        val rawSecondPill = if (!isCompactLowDpiMode && lastComputedNextVisible) {
            decision.thenPill
        } else {
            null
        }
        val firstPillPlain = firstPillState?.let {
            UniversalRoadFormatter.formatRoad(
                raw = it.roadOrExitText,
                supportsRouteShields = true,
                preserveHouseNumber = TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
                    maneuverDirection = it.maneuverDirection,
                    rawTargetText = it.roadOrExitText
                )
            ).plainText
        }.orEmpty()
        val rawSecondPillPlain = rawSecondPill?.let {
            UniversalRoadFormatter.formatRoad(
                raw = it.roadOrExitText,
                supportsRouteShields = true,
                preserveHouseNumber = TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
                    maneuverDirection = it.maneuverDirection,
                    rawTargetText = it.roadOrExitText
                )
            ).plainText
        }.orEmpty()
        val isSecondPillArriveEcho = rawSecondPill != null &&
            firstPillState != null &&
            TurnSubPillBinder.isFinalArrivalThenSameStreetEcho(
                nextRoadOrExitText = firstPillPlain,
                thenRoadName = rawSecondPill.roadOrExitText,
                thenInstruction = null,
                thenManeuverDirection = rawSecondPill.maneuverDirection,
                thenDistanceMeters = rawSecondPill.distanceMeters,
                isFinalStep = true
            )
        val secondPillState = if (
            rawSecondPill != null &&
            firstPillState != null &&
            (isSecondPillArriveEcho || ActiveNavigationState.isSameRoadName(rawSecondPillPlain, firstPillPlain))
        ) {
            if (rawSecondPill.maneuverDirection == ManeuverDirection.ARRIVE) {
                val resolvedLabel = if (isSecondPillArriveEcho) {
                    TurnSubPillBinder.resolveFinalArrivalThenLabel(
                        nextRoadOrExitText = firstPillPlain,
                        thenRoadName = rawSecondPill.roadOrExitText,
                        primaryRoadOrExitText = primaryRoadText
                    )
                } else {
                    val firstKey = ActiveNavigationState.roadNameComparisonKey(firstPillPlain)
                    val primaryKey = ActiveNavigationState.roadNameComparisonKey(primaryRoadText)
                    ActiveNavigationState.disambiguateArrivalRoadName(
                        roadName = rawSecondPill.roadOrExitText,
                        instruction = null,
                        destinationName = null,
                        precedingRoadKeys = setOfNotNull(
                            firstKey.ifEmpty { null },
                            primaryKey.ifEmpty { null }
                        )
                    )
                }
                rawSecondPill.copy(roadOrExitText = resolvedLabel)
            } else {
                null
            }
        } else {
            rawSecondPill
        }

        if (secondPillState != null && lastComputedNextVisible) {
            thenPillView.updatePill(
                state = secondPillState,
                isNight = isNight,
                isSatelliteHalo = isSatelliteHalo
            )
            lastComputedThenVisible = true
            val targetThenVis = if (isRenderingFullTurnCard && nextPillView.visibility == View.VISIBLE) {
                View.VISIBLE
            } else {
                View.GONE
            }
            if (thenPillView.visibility != targetThenVis) {
                thenPillView.visibility = targetThenVis
            }
        } else {
            lastComputedThenVisible = false
            if (thenPillView.visibility != View.GONE) {
                thenPillView.visibility = View.GONE
            }
        }

        syncChildTopMargins()
        syncStackVisibility()
    }

    /**
     * Applies Compact Trip Pill (Thin Nav) presentation and optional Quick Reroute ETA delta
     * display across the top-left turn stack:
     * - When [renderFullTurnCard] is `false`, collapses [primaryTurnView] into its 1-line pill
     *   and hides [secondaryPillView] (`NEXT`) and [thenPillView] (`THEN`) while preserving
     *   [applyViewportConstraints] width/height cascade guards and [hazardAlertView].
     * - When [renderFullTurnCard] is `true`, restores [primaryTurnView] to full-card mode and
     *   unhides eligible `NEXT` / `THEN` sub-pills (honoring [isCompactLowDpiMode]).
     */
    fun applyThinNavState(
        renderFullTurnCard: Boolean,
        deltaLabel: String? = null,
        @androidx.annotation.ColorInt deltaOverrideColorArgb: Int? = null
    ) {
        isRenderingFullTurnCard = renderFullTurnCard
        primaryTurnView.setThinNavCollapsedPillMode(!renderFullTurnCard)
        primaryTurnView.setQuickRerouteDeltaDisplay(
            label = deltaLabel,
            overrideTextColorArgb = deltaOverrideColorArgb
        )
        if (!renderFullTurnCard) {
            if (secondaryPillView.visibility != View.GONE) {
                secondaryPillView.visibility = View.GONE
            }
            if (thenPillView.visibility != View.GONE) {
                thenPillView.visibility = View.GONE
            }
            if (primaryTurnView.visibility == View.VISIBLE && !primaryTurnView.isFreeDriveMode) {
                currentStage = CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY
            }
        } else if (primaryTurnView.visibility == View.VISIBLE && !primaryTurnView.isFreeDriveMode) {
            val targetNextVis = if (lastComputedNextVisible) View.VISIBLE else View.GONE
            if (secondaryPillView.visibility != targetNextVis) {
                secondaryPillView.visibility = targetNextVis
            }
            val restoreThen = !isCompactLowDpiMode && lastComputedNextVisible && lastComputedThenVisible
            val targetThenVis = if (restoreThen) View.VISIBLE else View.GONE
            if (thenPillView.visibility != targetThenVis) {
                thenPillView.visibility = targetThenVis
            }
            currentStage = if (secondaryPillView.visibility == View.VISIBLE) {
                CascadingTurnHudStage.STAGE_2_PRIMARY_WITH_THEN
            } else {
                CascadingTurnHudStage.STAGE_2_PRIMARY_ONLY
            }
        }
        syncChildTopMargins()
        syncStackVisibility()
        requestLayout()
    }

    fun updateStartupDestinationChips(
        chips: List<StartupDestinationChip>,
        isNight: Boolean
    ) {
        startupChipsView.updateStartupChips(chips, isNight = isNight)
        syncChildTopMargins()
        syncStackVisibility()
    }

    /**
     * Updates the visibility of the stacked [hazardAlertView] below `THEN` and re-synchronizes
     * the `4.dp–6.dp` vertical spacing and parent container visibility.
     */
    fun setHazardAlertVisible(visible: Boolean) {
        val targetVis = if (visible) View.VISIBLE else View.GONE
        if (hazardAlertView.visibility != targetVis) {
            hazardAlertView.visibility = targetVis
        }
        syncChildTopMargins()
        syncStackVisibility()
    }

    /**
     * Hides the navigation Turn Card and `NEXT`/`THEN` pills while preserving any active Waze/Radar
     * hazard banner in the top-left stack unless [includeHazardAlert] is true.
     */
    fun hideAll(includeHazardAlert: Boolean = false) {
        currentStage = CascadingTurnHudStage.STAGE_0_HIDDEN
        lastComputedNextVisible = false
        lastComputedThenVisible = false
        if (primaryTurnView.visibility != View.GONE) {
            primaryTurnView.visibility = View.GONE
        }
        if (startupChipsView.visibility != View.GONE) {
            startupChipsView.updateStartupChips(emptyList(), isNight = true)
        }
        if (nextPillView.visibility != View.GONE) {
            nextPillView.visibility = View.GONE
        }
        if (thenPillView.visibility != View.GONE) {
            thenPillView.visibility = View.GONE
        }
        if (includeHazardAlert && hazardAlertView.visibility != View.GONE) {
            hazardAlertView.visibility = View.GONE
        }
        syncChildTopMargins()
        syncStackVisibility()
    }

    fun syncStackVisibility() {
        if (nextPillView.visibility != View.VISIBLE && thenPillView.visibility != View.GONE) {
            thenPillView.visibility = View.GONE
        }
        val anyVisible = primaryTurnView.visibility == View.VISIBLE ||
            startupChipsView.visibility == View.VISIBLE ||
            nextPillView.visibility == View.VISIBLE ||
            thenPillView.visibility == View.VISIBLE ||
            hazardAlertView.visibility == View.VISIBLE
        val targetStackVisibility = if (anyVisible) View.VISIBLE else View.GONE
        if (visibility != targetStackVisibility) {
            visibility = targetStackVisibility
        }
    }

    fun syncChildTopMargins() {
        val gapPx = dp(if (isCompactLowDpiMode) STACK_GAP_COMPACT_DP else STACK_GAP_STANDARD_DP)
        (primaryTurnView.layoutParams as? LayoutParams)?.let { lp ->
            if (lp.topMargin != 0) {
                lp.topMargin = 0
                primaryTurnView.layoutParams = lp
            }
        }
        var hasVisibleAbove = primaryTurnView.visibility == View.VISIBLE

        (startupChipsView.layoutParams as? LayoutParams)?.let { lp ->
            val desiredTop = if (startupChipsView.visibility == View.VISIBLE && hasVisibleAbove) gapPx else 0
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                startupChipsView.layoutParams = lp
            }
        }
        if (startupChipsView.visibility == View.VISIBLE) {
            hasVisibleAbove = true
        }

        (nextPillView.layoutParams as? LayoutParams)?.let { lp ->
            val desiredTop = if (nextPillView.visibility == View.VISIBLE && hasVisibleAbove) gapPx else 0
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                nextPillView.layoutParams = lp
            }
        }
        if (nextPillView.visibility == View.VISIBLE) {
            hasVisibleAbove = true
        }

        (thenPillView.layoutParams as? LayoutParams)?.let { lp ->
            val desiredTop = if (thenPillView.visibility == View.VISIBLE && hasVisibleAbove) gapPx else 0
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                thenPillView.layoutParams = lp
            }
        }
        if (thenPillView.visibility == View.VISIBLE) {
            hasVisibleAbove = true
        }

        (hazardAlertView.layoutParams as? LayoutParams)?.let { lp ->
            val desiredTop = if (hazardAlertView.visibility == View.VISIBLE && hasVisibleAbove) gapPx else 0
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                hazardAlertView.layoutParams = lp
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val constrainedWidthSpec = if (maxConstrainedWidthPx > 0) {
            val mode = MeasureSpec.getMode(widthMeasureSpec)
            val size = MeasureSpec.getSize(widthMeasureSpec)
            when (mode) {
                MeasureSpec.EXACTLY ->
                    MeasureSpec.makeMeasureSpec(minOf(size, maxConstrainedWidthPx), MeasureSpec.EXACTLY)
                MeasureSpec.AT_MOST ->
                    MeasureSpec.makeMeasureSpec(minOf(size, maxConstrainedWidthPx), MeasureSpec.AT_MOST)
                else ->
                    MeasureSpec.makeMeasureSpec(maxConstrainedWidthPx, MeasureSpec.AT_MOST)
            }
        } else {
            widthMeasureSpec
        }

        val constrainedHeightSpec = if (maxConstrainedHeightPx > 0) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            when (mode) {
                MeasureSpec.EXACTLY ->
                    MeasureSpec.makeMeasureSpec(minOf(size, maxConstrainedHeightPx), MeasureSpec.EXACTLY)
                MeasureSpec.AT_MOST ->
                    MeasureSpec.makeMeasureSpec(minOf(size, maxConstrainedHeightPx), MeasureSpec.AT_MOST)
                else ->
                    MeasureSpec.makeMeasureSpec(maxConstrainedHeightPx, MeasureSpec.AT_MOST)
            }
        } else {
            heightMeasureSpec
        }

        super.onMeasure(constrainedWidthSpec, constrainedHeightSpec)

        if (maxConstrainedHeightPx > 0 && measuredHeight > maxConstrainedHeightPx) {
            setMeasuredDimension(measuredWidth, maxConstrainedHeightPx)
        }
    }
}
