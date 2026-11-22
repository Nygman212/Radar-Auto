package com.example.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.GeoLockoutRule
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert

enum class AlertSource(val label: String) {
    RADAR("Uniden R8"),
    SABRE("SABRE")
}

enum class AutoMuteOrigin(val label: String) {
    MANUAL_HEATMAP("Heatmap Zone"),
    SUGGESTION_ACCEPTED("Suggested"),
    LIVE_LOCKOUT("Live Lockout"),
    LEGACY_MIGRATED("Migrated")
}

/**
 * Unified persistent alert encounter ledger stored in local SQLite (Room).
 * Records both Uniden R8 radar hits (pinned at peak-signal GPS) and SABRE road alerts
 * with full spatial/RF telemetry, normalized peak signal strength (1..10), and trip IDs.
 */
@Entity(
    tableName = "alert_history",
    indices = [
        Index(value = ["occurredAtMs"]),
        Index(value = ["source", "occurredAtMs"]),
        Index(value = ["radarBand", "excludedWeakSignal"])
    ]
)
data class AlertHistoryEntity(
    @PrimaryKey val id: String,
    val source: String,
    val lat: Double,
    val lng: Double,
    val endLat: Double? = null,
    val endLng: Double? = null,
    val bearingDeg: Double? = null,
    val roadName: String = "",
    val occurredAtMs: Long,
    val startedAtMs: Long,
    val endedAtMs: Long,
    // Radar-specific fields
    val radarBand: String? = null,
    val frequencyGhz: Double? = null,
    val initialBars: Int = 1,
    val peakBars: Int = 1,
    val maxBars: Int = 8,
    val peakStrengthTen: Int = AlertEncounter.computePeakStrengthTen(peakBars, maxBars),
    val excludedWeakSignal: Boolean = false,
    val isBsmFlagged: Boolean = false,
    val travelDistanceMeters: Double = 0.0,
    val tripSessionId: String = "",
    val telemetryTickCount: Int = 1,
    val isInstantOn: Boolean = false,
    val direction: String? = null,
    val endDirection: String? = null,
    val durationMs: Long = 0L,
    val speedMph: Double = 0.0,
    val speedLimitMph: Int? = null,
    val sabreCorroborated: Boolean = false,
    val tagsCsv: String = "",
    val aiConfidence: Double? = null,
    val aiExplanation: String? = null,
    val aiTagged: Boolean = false,
    // SABRE-specific fields
    val sabreType: String? = null,
    val sabreDescription: String = "",
    val sabreHitCount: Int = 1,
    val sabreConfidenceThumbs: Int = 1
) {
    fun alertSource(): AlertSource =
        AlertSource.entries.firstOrNull { it.name == source } ?: AlertSource.RADAR

    fun toAlertEncounter(): AlertEncounter? {
        if (alertSource() != AlertSource.RADAR) return null
        val band = RadarBand.entries.firstOrNull { it.name == radarBand } ?: RadarBand.UNKNOWN
        val startDir = RadarDirection.entries.firstOrNull { it.name == direction } ?: RadarDirection.UNKNOWN
        val finalDir = RadarDirection.entries.firstOrNull { it.name == endDirection } ?: startDir
        val tags = if (tagsCsv.isBlank()) {
            emptyList()
        } else {
            tagsCsv.split(',').mapNotNull { token ->
                AlertClassTag.entries.firstOrNull { it.name == token.trim() }
            }
        }
        val safeMaxBars = maxBars.coerceAtLeast(1)
        val resolvedPeakTen = if (peakStrengthTen in 1..10) {
            peakStrengthTen
        } else {
            AlertEncounter.computePeakStrengthTen(peakBars, safeMaxBars)
        }
        return AlertEncounter(
            id = id,
            lat = lat,
            lng = lng,
            endLat = endLat,
            endLng = endLng,
            bearingDeg = bearingDeg,
            roadName = roadName,
            band = band,
            frequencyGhz = frequencyGhz,
            initialBars = initialBars,
            peakBars = peakBars,
            isInstantOn = isInstantOn,
            direction = startDir,
            endDirection = finalDir,
            durationMs = durationMs,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            sabreCorroborated = sabreCorroborated,
            startedAtMs = startedAtMs,
            endedAtMs = endedAtMs,
            tags = tags,
            aiConfidence = aiConfidence,
            aiExplanation = aiExplanation,
            aiTagged = aiTagged,
            travelDistanceMeters = travelDistanceMeters,
            maxBars = safeMaxBars,
            peakStrengthTen = resolvedPeakTen,
            excludedWeakSignal = excludedWeakSignal,
            isBsmFlagged = isBsmFlagged,
            telemetryTickCount = telemetryTickCount.coerceAtLeast(1),
            tripSessionId = tripSessionId
        )
    }

    fun toSabreHistoricalAlert(): SabreHistoricalAlert? {
        if (alertSource() != AlertSource.SABRE) return null
        val type = SabreAlertType.entries.firstOrNull { it.name == sabreType } ?: SabreAlertType.OTHER
        return SabreHistoricalAlert(
            id = id,
            lat = lat,
            lng = lng,
            type = type,
            roadName = roadName,
            description = sabreDescription,
            hitCount = sabreHitCount.coerceAtLeast(1),
            totalConfidenceThumbs = sabreConfidenceThumbs.coerceAtLeast(1),
            firstSeenMs = startedAtMs,
            lastSeenMs = endedAtMs
        )
    }

    companion object {
        fun fromAlertEncounter(encounter: AlertEncounter): AlertHistoryEntity {
            val ts = encounter.endedAtMs.takeIf { it > 0L } ?: encounter.startedAtMs
            return AlertHistoryEntity(
                id = encounter.id,
                source = AlertSource.RADAR.name,
                lat = encounter.lat,
                lng = encounter.lng,
                endLat = encounter.endLat,
                endLng = encounter.endLng,
                bearingDeg = encounter.bearingDeg,
                roadName = encounter.roadName,
                occurredAtMs = ts,
                startedAtMs = encounter.startedAtMs,
                endedAtMs = ts,
                radarBand = encounter.band.name,
                frequencyGhz = encounter.frequencyGhz,
                initialBars = encounter.initialBars,
                peakBars = encounter.peakBars,
                maxBars = encounter.maxBars.coerceAtLeast(1),
                peakStrengthTen = encounter.peakStrengthTen.coerceIn(1, 10),
                excludedWeakSignal = encounter.excludedWeakSignal,
                isBsmFlagged = encounter.isBsmFlagged,
                travelDistanceMeters = encounter.travelDistanceMeters,
                tripSessionId = encounter.tripSessionId,
                telemetryTickCount = encounter.telemetryTickCount.coerceAtLeast(1),
                isInstantOn = encounter.isInstantOn,
                direction = encounter.direction.name,
                endDirection = encounter.endDirection.name,
                durationMs = encounter.durationMs,
                speedMph = encounter.speedMph,
                speedLimitMph = encounter.speedLimitMph,
                sabreCorroborated = encounter.sabreCorroborated,
                tagsCsv = encounter.tags.joinToString(",") { it.name },
                aiConfidence = encounter.aiConfidence,
                aiExplanation = encounter.aiExplanation,
                aiTagged = encounter.aiTagged
            )
        }

        fun fromSabreHistoricalAlert(alert: SabreHistoricalAlert): AlertHistoryEntity {
            val ts = alert.lastSeenMs.takeIf { it > 0L } ?: alert.firstSeenMs
            return AlertHistoryEntity(
                id = alert.id,
                source = AlertSource.SABRE.name,
                lat = alert.lat,
                lng = alert.lng,
                roadName = alert.roadName,
                occurredAtMs = ts,
                startedAtMs = alert.firstSeenMs,
                endedAtMs = ts,
                sabreType = alert.type.name,
                sabreDescription = alert.description,
                sabreHitCount = alert.hitCount.coerceAtLeast(1),
                sabreConfidenceThumbs = alert.totalConfidenceThumbs.coerceAtLeast(1)
            )
        }
    }
}

