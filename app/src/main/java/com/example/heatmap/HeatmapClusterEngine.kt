package com.example.heatmap

import com.example.sabre.AheadFilter
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.HeatMapCluster
import com.example.state.HeatmapFilterMode
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.isValidFrequencyForBand
import com.example.state.isValidFrequencyGhzForBand
import com.example.state.sanitizeFrequencyMhzForBand
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

/**
 * Pure Kotlin spatial clustering & predictive corridor hotspot matcher for the
 * radar alert heat map.
 *
 * Optimizations:
 * - Bounding-degree prefilter before `haversineMeters` skips distant candidates in O(1)
 *   without trigonometry or temporary object allocation.
 * - Single-pass centroid/frequency/band/tag aggregation eliminates redundant collection maps
 *   and duplicate sorts inside `buildClusters`.
 * - Single reusable [Calendar] per clustering pass avoids repeated `GregorianCalendar` allocations.
 * - Early loop break on corridor match in `findUpcomingThreatClusters`.
 */
object HeatmapClusterEngine {

    private const val CLUSTER_RADIUS_METERS = 300.0
    private const val METERS_PER_MILE = 1_609.344
    private const val METERS_PER_DEGREE_LAT = 111_320.0

    fun filterEncounters(
        encounters: List<AlertEncounter>,
        mode: HeatmapFilterMode,
        visibleBands: Set<RadarBand> = RadarBand.entries.toSet()
    ): List<AlertEncounter> {
        if (encounters.isEmpty() || visibleBands.isEmpty()) return emptyList()
        val allBandsEnabled = visibleBands.size >= RadarBand.entries.size
        if (mode == HeatmapFilterMode.ALL && allBandsEnabled) return encounters

        val out = ArrayList<AlertEncounter>(encounters.size)
        for (i in encounters.indices) {
            val e = encounters[i]
            if (e.band !in visibleBands) continue
            val matches = when (mode) {
                HeatmapFilterMode.ALL -> true
                HeatmapFilterMode.THREATS_ONLY -> e.isThreat
                HeatmapFilterMode.KA_LEO -> e.band == RadarBand.KA ||
                    e.tags.any { tag ->
                        tag == AlertClassTag.LEO_KA_STALKER_347 ||
                            tag == AlertClassTag.LEO_KA_KUSTOM_355 ||
                            tag == AlertClassTag.LEO_KA_MPH_338 ||
                            tag == AlertClassTag.INSTANT_ON_TRAP
                    }
                HeatmapFilterMode.FALSE_BSM -> e.tags.any { !it.isThreat } ||
                    (e.band == RadarBand.K && !e.sabreCorroborated)
            }
            if (matches) out.add(e)
        }
        return out
    }

