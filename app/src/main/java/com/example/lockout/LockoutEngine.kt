package com.example.lockout

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.service.VoiceAlertPolicy
import com.example.state.GeoLockoutRule
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.UnidenAlert
import com.example.uniden.RadarSignalIntelligence
import java.util.UUID
import kotlin.math.abs

/**
 * Highway Radar-style GPS + Frequency Auto-Lockout and Speed-Based Quiet Ride evaluator.
 * - Never auto-locks Ka, Laser, MRCD, or POP alerts (safety invariant).
 * - Automatically learns stationary K / X false-alert rules after 3 consistent passes
 *   within ~120 m & +-0.008 GHz.
 * - Evaluates whether an alert should be audio-suppressed by a lockout or low-speed threshold.
 */
object LockoutEngine {

    const val MIN_AUTO_LEARN_PASSES = 2
    const val DEFAULT_AUTO_LEARN_PASSES = 3
    const val MAX_AUTO_LEARN_PASSES = 8
    private const val CANDIDATE_RADIUS_METERS = 120.0

    data class LockoutCandidate(
        val lat: Double,
        val lng: Double,
        val band: RadarBand,
        val frequencyGhz: Double?,
        val bearingDeg: Double?,
        val roadName: String,
        var passCount: Int,
        var lastPassMs: Long
    )

    data class AudioSuppressionDecision(
        val shouldMuteAudio: Boolean,
        val matchedLockout: GeoLockoutRule? = null,
        val reason: String? = null
    )

    fun isEligibleForAutoLockout(band: RadarBand): Boolean {
        return band == RadarBand.K || band == RadarBand.X
    }

    fun isEligibleForGeofenceMute(band: RadarBand): Boolean {
        return band == RadarBand.K || band == RadarBand.X || band == RadarBand.MRCD
    }

    fun evaluateSuppression(
        alert: UnidenAlert,
        location: Location?,
        speedMph: Double,
        speedLimitMph: Int?,
        settings: RadarHudSettings,
        lockouts: List<GeoLockoutRule>
    ): AudioSuppressionDecision {
        // Ka, Laser, and POP are NEVER suppressed by lockouts or low-speed quiet ride
        if (!isEligibleForGeofenceMute(alert.band)) {
            return AudioSuppressionDecision(shouldMuteAudio = false)
        }

        val matched = if (settings.autoLockoutsEnabled && location != null) {
            findMatchingLockout(alert, location, lockouts)
        } else {
            null
        }
        if (matched != null) {
            val dirSuffix = if (matched.matchHeading && matched.bearingDeg != null) " • Directional" else ""
            return AudioSuppressionDecision(
                shouldMuteAudio = true,
                matchedLockout = matched,
                reason = "GPS Lockout (${matched.roadName.ifBlank { alert.band.displayName }}$dirSuffix)"
            )
        }

        // Low-speed quiet ride applies ONLY to K/X (never globally mutes MRCD)
        if (!isEligibleForAutoLockout(alert.band)) {
            return AudioSuppressionDecision(shouldMuteAudio = false)
        }

        // Strict Speed-Limit Override: when exceeding (postedSpeedLimit + margin) with Quiet Over/Below
        // Speed Limit active, NEVER silence radar audio via Low-Speed Quiet Ride (e.g. 38 in a 25 zone).
        if (VoiceAlertPolicy.isOverSpeedLimitThreshold(speedMph, speedLimitMph, settings)) {
            return AudioSuppressionDecision(shouldMuteAudio = false)
        }

        if (settings.lowSpeedQuietMph > 0 && speedMph < settings.lowSpeedQuietMph) {
            return AudioSuppressionDecision(
                shouldMuteAudio = true,
                reason = "Low-Speed Quiet (<${settings.lowSpeedQuietMph} mph)"
            )
        }

        if (settings.quietBelowSpeedLimit && speedLimitMph != null && speedLimitMph > 0 && speedMph <= speedLimitMph) {
            return AudioSuppressionDecision(
                shouldMuteAudio = true,
                reason = "Quiet <= Speed Limit ($speedLimitMph mph)"
            )
        }

        return AudioSuppressionDecision(shouldMuteAudio = false)
    }