/**
 * Permanently remembered Geofenced Auto-Mute Zone stored in SQLite.
 * Supports K, X, and geofenced MRCD (with directional heading match by default,
 * toggleable to Any Direction). Ka, Laser, and POP remain strictly protected.
 */
@Entity(
    tableName = "auto_mute_zones",
    indices = [
        Index(value = ["source", "enabled"]),
        Index(value = ["radarBand", "enabled"])
    ]
)
data class AutoMuteZoneEntity(
    @PrimaryKey val id: String,
    val source: String,
    val lat: Double,
    val lng: Double,
    val radiusMeters: Double = 180.0,
    val radarBand: String? = null,
    val frequencyGhz: Double? = null,
    val frequencyToleranceGhz: Double = 0.010,
    val bearingDeg: Double? = null,
    val headingToleranceDeg: Double = 45.0,
    val matchHeading: Boolean = false,
    val lastMatchedAtMs: Long? = null,
    val sabreType: String? = null,
    val roadName: String = "",
    val origin: String = AutoMuteOrigin.MANUAL_HEATMAP.name,
    val hitCount: Int = 1,
    val enabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun alertSource(): AlertSource =
        AlertSource.entries.firstOrNull { it.name == source } ?: AlertSource.RADAR

    fun resolvedRadarBand(): RadarBand? =
        radarBand?.let { name -> RadarBand.entries.firstOrNull { it.name == name } }

    fun resolvedSabreType(): SabreAlertType? =
        sabreType?.let { name -> SabreAlertType.entries.firstOrNull { it.name == name } }

    fun resolvedOrigin(): AutoMuteOrigin =
        AutoMuteOrigin.entries.firstOrNull { it.name == origin } ?: AutoMuteOrigin.MANUAL_HEATMAP

    fun toGeoLockoutRule(): GeoLockoutRule? {
        if (alertSource() != AlertSource.RADAR) return null
        val band = resolvedRadarBand() ?: return null
        return GeoLockoutRule(
            id = id,
            lat = lat,
            lng = lng,
            radiusMeters = radiusMeters,
            band = band,
            frequencyGhz = frequencyGhz,
            frequencyToleranceGhz = frequencyToleranceGhz,
            bearingDeg = bearingDeg,
            headingToleranceDeg = headingToleranceDeg,
            matchHeading = matchHeading,
            roadName = roadName,
            isAutoLearned = resolvedOrigin() == AutoMuteOrigin.SUGGESTION_ACCEPTED,
            passCount = hitCount,
            enabled = enabled,
            createdAtMs = createdAtMs
        )
    }

    companion object {
        fun fromGeoLockoutRule(
            rule: GeoLockoutRule,
            origin: AutoMuteOrigin = if (rule.isAutoLearned) AutoMuteOrigin.SUGGESTION_ACCEPTED else AutoMuteOrigin.LIVE_LOCKOUT
        ): AutoMuteZoneEntity {
            return AutoMuteZoneEntity(
                id = rule.id,
                source = AlertSource.RADAR.name,
                lat = rule.lat,
                lng = rule.lng,
                radiusMeters = rule.radiusMeters,
                radarBand = rule.band.name,
                frequencyGhz = rule.frequencyGhz,
                frequencyToleranceGhz = rule.frequencyToleranceGhz,
                bearingDeg = rule.bearingDeg,
                headingToleranceDeg = rule.headingToleranceDeg,
                matchHeading = rule.matchHeading,
                roadName = rule.roadName,
                origin = origin.name,
                hitCount = rule.passCount.coerceAtLeast(1),
                enabled = rule.enabled,
                createdAtMs = rule.createdAtMs
            )
        }
    }
}

/**
 * Permanently remembers user-rejected auto-mute suggestions so dismissed low-value K/X
 * hotspots are not repeatedly suggested.
 */
@Entity(
    tableName = "rejected_suggestions",
    indices = [
        Index(value = ["radarBand"])
    ]
)
data class RejectedSuggestionEntity(
    @PrimaryKey val fingerprintKey: String,
    val lat: Double,
    val lng: Double,
    val radarBand: String,
    val frequencyGhz: Double? = null,
    val roadName: String = "",
    val rejectedAtMs: Long = System.currentTimeMillis()
) {
    fun resolvedRadarBand(): RadarBand =
        RadarBand.entries.firstOrNull { it.name == radarBand } ?: RadarBand.K
}
