package com.example.trip

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.AverageSpeedZoneState
import com.example.state.LatLngPoint
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import kotlin.math.max

/**
 * Tracks section-control (Average Speed Enforcement) zones.
 * Computes live average speed across the zone, distance remaining, over/under limit status,
 * and recommended steady cruise speed to exit the zone at or under the posted limit.
 */
class AverageSpeedZoneTracker {

    private var activeZoneId: String? = null
    private var roadName: String = ""
    private var speedLimitMph: Int = 55
    private var totalDistanceMiles: Double = 0.0
    private var distanceCoveredMiles: Double = 0.0
    private var zoneStartedAtMs: Long = 0L
    private var lastSampleAtMs: Long = 0L
    private var lastSamplePoint: LatLngPoint? = null
    private var isSimulatedZone: Boolean = false

    @Synchronized
    fun isActive(): Boolean = activeZoneId != null

    /**
     * Starts or updates an average-speed enforcement zone based on nearby camera/section-control alerts
     * or an active simulated test zone.
     */
    @Synchronized
    fun onLocationAndAlerts(
        location: Location,
        speedMph: Double,
        postedLimitMph: Int?,
        alertsAhead: List<RoadAlert>,
        enabled: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): AverageSpeedZoneState {
        if (!enabled) {
            if (activeZoneId != null) clearZone()
            return AverageSpeedZoneState(active = false)
        }

        val currentId = activeZoneId
        if (currentId == null) {
            val triggerCamera = alertsAhead.firstOrNull { alert ->
                alert.type == SabreAlertType.CAMERA &&
                    alert.distanceMiles <= 0.18 &&
                    (alert.description.contains("average", ignoreCase = true) ||
                        alert.description.contains("section", ignoreCase = true) ||
                        alert.label.contains("average", ignoreCase = true))
            }
            if (triggerCamera != null) {
                startZone(
                    zoneId = triggerCamera.id,
                    road = triggerCamera.roadName.ifBlank { "Enforced Section" },
                    limitMph = (postedLimitMph ?: 55).coerceIn(20, 85),
                    totalMiles = 2.0,
                    location = LatLngPoint(location.latitude, location.longitude),
                    simulated = false,
                    nowMs = nowMs
                )
            } else {
                return AverageSpeedZoneState(active = false)
            }
        }

        val pt = LatLngPoint(location.latitude, location.longitude)
        val dtMs = (nowMs - lastSampleAtMs).coerceIn(0L, 15_000L)
        val prevPt = lastSamplePoint

        val stepMiles = when {
            isSimulatedZone && dtMs > 0L -> {
                // In simulation mode, integrate vehicle speed cleanly even when parked indoors during tests
                val simSpeed = if (speedMph >= 5.0) speedMph else (speedLimitMph + 6).toDouble()
                simSpeed * (dtMs / 3_600_000.0)
            }
            prevPt != null && dtMs > 0L -> {
                val movedMeters = AheadFilter.haversineMeters(prevPt, pt)
                if (movedMeters in 0.5..2_500.0) movedMeters / 1609.344 else 0.0
            }
            else -> 0.0
        }

        distanceCoveredMiles += stepMiles
        lastSamplePoint = pt
        lastSampleAtMs = nowMs

        if (distanceCoveredMiles >= totalDistanceMiles) {
            clearZone()
            return AverageSpeedZoneState(active = false)
        }

        val elapsedHours = ((nowMs - zoneStartedAtMs).coerceAtLeast(1_000L)) / 3_600_000.0
        val avgMph = (distanceCoveredMiles / elapsedHours).coerceIn(0.0, 160.0)
        val remainingMiles = (totalDistanceMiles - distanceCoveredMiles).coerceAtLeast(0.0)

        // Calculate max allowed average speed for the remaining distance so full-zone average <= speedLimitMph
        val targetTotalHours = totalDistanceMiles / speedLimitMph.toDouble()
        val remainingAllowedHours = targetTotalHours - elapsedHours
        val recommendedExitMph = if (remainingAllowedHours > 0.0005 && remainingMiles > 0.01) {
            (remainingMiles / remainingAllowedHours).coerceIn(15.0, speedLimitMph.toDouble())
        } else if (avgMph > speedLimitMph) {
            max(15.0, speedLimitMph - (avgMph - speedLimitMph)).coerceIn(15.0, speedLimitMph.toDouble())
        } else {
            speedLimitMph.toDouble()
        }

        return AverageSpeedZoneState(
            zoneId = activeZoneId.orEmpty(),
            roadName = roadName,
            speedLimitMph = speedLimitMph,
            totalDistanceMiles = totalDistanceMiles,
            distanceRemainingMiles = remainingMiles,
            currentAverageMph = avgMph,
            recommendedExitSpeedMph = recommendedExitMph,
            isOverLimit = avgMph > speedLimitMph + 0.5,
            active = true,
            isSimulated = isSimulatedZone
        )
    }

    @Synchronized
    fun toggleSimulator(
        location: Location?,
        postedLimitMph: Int?,
        nowMs: Long = System.currentTimeMillis()
    ): AverageSpeedZoneState {
        if (activeZoneId != null && isSimulatedZone) {
            clearZone()
            return AverageSpeedZoneState(active = false)
        }
        val pt = location?.let { LatLngPoint(it.latitude, it.longitude) } ?: LatLngPoint(34.0522, -118.2437)
        val limit = (postedLimitMph ?: 55).coerceIn(25, 80)
        startZone(
            zoneId = "sim_avg_zone_${nowMs}",
            road = "Test Avg-Speed Corridor",
            limitMph = limit,
            totalMiles = 2.0,
            location = pt,
            simulated = true,
            nowMs = nowMs
        )
        // Seed 0.40 miles slightly above limit so HUD immediately previews realistic average & recommendation
        distanceCoveredMiles = 0.40
        zoneStartedAtMs = nowMs - 22_000L // ~65.5 mph initial avg
        val elapsedHours = 22_000.0 / 3_600_000.0
        val avgMph = distanceCoveredMiles / elapsedHours
        val remainingMiles = totalDistanceMiles - distanceCoveredMiles
        val targetHours = totalDistanceMiles / limit.toDouble()
        val rec = (remainingMiles / (targetHours - elapsedHours).coerceAtLeast(0.001)).coerceIn(15.0, limit.toDouble())

        return AverageSpeedZoneState(
            zoneId = activeZoneId.orEmpty(),
            roadName = roadName,
            speedLimitMph = limit,
            totalDistanceMiles = totalDistanceMiles,
            distanceRemainingMiles = remainingMiles,
            currentAverageMph = avgMph,
            recommendedExitSpeedMph = rec,
            isOverLimit = avgMph > limit + 0.5,
            active = true,
            isSimulated = true
        )
    }

    @Synchronized
    fun startZone(
        zoneId: String,
        road: String,
        limitMph: Int,
        totalMiles: Double,
        location: LatLngPoint,
        simulated: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        activeZoneId = zoneId
        roadName = road
        speedLimitMph = limitMph
        totalDistanceMiles = totalMiles.coerceAtLeast(0.25)
        distanceCoveredMiles = 0.0
        zoneStartedAtMs = nowMs
        lastSampleAtMs = nowMs
        lastSamplePoint = location
        isSimulatedZone = simulated
    }

    @Synchronized
    fun clearZone() {
        activeZoneId = null
        roadName = ""
        totalDistanceMiles = 0.0
        distanceCoveredMiles = 0.0
        zoneStartedAtMs = 0L
        lastSampleAtMs = 0L
        lastSamplePoint = null
        isSimulatedZone = false
    }
}
