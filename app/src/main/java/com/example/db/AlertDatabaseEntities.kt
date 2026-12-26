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

private val ALERT_SOURCE_BY_NAME: Map<String, AlertSource> =
    AlertSource.entries.associateBy { it.name }

private val RADAR_BAND_BY_NAME: Map<String, RadarBand> =
    RadarBand.entries.associateBy { it.name }

private val RADAR_DIRECTION_BY_NAME: Map<String, RadarDirection> =
    RadarDirection.entries.associateBy { it.name }

private val ALERT_CLASS_TAG_BY_NAME: Map<String, AlertClassTag> =
    AlertClassTag.entries.associateBy { it.name }

private val AUTO_MUTE_ORIGIN_BY_NAME: Map<String, AutoMuteOrigin> =
    AutoMuteOrigin.entries.associateBy { it.name }

private fun parseAlertClassTagsCsv(csv: String): List<AlertClassTag> {
    val len = csv.length
    if (len == 0) return emptyList()
    var result: ArrayList<AlertClassTag>? = null
    var cursor = 0
    while (cursor <= len) {
        val commaIdx = csv.indexOf(',', cursor)
        val rawEnd = if (commaIdx < 0) len else commaIdx
        var start = cursor
        var end = rawEnd
        while (start < end && csv[start].isWhitespace()) start++
        while (end > start && csv[end - 1].isWhitespace()) end--
        if (start < end) {
            val token = if (start == 0 && end == len) csv else csv.substring(start, end)
            val tag = ALERT_CLASS_TAG_BY_NAME[token]
            if (tag != null) {
                val list = result ?: ArrayList<AlertClassTag>(2).also { result = it }
                list.add(tag)
            }
        }
        if (commaIdx < 0) break
        cursor = commaIdx + 1
    }
    return result ?: emptyList()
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
    val sabreConfidenceThumbs: Int = 1,
    val linkedCameraId: String? = null,
    val mrcdConfirmed: Boolean = false
) {
    fun alertSource(): AlertSource =
        ALERT_SOURCE_BY_NAME[source] ?: AlertSource.RADAR

    fun toAlertEncounter(): AlertEncounter? {
        if (source == AlertSource.SABRE.name) return null
        val band = if (radarBand != null) RADAR_BAND_BY_NAME[radarBand] ?: RadarBand.UNKNOWN else RadarBand.UNKNOWN
        val startDir = if (direction != null) RADAR_DIRECTION_BY_NAME[direction] ?: RadarDirection.UNKNOWN else RadarDirection.UNKNOWN
        val finalDir = if (endDirection != null) RADAR_DIRECTION_BY_NAME[endDirection] ?: startDir else startDir
        val tags = parseAlertClassTagsCsv(tagsCsv)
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
            tripSessionId = tripSessionId,
            linkedCameraId = linkedCameraId,
            mrcdConfirmed = mrcdConfirmed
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
                aiTagged = encounter.aiTagged,
                linkedCameraId = encounter.linkedCameraId,
                mrcdConfirmed = encounter.mrcdConfirmed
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
    val createdAtMs: Long = System.currentTimeMillis(),
    val suppressCameraCallout: Boolean = true,
    val linkedCameraId: String? = null,
    val mrcdConfirmed: Boolean = false
) {
    fun alertSource(): AlertSource =
        ALERT_SOURCE_BY_NAME[source] ?: AlertSource.RADAR

    fun resolvedRadarBand(): RadarBand? =
        if (radarBand != null) RADAR_BAND_BY_NAME[radarBand] else null

    fun resolvedSabreType(): SabreAlertType? =
        sabreType?.let { name -> SabreAlertType.entries.firstOrNull { it.name == name } }

    fun resolvedOrigin(): AutoMuteOrigin =
        AUTO_MUTE_ORIGIN_BY_NAME[origin] ?: AutoMuteOrigin.MANUAL_HEATMAP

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
            createdAtMs = createdAtMs,
            suppressCameraCallout = suppressCameraCallout,
            linkedCameraId = linkedCameraId,
            mrcdConfirmed = mrcdConfirmed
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
                createdAtMs = rule.createdAtMs,
                suppressCameraCallout = rule.suppressCameraCallout,
                linkedCameraId = rule.linkedCameraId,
                mrcdConfirmed = rule.mrcdConfirmed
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
        RADAR_BAND_BY_NAME[radarBand] ?: RadarBand.K
}

/**
 * Driven map breadcrumb segment retained for 7 days in local Room storage.
 * Repeated trips over the same quantized cell corridor thicken visually on the Android Auto map.
 */
@Entity(
    tableName = "route_breadcrumbs",
    indices = [
        Index(value = ["recordedAtMs"]),
        Index(value = ["corridorKey"])
    ]
)
data class RouteBreadcrumbEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val startLat: Double,
    val startLng: Double,
    val endLat: Double,
    val endLng: Double,
    val corridorKey: String,
    val recordedAtMs: Long,
    val tripSessionId: String = ""
)

