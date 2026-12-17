package com.example.heatmap

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.state.sanitizeFrequencyMhzForBand
import com.example.uniden.RadarSignalIntelligence
import com.example.uniden.SessionManager
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Aggregates raw high-frequency Uniden R8 alert packets into geo-stamped unique-session
 * [AlertEncounter]s pinned at peak-signal GPS coordinates, with:
 * - Instant-On detection & pass-by direction tracking
 * - 2-tier Moving-BSM Detection (hard-drops BSM-flagged, `isJunked == true`, and moving K-band co-travel sessions)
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
        var frequencyGhz: Double?,
        var frequencyMhz: Int?,
        val startLat: Double,
        val startLng: Double,
        var peakLat: Double,
        var peakLng: Double,
        var endLat: Double,
        var endLng: Double,
        var travelDistanceMeters: Double,
        var bearingDeg: Double?,
        var lastBearingDeg: Double?,
        var roadName: String,
        val initialBars: Int,
        var minBars: Int,
        var peakBars: Int,
        var maxBars: Int,
        var telemetryTickCount: Int,
        var wasBsmFlagged: Boolean,
        var wasJunked: Boolean,
        var isInstantOn: Boolean,
        var startDirection: RadarDirection,
        var endDirection: RadarDirection,
        var hadDirectionPassBy: Boolean,
        var speedMph: Double,
        var speedLimitMph: Int?,
        var sabreCorroborated: Boolean,
        val startedAtMs: Long,
        var lastSeenAtMs: Long,
        var countedInTripSession: Boolean = false
    )

    private data class RecentClosedSession(
        val pending: PendingEncounter,
        val closedAtMs: Long
    )

    private val trackerLock = Any()
    private var active: PendingEncounter? = null
    private var lastStationaryClosed: RecentClosedSession? = null
    private var lastInMotionClosed: RecentClosedSession? = null
    private val countedEncounterIds = LinkedHashSet<String>()
    private var currentTripSessionId: String = initialTripSessionId
    private var lastActivityMs: Long = 0L

    fun startNewTrip(tripSessionId: String = UUID.randomUUID().toString()) = synchronized(trackerLock) {
        currentTripSessionId = tripSessionId
        countedEncounterIds.clear()
    }

    /**
     * Returns true while an in-progress radar alert session is open and being held out of
     * the heatmap dataset until it closes at its peak-signal coordinate.
     */
    fun hasActiveSession(): Boolean = synchronized(trackerLock) { active != null }

    /**
     * Returns the band of the currently open in-progress alert session, or null when idle.
     */
    fun activeSessionBand(): RadarBand? = synchronized(trackerLock) { active?.band }

    /**
     * Discards any open in-progress session without committing it (used on replay/service reset).
     */
    fun reset() = synchronized(trackerLock) {
        active = null
        lastStationaryClosed = null
        lastInMotionClosed = null
        countedEncounterIds.clear()
        lastActivityMs = 0L
    }

    /**
     * Marks the matching in-progress (or recently bridged) encounter as already credited to
     * `TripSessionTracker` so finalizing it to GPX/Heatmap never double-counts the same hit.
     */
    fun markActiveSessionCountedInTrip(
        band: RadarBand,
        frequencyMhz: Int? = null
    ) = synchronized(trackerLock) {
        fun matches(p: PendingEncounter): Boolean {
            if (p.band != band) return false
            if (frequencyMhz == null || p.frequencyMhz == null) return true
            return RadarSignalIntelligence.frequenciesMatchMhz(
                p.frequencyMhz,
                frequencyMhz,
                STATIONARY_RELOCK_TOLERANCE_MHZ
            )
        }
        active?.takeIf(::matches)?.let {
            it.countedInTripSession = true
            rememberCountedEncounterIdLocked(it.id)
        }
        lastStationaryClosed?.pending?.takeIf(::matches)?.let {
            it.countedInTripSession = true
            rememberCountedEncounterIdLocked(it.id)
        }
        lastInMotionClosed?.pending?.takeIf(::matches)?.let {
            it.countedInTripSession = true
            rememberCountedEncounterIdLocked(it.id)
        }
    }

    /**
     * Returns `true` if [encounterId] was already credited to `TripSessionTracker` during live
     * promotion, and records it as credited if not so callers never double-count the same encounter.
     */
    fun markAndCheckAlreadyCountedInTrip(encounterId: String): Boolean = synchronized(trackerLock) {
        if (countedEncounterIds.contains(encounterId)) {
            true
        } else {
            rememberCountedEncounterIdLocked(encounterId)
            false
        }
    }

    private fun rememberCountedEncounterIdLocked(encounterId: String) {
        countedEncounterIds.add(encounterId)
        if (countedEncounterIds.size > 128) {
            val oldest = countedEncounterIds.firstOrNull()
            if (oldest != null) {
                countedEncounterIds.remove(oldest)
            }
        }
    }

    /**
     * Marks any in-flight K-band encounter as BSM-flagged and discards it immediately so
     * earlier packets from the same vehicle's blind-spot radar can never flush to the heatmap.
     */
    fun markActiveSessionAsBsm(band: RadarBand = RadarBand.K) = synchronized(trackerLock) {
        val current = active
        if (current != null && current.band == band) {
            current.wasBsmFlagged = true
            active = null
        }
        if (lastStationaryClosed?.pending?.band == band) {
            lastStationaryClosed = null
        }
        if (lastInMotionClosed?.pending?.band == band) {
            lastInMotionClosed = null
        }
    }

    /**
     * Consumes a normalized [Bogey] frame packet. Any bogey with `isJunked == true` is dropped
     * immediately and invalidates any open session on the same band so detector-rejected false
     * alarms never pollute map data.
     */
    fun onBogeyPacket(
        bogey: Bogey?,
        location: Location?,
        speedMph: Double,
        speedLimitMph: Int?,
        roadName: String,
        sabreAlerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis(),
        weakSignalThresholdTen: Int = DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN
    ): AlertEncounter? = synchronized(trackerLock) {
        if (bogey != null && bogey.isJunked) {
            markActiveSessionAsBsm(bogey.band)
            return null
        }
        return onAlertPacket(
            alert = bogey?.toUnidenAlert(timestampMs = nowMs),
            location = location,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            roadName = roadName,
            sabreAlerts = sabreAlerts,
            nowMs = nowMs,
            weakSignalThresholdTen = weakSignalThresholdTen
        )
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
    ): AlertEncounter? = onAlertPacketAtCoordinates(
        alert = alert,
        lat = location?.latitude,
        lng = location?.longitude,
        bearingDeg = location?.takeIf { it.hasBearing() && it.bearing.isFinite() }?.bearing?.toDouble(),
        speedMph = speedMph,
        speedLimitMph = speedLimitMph,
        roadName = roadName,
        sabreAlerts = sabreAlerts,
        nowMs = nowMs,
        weakSignalThresholdTen = weakSignalThresholdTen
    )

    internal fun onAlertPacketAtCoordinates(
        alert: UnidenAlert?,
        lat: Double?,
        lng: Double?,
        bearingDeg: Double? = null,
        speedMph: Double,
        speedLimitMph: Int?,
        roadName: String,
        sabreAlerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis(),
        weakSignalThresholdTen: Int = DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN
    ): AlertEncounter? = synchronized(trackerLock) {
        if (lastActivityMs > 0L && (nowMs - lastActivityMs) >= TRIP_IDLE_SPLIT_MS && active == null) {
            currentTripSessionId = UUID.randomUUID().toString()
        }

        if (alert != null && alert.isJunked) {
            markActiveSessionAsBsm(alert.band)
            return null
        }

        if (alert != null && alert.band == RadarBand.UNKNOWN) {
            return null
        }

        val isStationary = speedMph.isFinite() && speedMph < STATIONARY_SPEED_THRESHOLD_MPH

        if (alert == null) {
            val current = active ?: return null
            val closeGapMs = if (isStationary && current.band != RadarBand.KA) {
                SessionManager.NON_KA_DROPOUT_BRIDGE_MS
            } else {
                1_500L
            }
            if (nowMs - current.lastSeenAtMs >= closeGapMs) {
                active = null
                return finalizeAndRememberStationary(current, nowMs, weakSignalThresholdTen)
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

        val validCoord = if (lat != null && lng != null &&
            lat.isFinite() &&
            lng.isFinite() &&
            lat in -90.0..90.0 &&
            lng in -180.0..180.0
        ) {
            LatLngPoint(lat, lng)
        } else {
            null
        }
        val validBearing = bearingDeg?.takeIf { it.isFinite() }

        lastActivityMs = nowMs
        val current = active
        val corroborated = RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(
            band = alert.band,
            signalBars = alert.signalBars,
            maxBars = alert.maxBars,
            isLikelyBsm = false,
            isJunked = alert.isJunked
        ) && hasNearbyPoliceSabre(validCoord, sabreAlerts)
        val alertFreqMhz = sanitizeFrequencyMhzForBand(
            alert.band,
            alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        )
        val alertFreqGhz = alertFreqMhz?.let { Bogey.mhzToGhz(it) }

        val freqContinuous = if (current != null) {
            if (current.frequencyMhz != null && alertFreqMhz != null) {
                val tolMhz = if (isStationary) STATIONARY_RELOCK_TOLERANCE_MHZ else 10
                RadarSignalIntelligence.frequenciesMatchMhz(current.frequencyMhz, alertFreqMhz, tolMhz)
            } else if (isStationary) {
                true
            } else {
                RadarSignalIntelligence.frequenciesMatch(current.frequencyGhz, alertFreqGhz, 0.010)
            }
        } else {
            false
        }

        val sameSpotStationary = if (current != null && isStationary && validCoord != null) {
            AheadFilter.haversineMeters(
                LatLngPoint(current.peakLat, current.peakLng),
                validCoord
            ) < STATIONARY_RELOCK_MAX_DISPLACEMENT_METERS
        } else {
            true
        }
        val maxContinueGapMs = if (isStationary && sameSpotStationary) {
            STATIONARY_RELOCK_WINDOW_MS
        } else {
            6_000L
        }

        val activeInMotionBridge = current != null && canCoalesceInMotionRelock(
            previous = current,
            incomingBand = alert.band,
            incomingFreqMhz = alertFreqMhz,
            validCoord = validCoord,
            validBearing = validBearing,
            nowMs = nowMs
        )

        if (current != null && (
                (current.band == alert.band &&
                    freqContinuous &&
                    (nowMs - current.lastSeenAtMs) <= maxContinueGapMs) ||
                activeInMotionBridge
            )
        ) {
            updatePendingEncounter(
                current = current,
                alert = alert,
                alertFreqMhz = alertFreqMhz,
                alertFreqGhz = alertFreqGhz,
                validCoord = validCoord,
                validBearing = validBearing,
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                roadName = roadName,
                corroborated = corroborated,
                nowMs = nowMs
            )
            // Strictly hold active in-progress sessions out of the heatmap until close.
            return null
        }

        // Stationary re-lock coalescing: if a recent stopped-at-a-light encounter on the same band
        // closed within 30s at the same spot (< 25m) and ±15 MHz (or null freq), resume its exact ID
        // so Room upserts the single encounter row instead of creating duplicates.
        val recentClosed = lastStationaryClosed
        if (current == null &&
            isStationary &&
            recentClosed != null &&
            (nowMs - recentClosed.closedAtMs) <= STATIONARY_RELOCK_WINDOW_MS &&
            SessionManager.matchesStationaryRelockMhz(
                recentClosed.pending.band,
                recentClosed.pending.frequencyMhz,
                alert.band,
                alertFreqMhz
            ) &&
            SessionManager.isWithinStationaryDisplacement(
                recentClosed.pending.peakLat,
                recentClosed.pending.peakLng,
                validCoord?.lat,
                validCoord?.lng
            )
        ) {
            val resumed = recentClosed.pending
            lastStationaryClosed = null
            if (lastInMotionClosed?.pending?.id == resumed.id) {
                lastInMotionClosed = null
            }
            updatePendingEncounter(
                current = resumed,
                alert = alert,
                alertFreqMhz = alertFreqMhz,
                alertFreqGhz = alertFreqGhz,
                validCoord = validCoord,
                validBearing = validBearing,
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                roadName = roadName,
                corroborated = corroborated,
                nowMs = nowMs
            )
            active = resumed
            return null
        }

        // Bounded in-motion brief-dropout bridge: if a recent radar encounter on the same band
        // & within ±15 MHz had its last packet <= 10s ago, vehicle displacement is <= 150 m, and
        // travel heading is consistent (<= 35° delta), coalesce back into the same encounter ID.
        val recentInMotion = lastInMotionClosed
        if (current == null &&
            recentInMotion != null &&
            canCoalesceInMotionRelock(
                previous = recentInMotion.pending,
                incomingBand = alert.band,
                incomingFreqMhz = alertFreqMhz,
                validCoord = validCoord,
                validBearing = validBearing,
                nowMs = nowMs
            )
        ) {
            val resumed = recentInMotion.pending
            lastInMotionClosed = null
            if (lastStationaryClosed?.pending?.id == resumed.id) {
                lastStationaryClosed = null
            }
            updatePendingEncounter(
                current = resumed,
                alert = alert,
                alertFreqMhz = alertFreqMhz,
                alertFreqGhz = alertFreqGhz,
                validCoord = validCoord,
                validBearing = validBearing,
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                roadName = roadName,
                corroborated = corroborated,
                nowMs = nowMs
            )
            active = resumed
            return null
        }

        // Different band/freq or expired gap -> finalize previous at its peak-signal GPS, start new
        val completed = current?.let { finalizeAndRememberStationary(it, nowMs, weakSignalThresholdTen) }
        val startCoord = validCoord ?: return completed
        val sanitizedRoad = com.example.service.AddressDisplayFormatter.stripHouseNumber(roadName)
        active = PendingEncounter(
            id = UUID.randomUUID().toString(),
            tripSessionId = currentTripSessionId,
            band = alert.band,
            frequencyGhz = alertFreqGhz,
            frequencyMhz = alertFreqMhz,
            startLat = startCoord.lat,
            startLng = startCoord.lng,
            peakLat = startCoord.lat,
            peakLng = startCoord.lng,
            endLat = startCoord.lat,
            endLng = startCoord.lng,
            travelDistanceMeters = 0.0,
            bearingDeg = validBearing,
            lastBearingDeg = validBearing,
            roadName = sanitizedRoad,
            initialBars = alert.signalBars,
            minBars = alert.signalBars,
            peakBars = alert.signalBars,
            maxBars = alert.maxBars.coerceAtLeast(1),
            telemetryTickCount = 1,
            wasBsmFlagged = false,
            wasJunked = alert.isJunked,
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

    private fun canCoalesceInMotionRelock(
        previous: PendingEncounter,
        incomingBand: RadarBand,
        incomingFreqMhz: Int?,
        validCoord: LatLngPoint?,
        validBearing: Double?,
        nowMs: Long
    ): Boolean {
        if (previous.wasBsmFlagged || previous.wasJunked) return false
        if (!isInMotionCoalesceEligibleBand(previous.band) || previous.band != incomingBand) return false
        val gapMs = nowMs - previous.lastSeenAtMs
        if (gapMs < 0L || gapMs > IN_MOTION_RELOCK_WINDOW_MS) return false
        val freqMatches = if (previous.frequencyMhz != null && incomingFreqMhz != null) {
            RadarSignalIntelligence.frequenciesMatchMhz(
                previous.frequencyMhz,
                incomingFreqMhz,
                IN_MOTION_RELOCK_TOLERANCE_MHZ
            )
        } else {
            true
        }
        if (!freqMatches) return false
        if (validCoord == null) return false

        val displacementMeters = AheadFilter.haversineMeters(
            LatLngPoint(previous.endLat, previous.endLng),
            validCoord
        )
        if (!displacementMeters.isFinite() || displacementMeters > IN_MOTION_RELOCK_MAX_DISPLACEMENT_METERS) {
            return false
        }

        val prevHeading = previous.lastBearingDeg ?: previous.bearingDeg
        val currHeading = validBearing
            ?: if (displacementMeters >= 5.0) {
                computeBearingDeg(
                    previous.endLat,
                    previous.endLng,
                    validCoord.lat,
                    validCoord.lng
                )
            } else {
                null
            }
        if (prevHeading != null && currHeading != null) {
            if (angularDeltaDeg(prevHeading, currHeading) > IN_MOTION_RELOCK_MAX_HEADING_DELTA_DEG) {
                return false
            }
        } else if (displacementMeters > STATIONARY_RELOCK_MAX_DISPLACEMENT_METERS) {
            return false
        }
        return true
    }

    private fun updatePendingEncounter(
        current: PendingEncounter,
        alert: UnidenAlert,
        alertFreqMhz: Int?,
        alertFreqGhz: Double?,
        validCoord: LatLngPoint?,
        validBearing: Double?,
        speedMph: Double,
        speedLimitMph: Int?,
        roadName: String,
        corroborated: Boolean,
        nowMs: Long
    ) {
        val dt = (nowMs - current.lastSeenAtMs).coerceAtLeast(1L)
        if (alert.isInstantOnHit ||
            RadarSignalIntelligence.isInstantOnJump(current.peakBars, alert.signalBars, dt)
        ) {
            current.isInstantOn = true
        }
        if (current.frequencyMhz == null && alertFreqMhz != null) {
            current.frequencyMhz = alertFreqMhz
            current.frequencyGhz = alertFreqGhz
        }
        current.telemetryTickCount += 1
        current.maxBars = maxOf(current.maxBars, alert.maxBars.coerceAtLeast(1))
        if (alert.signalBars < current.minBars) {
            current.minBars = alert.signalBars
        }
        val cleanRoad = com.example.service.AddressDisplayFormatter.stripHouseNumber(roadName)
        if (cleanRoad.isNotEmpty() && (current.roadName.isBlank() || alert.signalBars >= current.peakBars)) {
            current.roadName = cleanRoad
        }
        if (alert.signalBars >= current.peakBars) {
            current.peakBars = alert.signalBars
            if (validCoord != null) {
                current.peakLat = validCoord.lat
                current.peakLng = validCoord.lng
                if (validBearing != null) {
                    current.bearingDeg = validBearing
                }
            }
        }
        if (validCoord != null) {
            val stepMeters = AheadFilter.haversineMeters(
                LatLngPoint(current.endLat, current.endLng),
                validCoord
            )
            if (validBearing != null) {
                current.lastBearingDeg = validBearing
            } else if (stepMeters >= 5.0) {
                current.lastBearingDeg = computeBearingDeg(
                    current.endLat,
                    current.endLng,
                    validCoord.lat,
                    validCoord.lng
                )
            }
            if (stepMeters in 0.5..5_000.0) {
                current.travelDistanceMeters += stepMeters
            }
            current.endLat = validCoord.lat
            current.endLng = validCoord.lng
        }
        if (alert.direction != RadarDirection.UNKNOWN) {
            if (current.startDirection == RadarDirection.UNKNOWN) {
                current.startDirection = alert.direction
            }
            if (isPassByTransition(current.startDirection, alert.direction) ||
                isPassByTransition(current.endDirection, alert.direction)
            ) {
                current.hadDirectionPassBy = true
            }
            current.endDirection = alert.direction
        }
        current.speedMph = maxOf(current.speedMph, speedMph)
        if (speedLimitMph != null) current.speedLimitMph = speedLimitMph
        if (corroborated) current.sabreCorroborated = true
        current.lastSeenAtMs = nowMs
    }

    private fun finalizeAndRememberStationary(
        p: PendingEncounter,
        nowMs: Long,
        weakSignalThresholdTen: Int
    ): AlertEncounter? {
        val finalized = finalizeEncounter(p, weakSignalThresholdTen)
        val eligibleForBridge = !p.wasBsmFlagged &&
            !p.wasJunked &&
            finalized?.isBsmFlagged != true
        if (eligibleForBridge) {
            if (p.speedMph < STATIONARY_SPEED_THRESHOLD_MPH) {
                lastStationaryClosed = RecentClosedSession(pending = p, closedAtMs = nowMs)
            }
            if (isInMotionCoalesceEligibleBand(p.band)) {
                lastInMotionClosed = RecentClosedSession(pending = p, closedAtMs = nowMs)
            }
        }
        return finalized
    }

    fun flushIfIdle(
        nowMs: Long = System.currentTimeMillis(),
        weakSignalThresholdTen: Int = DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN
    ): AlertEncounter? = synchronized(trackerLock) {
        val current = active ?: return null
        if (nowMs - current.lastSeenAtMs >= IDLE_FLUSH_MS) {
            active = null
            return finalizeAndRememberStationary(current, nowMs, weakSignalThresholdTen)
        }
        return null
    }

    fun forceFlush(
        weakSignalThresholdTen: Int = DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN
    ): AlertEncounter? = synchronized(trackerLock) {
        val current = active ?: return null
        active = null
        return finalizeEncounter(current, weakSignalThresholdTen)
    }

    private fun finalizeEncounter(
        p: PendingEncounter,
        weakSignalThresholdTen: Int
    ): AlertEncounter? {
        // Tier 1 BSM & junk exclusion: never emit BSM-flagged or detector-junked sessions
        if (p.wasBsmFlagged || p.wasJunked) return null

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
            hadDirectionPassBy = p.hadDirectionPassBy,
            band = p.band
        )
        val eligibleSabreCorroborated = p.sabreCorroborated &&
            RadarSignalIntelligence.isEligibleForSabrePoliceCorroboration(
                band = p.band,
                signalBars = p.peakBars,
                maxBars = p.maxBars,
                isLikelyBsm = p.wasBsmFlagged,
                isJunked = p.wasJunked
            )
        p.sabreCorroborated = eligibleSabreCorroborated
        val isUnflaggedMovingBsm = isMovingBsmHeuristic(
            band = p.band,
            travelDistanceMeters = p.travelDistanceMeters,
            straightLineSpanMeters = straightLineSpanMeters,
            durationMs = durationMs,
            speedMph = p.speedMph,
            hadDirectionPassBy = p.hadDirectionPassBy,
            barSpread = barSpread,
            peakStrengthTen = peakStrengthTen,
            sabreCorroborated = eligibleSabreCorroborated
        )
        val excludedWeak = peakStrengthTen <= weakSignalThresholdTen.coerceIn(1, 4)
        val heuristicTags = inferDeterministicTags(p)
        if (p.countedInTripSession) {
            rememberCountedEncounterIdLocked(p.id)
        }

        return AlertEncounter(
            id = p.id,
            lat = p.peakLat,
            lng = p.peakLng,
            endLat = p.endLat,
            endLng = p.endLng,
            bearingDeg = p.bearingDeg,
            roadName = com.example.service.AddressDisplayFormatter.stripHouseNumber(p.roadName),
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
            sabreCorroborated = eligibleSabreCorroborated,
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
            tripSessionId = p.tripSessionId,
            frequencyMhz = p.frequencyMhz,
            isJunked = p.wasJunked
        )
    }

    private fun hasNearbyPoliceSabre(location: LatLngPoint?, alerts: List<RoadAlert>): Boolean {
        if (location == null || alerts.isEmpty()) return false
        return alerts.any { alert ->
            (alert.type == SabreAlertType.POLICE ||
                alert.type == SabreAlertType.SPEED_TRAP ||
                alert.type == SabreAlertType.CAMERA) &&
                AheadFilter.haversineMeters(location, LatLngPoint(alert.lat, alert.lng)) <= 965.0
        }
    }

    companion object {
        const val DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN: Int = 2
        const val TRIP_IDLE_SPLIT_MS: Long = 15L * 60L * 1_000L
        const val STATIONARY_SPEED_THRESHOLD_MPH: Double = 3.0
        const val STATIONARY_RELOCK_WINDOW_MS: Long = 30_000L
        const val STATIONARY_RELOCK_TOLERANCE_MHZ: Int = 15
        const val STATIONARY_RELOCK_MAX_DISPLACEMENT_METERS: Double = 25.0
        const val IDLE_FLUSH_MS: Long = 4_000L
        const val IN_MOTION_RELOCK_WINDOW_MS: Long = 10_000L
        const val IN_MOTION_RELOCK_TOLERANCE_MHZ: Int = 15
        const val IN_MOTION_RELOCK_MAX_DISPLACEMENT_METERS: Double = 150.0
        const val IN_MOTION_RELOCK_MAX_HEADING_DELTA_DEG: Double = 35.0

        internal fun isInMotionCoalesceEligibleBand(band: RadarBand): Boolean {
            return band == RadarBand.MRCD ||
                band == RadarBand.K ||
                band == RadarBand.KA ||
                band == RadarBand.X ||
                band == RadarBand.GATSO ||
                band == RadarBand.POP
        }

        internal fun angularDeltaDeg(bearingA: Double, bearingB: Double): Double {
            val normA = ((bearingA % 360.0) + 360.0) % 360.0
            val normB = ((bearingB % 360.0) + 360.0) % 360.0
            val diff = abs(normA - normB)
            return if (diff > 180.0) 360.0 - diff else diff
        }

        internal fun computeBearingDeg(
            fromLat: Double,
            fromLng: Double,
            toLat: Double,
            toLng: Double
        ): Double {
            val lat1 = Math.toRadians(fromLat)
            val lat2 = Math.toRadians(toLat)
            val dLng = Math.toRadians(toLng - fromLng)
            val y = sin(dLng) * cos(lat2)
            val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
            val deg = Math.toDegrees(atan2(y, x))
            return ((deg % 360.0) + 360.0) % 360.0
        }

        /**
         * Returns true when a signal bar reading exceeds [weakSignalThresholdTen] on the
         * normalized 1..10 scale (matching [AlertEncounter.excludedWeakSignal] cutoff).
         */
        fun isAboveWeakSignalThreshold(
            signalBars: Int,
            maxBars: Int = 8,
            weakSignalThresholdTen: Int = DEFAULT_WEAK_SIGNAL_THRESHOLD_TEN
        ): Boolean {
            val strengthTen = AlertEncounter.computePeakStrengthTen(signalBars, maxBars)
            return strengthTen > weakSignalThresholdTen.coerceIn(1, 4)
        }

        /**
         * Returns true when a finalized [AlertEncounter] is valid for heatmap commit
         * (non-BSM, non-junked, non-moving-follow, above weak-signal cutoff, finite GPS coordinates).
         */
        fun isHeatmapEligible(encounter: AlertEncounter): Boolean {
            return !encounter.isBsmFlagged &&
                !encounter.isJunked &&
                !encounter.isMovingFollowSource &&
                !encounter.excludedWeakSignal &&
                encounter.lat.isFinite() &&
                encounter.lng.isFinite() &&
                encounter.lat in -90.0..90.0 &&
                encounter.lng in -180.0..180.0
        }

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
            hadDirectionPassBy: Boolean,
            band: RadarBand = RadarBand.UNKNOWN
        ): Boolean {
            // Never drop protected law-enforcement bands (Ka/Laser/POP) or confirmed Front<->Rear pass-bys.
            if (AutoMuteIntelligenceEngine.isRadarBandProtected(band)) return false
            if (hadDirectionPassBy) return false
            if (speedMph < 12.0) return false
            if (travelDistanceMeters >= 800.0) return true
            if (travelDistanceMeters >= 450.0 && durationMs >= 20_000L) return true
            val lockedSameDirection = (startDirection == endDirection || startDirection == RadarDirection.UNKNOWN) &&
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
                RadarBand.MRCD, RadarBand.GATSO, RadarBand.POP -> tags.add(AlertClassTag.INSTANT_ON_TRAP)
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
