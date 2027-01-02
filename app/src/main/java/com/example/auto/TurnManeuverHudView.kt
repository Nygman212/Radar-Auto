package com.example.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.service.AddressDisplayFormatter
import com.example.service.DirectionProgressFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.EtaStabilizer
import com.example.service.FormattedRoadDisplay
import com.example.service.RoadRenderToken
import com.example.service.TomTomRoutingClient
import com.example.service.UniversalRoadFormatter
import com.example.state.ActiveNavigationState
import com.example.state.AmbientWeatherSnapshot
import com.example.state.DriverMode
import com.example.state.EvEfficiencyUnit
import com.example.state.EvRangeAlertTier
import com.example.state.EvTelemetryState
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.TimeDisplayFormatter
import kotlin.math.roundToInt

/**
 * Top-left Android Auto Primary Turn & Free-Drive Status Card (`TurnManeuverHudView`).
 *
 * - **Active Navigation Mode**:
 *   * Permanently mounted at the top of the top-left stack throughout the active route.
 *   * Merges clock **ETA**, **remaining duration**, and **remaining distance** (e.g., `8:42 AM`
 *     above `14 min • 12.4 mi`, respecting Imperial/Metric units) directly into the top-right
 *     corner of the Primary Turn Card stacked cleanly above the white-on-red `END TRIP` button.
 *   * Renders the normalized **current road name** in large high-contrast typography along the
 *     bottom of the Primary Turn Card directly below the horizontal leg-progress bar.
 *   * Shrinks the horizontal leg-progress bar proportionally as the vehicle approaches the
 *     maneuver (`100%` -> `0%`), and shifts the enlarged primary turn arrow + progress bar fill
 *     from cyan (`#00E5FF`) to high-urgency amber-orange (`#F59E0B`) inside the close-approach
 *     threshold (`<= 500 ft` surface / `<= 0.25 mi` highway).
 * - **Free-Drive Mode (No Active Destination)**:
 *   * Keeps the same top-left card footprint visible as a clean **Free-Drive Status Card** showing:
 *     - Normalized **Current Street / Highway** in large bold text + compact compass heading badge (`N`, `NE`, `E`, etc.).
 *     - **City & State** directly underneath (e.g., `Tarrytown, NY`).
 *     - **Current Altitude** (`ALT 245 ft` or `m` in Metric, respecting the `< 15m` HDOP cold-start gate
 *       showing `ALT --` until locked) alongside ambient temperature from `AmbientWeatherRepository`.
 */
class TurnManeuverHudView(context: Context) : LinearLayout(context) {