    fun buildClusters(
        encounters: List<AlertEncounter>,
        radiusMeters: Double = CLUSTER_RADIUS_METERS
    ): List<HeatMapCluster> {
        val validEncounters = encounters.filter { it.band != RadarBand.UNKNOWN }
        if (validEncounters.isEmpty()) return emptyList()

        val sorted = validEncounters.sortedByDescending { it.threatWeight }
        val consumed = BooleanArray(sorted.size)
        val clusters = ArrayList<HeatMapCluster>(sorted.size / 2 + 1)
        val reusableCal = Calendar.getInstance()
        val maxLatDeltaDeg = (radiusMeters / METERS_PER_DEGREE_LAT) * 1.15

        val bandCounts = IntArray(RadarBand.entries.size)
        val tagCounts = IntArray(AlertClassTag.entries.size)
        val freqBuckets = HashMap<Double, Int>(8)

        for (seedIdx in sorted.indices) {
            if (consumed[seedIdx]) continue
            consumed[seedIdx] = true

            val seed = sorted[seedIdx]
            val seedPt = LatLngPoint(seed.lat, seed.lng)
            val cosLat = cos(Math.toRadians(seed.lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
            val maxLngDeltaDeg = maxLatDeltaDeg / cosLat

            val members = ArrayList<AlertEncounter>(4)
            members.add(seed)

            for (candIdx in (seedIdx + 1) until sorted.size) {
                if (consumed[candIdx]) continue
                val candidate = sorted[candIdx]
                val rawDLng = abs(candidate.lng - seed.lng)
                val wrappedDLng = min(rawDLng, 360.0 - rawDLng)
                if (abs(candidate.lat - seed.lat) > maxLatDeltaDeg ||
                    wrappedDLng > maxLngDeltaDeg
                ) {
                    continue
                }
                if (AheadFilter.haversineMeters(seedPt, LatLngPoint(candidate.lat, candidate.lng)) <= radiusMeters) {
                    consumed[candIdx] = true
                    members.add(candidate)
                }
            }

            bandCounts.fill(0)
            tagCounts.fill(0)
            freqBuckets.clear()

            var sumLat = 0.0
            var sumLng = 0.0
            var threatScore = 0.0
            var roadName = ""

            for (mIdx in members.indices) {
                val m = members[mIdx]
                sumLat += m.lat
                sumLng += m.lng
                threatScore += m.threatWeight
                if (roadName.isEmpty() && m.roadName.isNotBlank()) {
                    roadName = m.roadName
                }
                bandCounts[m.band.ordinal]++
                val validFreqMhz = sanitizeFrequencyMhzForBand(
                    m.band,
                    m.frequencyMhz ?: Bogey.normalizeGhzToMhz(m.frequencyGhz)
                )
                if (validFreqMhz != null && isValidFrequencyForBand(m.band, validFreqMhz)) {
                    val bucket = (validFreqMhz / 10) / 100.0
                    freqBuckets[bucket] = (freqBuckets[bucket] ?: 0) + 1
                }
                val mTags = m.tags
                for (tIdx in mTags.indices) {
                    tagCounts[mTags[tIdx].ordinal]++
                }
            }

            val countInv = 1.0 / members.size.toDouble()
            val centerLat = sumLat * countInv
            val centerLng = sumLng * countInv
            if (roadName.isEmpty()) roadName = "Nearby Corridor"

            var bestBand = seed.band
            var bestBandCount = -1
            for (b in RadarBand.entries) {
                if (b == RadarBand.UNKNOWN) continue
                val c = bandCounts[b.ordinal]
                if (c > bestBandCount) {
                    bestBandCount = c
                    bestBand = b
                }
            }

            var dominantFreq: Double? = null
            var bestFreqCount = 0
            for ((freqKey, c) in freqBuckets) {
                if (isValidFrequencyGhzForBand(bestBand, freqKey) && c > bestFreqCount) {
                    bestFreqCount = c
                    dominantFreq = freqKey
                }
            }

            val dominantTags = AlertClassTag.entries
                .filter { tagCounts[it.ordinal] > 0 }
                .sortedByDescending { tagCounts[it.ordinal] }
                .take(3)

            val sortedMembers = if (members.size == 1) {
                members
            } else {
                members.sortedByDescending { it.endedAtMs }
            }
            var latestExplanation: String? = null
            for (mIdx in sortedMembers.indices) {
                val exp = sortedMembers[mIdx].aiExplanation
                if (exp != null) {
                    latestExplanation = exp
                    break
                }
            }

            clusters.add(
                HeatMapCluster(
                    id = "cluster_${seed.id}",
                    centerLat = centerLat,
                    centerLng = centerLng,
                    roadName = roadName,
                    encounterCount = members.size,
                    threatScore = threatScore,
                    dominantBand = bestBand,
                    dominantFrequencyGhz = dominantFreq,
                    dominantTags = dominantTags,
                    peakHoursSummary = summarizePeakHours(members, reusableCal),
                    latestAiExplanation = latestExplanation,
                    encounters = sortedMembers
                )
            )
        }

        clusters.sortByDescending { it.threatScore }
        return clusters
    }

    fun filterSabreHistory(
        history: List<SabreHistoricalAlert>,
        enforcementOnly: Boolean = false
    ): List<SabreHistoricalAlert> {
        if (history.isEmpty() || !enforcementOnly) return history
        return history.filter { it.isEnforcementTrap }
    }

    fun buildSabreZones(
        history: List<SabreHistoricalAlert>,
        radiusMeters: Double = 350.0
    ): List<SabreHeatZone> {
        if (history.isEmpty()) return emptyList()
        val sorted = history.sortedByDescending { it.threatWeight }
        val consumed = BooleanArray(sorted.size)
        val zones = ArrayList<SabreHeatZone>(sorted.size / 2 + 1)
        val maxLatDeltaDeg = (radiusMeters / METERS_PER_DEGREE_LAT) * 1.15
        val typeCounts = IntArray(SabreAlertType.entries.size)

        for (seedIdx in sorted.indices) {
            if (consumed[seedIdx]) continue
            consumed[seedIdx] = true

            val seed = sorted[seedIdx]
            val seedPt = LatLngPoint(seed.lat, seed.lng)
            val cosLat = cos(Math.toRadians(seed.lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
            val maxLngDeltaDeg = maxLatDeltaDeg / cosLat

            val members = ArrayList<SabreHistoricalAlert>(4)
            members.add(seed)

            for (candIdx in (seedIdx + 1) until sorted.size) {
                if (consumed[candIdx]) continue
                val candidate = sorted[candIdx]
                val rawDLng = abs(candidate.lng - seed.lng)
                val wrappedDLng = min(rawDLng, 360.0 - rawDLng)
                if (abs(candidate.lat - seed.lat) > maxLatDeltaDeg ||
                    wrappedDLng > maxLngDeltaDeg
                ) {
                    continue
                }
                if (AheadFilter.haversineMeters(seedPt, LatLngPoint(candidate.lat, candidate.lng)) <= radiusMeters) {
                    consumed[candIdx] = true
                    members.add(candidate)
                }
            }

            typeCounts.fill(0)
            var sumLat = 0.0
            var sumLng = 0.0
            var totalReports = 0
            var trapScore = 0.0
            var roadName = ""
            var latestMs = 0L

            for (mIdx in members.indices) {
                val m = members[mIdx]
                sumLat += m.lat
                sumLng += m.lng
                totalReports += m.hitCount.coerceAtLeast(1)
                trapScore += m.threatWeight
                typeCounts[m.type.ordinal] += m.hitCount.coerceAtLeast(1)
                if (roadName.isEmpty() && m.roadName.isNotBlank()) {
                    roadName = m.roadName
                }
                if (m.lastSeenMs > latestMs) {
                    latestMs = m.lastSeenMs
                }
            }

            var dominantType = seed.type
            var bestTypeWeight = -1
            for (t in SabreAlertType.entries) {
                val w = typeCounts[t.ordinal]
                if (w > bestTypeWeight) {
                    bestTypeWeight = w
                    dominantType = t
                }
            }

            val inv = 1.0 / members.size.toDouble()
            zones.add(
                SabreHeatZone(
                    id = "szone_${seed.id}",
                    centerLat = sumLat * inv,
                    centerLng = sumLng * inv,
                    roadName = roadName.ifBlank { "SABRE Corridor" },
                    totalReports = totalReports,
                    trapScore = trapScore,
                    dominantType = dominantType,
                    lastSeenMs = latestMs
                )
            )
        }

        zones.sortByDescending { it.trapScore }
        return zones
    }

    /**
     * Finds high-threat enforcement clusters lying ahead along the active route polyline
     * or within [lookaheadMiles] ahead of the vehicle for predictive Co-Pilot warnings.
     */
    fun findUpcomingThreatClusters(
        carLocation: LatLngPoint,
        routePoints: List<LatLngPoint>,
        clusters: List<HeatMapCluster>,
        corridorWidthMeters: Double = 120.0,
        lookaheadMiles: Double = 3.0,
        minThreatScore: Double = 4.0,
        bearingDeg: Double? = null
    ): List<Pair<HeatMapCluster, Double>> {
        if (clusters.isEmpty()) return emptyList()

        val maxMeters = lookaheadMiles * METERS_PER_MILE
        val maxLatDeltaDeg = (maxMeters / METERS_PER_DEGREE_LAT) * 1.15
        val cosCarLat = cos(Math.toRadians(carLocation.lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
        val maxLngDeltaDeg = maxLatDeltaDeg / cosCarLat
        val hasRoute = routePoints.size >= 2
        val carRouteProgress = if (hasRoute) AheadFilter.projectOntoRoute(carLocation, routePoints)?.first else null

        val matches = ArrayList<Pair<HeatMapCluster, Double>>()
        for (i in clusters.indices) {
            val cluster = clusters[i]
            if (cluster.dominantBand == RadarBand.UNKNOWN) continue
            if (cluster.threatScore < minThreatScore) continue
            val isEnforcement = cluster.dominantTags.any { it.isThreat } ||
                cluster.dominantBand == RadarBand.KA ||
                cluster.dominantBand == RadarBand.LASER
            if (!isEnforcement) continue

            val rawDLng = abs(cluster.centerLng - carLocation.lng)
            val wrappedDLng = min(rawDLng, 360.0 - rawDLng)
            if (abs(cluster.centerLat - carLocation.lat) > maxLatDeltaDeg ||
                wrappedDLng > maxLngDeltaDeg
            ) {
                continue
            }

            val pt = LatLngPoint(cluster.centerLat, cluster.centerLng)
            val directMeters = AheadFilter.haversineMeters(carLocation, pt)
            if (directMeters < 20.0 || directMeters > maxMeters) continue

            if (hasRoute && carRouteProgress != null) {
                val projected = AheadFilter.projectOntoRoute(pt, routePoints) ?: continue
                val signedAhead = projected.first - carRouteProgress
                val perp = projected.second
                if (perp <= corridorWidthMeters && signedAhead in 20.0..maxMeters) {
                    matches.add(cluster to (signedAhead / METERS_PER_MILE))
                }
            } else {
                if (bearingDeg != null) {
                    val toCluster = AheadFilter.bearingDegrees(carLocation, pt)
                    val delta = abs(((toCluster - bearingDeg + 540.0) % 360.0) - 180.0)
                    if (delta > 65.0) continue
                }
                matches.add(cluster to (directMeters / METERS_PER_MILE))
            }
        }
        matches.sortBy { it.second }
        return matches
    }

    private fun summarizePeakHours(encounters: List<AlertEncounter>, cal: Calendar): String {
        if (encounters.isEmpty()) return "Any time"
        val buckets = IntArray(4) // 0=Night(0-6), 1=Morning(6-12), 2=Afternoon(12-18), 3=Evening(18-24)
        for (i in encounters.indices) {
            cal.timeInMillis = encounters[i].startedAtMs
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            buckets[(hour / 6).coerceIn(0, 3)]++
        }
        var bestIdx = 0
        var bestCount = buckets[0]
        for (i in 1..3) {
            if (buckets[i] > bestCount) {
                bestCount = buckets[i]
                bestIdx = i
            }
        }
        return when (bestIdx) {
            0 -> "Late Night (12–6 AM)"
            1 -> "Morning (6 AM–12 PM)"
            2 -> "Afternoon (12–6 PM)"
            else -> "Evening (6 PM–12 AM)"
        }
    }

    fun frequenciesClose(a: Double?, b: Double?, tol: Double = 0.008): Boolean {
        if (a == null || b == null) return false
        return abs(a - b) <= tol
    }
}
