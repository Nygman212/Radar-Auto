package com.example.auto

import androidx.annotation.ColorInt
import com.example.state.OpenRoutePlan
import com.example.state.RadarHudSettings
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Semantic ETA delta color classification for Quick Reroute candidate badges and cycle notices.
 */
enum class EtaDeltaColorBand {
    FASTER_GREEN,
    NEUTRAL_WITHIN_DEADBAND,
    SLOWER_AMBER
}

/**
 * Pure-JVM formatted ETA delta descriptor for Quick Reroute buttons and transient cycle notices.
 *
 * When [colorBand] is [EtaDeltaColorBand.NEUTRAL_WITHIN_DEADBAND], [overrideTextColorArgb] is
 * strictly `null` so callers preserve their default theme text tint.
 */
data class QuickRerouteDeltaBadge(
    val signedDeltaSeconds: Int,
    val roundedSignedMinutes: Int,
    val label: String,
    val colorBand: EtaDeltaColorBand,
    @ColorInt val overrideTextColorArgb: Int?
)

/**
 * Pure-JVM Quick Reroute `+/-` ETA delta evaluator and formatter.
 *
 * Uses [RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes] for deadband clamping and resolves
 * Build 108 split-origin-safe alternative durations directly from the [OpenRoutePlan] list slot
 * corresponding to the active or previous route index.
 */
object QuickRerouteDeltaFormatter {

    const val FASTER_GREEN_ARGB: Int = 0xFF2EE59D.toInt()
    const val SLOWER_AMBER_ARGB: Int = 0xFFFFB74D.toInt()

    fun formatDelta(
        signedDeltaSeconds: Int,
        deadbandMinutes: Int = RadarHudSettings.DEFAULT_THIN_NAV_ETA_DEADBAND_MINUTES
    ): QuickRerouteDeltaBadge {
        val deadbandMin = RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(deadbandMinutes)
        val deadbandSec = deadbandMin * 60
        return when {
            signedDeltaSeconds <= -deadbandSec -> {
                val absSeconds = abs(signedDeltaSeconds.toLong())
                val mins = ((absSeconds + 30L) / 60L)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                    .coerceAtLeast(deadbandMin)
                QuickRerouteDeltaBadge(
                    signedDeltaSeconds = signedDeltaSeconds,
                    roundedSignedMinutes = -mins,
                    label = "-$mins min",
                    colorBand = EtaDeltaColorBand.FASTER_GREEN,
                    overrideTextColorArgb = FASTER_GREEN_ARGB
                )
            }
            signedDeltaSeconds >= deadbandSec -> {
                val mins = ((signedDeltaSeconds.toLong() + 30L) / 60L)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                    .coerceAtLeast(deadbandMin)
                QuickRerouteDeltaBadge(
                    signedDeltaSeconds = signedDeltaSeconds,
                    roundedSignedMinutes = mins,
                    label = "+$mins min",
                    colorBand = EtaDeltaColorBand.SLOWER_AMBER,
                    overrideTextColorArgb = SLOWER_AMBER_ARGB
                )
            }
            else -> {
                val roundedMin = (signedDeltaSeconds / 60.0).roundToInt()
                val label = when {
                    roundedMin == 0 -> "Same ETA"
                    roundedMin > 0 -> "+$roundedMin min"
                    else -> "$roundedMin min"
                }
                QuickRerouteDeltaBadge(
                    signedDeltaSeconds = signedDeltaSeconds,
                    roundedSignedMinutes = roundedMin,
                    label = label,
                    colorBand = EtaDeltaColorBand.NEUTRAL_WITHIN_DEADBAND,
                    overrideTextColorArgb = null
                )
            }
        }
    }

    /**
     * Resolves the next alternative index to cycle to from [activeIndex], preferring the first
     * wrap-around slot accepted by [isCandidateEligible] and falling back to
     * `(clampedActiveIndex + 1) % alternatives.size` when all non-active slots are ineligible.
     */
    fun resolveNextCandidateIndex(
        alternatives: List<OpenRoutePlan>,
        activeIndex: Int,
        isCandidateEligible: (index: Int, plan: OpenRoutePlan) -> Boolean = { _, _ -> true }
    ): Int? {
        if (alternatives.size <= 1) return null
        val safeActiveIndex = activeIndex.coerceIn(0, alternatives.lastIndex)
        for (offset in 1 until alternatives.size) {
            val probeIndex = (safeActiveIndex + offset) % alternatives.size
            val probePlan = alternatives[probeIndex]
            if (isCandidateEligible(probeIndex, probePlan)) {
                return probeIndex
            }
        }
        return (safeActiveIndex + 1) % alternatives.size
    }

    fun evaluateNextCandidateDelta(
        alternatives: List<OpenRoutePlan>,
        activeIndex: Int,
        fallbackBaselineSeconds: Int = 0,
        deadbandMinutes: Int = RadarHudSettings.DEFAULT_THIN_NAV_ETA_DEADBAND_MINUTES,
        isCandidateEligible: (index: Int, plan: OpenRoutePlan) -> Boolean = { _, _ -> true }
    ): QuickRerouteDeltaBadge? {
        if (alternatives.size <= 1) return null
        val safeActiveIndex = activeIndex.coerceIn(0, alternatives.lastIndex)
        val baselineSeconds = alternatives.getOrNull(activeIndex)
            ?.totalDurationSeconds
            ?.takeIf { it > 0 }
            ?: fallbackBaselineSeconds.takeIf { it > 0 }
            ?: alternatives[safeActiveIndex].totalDurationSeconds.takeIf { it > 0 }
            ?: return null
        val nextIndex = resolveNextCandidateIndex(
            alternatives = alternatives,
            activeIndex = safeActiveIndex,
            isCandidateEligible = isCandidateEligible
        ) ?: return null
        val candidateSeconds = alternatives.getOrNull(nextIndex)
            ?.totalDurationSeconds
            ?.takeIf { it > 0 }
            ?: return null
        return formatDelta(
            signedDeltaSeconds = candidateSeconds - baselineSeconds,
            deadbandMinutes = deadbandMinutes
        )
    }

    fun evaluateCycleDelta(
        alternatives: List<OpenRoutePlan>,
        previousActiveIndex: Int,
        selectedIndex: Int,
        fallbackBaselineSeconds: Int = 0,
        deadbandMinutes: Int = RadarHudSettings.DEFAULT_THIN_NAV_ETA_DEADBAND_MINUTES
    ): QuickRerouteDeltaBadge? {
        if (alternatives.isEmpty() || selectedIndex !in alternatives.indices) return null
        if (previousActiveIndex == selectedIndex) return null
        val selectedSeconds = alternatives[selectedIndex]
            .totalDurationSeconds
            .takeIf { it > 0 }
            ?: return null
        val baselineSeconds = alternatives.getOrNull(previousActiveIndex)
            ?.totalDurationSeconds
            ?.takeIf { it > 0 }
            ?: fallbackBaselineSeconds.takeIf { it > 0 }
            ?: return null
        return formatDelta(
            signedDeltaSeconds = selectedSeconds - baselineSeconds,
            deadbandMinutes = deadbandMinutes
        )
    }
}
