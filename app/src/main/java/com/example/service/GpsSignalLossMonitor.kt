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
        const val AUTO_DISMISS_ACCURACY_METERS: Float = 20f
        const val AUTO_DISMISS_MIN_SPEED_MPH: Double = 3.0
        const val MOVING_FALSE_GARAGE_GUARD_MPH: Double = 5.0
        const val DEFAULT_ZONE_RADIUS_METERS: Double = 150.0
        /** Maximum vehicle/GNSS speed (mph) at which direct geofence Garage Mute may activate. */
        const val GARAGE_GEOFENCE_MAX_SPEED_MPH: Double = 12.0
        /** Speed exit hysteresis ceiling (mph) for retaining an already-active geofence Garage Mute inside a zone. */
        const val GARAGE_GEOFENCE_EXIT_SPEED_MPH: Double = 15.0
        /** Spatial exit buffer beyond `zone.radiusMeters` to prevent driveway-edge GPS jitter chattering. */
        const val GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS: Double = 15.0
        private const val MPS_TO_MPH: Double = 2.23693629

        data class GeofenceGarageEvaluation(
            val isGeofenceGarageMuteActive: Boolean,
            val matchedZone: GpsLossZone? = null,
            val distanceMeters: Double? = null,
            val retainedByExitHysteresis: Boolean = false
        )

        /**
         * Returns true when [state] represents an active geofence-triggered Garage Mute
         * (saved zone matched directly without requiring GNSS signal loss).
         */
        fun isGeofenceGarageMuteState(state: GpsLossMuteState): Boolean =
            state.isMutedForGpsLoss && !state.isGpsLost && !state.matchedZoneId.isNullOrBlank()

        /**
         * Pure, JVM-testable evaluator for direct geofence Garage / Mute Zone containment.
         *
         * - Activates immediately when inside an enabled zone (`distance <= zone.radiusMeters`)
         *   and vehicle/GNSS speed is `<= [maxSpeedMph]` (`12.0 mph`), without waiting for GNSS
         *   accuracy degradation (`> 35 m` / `> 85 m`) or signal-loss timeout.
         * - When already active in [activeZoneId], holds active geofence mute across driveway-edge
         *   jitter up to `zone.radiusMeters + [exitHysteresisMeters]` (`+15 m`) and up to
         *   `[exitSpeedMph]` (`15.0 mph`), exiting cleanly above `[exitSpeedMph]` or outside
         *   `zone.radiusMeters + [exitHysteresisMeters]`.
         */
        fun evaluateGeofenceGarageZone(
            lat: Double,
            lng: Double,
            speedMph: Double?,
            savedZones: List<GpsLossZone>,
            activeZoneId: String? = null,
            maxSpeedMph: Double = GARAGE_GEOFENCE_MAX_SPEED_MPH,
            exitHysteresisMeters: Double = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS,
            exitSpeedMph: Double = GARAGE_GEOFENCE_EXIT_SPEED_MPH
        ): GeofenceGarageEvaluation {
            if (!lat.isFinite() || !lng.isFinite()) {
                return GeofenceGarageEvaluation(isGeofenceGarageMuteActive = false)
            }
            if (speedMph != null && !speedMph.isFinite()) {
                return GeofenceGarageEvaluation(isGeofenceGarageMuteActive = false)
            }
            val effectiveExitSpeedMph = maxOf(maxSpeedMph, exitSpeedMph)
            val hasActiveZone = !activeZoneId.isNullOrBlank()
            if (speedMph != null) {
                if (!hasActiveZone && speedMph > maxSpeedMph) {
                    return GeofenceGarageEvaluation(isGeofenceGarageMuteActive = false)
                }
                if (hasActiveZone && speedMph > effectiveExitSpeedMph) {
                    return GeofenceGarageEvaluation(isGeofenceGarageMuteActive = false)
                }
            }
            val enabledZones = savedZones.filter { zone ->
                zone.enabled &&
                    zone.radiusMeters.isFinite() &&
                    zone.radiusMeters > 0.0 &&
                    zone.entryLat.isFinite() &&
                    zone.entryLng.isFinite()
            }
            if (enabledZones.isEmpty()) {
                return GeofenceGarageEvaluation(isGeofenceGarageMuteActive = false)
            }

            val point = LatLngPoint(lat, lng)
            val canEnterNewZone = speedMph == null || speedMph <= maxSpeedMph
            if (canEnterNewZone) {
                var bestInsideZone: GpsLossZone? = null
                var bestInsideDist = Double.POSITIVE_INFINITY
                for (zone in enabledZones) {
                    val distMeters = AheadFilter.haversineMeters(point, LatLngPoint(zone.entryLat, zone.entryLng))
                    if (distMeters <= zone.radiusMeters && distMeters < bestInsideDist) {
                        bestInsideZone = zone
                        bestInsideDist = distMeters
                    }
                }
                if (bestInsideZone != null) {
                    return GeofenceGarageEvaluation(
                        isGeofenceGarageMuteActive = true,
                        matchedZone = bestInsideZone,
                        distanceMeters = bestInsideDist,
                        retainedByExitHysteresis = false
                    )
                }
            }

            if (hasActiveZone) {
                val activeZone = enabledZones.firstOrNull { it.id == activeZoneId }
                if (activeZone != null) {
                    val distMeters = AheadFilter.haversineMeters(point, LatLngPoint(activeZone.entryLat, activeZone.entryLng))
                    val exitRadiusMeters = activeZone.radiusMeters + exitHysteresisMeters.coerceAtLeast(0.0)
                    if (distMeters <= exitRadiusMeters) {
                        return GeofenceGarageEvaluation(
                            isGeofenceGarageMuteActive = true,
                            matchedZone = activeZone,
                            distanceMeters = distMeters,
                            retainedByExitHysteresis = distMeters > activeZone.radiusMeters || !canEnterNewZone
                        )
                    }
                }
            }

            return GeofenceGarageEvaluation(isGeofenceGarageMuteActive = false)
        }

        /**
         * Hook for state/service callers (e.g. `RadarAppState` / `RadarForegroundService`) to check
         * whether an active saved-zone Garage Mute (with `isGpsLost` either `false` or `true`)
         * should be retained inside the zone within exit hysteresis and `<= [exitSpeedMph]`.
         */
        fun shouldRetainGeofenceGarageMute(
            state: GpsLossMuteState,
            lat: Double?,
            lng: Double?,
            speedMph: Double?,
            savedZones: List<GpsLossZone>,
            maxSpeedMph: Double = GARAGE_GEOFENCE_MAX_SPEED_MPH,
            exitHysteresisMeters: Double = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS,
            exitSpeedMph: Double = GARAGE_GEOFENCE_EXIT_SPEED_MPH
        ): Boolean {
            if (!state.isMutedForGpsLoss || state.matchedZoneId.isNullOrBlank()) return false
            val effectiveExitSpeedMph = maxOf(maxSpeedMph, exitSpeedMph)
            if (lat == null || lng == null) {
                return speedMph == null || (speedMph.isFinite() && speedMph <= effectiveExitSpeedMph)
            }
            return evaluateGeofenceGarageZone(
                lat = lat,
                lng = lng,
                speedMph = speedMph,
                savedZones = savedZones,
                activeZoneId = state.matchedZoneId,
                maxSpeedMph = maxSpeedMph,
                exitHysteresisMeters = exitHysteresisMeters,
                exitSpeedMph = effectiveExitSpeedMph
            ).isGeofenceGarageMuteActive
        }

        /**
         * Returns true when either live GNSS lock speed or fresh CarHardware wheel speed is at or
         * above [MOVING_FALSE_GARAGE_GUARD_MPH] (`5.0 mph`), guarding against false parking-garage
         * triggers during active driving or pocket GNSS (`36m–85m`) operation.
         */
        fun isMovingFalseGarageGuarded(
            liveGnssSpeedMph: Double? = null,
            carHardwareSpeedMph: Double? = null
        ): Boolean {
            val gnssMoving = liveGnssSpeedMph != null &&
                liveGnssSpeedMph.isFinite() &&
                liveGnssSpeedMph >= MOVING_FALSE_GARAGE_GUARD_MPH
            val wheelMoving = carHardwareSpeedMph != null &&
                carHardwareSpeedMph.isFinite() &&
                carHardwareSpeedMph >= MOVING_FALSE_GARAGE_GUARD_MPH
            return gnssMoving || wheelMoving
        }

        /**
         * Pure, JVM-testable equivalent of [shouldAutoDismissGpsLoss] operating on raw accuracy/speed values.
         */
        fun shouldAutoDismissGpsLossValues(
            accuracyMeters: Float?,
            speedMph: Double? = null,
            carHardwareSpeedMph: Double? = null,
            isDeadReckoning: Boolean = false
        ): Boolean {
            if (isMovingFalseGarageGuarded(carHardwareSpeedMph = carHardwareSpeedMph)) {
                return true
            }
            if (isDeadReckoning) return false
            val accuracy = accuracyMeters ?: return false
            if (!accuracy.isFinite() || accuracy <= 0f) {
                return false
            }
            val resolvedSpeedMph = if (speedMph != null && speedMph.isFinite()) speedMph else 0.0
            if (accuracy < AUTO_DISMISS_ACCURACY_METERS && resolvedSpeedMph > AUTO_DISMISS_MIN_SPEED_MPH) {
                return true
            }
            // Pocket GNSS (36m..85m) moving continuity guard: active >= 5 mph GPS:LOCK clears false garage
            return accuracy <= DEGRADED_ACCURACY_METERS &&
                isMovingFalseGarageGuarded(liveGnssSpeedMph = resolvedSpeedMph)
        }

        /**
         * Returns true the moment a live (non-dead-reckoned) GNSS fix has valid horizontal
         * accuracy `< 20m` and vehicle movement `> 3 mph`, OR when active driving (`>= 5 mph`
         * via live GNSS lock `<= 85m` or CarHardware wheel speed) guards against a false garage
         * banner, signaling immediate auto-dismiss of any active `GPS SIGNAL LOST` state.
         */
        fun shouldAutoDismissGpsLoss(
            location: Location?,
            speedMph: Double? = null,
            carHardwareSpeedMph: Double? = null
        ): Boolean {
            if (isMovingFalseGarageGuarded(carHardwareSpeedMph = carHardwareSpeedMph)) {
                return true
            }
            if (location == null) return false
            if (location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) return false
            val accuracy = if (location.hasAccuracy()) location.accuracy else 12f
            val resolvedSpeedMph = when {
                speedMph != null && speedMph.isFinite() -> speedMph
                location.hasSpeed() && location.speed.isFinite() -> location.speed * MPS_TO_MPH
                else -> 0.0
            }
            return shouldAutoDismissGpsLossValues(
                accuracyMeters = accuracy,
                speedMph = resolvedSpeedMph,
                carHardwareSpeedMph = carHardwareSpeedMph,
                isDeadReckoning = false
            )
        }
    }

    private var lastGoodLocation: Location? = null
    private var lastGoodLat: Double? = null
    private var lastGoodLng: Double? = null
    private var lastGoodRoadName: String = ""
    private var lastGoodFixAtMs: Long = 0L
    private var activeGeofenceZoneId: String? = null
    private var state: GpsLossMuteState = GpsLossMuteState()
    private var dismissedPromptForCurrentOutage: Boolean = false

    fun currentState(): GpsLossMuteState = state

    fun isGeofenceGarageMuteActive(): Boolean = isGeofenceGarageMuteState(state)

    fun onLocationUpdate(
        location: Location,
        roadName: String,
        savedZones: List<GpsLossZone>,
        nowMs: Long = System.currentTimeMillis(),
        speedMph: Double? = null,
        carHardwareSpeedMph: Double? = null
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        if (location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) {
            return state to null
        }
        val accuracy = if (location.hasAccuracy() && location.accuracy.isFinite() && location.accuracy > 0f) {
            location.accuracy
        } else {
            12f
        }
        val isDegraded = accuracy > DEGRADED_ACCURACY_METERS
        if (!isDegraded) {
            lastGoodLocation = Location(location)
        }
        val locationSpeedMph = if (location.hasSpeed() && location.speed.isFinite()) {
            location.speed * MPS_TO_MPH
        } else {
            null
        }
        val effectiveGnssSpeed = when {
            speedMph != null && speedMph.isFinite() && locationSpeedMph != null -> maxOf(speedMph, locationSpeedMph)
            speedMph != null && speedMph.isFinite() -> speedMph
            else -> locationSpeedMph
        }
        return onCoordinatesUpdate(
            lat = location.latitude,
            lng = location.longitude,
            accuracyMeters = accuracy,
            roadName = roadName,
            savedZones = savedZones,
            nowMs = nowMs,
            speedMph = effectiveGnssSpeed,
            carHardwareSpeedMph = carHardwareSpeedMph,
            isDeadReckoning = false
        )
    }

    /**
     * Pure, JVM-testable location update evaluator supporting BOTH:
     * 1. Direct geofence Garage Mute inside enabled [savedZones] at `<= 12.0 mph` (without waiting
     *    for GNSS accuracy degradation `> 35 m` / `> 85 m` or timeout), with clean exit hysteresis.
     * 2. Existing degraded-GPS / signal-loss garage detection and moving false-garage guard.
     */
    fun onCoordinatesUpdate(
        lat: Double,
        lng: Double,
        accuracyMeters: Float,
        roadName: String = "",
        savedZones: List<GpsLossZone>,
        nowMs: Long = System.currentTimeMillis(),
        speedMph: Double? = null,
        carHardwareSpeedMph: Double? = null,
        isDeadReckoning: Boolean = false
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        if (isDeadReckoning) {
            return state to null
        }
        val isDegraded = !accuracyMeters.isFinite() || accuracyMeters <= 0f || accuracyMeters > DEGRADED_ACCURACY_METERS
        val resolvedGnssSpeedMph = if (!isDegraded && speedMph != null && speedMph.isFinite()) {
            speedMph
        } else {
            null
        }
        val effectiveVehicleSpeedMph = listOfNotNull(
            carHardwareSpeedMph?.takeIf { it.isFinite() },
            speedMph?.takeIf { it.isFinite() }
        ).maxOrNull()
        val movingGuardActive = isMovingFalseGarageGuarded(
            liveGnssSpeedMph = resolvedGnssSpeedMph,
            carHardwareSpeedMph = carHardwareSpeedMph
        )

        if (!isDegraded) {
            lastGoodLat = lat
            lastGoodLng = lng
            if (roadName.isNotBlank()) lastGoodRoadName = roadName
            lastGoodFixAtMs = nowMs

            // Direct geofence Garage / Mute Zone containment (enter <= 12.0 mph, retain <= 15.0 mph)
            val geofenceEval = evaluateGeofenceGarageZone(
                lat = lat,
                lng = lng,
                speedMph = effectiveVehicleSpeedMph,
                savedZones = savedZones,
                activeZoneId = activeGeofenceZoneId ?: state.matchedZoneId.takeIf { state.isMutedForGpsLoss }
            )
            if (geofenceEval.isGeofenceGarageMuteActive && geofenceEval.matchedZone != null) {
                val zone = geofenceEval.matchedZone
                val wasAlreadyMutedForSameZone = state.isMutedForGpsLoss && state.matchedZoneId == zone.id
                activeGeofenceZoneId = zone.id
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState(
                    isGpsLost = false,
                    isMutedForGpsLoss = true,
                    entryLat = lat,
                    entryLng = lng,
                    entryRoadName = roadName.ifBlank { lastGoodRoadName },
                    matchedZoneId = zone.id,
                    matchedZoneLabel = zone.label,
                    shouldPromptSaveZone = false,
                    lostSinceMs = if (wasAlreadyMutedForSameZone && state.lostSinceMs > 0L) state.lostSinceMs else nowMs
                )
                return state to (if (wasAlreadyMutedForSameZone) null else zone)
            }

            // Outside enabled garage geofence (or speed > 12.0 mph): release any active geofence-only Garage Mute
            activeGeofenceZoneId = null
            if (isGeofenceGarageMuteState(state)) {
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
                return state to null
            }

            // Immediate auto-dismiss on crisp GNSS lock (< 20m, > 3 mph) or moving false-garage guard (>= 5 mph)
            if (shouldAutoDismissGpsLossValues(accuracyMeters, speedMph, carHardwareSpeedMph, isDeadReckoning = false)) {
                if (state.isGpsLost || state.shouldPromptSaveZone || state.isMutedForGpsLoss) {
                    dismissedPromptForCurrentOutage = false
                    state = GpsLossMuteState()
                }
                return state to null
            }

            // GPS lock recovered (or moving pocket GNSS continuity) — release any active GPS-loss mute cleanly
            if (state.isGpsLost && (accuracyMeters <= RECOVERY_ACCURACY_METERS || movingGuardActive)) {
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state to null
        }

        // If moving above 15.0 mph exit hysteresis during degraded fix, never remain stuck in geofence-only Garage Mute
        if (effectiveVehicleSpeedMph != null && effectiveVehicleSpeedMph > GARAGE_GEOFENCE_EXIT_SPEED_MPH) {
            activeGeofenceZoneId = null
            if (isGeofenceGarageMuteState(state)) {
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
        }

        // Moving false-garage guard: when wheel speed >= 5 mph, suppress unconfirmed parking-garage prompts
        if (movingGuardActive) {
            if (state.isGpsLost && !state.isMutedForGpsLoss) {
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
        nowMs: Long = System.currentTimeMillis(),
        liveGnssSpeedMph: Double? = null,
        carHardwareSpeedMph: Double? = null,
        inExplicitTunnel: Boolean = false
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        val maxKnownSpeedMph = listOfNotNull(
            liveGnssSpeedMph?.takeIf { it.isFinite() },
            carHardwareSpeedMph?.takeIf { it.isFinite() }
        ).maxOrNull()
        if (isGeofenceGarageMuteState(state)) {
            if (maxKnownSpeedMph != null && maxKnownSpeedMph > GARAGE_GEOFENCE_EXIT_SPEED_MPH) {
                activeGeofenceZoneId = null
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state to null
        }
        if (!inExplicitTunnel && isMovingFalseGarageGuarded(liveGnssSpeedMph, carHardwareSpeedMph)) {
            if (state.isGpsLost && !state.isMutedForGpsLoss) {
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state to null
        }
        if (lastGoodFixAtMs <= 0L) return state to null
        val elapsed = nowMs - lastGoodFixAtMs
        if (elapsed < GPS_LOSS_TIMEOUT_MS) return state to null
        return evaluateSignalLoss(savedZones, nowMs)
    }

    fun clearFalseGarageIfMoving(
        liveGnssSpeedMph: Double? = null,
        carHardwareSpeedMph: Double? = null,
        inExplicitTunnel: Boolean = false
    ): GpsLossMuteState {
        val maxKnownSpeedMph = listOfNotNull(
            liveGnssSpeedMph?.takeIf { it.isFinite() },
            carHardwareSpeedMph?.takeIf { it.isFinite() }
        ).maxOrNull()
        if (maxKnownSpeedMph != null && maxKnownSpeedMph > GARAGE_GEOFENCE_EXIT_SPEED_MPH && isGeofenceGarageMuteState(state)) {
            activeGeofenceZoneId = null
            dismissedPromptForCurrentOutage = false
            state = GpsLossMuteState()
            return state
        }
        if (!inExplicitTunnel &&
            isMovingFalseGarageGuarded(liveGnssSpeedMph, carHardwareSpeedMph) &&
            (state.shouldPromptSaveZone || (state.isGpsLost && !state.isMutedForGpsLoss))
        ) {
            dismissedPromptForCurrentOutage = false
            state = GpsLossMuteState()
        }
        return state
    }

    private fun evaluateSignalLoss(
        savedZones: List<GpsLossZone>,
        nowMs: Long
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        val entryLat = lastGoodLat ?: lastGoodLocation?.latitude ?: return state to null
        val entryLng = lastGoodLng ?: lastGoodLocation?.longitude ?: return state to null
        val entryPt = LatLngPoint(entryLat, entryLng)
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

        val previouslyMutedForSameZone = state.isMutedForGpsLoss && matched != null && state.matchedZoneId == matched.id
        state = if (matched != null) {
            activeGeofenceZoneId = matched.id
            GpsLossMuteState(
                isGpsLost = true,
                isMutedForGpsLoss = true,
                entryLat = entryLat,
                entryLng = entryLng,
                entryRoadName = lastGoodRoadName,
                matchedZoneId = matched.id,
                matchedZoneLabel = matched.label,
                shouldPromptSaveZone = false,
                lostSinceMs = if (previouslyMutedForSameZone && state.lostSinceMs > 0L) state.lostSinceMs else nowMs
            )
        } else {
            activeGeofenceZoneId = null
            GpsLossMuteState(
                isGpsLost = true,
                isMutedForGpsLoss = false,
                entryLat = entryLat,
                entryLng = entryLng,
                entryRoadName = lastGoodRoadName,
                matchedZoneId = null,
                matchedZoneLabel = null,
                shouldPromptSaveZone = !dismissedPromptForCurrentOutage,
                lostSinceMs = nowMs
            )
        }
        return state to (if (previouslyMutedForSameZone) null else matched)
    }

    /**
     * Activates mute for the active GPS-loss episode and builds a persistent [GpsLossZone]
     * anchored at the last known approximate GPS entry location.
     */
    fun confirmMuteAndBuildZone(
        customLabel: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        val lat = state.entryLat ?: lastGoodLat ?: lastGoodLocation?.latitude ?: return state to null
        val lng = state.entryLng ?: lastGoodLng ?: lastGoodLocation?.longitude ?: return state to null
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
        activeGeofenceZoneId = zone.id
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
        lastGoodLat = null
        lastGoodLng = null
        lastGoodRoadName = ""
        lastGoodFixAtMs = 0L
        activeGeofenceZoneId = null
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