    companion object {
        const val VISIBILITY_THRESHOLD_METERS: Int = 2414 // 1.5 miles
        const val FEET_SWITCH_THRESHOLD_METERS: Int = 305 // ~1,000 ft (0.19 mi)
        const val IMMINENT_TURN_FEET: Int = 500
        const val CLOSE_APPROACH_SURFACE_FEET: Int = 500
        const val CLOSE_APPROACH_HIGHWAY_FEET: Int = 1_320 // 0.25 mi
        const val CLOSE_APPROACH_SURFACE_METERS: Int = 152 // ~500 ft
        const val CLOSE_APPROACH_HIGHWAY_METERS: Int = 402 // ~0.25 mi
        const val HIGHWAY_LANE_GUIDANCE_MAX_METERS: Int = 2_414 // 1.5 miles (7,920 ft)
        const val SURFACE_LANE_GUIDANCE_MAX_METERS: Int = 229 // 750 ft
        const val LANE_GUIDANCE_MAX_METERS: Int = SURFACE_LANE_GUIDANCE_MAX_METERS
        const val HDOP_ALTITUDE_GATE_MAX_ACCURACY_METERS: Float = 15.0f
        const val END_TRIP_PROGRESS_CLEARANCE_DP: Float = 8f
        const val ARRIVAL_BADGE_THRESHOLD_FEET: Int = 150
        const val SECONDARY_PILL_SUPPRESS_REMAINING_FEET: Int = 300
        const val FINAL_ARRIVAL_THEN_DEDUPE_MAX_FEET: Int = 500
        const val ETA_COLUMN_MIN_WIDTH_DP: Float = 116f
        const val ETA_COLUMN_COMPACT_MIN_WIDTH_DP: Float = 100f
        const val ETA_COLUMN_MAX_WIDTH_RATIO: Float = 0.56f
        const val ETA_COLUMN_COMPACT_MAX_WIDTH_RATIO: Float = 0.52f
        const val ETA_FIT_MIN_SP: Float = 7.0f
        const val ETA_FIT_COMPACT_MIN_SP: Float = 6.5f
        internal const val ETA_MONOSPACE_CHAR_WIDTH_RATIO: Float = 0.62f
        val NORMAL_TURN_CYAN_ARGB: Int = 0xFF00E5FF.toInt()      // #00E5FF
        val CLOSE_APPROACH_AMBER_ARGB: Int = 0xFFF59E0B.toInt() // #F59E0B
        private const val METERS_PER_MILE = 1609.344
        private const val FEET_PER_METER = 3.2808399

        /**
         * Pure-JVM helper computing the constrained `(outerBudgetPx, innerAvailPx)` pixel width
         * budget for [etaContainer] from parent width, incoming [MeasureSpec] mode/size, minimum
         * column width, and horizontal padding.
         *
         * Uses `minOf(specSizePx, maxEtaPx)` whenever [specMode] is constrained (`AT_MOST` or
         * `EXACTLY`) so inner text fitting never over-estimates available width and causes
         * right-aligned [etaView] text to clip on the left.
         */
        fun computeEtaColumnWidthBudgetPx(
            parentWidthPx: Int,
            specMode: Int,
            specSizePx: Int,
            minWidthPx: Int,
            horizontalPaddingPx: Int,
            isCompactLowDpi: Boolean = false
        ): Pair<Int, Int> {
            val maxRatio = if (isCompactLowDpi) {
                ETA_COLUMN_COMPACT_MAX_WIDTH_RATIO
            } else {
                ETA_COLUMN_MAX_WIDTH_RATIO
            }
            val rawMaxEtaPx = if (parentWidthPx > 0) {
                (parentWidthPx * maxRatio).roundToInt().coerceAtLeast(minWidthPx)
            } else {
                minWidthPx.coerceAtLeast(1)
            }
            val constrainedOuterPx = if (specMode != View.MeasureSpec.UNSPECIFIED && specSizePx > 0) {
                minOf(specSizePx, rawMaxEtaPx)
            } else {
                rawMaxEtaPx
            }.coerceAtLeast(1)
            val innerAvailPx = (constrainedOuterPx - horizontalPaddingPx.coerceAtLeast(0)).coerceAtLeast(1)
            return constrainedOuterPx to innerAvailPx
        }

        /**
         * Pure-JVM helper estimating effective monospace character units for ETA / distance strings,
         * accounting for the `0.85f` trailing `a`/`p` meridiem and wide EV `⚡` glyph.
         */
        fun estimateEtaMonospaceCharUnits(text: CharSequence): Float {
            val raw = text.toString()
            val len = raw.length
            var total = 0f
            for (i in 0 until len) {
                val ch = raw[i]
                val isTrailingMeridiem = (i == len - 1) && (ch == 'a' || ch == 'p') &&
                    len >= 2 && raw[i - 1].isDigit()
                total += when {
                    isTrailingMeridiem -> TimeDisplayFormatter.MERIDIEM_RELATIVE_SIZE
                    ch == '⚡' -> 1.15f
                    else -> 1.0f
                }
            }
            return total
        }

        /**
         * Pure-JVM single-line ETA text-size fitter returning the largest text size (in `sp`)
         * `<= baseSp * effectiveScale` (down to [minSp]) whose conservative monospace pixel width
         * fits strictly inside [availWidthPx] with zero left-clipping and zero ellipsis.
         */
        fun resolveFittedEtaTextSizeSp(
            text: CharSequence,
            baseSp: Float,
            availWidthPx: Int,
            density: Float = 1f,
            fontScale: Float = 1f,
            topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE,
            isCompactLowDpi: Boolean = false,
            minSp: Float = if (isCompactLowDpi) ETA_FIT_COMPACT_MIN_SP else ETA_FIT_MIN_SP
        ): Float {
            val effectiveScale = AutoHudTextFit.resolveEffectiveTopHudFontScale(
                topHudFontScale = topHudFontScale,
                isCompactLowDpi = isCompactLowDpi
            )
            val desiredSp = baseSp * effectiveScale
            if (text.isEmpty() || availWidthPx <= 0 || density <= 0f) return desiredSp
            val safeFontScale = fontScale.coerceAtLeast(0.5f)
            val pxPerSp = density * safeFontScale
            val safeMinSp = minSp.coerceAtLeast(1f).coerceAtMost(desiredSp)
            val charUnits = estimateEtaMonospaceCharUnits(text)
            if (charUnits <= 0f) return desiredSp
            val desiredWidthPx = charUnits * (desiredSp * pxPerSp) * ETA_MONOSPACE_CHAR_WIDTH_RATIO
            if (desiredWidthPx <= availWidthPx.toFloat()) {
                return desiredSp
            }
            return (desiredSp * (availWidthPx.toFloat() / desiredWidthPx) * 0.96f)
                .coerceIn(safeMinSp, desiredSp)
        }

        /**
         * Returns true when the active turn card represents an arrival state (`ARRIVE` within
         * `<= 150 ft` or explicit `"You have arrived"` instruction/road label) so the right-hand
         * estimate badge renders `"Arrived"` / `"0 min"` cleanly instead of `"1 min • 150 ft"`.
         */
        fun isArrivalBadgeState(step: NavStepPreview): Boolean {
            if (step.isRecalculating) return false
            val explicitArrivedLabel = step.instruction.contains("you have arrived", ignoreCase = true) ||
                step.roadName.contains("you have arrived", ignoreCase = true) ||
                step.instruction.trim().equals("Arrived", ignoreCase = true) ||
                step.roadName.trim().equals("Arrived", ignoreCase = true)
            if (!explicitArrivedLabel && step.maneuverDirection != ManeuverDirection.ARRIVE) return false
            val effectiveMeters = if (step.remainingMeters > 0) {
                maxOf(step.distanceMeters.coerceAtLeast(0), step.remainingMeters)
            } else {
                step.distanceMeters.coerceAtLeast(0)
            }
            val effectiveFeet = (effectiveMeters * FEET_PER_METER).roundToInt()
            return effectiveFeet <= ARRIVAL_BADGE_THRESHOLD_FEET
        }

        /**
         * Returns true when remaining distance to arrival is `< 300 ft`, suppressing redundant
         * inline action pills and cascading `NEXT`/`THEN` sub-pills so no `...` stub can render.
         */
        fun shouldSuppressSecondaryPillsForArrival(step: NavStepPreview): Boolean {
            if (step.isRecalculating) return false
            if (isArrivalBadgeState(step)) return true
            val isArriveStep = step.maneuverDirection == ManeuverDirection.ARRIVE
            val effectiveMeters = when {
                isArriveStep && step.remainingMeters > 0 && step.distanceMeters > 0 ->
                    minOf(step.distanceMeters, step.remainingMeters)
                step.remainingMeters > 0 -> step.remainingMeters
                isArriveStep -> step.distanceMeters.coerceAtLeast(0)
                else -> return false
            }
            val effectiveFeet = (effectiveMeters * FEET_PER_METER).roundToInt()
            return effectiveFeet < SECONDARY_PILL_SUPPRESS_REMAINING_FEET
        }

        /**
         * Returns true when the active maneuver is `ARRIVE` within `< 300 ft` so the right-hand
         * ETA readout uses compact single-line arrival copy (`Arrived` / `Arrival` + `< 1 min`).
         */
        fun isImminentArrivalWindow(step: NavStepPreview): Boolean {
            if (step.isRecalculating) return false
            if (isArrivalBadgeState(step)) return true
            if (step.maneuverDirection != ManeuverDirection.ARRIVE) return false
            val effectiveMeters = if (step.remainingMeters > 0) {
                minOf(step.distanceMeters.coerceAtLeast(0), step.remainingMeters)
            } else {
                step.distanceMeters.coerceAtLeast(0)
            }
            val effectiveFeet = (effectiveMeters * FEET_PER_METER).roundToInt()
            return effectiveFeet < SECONDARY_PILL_SUPPRESS_REMAINING_FEET
        }

        fun shouldShowForStep(step: NavStepPreview?): Boolean {
            if (step == null) return false
            if (step.isRecalculating) return true
            if (!step.maneuverDirection.isActionableTurn) return false
            return step.distanceMeters in 0..VISIBILITY_THRESHOLD_METERS
        }

        fun shouldShowForActiveRoute(step: NavStepPreview?): Boolean = step != null

        fun conciseActionBadgeLabel(direction: ManeuverDirection): String =
            TurnSubPillBinder.conciseActionBadgeLabel(direction)

        fun normalizeConciseActionLabel(rawLabel: String): String =
            TurnSubPillBinder.normalizeConciseActionLabel(rawLabel)

        fun formatGapDistance(distanceMeters: Int, useMetricUnits: Boolean = false): String =
            CascadingTurnPreviewEvaluator.formatGapDistance(distanceMeters, useMetricUnits)

        fun evaluateCascadingTurnHud(
            step: NavStepPreview?,
            hasActiveRoute: Boolean = step != null,
            drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            driverMode: DriverMode = DriverMode.STANDARD,
            settings: RadarHudSettings = RadarHudSettings(),
            highwayPrimaryGateMiles: Float = settings.tbtHighwayAdvanceMiles,
            cityPrimaryGateFeet: Int = settings.tbtSurfaceAdvanceFeet,
            activeRoutePlan: OpenRoutePlan? = null,
            activeRouteStepIndex: Int = 0
        ): CascadingTurnHudDecision = CascadingTurnPreviewEvaluator.evaluate(
            step = step,
            hasActiveRoute = hasActiveRoute,
            drivingEnvironmentMode = drivingEnvironmentMode,
            driverMode = driverMode,
            settings = settings,
            highwayPrimaryGateMiles = highwayPrimaryGateMiles,
            cityPrimaryGateFeet = cityPrimaryGateFeet,
            activeRoutePlan = activeRoutePlan,
            activeRouteStepIndex = activeRouteStepIndex
        )

        fun isHighwayTurnPreviewContext(
            navState: ActiveNavigationState,
            drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY
        ): Boolean = CascadingTurnPreviewEvaluator.isHighwayTurnPreviewContext(
            navState = navState,
            drivingEnvironmentMode = drivingEnvironmentMode
        )

        fun shouldShowNextTurnPreview(
            distanceToNextStepMeters: Int,
            isHighwayContext: Boolean,
            driverMode: DriverMode = DriverMode.STANDARD,
            settings: RadarHudSettings = RadarHudSettings()
        ): Boolean = CascadingTurnPreviewEvaluator.shouldShowNextTurnPreview(
            distanceToNextStepMeters = distanceToNextStepMeters,
            isHighwayContext = isHighwayContext,
            driverMode = driverMode,
            settings = settings
        )

        fun shouldShowThenTurnPreview(
            isNextVisible: Boolean,
            isCompactViewport: Boolean,
            stepToStepGapMeters: Int,
            isHighwayContext: Boolean,
            driverMode: DriverMode = DriverMode.STANDARD,
            settings: RadarHudSettings = RadarHudSettings()
        ): Boolean = CascadingTurnPreviewEvaluator.shouldShowThenTurnPreview(
            isNextVisible = isNextVisible,
            isCompactViewport = isCompactViewport,
            stepToStepGapMeters = stepToStepGapMeters,
            isHighwayContext = isHighwayContext,
            driverMode = driverMode,
            settings = settings
        )

        fun laneGuidanceThresholdMeters(
            isHighwayRoad: Boolean,
            highwayAdvanceMiles: Float = 1.5f,
            surfaceAdvanceFeet: Int = 750
        ): Int {
            return if (isHighwayRoad) {
                (highwayAdvanceMiles.coerceIn(0.5f, 3.0f) * METERS_PER_MILE).roundToInt()
            } else {
                (surfaceAdvanceFeet.coerceIn(300, 1500) / FEET_PER_METER).roundToInt()
            }
        }

        fun shouldShowLaneGuidance(
            step: NavStepPreview?,
            highwayAdvanceMiles: Float = 1.5f,
            surfaceAdvanceFeet: Int = 750
        ): Boolean {
            if (step == null || step.isRecalculating) return false
            if (step.laneGuidance.isEmpty()) return false
            val maxMeters = laneGuidanceThresholdMeters(
                isHighwayRoad = step.isHighwayRoad,
                highwayAdvanceMiles = highwayAdvanceMiles,
                surfaceAdvanceFeet = surfaceAdvanceFeet
            )
            return step.distanceMeters in 0..maxMeters
        }

        fun formatCountdownDistance(distanceMeters: Int, useMetricUnits: Boolean = false): String =
            TurnSubPillBinder.formatCountdownDistance(distanceMeters, useMetricUnits)

        fun formatRemainingTripDistance(remainingMeters: Int, useMetricUnits: Boolean = false): String =
            TurnSubPillBinder.formatRemainingTripDistance(remainingMeters, useMetricUnits)

        /**
         * Returns true when the vehicle is inside the close-approach threshold:
         * `<= 500 ft` on surface streets or `<= 0.25 mi` (`1,320 ft`) on highways.
         */
        fun isCloseApproach(distanceMeters: Int, isHighwayRoad: Boolean = false): Boolean {
            val feet = (distanceMeters.coerceAtLeast(0) * FEET_PER_METER).roundToInt()
            val thresholdFeet = if (isHighwayRoad) CLOSE_APPROACH_HIGHWAY_FEET else CLOSE_APPROACH_SURFACE_FEET
            return feet <= thresholdFeet
        }

        fun isImminent(distanceMeters: Int, isHighwayRoad: Boolean = false): Boolean =
            isCloseApproach(distanceMeters, isHighwayRoad)

        /**
         * Computes the remaining leg progress fraction shrinking proportionally from `1.0f` (`100%`)
         * at the start of the leg down to `0.0f` (`0%`) at the maneuver (`remainingMeters == 0`).
         */
        fun computeRemainingLegProgress(remainingMeters: Int, initialStepMeters: Int): Float {
            val rem = remainingMeters.coerceAtLeast(0)
            if (rem == 0) return 0f
            val baseline = when {
                initialStepMeters > 0 -> maxOf(initialStepMeters, rem)
                else -> maxOf(rem, 400)
            }
            return (rem.toFloat() / baseline.toFloat()).coerceIn(0f, 1f)
        }

        fun resolveUnifiedFreeDriveAltitudeMeters(
            barometerFilteredAltitudeMeters: Double?,
            isBarometerAltitudeLocked: Boolean = barometerFilteredAltitudeMeters != null,
            rawLocationAltitudeMeters: Double? = null,
            freeDriveLocationAltitudeFeet: Int? = null,
            gpsAccuracyMeters: Float? = null
        ): Double? = TurnSubPillBinder.resolveUnifiedFreeDriveAltitudeMeters(
            barometerFilteredAltitudeMeters = barometerFilteredAltitudeMeters,
            isBarometerAltitudeLocked = isBarometerAltitudeLocked,
            rawLocationAltitudeMeters = rawLocationAltitudeMeters,
            freeDriveLocationAltitudeFeet = freeDriveLocationAltitudeFeet,
            gpsAccuracyMeters = gpsAccuracyMeters
        )

        fun formatFreeDriveAltitude(
            altitudeMeters: Double?,
            gpsAccuracyMeters: Float?,
            useMetricUnits: Boolean = false,
            isBarometerAltitudeLocked: Boolean = false
        ): String = TurnSubPillBinder.formatFreeDriveAltitude(
            altitudeMeters = altitudeMeters,
            gpsAccuracyMeters = gpsAccuracyMeters,
            useMetricUnits = useMetricUnits,
            isBarometerAltitudeLocked = isBarometerAltitudeLocked
        )

        fun formatFreeDriveAmbientTemp(
            ambientWeather: AmbientWeatherSnapshot?,
            useMetricUnits: Boolean = false
        ): String = TurnSubPillBinder.formatFreeDriveAmbientTemp(ambientWeather, useMetricUnits)

        fun formatFreeDriveEvTelemetry(
            evTelemetry: EvTelemetryState?,
            useMetricUnits: Boolean = false,
            nowMs: Long = System.currentTimeMillis()
        ): String = TurnSubPillBinder.formatFreeDriveEvTelemetry(
            evTelemetry = evTelemetry,
            useMetricUnits = useMetricUnits,
            nowMs = nowMs
        )

        fun resolveFreeDriveEvAlertTier(
            evTelemetry: EvTelemetryState?,
            useMetricUnits: Boolean = false,
            isLowEnergy: Boolean = false
        ): EvRangeAlertTier = TurnSubPillBinder.resolveFreeDriveEvAlertTier(
            evTelemetry = evTelemetry,
            useMetricUnits = useMetricUnits,
            isLowEnergy = isLowEnergy
        )

        /**
         * Normalizes EV efficiency summary prefixes to compact title case (`Avg 3.6 • Ins 3.7`),
         * replacing uppercase `AVG` / `INS` or colon-delimited `Avg:` / `Ins:` labels while
         * preserving existing EV numeric and unit formatting (`mi/kWh`, `km/kWh`, etc.).
         */
        fun normalizeTitleCaseEvEfficiencyLabel(raw: String): String {
            if (raw.isBlank()) return ""
            return raw
                .replace(Regex("""\bAVG\s*:?\s*""", RegexOption.IGNORE_CASE), "Avg ")
                .replace(Regex("""\bINS\s*:?\s*""", RegexOption.IGNORE_CASE), "Ins ")
                .replace(Regex("""\s{2,}"""), " ")
                .trim()
        }

        /**
         * Pure-JVM formatter for the compact active-trip ETA Line 1 (`15m • 6:54a` or `15m • 06:54`).
         */
        fun formatActiveTripEtaLine1Plain(
            remainingSeconds: Int,
            remainingMeters: Int,
            use24HourTime: Boolean,
            nowEpochMillis: Long = System.currentTimeMillis(),
            zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault()
        ): String {
            val clampedSec = EtaStabilizer.clampRemainingSeconds(
                remainingSeconds = remainingSeconds,
                remainingMeters = remainingMeters.toDouble()
            ).toLong()
            val arrivalEpochMs = TimeDisplayFormatter.resolveArrivalEpochMillis(
                durationSeconds = clampedSec,
                nowEpochMillis = nowEpochMillis
            )
            return TimeDisplayFormatter.formatEtaDurationAndClockPlain(
                durationSeconds = clampedSec,
                arrivalEpochMillis = arrivalEpochMs,
                use24HourTime = use24HourTime,
                zoneId = zoneId
            )
        }

        fun formatEvEfficiencySummary(
            evTelemetry: EvTelemetryState?,
            useMetricUnits: Boolean = false,
            nowMs: Long = System.currentTimeMillis(),
            efficiencyUnit: EvEfficiencyUnit = RadarAppState.resolveActiveEvEfficiencyUnit(useMetricUnits)
        ): String = normalizeTitleCaseEvEfficiencyLabel(
            TurnSubPillBinder.formatEvEfficiencySummary(
                evTelemetry = evTelemetry,
                useMetricUnits = useMetricUnits,
                nowMs = nowMs,
                efficiencyUnit = efficiencyUnit
            )
        )

        fun formatActiveTripArrivalEvPercent(
            evTelemetry: EvTelemetryState?,
            nowMs: Long = System.currentTimeMillis(),
            useMetricUnits: Boolean = false
        ): String = TurnSubPillBinder.formatActiveTripArrivalEvPercent(
            evTelemetry = evTelemetry,
            nowMs = nowMs,
            useMetricUnits = useMetricUnits
        )

        fun resolveArrivalEvAlertTier(evTelemetry: EvTelemetryState?): EvRangeAlertTier =
            TurnSubPillBinder.resolveArrivalEvAlertTier(evTelemetry)

        fun resolveEvTintColorArgb(
            tier: EvRangeAlertTier,
            isNight: Boolean,
            isBandit: Boolean = false
        ): Int = TurnSubPillBinder.resolveEvTintColorArgb(tier, isNight, isBandit)

        /**
         * Returns true when the Free-Drive Status Card should preserve leading street house
         * numbers (`<= 5.0 mph` stationary/crawl or non-finite speed), and false when cruising
         * above [minMovingStripSpeedMph] so moving Free-Drive road titles strip leading parcel
         * building numbers while preserving route numbers and shields.
         */
        fun shouldPreserveFreeDriveHouseNumber(
            speedMph: Double,
            minMovingStripSpeedMph: Double = AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH
        ): Boolean = !speedMph.isFinite() || speedMph <= minMovingStripSpeedMph

        internal fun normalizeRoadKey(raw: String?): String =
            TurnManeuverArrowRenderer.normalizeRoadKey(raw)

        fun deduplicateRoadDisplay(raw: String?): String =
            TurnManeuverArrowRenderer.deduplicateRoadDisplay(raw)

        fun isDuplicateRoadName(primaryRoad: String?, secondaryRoad: String?): Boolean =
            TurnManeuverArrowRenderer.isDuplicateRoadName(primaryRoad, secondaryRoad)

        /**
         * Pure-JVM predicate returning `true` when `THEN` is the final arrival step (`<= 500 ft`)
         * on the exact same normalized street already shown in `NEXT`.
         */
        fun isFinalArrivalThenSameStreetEcho(
            nextRoadOrExitText: String?,
            thenRoadName: String?,
            thenInstruction: String? = null,
            thenManeuverDirection: ManeuverDirection = ManeuverDirection.ARRIVE,
            thenDistanceMeters: Int,
            isFinalStep: Boolean = true,
            maxArrivalFeet: Int = FINAL_ARRIVAL_THEN_DEDUPE_MAX_FEET
        ): Boolean = TurnSubPillBinder.isFinalArrivalThenSameStreetEcho(
            nextRoadOrExitText = nextRoadOrExitText,
            thenRoadName = thenRoadName,
            thenInstruction = thenInstruction,
            thenManeuverDirection = thenManeuverDirection,
            thenDistanceMeters = thenDistanceMeters,
            isFinalStep = isFinalStep,
            maxArrivalFeet = maxArrivalFeet
        )

        /**
         * Pure-JVM formatter resolving a clean destination arrival label (`"Destination"` or
         * distinct non-street POI/Favorite title) for `THEN` when a `<= 500 ft` final arrival step
         * lands on the exact same normalized street already displayed in `NEXT`.
         */
        fun formatFinalArrivalThenDestinationLabel(
            nextRoadOrExitText: String?,
            thenRoadName: String?,
            thenInstruction: String? = null,
            destinationName: String? = null,
            primaryRoadOrExitText: String? = null
        ): String = TurnSubPillBinder.resolveFinalArrivalThenLabel(
            nextRoadOrExitText = nextRoadOrExitText,
            thenRoadName = thenRoadName,
            thenInstruction = thenInstruction,
            destinationName = destinationName,
            primaryRoadOrExitText = primaryRoadOrExitText
        )

        /**
         * Pure-JVM final-approach current-road selector preserving exact house-number arrival holds
         * (e.g., `"18 Vermont Ave"`): never allows an unnumbered fallback snap (`"Vermont Ave"`)
         * to overwrite a house-numbered [navCurrentRoad], while still promoting a house-numbered
         * [fallbackCurrentRoadName] on the destination street when [navCurrentRoad] is unnumbered.
         */
        fun resolveArrivalAwareCurrentRoadRaw(
            navCurrentRoad: String?,
            fallbackCurrentRoadName: String?,
            navState: ActiveNavigationState,
            stepRoadFallback: String = ""
        ): String {
            val cleanNavRoad = navCurrentRoad?.trim().orEmpty()
            val cleanFallback = fallbackCurrentRoadName?.trim().orEmpty()
            val navOnFinalDestStreet = cleanNavRoad.isNotEmpty() &&
                AddressDisplayFormatter.isOnFinalApproachDestinationStreet(cleanNavRoad, navState)
            val fallbackOnFinalDestStreet = cleanFallback.isNotEmpty() &&
                AddressDisplayFormatter.isOnFinalApproachDestinationStreet(cleanFallback, navState)
            val navHasHouse = cleanNavRoad.isNotEmpty() && AddressDisplayFormatter.hasLeadingHouseNumber(cleanNavRoad)
            val fallbackHasHouse = cleanFallback.isNotEmpty() && AddressDisplayFormatter.hasLeadingHouseNumber(cleanFallback)

            return when {
                navOnFinalDestStreet && navHasHouse && (!fallbackOnFinalDestStreet || !fallbackHasHouse) ->
                    cleanNavRoad
                fallbackOnFinalDestStreet && (fallbackHasHouse || !navOnFinalDestStreet) ->
                    cleanFallback
                cleanNavRoad.isNotEmpty() -> cleanNavRoad
                cleanFallback.isNotEmpty() -> cleanFallback
                else -> stepRoadFallback.trim()
            }
        }

        /**
         * Pure-JVM guard preserving exact house-number arrival holds (e.g., `"18 Vermont Ave"`)
         * on the Primary Turn Card's top target row during [ManeuverDirection.ARRIVE] maneuvers,
         * while continuing to strip parcel building numbers on en-route turn steps.
         */
        fun shouldPreservePrimaryManeuverHouseNumber(
            maneuverDirection: ManeuverDirection,
            rawRoadText: String?,
            preserveCurrentRoadHouseNumber: Boolean = false
        ): Boolean {
            if (maneuverDirection != ManeuverDirection.ARRIVE) {
                return false
            }
            return TurnSubPillBinder.shouldPreserveSubPillArrivalHouseNumber(
                maneuverDirection = maneuverDirection,
                rawTargetText = rawRoadText
            )
        }

        internal fun normalizePersistentCurrentRoadCandidate(
            candidate: String?,
            preserveHouseNumber: Boolean
        ): String {
            val rawTrimmed = candidate?.trim().orEmpty()
            if (rawTrimmed.isEmpty()) return ""
            if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(rawTrimmed)) {
                return rawTrimmed
            }
            val base = if (preserveHouseNumber) {
                AddressDisplayFormatter.normalizeTriStateRoadName(rawTrimmed)
            } else {
                AddressDisplayFormatter.stripHouseNumber(rawTrimmed)
            }
            val deduped = deduplicateRoadDisplay(base)
            return deduped
                .ifBlank { base.trim() }
                .ifBlank { AddressDisplayFormatter.normalizeTriStateRoadName(rawTrimmed).trim() }
                .ifBlank { rawTrimmed }
        }