    fun findMatchingLockout(
        alert: UnidenAlert,
        location: Location,
        lockouts: List<GeoLockoutRule>
    ): GeoLockoutRule? {
        if (!isEligibleForGeofenceMute(alert.band)) return null
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val bearing = if (location.hasBearing()) location.bearing.toDouble() else null

        return lockouts.firstOrNull { rule ->
            if (!rule.enabled || rule.band != alert.band) return@firstOrNull false
            val dist = AheadFilter.haversineMeters(carPt, LatLngPoint(rule.lat, rule.lng))
            if (dist > rule.radiusMeters) return@firstOrNull false
            if (rule.frequencyGhz != null && alert.frequencyGhz != null &&
                !RadarSignalIntelligence.frequenciesMatch(rule.frequencyGhz, alert.frequencyGhz, rule.frequencyToleranceGhz)
            ) {
                return@firstOrNull false
            }
            if (rule.matchHeading && rule.bearingDeg != null) {
                if (bearing == null) return@firstOrNull false
                val angleDiff = abs(((bearing - rule.bearingDeg + 540.0) % 360.0) - 180.0)
                if (angleDiff > rule.headingToleranceDeg.coerceIn(15.0, 120.0)) return@firstOrNull false
            }
            true
        }
    }

    /**
     * Tracks a completed K/X pass and returns a newly auto-learned GeoLockoutRule once
     * the same stationary spot + frequency has been passed on [requiredPassCount] separate passes
     * (default 3, configurable range 2–8).
     */
    fun recordCandidatePass(
        candidates: MutableList<LockoutCandidate>,
        lat: Double,
        lng: Double,
        band: RadarBand,
        frequencyGhz: Double?,
        bearingDeg: Double?,
        roadName: String,
        sabreCorroborated: Boolean,
        existingRules: List<GeoLockoutRule>,
        requiredPassCount: Int = DEFAULT_AUTO_LEARN_PASSES,
        nowMs: Long = System.currentTimeMillis()
    ): GeoLockoutRule? {
        if (!isEligibleForAutoLockout(band) || sabreCorroborated) return null
        val pt = LatLngPoint(lat, lng)

        // Skip if already covered by an existing rule
        val alreadyExists = existingRules.any { r ->
            r.band == band &&
                AheadFilter.haversineMeters(pt, LatLngPoint(r.lat, r.lng)) <= r.radiusMeters &&
                (r.frequencyGhz == null || frequencyGhz == null ||
                    RadarSignalIntelligence.frequenciesMatch(r.frequencyGhz, frequencyGhz, r.frequencyToleranceGhz))
        }
        if (alreadyExists) return null

        val match = candidates.firstOrNull { c ->
            c.band == band &&
                AheadFilter.haversineMeters(pt, LatLngPoint(c.lat, c.lng)) <= CANDIDATE_RADIUS_METERS &&
                (c.frequencyGhz == null || frequencyGhz == null ||
                    RadarSignalIntelligence.frequenciesMatch(c.frequencyGhz, frequencyGhz, 0.008))
        }

        if (match == null) {
            candidates.add(
                LockoutCandidate(
                    lat = lat,
                    lng = lng,
                    band = band,
                    frequencyGhz = frequencyGhz,
                    bearingDeg = bearingDeg,
                    roadName = roadName,
                    passCount = 1,
                    lastPassMs = nowMs
                )
            )
            return null
        }

        // Require at least 2 minutes between distinct passes so sitting at a stoplight doesn't count as 3 passes
        if (nowMs - match.lastPassMs >= 120_000L) {
            match.passCount += 1
            match.lastPassMs = nowMs
        }

        val targetPasses = requiredPassCount.coerceIn(MIN_AUTO_LEARN_PASSES, MAX_AUTO_LEARN_PASSES)
        if (match.passCount >= targetPasses) {
            candidates.remove(match)
            return GeoLockoutRule(
                id = UUID.randomUUID().toString(),
                lat = match.lat,
                lng = match.lng,
                radiusMeters = CANDIDATE_RADIUS_METERS,
                band = band,
                frequencyGhz = frequencyGhz,
                bearingDeg = bearingDeg,
                roadName = roadName,
                isAutoLearned = true,
                passCount = match.passCount,
                enabled = true,
                createdAtMs = nowMs
            )
        }
        return null
    }
}
