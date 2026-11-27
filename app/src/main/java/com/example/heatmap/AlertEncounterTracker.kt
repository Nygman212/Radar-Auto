package com.example.heatmap

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.uniden.RadarSignalIntelligence
import com.example.uniden.SessionManager
import java.util.UUID

/**
 * Aggregates raw high-frequency Uniden R8 alert packets into geo-stamped unique-session
 * [AlertEncounter]s pinned at peak-signal GPS coordinates, with:
 * - Instant-On detection & pass-by direction tracking
 * - 2-tier Moving-BSM Detection (hard-drops BSM-flagged and moving K-band co-travel sessions)
 * - Normalized 1..10 peak signal strength classification & weak-signal filtering
 * - Per-trip session IDs so repeat passes on separate trips feed Auto-Mute Suggestions
 */
class AlertEncounterTracker(
    initialTripSessionId: String = UUID.randomUUID().toString()
) {

    private data class PendingEncounter(
        val id: String,
        val tripSessionId: String,
        val band: RadarBand,
        val frequencyGhz: Double?,
        val startLat: Double,
        val startLng: Double,
        var peakLat: Double,
        var peakLng: Double,
        var endLat: Double,
        var endLng: Double,
        var travelDistanceMeters: Double,
        var bearingDeg: Double?,
        val roadName: String,
        val initialBars: Int,
        var minBars: Int,
        var peakBars: Int,
        var maxBars: Int,
        var telemetryTickCount: Int,
        var wasBsmFlagged: Boolean,
        var isInstantOn: Boolean,
        val startDirection: RadarDirection,
        var endDirection: RadarDirection,
        var hadDirectionPassBy: Boolean,
        var speedMph: Double,
        var speedLimitMph: Int?,
        var sabreCorroborated: Boolean,
        val startedAtMs: Long,
        var lastSeenAtMs: Long
    )

    private var active: PendingEncounter? = null
    private var currentTripSessionId: String = initialTripSessionId
    private var lastActivityMs: Long = 0L

    fun startNewTrip(tripSessionId: String = UUID.randomUUID().toString()) {
        currentTripSessionId = tripSessionId
    }

    /**
     * Marks any in-flight K-band encounter as BSM-flagged and discards it immediately so
     * earlier packets from the same vehicle's blind-spot radar can never flush to the heatmap.
     */
    fun markActiveSessionAsBsm(band: RadarBand = RadarBand.K) {
        val current = active ?: return
        if (current.band == band) {
            current.wasBsmFlagged = true
            active = null
        }
    }

    fun onAlertPacket(
        alert: UnidenAlert?,
        location: Location?,
        speedMph: Double,
        speedLimitMph: Int?,
        roadName: String,
        sabreAlerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis(),
        weakSignalThresholdTen: Int = DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN
    ): AlertEncounter? {
        if (lastActivityMs > 0L && (nowMs - lastActivityMs) >= TRIP_IDLE_SPLIT_MS && active == null) {
            currentTripSessionId = UUID.randomUUID().toString()
        }

        if (alert == null) {
            val current = active ?: return null
            if (nowMs - current.lastSeenAtMs >= 1_500L) {
                active = null
                return finalizeEncounter(current, weakSignalThresholdTen)
            }
            return null
        }

        // Synthetic GHOST_TAIL visual hold frames are not live RF reception; do not extend active RF duration.
        if (alert.isGhostTail) {
            active?.let { current ->
                if (current.band == RadarBand.KA) {
                    current.isInstantOn = true
                }
            }
            return null
        }

        lastActivityMs = nowMs
        val current = active
        val corroborated = hasNearbyPoliceSabre(location, sabreAlerts)

        if (current != null &&
            current.band == alert.band &&
            RadarSignalIntelligence.frequenciesMatch(current.frequencyGhz, alert.frequencyGhz, 0.010) &&
            (nowMs - current.lastSeenAtMs) <= 6_000L
        ) {
            val dt = (nowMs - current.lastSeenAtMs).coerceAtLeast(1L)
            if (alert.isInstantOnHit ||
                RadarSignalIntelligence.isInstantOnJump(current.peakBars, alert.signalBars, dt)
            ) {
                current.isInstantOn = true
            }
            current.telemetryTickCount += 1
            current.maxBars = maxOf(current.maxBars, alert.maxBars.coerceAtLeast(1))
            if (alert.signalBars < current.minBars) {
                current.minBars = alert.signalBars
            }
            if (alert.signalBars >= current.peakBars) {
                current.peakBars = alert.signalBars
                if (location != null) {
                    current.peakLat = location.latitude
                    current.peakLng = location.longitude
                    if (location.hasBearing()) {
                        current.bearingDeg = location.bearing.toDouble()
                    }
                }
            }
            if (location != null) {
                val stepMeters = AheadFilter.haversineMeters(
                    LatLngPoint(current.endLat, current.endLng),
                    LatLngPoint(location.latitude, location.longitude)
                )
                if (stepMeters in 0.5..5_000.0) {
                    current.travelDistanceMeters += stepMeters
                }
                current.endLat = location.latitude
                current.endLng = location.longitude
            }
            if (isPassByTransition(current.startDirection, alert.direction) ||
                isPassByTransition(current.endDirection, alert.direction)
            ) {
                current.hadDirectionPassBy = true
            }
            current.endDirection = alert.direction
            current.speedMph = maxOf(current.speedMph, speedMph)
            if (speedLimitMph != null) current.speedLimitMph = speedLimitMph
            if (corroborated) current.sabreCorroborated = true
            current.lastSeenAtMs = nowMs
            return null
        }

        // Different band/freq or expired gap -> finalize previous if present, start new
        val completed = current?.let { finalizeEncounter(it, weakSignalThresholdTen) }
        val lat = location?.latitude ?: return completed
        val lng = location.longitude
        active = PendingEncounter(
            id = UUID.randomUUID().toString(),
            tripSessionId = currentTripSessionId,
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            startLat = lat,
            startLng = lng,
            peakLat = lat,
            peakLng = lng,
            endLat = lat,
            endLng = lng,
            travelDistanceMeters = 0.0,
            bearingDeg = location.takeIf { it.hasBearing() }?.bearing?.toDouble(),
            roadName = roadName,
            initialBars = alert.signalBars,
            minBars = alert.signalBars,
            peakBars = alert.signalBars,
            maxBars = alert.maxBars.coerceAtLeast(1),
            telemetryTickCount = 1,
            wasBsmFlagged = false,
            isInstantOn = alert.isInstantOnHit || alert.signalBars >= 5 || alert.band == RadarBand.POP,
            startDirection = alert.direction,
            endDirection = alert.direction,
            hadDirectionPassBy = false,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            sabreCorroborated = corroborated,
            startedAtMs = nowMs,
            lastSeenAtMs = nowMs
        )
        return completed
    }

    fun flushIfIdle(
        nowMs: Long = System.currentTimeMillis(),
        weakSignalThresholdTen: Int = DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN
    ): AlertEncounter? {
        val current = active ?: return null
        if (nowMs - current.lastSeenAtMs >= 4_000L) {
            active = null
            return finalizeEncounter(current, weakSignalThresholdTen)
        }
        return null
    }

    fun forceFlush(
        weakSignalThresholdTen: Int = DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN
    ): AlertEncounter? {
        val current = active ?: return null
        active = null
        return finalizeEncounter(current, weakSignalThresholdTen)
    }

    private fun finalizeEncounter(
        p: PendingEncounter,
        weakSignalThresholdTen: Int
    ): AlertEncounter? {
        // Tier 1 BSM exclusion: never emit BSM-flagged sessions
        if (p.wasBsmFlagged) return null

        val rawActiveRfDurationMs = (p.lastSeenAtMs - p.startedAtMs).coerceAtLeast(0L)
        val durationMs = rawActiveRfDurationMs.coerceAtLeast(500L)
        if (p.band == RadarBand.KA && rawActiveRfDurationMs < SessionManager.IO_HIT_MAX_ACTIVE_RF_MS) {
            p.isInstantOn = true
        }
        val straightLineSpanMeters = AheadFilter.haversineMeters(
            LatLngPoint(p.startLat, p.startLng),
            LatLngPoint(p.endLat, p.endLng)
        )
        val effectiveTravelMeters = maxOf(p.travelDistanceMeters, straightLineSpanMeters)
        val peakStrengthTen = AlertEncounter.computePeakStrengthTen(p.peakBars, p.maxBars)
        val barSpread = (p.peakBars - p.minBars).coerceAtLeast(0)

        val isMovingFollow = isMovingFollowEncounter(
            travelDistanceMeters = effectiveTravelMeters,
            durationMs = durationMs,
            speedMph = p.speedMph,
            startDirection = p.startDirection,
            endDirection = p.endDirection,
            hadDirectionPassBy = p.hadDirectionPassBy
        )
        val isUnflaggedMovingBsm = isMovingBsmHeuristic(
            band = p.band,
            travelDistanceMeters = p.travelDistanceMeters,
            straightLineSpanMeters = straightLineSpanMeters,
            durationMs = durationMs,
            speedMph = p.speedMph,
            hadDirectionPassBy = p.hadDirectionPassBy,
            barSpread = barSpread,
            peakStrengthTen = peakStrengthTen,
            sabreCorroborated = p.sabreCorroborated
        )
        val excludedWeak = peakStrengthTen <= weakSignalThresholdTen.coerceIn(1, 4)
        val heuristicTags = inferDeterministicTags(p)

        return AlertEncounter(
            id = p.id,
            lat = p.peakLat,
            lng = p.peakLng,
            endLat = p.endLat,
            endLng = p.endLng,
            bearingDeg = p.bearingDeg,
            roadName = p.roadName,
            band = p.band,
            frequencyGhz = p.frequencyGhz,
            initialBars = p.initialBars,
            peakBars = p.peakBars,
            isInstantOn = p.isInstantOn,
            direction = p.startDirection,
            endDirection = p.endDirection,
            durationMs = durationMs,
            speedMph = p.speedMph,
            speedLimitMph = p.speedLimitMph,
            sabreCorroborated = p.sabreCorroborated,
            startedAtMs = p.startedAtMs,
            endedAtMs = p.lastSeenAtMs,
            tags = heuristicTags,
            aiConfidence = null,
            aiExplanation = null,
            aiTagged = false,
            travelDistanceMeters = effectiveTravelMeters,
            isMovingFollowSource = isMovingFollow || isUnflaggedMovingBsm,
            maxBars = p.maxBars,
            peakStrengthTen = peakStrengthTen,
            excludedWeakSignal = excludedWeak,
            isBsmFlagged = isUnflaggedMovingBsm,
            telemetryTickCount = p.telemetryTickCount,
            tripSessionId = p.tripSessionId
        )
    }

    private fun hasNearbyPoliceSabre(location: Location?, alerts: List<RoadAlert>): Boolean {
        if (location == null || alerts.isEmpty()) return false
        val carPt = LatLngPoint(location.latitude, location.longitude)
        return alerts.any { alert ->
            (alert.type == SabreAlertType.POLICE ||
                alert.type == SabreAlertType.SPEED_TRAP ||
                alert.type == SabreAlertType.CAMERA) &&
                AheadFilter.haversineMeters(carPt, LatLngPoint(alert.lat, alert.lng)) <= 965.0
        }
    }

    companion object {
        const val DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN: Int = 2
        const val TRIP_IDLE_SPLIT_MS: Long = 15L * 60L * 1_000L

        internal fun isPassByTransition(from: RadarDirection, to: RadarDirection): Boolean {
            return (from == RadarDirection.FRONT && to == RadarDirection.REAR) ||
                (from == RadarDirection.REAR && to == RadarDirection.FRONT)
        }

        /**
         * Tier 2 Moving-BSM Detection Heuristic:
         * Drops unflagged K-band alerts emitted by nearby vehicles traveling continuously with
         * the driver over long distances (without a stationary Front->Rear pass-by signature).
         * Never drops SABRE-corroborated enforcement traps or non-K bands.
         */
        fun isMovingBsmHeuristic(
            band: RadarBand,
            travelDistanceMeters: Double,
            straightLineSpanMeters: Double,
            durationMs: Long,
            speedMph: Double,
            hadDirectionPassBy: Boolean,
            barSpread: Int,
            peakStrengthTen: Int,
            sabreCorroborated: Boolean = false
        ): Boolean {
            if (band != RadarBand.K || sabreCorroborated) return false
            if (speedMph < 12.0) return false
            val effectiveTravel = maxOf(travelDistanceMeters, straightLineSpanMeters)
            // Long continuous co-travel (>= 500 m cumulative or >= 350 m straight-line over >= 15s)
            if (effectiveTravel >= 500.0 && durationMs >= 15_000L) return true
            if (!hadDirectionPassBy && straightLineSpanMeters >= 350.0 && durationMs >= 15_000L) return true
            // Steady-strength pace-along without stationary Front->Rear pass-by
            if (!hadDirectionPassBy &&
                effectiveTravel >= 280.0 &&
                durationMs >= 12_000L &&
                barSpread <= 2 &&
                peakStrengthTen <= 6
            ) {
                return true
            }
            return false
        }

        /**
         * Identifies a radar signal emitted by a moving patrol vehicle following or pacing
         * the driver (same constant band/frequency staying locked over long distance/time
         * while moving without a stationary Front->Rear pass-by signature).
         */
        internal fun isMovingFollowEncounter(
            travelDistanceMeters: Double,
            durationMs: Long,
            speedMph: Double,
            startDirection: RadarDirection,
            endDirection: RadarDirection,
            hadDirectionPassBy: Boolean
        ): Boolean {
            if (speedMph < 12.0) return false
            if (travelDistanceMeters >= 800.0) return true
            if (travelDistanceMeters >= 450.0 && durationMs >= 20_000L) return true
            val lockedSameDirection = !hadDirectionPassBy &&
                (startDirection == endDirection || startDirection == RadarDirection.UNKNOWN) &&
                (endDirection == RadarDirection.REAR || endDirection == RadarDirection.FRONT)
            if (lockedSameDirection &&
                travelDistanceMeters >= 320.0 &&
                durationMs >= 15_000L &&
                speedMph >= 15.0
            ) {
                return true
            }
            return false
        }

        fun inferDeterministicTags(
            band: RadarBand,
            frequencyGhz: Double?,
            isInstantOn: Boolean,
            durationMs: Long,
            peakBars: Int,
            sabreCorroborated: Boolean
        ): List<AlertClassTag> {
            val tags = mutableListOf<AlertClassTag>()
            when (band) {
                RadarBand.KA -> {
                    val freq = frequencyGhz
                    when {
                        freq != null && freq in 33.700..33.900 -> tags.add(AlertClassTag.LEO_KA_MPH_338)
                        freq != null && freq in 34.600..34.820 -> tags.add(AlertClassTag.LEO_KA_STALKER_347)
                        freq != null && freq in 35.400..35.620 -> tags.add(AlertClassTag.LEO_KA_KUSTOM_355)
                        else -> tags.add(AlertClassTag.STATIONARY_SPEED_TRAP)
                    }
                    if (isInstantOn) tags.add(AlertClassTag.INSTANT_ON_TRAP)
                }
                RadarBand.LASER -> tags.add(AlertClassTag.LASER_SCATTER_ZONE)
                RadarBand.MRCD, RadarBand.POP -> tags.add(AlertClassTag.INSTANT_ON_TRAP)
                RadarBand.K -> {
                    if (sabreCorroborated) {
                        tags.add(AlertClassTag.STATIONARY_SPEED_TRAP)
                    } else if (durationMs < 5_000L && peakBars <= 4) {
                        tags.add(AlertClassTag.BSM_FALSE_POSITIVE)
                    } else {
                        tags.add(AlertClassTag.UNCLASSIFIED)
                    }
                }
                RadarBand.X, RadarBand.UNKNOWN -> tags.add(AlertClassTag.UNCLASSIFIED)
            }
            return tags.distinct()
        }

        private fun inferDeterministicTags(p: PendingEncounter): List<AlertClassTag> {
            return inferDeterministicTags(
                band = p.band,
                frequencyGhz = p.frequencyGhz,
                isInstantOn = p.isInstantOn,
                durationMs = p.lastSeenAtMs - p.startedAtMs,
                peakBars = p.peakBars,
                sabreCorroborated = p.sabreCorroborated
            )
        }
    }
}
