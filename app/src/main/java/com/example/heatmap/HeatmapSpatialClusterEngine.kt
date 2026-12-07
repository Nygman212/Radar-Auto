package com.example.heatmap

import com.example.db.AlertSource
import com.example.db.AutoMuteZoneEntity
import com.example.sabre.AheadFilter
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.HeatmapTimeWindow
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.SabreHistoricalAlert
import com.example.state.isValidFrequencyForBand
import com.example.state.isValidFrequencyGhzForBand
import com.example.state.sanitizeFrequencyGhzForBand
import com.example.state.sanitizeFrequencyMhzForBand
import com.example.uniden.RadarSignalIntelligence
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Spatial clustering and display filtering engine for the Heatmap tab.
 * Separated from [AutoMuteIntelligenceEngine] geofence matching and suggestion scoring
 * so clustering and UI projection logic stay focused and independently testable.
 */
object HeatmapSpatialClusterEngine {

    private const val METERS_PER_DEGREE_LAT = 111_320.0

    fun filterHeatmapDisplayEncounters(
        encounters: List<AlertEncounter>,
        zones: List<AutoMuteZoneEntity>,
        visibleBands: Set<RadarBand>,
        timeWindow: HeatmapTimeWindow,
        weakSignalThresholdTen: Int,
        showMuted: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): List<AlertEncounter> {
        if (encounters.isEmpty()) return emptyList()
        val cutoffMs = timeWindow.cutoffMs(nowMs)
        val activeRadarZones = zones.filter { it.enabled && it.source == AlertSource.RADAR.name }
        val safeWeakThreshold = weakSignalThresholdTen.coerceIn(1, 4)

        return encounters.filter { enc ->
            if (enc.band == RadarBand.UNKNOWN) return@filter false
            if (enc.isJunked || enc.isBsmFlagged || enc.isMovingFollowSource) return@filter false
            if (enc.peakStrengthTen <= safeWeakThreshold) return@filter false
            if (enc.band !in visibleBands) return@filter false
            val ts = enc.endedAtMs.takeIf { it > 0L } ?: enc.startedAtMs
            if (cutoffMs > 0L && ts < cutoffMs) return@filter false
            if (!showMuted && activeRadarZones.isNotEmpty()) {
                if (AutoMuteIntelligenceEngine.findMatchingRadarEncounterMuteZone(enc, activeRadarZones) != null) {
                    return@filter false
                }
            }
            true
        }
    }

