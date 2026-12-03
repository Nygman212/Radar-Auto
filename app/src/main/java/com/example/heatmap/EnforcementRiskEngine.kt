package com.example.heatmap

import com.example.sabre.AheadFilter
import com.example.state.AircraftTarget
import com.example.state.EnforcementRiskState
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.R8TelemetryRecord
import com.example.state.RadarBand
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.ThreatDistanceFormatter
import com.example.state.ThreatRouteSegment
import com.example.state.TrafficIncident
import com.example.state.UnidenAlert
import kotlin.math.roundToInt

/**
 * Pure computational engine computing:
 * 1) Real-time 0-100 Enforcement Risk Score fusing historical clusters, live SABRE traps,
 *    active/recent R8 Ka/Laser/MRCD hits, and confirmed LE aircraft.
 * 2) Segmented threat-colored route polylines for Phone & Android Auto maps.
 */
object EnforcementRiskEngine {

    const val CORRELATED_THREAT_RISK_BOOST: Int = 25
    private const val RECENT_R8_WINDOW_MS = 180_000L
    private const val NEARBY_CLUSTER_RADIUS_M = 3_218.0 // 2.0 mi

    fun scoreToTier(score: Int): RiskTier = when {
        score >= 80 -> RiskTier.CRITICAL
        score >= 55 -> RiskTier.HIGH
        score >= 30 -> RiskTier.MODERATE
        else -> RiskTier.LOW
    }

    fun computeRiskState(
        carPoint: LatLngPoint?,
        clusters: List<HeatMapCluster>,
        aheadAlerts: List<RoadAlert>,
        activeRadar: UnidenAlert?,
        recentR8Telemetry: List<R8TelemetryRecord>,
        aircraftTargets: List<AircraftTarget>,
        nowMs: Long = System.currentTimeMillis(),
        routePoints: List<LatLngPoint> = emptyList(),
        vehicleBearingDeg: Double? = null,
        activeBogeys: List<com.example.state.Bogey> = emptyList()
    ): EnforcementRiskState {
        val factors = mutableListOf<String>()
        val syncedAheadAlerts = com.example.state.ActiveThreatResolver.synchronizeAlerts(
            alerts = aheadAlerts,
            carPoint = carPoint
        )
        val directionallyValidAlerts = if (routePoints.size >= 2 || vehicleBearingDeg != null) {
            AheadFilter.filterAlertsByDirection(
                alerts = syncedAheadAlerts,
                routePoints = routePoints,
                vehicleBearingDeg = vehicleBearingDeg
            )
        } else {
            syncedAheadAlerts
        }

        // 1. Historical heatmap clusters within 2 miles (0-35 pts)
        val nearbyClusters = if (carPoint != null) {
            clusters.filter {
                AheadFilter.haversineMeters(
                    carPoint,
                    LatLngPoint(it.centerLat, it.centerLng)
                ) <= NEARBY_CLUSTER_RADIUS_M
            }
        } else {
            emptyList()
        }
        val clusterWeightSum = nearbyClusters.sumOf { it.threatScore }
        val heatmapPts = when {
            clusterWeightSum <= 0.0 -> 0
            else -> (clusterWeightSum * 3.5).roundToInt().coerceIn(5, 35)
        }
        if (heatmapPts > 0) {
            val topRoad = nearbyClusters.maxByOrNull { it.threatScore }?.roadName?.takeIf { it.isNotBlank() }
            factors.add(if (topRoad != null) "Hotspot ($topRoad)" else "${nearbyClusters.size} Cluster(s)")
        }

        // 2. Live SABRE enforcement reports ahead (0-35 pts) — POLICE/SPEED_TRAP/CAMERA bidirectional
        val enforcementAhead = directionallyValidAlerts.filter {
            AheadFilter.isBidirectionalPoliceException(it.type)
        }
        val sabrePts = if (enforcementAhead.isEmpty()) {
            0
        } else {
            val closestDist = enforcementAhead.minOf { it.distanceMiles }
            val proximityScore = when {
                closestDist <= 0.6 -> 32
                closestDist <= 1.5 -> 24
                closestDist <= 3.0 -> 15
                else -> 8
            }
            val extraCountBoost = ((enforcementAhead.size - 1) * 4).coerceAtMost(8)
            (proximityScore + extraCountBoost).coerceIn(0, 35)
        }
        if (sabrePts > 0) {
            val closest = enforcementAhead.minByOrNull { it.distanceMiles }
            val distText = ThreatDistanceFormatter.formatDistanceMiles(closest?.distanceMiles ?: 0.0)
            factors.add("${closest?.label ?: "Police"} $distText")
        }

        // 3. Active or recent R8 Ka/Laser/MRCD/POP alerts (0-20 pts) — strictly ignoring any bogey where isJunked == true
        val nonJunkedBogeys = activeBogeys.filterNot { it.isJunked }
        val primaryBogeyAlert = nonJunkedBogeys
            .firstOrNull { it.isPriority }
            ?.toUnidenAlert(timestampMs = nowMs)
            ?: nonJunkedBogeys.firstOrNull()?.toUnidenAlert(timestampMs = nowMs)
        val effectiveRadar = activeRadar?.takeUnless { it.isJunked } ?: primaryBogeyAlert

        val recentThreats = recentR8Telemetry.filter { rec ->
            !rec.alert.isJunked &&
                (nowMs - rec.recordedAtMs) <= RECENT_R8_WINDOW_MS &&
                (rec.alert.band == RadarBand.KA ||
                    rec.alert.band == RadarBand.LASER ||
                    rec.alert.band == RadarBand.MRCD ||
                    rec.alert.band == RadarBand.GATSO ||
                    rec.alert.band == RadarBand.POP)
        }
        val radarPts = when {
            effectiveRadar?.band == RadarBand.LASER -> 20
            effectiveRadar?.band == RadarBand.KA ||
                effectiveRadar?.band == RadarBand.MRCD ||
                effectiveRadar?.band == RadarBand.GATSO ||
                effectiveRadar?.band == RadarBand.POP ->
                if (effectiveRadar.signalBars >= 5) 20 else 16
            effectiveRadar?.band == RadarBand.K && effectiveRadar.isCorrelatedThreat -> 16
            recentThreats.isNotEmpty() -> 11
            else -> 0
        }
        if (radarPts > 0) {
            val label = effectiveRadar?.band?.displayName ?: recentThreats.last().alert.band.displayName
            factors.add(if (effectiveRadar != null) "Live $label Hit" else "Recent $label Hit")
        }

        // 4. Confirmed Law Enforcement / Orbiting Aircraft overhead (0-20 pts)
        val leAircraft = aircraftTargets.filter { it.isLikelyLawEnforcementOrbit }
        val aircraftPts = if (leAircraft.isNotEmpty()) {
            val hasOrbit = leAircraft.any { it.orbitDetected }
            if (hasOrbit) 20 else 14
        } else {
            0
        }
        if (aircraftPts > 0) {
            val first = leAircraft.first()
            factors.add(if (first.orbitDetected) "Orbiting Aircraft (${first.callsign})" else "Patrol Air (${first.callsign})")
        }

        // 5. Uniden R8 + WzSabre Cross-Correlated Confidence Boost (+25 pts, capped at 100)
        val correlatedBoost = if (effectiveRadar?.isCorrelatedThreat == true) {
            factors.add(0, "CONFIRMED THREAT")
            CORRELATED_THREAT_RISK_BOOST
        } else {
            0
        }

        val total = (heatmapPts + sabrePts + radarPts + aircraftPts + correlatedBoost).coerceIn(0, 100)
        return EnforcementRiskState(
            score = total,
            tier = scoreToTier(total),
            factors = factors.take(3),
            heatmapPoints = heatmapPts,
            sabrePoints = sabrePts,
            radarPoints = radarPts,
            aircraftPoints = aircraftPts,
            correlatedThreatBoost = correlatedBoost,
            updatedAtMs = nowMs
        )
    }