/**
 * Locally cached speed & red-light camera database hydrated from OpenStreetMap Overpass and
 * live SABRE/Waze camera alerts.
 */
@Entity(
    tableName = "traffic_cameras",
    indices = [
        Index(value = ["cameraType"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class TrafficCameraEntity(
    @PrimaryKey val id: String,
    val cameraType: String,
    val lat: Double,
    val lng: Double,
    val bearingDeg: Double? = null,
    val speedLimitMph: Int? = null,
    val roadName: String = "",
    val source: String = "OSM",
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun toModel(): com.example.state.TrafficCamera {
        val parsedType = com.example.state.TrafficCameraType.entries
            .firstOrNull { it.name == cameraType }
            ?: com.example.state.TrafficCameraType.SPEED_CAMERA
        return com.example.state.TrafficCamera(
            id = id,
            type = parsedType,
            lat = lat,
            lng = lng,
            bearingDeg = bearingDeg,
            speedLimitMph = speedLimitMph,
            roadName = roadName,
            source = source,
            updatedAtMs = updatedAtMs
        )
    }

    companion object {
        fun fromModel(camera: com.example.state.TrafficCamera): TrafficCameraEntity = TrafficCameraEntity(
            id = camera.id,
            cameraType = camera.type.name,
            lat = camera.lat,
            lng = camera.lng,
            bearingDeg = camera.bearingDeg,
            speedLimitMph = camera.speedLimitMph,
            roadName = camera.roadName,
            source = camera.source,
            updatedAtMs = camera.updatedAtMs
        )
    }
}

/**
 * Saved GPS-loss dead zone (e.g. parking garage entrance) that automatically mutes all radar
 * alerts from GPS signal drop until GPS lock recovers.
 */
@Entity(
    tableName = "gps_loss_mute_zones",
    indices = [
        Index(value = ["enabled"])
    ]
)
data class GpsLossMuteZoneEntity(
    @PrimaryKey val id: String,
    val label: String,
    val entryLat: Double,
    val entryLng: Double,
    val radiusMeters: Double = 150.0,
    val hitCount: Int = 1,
    val enabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastTriggeredAtMs: Long? = null
) {
    fun toModel(): com.example.state.GpsLossZone = com.example.state.GpsLossZone(
        id = id,
        label = label,
        entryLat = entryLat,
        entryLng = entryLng,
        radiusMeters = radiusMeters,
        hitCount = hitCount,
        enabled = enabled,
        createdAtMs = createdAtMs,
        lastTriggeredAtMs = lastTriggeredAtMs
    )

    companion object {
        fun fromModel(zone: com.example.state.GpsLossZone): GpsLossMuteZoneEntity = GpsLossMuteZoneEntity(
            id = zone.id,
            label = zone.label,
            entryLat = zone.entryLat,
            entryLng = zone.entryLng,
            radiusMeters = zone.radiusMeters,
            hitCount = zone.hitCount,
            enabled = zone.enabled,
            createdAtMs = zone.createdAtMs,
            lastTriggeredAtMs = zone.lastTriggeredAtMs
        )
    }
}

/**
 * Persisted standing, rolling, and drag-distance performance run records for all-time bests
 * and trip telemetry history.
 */
@Entity(
    tableName = "performance_runs",
    indices = [
        Index(value = ["metricType", "value"]),
        Index(value = ["recordedAtMs"]),
        Index(value = ["vehicleId", "metricType", "value"])
    ]
)
data class PerformanceRunEntity(
    @PrimaryKey val id: String,
    val metricType: String,
    val value: Double,
    val startSpeedMph: Double,
    val endSpeedMph: Double,
    val peakSpeedMph: Double,
    val recordedAtMs: Long = System.currentTimeMillis(),
    val tripSessionId: String = "",
    val vehicleId: String = com.example.state.PerformanceRunRecord.UNASSIGNED_VEHICLE_ID,
    val vehicleName: String = com.example.state.PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME
) {
    fun toModel(): com.example.state.PerformanceRunRecord? {
        val type = com.example.state.PerformanceMetricType.fromPersistedName(metricType) ?: return null
        val (resolvedId, resolvedName) = com.example.state.PerformanceRunRecord.resolveTag(
            vehicleId = vehicleId,
            vehicleName = vehicleName
        )
        val isAccelBrake = type.category == com.example.state.PerformanceBenchmarkCategory.ACCEL_BRAKE
        val accelSplit = if (isAccelBrake && startSpeedMph > 0.0) startSpeedMph else null
        val decelSplit = if (isAccelBrake && endSpeedMph > 0.0) endSpeedMph else null
        return com.example.state.PerformanceRunRecord(
            id = id,
            metricType = type,
            value = value,
            startSpeedMph = if (isAccelBrake) 0.0 else startSpeedMph,
            endSpeedMph = if (isAccelBrake) 0.0 else endSpeedMph,
            peakSpeedMph = peakSpeedMph,
            recordedAtMs = recordedAtMs,
            tripSessionId = tripSessionId,
            vehicleId = resolvedId,
            vehicleName = resolvedName,
            accelSplitSeconds = accelSplit,
            decelSplitSeconds = decelSplit
        )
    }

    companion object {
        fun fromModel(record: com.example.state.PerformanceRunRecord): PerformanceRunEntity {
            val (resolvedId, resolvedName) = com.example.state.PerformanceRunRecord.resolveTag(
                vehicleId = record.vehicleId,
                vehicleName = record.vehicleName
            )
            val isAccelBrake = record.metricType.category == com.example.state.PerformanceBenchmarkCategory.ACCEL_BRAKE
            val persistedStart = if (isAccelBrake) {
                record.resolvedAccelSplitSeconds ?: record.startSpeedMph
            } else {
                record.startSpeedMph
            }
            val persistedEnd = if (isAccelBrake) {
                record.resolvedDecelSplitSeconds ?: record.endSpeedMph
            } else {
                record.endSpeedMph
            }
            return PerformanceRunEntity(
                id = record.id,
                metricType = record.metricType.name,
                value = record.value,
                startSpeedMph = persistedStart,
                endSpeedMph = persistedEnd,
                peakSpeedMph = record.peakSpeedMph,
                recordedAtMs = record.recordedAtMs,
                tripSessionId = record.tripSessionId,
                vehicleId = resolvedId,
                vehicleName = resolvedName
            )
        }
    }
}

/**
 * Personally learned stop sign or traffic light intersection stored locally in Room.
 * Never synced to cloud; supports CANDIDATE -> CONFIRMED progression and user DISMISSED overrides.
 */
@Entity(
    tableName = "learned_road_controls",
    indices = [
        Index(value = ["status"]),
        Index(value = ["controlType", "status"]),
        Index(value = ["latitude", "longitude"])
    ]
)
data class LearnedRoadControlEntity(
    @PrimaryKey val id: String,
    val controlType: String, // "STOP_SIGN" | "TRAFFIC_LIGHT"
    val latitude: Double,
    val longitude: Double,
    val headingDeg: Double? = null,
    val roadName: String? = null,
    val stopCount: Int = 1,
    val passThroughCount: Int = 0,
    val avgStopDurationMs: Long = 0L,
    val distinctTripIdsCsv: String = "",
    val status: String = STATUS_CANDIDATE, // "CANDIDATE" | "CONFIRMED" | "DISMISSED"
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastSeenAtMs: Long = System.currentTimeMillis(),
    val userLocked: Boolean = false,
    val userDeleted: Boolean = false
) {
    fun distinctTripIds(): Set<String> =
        distinctTripIdsCsv.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun distinctTripCount(): Int = distinctTripIds().size

    companion object {
        const val TYPE_STOP_SIGN = "STOP_SIGN"
        const val TYPE_TRAFFIC_LIGHT = "TRAFFIC_LIGHT"

        const val STATUS_CANDIDATE = "CANDIDATE"
        const val STATUS_CONFIRMED = "CONFIRMED"
        const val STATUS_DISMISSED = "DISMISSED"

        fun encodeTripIds(tripIds: Collection<String>): String =
            tripIds.map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .takeLast(24)
                .joinToString(",")
    }
}

/**
 * User-imported speed, red-light, or combined enforcement camera stored locally in Room
 * from GeoJSON, JSON, or CSV files selected via Storage Access Framework.
 */
@Entity(
    tableName = "imported_traffic_cameras",
    indices = [
        Index(value = ["cameraType"]),
        Index(value = ["latitude", "longitude"]),
        Index(value = ["importedAtMs"])
    ]
)
data class ImportedTrafficCameraEntity(
    @PrimaryKey val id: String,
    val cameraType: String, // "SPEED" | "RED_LIGHT" | "COMBINED"
    val latitude: Double,
    val longitude: Double,
    val headingDeg: Double? = null,
    val speedLimitMph: Int? = null,
    val roadName: String? = null,
    val sourceLabel: String = "Imported",
    val importedAtMs: Long = System.currentTimeMillis()
) {
    fun toTrafficCamera(): com.example.state.TrafficCamera {
        val mappedType = when (cameraType.trim().uppercase(java.util.Locale.US)) {
            TYPE_RED_LIGHT, "RED_LIGHT_CAMERA" -> com.example.state.TrafficCameraType.RED_LIGHT_CAMERA
            TYPE_COMBINED -> com.example.state.TrafficCameraType.COMBINED
            else -> com.example.state.TrafficCameraType.SPEED_CAMERA
        }
        return com.example.state.TrafficCamera(
            id = id,
            type = mappedType,
            lat = latitude,
            lng = longitude,
            bearingDeg = headingDeg,
            speedLimitMph = speedLimitMph,
            roadName = roadName.orEmpty(),
            source = sourceLabel.ifBlank { "Imported" },
            updatedAtMs = importedAtMs
        )
    }

    companion object {
        const val TYPE_SPEED = "SPEED"
        const val TYPE_RED_LIGHT = "RED_LIGHT"
        const val TYPE_COMBINED = "COMBINED"
    }
}


