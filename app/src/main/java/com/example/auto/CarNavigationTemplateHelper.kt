package com.example.auto

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.StyleSpan
import androidx.car.app.model.CarColor
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import com.example.service.AddressDisplayFormatter
import com.example.service.EtaStabilizer
import com.example.service.UniversalRoadFormatter
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import java.util.TimeZone

/**
 * Pure Android Auto [androidx.car.app.navigation.model.NavigationTemplate] helpers for building
 * on-screen turn steps, countdown distances, and TomTom live-traffic ETA cards.
 *
 * All in-dash instrument cluster Trip projection and EV battery logic has been intentionally
 * removed; this helper only formats the center-screen NavigationTemplate UI.
 */
object CarNavigationTemplateHelper {

    fun toManeuverType(direction: ManeuverDirection): Int {
        return when (direction) {
            ManeuverDirection.DEPART -> Maneuver.TYPE_DEPART
            ManeuverDirection.ARRIVE -> Maneuver.TYPE_DESTINATION
            ManeuverDirection.STRAIGHT -> Maneuver.TYPE_STRAIGHT
            ManeuverDirection.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
            ManeuverDirection.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
            ManeuverDirection.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
            ManeuverDirection.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
            ManeuverDirection.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
            ManeuverDirection.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
            ManeuverDirection.U_TURN -> Maneuver.TYPE_U_TURN_LEFT
            ManeuverDirection.MERGE_LEFT -> Maneuver.TYPE_MERGE_LEFT
            ManeuverDirection.MERGE_RIGHT -> Maneuver.TYPE_MERGE_RIGHT
            ManeuverDirection.MERGE -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
            ManeuverDirection.RAMP_LEFT -> Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT
            ManeuverDirection.RAMP_RIGHT -> Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT
            ManeuverDirection.FORK_LEFT -> Maneuver.TYPE_FORK_LEFT
            ManeuverDirection.FORK_RIGHT -> Maneuver.TYPE_FORK_RIGHT
            ManeuverDirection.ROUNDABOUT -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        }
    }

    /**
     * Converts a maneuver distance in meters into a Car App [Distance] matching the active
     * Imperial (`UNIT_MILES_P1` / `UNIT_FEET`) or Metric (`UNIT_KILOMETERS` / `UNIT_METERS`) setting.
     */
    fun toCountdownCarDistance(distanceMeters: Int, useMetricUnits: Boolean = false): Distance {
        val clamped = distanceMeters.coerceAtLeast(0)
        if (useMetricUnits) {
            return when {
                clamped >= 1000 -> {
                    val km = clamped / 1000.0
                    val unit = if (km < 10.0) Distance.UNIT_KILOMETERS_P1 else Distance.UNIT_KILOMETERS
                    Distance.create(km, unit)
                }
                clamped >= 200 -> {
                    val rounded = ((clamped / 50) * 50).coerceAtLeast(200)
                    Distance.create(rounded.toDouble(), Distance.UNIT_METERS)
                }
                else -> {
                    val rounded = ((clamped / 10) * 10).coerceAtLeast(if (clamped > 0) 10 else 0)
                    Distance.create(rounded.toDouble(), Distance.UNIT_METERS)
                }
            }
        }
        val feet = clamped * 3.28084
        return when {
            feet >= 1056.0 -> { // >= 0.2 mi
                val miles = clamped / 1609.344
                val unit = if (miles < 10.0) Distance.UNIT_MILES_P1 else Distance.UNIT_MILES
                Distance.create(miles, unit)
            }
            feet >= 500.0 -> {
                val rounded = ((feet / 100.0).toInt() * 100).coerceAtLeast(500)
                Distance.create(rounded.toDouble(), Distance.UNIT_FEET)
            }
            feet >= 100.0 -> {
                val rounded = ((feet / 50.0).toInt() * 50).coerceAtLeast(100)
                Distance.create(rounded.toDouble(), Distance.UNIT_FEET)
            }
            else -> {
                val rounded = ((feet / 10.0).toInt() * 10).coerceAtLeast(0)
                Distance.create(rounded.toDouble(), Distance.UNIT_FEET)
            }
        }
    }