    /**
     * Splits an active route polyline into ~420m contiguous risk-colored segments by evaluating
     * nearby heatmap clusters, live SABRE enforcement reports, and TomTom traffic incidents.
     */
    fun segmentRouteByRisk(
        routePoints: List<LatLngPoint>,
        clusters: List<HeatMapCluster>,
        alertsAhead: List<RoadAlert>,
        trafficIncidents: List<TrafficIncident>,
        vehicleBearingDeg: Double? = null
    ): List<ThreatRouteSegment> {
        if (routePoints.size < 2) return emptyList()
        val directionallyValidAlerts = AheadFilter.filterAlertsByDirection(
            alerts = alertsAhead,
            routePoints = routePoints,
            vehicleBearingDeg = vehicleBearingDeg
        )

        val targetChunkMeters = 420.0
        val chunks = mutableListOf<List<LatLngPoint>>()
        var currentChunk = mutableListOf<LatLngPoint>()
        currentChunk.add(routePoints.first())
        var accumulatedMeters = 0.0

        for (i in 1 until routePoints.size) {
            val prev = routePoints[i - 1]
            val curr = routePoints[i]
            currentChunk.add(curr)
            accumulatedMeters += AheadFilter.haversineMeters(prev, curr)
            if (accumulatedMeters >= targetChunkMeters && chunks.size < 44) {
                chunks.add(currentChunk)
                currentChunk = mutableListOf(curr)
                accumulatedMeters = 0.0
            }
        }
        if (currentChunk.size >= 2 || chunks.isEmpty()) {
            chunks.add(currentChunk)
        }

        return chunks.mapNotNull { chunkPts ->
            if (chunkPts.size < 2) return@mapNotNull null
            val mid = chunkPts[chunkPts.size / 2]

            var bestScore = 0
            var reason: String? = null

            directionallyValidAlerts.forEach { a ->
                val d = AheadFilter.haversineMeters(mid, LatLngPoint(a.lat, a.lng))
                if (d <= 550.0) {
                    val pts = when (a.type) {
                        SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> 85
                        SabreAlertType.CAMERA -> 65
                        SabreAlertType.ACCIDENT -> 55
                        else -> 32
                    }
                    if (pts > bestScore) {
                        bestScore = pts
                        reason = a.label
                    }
                }
            }

            clusters.forEach { c ->
                val d = AheadFilter.haversineMeters(mid, LatLngPoint(c.centerLat, c.centerLng))
                if (d <= 500.0) {
                    val pts = when {
                        c.threatScore >= 6.0 || c.dominantBand == RadarBand.LASER -> 70
                        c.threatScore >= 3.0 || c.dominantBand == RadarBand.KA -> 55
                        else -> 32
                    }
                    if (pts > bestScore) {
                        bestScore = pts
                        reason = "${c.dominantBand.displayName} Hotspot"
                    }
                }
            }

            trafficIncidents.forEach { inc ->
                val d = AheadFilter.haversineMeters(mid, LatLngPoint(inc.lat, inc.lng))
                if (d <= 450.0) {
                    val pts = if (inc.isCritical) 60 else 35
                    if (pts > bestScore) {
                        bestScore = pts
                        reason = inc.category.label
                    }
                }
            }

            ThreatRouteSegment(
                points = chunkPts,
                riskTier = scoreToTier(bestScore),
                reason = reason
            )
        }
    }
}