    fun buildSpatialClusters(
        encounters: List<AlertEncounter>,
        zones: List<AutoMuteZoneEntity>,
        radiusMeters: Double = AutoMuteIntelligenceEngine.DEFAULT_RADAR_GROUP_RADIUS_METERS
    ): List<HeatmapSpatialCluster> {
        val cleanEncounters = encounters.filter { !it.isJunked && it.band != RadarBand.UNKNOWN }
        if (cleanEncounters.isEmpty()) return emptyList()
        val activeRadarZones = zones.filter { it.enabled && it.source == AlertSource.RADAR.name }
        val sorted = cleanEncounters.sortedByDescending { it.endedAtMs }
        val consumed = BooleanArray(sorted.size)
        val out = ArrayList<HeatmapSpatialCluster>()
        val reusableCal = Calendar.getInstance()
        val maxLatDeltaDeg = (radiusMeters / METERS_PER_DEGREE_LAT) * 1.15

        for (i in sorted.indices) {
            if (consumed[i]) continue
            consumed[i] = true
            val seed = sorted[i]
            val seedPt = LatLngPoint(seed.lat, seed.lng)
            val cosLat = cos(Math.toRadians(seed.lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
            val maxLngDeltaDeg = maxLatDeltaDeg / cosLat

            val clusterMembers = ArrayList<AlertEncounter>(4)
            clusterMembers.add(seed)

            for (j in (i + 1) until sorted.size) {
                if (consumed[j]) continue
                val cand = sorted[j]
                val rawDLng = abs(cand.lng - seed.lng)
                val wrappedDLng = min(rawDLng, 360.0 - rawDLng)
                if (abs(cand.lat - seed.lat) > maxLatDeltaDeg || wrappedDLng > maxLngDeltaDeg) continue
                if (AheadFilter.haversineMeters(seedPt, LatLngPoint(cand.lat, cand.lng)) <= radiusMeters) {
                    consumed[j] = true
                    clusterMembers.add(cand)
                }
            }

            // Partition cluster members into distinct (Band, FrequencyBucket ±5 MHz) signatures
            val signatureBuckets = ArrayList<MutableList<AlertEncounter>>()
            for (member in clusterMembers) {
                val memberMhz = sanitizeFrequencyMhzForBand(
                    member.band,
                    member.frequencyMhz ?: Bogey.normalizeGhzToMhz(member.frequencyGhz)
                )
                val existingBucket = signatureBuckets.firstOrNull { bucket ->
                    val rep = bucket.first()
                    val repMhz = sanitizeFrequencyMhzForBand(
                        rep.band,
                        rep.frequencyMhz ?: Bogey.normalizeGhzToMhz(rep.frequencyGhz)
                    )
                    rep.band == member.band && (
                        (repMhz == null && memberMhz == null) ||
                            (repMhz != null && memberMhz != null &&
                                RadarSignalIntelligence.frequenciesMatchMhz(repMhz, memberMhz, 5))
                        )
                }
                if (existingBucket != null) {
                    existingBucket.add(member)
                } else {
                    signatureBuckets.add(mutableListOf(member))
                }
            }

            var sumLat = 0.0
            var sumLng = 0.0
            var lastSeenMs = 0L
            var roadName = ""
            for (m in clusterMembers) {
                sumLat += m.lat
                sumLng += m.lng
                if (m.endedAtMs > lastSeenMs) lastSeenMs = m.endedAtMs
                if (roadName.isEmpty() && m.roadName.isNotBlank()) roadName = m.roadName
            }
            val centerLat = sumLat / clusterMembers.size.toDouble()
            val centerLng = sumLng / clusterMembers.size.toDouble()

            val signatures = signatureBuckets.mapIndexed { idx, members ->
                val band = members.first().band
                val freqsMhz = members.mapNotNull {
                    sanitizeFrequencyMhzForBand(
                        band,
                        it.frequencyMhz ?: Bogey.normalizeGhzToMhz(it.frequencyGhz)
                    )
                }
                val avgFreq = if (freqsMhz.isNotEmpty()) {
                    val avgMhz = freqsMhz.average().roundToInt()
                    if (isValidFrequencyForBand(band, avgMhz)) Bogey.mhzToGhz(avgMhz) else null
                } else {
                    null
                }
                val avgPeakTen = members.map { it.peakStrengthTen }.average()
                val maxPeakTen = members.maxOf { it.peakStrengthTen }
                val avgBearing = AutoMuteIntelligenceEngine.circularMeanBearingDeg(
                    members.mapNotNull { it.bearingDeg }
                )
                val sigLastSeen = members.maxOf { it.endedAtMs.coerceAtLeast(it.startedAtMs) }
                val matchedZone = members.firstNotNullOfOrNull { m ->
                    AutoMuteIntelligenceEngine.findMatchingRadarEncounterMuteZone(m, activeRadarZones)
                } ?: AutoMuteIntelligenceEngine.findMatchingRadarZoneAtPoint(
                    lat = centerLat,
                    lng = centerLng,
                    band = band,
                    frequencyGhz = avgFreq,
                    bearingDeg = avgBearing,
                    zones = activeRadarZones
                )

                val freqLabel = when {
                    band == RadarBand.LASER -> "Laser (LIDAR)"
                    avgFreq != null && isValidFrequencyGhzForBand(band, avgFreq) ->
                        "${band.displayName} ${String.format(Locale.US, "%.3f GHz", avgFreq)}"
                    else -> "${band.displayName}-Band"
                }

                val isProtected = AutoMuteIntelligenceEngine.isRadarBandProtected(band)
                HeatmapClusterSignature(
                    id = "sig_${seed.id}_${band.name}_$idx",
                    band = band,
                    frequencyGhz = avgFreq,
                    displayLabel = freqLabel,
                    sessionCount = members.size,
                    avgPeakStrengthTen = avgPeakTen,
                    maxPeakStrengthTen = maxPeakTen,
                    avgBearingDeg = avgBearing,
                    isProtected = isProtected,
                    canGeofenceMute = !isProtected && AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(band),
                    isMuted = matchedZone != null,
                    matchedZone = matchedZone,
                    lastSeenMs = sigLastSeen,
                    encounters = members.sortedByDescending { it.endedAtMs }
                )
            }.sortedWith(
                compareBy<HeatmapClusterSignature> { bandSortPriority(it.band) }
                    .thenByDescending { it.sessionCount }
            )

            val activeSessions = signatures.filter { !it.isMuted }.sumOf { it.sessionCount }
            val mutedSessions = signatures.filter { it.isMuted }.sumOf { it.sessionCount }
            val dominantBand = signatures
                .filter { !it.isMuted }
                .firstOrNull()?.band
                ?: signatures.first().band

            out.add(
                HeatmapSpatialCluster(
                    id = "scluster_${seed.id}",
                    centerLat = centerLat,
                    centerLng = centerLng,
                    roadName = roadName.ifBlank { "Nearby Corridor" },
                    totalSessionCount = clusterMembers.size,
                    activeSessionCount = activeSessions,
                    mutedSessionCount = mutedSessions,
                    dominantBand = dominantBand,
                    signatures = signatures,
                    peakHoursSummary = summarizeHours(clusterMembers.map { it.startedAtMs }, reusableCal),
                    lastSeenMs = lastSeenMs
                )
            )
        }

        out.sortWith(
            compareByDescending<HeatmapSpatialCluster> { it.totalSessionCount }
                .thenByDescending { it.lastSeenMs }
        )
        return out
    }

    fun buildUnifiedHeatmapGroups(
        radarEncounters: List<AlertEncounter>,
        sabreAlerts: List<SabreHistoricalAlert>,
        zones: List<AutoMuteZoneEntity>,
        includeRadar: Boolean = true,
        includeSabre: Boolean = true,
        visibleBands: Set<RadarBand> = RadarBand.entries.toSet(),
        radarRadiusMeters: Double = AutoMuteIntelligenceEngine.DEFAULT_RADAR_GROUP_RADIUS_METERS,
        sabreRadiusMeters: Double = AutoMuteIntelligenceEngine.DEFAULT_SABRE_GROUP_RADIUS_METERS,
        alreadyZoneFiltered: Boolean = false
    ): List<HeatmapAlertGroup> {
        val groups = ArrayList<HeatmapAlertGroup>()

        if (includeRadar && radarEncounters.isNotEmpty()) {
            val baseRadar = if (alreadyZoneFiltered) {
                radarEncounters
            } else {
                AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(radarEncounters, zones)
            }
            val activeRadar = baseRadar.filter { !it.isJunked && it.band != RadarBand.UNKNOWN && it.band in visibleBands }
            groups.addAll(groupRadarEncounters(activeRadar, radarRadiusMeters))
        }

        if (includeSabre && sabreAlerts.isNotEmpty()) {
            val activeSabre = if (alreadyZoneFiltered) {
                sabreAlerts
            } else {
                AutoMuteIntelligenceEngine.filterUnmutedSabreHistory(sabreAlerts, zones)
            }
            groups.addAll(groupSabreAlerts(activeSabre, sabreRadiusMeters))
        }

        groups.sortWith(
            compareByDescending<HeatmapAlertGroup> { it.hitCount }
                .thenByDescending { it.lastSeenMs }
        )
        return groups
    }

    private fun groupRadarEncounters(
        encounters: List<AlertEncounter>,
        radiusMeters: Double
    ): List<HeatmapAlertGroup> {
        val validEncounters = encounters.filter { it.band != RadarBand.UNKNOWN }
        if (validEncounters.isEmpty()) return emptyList()
        val sorted = validEncounters.sortedByDescending { it.endedAtMs }
        val consumed = BooleanArray(sorted.size)
        val out = ArrayList<HeatmapAlertGroup>()
        val reusableCal = Calendar.getInstance()
        val maxLatDeltaDeg = (radiusMeters / METERS_PER_DEGREE_LAT) * 1.15

        for (i in sorted.indices) {
            if (consumed[i]) continue
            consumed[i] = true
            val seed = sorted[i]
            val seedPt = LatLngPoint(seed.lat, seed.lng)
            val cosLat = cos(Math.toRadians(seed.lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
            val maxLngDeltaDeg = maxLatDeltaDeg / cosLat

            val members = ArrayList<AlertEncounter>(4)
            members.add(seed)

            val seedMhz = sanitizeFrequencyMhzForBand(
                seed.band,
                seed.frequencyMhz ?: Bogey.normalizeGhzToMhz(seed.frequencyGhz)
            )
            for (j in (i + 1) until sorted.size) {
                if (consumed[j]) continue
                val cand = sorted[j]
                if (cand.band != seed.band) continue
                val rawDLng = abs(cand.lng - seed.lng)
                val wrappedDLng = min(rawDLng, 360.0 - rawDLng)
                if (abs(cand.lat - seed.lat) > maxLatDeltaDeg || wrappedDLng > maxLngDeltaDeg) continue
                val candMhz = sanitizeFrequencyMhzForBand(
                    cand.band,
                    cand.frequencyMhz ?: Bogey.normalizeGhzToMhz(cand.frequencyGhz)
                )
                if (seedMhz != null && candMhz != null &&
                    !RadarSignalIntelligence.frequenciesMatchMhz(seedMhz, candMhz, 5)
                ) {
                    continue
                }
                if (AheadFilter.haversineMeters(seedPt, LatLngPoint(cand.lat, cand.lng)) <= radiusMeters) {
                    consumed[j] = true
                    members.add(cand)
                }
            }

            var sumLat = 0.0
            var sumLng = 0.0
            var sumBars = 0.0
            var maxBars = 0
            var firstMs = Long.MAX_VALUE
            var lastMs = 0L
            var roadName = ""
            var aiNote: String? = null
            val freqBucketsMhz = HashMap<Int, Int>()

            for (m in members) {
                sumLat += m.lat
                sumLng += m.lng
                sumBars += m.peakBars
                if (m.peakBars > maxBars) maxBars = m.peakBars
                if (m.startedAtMs < firstMs) firstMs = m.startedAtMs
                if (m.endedAtMs > lastMs) lastMs = m.endedAtMs
                if (roadName.isEmpty() && m.roadName.isNotBlank()) roadName = m.roadName
                if (aiNote == null && !m.aiExplanation.isNullOrBlank()) aiNote = m.aiExplanation
                sanitizeFrequencyMhzForBand(
                    m.band,
                    m.frequencyMhz ?: Bogey.normalizeGhzToMhz(m.frequencyGhz)
                )?.let { mhz ->
                    val bucketMhz = ((mhz + 5) / 10) * 10
                    if (isValidFrequencyForBand(seed.band, bucketMhz)) {
                        freqBucketsMhz[bucketMhz] = (freqBucketsMhz[bucketMhz] ?: 0) + 1
                    }
                }
            }

            val inv = 1.0 / members.size.toDouble()
            val dominantFreq = freqBucketsMhz.maxByOrNull { it.value }?.key
                ?.takeIf { isValidFrequencyForBand(seed.band, it) }
                ?.let { Bogey.mhzToGhz(it) }
                ?: sanitizeFrequencyGhzForBand(seed.band, seed.frequencyGhz)
            val protectedBand = AutoMuteIntelligenceEngine.isRadarBandProtected(seed.band)
            out.add(
                HeatmapAlertGroup(
                    id = "rgrp_${seed.id}",
                    source = AlertSource.RADAR,
                    centerLat = sumLat * inv,
                    centerLng = sumLng * inv,
                    roadName = roadName.ifBlank { "Nearby Corridor" },
                    hitCount = members.size,
                    radarBand = seed.band,
                    frequencyGhz = dominantFreq,
                    avgPeakBars = sumBars * inv,
                    maxPeakBars = maxBars,
                    peakHoursSummary = summarizeHours(members.map { it.startedAtMs }, reusableCal),
                    firstSeenMs = if (firstMs == Long.MAX_VALUE) lastMs else firstMs,
                    lastSeenMs = lastMs,
                    isProtectedKaOrLaser = protectedBand,
                    canAutoMute = !protectedBand && AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(seed.band),
                    suggestedRadiusMeters = 180.0,
                    aiInsight = aiNote,
                    radarEncounters = members
                )
            )
        }
        return out
    }

    private fun groupSabreAlerts(
        alerts: List<SabreHistoricalAlert>,
        radiusMeters: Double
    ): List<HeatmapAlertGroup> {
        if (alerts.isEmpty()) return emptyList()
        val sorted = alerts.sortedByDescending { it.lastSeenMs }
        val consumed = BooleanArray(sorted.size)
        val out = ArrayList<HeatmapAlertGroup>()
        val reusableCal = Calendar.getInstance()
        val maxLatDeltaDeg = (radiusMeters / METERS_PER_DEGREE_LAT) * 1.15

        for (i in sorted.indices) {
            if (consumed[i]) continue
            consumed[i] = true
            val seed = sorted[i]
            val seedPt = LatLngPoint(seed.lat, seed.lng)
            val cosLat = cos(Math.toRadians(seed.lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
            val maxLngDeltaDeg = maxLatDeltaDeg / cosLat

            val members = ArrayList<SabreHistoricalAlert>(4)
            members.add(seed)

            for (j in (i + 1) until sorted.size) {
                if (consumed[j]) continue
                val cand = sorted[j]
                if (cand.type != seed.type) continue
                val rawDLng = abs(cand.lng - seed.lng)
                val wrappedDLng = min(rawDLng, 360.0 - rawDLng)
                if (abs(cand.lat - seed.lat) > maxLatDeltaDeg || wrappedDLng > maxLngDeltaDeg) continue
                if (AheadFilter.haversineMeters(seedPt, LatLngPoint(cand.lat, cand.lng)) <= radiusMeters) {
                    consumed[j] = true
                    members.add(cand)
                }
            }

            var sumLat = 0.0
            var sumLng = 0.0
            var totalHits = 0
            var firstMs = Long.MAX_VALUE
            var lastMs = 0L
            var roadName = ""
            for (m in members) {
                sumLat += m.lat
                sumLng += m.lng
                totalHits += m.hitCount.coerceAtLeast(1)
                if (m.firstSeenMs < firstMs) firstMs = m.firstSeenMs
                if (m.lastSeenMs > lastMs) lastMs = m.lastSeenMs
                if (roadName.isEmpty() && m.roadName.isNotBlank()) roadName = m.roadName
            }
            val inv = 1.0 / members.size.toDouble()
            out.add(
                HeatmapAlertGroup(
                    id = "sgrp_${seed.id}",
                    source = AlertSource.SABRE,
                    centerLat = sumLat * inv,
                    centerLng = sumLng * inv,
                    roadName = roadName.ifBlank { "SABRE Corridor" },
                    hitCount = totalHits,
                    sabreType = seed.type,
                    peakHoursSummary = summarizeHours(members.map { it.lastSeenMs }, reusableCal),
                    firstSeenMs = if (firstMs == Long.MAX_VALUE) lastMs else firstMs,
                    lastSeenMs = lastMs,
                    isProtectedKaOrLaser = false,
                    canAutoMute = true,
                    suggestedRadiusMeters = 220.0,
                    sabreAlerts = members
                )
            )
        }
        return out
    }

    private fun bandSortPriority(band: RadarBand): Int = when (band) {
        RadarBand.LASER -> 0
        RadarBand.KA -> 1
        RadarBand.MRCD, RadarBand.GATSO -> 2
        RadarBand.POP -> 3
        RadarBand.K -> 4
        RadarBand.X -> 5
        RadarBand.UNKNOWN -> 6
    }

    internal fun summarizeHours(timestampsMs: List<Long>, cal: Calendar): String {
        if (timestampsMs.isEmpty()) return "Any time"
        val buckets = IntArray(4)
        for (ts in timestampsMs) {
            if (ts <= 0L) continue
            cal.timeInMillis = ts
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
}