    /**
     * Formats a road label for Play-compliant Android Auto `NavigationTemplate` steps using
     * [UniversalRoadFormatter.formatRoad] with `supportsRouteShields = false` (strictly normalized
     * plain text with zero custom shield bitmaps, `\uFFFC` replacement chars, or `[shield]` markup).
     * Returns `""` for blank inputs or uncommitted `"Unknown"` placeholders.
     */
    fun formatTemplatePlainRoad(raw: String?): String {
        if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(raw)) return ""
        val plain = UniversalRoadFormatter.formatRoad(
            raw = raw,
            supportsRouteShields = false,
            preserveHouseNumber = false
        ).plainText.trim()
        return if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(plain)) "" else plain
    }

    /**
     * Normalizes maneuver cue text for Play-compliant Android Auto `NavigationTemplate` steps,
     * permanently rewriting Cuomo/MCB aliases to `"Tappan Zee Bridge"` and normalizing route text
     * with zero custom bitmaps.
     */
    fun formatTemplateCueText(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "Continue on route"
        val rewritten = UniversalRoadFormatter.rewriteTappanZeeAliases(trimmed)
        return AddressDisplayFormatter.normalizeNavigationInstruction(rewritten)
            .ifBlank { rewritten.trim() }
            .ifBlank { "Continue on route" }
    }

    /**
     * Formats the Android Auto navigation card cue with a bold target road/exit prefix directly
     * beneath the distance countdown so drivers can scan the upcoming street in <1 second.
     */
    fun buildFormattedStepCue(step: NavStepPreview): CharSequence {
        val road = formatTemplatePlainRoad(step.roadName)
        val exitPrefix = step.exitNumber?.trim()?.takeIf { it.isNotBlank() }?.let { "Exit $it" }
        val headline = when {
            exitPrefix != null && road.isNotBlank() -> "$exitPrefix • $road"
            exitPrefix != null -> exitPrefix
            road.isNotBlank() -> road
            else -> ""
        }
        val instr = formatTemplateCueText(step.instruction)
        if (headline.isBlank()) return instr
        val sb = SpannableStringBuilder()
        sb.append(headline)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, headline.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (!instr.equals(road, ignoreCase = true) && !instr.equals(headline, ignoreCase = true)) {
            sb.append("\n").append(instr)
        }
        return sb
    }

    fun buildCarStep(step: NavStepPreview): Step {
        val maneuver = Maneuver.Builder(toManeuverType(step.maneuverDirection)).build()
        val cue = buildFormattedStepCue(step)
        val builder = Step.Builder(cue)
            .setManeuver(maneuver)
        val road = formatTemplatePlainRoad(step.roadName)
        if (road.isNotBlank()) {
            builder.setRoad(road)
        }
        return builder.build()
    }

    /**
     * Builds the Android Auto ETA estimate bar using NY-calibrated TomTom live+historical traffic
     * delay color-coding:
     * - Green (Normal): 0 to 3 minutes delay
     * - Yellow (Slight to Moderate): 4 to 10 minutes delay
     * - Red (Heavy): 11+ minutes delay
     */
    fun buildDestinationTravelEstimate(
        step: NavStepPreview,
        nowMs: Long = System.currentTimeMillis(),
        useMetricUnits: Boolean = false
    ): TravelEstimate {
        val remainingSec = EtaStabilizer.clampRemainingSeconds(
            remainingSeconds = step.remainingSeconds,
            remainingMeters = step.remainingMeters.toDouble()
        ).toLong()
        val arrivalMs = nowMs + remainingSec * 1_000L
        val tz = TimeZone.getDefault()
        val offsetSeconds = tz.getOffset(arrivalMs) / 1_000
        val arrivalTime = DateTimeWithZone.create(arrivalMs, offsetSeconds, tz.id)

        val delayMinutes = ((step.trafficDelaySeconds.coerceAtLeast(0) + 30) / 60)
        val timeColor = when {
            delayMinutes >= 11 -> CarColor.RED
            delayMinutes >= 4 -> CarColor.YELLOW
            else -> CarColor.GREEN
        }

        return TravelEstimate.Builder(
            toCountdownCarDistance(step.remainingMeters.coerceAtLeast(10), useMetricUnits),
            arrivalTime
        )
            .setRemainingTimeSeconds(remainingSec)
            .setRemainingTimeColor(timeColor)
            .setRemainingDistanceColor(CarColor.DEFAULT)
            .build()
    }
}