        /**
         * Pure-JVM persistent current-street resolver for the bottom bar of [TurnManeuverHudView]:
         * - Never drops or hides a non-blank [currentRoadName] when it shares route/street tokens
         *   with or matches the primary maneuver (`NY-119 • Westchester Ave`, `CH-153 • Bryant Ave`, `I-287 E`).
         * - Preserves street-first ordering for local/state/county roads (`Westchester Ave • [NY] 119`,
         *   `Bryant Ave • [CH] 153`) while keeping Interstates/US Highways shield-first (`[I] 287 E`, `[US] 1`).
         * - Never returns a blank [FormattedRoadDisplay.plainText] when a current or fallback road exists.
         */
        fun resolvePersistentCurrentRoadDisplay(
            currentRoadName: String?,
            fallbackRoadName: String? = null,
            alwaysShowBelowProgressBar: Boolean = true,
            preserveHouseNumber: Boolean = false,
            supportsRouteShields: Boolean = true
        ): FormattedRoadDisplay? {
            val normalizedCurrent = normalizePersistentCurrentRoadCandidate(
                candidate = currentRoadName,
                preserveHouseNumber = preserveHouseNumber
            )
            val resolvedRaw = when {
                normalizedCurrent.isNotBlank() -> normalizedCurrent
                alwaysShowBelowProgressBar -> normalizePersistentCurrentRoadCandidate(
                    candidate = fallbackRoadName,
                    preserveHouseNumber = preserveHouseNumber
                )
                else -> ""
            }
            if (resolvedRaw.isBlank()) return null
            val formatted = UniversalRoadFormatter.formatRoad(
                raw = resolvedRaw,
                supportsRouteShields = supportsRouteShields,
                preserveHouseNumber = preserveHouseNumber
            )
            if (formatted.plainText.isNotBlank()) {
                return formatted
            }
            return FormattedRoadDisplay(
                plainText = resolvedRaw,
                tokens = listOf(RoadRenderToken.Text(resolvedRaw)),
                badges = emptyList()
            )
        }
    }

    internal val density = context.resources.displayMetrics.density
    internal fun dp(value: Float): Int = (value * density).roundToInt()

    internal val mainRow: LinearLayout
    internal val arrowColumn: LinearLayout
    internal val laneGuidanceStripView: LaneGuidanceStripView
    internal val arrowView: ManeuverArrowView
    internal val textColumn: LinearLayout
    internal val topRow: LinearLayout
    internal val distanceView: TextView
    internal val exitBadgeView: TextView
    internal val actionView: TextView
    internal val etaDividerView: View
    internal val etaContainer: LinearLayout
    internal val etaView: TextView
    internal val etaRemainingDistanceView: TextView
    internal val etaEvEfficiencyView: TextView
    internal val quickRerouteDeltaView: TextView
    internal val roadView: TextView
    internal val nowTravelingView: TextView
    internal val directionProgressBar: DirectionProgressBarView
    internal val footerRow: LinearLayout
    internal val footerLeftColumn: LinearLayout
    internal val currentRoadNameView: TextView
    internal val endTripButtonView: TextView

    // Free-Drive Status Card views (shown when no destination/route is active)
    internal val freeDriveContainer: LinearLayout
    internal val freeDriveTopRow: LinearLayout
    internal val freeDriveStreetView: TextView
    internal val freeDriveHeadingBadgeView: TextView
    internal val freeDriveCityStateView: TextView
    internal val freeDriveAltitudeWeatherView: TextView
    internal val freeDriveEvTelemetryView: TextView
    internal val freeDriveEvEfficiencyView: TextView

    internal var compactTopBarMode: Boolean = false
    internal var isCompactLowDpiMode: Boolean = false
    internal var topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE
    internal var freeDriveModeActive: Boolean = false
    val isCompactTopBarMode: Boolean get() = compactTopBarMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val currentTopHudFontScale: Float get() = topHudFontScale
    val isFreeDriveMode: Boolean get() = freeDriveModeActive

    internal val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16f).toFloat()
    }
    internal val exitBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    internal val actionBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    internal val etaBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }
    internal val endTripButtonDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }
    internal val freeDriveHeadingBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
    }

    internal var lastIsNight: Boolean? = null
    internal var lastIsBanditMode: Boolean? = null
    internal var lastIsImminent: Boolean = false
    internal var lastRecalculating: Boolean = false
    internal var lastDirection: ManeuverDirection = ManeuverDirection.STRAIGHT
    internal var lastFreeDriveEvTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL
    internal var lastArrivalEvTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL
    internal var lastEtaPrimaryBaseSp: Float = 19.5f
    internal var lastEtaRemainingBaseSp: Float = 12.5f
    internal var lastFreeDriveEvBaseSp: Float = 12.5f
    internal var lastFreeDriveEffBaseSp: Float = 12f
    internal var lastArrivalEvBaseSp: Float = 11.5f
    internal var lastQuickRerouteDeltaBaseSp: Float = 12.5f
    internal var lastRemainingBaseText: String = ""
    internal var lastInlineArrivalEvText: String = ""
    internal var lastArrivalEvColorArgb: Int = TurnSubPillBinder.EV_NORMAL_NIGHT_COLOR_ARGB
    private var thinNavCollapsedPillMode: Boolean = false
    private var wasThinNavLayoutCollapsed: Boolean = false
    private var quickRerouteDeltaLabel: String? = null
    @androidx.annotation.ColorInt
    private var quickRerouteDeltaColorOverrideArgb: Int? = null
    private var lastFullCardShowLanes: Boolean = false
    private var lastFullCardLanes: List<LaneGuidanceOption> = emptyList()
    private var lastFullCardShowExitBadge: Boolean = false
    private var lastFullCardShowActionBadge: Boolean = true
    private var lastFullCardHasEtaPrimary: Boolean = false
    private var lastFullCardHasEtaEvEfficiency: Boolean = false
    private var lastFullCardHasCurrentRoad: Boolean = false
    private var lastRenderedEtaPrimaryKey: String = ""
    private var lastRenderedEtaRemainingKey: String = ""
    private var lastAppliedEtaArrivalColor: Int = 0
    private val evFitMeasurePaint = TextPaint()
    private var isSatelliteHalo: Boolean = false
    private var lastRoadShieldRenderKey: String = ""
    private var lastCurrentRoadShieldRenderKey: String = ""
    private var lastFreeDriveStreetShieldRenderKey: String = ""
    private var lastRoadRawForShieldRebind: String = ""
    private var lastRoadPreserveHouse: Boolean = false
    private var lastCurrentRoadRawForShieldRebind: String = ""
    private var lastCurrentRoadPreserveHouse: Boolean = false
    private var lastFreeDriveRawForShieldRebind: String = ""
    private var lastRoadPlainText: String = ""
    private var lastCurrentRoadPlainText: String = ""
    private var lastFreeDriveStreetPlainText: String = ""

    val isSatelliteHaloEnabled: Boolean get() = isSatelliteHalo
    val isThinNavCollapsedPillMode: Boolean get() = thinNavCollapsedPillMode
    val quickRerouteDeltaText: String get() = quickRerouteDeltaView.text.toString()
    val isQuickRerouteDeltaVisible: Boolean
        get() = !freeDriveModeActive &&
            etaContainer.visibility == View.VISIBLE &&
            quickRerouteDeltaView.visibility == View.VISIBLE &&
            quickRerouteDeltaView.text.isNotEmpty()
    val quickRerouteDeltaTextColorArgb: Int get() = quickRerouteDeltaView.currentTextColor
    val distanceText: String get() = distanceView.text.toString()
    val exitBadgeText: String get() = exitBadgeView.text.toString()
    val isExitBadgeVisible: Boolean get() = exitBadgeView.visibility == View.VISIBLE
    val actionText: String get() = actionView.text.toString()
    val roadText: String get() = roadView.text.toString()
    val roadRenderedText: CharSequence get() = roadView.text
    val roadPlainText: String get() = lastRoadPlainText
    val currentRoadText: String get() = currentRoadNameView.text.toString()
    val currentRoadRenderedText: CharSequence get() = currentRoadNameView.text
    val currentRoadPlainText: String get() = lastCurrentRoadPlainText
    val isCurrentRoadVisible: Boolean get() = currentRoadNameView.visibility == View.VISIBLE
    val currentRoadTextSizeSp: Float
        get() {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f)
            return currentRoadNameView.textSize / (dm.density * fontScale)
        }
    val endTripButtonText: String get() = endTripButtonView.text.toString()
    val endTripButtonTextColor: Int get() = endTripButtonView.currentTextColor
    val isEndTripButtonVisible: Boolean
        get() = !freeDriveModeActive &&
            footerRow.visibility == View.VISIBLE &&
            endTripButtonView.visibility == View.VISIBLE

    val freeDriveStreetText: String get() = freeDriveStreetView.text.toString()
    val freeDriveStreetRenderedText: CharSequence get() = freeDriveStreetView.text
    val freeDriveStreetPlainText: String get() = lastFreeDriveStreetPlainText
    val freeDriveHeadingText: String get() = freeDriveHeadingBadgeView.text.toString()
    val freeDriveCityStateText: String get() = freeDriveCityStateView.text.toString()
    val freeDriveAltitudeWeatherText: String get() = freeDriveAltitudeWeatherView.text.toString()
    val freeDriveEvTelemetryText: String get() = freeDriveEvTelemetryView.text.toString()
    val isFreeDriveEvTelemetryVisible: Boolean
        get() = freeDriveModeActive && freeDriveEvTelemetryView.visibility == View.VISIBLE
    val freeDriveEvTelemetryTextColorArgb: Int get() = freeDriveEvTelemetryView.currentTextColor
    val freeDriveEvEfficiencyText: String get() = freeDriveEvEfficiencyView.text.toString()
    val isFreeDriveEvEfficiencyVisible: Boolean
        get() = freeDriveModeActive && freeDriveEvEfficiencyView.visibility == View.VISIBLE
    val freeDriveEvEfficiencyTextColorArgb: Int get() = freeDriveEvEfficiencyView.currentTextColor

    /**
     * Verifies after measure/layout that the horizontal maneuver progress bar terminates strictly
     * to the left of the END TRIP button with at least 8dp horizontal clearance without drawing
     * behind it.
     */
    fun isProgressBarLeftOfEndTrip(): Boolean {
        if (directionProgressBar.width <= 0 || endTripButtonView.width <= 0) return false
        val progressRightInFooter = footerLeftColumn.left + directionProgressBar.right
        val minClearancePx = dp(END_TRIP_PROGRESS_CLEARANCE_DP)
        return progressRightInFooter <= endTripButtonView.left - minClearancePx
    }

    val etaText: String get() = etaView.text.toString()
    val etaClockText: String get() = etaView.text.toString()
    val etaRemainingDistanceText: String get() = etaRemainingDistanceView.text.toString()
    val etaArrivalEvText: String get() = lastInlineArrivalEvText
    val isEtaArrivalEvVisible: Boolean
        get() = !freeDriveModeActive &&
            etaContainer.visibility == View.VISIBLE &&
            etaRemainingDistanceView.visibility == View.VISIBLE &&
            lastInlineArrivalEvText.isNotEmpty()
    val etaArrivalEvTextColorArgb: Int get() = lastArrivalEvColorArgb
    val etaEvEfficiencyText: String get() = etaEvEfficiencyView.text.toString()
    val isEtaEvEfficiencyVisible: Boolean
        get() = !freeDriveModeActive &&
            etaContainer.visibility == View.VISIBLE &&
            etaEvEfficiencyView.visibility == View.VISIBLE
    val etaEvEfficiencyTextColorArgb: Int get() = etaEvEfficiencyView.currentTextColor
    val etaTextSizeSp: Float
        get() {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f)
            return etaView.textSize / (dm.density * fontScale)
        }
    val isEtaBlockVisible: Boolean get() = !freeDriveModeActive && etaContainer.visibility == View.VISIBLE
    val isLaneGuidanceVisible: Boolean get() = !freeDriveModeActive && laneGuidanceStripView.visibility == View.VISIBLE
    val renderedLaneCount: Int get() = laneGuidanceStripView.laneCount
    val isMultiLaneTightPaddingActive: Boolean get() = isLaneGuidanceVisible && renderedLaneCount >= 4
    val nowTravelingText: String get() = nowTravelingView.text.toString()
    val progressFraction: Float get() = directionProgressBar.progress
    val activeArrowColorArgb: Int get() = arrowView.currentArrowColorArgb
    val activeProgressFillColorArgb: Int get() = directionProgressBar.currentFillColorArgb

    init {
        orientation = VERTICAL
        setPadding(dp(13f), dp(10f), dp(14f), dp(10f))
        elevation = dp(6f).toFloat()

        mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Left column: Lane-Choice Indicator strip directly ABOVE the enlarged main directional turn arrow
        arrowColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(10f)
            }
        }

        laneGuidanceStripView = LaneGuidanceStripView(context).apply {
            visibility = View.GONE
            setPadding(0, dp(2.5f), 0, 0)
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(28f)
            ).apply {
                topMargin = dp(2.5f)
                bottomMargin = dp(4f)
            }
        }

        arrowView = ManeuverArrowView(context).apply {
            layoutParams = LayoutParams(dp(50f), dp(50f))
        }

        arrowColumn.addView(laneGuidanceStripView)
        arrowColumn.addView(arrowView)

        textColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        distanceView = TextView(context).apply {
            text = "1.5 mi"
            textSize = 22f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            isSingleLine = true
            ellipsize = null
        }

        exitBadgeView = TextView(context).apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
            minWidth = dp(56f)
            minimumWidth = dp(56f)
            setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        actionView = TextView(context).apply {
            text = "RIGHT"
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(6f), dp(2.5f), dp(6f), dp(2.5f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        etaDividerView = View(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(dp(1f).coerceAtLeast(1), dp(40f)).apply {
                marginStart = dp(8f)
                marginEnd = dp(8f)
            }
        }

        etaView = object : TextView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                val availW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0 && text.isNotEmpty()) {
                    fitSingleLineEvTextView(this, lastEtaPrimaryBaseSp, availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            text = ""
            textSize = 19.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.END
            includeFontPadding = false
        }

        etaRemainingDistanceView = object : TextView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                val availW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0 && text.isNotEmpty()) {
                    fitSingleLineEvTextView(this, lastEtaRemainingBaseSp, availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(1.5f)
            }
        }

        etaEvEfficiencyView = object : TextView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                val availW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0 && text.isNotEmpty()) {
                    fitSingleLineEvTextView(this, lastArrivalEvBaseSp, availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            text = ""
            textSize = 11.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(1f)
            }
        }

        quickRerouteDeltaView = object : TextView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                val availW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0 && text.isNotEmpty()) {
                    fitSingleLineEvTextView(this, lastQuickRerouteDeltaBaseSp, availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            gravity = Gravity.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(1.5f)
            }
        }

        etaContainer = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val hasDeltaText = quickRerouteDeltaView.visibility == View.VISIBLE &&
                    quickRerouteDeltaView.text.isNotEmpty()
                val hasCompactEtaStack = etaView.text.isNotEmpty() ||
                    hasDeltaText ||
                    (etaRemainingDistanceView.visibility == View.VISIBLE &&
                        lastInlineArrivalEvText.isNotEmpty()) ||
                    (etaEvEfficiencyView.visibility == View.VISIBLE &&
                        etaEvEfficiencyView.text.isNotEmpty())
                val parentWidth = (parent as? View)?.let { p ->
                    val measured = p.measuredWidth
                    if (measured > 0) measured else MeasureSpec.getSize(widthMeasureSpec)
                } ?: MeasureSpec.getSize(widthMeasureSpec)
                if (hasCompactEtaStack && parentWidth > 0) {
                    val mode = MeasureSpec.getMode(widthMeasureSpec)
                    val specSize = MeasureSpec.getSize(widthMeasureSpec)
                    val (constrainedOuterPx, innerAvailW) = computeEtaColumnWidthBudgetPx(
                        parentWidthPx = parentWidth,
                        specMode = mode,
                        specSizePx = specSize,
                        minWidthPx = minimumWidth,
                        horizontalPaddingPx = paddingLeft + paddingRight,
                        isCompactLowDpi = isCompactLowDpiMode
                    )
                    val cappedSpec = when (mode) {
                        MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(constrainedOuterPx, MeasureSpec.EXACTLY)
                        MeasureSpec.AT_MOST -> MeasureSpec.makeMeasureSpec(constrainedOuterPx, MeasureSpec.AT_MOST)
                        else -> MeasureSpec.makeMeasureSpec(constrainedOuterPx, MeasureSpec.AT_MOST)
                    }
                    if (orientation == HORIZONTAL) {
                        val hasEtaPrimary = etaView.visibility == View.VISIBLE && etaView.text.isNotEmpty()
                        if (hasEtaPrimary && hasDeltaText) {
                            val deltaMarginPx = (quickRerouteDeltaView.layoutParams as? MarginLayoutParams)?.marginStart ?: 0
                            val deltaBudgetPx = ((innerAvailW - deltaMarginPx) * 0.42f).roundToInt().coerceAtLeast(1)
                            fitSingleLineEvTextView(quickRerouteDeltaView, lastQuickRerouteDeltaBaseSp, deltaBudgetPx)
                            val measuredDeltaPx = kotlin.math.ceil(
                                measureSingleLineCharSequenceWidthPx(quickRerouteDeltaView.paint, quickRerouteDeltaView.text).toDouble()
                            ).toInt().coerceAtMost(deltaBudgetPx)
                            val etaBudgetPx = (innerAvailW - measuredDeltaPx - deltaMarginPx).coerceAtLeast(1)
                            fitSingleLineEvTextView(etaView, lastEtaPrimaryBaseSp, etaBudgetPx)
                        } else if (hasEtaPrimary) {
                            fitSingleLineEvTextView(etaView, lastEtaPrimaryBaseSp, innerAvailW)
                        } else if (hasDeltaText) {
                            fitSingleLineEvTextView(quickRerouteDeltaView, lastQuickRerouteDeltaBaseSp, innerAvailW)
                        }
                    } else {
                        if (etaView.visibility == View.VISIBLE && etaView.text.isNotEmpty()) {
                            fitSingleLineEvTextView(etaView, lastEtaPrimaryBaseSp, innerAvailW)
                        }
                        if (etaRemainingDistanceView.visibility == View.VISIBLE && etaRemainingDistanceView.text.isNotEmpty()) {
                            fitSingleLineEvTextView(etaRemainingDistanceView, lastEtaRemainingBaseSp, innerAvailW)
                        }
                        if (etaEvEfficiencyView.visibility == View.VISIBLE && etaEvEfficiencyView.text.isNotEmpty()) {
                            fitSingleLineEvTextView(etaEvEfficiencyView, lastArrivalEvBaseSp, innerAvailW)
                        }
                        if (hasDeltaText) {
                            fitSingleLineEvTextView(quickRerouteDeltaView, lastQuickRerouteDeltaBaseSp, innerAvailW)
                        }
                    }
                    super.onMeasure(cappedSpec, heightMeasureSpec)
                } else {
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }
        }.apply {
            orientation = VERTICAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            minimumWidth = dp(ETA_COLUMN_MIN_WIDTH_DP)
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(etaView)
            addView(etaRemainingDistanceView)
            addView(etaEvEfficiencyView)
            addView(quickRerouteDeltaView)
        }

        roadView = TextView(context).apply {
            text = ""
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        nowTravelingView = TextView(context).apply {
            text = "Now traveling on route"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }

        directionProgressBar = DirectionProgressBarView(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(4f)
            ).apply {
                marginStart = dp(4f)
                marginEnd = 0
            }
        }

        footerRow = object : LinearLayout(context) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                if (endTripButtonView.visibility == View.VISIBLE && endTripButtonView.width > 0) {
                    val clearancePx = dp(END_TRIP_PROGRESS_CLEARANCE_DP)
                    val maxRightInFooter = (endTripButtonView.left - clearancePx).coerceAtLeast(0)
                    val progressLeftInFooter = footerLeftColumn.left + directionProgressBar.left
                    val maxBarWidth = (maxRightInFooter - progressLeftInFooter).coerceAtLeast(0)
                    if (directionProgressBar.width > maxBarWidth) {
                        val clampedLocalRight = directionProgressBar.left + maxBarWidth
                        directionProgressBar.layout(
                            directionProgressBar.left,
                            directionProgressBar.top,
                            clampedLocalRight,
                            directionProgressBar.bottom
                        )
                    }
                }
            }
        }.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        footerLeftColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = true
            clipToPadding = true
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(END_TRIP_PROGRESS_CLEARANCE_DP)
            }
        }

        currentRoadNameView = TextView(context).apply {
            text = ""
            textSize = 18.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(5f)
            }
        }

        footerLeftColumn.addView(directionProgressBar)
        footerLeftColumn.addView(currentRoadNameView)

        endTripButtonView = TextView(context).apply {
            text = "END TRIP"
            textSize = 13f
            letterSpacing = 0.04f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            minHeight = dp(48f)
            minWidth = dp(88f)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            contentDescription = "End trip early"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        footerRow.addView(footerLeftColumn)
        footerRow.addView(endTripButtonView)

        topRow.addView(distanceView)
        topRow.addView(exitBadgeView)
        topRow.addView(actionView)
        textColumn.addView(topRow)
        textColumn.addView(roadView)

        mainRow.addView(arrowColumn)
        mainRow.addView(textColumn)
        mainRow.addView(etaDividerView)
        mainRow.addView(etaContainer)

        // Free-Drive Status Card layout (mounted in the exact same top-left card footprint when !isActive)
        freeDriveContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        freeDriveTopRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        freeDriveStreetView = TextView(context).apply {
            text = "Acquiring Road..."
            textSize = 18.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            }
        }

        freeDriveHeadingBadgeView = TextView(context).apply {
            text = "N"
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            includeFontPadding = false
            minWidth = dp(36f)
            minimumWidth = dp(36f)
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            background = freeDriveHeadingBadgeDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        freeDriveTopRow.addView(freeDriveStreetView)
        freeDriveTopRow.addView(freeDriveHeadingBadgeView)

        freeDriveCityStateView = TextView(context).apply {
            text = ""
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3f)
            }
        }

        freeDriveAltitudeWeatherView = TextView(context).apply {
            text = "ALT --"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }

        freeDriveEvTelemetryView = object : TextView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                val availW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0 && text.isNotEmpty()) {
                    fitSingleLineEvTextView(this, lastFreeDriveEvBaseSp, availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3f)
            }
        }

        freeDriveEvEfficiencyView = object : TextView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(widthMeasureSpec)
                val availW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                if (mode != MeasureSpec.UNSPECIFIED && availW > 0 && text.isNotEmpty()) {
                    fitSingleLineEvTextView(this, lastFreeDriveEffBaseSp, availW)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            text = ""
            textSize = 12f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            isSingleLine = true
            ellipsize = null
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        freeDriveContainer.addView(freeDriveTopRow)
        freeDriveContainer.addView(freeDriveCityStateView)
        freeDriveContainer.addView(freeDriveAltitudeWeatherView)
        freeDriveContainer.addView(freeDriveEvTelemetryView)
        freeDriveContainer.addView(freeDriveEvEfficiencyView)

        background = cardBackgroundDrawable
        exitBadgeView.background = exitBadgeDrawable
        exitBadgeView.setTextColor(Color.WHITE)
        actionView.background = actionBadgeDrawable
        actionView.setTextColor(Color.WHITE)
        etaContainer.background = etaBadgeDrawable
        endTripButtonView.background = endTripButtonDrawable
        endTripButtonView.setTextColor(Color.WHITE)

        addView(mainRow)
        addView(nowTravelingView)
        addView(footerRow)
        addView(freeDriveContainer)

        TurnManeuverArrowRenderer.applyDensityTypographyAndPadding(this)
        applyEvHudTypography()
        applyStyling(isNight = true, imminent = false, recalculating = false)
    }

    /**
     * Enables compact/low-DPI 1.2x text enlargement with tightened 5-6dp card padding and
     * single-line auto-fit sizing so turn telemetry never clips on 800x480 SYNC 3 displays.
     */
    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        TurnManeuverArrowRenderer.applyDensityTypographyAndPadding(this)
        applyEvHudTypography()
        syncActiveNavCollapsedAndDeltaPresentation()
        invalidateAndRebindRoadShields()
    }

    /**
     * Applies user Top HUD Text Size preset (`1.0x`, `1.15x`, `1.30x`) to all typography inside
     * the top-left Primary Turn & Free-Drive Status Card.
     */
    fun setTopHudFontScale(scale: Float) {
        val snapped = com.example.state.TopHudFontScale.snap(scale)
        topHudFontScale = snapped
        TurnManeuverArrowRenderer.applyDensityTypographyAndPadding(this)
        applyEvHudTypography()
        syncActiveNavCollapsedAndDeltaPresentation()
        invalidateAndRebindRoadShields()
    }

    /**
     * Switches between the standalone vertical card layout and the slim side-by-side horizontal
     * top bar layout so Navigation and Driving Session share one compact top row without
     * obstructing the center of the portrait map.
     */
    fun setCompactTopBarMode(compact: Boolean) {
        compactTopBarMode = compact
        TurnManeuverArrowRenderer.applyDensityTypographyAndPadding(this)
        applyEvHudTypography()
        syncActiveNavCollapsedAndDeltaPresentation()
        invalidateAndRebindRoadShields()
    }

    /**
     * Toggles Compact Trip Pill (Thin Nav) 1-line collapsed pill presentation:
     * - When [collapsed] is `true`, collapses active navigation into a compact 1-line pill showing
     *   the maneuver arrow, countdown distance, target road/destination, and right-hand ETA/status
     *   badge while hiding secondary lines, exit/action sub-badges, lane strip, progress bar, and
     *   footer `END TRIP` row.
     * - When [collapsed] is `false`, restores the full multi-line Primary Turn Card immediately.
     */
    fun setThinNavCollapsedPillMode(collapsed: Boolean) {
        if (thinNavCollapsedPillMode == collapsed && wasThinNavLayoutCollapsed == collapsed) return
        thinNavCollapsedPillMode = collapsed
        syncActiveNavCollapsedAndDeltaPresentation()
    }

    /**
     * Updates the Quick Reroute ETA delta readout inside [etaContainer]:
     * - Shows [label] when non-blank and hides the delta readout when `null` or blank.
     * - Applies [overrideTextColorArgb] when non-null, or preserves the existing default neutral
     *   badge text color when [overrideTextColorArgb] is `null`.
     */
    fun setQuickRerouteDeltaDisplay(
        label: String?,
        @androidx.annotation.ColorInt overrideTextColorArgb: Int? = null
    ) {
        val normalizedLabel = label?.trim()?.takeIf { it.isNotEmpty() }
        if (quickRerouteDeltaLabel == normalizedLabel &&
            quickRerouteDeltaColorOverrideArgb == overrideTextColorArgb
        ) {
            return
        }
        quickRerouteDeltaLabel = normalizedLabel
        quickRerouteDeltaColorOverrideArgb = overrideTextColorArgb
        syncActiveNavCollapsedAndDeltaPresentation()
    }

    /**
     * Enables or disables high-contrast dark halos around inline highway/crossing route shields
     * when rendering over Satellite / aerial map tiles.
     */
    fun setSatelliteHaloEnabled(enabled: Boolean) {
        if (isSatelliteHalo == enabled) return
        isSatelliteHalo = enabled
        invalidateAndRebindRoadShields()
    }

    private fun invalidateAndRebindRoadShields() {
        lastRoadShieldRenderKey = ""
        lastCurrentRoadShieldRenderKey = ""
        lastFreeDriveStreetShieldRenderKey = ""
        if (lastRoadRawForShieldRebind.isNotEmpty() && !lastRecalculating) {
            val (formatted, key) = bindShieldedRoadTextView(
                textView = roadView,
                rawRoadText = lastRoadRawForShieldRebind,
                preserveHouseNumber = lastRoadPreserveHouse,
                lastKey = lastRoadShieldRenderKey
            )
            lastRoadPlainText = formatted.plainText
            lastRoadShieldRenderKey = key
        }
        if (lastCurrentRoadRawForShieldRebind.isNotEmpty() && currentRoadNameView.visibility == View.VISIBLE) {
            val (formatted, key) = bindShieldedRoadTextView(
                textView = currentRoadNameView,
                rawRoadText = lastCurrentRoadRawForShieldRebind,
                preserveHouseNumber = lastCurrentRoadPreserveHouse,
                lastKey = lastCurrentRoadShieldRenderKey
            )
            lastCurrentRoadPlainText = formatted.plainText
            lastCurrentRoadShieldRenderKey = key
        }
        if (lastFreeDriveRawForShieldRebind.isNotEmpty() && freeDriveModeActive) {
            val (formatted, key) = bindShieldedRoadTextView(
                textView = freeDriveStreetView,
                rawRoadText = lastFreeDriveRawForShieldRebind,
                preserveHouseNumber = shouldPreserveFreeDriveHouseNumber(RadarAppState.currentSpeedMph.value),
                lastKey = lastFreeDriveStreetShieldRenderKey
            )
            lastFreeDriveStreetPlainText = formatted.plainText
            lastFreeDriveStreetShieldRenderKey = key
        }
    }

    private fun bindShieldedRoadTextView(
        textView: TextView,
        rawRoadText: String,
        preserveHouseNumber: Boolean,
        lastKey: String
    ): Pair<FormattedRoadDisplay, String> {
        val rawFormatted = UniversalRoadFormatter.formatRoad(
            raw = rawRoadText,
            supportsRouteShields = true,
            preserveHouseNumber = preserveHouseNumber
        )
        val formatted = if (rawFormatted.plainText.isBlank() && rawRoadText.isNotBlank()) {
            val fallback = rawRoadText.trim()
            FormattedRoadDisplay(
                plainText = fallback,
                tokens = listOf(RoadRenderToken.Text(fallback)),
                badges = emptyList()
            )
        } else {
            rawFormatted
        }
        textView.isSingleLine = true
        textView.maxLines = 1
        textView.ellipsize = TextUtils.TruncateAt.END
        val textSizePx = textView.textSize.coerceAtLeast(12f)
        val renderKey = "${formatted.plainText}|${formatted.badges.size}|${isSatelliteHalo}|${preserveHouseNumber}|${textSizePx.roundToInt()}"
        if (renderKey != lastKey ||
            (textView.text.isEmpty() && formatted.plainText.isNotEmpty()) ||
            (formatted.badges.isNotEmpty() && textView.text !is Spanned)
        ) {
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
            textView.text = if (rendered.isEmpty() && formatted.plainText.isNotEmpty()) {
                formatted.plainText
            } else {
                rendered
            }
        }
        return formatted to renderKey
    }

    private fun measureSingleLineCharSequenceWidthPx(
        paint: TextPaint,
        text: CharSequence
    ): Float {
        val desired = Layout.getDesiredWidth(text, paint)
        if (desired.isFinite() && desired > 0f) return desired
        val plain = paint.measureText(text, 0, text.length)
        return if (plain.isFinite() && plain > 0f) plain else 0f
    }

    private fun fitSingleLineEvTextView(
        textView: TextView,
        baseSp: Float,
        availWidthPx: Int
    ) {
        val seq = textView.text
        if (seq.isNullOrEmpty() || availWidthPx <= 0) return
        val effectiveScale = AutoHudTextFit.resolveEffectiveTopHudFontScale(
            topHudFontScale = topHudFontScale,
            isCompactLowDpi = isCompactLowDpiMode
        )
        val desiredPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            baseSp * effectiveScale,
            resources.displayMetrics
        )
        val minSp = if (isCompactLowDpiMode) ETA_FIT_COMPACT_MIN_SP else ETA_FIT_MIN_SP
        val minPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            minSp,
            resources.displayMetrics
        ).coerceAtMost(desiredPx)
        evFitMeasurePaint.set(textView.paint)
        evFitMeasurePaint.textSize = desiredPx
        val maxWidthF = availWidthPx.toFloat()
        val measured = measureSingleLineCharSequenceWidthPx(evFitMeasurePaint, seq)
        val fittedPx = if (measured <= maxWidthF || measured <= 0f) {
            desiredPx
        } else {
            var candidate = (desiredPx * (maxWidthF / measured) * 0.97f).coerceIn(minPx, desiredPx)
            repeat(2) {
                evFitMeasurePaint.textSize = candidate
                val checkW = measureSingleLineCharSequenceWidthPx(evFitMeasurePaint, seq)
                if (checkW > maxWidthF && candidate > minPx) {
                    candidate = (candidate * (maxWidthF / checkW) * 0.96f).coerceIn(minPx, candidate)
                }
            }
            candidate
        }
        if (kotlin.math.abs(textView.textSize - fittedPx) > 0.4f) {
            textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, fittedPx)
        }
    }

    private fun applyEvHudTypography() {
        val etaPrimarySp = if (compactTopBarMode) 15f else 19.5f
        val etaRemainingSp = if (compactTopBarMode) 10.5f else 12.5f
        val freeDriveSp = if (compactTopBarMode) 11.5f else 12.5f
        val freeDriveEffSp = if (compactTopBarMode) 11f else 12f
        val arrivalSp = if (compactTopBarMode) 10.5f else 11.5f
        val deltaSp = if (compactTopBarMode) 11f else 12.5f
        lastEtaPrimaryBaseSp = etaPrimarySp
        lastEtaRemainingBaseSp = etaRemainingSp
        lastFreeDriveEvBaseSp = freeDriveSp
        lastFreeDriveEffBaseSp = freeDriveEffSp
        lastArrivalEvBaseSp = arrivalSp
        lastQuickRerouteDeltaBaseSp = deltaSp
        val etaHPadDp = when {
            compactTopBarMode && (isCompactLowDpiMode || isMultiLaneTightPaddingActive) -> 4f
            compactTopBarMode -> 5f
            isCompactLowDpiMode || isMultiLaneTightPaddingActive -> 5.5f
            else -> 7f
        }
        val etaVPadDp = if (compactTopBarMode) 2f else 3f
        etaContainer.setPadding(dp(etaHPadDp), dp(etaVPadDp), dp(etaHPadDp), dp(etaVPadDp))
        AutoHudTextFit.applyScaledSingleLineText(
            freeDriveEvTelemetryView,
            freeDriveSp,
            isCompactLowDpiMode,
            topHudFontScale = topHudFontScale
        )
        freeDriveEvTelemetryView.ellipsize = null
        AutoHudTextFit.applyScaledSingleLineText(
            freeDriveEvEfficiencyView,
            freeDriveEffSp,
            isCompactLowDpiMode,
            topHudFontScale = topHudFontScale
        )
        freeDriveEvEfficiencyView.ellipsize = null
        AutoHudTextFit.applyScaledSingleLineText(
            etaEvEfficiencyView,
            arrivalSp,
            isCompactLowDpiMode,
            topHudFontScale = topHudFontScale
        )
        etaEvEfficiencyView.ellipsize = null
        AutoHudTextFit.applyScaledSingleLineText(
            quickRerouteDeltaView,
            deltaSp,
            isCompactLowDpiMode,
            topHudFontScale = topHudFontScale
        )
        quickRerouteDeltaView.ellipsize = null
    }

    private fun renderEtaRemainingSummary(isNight: Boolean) {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        val arrivalColor = TurnSubPillBinder.resolveEvTintColorArgb(
            tier = lastArrivalEvTier,
            isNight = isNight,
            isBandit = isBandit
        )
        lastArrivalEvColorArgb = arrivalColor

        val combined = listOf(lastRemainingBaseText, lastInlineArrivalEvText)
            .filter { it.isNotBlank() }
            .joinToString(" • ")

        if (combined.isEmpty()) {
            lastRenderedEtaRemainingKey = ""
            lastAppliedEtaArrivalColor = 0
            if (etaRemainingDistanceView.text.isNotEmpty()) {
                etaRemainingDistanceView.text = ""
            }
            if (etaRemainingDistanceView.visibility != View.GONE) {
                etaRemainingDistanceView.visibility = View.GONE
            }
            return
        }

        if (lastInlineArrivalEvText.isEmpty()) {
            lastRenderedEtaRemainingKey = combined
            lastAppliedEtaArrivalColor = 0
            if (etaRemainingDistanceView.text.toString() != combined) {
                etaRemainingDistanceView.text = combined
            }
        } else if (
            lastRenderedEtaRemainingKey != combined ||
            lastAppliedEtaArrivalColor != arrivalColor ||
            etaRemainingDistanceView.text.toString() != combined
        ) {
            val spanned = SpannableStringBuilder(combined)
            val startIdx = combined.indexOf(lastInlineArrivalEvText)
            if (startIdx >= 0) {
                spanned.setSpan(
                    ForegroundColorSpan(arrivalColor),
                    startIdx,
                    startIdx + lastInlineArrivalEvText.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            lastRenderedEtaRemainingKey = combined
            lastAppliedEtaArrivalColor = arrivalColor
            etaRemainingDistanceView.text = spanned
        }

        if (etaRemainingDistanceView.visibility != View.VISIBLE) {
            etaRemainingDistanceView.visibility = View.VISIBLE
        }
    }

    private fun applyEvHudColors(isNight: Boolean) {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        val freeDriveColor = TurnSubPillBinder.resolveEvTintColorArgb(
            tier = lastFreeDriveEvTier,
            isNight = isNight,
            isBandit = isBandit
        )
        if (freeDriveEvTelemetryView.currentTextColor != freeDriveColor) {
            freeDriveEvTelemetryView.setTextColor(freeDriveColor)
        }
        val neutralEfficiencyColor = TurnSubPillBinder.resolveEvTintColorArgb(
            tier = EvRangeAlertTier.NORMAL,
            isNight = isNight,
            isBandit = isBandit
        )
        if (freeDriveEvEfficiencyView.currentTextColor != neutralEfficiencyColor) {
            freeDriveEvEfficiencyView.setTextColor(neutralEfficiencyColor)
        }
        if (etaEvEfficiencyView.currentTextColor != neutralEfficiencyColor) {
            etaEvEfficiencyView.setTextColor(neutralEfficiencyColor)
        }
        if (!freeDriveModeActive && etaContainer.visibility == View.VISIBLE) {
            if (!thinNavCollapsedPillMode) {
                renderEtaRemainingSummary(isNight)
            } else {
                lastArrivalEvColorArgb = TurnSubPillBinder.resolveEvTintColorArgb(
                    tier = lastArrivalEvTier,
                    isNight = isNight,
                    isBandit = isBandit
                )
            }
        } else {
            lastArrivalEvColorArgb = TurnSubPillBinder.resolveEvTintColorArgb(
                tier = lastArrivalEvTier,
                isNight = isNight,
                isBandit = isBandit
            )
        }
        applyQuickRerouteDeltaTextColor(isNight)
    }

    @androidx.annotation.ColorInt
    private fun resolveDefaultNeutralEtaBadgeTextColor(isNight: Boolean): Int {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        return when {
            isBandit -> Color.rgb(229, 216, 176)
            isNight -> Color.rgb(203, 213, 225)
            else -> Color.rgb(51, 65, 85)
        }
    }

    private fun applyQuickRerouteDeltaTextColor(isNight: Boolean) {
        val resolvedColor = quickRerouteDeltaColorOverrideArgb
            ?: resolveDefaultNeutralEtaBadgeTextColor(isNight)
        if (quickRerouteDeltaView.currentTextColor != resolvedColor) {
            quickRerouteDeltaView.setTextColor(resolvedColor)
        }
    }

    private fun syncActiveNavCollapsedAndDeltaPresentation() {
        val effectiveNight = lastIsNight ?: true
        val cleanDelta = quickRerouteDeltaLabel?.trim()?.takeIf { it.isNotEmpty() }
        applyQuickRerouteDeltaTextColor(effectiveNight)
        if (cleanDelta != null && !freeDriveModeActive) {
            if (quickRerouteDeltaView.text.toString() != cleanDelta) {
                quickRerouteDeltaView.text = cleanDelta
            }
            if (quickRerouteDeltaView.visibility != View.VISIBLE) {
                quickRerouteDeltaView.visibility = View.VISIBLE
            }
        } else {
            if (quickRerouteDeltaView.text.isNotEmpty()) {
                quickRerouteDeltaView.text = ""
            }
            if (quickRerouteDeltaView.visibility != View.GONE) {
                quickRerouteDeltaView.visibility = View.GONE
            }
        }

        if (freeDriveModeActive) {
            return
        }

        if (thinNavCollapsedPillMode) {
            wasThinNavLayoutCollapsed = true
            cardBackgroundDrawable.cornerRadius = dp(20f).toFloat()
            val hPadDp = if (isCompactLowDpiMode) 6f else 8.5f
            val vPadDp = if (isCompactLowDpiMode) 3.5f else 4.5f
            setPadding(dp(hPadDp), dp(vPadDp), dp(hPadDp), dp(vPadDp))

            if (laneGuidanceStripView.visibility != View.GONE) laneGuidanceStripView.visibility = View.GONE
            if (exitBadgeView.visibility != View.GONE) exitBadgeView.visibility = View.GONE
            if (actionView.visibility != View.GONE) actionView.visibility = View.GONE
            if (etaRemainingDistanceView.visibility != View.GONE) etaRemainingDistanceView.visibility = View.GONE
            if (etaEvEfficiencyView.visibility != View.GONE) etaEvEfficiencyView.visibility = View.GONE
            if (nowTravelingView.visibility != View.GONE) nowTravelingView.visibility = View.GONE
            if (currentRoadNameView.visibility != View.GONE) currentRoadNameView.visibility = View.GONE
            if (endTripButtonView.visibility != View.GONE) endTripButtonView.visibility = View.GONE
            if (footerRow.visibility != View.GONE) footerRow.visibility = View.GONE

            val pillArrowDp = (if (isCompactLowDpiMode) 26f else 28f) * (1f + (topHudFontScale - 1f) * 0.2f)
            (arrowColumn.layoutParams as? LayoutParams)?.marginEnd = dp(if (isCompactLowDpiMode) 4.5f else 6f)
            (arrowView.layoutParams as? LayoutParams)?.apply {
                width = dp(pillArrowDp)
                height = dp(pillArrowDp)
            }
            if (arrowView.visibility != View.VISIBLE) arrowView.visibility = View.VISIBLE

            if (textColumn.orientation != HORIZONTAL) textColumn.orientation = HORIZONTAL
            textColumn.gravity = Gravity.CENTER_VERTICAL
            (topRow.layoutParams as? LayoutParams)?.apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            (roadView.layoutParams as? LayoutParams)?.apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                weight = 1f
                topMargin = 0
                marginStart = dp(if (isCompactLowDpiMode) 5f else 7f)
            }
            if (distanceView.visibility != View.VISIBLE) distanceView.visibility = View.VISIBLE
            if (roadView.visibility != View.VISIBLE) roadView.visibility = View.VISIBLE

            if (etaContainer.orientation != HORIZONTAL) etaContainer.orientation = HORIZONTAL
            etaContainer.gravity = Gravity.END or Gravity.CENTER_VERTICAL
            etaContainer.minimumWidth = dp(if (isCompactLowDpiMode) 68f else 78f)
            etaContainer.minimumHeight = dp(24f)
            (etaDividerView.layoutParams as? LayoutParams)?.height = dp(22f)
            (quickRerouteDeltaView.layoutParams as? LayoutParams)?.apply {
                topMargin = 0
                marginStart = if (etaView.visibility == View.VISIBLE && etaView.text.isNotEmpty()) dp(5f) else 0
            }
            if (etaDividerView.visibility != View.VISIBLE) etaDividerView.visibility = View.VISIBLE
            if (etaContainer.visibility != View.VISIBLE) etaContainer.visibility = View.VISIBLE
            requestLayout()
            invalidate()
        } else {
            cardBackgroundDrawable.cornerRadius = dp(16f).toFloat()
            if (wasThinNavLayoutCollapsed) {
                wasThinNavLayoutCollapsed = false
                textColumn.orientation = VERTICAL
                textColumn.gravity = Gravity.NO_GRAVITY
                (topRow.layoutParams as? LayoutParams)?.apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                }
                (roadView.layoutParams as? LayoutParams)?.apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    weight = 0f
                    topMargin = dp(2f)
                    marginStart = 0
                }
                etaContainer.orientation = VERTICAL
                etaContainer.gravity = Gravity.END or Gravity.CENTER_VERTICAL
                etaContainer.minimumHeight = 0

                if (lastFullCardShowLanes) {
                    laneGuidanceStripView.updateLanes(
                        lanes = lastFullCardLanes,
                        isNight = effectiveNight,
                        imminent = lastIsImminent
                    )
                    if (laneGuidanceStripView.visibility != View.VISIBLE) {
                        laneGuidanceStripView.visibility = View.VISIBLE
                    }
                } else if (laneGuidanceStripView.visibility != View.GONE) {
                    laneGuidanceStripView.visibility = View.GONE
                }
                val exitVis = if (lastFullCardShowExitBadge && exitBadgeView.text.isNotEmpty()) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
                if (exitBadgeView.visibility != exitVis) exitBadgeView.visibility = exitVis

                val actionVis = if (lastFullCardShowActionBadge && actionView.text.isNotEmpty()) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
                if (actionView.visibility != actionVis) actionView.visibility = actionVis

                if (footerRow.visibility != View.VISIBLE) footerRow.visibility = View.VISIBLE
                if (endTripButtonView.visibility != View.VISIBLE) endTripButtonView.visibility = View.VISIBLE

                val roadBottomVis = if (lastFullCardHasCurrentRoad && lastCurrentRoadRawForShieldRebind.isNotEmpty()) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
                if (currentRoadNameView.visibility != roadBottomVis) {
                    currentRoadNameView.visibility = roadBottomVis
                }

                if (lastFullCardHasEtaPrimary) {
                    renderEtaRemainingSummary(effectiveNight)
                    val evEffVis = if (lastFullCardHasEtaEvEfficiency && etaEvEfficiencyView.text.isNotEmpty()) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
                    if (etaEvEfficiencyView.visibility != evEffVis) {
                        etaEvEfficiencyView.visibility = evEffVis
                    }
                } else {
                    if (etaRemainingDistanceView.visibility != View.GONE) {
                        etaRemainingDistanceView.visibility = View.GONE
                    }
                    if (etaEvEfficiencyView.visibility != View.GONE) {
                        etaEvEfficiencyView.visibility = View.GONE
                    }
                }

                TurnManeuverArrowRenderer.applyDensityTypographyAndPadding(this)
                applyEvHudTypography()
            }

            val hasUpperEtaRows = etaView.text.isNotEmpty() ||
                etaRemainingDistanceView.visibility == View.VISIBLE ||
                etaEvEfficiencyView.visibility == View.VISIBLE
            (quickRerouteDeltaView.layoutParams as? LayoutParams)?.apply {
                topMargin = if (hasUpperEtaRows) dp(1.5f) else 0
                marginStart = 0
            }
            val showEtaBox = lastFullCardHasEtaPrimary || etaView.text.isNotEmpty() || cleanDelta != null
            val targetEtaVis = if (showEtaBox) View.VISIBLE else View.GONE
            if (etaContainer.visibility != targetEtaVis) etaContainer.visibility = targetEtaVis
            if (etaDividerView.visibility != targetEtaVis) etaDividerView.visibility = targetEtaVis
            requestLayout()
            invalidate()
        }
    }

    private fun setFreeDriveLayoutVisible(freeDrive: Boolean) {
        freeDriveModeActive = freeDrive
        val activeMainVis = if (freeDrive) View.GONE else View.VISIBLE
        val activeFooterVis = if (freeDrive || thinNavCollapsedPillMode) View.GONE else View.VISIBLE
        if (mainRow.visibility != activeMainVis) mainRow.visibility = activeMainVis
        if (footerRow.visibility != activeFooterVis) footerRow.visibility = activeFooterVis
        val freeDriveVis = if (freeDrive) View.VISIBLE else View.GONE
        if (freeDriveContainer.visibility != freeDriveVis) freeDriveContainer.visibility = freeDriveVis
    }

    /**
     * Binds the Primary Top-Left Card directly to the immutable [ActiveNavigationState] when a
     * route is active, or transitions cleanly into the **Free-Drive Status Card** when no
     * destination is active (`!navState.isActive`).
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
        evTelemetry: EvTelemetryState? = null,
        use24HourTime: Boolean = RadarAppState.settings.value.use24HourTime,
        isSatelliteHalo: Boolean = this.isSatelliteHalo
    ) {
        this.isSatelliteHalo = isSatelliteHalo
        if (!navState.isActive) {
            val street = navState.currentRoad.ifBlank { fallbackCurrentRoadName.orEmpty() }
            updateFreeDriveStatus(
                streetName = street,
                cityState = freeDriveCityState,
                bearingDeg = bearingDeg,
                altitudeMeters = altitudeMeters,
                gpsAccuracyMeters = gpsAccuracyMeters,
                ambientWeather = ambientWeather,
                useMetricUnits = useMetricUnits,
                isNight = isNight,
                evTelemetry = evTelemetry,
                isSatelliteHalo = isSatelliteHalo
            )
            return
        }

        val atomicPrimaryStep = navState.primaryStep
        val basePreview = navState.activeStepPreview ?: NavStepPreview(
            instruction = atomicPrimaryStep?.instruction ?: navState.destination?.name ?: "Proceed to route",
            roadName = atomicPrimaryStep?.roadName?.ifBlank { null }
                ?: navState.currentRoad.ifBlank { fallbackCurrentRoadName.orEmpty() },
            distanceMeters = navState.remainingManeuverDistanceMeters,
            remainingMeters = navState.destinationRemainingMeters,
            remainingSeconds = navState.destinationRemainingSeconds,
            maneuverDirection = atomicPrimaryStep?.maneuverDirection ?: ManeuverDirection.STRAIGHT,
            isRecalculating = navState.isRerouting,
            exitNumber = atomicPrimaryStep?.exitNumber,
            isHighwayRoad = atomicPrimaryStep?.isHighwayApproach ?: false
        )
        val activeStepPreview = if (!navState.isRerouting && atomicPrimaryStep != null) {
            basePreview.copy(
                instruction = atomicPrimaryStep.instruction.ifBlank { basePreview.instruction },
                roadName = atomicPrimaryStep.roadName.ifBlank { basePreview.roadName },
                distanceMeters = navState.remainingManeuverDistanceMeters,
                maneuverDirection = atomicPrimaryStep.maneuverDirection,
                exitNumber = atomicPrimaryStep.exitNumber ?: basePreview.exitNumber
            )
        } else {
            basePreview
        }
        val reconciledPrimaryRoadName = AddressDisplayFormatter.reconcileContinuationStepRoadCardinal(
            stepRoadRaw = activeStepPreview.roadName,
            maneuverDirection = activeStepPreview.maneuverDirection,
            outgoingBearingDeg = bearingDeg
        )
        val reconciledStepPreview = if (reconciledPrimaryRoadName != activeStepPreview.roadName) {
            activeStepPreview.copy(roadName = reconciledPrimaryRoadName)
        } else {
            activeStepPreview
        }
        val rawCurrentRoad = resolveArrivalAwareCurrentRoadRaw(
            navCurrentRoad = navState.currentRoad,
            fallbackCurrentRoadName = fallbackCurrentRoadName,
            navState = navState,
            stepRoadFallback = reconciledStepPreview.roadName.ifBlank { reconciledStepPreview.instruction }
        )
        val isFinalApproachHouseRoad = AddressDisplayFormatter.isOnFinalApproachDestinationStreet(
            currentRoadRaw = rawCurrentRoad,
            activeNavState = navState
        )
        val formattedCurrentRoad = AddressDisplayFormatter.formatCurrentRoadForDisplay(
            currentRoadRaw = rawCurrentRoad,
            activeNavState = navState,
            bearingDeg = bearingDeg,
            isWithinLockedFavoriteOrArrivalZone = isFinalApproachHouseRoad
        )
        updateManeuver(
            step = reconciledStepPreview,
            isNight = isNight,
            bearingDeg = bearingDeg,
            currentRoadName = formattedCurrentRoad,
            highwayAdvanceMiles = highwayAdvanceMiles,
            surfaceAdvanceFeet = surfaceAdvanceFeet,
            useMetricUnits = useMetricUnits,
            alwaysShowCurrentRoadBelowProgressBar = true,
            preserveCurrentRoadHouseNumber = isFinalApproachHouseRoad,
            evTelemetry = evTelemetry,
            use24HourTime = use24HourTime,
            isSatelliteHalo = isSatelliteHalo
        )
    }

    /**
     * Configures this card as the **Free-Drive Status Card** when no destination is active.
     */
    fun updateFreeDriveStatus(
        streetName: String?,
        cityState: String?,
        bearingDeg: Double?,
        altitudeMeters: Double?,
        gpsAccuracyMeters: Float?,
        ambientWeather: AmbientWeatherSnapshot? = null,
        useMetricUnits: Boolean = false,
        isNight: Boolean = true,
        evTelemetry: EvTelemetryState? = null,
        isSatelliteHalo: Boolean = this.isSatelliteHalo
    ) {
        this.isSatelliteHalo = isSatelliteHalo
        setFreeDriveLayoutVisible(true)

        val formattedFreeDriveRaw = AddressDisplayFormatter.formatFreeDriveStreetDisplay(
            streetRaw = streetName,
            bearingDeg = bearingDeg
        ).ifBlank { "Free Drive" }
        lastFreeDriveRawForShieldRebind = formattedFreeDriveRaw
        val (freeDriveDisplay, freeDriveKey) = bindShieldedRoadTextView(
            textView = freeDriveStreetView,
            rawRoadText = formattedFreeDriveRaw,
            preserveHouseNumber = shouldPreserveFreeDriveHouseNumber(RadarAppState.currentSpeedMph.value),
            lastKey = lastFreeDriveStreetShieldRenderKey
        )
        lastFreeDriveStreetShieldRenderKey = freeDriveKey
        val normalizedStreet = freeDriveDisplay.plainText.ifBlank { "Free Drive" }
        lastFreeDriveStreetPlainText = normalizedStreet

        val cardinal = DirectionProgressFormatter.cardinalDirectionFromBearing(bearingDeg) ?: "--"
        if (freeDriveHeadingBadgeView.text != cardinal) {
            freeDriveHeadingBadgeView.text = cardinal
        }

        val cleanCityState = cityState?.trim().orEmpty()
        if (cleanCityState.isNotEmpty()) {
            if (freeDriveCityStateView.text != cleanCityState) {
                freeDriveCityStateView.text = cleanCityState
            }
            if (freeDriveCityStateView.visibility != View.VISIBLE) {
                freeDriveCityStateView.visibility = View.VISIBLE
            }
        } else {
            if (freeDriveCityStateView.text.isNotEmpty()) {
                freeDriveCityStateView.text = ""
            }
            if (freeDriveCityStateView.visibility != View.GONE) {
                freeDriveCityStateView.visibility = View.GONE
            }
        }

        val liveGauge = com.example.state.RadarAppState.telemetryGaugeState.value
        val baroAltMeters = liveGauge.currentAltitudeMeters?.takeIf { it.isFinite() }
        val baroLocked = liveGauge.isAltitudeLocked && baroAltMeters != null
        val liveLoc = com.example.state.RadarAppState.currentLocation.value
        val effectiveAccuracyMeters = gpsAccuracyMeters
            ?: liveLoc?.takeIf { it.hasAccuracy() }?.accuracy
        val canonicalAltitudeMeters = altitudeMeters ?: resolveUnifiedFreeDriveAltitudeMeters(
            barometerFilteredAltitudeMeters = baroAltMeters,
            isBarometerAltitudeLocked = baroLocked,
            rawLocationAltitudeMeters = liveLoc?.let { com.example.service.MslAltitudeConverter.toMslAltitudeMeters(it) },
            freeDriveLocationAltitudeFeet = com.example.state.RadarAppState.freeDriveLocationInfo.value.altitudeFeet,
            gpsAccuracyMeters = effectiveAccuracyMeters
        )
        val altText = formatFreeDriveAltitude(
            altitudeMeters = canonicalAltitudeMeters,
            gpsAccuracyMeters = effectiveAccuracyMeters,
            useMetricUnits = useMetricUnits,
            isBarometerAltitudeLocked = baroLocked
        )
        val tempText = formatFreeDriveAmbientTemp(
            ambientWeather = ambientWeather,
            useMetricUnits = useMetricUnits
        )
        val telemetryLine = if (tempText.isNotEmpty()) "$altText • $tempText" else altText
        if (freeDriveAltitudeWeatherView.text != telemetryLine) {
            freeDriveAltitudeWeatherView.text = telemetryLine
        }

        val evLine = formatFreeDriveEvTelemetry(
            evTelemetry = evTelemetry,
            useMetricUnits = useMetricUnits
        )
        if (evLine.isNotEmpty()) {
            lastFreeDriveEvTier = resolveFreeDriveEvAlertTier(
                evTelemetry = evTelemetry,
                useMetricUnits = useMetricUnits
            )
            if (freeDriveEvTelemetryView.text != evLine) {
                freeDriveEvTelemetryView.text = evLine
            }
            if (freeDriveEvTelemetryView.visibility != View.VISIBLE) {
                freeDriveEvTelemetryView.visibility = View.VISIBLE
            }
        } else {
            lastFreeDriveEvTier = EvRangeAlertTier.NORMAL
            if (freeDriveEvTelemetryView.text.isNotEmpty()) {
                freeDriveEvTelemetryView.text = ""
            }
            if (freeDriveEvTelemetryView.visibility != View.GONE) {
                freeDriveEvTelemetryView.visibility = View.GONE
            }
        }
        val freeDriveEffLine = formatEvEfficiencySummary(
            evTelemetry = evTelemetry,
            useMetricUnits = useMetricUnits
        )
        if (freeDriveEffLine.isNotEmpty()) {
            if (freeDriveEvEfficiencyView.text != freeDriveEffLine) {
                freeDriveEvEfficiencyView.text = freeDriveEffLine
            }
            if (freeDriveEvEfficiencyView.visibility != View.VISIBLE) {
                freeDriveEvEfficiencyView.visibility = View.VISIBLE
            }
        } else {
            if (freeDriveEvEfficiencyView.text.isNotEmpty()) {
                freeDriveEvEfficiencyView.text = ""
            }
            if (freeDriveEvEfficiencyView.visibility != View.GONE) {
                freeDriveEvEfficiencyView.visibility = View.GONE
            }
        }
        lastArrivalEvTier = EvRangeAlertTier.NORMAL
        lastRemainingBaseText = ""
        lastInlineArrivalEvText = ""
        lastRenderedEtaPrimaryKey = ""
        lastRenderedEtaRemainingKey = ""
        lastAppliedEtaArrivalColor = 0
        if (etaEvEfficiencyView.text.isNotEmpty()) etaEvEfficiencyView.text = ""
        if (etaEvEfficiencyView.visibility != View.GONE) etaEvEfficiencyView.visibility = View.GONE

        val nextNowTraveling = DirectionProgressFormatter.formatNowTraveling(
            bearingDeg = bearingDeg,
            roadName = normalizedStreet
        )
        if (nowTravelingView.text != nextNowTraveling) {
            nowTravelingView.text = nextNowTraveling
        }

        applyStyling(isNight = isNight, imminent = false, recalculating = false, forceRefresh = true)
    }

    fun updateManeuver(
        step: NavStepPreview,
        isNight: Boolean,
        bearingDeg: Double? = null,
        currentRoadName: String? = null,
        highwayAdvanceMiles: Float = 1.5f,
        surfaceAdvanceFeet: Int = 750,
        useMetricUnits: Boolean = false,
        alwaysShowCurrentRoadBelowProgressBar: Boolean = false,
        preserveCurrentRoadHouseNumber: Boolean = false,
        evTelemetry: EvTelemetryState? = null,
        use24HourTime: Boolean = RadarAppState.settings.value.use24HourTime,
        isSatelliteHalo: Boolean = this.isSatelliteHalo
    ) {
        this.isSatelliteHalo = isSatelliteHalo
        setFreeDriveLayoutVisible(false)
        lastFreeDriveEvTier = EvRangeAlertTier.NORMAL
        if (freeDriveEvTelemetryView.text.isNotEmpty()) freeDriveEvTelemetryView.text = ""
        if (freeDriveEvTelemetryView.visibility != View.GONE) freeDriveEvTelemetryView.visibility = View.GONE
        if (freeDriveEvEfficiencyView.text.isNotEmpty()) freeDriveEvEfficiencyView.text = ""
        if (freeDriveEvEfficiencyView.visibility != View.GONE) freeDriveEvEfficiencyView.visibility = View.GONE
        if (endTripButtonView.visibility != View.VISIBLE) {
            endTripButtonView.visibility = View.VISIBLE
        }

        val isHighway = CascadingTurnPreviewEvaluator.isHighwayManeuverContext(step)
        val imminent = !step.isRecalculating && isCloseApproach(step.distanceMeters, isHighway)
        lastDirection = step.maneuverDirection
        arrowView.setDirection(step.maneuverDirection)

        val prevMultiLaneTight = isMultiLaneTightPaddingActive
        val showLanes = shouldShowLaneGuidance(
            step = step,
            highwayAdvanceMiles = highwayAdvanceMiles,
            surfaceAdvanceFeet = surfaceAdvanceFeet
        )
        lastFullCardShowLanes = showLanes
        lastFullCardLanes = if (showLanes) step.laneGuidance else emptyList()
        if (showLanes) {
            laneGuidanceStripView.updateLanes(
                lanes = step.laneGuidance,
                isNight = isNight,
                imminent = imminent
            )
            if (laneGuidanceStripView.visibility != View.VISIBLE) {
                laneGuidanceStripView.visibility = View.VISIBLE
            }
        } else if (laneGuidanceStripView.visibility != View.GONE) {
            laneGuidanceStripView.updateLanes(emptyList(), isNight = isNight, imminent = imminent)
            laneGuidanceStripView.visibility = View.GONE
        }
        if (prevMultiLaneTight != isMultiLaneTightPaddingActive) {
            TurnManeuverArrowRenderer.applyDensityTypographyAndPadding(this)
            applyEvHudTypography()
        }

        val displayExitNumber = TomTomRoutingClient.resolveDisplayExitNumber(
            strictExitNumber = step.exitNumber,
            maneuverRaw = step.maneuverDirection.name,
            message = step.instruction,
            instruction = step.instruction,
            roadName = step.roadName
        )
        TurnManeuverArrowRenderer.bindExitShieldBadge(
            exitBadgeView = exitBadgeView,
            rawExitNumber = displayExitNumber,
            isRecalculating = step.isRecalculating,
            compactTopBarMode = compactTopBarMode,
            isCompactLowDpiMode = isCompactLowDpiMode,
            density = density,
            topHudFontScale = topHudFontScale
        )
        lastFullCardShowExitBadge = !step.isRecalculating && !displayExitNumber.isNullOrBlank()

        val nextDistance: String
        val nextAction: String
        val nextRoad: String
        if (step.isRecalculating) {
            nextDistance = "REROUTE"
            nextAction = "UPDATING"
            nextRoad = "Calculating new route..."
            lastRoadRawForShieldRebind = ""
            lastRoadPreserveHouse = false
            lastRoadShieldRenderKey = ""
            lastRoadPlainText = nextRoad
            roadView.isSingleLine = true
            roadView.maxLines = 1
            roadView.ellipsize = TextUtils.TruncateAt.END
            if (roadView.text.toString() != nextRoad) roadView.text = nextRoad
        } else {
            nextDistance = formatCountdownDistance(step.distanceMeters, useMetricUnits)
            nextAction = normalizeConciseActionLabel(conciseActionBadgeLabel(step.maneuverDirection))
            val primaryText = CascadingTurnPreviewEvaluator.resolveCombinedStepRoadText(
                roadName = step.roadName,
                instruction = step.instruction
            )
            val exitStrippedPrimary = if (!displayExitNumber.isNullOrBlank()) {
                stripLeadingExitPrefixForPrimaryRoad(primaryText)
            } else {
                primaryText
            }
            val cleanedPrimaryRoad = AddressDisplayFormatter.stripDanglingManeuverPreposition(
                deduplicateRoadDisplay(exitStrippedPrimary)
            ).ifBlank {
                AddressDisplayFormatter.stripDanglingManeuverPreposition(
                    deduplicateRoadDisplay(primaryText)
                ).ifBlank { primaryText.trim() }
            }
            val primaryRoadForShields = if (!displayExitNumber.isNullOrBlank()) {
                stripLeadingExitPrefixForPrimaryRoad(cleanedPrimaryRoad)
            } else {
                cleanedPrimaryRoad
            }
            val preservePrimaryHouse = shouldPreservePrimaryManeuverHouseNumber(
                maneuverDirection = step.maneuverDirection,
                rawRoadText = primaryRoadForShields,
                preserveCurrentRoadHouseNumber = preserveCurrentRoadHouseNumber
            )
            lastRoadRawForShieldRebind = primaryRoadForShields
            lastRoadPreserveHouse = preservePrimaryHouse
            val (formattedPrimary, roadKey) = bindShieldedRoadTextView(
                textView = roadView,
                rawRoadText = primaryRoadForShields,
                preserveHouseNumber = preservePrimaryHouse,
                lastKey = lastRoadShieldRenderKey
            )
            lastRoadShieldRenderKey = roadKey
            nextRoad = formattedPrimary.plainText
            lastRoadPlainText = nextRoad
        }
        val suppressSecondaryPill = shouldSuppressSecondaryPillsForArrival(step)
        lastFullCardShowActionBadge = !suppressSecondaryPill
        if (distanceView.text != nextDistance) distanceView.text = nextDistance
        distanceView.ellipsize = null
        if (suppressSecondaryPill) {
            if (actionView.text.isNotEmpty()) actionView.text = ""
            if (actionView.visibility != View.GONE) actionView.visibility = View.GONE
        } else {
            if (actionView.text != nextAction) actionView.text = nextAction
            actionView.ellipsize = null
            if (actionView.visibility != View.VISIBLE) actionView.visibility = View.VISIBLE
        }

        val isArrivedBadgeState = isArrivalBadgeState(step)
        val isImminentArrival = isImminentArrivalWindow(step)
        val hasRemainingTrip = !step.isRecalculating && (step.remainingMeters > 0 || step.remainingSeconds > 0)
        val clampedRemainingSec = EtaStabilizer.clampRemainingSeconds(
            remainingSeconds = step.remainingSeconds,
            remainingMeters = step.remainingMeters.toDouble()
        ).toLong()
        val nextArrivalClock: CharSequence = when {
            isArrivedBadgeState -> "Arrived"
            isImminentArrival -> "Arrival"
            hasRemainingTrip -> TimeDisplayFormatter.formatEtaDurationAndClockSpannable(
                durationSeconds = clampedRemainingSec,
                use24HourTime = use24HourTime
            )
            else -> ""
        }
        val nextRemainingDist = if (!isArrivedBadgeState && !isImminentArrival && !step.isRecalculating && step.remainingMeters > 0) {
            formatRemainingTripDistance(step.remainingMeters, useMetricUnits)
        } else {
            ""
        }
        val nextRemainingSummary = when {
            isArrivedBadgeState -> "0 min"
            isImminentArrival -> "< 1 min"
            else -> nextRemainingDist
        }

        if (nextArrivalClock.isNotBlank()) {
            lastFullCardHasEtaPrimary = true
            etaView.ellipsize = null
            etaRemainingDistanceView.ellipsize = null
            val primaryRenderKey = "$use24HourTime:$nextArrivalClock"
            if (lastRenderedEtaPrimaryKey != primaryRenderKey || etaView.text.toString() != nextArrivalClock.toString()) {
                etaView.text = nextArrivalClock
                lastRenderedEtaPrimaryKey = primaryRenderKey
            }
            if (etaContainer.visibility != View.VISIBLE) etaContainer.visibility = View.VISIBLE
            if (etaDividerView.visibility != View.VISIBLE) etaDividerView.visibility = View.VISIBLE

            val arrivalEvText = if (!step.isRecalculating) {
                formatActiveTripArrivalEvPercent(
                    evTelemetry = evTelemetry,
                    useMetricUnits = useMetricUnits
                )
            } else {
                ""
            }
            val efficiencyEvText = if (!step.isRecalculating) {
                formatEvEfficiencySummary(
                    evTelemetry = evTelemetry,
                    useMetricUnits = useMetricUnits
                )
            } else {
                ""
            }
            lastArrivalEvTier = if (arrivalEvText.isNotEmpty()) {
                resolveArrivalEvAlertTier(evTelemetry)
            } else {
                EvRangeAlertTier.NORMAL
            }
            lastRemainingBaseText = nextRemainingSummary
            lastInlineArrivalEvText = arrivalEvText
            renderEtaRemainingSummary(isNight)

            if (efficiencyEvText.isNotEmpty()) {
                lastFullCardHasEtaEvEfficiency = true
                if (etaEvEfficiencyView.text != efficiencyEvText) {
                    etaEvEfficiencyView.text = efficiencyEvText
                }
                if (etaEvEfficiencyView.visibility != View.VISIBLE) {
                    etaEvEfficiencyView.visibility = View.VISIBLE
                }
            } else {
                lastFullCardHasEtaEvEfficiency = false
                if (etaEvEfficiencyView.text.isNotEmpty()) etaEvEfficiencyView.text = ""
                if (etaEvEfficiencyView.visibility != View.GONE) {
                    etaEvEfficiencyView.visibility = View.GONE
                }
            }
        } else {
            lastFullCardHasEtaPrimary = false
            lastFullCardHasEtaEvEfficiency = false
            lastArrivalEvTier = EvRangeAlertTier.NORMAL
            lastRemainingBaseText = ""
            lastInlineArrivalEvText = ""
            lastRenderedEtaPrimaryKey = ""
            lastRenderedEtaRemainingKey = ""
            lastAppliedEtaArrivalColor = 0
            if (etaView.text.isNotEmpty()) etaView.text = ""
            if (etaRemainingDistanceView.text.isNotEmpty()) etaRemainingDistanceView.text = ""
            if (etaRemainingDistanceView.visibility != View.GONE) etaRemainingDistanceView.visibility = View.GONE
            if (etaEvEfficiencyView.text.isNotEmpty()) etaEvEfficiencyView.text = ""
            if (etaEvEfficiencyView.visibility != View.GONE) etaEvEfficiencyView.visibility = View.GONE
            if (etaContainer.visibility != View.GONE) etaContainer.visibility = View.GONE
            if (etaDividerView.visibility != View.GONE) etaDividerView.visibility = View.GONE
        }

        val normalizedCurrentRoad = normalizePersistentCurrentRoadCandidate(
            candidate = currentRoadName,
            preserveHouseNumber = preserveCurrentRoadHouseNumber
        )
        val fallbackCurrentRoad = lastCurrentRoadRawForShieldRebind.ifBlank { lastRoadRawForShieldRebind }
        val persistentCurrentDisplay = resolvePersistentCurrentRoadDisplay(
            currentRoadName = currentRoadName,
            fallbackRoadName = fallbackCurrentRoad,
            alwaysShowBelowProgressBar = alwaysShowCurrentRoadBelowProgressBar,
            preserveHouseNumber = preserveCurrentRoadHouseNumber,
            supportsRouteShields = true
        )
        val currentRoadPlainPreview = persistentCurrentDisplay?.plainText.orEmpty()
        val roadForNowTraveling = currentRoadPlainPreview.takeIf { it.isNotBlank() }
            ?: nextRoad.takeIf { it.isNotBlank() }
        val nextNowTraveling = DirectionProgressFormatter.formatNowTraveling(
            bearingDeg = bearingDeg,
            roadName = roadForNowTraveling
        )
        if (nowTravelingView.text != nextNowTraveling) {
            nowTravelingView.text = nextNowTraveling
        }

        val bottomCurrentRoadRawToShow = when {
            normalizedCurrentRoad.isNotBlank() -> normalizedCurrentRoad
            persistentCurrentDisplay != null -> fallbackCurrentRoad.ifBlank { persistentCurrentDisplay.plainText }
                .takeIf { it.isNotBlank() }
            else -> null
        }

        if (bottomCurrentRoadRawToShow != null) {
            lastFullCardHasCurrentRoad = true
            lastCurrentRoadRawForShieldRebind = bottomCurrentRoadRawToShow
            lastCurrentRoadPreserveHouse = preserveCurrentRoadHouseNumber
            val (formattedCurrent, currentKey) = bindShieldedRoadTextView(
                textView = currentRoadNameView,
                rawRoadText = bottomCurrentRoadRawToShow,
                preserveHouseNumber = preserveCurrentRoadHouseNumber,
                lastKey = lastCurrentRoadShieldRenderKey
            )
            lastCurrentRoadShieldRenderKey = currentKey
            lastCurrentRoadPlainText = formattedCurrent.plainText
            if (currentRoadNameView.visibility != View.VISIBLE) {
                currentRoadNameView.visibility = View.VISIBLE
            }
        } else {
            lastFullCardHasCurrentRoad = false
            lastCurrentRoadRawForShieldRebind = ""
            lastCurrentRoadShieldRenderKey = ""
            lastCurrentRoadPlainText = ""
            if (currentRoadNameView.text.isNotEmpty()) currentRoadNameView.text = ""
            if (currentRoadNameView.visibility != View.GONE) {
                currentRoadNameView.visibility = View.GONE
            }
        }

        val nextProgress = when {
            step.isRecalculating -> 0.25f
            isArrivedBadgeState -> 0f
            else -> computeRemainingLegProgress(
                remainingMeters = step.distanceMeters,
                initialStepMeters = step.stepInitialDistanceMeters
            )
        }
        directionProgressBar.updateProgress(
            progress = nextProgress,
            imminent = imminent || step.isRecalculating,
            isNight = isNight
        )

        applyStyling(isNight = isNight, imminent = imminent, recalculating = step.isRecalculating)
        syncActiveNavCollapsedAndDeltaPresentation()
    }

    /**
     * Screen-space touch hit test for the right-hand ETA / Thin Nav status badge ([etaContainer]),
     * strictly excluding [endTripButtonView] so taps on or near `END TRIP` never toggle Thin Nav.
     */
    fun hitTestThinNavStatusBadge(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE || freeDriveModeActive) return false
        if (!screenX.isFinite() || !screenY.isFinite()) return false
        if (hitTestEndTripButton(screenX, screenY)) return false
        if (mainRow.visibility != View.VISIBLE || etaContainer.visibility != View.VISIBLE) return false
        if (etaContainer.width <= 0 || etaContainer.height <= 0) return false
        var absLeft = etaContainer.left
        var absTop = etaContainer.top
        var p = etaContainer.parent
        while (p is View) {
            if (p.visibility != View.VISIBLE) return false
            absLeft += p.left - p.scrollX
            absTop += p.top - p.scrollY
            p = p.parent
        }
        val leftPad = 4f * density
        val outerPad = 8f * density
        return screenX in (absLeft - leftPad)..(absLeft + etaContainer.width + outerPad) &&
            screenY in (absTop - outerPad)..(absTop + etaContainer.height + outerPad)
    }

    /**
     * Screen-space touch hit test for the white-on-red `END TRIP` button inside the Primary Turn Card.
     */
    fun hitTestEndTripButton(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE || !isEndTripButtonVisible) return false
        if (endTripButtonView.width <= 0 || endTripButtonView.height <= 0) return false
        var absLeft = endTripButtonView.left
        var absTop = endTripButtonView.top
        var p = endTripButtonView.parent
        while (p is View) {
            if (p.visibility != View.VISIBLE) return false
            absLeft += p.left - p.scrollX
            absTop += p.top - p.scrollY
            p = p.parent
        }
        val pad = 10f * density
        return screenX in (absLeft - pad)..(absLeft + endTripButtonView.width + pad) &&
            screenY in (absTop - pad)..(absTop + endTripButtonView.height + pad)
    }

    internal fun hitTestEndTripButtonLocal(localX: Float, localY: Float): Boolean {
        if (visibility != View.VISIBLE || !isEndTripButtonVisible) return false
        val parentRow = endTripButtonView.parent as? View ?: return false
        val left = parentRow.left + endTripButtonView.left
        val top = parentRow.top + endTripButtonView.top
        val right = left + endTripButtonView.width
        val bottom = top + endTripButtonView.height
        return localX in left.toFloat()..right.toFloat() &&
            localY in top.toFloat()..bottom.toFloat()
    }

    fun refreshTheme(isNight: Boolean) {
        val isBandit = com.example.state.RadarAppState.banditModeEnabled.value
        if (lastIsNight == isNight && lastIsBanditMode == isBandit) return
        applyStyling(isNight = isNight, imminent = lastIsImminent, recalculating = lastRecalculating, forceRefresh = true)
    }

    private fun applyStyling(
        isNight: Boolean,
        imminent: Boolean,
        recalculating: Boolean,
        forceRefresh: Boolean = false
    ) {
        TurnManeuverArrowRenderer.applyTurnCardStyling(
            host = this,
            isNight = isNight,
            imminent = imminent,
            recalculating = recalculating,
            forceRefresh = forceRefresh
        )
        applyEvHudColors(isNight = isNight)
    }

    internal class LaneGuidanceStripView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var lanes: List<LaneGuidanceOption> = emptyList()
        private var isNight: Boolean = true
        private var imminent: Boolean = false

        val laneCount: Int get() = lanes.size

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()
        private val headPath = Path()

        fun updateLanes(lanes: List<LaneGuidanceOption>, isNight: Boolean, imminent: Boolean) {
            val capped = lanes.take(6)
            if (this.lanes == capped && this.isNight == isNight && this.imminent == imminent) return
            val countChanged = this.lanes.size != capped.size
            this.lanes = capped
            this.isNight = isNight
            this.imminent = imminent
            if (countChanged) requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val count = lanes.size.coerceIn(1, 6)
            val laneSlotW = ((if (count >= 4) 15.5f else 18f) * density).roundToInt()
            val padH = ((if (count >= 4) 4f else 6f) * density).roundToInt()
            val desiredW = count * laneSlotW + padH * 2
            val desiredH = (28f * density).roundToInt()
            setMeasuredDimension(
                resolveSize(desiredW, widthMeasureSpec),
                resolveSize(desiredH, heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            TurnManeuverArrowRenderer.drawLaneGuidanceStrip(
                canvas = canvas,
                widthPx = width,
                heightPx = height,
                density = density,
                lanes = lanes,
                isNight = isNight,
                imminent = imminent,
                bgPaint = bgPaint,
                dividerPaint = dividerPaint,
                arrowPaint = arrowPaint,
                headPaint = headPaint,
                path = path,
                headPath = headPath
            )
        }
    }

    internal class DirectionProgressBarView(context: Context) : View(context) {
        var progress: Float = 1.0f
            private set
        private var imminent: Boolean = false
        private var isNight: Boolean = true

        val currentFillColorArgb: Int
            get() = if (imminent) CLOSE_APPROACH_AMBER_ARGB else NORMAL_TURN_CYAN_ARGB

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        fun updateProgress(progress: Float, imminent: Boolean, isNight: Boolean) {
            val clamped = progress.coerceIn(0.0f, 1.0f)
            if (this.progress == clamped && this.imminent == imminent && this.isNight == isNight) return
            this.progress = clamped
            this.imminent = imminent
            this.isNight = isNight
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            TurnManeuverArrowRenderer.drawDirectionProgressBar(
                canvas = canvas,
                widthPx = width,
                heightPx = height,
                progress = progress,
                isNight = isNight,
                fillColorArgb = currentFillColorArgb,
                trackPaint = trackPaint,
                fillPaint = fillPaint
            )
        }
    }

    internal class ManeuverArrowView(context: Context) : View(context) {
        private var direction: ManeuverDirection = ManeuverDirection.STRAIGHT
        private var arrowColor: Int = NORMAL_TURN_CYAN_ARGB
        private var bgColor: Int = Color.DKGRAY

        val currentArrowColorArgb: Int get() = arrowColor

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePath = Path()
        private val headPath = Path()

        fun setDirection(dir: ManeuverDirection) {
            if (direction != dir) {
                direction = dir
                invalidate()
            }
        }

        fun setColors(arrowColor: Int, bgColor: Int) {
            if (this.arrowColor != arrowColor || this.bgColor != bgColor) {
                this.arrowColor = arrowColor
                this.bgColor = bgColor
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            TurnManeuverArrowRenderer.drawManeuverArrow(
                canvas = canvas,
                widthPx = width,
                heightPx = height,
                direction = direction,
                arrowColor = arrowColor,
                bgColor = bgColor,
                bgPaint = bgPaint,
                strokePaint = strokePaint,
                headPaint = headPaint,
                strokePath = strokePath,
                headPath = headPath
            )
        }
    }
}

private val PRIMARY_ROAD_LEADING_EXIT_PREFIX_REGEX = Regex(
    """^(?:take\s+)?exit\s+\d+[A-Za-z]?(?:\s+(?:onto|toward|towards|to|for)(?=[\s:]|$))?(?:[\s:\-–—•,/]+|$)""",
    RegexOption.IGNORE_CASE
)

internal fun stripLeadingExitPrefixForPrimaryRoad(rawRoadText: String): String {
    val trimmed = rawRoadText.trim()
    if (trimmed.isEmpty()) return ""
    val stripped = trimmed.replaceFirst(PRIMARY_ROAD_LEADING_EXIT_PREFIX_REGEX, "").trim()
    return stripped.ifBlank { trimmed }
}
