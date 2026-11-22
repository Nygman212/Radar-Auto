package com.example.overlays

import com.example.state.AircraftTarget
import java.util.Locale
import kotlin.math.abs

/**
 * Rolling 3-minute per-aircraft ADS-B track analyzer that detects sustained circling/orbiting
 * flight paths (>= 180 deg cumulative unwrapped turn) and correlates them with known law-enforcement
 * callsigns, registrations, airframe types, and airplanes.live `dbFlags`.
 */
class AircraftOrbitTracker {

    private data class TrackSample(
        val timestampMs: Long,
        val headingDeg: Double
    )

    private val tracks = mutableMapOf<String, MutableList<TrackSample>>()

    fun enrichAndEvaluate(
        rawTargets: List<AircraftTarget>,
        nowMs: Long = System.currentTimeMillis()
    ): List<AircraftTarget> {
        val cutoff = nowMs - WINDOW_MS
        val activeIds = rawTargets.map { it.icao24 }.toSet()

        // Prune stale tracks outside active batch
        val iter = tracks.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            entry.value.removeAll { it.timestampMs < cutoff }
            if (entry.value.isEmpty() && entry.key !in activeIds) {
                iter.remove()
            }
        }

        return rawTargets.map { target ->
            val samples = tracks.getOrPut(target.icao24) { mutableListOf() }
            if (target.headingDeg.isFinite()) {
                val last = samples.lastOrNull()
                if (last == null || abs(nowMs - last.timestampMs) >= 1_000L) {
                    samples.add(TrackSample(nowMs, normalizeDeg(target.headingDeg)))
                } else {
                    samples[samples.lastIndex] = TrackSample(nowMs, normalizeDeg(target.headingDeg))
                }
            }
            samples.removeAll { it.timestampMs < cutoff }

            val cumulativeTurn = computeCumulativeTurnDeg(samples)
            val orbitDetected = cumulativeTurn >= ORBIT_TURN_THRESHOLD_DEG
            val reason = classifyLawEnforcementReason(target, orbitDetected, cumulativeTurn)

            target.copy(
                cumulativeTurnDeg = cumulativeTurn,
                orbitDetected = orbitDetected,
                lawEnforcementMatchReason = reason,
                isLikelyLawEnforcementOrbit = reason != null
            )
        }
    }

    fun clear() {
        tracks.clear()
    }

    companion object {
        internal const val WINDOW_MS = 180_000L // 3 minutes
        internal const val ORBIT_TURN_THRESHOLD_DEG = 180.0

        private val LE_CALLSIGN_PREFIXES = listOf(
            "PATROL", "TROOP", "SHERF", "SHERIFF", "STATE", "CHP", "AIR1", "AIR2", "AIR3",
            "COP", "POL", "HWY", "FHP", "DPS", "OSP", "VSP", "NSP", "MSP", "PSP", "TXDPS"
        )
        private val LE_AIRFRAMES = setOf(
            "AS50", "AS55", "EC35", "EC45", "H125", "H135", "B407", "B206", "B429",
            "H500", "MD52", "C206", "C182", "C172", "P68", "PC12"
        )
        private val LE_REG_PATTERN = Regex("""^N[0-9]{1,4}(HP|SP|PD|SO|LE)$""")

        internal fun normalizeDeg(deg: Double): Double {
            val m = deg % 360.0
            return if (m < 0.0) m + 360.0 else m
        }

        internal fun shortestDeltaDeg(fromDeg: Double, toDeg: Double): Double {
            return ((toDeg - fromDeg + 540.0) % 360.0) - 180.0
        }

        private fun computeCumulativeTurnDeg(samples: List<TrackSample>): Double {
            if (samples.size < 2) return 0.0
            var total = 0.0
            for (i in 1 until samples.size) {
                val delta = abs(shortestDeltaDeg(samples[i - 1].headingDeg, samples[i].headingDeg))
                // Ignore bogus >160deg single-sample teleport spikes unless speed is steady
                if (delta <= 155.0) {
                    total += delta
                }
            }
            return total
        }

        internal fun classifyLawEnforcementReason(
            target: AircraftTarget,
            orbitDetected: Boolean,
            cumulativeTurnDeg: Double
        ): String? {
            val call = target.callsign.trim().uppercase(Locale.US)
            val reg = target.registration.trim().uppercase(Locale.US)
            val type = target.aircraftType.trim().uppercase(Locale.US)

            // airplanes.live dbFlags bit 2 (2) = interesting/government/LE, bit 4 = PIA, bit 8 = LADD
            val isDbInteresting = (target.dbFlags and 2) != 0
            val isPrivateMasked = (target.dbFlags and 12) != 0
            val matchesCallsign = LE_CALLSIGN_PREFIXES.any { call.startsWith(it) } ||
                LE_REG_PATTERN.matches(reg) ||
                LE_REG_PATTERN.matches(call)
            val isPatrolAirframe = type in LE_AIRFRAMES
            val lowAltCruise = target.altitudeFeet in 350..6_500 && target.speedKnots in 30..150

            return when {
                matchesCallsign -> "LE Callsign/Reg (${call.ifBlank { reg }})"
                isDbInteresting && lowAltCruise -> "Tagged Govt/LE Track"
                orbitDetected && lowAltCruise -> "Orbiting ${cumulativeTurnDeg.toInt()}° @ ${target.altitudeFeet} ft"
                orbitDetected && isPatrolAirframe -> "Orbiting $type (${cumulativeTurnDeg.toInt()}°)"
                isPatrolAirframe && lowAltCruise && isPrivateMasked -> "LADD/PIA Patrol $type"
                isPatrolAirframe && target.altitudeFeet in 350..4_500 && target.speedKnots in 35..125 ->
                    "Low Patrol $type (${target.altitudeFeet} ft)"
                target.dbFlags == 0 && target.feedSource == "OpenSky" && lowAltCruise && orbitDetected ->
                    "Low-Alt Orbit (${cumulativeTurnDeg.toInt()}°)"
                else -> null
            }
        }
    }
}
