package com.example.service

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.LatLngPoint
import java.util.UUID

/**
 * Monitors GPS signal health to detect entries into parking garages, tunnels, and dead zones.
 *
 * When GPS drops (no fresh fix for >= [GPS_LOSS_TIMEOUT_MS] or severe accuracy degradation > [DEGRADED_ACCURACY_METERS]):
 * 1. Captures the last known approximate GPS entry coordinates.
 * 2. If the entry matches a saved [GpsLossZone], automatically activates full radar mute until GPS lock recovers.
 * 3. Otherwise surfaces a 1-tap prompt so the driver can mute radar immediately AND save the entry zone for future visits.
 * 4. Automatically releases GPS-loss mute the moment a valid GPS fix recovers (`accuracy <= RECOVERY_ACCURACY_METERS`).
 */
class GpsSignalLossMonitor {

    companion object {
        const val GPS_LOSS_TIMEOUT_MS: Long = 6_500L
        const val DEGRADED_ACCURACY_METERS: Float = 85f
        const val RECOVERY_ACCURACY_METERS: Float = 38f
        const val DEFAULT_ZONE_RADIUS_METERS: Double = 150.0
    }

    private var lastGoodLocation: Location? = null
    private var lastGoodRoadName: String = ""
    private var lastGoodFixAtMs: Long = 0L
    private var state: GpsLossMuteState = GpsLossMuteState()
    private var dismissedPromptForCurrentOutage: Boolean = false

    fun currentState(): GpsLossMuteState = state

    fun onLocationUpdate(
        location: Location,
        roadName: String,
        savedZones: List<GpsLossZone>,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        val accuracy = if (location.hasAccuracy()) location.accuracy else 12f
        val isDegraded = accuracy > DEGRADED_ACCURACY_METERS

        if (!isDegraded) {
            lastGoodLocation = Location(location)
            if (roadName.isNotBlank()) lastGoodRoadName = roadName
            lastGoodFixAtMs = nowMs

            // GPS lock recovered — release any active GPS-loss mute cleanly
            if (state.isGpsLost && accuracy <= RECOVERY_ACCURACY_METERS) {
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state to null
        }

        // Severe accuracy drop counts as entering a GPS dead zone / garage
        return evaluateSignalLoss(savedZones, nowMs)
    }

    fun onWatchdogTick(
        savedZones: List<GpsLossZone>,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        if (lastGoodFixAtMs <= 0L) return state to null
        val elapsed = nowMs - lastGoodFixAtMs
        if (elapsed < GPS_LOSS_TIMEOUT_MS) return state to null
        return evaluateSignalLoss(savedZones, nowMs)
    }

    private fun evaluateSignalLoss(
        savedZones: List<GpsLossZone>,
        nowMs: Long
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        val entry = lastGoodLocation ?: return state to null
        val entryPt = LatLngPoint(entry.latitude, entry.longitude)
        val matched = findMatchingZone(entryPt, savedZones)

        if (state.isGpsLost) {
            // If user just saved this zone during the outage, promote to muted
            if (matched != null && !state.isMutedForGpsLoss) {
                state = state.copy(
                    isMutedForGpsLoss = true,
                    matchedZoneId = matched.id,
                    matchedZoneLabel = matched.label,
                    shouldPromptSaveZone = false
                )
                return state to matched
            }
            return state to null
        }

        state = if (matched != null) {
            GpsLossMuteState(
                isGpsLost = true,
                isMutedForGpsLoss = true,
                entryLat = entry.latitude,
                entryLng = entry.longitude,
                entryRoadName = lastGoodRoadName,
                matchedZoneId = matched.id,
                matchedZoneLabel = matched.label,
                shouldPromptSaveZone = false,
                lostSinceMs = nowMs
            )
        } else {
            GpsLossMuteState(
                isGpsLost = true,
                isMutedForGpsLoss = false,
                entryLat = entry.latitude,
                entryLng = entry.longitude,
                entryRoadName = lastGoodRoadName,
                matchedZoneId = null,
                matchedZoneLabel = null,
                shouldPromptSaveZone = !dismissedPromptForCurrentOutage,
                lostSinceMs = nowMs
            )
        }
        return state to matched
    }

    /**
     * Activates mute for the active GPS-loss episode and builds a persistent [GpsLossZone]
     * anchored at the last known approximate GPS entry location.
     */
    fun confirmMuteAndBuildZone(
        customLabel: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        val lat = state.entryLat ?: lastGoodLocation?.latitude ?: return state to null
        val lng = state.entryLng ?: lastGoodLocation?.longitude ?: return state to null
        val label = customLabel?.takeIf { it.isNotBlank() }
            ?: state.entryRoadName.takeIf { it.isNotBlank() }?.let { "$it Garage / Dead Zone" }
            ?: "Parking Garage Dead Zone"
        val zone = GpsLossZone(
            id = "gps_loss_${UUID.randomUUID()}",
            label = label,
            entryLat = lat,
            entryLng = lng,
            radiusMeters = DEFAULT_ZONE_RADIUS_METERS,
            hitCount = 1,
            enabled = true,
            createdAtMs = nowMs,
            lastTriggeredAtMs = nowMs
        )
        state = state.copy(
            isGpsLost = true,
            isMutedForGpsLoss = true,
            matchedZoneId = zone.id,
            matchedZoneLabel = zone.label,
            shouldPromptSaveZone = false,
            lostSinceMs = if (state.lostSinceMs > 0L) state.lostSinceMs else nowMs
        )
        return state to zone
    }

    fun dismissSavePrompt(): GpsLossMuteState {
        dismissedPromptForCurrentOutage = true
        state = state.copy(shouldPromptSaveZone = false)
        return state
    }

    fun reset() {
        lastGoodLocation = null
        lastGoodRoadName = ""
        lastGoodFixAtMs = 0L
        dismissedPromptForCurrentOutage = false
        state = GpsLossMuteState()
    }

    internal fun findMatchingZone(entryPt: LatLngPoint, zones: List<GpsLossZone>): GpsLossZone? {
        return zones
            .filter { it.enabled }
            .minByOrNull { zone ->
                AheadFilter.haversineMeters(entryPt, LatLngPoint(zone.entryLat, zone.entryLng))
            }
            ?.takeIf { zone ->
                AheadFilter.haversineMeters(entryPt, LatLngPoint(zone.entryLat, zone.entryLng)) <= zone.radiusMeters
            }
    }
}
