package com.example.service

import android.location.Location
import android.location.LocationManager
import com.example.sabre.AheadFilter
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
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
        const val GARAGE_GEOFENCE_MAX_SPEED_MPH: Double = 15.0
        /** Speed exit hysteresis ceiling (mph) for retaining an already-active geofence Garage Mute inside a zone. */
        const val GARAGE_GEOFENCE_EXIT_SPEED_MPH: Double = 17.0
        /** Continuous valid speed duration above [GARAGE_GEOFENCE_EXIT_SPEED_MPH] required before unmuting inside a garage zone. */
        const val GARAGE_UNMUTE_SPIKE_DELAY_MS: Long = 2_500L
        /** Maximum gap between consecutive valid speed ticks for continuous spike-hold accumulation. */
        const val GARAGE_UNMUTE_SPIKE_MAX_TICK_GAP_MS: Long = 2_000L
        /** Spatial exit buffer beyond `zone.radiusMeters` to prevent driveway-edge GPS jitter chattering. */
        const val GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS: Double = 15.0
        /** Horizontal accuracy ceiling (meters) qualifying a live non-DR GNSS fix as a crisp outdoor lock. */
        const val GARAGE_CRISP_LOCK_RELEASE_ACCURACY_METERS: Float = 25.0f
        /** Consecutive crisp outdoor GNSS fixes required to auto-release an active Saved Garage Mute. */
        const val GARAGE_CRISP_LOCK_RELEASE_CONSECUTIVE_FIXES: Int = 2
        /** Minimum continuous solid-lock span (ms) for any single source to release Garage Mute immediately. */
        const val GARAGE_SOLID_LOCK_RELEASE_HOLD_MS: Long = 2_000L
        /** Maximum gap (ms) allowed between consecutive solid-lock ticks (rejects sporadic work-garage pings). */
        const val GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS: Long = 1_500L
        /** Minimum consecutive solid-lock ticks required before a source qualifies for 2s Garage Release. */
        const val GARAGE_SOLID_LOCK_MIN_CONSECUTIVE_TICKS: Int = 3
        /** Maximum raw horizontal accuracy (meters) qualifying a true satellite or CAR_LOC fix as solid. */
        const val GARAGE_SOLID_LOCK_MAX_ACCURACY_METERS: Float = GARAGE_CRISP_LOCK_RELEASE_ACCURACY_METERS
        const val SOLID_LOCK_RELEASE_HOLD_MS: Long = GARAGE_SOLID_LOCK_RELEASE_HOLD_MS
        const val SOLID_LOCK_SOURCE_STALE_MS: Long = GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS
        /** Minimum sustained R8w `GPS:LOST` duration (ms) inside a saved garage zone (`<= 15 mph`) to arm Garage Mode. */
        const val DETECTOR_GPS_LOST_GARAGE_ARM_MIN_DURATION_MS: Long = 2_000L
        /** Minimum phone GNSS satellites `usedInFix` qualifying a real outdoor sky-view satellite lock. */
        const val GNSS_MIN_SATELLITES_FOR_OUTDOOR_LOCK: Int = 4
        /** Maximum staleness (ms) of a `GnssStatus` callback sample when corroborating satellite sky lock. */
        const val GNSS_STATUS_FRESHNESS_MS: Long = 4_000L
        const val OUTDOOR_SKY_LOCK_MIN_SATELLITES_USED: Int = 4
        const val OUTDOOR_SKY_LOCK_MAX_ACCURACY_METERS: Float = 15.0f
        const val OUTDOOR_CRISP_DEPARTURE_MAX_ACCURACY_METERS: Float = 6.0f
        const val OUTDOOR_CORROBORATED_PHONE_MAX_ACCURACY_METERS: Float = 12.0f
        const val OUTDOOR_DEPARTURE_MIN_SPEED_MPH: Double = 2.5
        const val OUTDOOR_DEPARTURE_MIN_DISPLACEMENT_METERS: Double = 15.0
        private const val MPS_TO_MPH: Double = 2.23693629

        enum class SolidLockSource {
            PHONE_GNSS,
            CAR_LOC,
            R8W_GPS
        }

        data class GeofenceGarageEvaluation(
            val isGeofenceGarageMuteActive: Boolean,
            val matchedZone: GpsLossZone? = null,
            val distanceMeters: Double? = null,
            val retainedByExitHysteresis: Boolean = false
        )

        data class GarageSpeedSpikeHoldResult(
            val shouldRetainMute: Boolean,
            val nextPendingSinceMs: Long?,
            val nextLastValidTickMs: Long
        )

        /**
         * Pure-JVM shared evaluator determining whether GPS-loss / saved-garage muting applies to [band].
         *
         * - Returns `false` when GPS-loss/garage mute is inactive (`!isGpsLossActive`).
         * - Returns `true` for non-protected bands (`K`, `X`, `MRCD`, `GATSO`, `UNKNOWN`).
         * - For protected bands (`KA`, `LASER`, `POP`), returns `false` during unplanned road GPS loss
         *   (`matchedZoneId.isNullOrBlank()`) or when [matchedZoneId] is in [exemptGarageZoneIds];
         *   otherwise delegates to [allowKaInGarage], [allowLaserInGarage], or [allowPopInGarage].
         */
        fun shouldApplyGpsLossMuteForBand(
            isGpsLossActive: Boolean,
            matchedZoneId: String?,
            band: RadarBand,
            allowKaInGarage: Boolean = true,
            allowLaserInGarage: Boolean = true,
            allowPopInGarage: Boolean = true,
            exemptGarageZoneIds: Set<String> = emptySet()
        ): Boolean {
            if (!isGpsLossActive) return false
            return when (band) {
                RadarBand.KA -> {
                    val zoneId = matchedZoneId?.takeIf { it.isNotBlank() } ?: return false
                    if (zoneId in exemptGarageZoneIds) false else allowKaInGarage
                }
                RadarBand.LASER -> {
                    val zoneId = matchedZoneId?.takeIf { it.isNotBlank() } ?: return false
                    if (zoneId in exemptGarageZoneIds) false else allowLaserInGarage
                }
                RadarBand.POP -> {
                    val zoneId = matchedZoneId?.takeIf { it.isNotBlank() } ?: return false
                    if (zoneId in exemptGarageZoneIds) false else allowPopInGarage
                }
                RadarBand.K,
                RadarBand.X,
                RadarBand.MRCD,
                RadarBand.GATSO,
                RadarBand.UNKNOWN -> true
            }
        }

        fun shouldApplyGpsLossMuteForBand(
            state: GpsLossMuteState,
            band: RadarBand,
            settings: RadarHudSettings
        ): Boolean = shouldApplyGpsLossMuteForBand(
            isGpsLossActive = state.isMutedForGpsLoss,
            matchedZoneId = state.matchedZoneId,
            band = band,
            allowKaInGarage = settings.garageMuteAllowKa,
            allowLaserInGarage = settings.garageMuteAllowLaser,
            allowPopInGarage = settings.garageMuteAllowPop,
            exemptGarageZoneIds = settings.garagePriorityExemptZoneIds
        )

        /**
         * Pure-JVM evaluator requiring continuous valid speed readings above [exitSpeedMph] for at
         * least [spikeDelayMs] (`2,500 ms`) with consecutive tick gaps `<= [maxTickGapMs]` (`2,000 ms`)
         * before releasing an in-zone Garage Mute.
         */
        fun evaluateGarageSpeedSpikeHold(
            speedMph: Double?,
            nowMs: Long,
            currentPendingSinceMs: Long?,
            currentLastValidTickMs: Long,
            exitSpeedMph: Double = GARAGE_GEOFENCE_EXIT_SPEED_MPH,
            spikeDelayMs: Long = GARAGE_UNMUTE_SPIKE_DELAY_MS,
            maxTickGapMs: Long = GARAGE_UNMUTE_SPIKE_MAX_TICK_GAP_MS
        ): GarageSpeedSpikeHoldResult {
            val safeDelayMs = spikeDelayMs.coerceAtLeast(0L)
            val safeMaxGapMs = maxTickGapMs.coerceAtLeast(0L)
            if (speedMph == null || !speedMph.isFinite()) {
                return GarageSpeedSpikeHoldResult(
                    shouldRetainMute = true,
                    nextPendingSinceMs = null,
                    nextLastValidTickMs = 0L
                )
            }
            if (speedMph <= exitSpeedMph) {
                return GarageSpeedSpikeHoldResult(
                    shouldRetainMute = true,
                    nextPendingSinceMs = null,
                    nextLastValidTickMs = 0L
                )
            }
            if (safeDelayMs == 0L) {
                return GarageSpeedSpikeHoldResult(
                    shouldRetainMute = false,
                    nextPendingSinceMs = null,
                    nextLastValidTickMs = 0L
                )
            }
            if (currentPendingSinceMs == null ||
                currentLastValidTickMs <= 0L ||
                (nowMs - currentLastValidTickMs) > safeMaxGapMs ||
                nowMs < currentPendingSinceMs ||
                nowMs < currentLastValidTickMs
            ) {
                return GarageSpeedSpikeHoldResult(
                    shouldRetainMute = true,
                    nextPendingSinceMs = nowMs,
                    nextLastValidTickMs = nowMs
                )
            }
            return if ((nowMs - currentPendingSinceMs) < safeDelayMs) {
                GarageSpeedSpikeHoldResult(
                    shouldRetainMute = true,
                    nextPendingSinceMs = currentPendingSinceMs,
                    nextLastValidTickMs = nowMs
                )
            } else {
                GarageSpeedSpikeHoldResult(
                    shouldRetainMute = false,
                    nextPendingSinceMs = null,
                    nextLastValidTickMs = 0L
                )
            }
        }

        private fun findMatchingEnabledZone(
            entryPt: LatLngPoint,
            zones: List<GpsLossZone>
        ): GpsLossZone? {
            if (!entryPt.lat.isFinite() || !entryPt.lng.isFinite()) return null
            return zones
                .filter { zone ->
                    zone.enabled &&
                        zone.radiusMeters.isFinite() &&
                        zone.radiusMeters > 0.0 &&
                        zone.entryLat.isFinite() &&
                        zone.entryLng.isFinite()
                }
                .minByOrNull { zone ->
                    AheadFilter.haversineMeters(entryPt, LatLngPoint(zone.entryLat, zone.entryLng))
                }
                ?.takeIf { zone ->
                    AheadFilter.haversineMeters(entryPt, LatLngPoint(zone.entryLat, zone.entryLng)) <= zone.radiusMeters
                }
        }

        private fun findSpatiallyInsideActiveZone(
            lat: Double,
            lng: Double,
            activeZoneId: String?,
            savedZones: List<GpsLossZone>,
            exitHysteresisMeters: Double = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
        ): GpsLossZone? {
            if (activeZoneId.isNullOrBlank() || !lat.isFinite() || !lng.isFinite()) return null
            val activeZone = savedZones.firstOrNull { zone ->
                zone.id == activeZoneId &&
                    zone.enabled &&
                    zone.radiusMeters.isFinite() &&
                    zone.radiusMeters > 0.0 &&
                    zone.entryLat.isFinite() &&
                    zone.entryLng.isFinite()
            } ?: return null
            val distMeters = AheadFilter.haversineMeters(
                LatLngPoint(lat, lng),
                LatLngPoint(activeZone.entryLat, activeZone.entryLng)
            )
            val exitRadiusMeters = activeZone.radiusMeters + exitHysteresisMeters.coerceAtLeast(0.0)
            return if (distMeters <= exitRadiusMeters) activeZone else null
        }

        /**
         * Pure-JVM predicate returning `true` when `(lat, lng)` lies inside a matching enabled
         * [GpsLossZone] (or within [exitHysteresisMeters] of [activeZoneId]) and vehicle speed is
         * absent or `<= [maxSpeedMph]` (`GARAGE_GEOFENCE_MAX_SPEED_MPH`, `15.0 mph`).
         */
        fun isPointInsideMatchingZoneAtMaxSpeed(
            lat: Double?,
            lng: Double?,
            speedMph: Double?,
            savedZones: List<GpsLossZone>,
            activeZoneId: String? = null,
            maxSpeedMph: Double = GARAGE_GEOFENCE_MAX_SPEED_MPH,
            exitHysteresisMeters: Double = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
        ): Boolean {
            if (savedZones.isEmpty()) return false
            if (speedMph != null && (!speedMph.isFinite() || speedMph > maxSpeedMph)) {
                return false
            }
            if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite()) {
                return false
            }
            if (findMatchingEnabledZone(LatLngPoint(lat, lng), savedZones) != null) {
                return true
            }
            return !activeZoneId.isNullOrBlank() &&
                findSpatiallyInsideActiveZone(
                    lat = lat,
                    lng = lng,
                    activeZoneId = activeZoneId,
                    savedZones = savedZones,
                    exitHysteresisMeters = exitHysteresisMeters
                ) != null
        }

        /**
         * Pure-JVM fused outdoor sky-lock and corroborated departure evaluator (`[AUD-121-04]`):
         * - Rejects dead-reckoned samples and confirmed indoor satellite loss immediately.
         * - Path A (Phone Sky-Lock): explicit fresh `GnssStatus` with `>= 4` satellites `usedInFix`
         *   and a fresh phone fix in `0.01f..15.0f` m.
         * - Path B (Corroborated Crisp Departure): fresh phone fix in `0.01f..12.0f` m corroborating
         *   a live non-DR crisp fix in `0.01f..6.0f` m alongside cold-start exit-gate clearance,
         *   live speed `>= 2.5 mph`, or displacement `>= 15.0 m` from the garage anchor.
         */
        fun isConfirmedOutdoorSkyOrDepartureLock(
            hasExplicitFreshGnssStatus: Boolean,
            satellitesUsedInFix: Int,
            isIndoorSatelliteLoss: Boolean,
            phoneAccuracyMeters: Float = Float.NaN,
            isPhoneFixStale: Boolean = true,
            bestLiveNonDrAccuracyMeters: Float = Float.NaN,
            isDeadReckoned: Boolean = false,
            passedSolidLockExitGate: Boolean = false,
            liveSpeedMph: Double = 0.0,
            displacementFromGarageAnchorMeters: Double = 0.0
        ): Boolean {
            if (isDeadReckoned || isIndoorSatelliteLoss) return false
            val hasPhoneSkyLock = hasExplicitFreshGnssStatus &&
                satellitesUsedInFix >= OUTDOOR_SKY_LOCK_MIN_SATELLITES_USED &&
                !isPhoneFixStale &&
                phoneAccuracyMeters.isFinite() &&
                phoneAccuracyMeters in 0.01f..OUTDOOR_SKY_LOCK_MAX_ACCURACY_METERS
            if (hasPhoneSkyLock) return true
            return !isPhoneFixStale &&
                phoneAccuracyMeters.isFinite() &&
                phoneAccuracyMeters in 0.01f..OUTDOOR_CORROBORATED_PHONE_MAX_ACCURACY_METERS &&
                bestLiveNonDrAccuracyMeters.isFinite() &&
                bestLiveNonDrAccuracyMeters in 0.01f..OUTDOOR_CRISP_DEPARTURE_MAX_ACCURACY_METERS &&
                (passedSolidLockExitGate ||
                    (liveSpeedMph.isFinite() && liveSpeedMph >= OUTDOOR_DEPARTURE_MIN_SPEED_MPH) ||
                    (displacementFromGarageAnchorMeters.isFinite() &&
                        displacementFromGarageAnchorMeters >= OUTDOOR_DEPARTURE_MIN_DISPLACEMENT_METERS))
        }

        /**
         * Pure-JVM provider eligibility check for `PHONE_GNSS` solid-lock streak progression:
         * accepts hardware `"gps"` ([LocationManager.GPS_PROVIDER]), or `"fused"` strictly when
         * corroborated by an explicit fresh outdoor phone satellite sky-lock.
         */
        fun isEligiblePhoneGnssProviderForSolidLock(
            provider: String?,
            hasExplicitOutdoorPhoneSkyLock: Boolean
        ): Boolean {
            val normalized = provider?.trim() ?: return false
            return when {
                normalized.equals(LocationManager.GPS_PROVIDER, ignoreCase = true) -> true
                normalized.equals("fused", ignoreCase = true) -> hasExplicitOutdoorPhoneSkyLock
                else -> false
            }
        }

        /**
         * Pure-JVM guard determining whether a caller-supplied [hasPerSourceSolidLockRelease] flag
         * qualifies to release or suppress outdoor/saved-garage `GPS:LOST` state:
         * - Rejects dead-reckoned or degraded-accuracy (`> 85 m` / invalid) samples.
         * - Rejects non-qualifying/stale release flags while active `GPS:LOST`
         *   ([isDetectorGpsLost]) holds inside a matching saved zone at
         *   `<= [GARAGE_GEOFENCE_MAX_SPEED_MPH]`, unless overridden by
         *   [hasConfirmedOutdoorSkyOrDepartureLock].
         * - Preserves immediate 2s outdoor solid-lock release on true outdoor fixes.
         */
        fun shouldHonorPerSourceSolidLockRelease(
            hasPerSourceSolidLockRelease: Boolean,
            isDetectorGpsLost: Boolean = false,
            isInMatchingSavedGarageZoneAtGarageSpeed: Boolean = false,
            isDeadReckoning: Boolean = false,
            isSampleAccuracyDegraded: Boolean = false,
            hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
        ): Boolean {
            if (!hasPerSourceSolidLockRelease) return false
            if (isDeadReckoning || isSampleAccuracyDegraded) return false
            val effectiveDetectorGpsLost = isDetectorGpsLost && !hasConfirmedOutdoorSkyOrDepartureLock
            if (effectiveDetectorGpsLost && isInMatchingSavedGarageZoneAtGarageSpeed) return false
            return true
        }

        /**
         * Returns true when [accuracyMeters] represents a valid, live, non-dead-reckoned crisp
         * outdoor GNSS fix (`0 < accuracy <= [crispAccuracyMeters]`, default `25.0 m`).
         */
        fun isCrispOutdoorGpsFix(
            accuracyMeters: Float?,
            isDeadReckoning: Boolean = false,
            crispAccuracyMeters: Float = GARAGE_CRISP_LOCK_RELEASE_ACCURACY_METERS
        ): Boolean = !isDeadReckoning &&
            accuracyMeters != null &&
            accuracyMeters.isFinite() &&
            accuracyMeters > 0f &&
            accuracyMeters <= crispAccuracyMeters

        /**
         * Returns true when [accuracyMeters] is missing, invalid (`<= 0` / non-finite), or exceeds
         * [degradedAccuracyMeters] (`85.0 m`), indicating degraded indoor/garage GNSS reception.
         */
        fun isGpsAccuracyDegraded(
            accuracyMeters: Float?,
            degradedAccuracyMeters: Float = DEGRADED_ACCURACY_METERS
        ): Boolean = accuracyMeters == null ||
            !accuracyMeters.isFinite() ||
            accuracyMeters <= 0f ||
            accuracyMeters > degradedAccuracyMeters

        /**
         * Returns true when [state] represents an active Saved Garage Mute Zone (matched zone ID
         * present with `isMutedForGpsLoss == true`).
         */
        fun isSavedGarageMuteActive(state: GpsLossMuteState): Boolean =
            state.isMutedForGpsLoss && !state.matchedZoneId.isNullOrBlank()

        /**
         * Returns true when an active Saved Garage Mute should auto-release because at least
         * [requiredCrispFixes] consecutive crisp outdoor GNSS fixes have locked.
         */
        fun shouldAutoReleaseGarageMuteForCrispLock(
            state: GpsLossMuteState,
            consecutiveCrispFixes: Int,
            requiredCrispFixes: Int = GARAGE_CRISP_LOCK_RELEASE_CONSECUTIVE_FIXES
        ): Boolean = isSavedGarageMuteActive(state) &&
            consecutiveCrispFixes >= requiredCrispFixes.coerceAtLeast(1)

        internal fun updateSolidLockSourceStreak(
            previous: SolidLockSourceStreak,
            isSolidNow: Boolean,
            nowMs: Long,
            maxTickGapMs: Long = GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS
        ): SolidLockSourceStreak {
            if (!isSolidNow) return SolidLockSourceStreak()
            val safeMaxGapMs = maxTickGapMs.coerceAtLeast(0L)
            return if (
                previous.consecutiveTicks <= 0 ||
                previous.solidSinceMs <= 0L ||
                nowMs < previous.lastSolidTickMs ||
                (nowMs - previous.lastSolidTickMs) > safeMaxGapMs
            ) {
                SolidLockSourceStreak(
                    solidSinceMs = nowMs,
                    lastSolidTickMs = nowMs,
                    consecutiveTicks = 1
                )
            } else {
                previous.copy(
                    lastSolidTickMs = nowMs,
                    consecutiveTicks = previous.consecutiveTicks + 1
                )
            }
        }

        internal fun isSolidLockStreakQualified(
            streak: SolidLockSourceStreak,
            nowMs: Long,
            holdMs: Long = GARAGE_SOLID_LOCK_RELEASE_HOLD_MS,
            maxTickGapMs: Long = GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS,
            minConsecutiveTicks: Int = GARAGE_SOLID_LOCK_MIN_CONSECUTIVE_TICKS,
            minPostLossSinceMs: Long = 0L
        ): Boolean {
            val safeHoldMs = holdMs.coerceAtLeast(0L)
            val safeMaxGapMs = maxTickGapMs.coerceAtLeast(0L)
            val safeMinTicks = minConsecutiveTicks.coerceAtLeast(1)
            if (streak.consecutiveTicks < safeMinTicks ||
                streak.solidSinceMs <= 0L ||
                streak.lastSolidTickMs < streak.solidSinceMs
            ) {
                return false
            }
            if (minPostLossSinceMs > 0L && streak.lastSolidTickMs < minPostLossSinceMs) {
                return false
            }
            val effectiveSolidSinceMs = if (minPostLossSinceMs > 0L) {
                maxOf(streak.solidSinceMs, minPostLossSinceMs)
            } else {
                streak.solidSinceMs
            }
            return (streak.lastSolidTickMs - effectiveSolidSinceMs) >= safeHoldMs &&
                nowMs >= streak.lastSolidTickMs &&
                (nowMs - streak.lastSolidTickMs) <= safeMaxGapMs
        }

        /**
         * Pure-JVM helper determining whether connected detector `GPS:LOST` has persisted for at
         * least [minLostDurationMs] (`2,000 ms`) to arm Garage Mode inside a saved garage zone
         * (or is already latched in an active saved garage mute).
         */
        fun isDetectorGpsLostSustainedForGarageArm(
            isDetectorGpsLostRaw: Boolean,
            detectorGpsLostSinceMs: Long,
            nowMs: Long,
            isAlreadyLatched: Boolean = false,
            minLostDurationMs: Long = DETECTOR_GPS_LOST_GARAGE_ARM_MIN_DURATION_MS
        ): Boolean {
            if (!isDetectorGpsLostRaw) return false
            if (isAlreadyLatched) return true
            if (detectorGpsLostSinceMs <= 0L || nowMs < detectorGpsLostSinceMs) return false
            return (nowMs - detectorGpsLostSinceMs) >= minLostDurationMs.coerceAtLeast(0L)
        }

        /**
         * Pure-JVM helper determining whether a `CAR_LOC` or `PHONE_GNSS` sample qualifies as a
         * real outdoor solid-lock tick rather than an indoor garage cached head-unit INS / Wi-Fi ping.
         */
        fun canQualifyOutdoorSolidLockTick(
            source: SolidLockSource,
            rawIsSolid: Boolean,
            isDetectorGpsLostInSavedGarageZone: Boolean,
            isIndoorPhoneGnssSatelliteLossInSavedGarageZone: Boolean = false,
            hasRealPhoneSatelliteSkyLock: Boolean = true,
            hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
        ): Boolean {
            if (!rawIsSolid) return false
            val effectiveDetectorGpsLost =
                isDetectorGpsLostInSavedGarageZone && !hasConfirmedOutdoorSkyOrDepartureLock
            return when (source) {
                SolidLockSource.R8W_GPS -> !effectiveDetectorGpsLost
                SolidLockSource.CAR_LOC ->
                    !effectiveDetectorGpsLost &&
                        !isIndoorPhoneGnssSatelliteLossInSavedGarageZone
                SolidLockSource.PHONE_GNSS ->
                    !effectiveDetectorGpsLost &&
                        !isIndoorPhoneGnssSatelliteLossInSavedGarageZone &&
                        (hasRealPhoneSatelliteSkyLock || hasConfirmedOutdoorSkyOrDepartureLock)
            }
        }

        internal fun shouldReleaseGarageMuteOnPerSourceSolidLock(
            phoneGnss: SolidLockSourceStreak,
            carLoc: SolidLockSourceStreak,
            detectorGps: SolidLockSourceStreak,
            nowMs: Long,
            holdMs: Long = GARAGE_SOLID_LOCK_RELEASE_HOLD_MS,
            maxTickGapMs: Long = GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS,
            minConsecutiveTicks: Int = GARAGE_SOLID_LOCK_MIN_CONSECUTIVE_TICKS,
            isDetectorGpsLostInSavedGarageZone: Boolean = false,
            isIndoorPhoneGnssSatelliteLossInSavedGarageZone: Boolean = false,
            minPostLossSinceMs: Long = 0L,
            hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
        ): Boolean {
            val effectiveDetectorGpsLost =
                isDetectorGpsLostInSavedGarageZone && !hasConfirmedOutdoorSkyOrDepartureLock
            if (effectiveDetectorGpsLost) return false
            val phoneAndCarEligible = !isIndoorPhoneGnssSatelliteLossInSavedGarageZone
            return (phoneAndCarEligible && isSolidLockStreakQualified(
                streak = phoneGnss,
                nowMs = nowMs,
                holdMs = holdMs,
                maxTickGapMs = maxTickGapMs,
                minConsecutiveTicks = minConsecutiveTicks,
                minPostLossSinceMs = minPostLossSinceMs
            )) || (phoneAndCarEligible && isSolidLockStreakQualified(
                streak = carLoc,
                nowMs = nowMs,
                holdMs = holdMs,
                maxTickGapMs = maxTickGapMs,
                minConsecutiveTicks = minConsecutiveTicks,
                minPostLossSinceMs = minPostLossSinceMs
            )) || isSolidLockStreakQualified(
                streak = detectorGps,
                nowMs = nowMs,
                holdMs = holdMs,
                maxTickGapMs = maxTickGapMs,
                minConsecutiveTicks = minConsecutiveTicks,
                minPostLossSinceMs = minPostLossSinceMs
            )
        }

        /**
         * Pure-JVM helper returning `true` when a single location source has maintained a
         * continuous, non-stale solid lock across confirmed ticks for at least [holdMs] (`2,000 ms`).
         */
        fun isSourceSolidLockHeld(
            lockSinceMs: Long?,
            lastConfirmedAtMs: Long?,
            nowMs: Long,
            holdMs: Long = GARAGE_SOLID_LOCK_RELEASE_HOLD_MS,
            staleMs: Long = GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS,
            minPostLossSinceMs: Long = 0L
        ): Boolean {
            val startMs = lockSinceMs ?: return false
            val confirmedMs = lastConfirmedAtMs ?: return false
            if (startMs <= 0L || confirmedMs <= 0L || nowMs < startMs || confirmedMs < startMs) {
                return false
            }
            if (minPostLossSinceMs > 0L && confirmedMs < minPostLossSinceMs) {
                return false
            }
            val effectiveStartMs = if (minPostLossSinceMs > 0L) {
                maxOf(startMs, minPostLossSinceMs)
            } else {
                startMs
            }
            val safeStaleMs = staleMs.coerceAtLeast(0L)
            val ageMs = nowMs - confirmedMs
            if (ageMs < 0L || ageMs > safeStaleMs) return false
            return (confirmedMs - effectiveStartMs) >= holdMs.coerceAtLeast(0L)
        }

        fun shouldReleaseGarageMuteOnTwoSecondSolidLock(
            isGarageMuteActive: Boolean,
            nowMs: Long,
            phoneGnssLockSinceMs: Long? = null,
            phoneGnssLastFixAtMs: Long? = phoneGnssLockSinceMs,
            carLocLockSinceMs: Long? = null,
            carLocLastFixAtMs: Long? = carLocLockSinceMs,
            r8wLockSinceMs: Long? = null,
            r8wLastConfirmedAtMs: Long? = r8wLockSinceMs,
            holdMs: Long = GARAGE_SOLID_LOCK_RELEASE_HOLD_MS,
            staleMs: Long = GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS,
            isDetectorGpsLostInSavedGarageZone: Boolean = false,
            isIndoorPhoneGnssSatelliteLossInSavedGarageZone: Boolean = false,
            minPostLossSinceMs: Long = 0L,
            hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
        ): Boolean {
            if (!isGarageMuteActive) return false
            val effectiveDetectorGpsLost =
                isDetectorGpsLostInSavedGarageZone && !hasConfirmedOutdoorSkyOrDepartureLock
            if (effectiveDetectorGpsLost) return false
            val phoneAndCarEligible = !isIndoorPhoneGnssSatelliteLossInSavedGarageZone
            return (phoneAndCarEligible && isSourceSolidLockHeld(
                lockSinceMs = phoneGnssLockSinceMs,
                lastConfirmedAtMs = phoneGnssLastFixAtMs,
                nowMs = nowMs,
                holdMs = holdMs,
                staleMs = staleMs,
                minPostLossSinceMs = minPostLossSinceMs
            )) || (phoneAndCarEligible && isSourceSolidLockHeld(
                lockSinceMs = carLocLockSinceMs,
                lastConfirmedAtMs = carLocLastFixAtMs,
                nowMs = nowMs,
                holdMs = holdMs,
                staleMs = staleMs,
                minPostLossSinceMs = minPostLossSinceMs
            )) || isSourceSolidLockHeld(
                lockSinceMs = r8wLockSinceMs,
                lastConfirmedAtMs = r8wLastConfirmedAtMs,
                nowMs = nowMs,
                holdMs = holdMs,
                staleMs = staleMs,
                minPostLossSinceMs = minPostLossSinceMs
            )
        }

        /**
         * Legacy predicate for an active geofence-only Garage Mute state (`isGpsLost == false`).
         * Under GPS-loss-only Garage Mode, Saved Garage Mutes activate only when GPS is lost or
         * degraded (`isGpsLost == true`).
         */
        fun isGeofenceGarageMuteState(state: GpsLossMuteState): Boolean =
            state.isMutedForGpsLoss && !state.isGpsLost && !state.matchedZoneId.isNullOrBlank()

        /**
         * Pure, JVM-testable evaluator for saved Garage / Mute Zone containment.
         *
         * - **GPS-Loss-Only Activation:** Returns inactive (`false`) whenever
         *   `[isGpsSignalDegradedOrLost]` is `false` so crisp outdoor GPS fixes inside a saved
         *   garage radius NEVER activate Garage Mute.
         * - When GPS is actually lost or degraded (`isGpsSignalDegradedOrLost == true`), activates
         *   inside an enabled zone (`distance <= zone.radiusMeters`) at `<= [maxSpeedMph]`
         *   (`15.0 mph`), and retains across driveway-edge jitter up to
         *   `zone.radiusMeters + [exitHysteresisMeters]` (`+15 m`) and `[exitSpeedMph]` (`17.0 mph`).
         */
        fun evaluateGeofenceGarageZone(
            lat: Double,
            lng: Double,
            speedMph: Double?,
            savedZones: List<GpsLossZone>,
            activeZoneId: String? = null,
            maxSpeedMph: Double = GARAGE_GEOFENCE_MAX_SPEED_MPH,
            exitHysteresisMeters: Double = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS,
            exitSpeedMph: Double = GARAGE_GEOFENCE_EXIT_SPEED_MPH,
            isGpsSignalDegradedOrLost: Boolean = false,
            isDetectorGpsLost: Boolean = false,
            hasPerSourceSolidLockRelease: Boolean = false,
            hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
        ): GeofenceGarageEvaluation {
            val effectiveDetectorGpsLost = isDetectorGpsLost && !hasConfirmedOutdoorSkyOrDepartureLock
            val inMatchingZoneAtGarageSpeed = isPointInsideMatchingZoneAtMaxSpeed(
                lat = lat,
                lng = lng,
                speedMph = speedMph,
                savedZones = savedZones,
                activeZoneId = activeZoneId,
                maxSpeedMph = maxSpeedMph,
                exitHysteresisMeters = exitHysteresisMeters
            )
            if (shouldHonorPerSourceSolidLockRelease(
                    hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                    isDetectorGpsLost = effectiveDetectorGpsLost,
                    isInMatchingSavedGarageZoneAtGarageSpeed = inMatchingZoneAtGarageSpeed,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
            ) {
                return GeofenceGarageEvaluation(isGeofenceGarageMuteActive = false)
            }
            if (!isGpsSignalDegradedOrLost && !effectiveDetectorGpsLost) {
                return GeofenceGarageEvaluation(isGeofenceGarageMuteActive = false)
            }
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
         * whether an active saved-zone Garage Mute should be retained while GPS is lost or degraded
         * inside the zone within exit hysteresis and `<= [exitSpeedMph]`.
         *
         * - Returns `false` immediately when `[isGpsSignalDegradedOrLost]` is `false` (defaulting to
         *   `state.isGpsLost`), ensuring crisp outdoor GPS fixes never retain Garage Mute.
         * - Stateless calls (`nowMs == null`) preserve immediate exit above `[exitSpeedMph]`.
         * - Stateful calls (`nowMs != null`) honor the `[spikeDelayMs]` (`2,500 ms`) continuous
         *   speed-spike hold while spatially inside `zone.radiusMeters + [exitHysteresisMeters]`.
         */
        fun shouldRetainGeofenceGarageMute(
            state: GpsLossMuteState,
            lat: Double?,
            lng: Double?,
            speedMph: Double?,
            savedZones: List<GpsLossZone>,
            maxSpeedMph: Double = GARAGE_GEOFENCE_MAX_SPEED_MPH,
            exitHysteresisMeters: Double = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS,
            exitSpeedMph: Double = GARAGE_GEOFENCE_EXIT_SPEED_MPH,
            nowMs: Long? = null,
            spikeDelayMs: Long = GARAGE_UNMUTE_SPIKE_DELAY_MS,
            isGpsSignalDegradedOrLost: Boolean = state.isGpsLost,
            isDetectorGpsLost: Boolean = false,
            hasPerSourceSolidLockRelease: Boolean = false,
            hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
        ): Boolean {
            val effectiveDetectorGpsLost = isDetectorGpsLost && !hasConfirmedOutdoorSkyOrDepartureLock
            val inMatchingZoneAtGarageSpeed = if (lat != null && lng != null) {
                isPointInsideMatchingZoneAtMaxSpeed(
                    lat = lat,
                    lng = lng,
                    speedMph = speedMph,
                    savedZones = savedZones,
                    activeZoneId = state.matchedZoneId,
                    maxSpeedMph = maxSpeedMph,
                    exitHysteresisMeters = exitHysteresisMeters
                )
            } else {
                !state.matchedZoneId.isNullOrBlank() &&
                    (speedMph == null || (speedMph.isFinite() && speedMph <= maxSpeedMph))
            }
            if (shouldHonorPerSourceSolidLockRelease(
                    hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                    isDetectorGpsLost = effectiveDetectorGpsLost,
                    isInMatchingSavedGarageZoneAtGarageSpeed = inMatchingZoneAtGarageSpeed,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
            ) {
                return false
            }
            if (!state.isMutedForGpsLoss || state.matchedZoneId.isNullOrBlank()) return false
            if (!isGpsSignalDegradedOrLost && !effectiveDetectorGpsLost) return false
            val effectiveExitSpeedMph = maxOf(maxSpeedMph, exitSpeedMph)
            if (nowMs == null) {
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
                    exitSpeedMph = effectiveExitSpeedMph,
                    isGpsSignalDegradedOrLost = isGpsSignalDegradedOrLost,
                    isDetectorGpsLost = effectiveDetectorGpsLost,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                ).isGeofenceGarageMuteActive
            }
            if (lat != null && lng != null) {
                val insideActiveZone = findSpatiallyInsideActiveZone(
                    lat = lat,
                    lng = lng,
                    activeZoneId = state.matchedZoneId,
                    savedZones = savedZones,
                    exitHysteresisMeters = exitHysteresisMeters
                )
                if (insideActiveZone == null) {
                    return evaluateGeofenceGarageZone(
                        lat = lat,
                        lng = lng,
                        speedMph = speedMph,
                        savedZones = savedZones,
                        activeZoneId = state.matchedZoneId,
                        maxSpeedMph = maxSpeedMph,
                        exitHysteresisMeters = exitHysteresisMeters,
                        exitSpeedMph = effectiveExitSpeedMph,
                        isGpsSignalDegradedOrLost = isGpsSignalDegradedOrLost,
                        isDetectorGpsLost = effectiveDetectorGpsLost,
                        hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                    ).isGeofenceGarageMuteActive
                }
            }
            return evaluateGarageSpeedSpikeHold(
                speedMph = speedMph,
                nowMs = nowMs,
                currentPendingSinceMs = state.speedExitPendingSinceMs,
                currentLastValidTickMs = state.lastValidSpeedExitTickMs,
                exitSpeedMph = effectiveExitSpeedMph,
                spikeDelayMs = spikeDelayMs
            ).shouldRetainMute
        }

        /**
         * Pure-JVM stateful speed transition helper for `RadarAppState` / service callers holding an
         * active saved-zone Garage Mute.
         *
         * - Releases immediately to a cleared [GpsLossMuteState] when `[isGpsSignalDegradedOrLost]`
         *   is `false` (defaulting to `state.isGpsLost`), preventing crisp outdoor fixes from holding
         *   or re-activating Garage Mute.
         * - While GPS is lost/degraded (`isGpsSignalDegradedOrLost == true`), updates
         *   `speedExitPendingSinceMs` and `lastValidSpeedExitTickMs` inside
         *   `zone.radiusMeters + [exitHysteresisMeters]`, releasing on spatial departure or sustained
         *   speed above `[exitSpeedMph]` (`17.0 mph`) for `>= [spikeDelayMs]` (`2,500 ms`).
         */
        fun advanceGeofenceGarageMuteStateForSpeed(
            state: GpsLossMuteState,
            lat: Double?,
            lng: Double?,
            speedMph: Double?,
            savedZones: List<GpsLossZone>,
            nowMs: Long,
            maxSpeedMph: Double = GARAGE_GEOFENCE_MAX_SPEED_MPH,
            exitHysteresisMeters: Double = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS,
            exitSpeedMph: Double = GARAGE_GEOFENCE_EXIT_SPEED_MPH,
            spikeDelayMs: Long = GARAGE_UNMUTE_SPIKE_DELAY_MS,
            maxTickGapMs: Long = GARAGE_UNMUTE_SPIKE_MAX_TICK_GAP_MS,
            isGpsSignalDegradedOrLost: Boolean = state.isGpsLost,
            isDetectorGpsLost: Boolean = false,
            hasPerSourceSolidLockRelease: Boolean = false,
            hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
        ): GpsLossMuteState {
            val effectiveDetectorGpsLost = isDetectorGpsLost && !hasConfirmedOutdoorSkyOrDepartureLock
            val inMatchingZoneAtGarageSpeed = if (lat != null && lng != null) {
                isPointInsideMatchingZoneAtMaxSpeed(
                    lat = lat,
                    lng = lng,
                    speedMph = speedMph,
                    savedZones = savedZones,
                    activeZoneId = state.matchedZoneId,
                    maxSpeedMph = maxSpeedMph,
                    exitHysteresisMeters = exitHysteresisMeters
                )
            } else {
                !state.matchedZoneId.isNullOrBlank() &&
                    (speedMph == null || (speedMph.isFinite() && speedMph <= maxSpeedMph))
            }
            if (shouldHonorPerSourceSolidLockRelease(
                    hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                    isDetectorGpsLost = effectiveDetectorGpsLost,
                    isInMatchingSavedGarageZoneAtGarageSpeed = inMatchingZoneAtGarageSpeed,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
            ) {
                return GpsLossMuteState()
            }
            if (!state.isMutedForGpsLoss || state.matchedZoneId.isNullOrBlank()) {
                return state
            }
            if (!isGpsSignalDegradedOrLost && !effectiveDetectorGpsLost) {
                return GpsLossMuteState()
            }
            val effectiveExitSpeedMph = maxOf(maxSpeedMph, exitSpeedMph)
            if (lat != null && lng != null) {
                val insideActiveZone = findSpatiallyInsideActiveZone(
                    lat = lat,
                    lng = lng,
                    activeZoneId = state.matchedZoneId,
                    savedZones = savedZones,
                    exitHysteresisMeters = exitHysteresisMeters
                )
                if (insideActiveZone == null) {
                    val fallbackEval = evaluateGeofenceGarageZone(
                        lat = lat,
                        lng = lng,
                        speedMph = speedMph,
                        savedZones = savedZones,
                        activeZoneId = state.matchedZoneId,
                        maxSpeedMph = maxSpeedMph,
                        exitHysteresisMeters = exitHysteresisMeters,
                        exitSpeedMph = effectiveExitSpeedMph,
                        isGpsSignalDegradedOrLost = isGpsSignalDegradedOrLost,
                        isDetectorGpsLost = effectiveDetectorGpsLost,
                        hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                    )
                    val fallbackZone = fallbackEval.matchedZone
                    return if (fallbackEval.isGeofenceGarageMuteActive && fallbackZone != null) {
                        state.copy(
                            matchedZoneId = fallbackZone.id,
                            matchedZoneLabel = fallbackZone.label,
                            speedExitPendingSinceMs = null,
                            lastValidSpeedExitTickMs = 0L
                        )
                    } else {
                        GpsLossMuteState()
                    }
                }
            }
            val hold = evaluateGarageSpeedSpikeHold(
                speedMph = speedMph,
                nowMs = nowMs,
                currentPendingSinceMs = state.speedExitPendingSinceMs,
                currentLastValidTickMs = state.lastValidSpeedExitTickMs,
                exitSpeedMph = effectiveExitSpeedMph,
                spikeDelayMs = spikeDelayMs,
                maxTickGapMs = maxTickGapMs
            )
            return if (hold.shouldRetainMute) {
                state.copy(
                    speedExitPendingSinceMs = hold.nextPendingSinceMs,
                    lastValidSpeedExitTickMs = hold.nextLastValidTickMs
                )
            } else {
                GpsLossMuteState()
            }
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

    internal data class SolidLockSourceStreak(
        val solidSinceMs: Long = 0L,
        val lastSolidTickMs: Long = 0L,
        val consecutiveTicks: Int = 0
    )

    private var lastGoodLocation: Location? = null
    private var lastGoodLat: Double? = null
    private var lastGoodLng: Double? = null
    private var lastGoodRoadName: String = ""
    private var lastGoodFixAtMs: Long = 0L
    private var activeGeofenceZoneId: String? = null
    private var consecutiveCrispOutdoorFixes: Int = 0
    private var state: GpsLossMuteState = GpsLossMuteState()
    private var dismissedPromptForCurrentOutage: Boolean = false
    private var phoneGnssSolidLockStreak: SolidLockSourceStreak = SolidLockSourceStreak()
    private var carLocSolidLockStreak: SolidLockSourceStreak = SolidLockSourceStreak()
    private var detectorGpsSolidLockStreak: SolidLockSourceStreak = SolidLockSourceStreak()
    private var lastReleasedByTwoSecondSolidLock: Boolean = false

    fun currentState(): GpsLossMuteState = state

    fun isGeofenceGarageMuteActive(): Boolean = isGeofenceGarageMuteState(state)

    fun consecutiveCrispOutdoorFixCount(): Int = consecutiveCrispOutdoorFixes

    fun wasLastReleasedByTwoSecondSolidLock(): Boolean = lastReleasedByTwoSecondSolidLock

    /**
     * Records a per-source outdoor solid-lock evaluation tick on this monitor and returns `true`
     * only when a qualifying outdoor source has held solid lock continuously for at least
     * [GARAGE_SOLID_LOCK_RELEASE_HOLD_MS] (`2,000 ms`) *after* any active GPS-loss episode began,
     * while never allowing stale or indoor ticks to clear an in-zone `GPS:LOST` state at
     * `<= [GARAGE_GEOFENCE_MAX_SPEED_MPH]`.
     */
    fun recordSolidLockSourceTick(
        source: SolidLockSource,
        rawIsSolid: Boolean,
        nowMs: Long,
        isDetectorGpsLostInSavedGarageZone: Boolean = false,
        isIndoorPhoneGnssSatelliteLossInSavedGarageZone: Boolean = false,
        hasRealPhoneSatelliteSkyLock: Boolean = true,
        maxTickGapMs: Long = GARAGE_SOLID_LOCK_MAX_TICK_GAP_MS,
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
    ): Boolean {
        val effectiveDetectorGpsLost =
            isDetectorGpsLostInSavedGarageZone && !hasConfirmedOutdoorSkyOrDepartureLock
        val qualifiedTick = canQualifyOutdoorSolidLockTick(
            source = source,
            rawIsSolid = rawIsSolid,
            isDetectorGpsLostInSavedGarageZone = effectiveDetectorGpsLost,
            isIndoorPhoneGnssSatelliteLossInSavedGarageZone = isIndoorPhoneGnssSatelliteLossInSavedGarageZone,
            hasRealPhoneSatelliteSkyLock = hasRealPhoneSatelliteSkyLock,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
        )
        when (source) {
            SolidLockSource.PHONE_GNSS ->
                phoneGnssSolidLockStreak = updateSolidLockSourceStreak(phoneGnssSolidLockStreak, qualifiedTick, nowMs, maxTickGapMs)
            SolidLockSource.CAR_LOC ->
                carLocSolidLockStreak = updateSolidLockSourceStreak(carLocSolidLockStreak, qualifiedTick, nowMs, maxTickGapMs)
            SolidLockSource.R8W_GPS ->
                detectorGpsSolidLockStreak = updateSolidLockSourceStreak(detectorGpsSolidLockStreak, qualifiedTick, nowMs, maxTickGapMs)
        }
        val minPostLossSinceMs = if (state.isGpsLost && state.lostSinceMs > 0L) state.lostSinceMs else 0L
        return shouldReleaseGarageMuteOnPerSourceSolidLock(
            phoneGnss = phoneGnssSolidLockStreak,
            carLoc = carLocSolidLockStreak,
            detectorGps = detectorGpsSolidLockStreak,
            nowMs = nowMs,
            maxTickGapMs = maxTickGapMs,
            isDetectorGpsLostInSavedGarageZone = effectiveDetectorGpsLost,
            isIndoorPhoneGnssSatelliteLossInSavedGarageZone = isIndoorPhoneGnssSatelliteLossInSavedGarageZone,
            minPostLossSinceMs = minPostLossSinceMs,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
        )
    }

    fun clearActiveMuteForPerSourceSolidLock(): GpsLossMuteState {
        if (state.isMutedForGpsLoss || state.isGpsLost || state.shouldPromptSaveZone) {
            activeGeofenceZoneId = null
            consecutiveCrispOutdoorFixes = 0
            dismissedPromptForCurrentOutage = false
            lastReleasedByTwoSecondSolidLock = true
            state = GpsLossMuteState()
        }
        return state
    }

    fun onLocationUpdate(
        location: Location,
        roadName: String,
        savedZones: List<GpsLossZone>,
        nowMs: Long = System.currentTimeMillis(),
        speedMph: Double? = null,
        carHardwareSpeedMph: Double? = null,
        isDetectorGpsLost: Boolean = false,
        hasPerSourceSolidLockRelease: Boolean = false,
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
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
            isDeadReckoning = false,
            isDetectorGpsLost = isDetectorGpsLost,
            hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
            hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
        )
    }

    /**
     * Pure, JVM-testable location update evaluator enforcing GPS-loss-only Saved Garage Mode:
     * 1. Saved Garage Mute Zones NEVER activate on crisp outdoor GPS fixes (even inside the zone
     *    radius at `<= 15.0 mph`).
     * 2. Consecutive crisp outdoor fixes (`<= 25.0 m` for `>= 2` consecutive non-DR fixes) or a
     *    qualifying [hasPerSourceSolidLockRelease] on a true outdoor fix auto-release any active
     *    Saved Garage Mute immediately, even while spatially inside the saved zone radius or
     *    stopped at `0 mph`.
     * 3. Non-qualifying/stale [hasPerSourceSolidLockRelease] flags (dead-reckoning, degraded
     *    accuracy, or active `GPS:LOST` inside a matching saved zone at `<= 15.0 mph`) never
     *    prematurely clear outdoor/saved-garage `GPS:LOST` state.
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
        isDeadReckoning: Boolean = false,
        isDetectorGpsLost: Boolean = false,
        hasPerSourceSolidLockRelease: Boolean = false,
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        if (isDeadReckoning) {
            return state to null
        }
        val effectiveDetectorGpsLost = isDetectorGpsLost && !hasConfirmedOutdoorSkyOrDepartureLock
        val hasFiniteCoords = lat.isFinite() && lng.isFinite()
        val isDegraded = isGpsAccuracyDegraded(accuracyMeters)
        val effectiveVehicleSpeedMph = listOfNotNull(
            carHardwareSpeedMph?.takeIf { it.isFinite() },
            speedMph?.takeIf { it.isFinite() }
        ).maxOrNull()
        val checkPtForRelease = if (hasFiniteCoords) {
            LatLngPoint(lat, lng)
        } else {
            resolveEntryPoint(savedZones = savedZones)
        }
        val inMatchingZoneAtGarageSpeed = isPointInsideMatchingZoneAtMaxSpeed(
            lat = checkPtForRelease?.lat,
            lng = checkPtForRelease?.lng,
            speedMph = effectiveVehicleSpeedMph,
            savedZones = savedZones,
            activeZoneId = state.matchedZoneId ?: activeGeofenceZoneId,
            maxSpeedMph = GARAGE_GEOFENCE_MAX_SPEED_MPH
        )
        if (shouldHonorPerSourceSolidLockRelease(
                hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                isDetectorGpsLost = effectiveDetectorGpsLost,
                isInMatchingSavedGarageZoneAtGarageSpeed = inMatchingZoneAtGarageSpeed,
                isDeadReckoning = false,
                isSampleAccuracyDegraded = isDegraded,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
            )
        ) {
            if (!isDegraded && hasFiniteCoords) {
                lastGoodLat = lat
                lastGoodLng = lng
                if (roadName.isNotBlank()) lastGoodRoadName = roadName
                lastGoodFixAtMs = nowMs
            }
            return clearActiveMuteForPerSourceSolidLock() to null
        }
        val isCrispOutdoorFix = isCrispOutdoorGpsFix(accuracyMeters, isDeadReckoning = false)
        val resolvedGnssSpeedMph = if (!isDegraded && speedMph != null && speedMph.isFinite()) {
            speedMph
        } else {
            null
        }
        val movingGuardActive = isMovingFalseGarageGuarded(
            liveGnssSpeedMph = resolvedGnssSpeedMph,
            carHardwareSpeedMph = carHardwareSpeedMph
        )

        if (!isDegraded) {
            if (hasFiniteCoords) {
                lastGoodLat = lat
                lastGoodLng = lng
                if (roadName.isNotBlank()) lastGoodRoadName = roadName
                lastGoodFixAtMs = nowMs
            }

            // Detector GPS:LOST latch & indoor FLP Wi-Fi immunity strictly inside Saved Garage Zones:
            // When the connected detector reports GPS:LOST inside a matching enabled Saved Garage
            // Zone within the ramp-speed window (<= 15.0 mph entry / <= 17.0 mph + 2,500 ms spike
            // hold while latched) WITHOUT confirmed outdoor sky-lock / departure, prevent indoor
            // Android FLP fixes (even < 25 m / <= 85 m) from incrementing consecutiveCrispOutdoorFixes
            // or prematurely clearing Garage Mode.
            if (effectiveDetectorGpsLost && savedZones.isNotEmpty() && hasFiniteCoords) {
                if (isSavedGarageMuteActive(state)) {
                    val spatialActiveZone = findSpatiallyInsideActiveZone(
                        lat = lat,
                        lng = lng,
                        activeZoneId = state.matchedZoneId,
                        savedZones = savedZones,
                        exitHysteresisMeters = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
                    ) ?: findMatchingZone(LatLngPoint(lat, lng), savedZones)
                    if (spatialActiveZone != null) {
                        consecutiveCrispOutdoorFixes = 0
                        val hold = evaluateGarageSpeedSpikeHold(
                            speedMph = effectiveVehicleSpeedMph,
                            nowMs = nowMs,
                            currentPendingSinceMs = state.speedExitPendingSinceMs,
                            currentLastValidTickMs = state.lastValidSpeedExitTickMs
                        )
                        if (hold.shouldRetainMute) {
                            activeGeofenceZoneId = spatialActiveZone.id
                            dismissedPromptForCurrentOutage = false
                            state = state.copy(
                                isGpsLost = true,
                                isMutedForGpsLoss = true,
                                entryLat = lat,
                                entryLng = lng,
                                entryRoadName = roadName.ifBlank { lastGoodRoadName },
                                matchedZoneId = spatialActiveZone.id,
                                matchedZoneLabel = spatialActiveZone.label,
                                shouldPromptSaveZone = false,
                                speedExitPendingSinceMs = hold.nextPendingSinceMs,
                                lastValidSpeedExitTickMs = hold.nextLastValidTickMs
                            )
                            return state to null
                        }
                        activeGeofenceZoneId = null
                        dismissedPromptForCurrentOutage = false
                        state = GpsLossMuteState()
                        return state to null
                    }
                    activeGeofenceZoneId = null
                    dismissedPromptForCurrentOutage = false
                    state = GpsLossMuteState()
                    return state to null
                } else {
                    val detectorGarageEval = evaluateGeofenceGarageZone(
                        lat = lat,
                        lng = lng,
                        speedMph = effectiveVehicleSpeedMph,
                        savedZones = savedZones,
                        activeZoneId = activeGeofenceZoneId,
                        isGpsSignalDegradedOrLost = false,
                        isDetectorGpsLost = true,
                        hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                    )
                    if (detectorGarageEval.isGeofenceGarageMuteActive && detectorGarageEval.matchedZone != null) {
                        consecutiveCrispOutdoorFixes = 0
                        return evaluateSignalLoss(
                            savedZones = savedZones,
                            nowMs = nowMs,
                            isDetectorGpsLost = true,
                            fallbackLat = lat,
                            fallbackLng = lng,
                            speedMph = effectiveVehicleSpeedMph,
                            requireMatchedZone = true
                        )
                    }
                }
            }

            if (isCrispOutdoorFix) {
                consecutiveCrispOutdoorFixes = (consecutiveCrispOutdoorFixes + 1).coerceAtMost(
                    GARAGE_CRISP_LOCK_RELEASE_CONSECUTIVE_FIXES
                )
            } else {
                consecutiveCrispOutdoorFixes = 0
            }

            // GPS-loss-only Garage Mode: NEVER activate a new Saved Garage Mute on non-degraded fixes.
            // If a Saved Garage Mute is already active from prior GPS loss/degradation:
            // - Auto-release immediately once consecutive crisp outdoor fixes lock (even inside zone).
            // - Otherwise retain only while spatially inside zone and passing the 2,500 ms spike hold.
            if (isSavedGarageMuteActive(state)) {
                if (shouldAutoReleaseGarageMuteForCrispLock(state, consecutiveCrispOutdoorFixes)) {
                    activeGeofenceZoneId = null
                    dismissedPromptForCurrentOutage = false
                    state = GpsLossMuteState()
                    return state to null
                }
                val spatialActiveZone = findSpatiallyInsideActiveZone(
                    lat = lat,
                    lng = lng,
                    activeZoneId = state.matchedZoneId,
                    savedZones = savedZones,
                    exitHysteresisMeters = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
                )
                if (spatialActiveZone == null) {
                    activeGeofenceZoneId = null
                    dismissedPromptForCurrentOutage = false
                    state = GpsLossMuteState()
                    return state to null
                }
                val hold = evaluateGarageSpeedSpikeHold(
                    speedMph = effectiveVehicleSpeedMph,
                    nowMs = nowMs,
                    currentPendingSinceMs = state.speedExitPendingSinceMs,
                    currentLastValidTickMs = state.lastValidSpeedExitTickMs
                )
                if (hold.shouldRetainMute) {
                    activeGeofenceZoneId = spatialActiveZone.id
                    dismissedPromptForCurrentOutage = false
                    state = state.copy(
                        entryLat = lat,
                        entryLng = lng,
                        entryRoadName = roadName.ifBlank { lastGoodRoadName },
                        matchedZoneId = spatialActiveZone.id,
                        matchedZoneLabel = spatialActiveZone.label,
                        shouldPromptSaveZone = false,
                        speedExitPendingSinceMs = hold.nextPendingSinceMs,
                        lastValidSpeedExitTickMs = hold.nextLastValidTickMs
                    )
                    return state to null
                }
                activeGeofenceZoneId = null
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
                return state to null
            }

            activeGeofenceZoneId = null

            // Immediate auto-dismiss on crisp GNSS lock (< 20m, > 3 mph) or moving false-garage guard (>= 5 mph)
            if (shouldAutoDismissGpsLossValues(accuracyMeters, speedMph, carHardwareSpeedMph, isDeadReckoning = false)) {
                if (state.isGpsLost || state.shouldPromptSaveZone || state.isMutedForGpsLoss) {
                    dismissedPromptForCurrentOutage = false
                    state = GpsLossMuteState()
                }
                return state to null
            }

            // GPS lock recovered (or moving pocket GNSS continuity) — release any active GPS-loss prompt/mute cleanly
            if (state.isGpsLost && (accuracyMeters <= RECOVERY_ACCURACY_METERS || movingGuardActive)) {
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state to null
        }

        // Degraded GPS fix resets consecutive crisp outdoor confirmation count
        consecutiveCrispOutdoorFixes = 0

        // During degraded fix inside an already-active Saved Garage Mute, apply spatial exit and
        // the continuous 2,500 ms speed-spike hold (> 17.0 mph) before releasing.
        if (isSavedGarageMuteActive(state)) {
            val checkLat = lastGoodLat ?: state.entryLat ?: lat.takeIf { it.isFinite() }
            val checkLng = lastGoodLng ?: state.entryLng ?: lng.takeIf { it.isFinite() }
            val spatiallyInside = if (checkLat != null && checkLng != null && savedZones.isNotEmpty()) {
                findSpatiallyInsideActiveZone(
                    lat = checkLat,
                    lng = checkLng,
                    activeZoneId = state.matchedZoneId,
                    savedZones = savedZones,
                    exitHysteresisMeters = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
                ) != null
            } else {
                true
            }
            if (!spatiallyInside) {
                activeGeofenceZoneId = null
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
                return state to null
            }
            val hold = evaluateGarageSpeedSpikeHold(
                speedMph = effectiveVehicleSpeedMph,
                nowMs = nowMs,
                currentPendingSinceMs = state.speedExitPendingSinceMs,
                currentLastValidTickMs = state.lastValidSpeedExitTickMs
            )
            if (hold.shouldRetainMute) {
                state = state.copy(
                    isGpsLost = true,
                    speedExitPendingSinceMs = hold.nextPendingSinceMs,
                    lastValidSpeedExitTickMs = hold.nextLastValidTickMs
                )
            } else {
                activeGeofenceZoneId = null
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state to null
        }

        // Drive-Home & Detector GPS:LOST ramp-speed latch (<= 15.0 mph) strictly inside an
        // enabled Saved Garage Zone even when wheel speed is between 5.0 and 15.0 mph on entry.
        if (savedZones.isNotEmpty()) {
            val candidatePt = resolveEntryPoint(
                fallbackLat = lat.takeIf { it.isFinite() },
                fallbackLng = lng.takeIf { it.isFinite() },
                savedZones = savedZones
            )
            if (candidatePt != null) {
                val savedGarageEntryEval = evaluateGeofenceGarageZone(
                    lat = candidatePt.lat,
                    lng = candidatePt.lng,
                    speedMph = effectiveVehicleSpeedMph,
                    savedZones = savedZones,
                    activeZoneId = activeGeofenceZoneId,
                    isGpsSignalDegradedOrLost = true,
                    isDetectorGpsLost = effectiveDetectorGpsLost,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
                if (savedGarageEntryEval.isGeofenceGarageMuteActive && savedGarageEntryEval.matchedZone != null) {
                    return evaluateSignalLoss(
                        savedZones = savedZones,
                        nowMs = nowMs,
                        isDetectorGpsLost = effectiveDetectorGpsLost,
                        fallbackLat = candidatePt.lat,
                        fallbackLng = candidatePt.lng,
                        speedMph = effectiveVehicleSpeedMph,
                        requireMatchedZone = true
                    )
                }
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
        return evaluateSignalLoss(
            savedZones = savedZones,
            nowMs = nowMs,
            isDetectorGpsLost = effectiveDetectorGpsLost,
            fallbackLat = lat.takeIf { it.isFinite() },
            fallbackLng = lng.takeIf { it.isFinite() },
            speedMph = effectiveVehicleSpeedMph
        )
    }

    fun onWatchdogTick(
        savedZones: List<GpsLossZone>,
        nowMs: Long = System.currentTimeMillis(),
        liveGnssSpeedMph: Double? = null,
        carHardwareSpeedMph: Double? = null,
        inExplicitTunnel: Boolean = false,
        isDetectorGpsLost: Boolean = false,
        fallbackLat: Double? = null,
        fallbackLng: Double? = null,
        hasPerSourceSolidLockRelease: Boolean = false,
        hasConfirmedOutdoorSkyOrDepartureLock: Boolean = false
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        val effectiveDetectorGpsLost = isDetectorGpsLost && !hasConfirmedOutdoorSkyOrDepartureLock
        val maxKnownSpeedMph = listOfNotNull(
            liveGnssSpeedMph?.takeIf { it.isFinite() },
            carHardwareSpeedMph?.takeIf { it.isFinite() }
        ).maxOrNull()
        val watchdogCandidatePt = resolveEntryPoint(
            fallbackLat = fallbackLat,
            fallbackLng = fallbackLng,
            savedZones = savedZones
        )
        val isWatchdogGnssTimedOut = !hasConfirmedOutdoorSkyOrDepartureLock &&
            lastGoodFixAtMs > 0L &&
            (nowMs - lastGoodFixAtMs) >= GPS_LOSS_TIMEOUT_MS
        val inMatchingZoneAtGarageSpeed = isPointInsideMatchingZoneAtMaxSpeed(
            lat = watchdogCandidatePt?.lat,
            lng = watchdogCandidatePt?.lng,
            speedMph = maxKnownSpeedMph,
            savedZones = savedZones,
            activeZoneId = state.matchedZoneId ?: activeGeofenceZoneId,
            maxSpeedMph = GARAGE_GEOFENCE_MAX_SPEED_MPH
        )
        if (shouldHonorPerSourceSolidLockRelease(
                hasPerSourceSolidLockRelease = hasPerSourceSolidLockRelease,
                isDetectorGpsLost = effectiveDetectorGpsLost || isWatchdogGnssTimedOut,
                isInMatchingSavedGarageZoneAtGarageSpeed = inMatchingZoneAtGarageSpeed,
                hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock && !isWatchdogGnssTimedOut
            )
        ) {
            return clearActiveMuteForPerSourceSolidLock() to null
        }
        if (isSavedGarageMuteActive(state)) {
            val checkLat = watchdogCandidatePt?.lat ?: lastGoodLat ?: state.entryLat
            val checkLng = watchdogCandidatePt?.lng ?: lastGoodLng ?: state.entryLng
            val spatiallyInside = if (checkLat != null && checkLng != null && savedZones.isNotEmpty()) {
                findSpatiallyInsideActiveZone(
                    lat = checkLat,
                    lng = checkLng,
                    activeZoneId = state.matchedZoneId,
                    savedZones = savedZones,
                    exitHysteresisMeters = GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS
                ) != null
            } else {
                true
            }
            if (!spatiallyInside) {
                activeGeofenceZoneId = null
                consecutiveCrispOutdoorFixes = 0
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
                return state to null
            }
            val hold = evaluateGarageSpeedSpikeHold(
                speedMph = maxKnownSpeedMph,
                nowMs = nowMs,
                currentPendingSinceMs = state.speedExitPendingSinceMs,
                currentLastValidTickMs = state.lastValidSpeedExitTickMs
            )
            if (hold.shouldRetainMute) {
                if (effectiveDetectorGpsLost) {
                    consecutiveCrispOutdoorFixes = 0
                }
                state = state.copy(
                    isGpsLost = state.isGpsLost || effectiveDetectorGpsLost,
                    speedExitPendingSinceMs = hold.nextPendingSinceMs,
                    lastValidSpeedExitTickMs = hold.nextLastValidTickMs
                )
            } else {
                activeGeofenceZoneId = null
                consecutiveCrispOutdoorFixes = 0
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state to null
        }

        // Detector GPS:LOST or GNSS timeout ramp-speed latch (<= 15.0 mph) strictly inside an
        // enabled Saved Garage Zone, supporting both cold starts and Drive-Home entries (5..15 mph).
        if ((effectiveDetectorGpsLost || isWatchdogGnssTimedOut) && savedZones.isNotEmpty()) {
            if (watchdogCandidatePt != null) {
                val savedGarageEval = evaluateGeofenceGarageZone(
                    lat = watchdogCandidatePt.lat,
                    lng = watchdogCandidatePt.lng,
                    speedMph = maxKnownSpeedMph,
                    savedZones = savedZones,
                    activeZoneId = activeGeofenceZoneId,
                    isGpsSignalDegradedOrLost = isWatchdogGnssTimedOut,
                    isDetectorGpsLost = effectiveDetectorGpsLost,
                    hasConfirmedOutdoorSkyOrDepartureLock = hasConfirmedOutdoorSkyOrDepartureLock
                )
                if (savedGarageEval.isGeofenceGarageMuteActive && savedGarageEval.matchedZone != null) {
                    consecutiveCrispOutdoorFixes = 0
                    return evaluateSignalLoss(
                        savedZones = savedZones,
                        nowMs = nowMs,
                        isDetectorGpsLost = effectiveDetectorGpsLost,
                        fallbackLat = watchdogCandidatePt.lat,
                        fallbackLng = watchdogCandidatePt.lng,
                        speedMph = maxKnownSpeedMph,
                        requireMatchedZone = true
                    )
                }
            }
        }

        if (!inExplicitTunnel && isMovingFalseGarageGuarded(liveGnssSpeedMph, carHardwareSpeedMph)) {
            if (state.isGpsLost && !state.isMutedForGpsLoss) {
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state to null
        }
        if (hasConfirmedOutdoorSkyOrDepartureLock) return state to null
        if (lastGoodFixAtMs <= 0L) return state to null
        val elapsed = nowMs - lastGoodFixAtMs
        if (elapsed < GPS_LOSS_TIMEOUT_MS) return state to null
        consecutiveCrispOutdoorFixes = 0
        return evaluateSignalLoss(
            savedZones = savedZones,
            nowMs = nowMs,
            isDetectorGpsLost = effectiveDetectorGpsLost,
            fallbackLat = fallbackLat,
            fallbackLng = fallbackLng,
            speedMph = maxKnownSpeedMph
        )
    }

    fun clearFalseGarageIfMoving(
        liveGnssSpeedMph: Double? = null,
        carHardwareSpeedMph: Double? = null,
        inExplicitTunnel: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        savedZones: List<GpsLossZone> = emptyList()
    ): GpsLossMuteState {
        val maxKnownSpeedMph = listOfNotNull(
            liveGnssSpeedMph?.takeIf { it.isFinite() },
            carHardwareSpeedMph?.takeIf { it.isFinite() }
        ).maxOrNull()
        if (isSavedGarageMuteActive(state)) {
            if (inExplicitTunnel) return state
            val hold = evaluateGarageSpeedSpikeHold(
                speedMph = maxKnownSpeedMph,
                nowMs = nowMs,
                currentPendingSinceMs = state.speedExitPendingSinceMs,
                currentLastValidTickMs = state.lastValidSpeedExitTickMs
            )
            if (hold.shouldRetainMute) {
                state = state.copy(
                    speedExitPendingSinceMs = hold.nextPendingSinceMs,
                    lastValidSpeedExitTickMs = hold.nextLastValidTickMs
                )
            } else {
                activeGeofenceZoneId = null
                consecutiveCrispOutdoorFixes = 0
                dismissedPromptForCurrentOutage = false
                state = GpsLossMuteState()
            }
            return state
        }
        if (state.isGpsLost && savedZones.isNotEmpty()) {
            val checkLat = state.entryLat ?: lastGoodLat
            val checkLng = state.entryLng ?: lastGoodLng
            if (isPointInsideMatchingZoneAtMaxSpeed(
                    lat = checkLat,
                    lng = checkLng,
                    speedMph = maxKnownSpeedMph,
                    savedZones = savedZones,
                    activeZoneId = state.matchedZoneId ?: activeGeofenceZoneId,
                    maxSpeedMph = GARAGE_GEOFENCE_MAX_SPEED_MPH
                )
            ) {
                return state
            }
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

    private fun resolveEntryPoint(
        fallbackLat: Double? = null,
        fallbackLng: Double? = null,
        savedZones: List<GpsLossZone> = emptyList()
    ): LatLngPoint? {
        fun validPoint(lat: Double?, lng: Double?): LatLngPoint? {
            if (lat == null || lng == null) return null
            if (!lat.isFinite() || !lng.isFinite()) return null
            if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
            if (kotlin.math.abs(lat) < 1e-5 && kotlin.math.abs(lng) < 1e-5) return null
            return LatLngPoint(lat, lng)
        }

        val validFallback = validPoint(fallbackLat, fallbackLng)
        val validLastGood = validPoint(lastGoodLat, lastGoodLng)
        // Drive-Home boundary guard: if stale pre-entry outdoor lastGood fix sat just outside the
        // saved garage radius while the current fallback coordinate is inside an enabled zone,
        // anchor to the in-zone fallback coordinate so saved-garage matching is not missed.
        if (validFallback != null &&
            savedZones.isNotEmpty() &&
            findMatchingEnabledZone(validFallback, savedZones) != null &&
            (validLastGood == null || findMatchingEnabledZone(validLastGood, savedZones) == null)
        ) {
            return validFallback
        }

        if (lastGoodFixAtMs > 0L && validLastGood != null) {
            return validLastGood
        }
        if (validLastGood != null) return validLastGood

        val lastLocPoint = try {
            lastGoodLocation?.let { validPoint(it.latitude, it.longitude) }
        } catch (_: Throwable) {
            null
        }
        if (lastLocPoint != null) return lastLocPoint

        // Cold-start fallback coordinate seed: incoming degraded fix -> currentLocation -> parkedVehiclePin -> prior entry
        if (validFallback != null) return validFallback

        val currentLocPoint = try {
            RadarAppState.currentLocation.value?.let { validPoint(it.latitude, it.longitude) }
        } catch (_: Throwable) {
            null
        }
        if (currentLocPoint != null) return currentLocPoint

        val parkedPinPoint = try {
            RadarAppState.parkedVehiclePin.value
                ?.takeIf { it.isValid() }
                ?.let { validPoint(it.lat, it.lon) }
        } catch (_: Throwable) {
            null
        }
        if (parkedPinPoint != null) return parkedPinPoint

        return validPoint(state.entryLat, state.entryLng)
    }

    internal fun evaluateSignalLoss(
        savedZones: List<GpsLossZone>,
        nowMs: Long,
        isDetectorGpsLost: Boolean = false,
        fallbackLat: Double? = null,
        fallbackLng: Double? = null,
        speedMph: Double? = null,
        requireMatchedZone: Boolean = false
    ): Pair<GpsLossMuteState, GpsLossZone?> {
        val entryPt = resolveEntryPoint(
            fallbackLat = fallbackLat,
            fallbackLng = fallbackLng,
            savedZones = savedZones
        ) ?: return state to null
        val entryLat = entryPt.lat
        val entryLng = entryPt.lng
        val matched = findMatchingZone(entryPt, savedZones)

        if (requireMatchedZone && matched == null) {
            return state to null
        }
        if (requireMatchedZone &&
            !isSavedGarageMuteActive(state) &&
            speedMph != null &&
            speedMph.isFinite() &&
            speedMph > GARAGE_GEOFENCE_MAX_SPEED_MPH
        ) {
            return state to null
        }

        if (state.isGpsLost) {
            // If user just saved this zone during the outage, promote to muted
            if (matched != null && !state.isMutedForGpsLoss) {
                activeGeofenceZoneId = matched.id
                lastReleasedByTwoSecondSolidLock = false
                state = state.copy(
                    isMutedForGpsLoss = true,
                    entryLat = entryLat,
                    entryLng = entryLng,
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
            lastReleasedByTwoSecondSolidLock = false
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
        consecutiveCrispOutdoorFixes = 0
        lastReleasedByTwoSecondSolidLock = false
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
        consecutiveCrispOutdoorFixes = 0
        dismissedPromptForCurrentOutage = false
        phoneGnssSolidLockStreak = SolidLockSourceStreak()
        carLocSolidLockStreak = SolidLockSourceStreak()
        detectorGpsSolidLockStreak = SolidLockSourceStreak()
        lastReleasedByTwoSecondSolidLock = false
        state = GpsLossMuteState()
    }

    internal fun findMatchingZone(entryPt: LatLngPoint, zones: List<GpsLossZone>): GpsLossZone? =
        findMatchingEnabledZone(entryPt, zones)
}
