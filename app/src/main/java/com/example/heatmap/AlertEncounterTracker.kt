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
import java.util.UUID

/**
 * Aggregates raw high-frequency Uniden R8 alert packets into geo-stamped
 * AlertEncounters with Instant-On detection, pass-by direction, speed context,
 * and SABRE police/trap corroboration.
 */
class AlertEncounterTracker {

    private data class PendingEncounter(
        val id: String,
        val band: RadarBand,
        val frequencyGhz: Double?,
        val startLat: Double,
        val startLng: Double,
        var peakLat: Double,
        var peakLng: Double,
        var endLat: Double,
        var endLng: Double,
        val bearingDeg: Double?,
        val roadName: String,
        val initialBars: Int,
        var peakBars: Int,
        var isInstantOn: Boolean,
        val startDirection: RadarDirection,
        var endDirection: RadarDirection,
        var speedMph: Double,
        var speedLimitMph: Int?,
        var sabreCorroborated: Boolean,
        val startedAtMs: Long,
        var lastSeenAtMs: Long
    )

    private var active: PendingEncounter? = null

    fun onAlertPacket(
        alert: UnidenAlert?,
        location: Location?,
        speedMph: Double,
        speedLimitMph: Int?,
        roadName: String,
        sabreAlerts: List<RoadAlert>,
        nowMs: Long = System.currentTimeMillis()
    ): AlertEncounter? {
        if (alert == null) {
            // Only close if alert cleared or timed out (>3.5s)
            val current = active ?: return null
            if (nowMs - current.lastSeenAtMs >= 1_500L) {
                active = null
                return finalizeEncounter(current)
            }
            return null
        }

        val current = active
        val isSame = current != null &&
            current.band == alert.band &&
            RadarSignalIntelligence.frequenciesMatch(current.frequencyGhz, alert.frequencyGhz, 0.010) &&
            (nowMs - current.lastSeenAtMs) <= 6_000L

        val corroborated = hasNearbyPoliceSabre(location, sabreAlerts)

        if (isSame && current != null) {
            val dt = (nowMs - current.lastSeenAtMs).coerceAtLeast(1L)
            if (RadarSignalIntelligence.isInstantOnJump(current.peakBars, alert.signalBars, dt)) {
                current.isInstantOn = true
            }
            if (alert.signalBars >= current.peakBars) {
                current.peakBars = alert.signalBars
                if (location != null) {
                    current.peakLat = location.latitude
                    current.peakLng = location.longitude
                }
            }
            if (location != null) {
                current.endLat = location.latitude
                current.endLng = location.longitude
            }
            current.endDirection = alert.direction
            current.speedMph = maxOf(current.speedMph, speedMph)
            if (speedLimitMph != null) current.speedLimitMph = speedLimitMph
            if (corroborated) current.sabreCorroborated = true
            current.lastSeenAtMs = nowMs
            return null
        }

        // Different band/freq or expired gap -> finalize previous if present, start new
        val completed = current?.let { finalizeEncounter(it) }
        val lat = location?.latitude ?: return completed
        val lng = location.longitude
        active = PendingEncounter(
            id = UUID.randomUUID().toString(),
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            startLat = lat,
            startLng = lng,
            peakLat = lat,
            peakLng = lng,
            endLat = lat,
            endLng = lng,
            bearingDeg = location.takeIf { it.hasBearing() }?.bearing?.toDouble(),
            roadName = roadName,
            initialBars = alert.signalBars,
            peakBars = alert.signalBars,
            isInstantOn = alert.signalBars >= 5 || alert.band == RadarBand.POP,
            startDirection = alert.direction,
            endDirection = alert.direction,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            sabreCorroborated = corroborated,
            startedAtMs = nowMs,
            lastSeenAtMs = nowMs
        )
        return completed
    }

    fun flushIfIdle(nowMs: Long = System.currentTimeMillis()): AlertEncounter? {
        val current = active ?: return null
        if (nowMs - current.lastSeenAtMs >= 4_000L) {
            active = null
            return finalizeEncounter(current)
        }
        return null
    }

    fun forceFlush(): AlertEncounter? {
        val current = active ?: return null
        active = null
        return finalizeEncounter(current)
    }

    private fun finalizeEncounter(p: PendingEncounter): AlertEncounter {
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
            durationMs = (p.lastSeenAtMs - p.startedAtMs).coerceAtLeast(500L),
            speedMph = p.speedMph,
            speedLimitMph = p.speedLimitMph,
            sabreCorroborated = p.sabreCorroborated,
            startedAtMs = p.startedAtMs,
            endedAtMs = p.lastSeenAtMs,
            tags = heuristicTags,
            aiConfidence = null,
            aiExplanation = null,
            aiTagged = false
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
