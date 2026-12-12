package com.example.heatmap

import com.example.db.AlertDatabaseRepository
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.RejectedSuggestionEntity
import com.example.sabre.AheadFilter
import com.example.state.AlertEncounter
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.uniden.RadarSignalIntelligence
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

data class BackupAlertHistoryDto(
    val id: String,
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
    val radarBand: String? = null,
    val frequencyGhz: Double? = null,
    val initialBars: Int = 1,
    val peakBars: Int = 1,
    val maxBars: Int = 8,
    val peakStrengthTen: Int = 2,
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
    val sabreType: String? = null,
    val sabreDescription: String = "",
    val sabreHitCount: Int = 1,
    val sabreConfidenceThumbs: Int = 1,
    val linkedCameraId: String? = null,
    val mrcdConfirmed: Boolean = false
) {
    fun toEntity(): AlertHistoryEntity = AlertHistoryEntity(
        id = id,
        source = source,
        lat = lat,
        lng = lng,
        endLat = endLat,
        endLng = endLng,
        bearingDeg = bearingDeg,
        roadName = roadName,
        occurredAtMs = occurredAtMs,
        startedAtMs = startedAtMs,
        endedAtMs = endedAtMs,
        radarBand = radarBand,
        frequencyGhz = frequencyGhz,
        initialBars = initialBars,
        peakBars = peakBars,
        maxBars = maxBars.coerceAtLeast(1),
        peakStrengthTen = peakStrengthTen.coerceIn(1, 10),
        excludedWeakSignal = excludedWeakSignal,
        isBsmFlagged = isBsmFlagged,
        travelDistanceMeters = travelDistanceMeters,
        tripSessionId = tripSessionId,
        telemetryTickCount = telemetryTickCount.coerceAtLeast(1),
        isInstantOn = isInstantOn,
        direction = direction,
        endDirection = endDirection,
        durationMs = durationMs,
        speedMph = speedMph,
        speedLimitMph = speedLimitMph,
        sabreCorroborated = sabreCorroborated,
        tagsCsv = tagsCsv,
        aiConfidence = aiConfidence,
        aiExplanation = aiExplanation,
        aiTagged = aiTagged,
        sabreType = sabreType,
        sabreDescription = sabreDescription,
        sabreHitCount = sabreHitCount.coerceAtLeast(1),
        sabreConfidenceThumbs = sabreConfidenceThumbs.coerceAtLeast(1),
        linkedCameraId = linkedCameraId,
        mrcdConfirmed = mrcdConfirmed
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("source", source)
        put("lat", lat)
        put("lng", lng)
        endLat?.let { put("endLat", it) }
        endLng?.let { put("endLng", it) }
        bearingDeg?.let { put("bearingDeg", it) }
        put("roadName", roadName)
        put("occurredAtMs", occurredAtMs)
        put("startedAtMs", startedAtMs)
        put("endedAtMs", endedAtMs)
        radarBand?.let { put("radarBand", it) }
        frequencyGhz?.let { put("frequencyGhz", it) }
        put("initialBars", initialBars)
        put("peakBars", peakBars)
        put("maxBars", maxBars)
        put("peakStrengthTen", peakStrengthTen)
        put("excludedWeakSignal", excludedWeakSignal)
        put("isBsmFlagged", isBsmFlagged)
        put("travelDistanceMeters", travelDistanceMeters)
        put("tripSessionId", tripSessionId)
        put("telemetryTickCount", telemetryTickCount)
        put("isInstantOn", isInstantOn)
        direction?.let { put("direction", it) }
        endDirection?.let { put("endDirection", it) }
        put("durationMs", durationMs)
        put("speedMph", speedMph)
        speedLimitMph?.let { put("speedLimitMph", it) }
        put("sabreCorroborated", sabreCorroborated)
        put("tagsCsv", tagsCsv)
        aiConfidence?.let { put("aiConfidence", it) }
        aiExplanation?.let { put("aiExplanation", it) }
        put("aiTagged", aiTagged)
        sabreType?.let { put("sabreType", it) }
        put("sabreDescription", sabreDescription)
        put("sabreHitCount", sabreHitCount)
        put("sabreConfidenceThumbs", sabreConfidenceThumbs)
        linkedCameraId?.let { put("linkedCameraId", it) }
        put("mrcdConfirmed", mrcdConfirmed)
    }

    companion object {
        fun fromEntity(e: AlertHistoryEntity): BackupAlertHistoryDto = BackupAlertHistoryDto(
            id = e.id,
            source = e.source,
            lat = e.lat,
            lng = e.lng,
            endLat = e.endLat,
            endLng = e.endLng,
            bearingDeg = e.bearingDeg,
            roadName = e.roadName,
            occurredAtMs = e.occurredAtMs,
            startedAtMs = e.startedAtMs,
            endedAtMs = e.endedAtMs,
            radarBand = e.radarBand,
            frequencyGhz = e.frequencyGhz,
            initialBars = e.initialBars,
            peakBars = e.peakBars,
            maxBars = e.maxBars,
            peakStrengthTen = e.peakStrengthTen,
            excludedWeakSignal = e.excludedWeakSignal,
            isBsmFlagged = e.isBsmFlagged,
            travelDistanceMeters = e.travelDistanceMeters,
            tripSessionId = e.tripSessionId,
            telemetryTickCount = e.telemetryTickCount,
            isInstantOn = e.isInstantOn,
            direction = e.direction,
            endDirection = e.endDirection,
            durationMs = e.durationMs,
            speedMph = e.speedMph,
            speedLimitMph = e.speedLimitMph,
            sabreCorroborated = e.sabreCorroborated,
            tagsCsv = e.tagsCsv,
            aiConfidence = e.aiConfidence,
            aiExplanation = e.aiExplanation,
            aiTagged = e.aiTagged,
            sabreType = e.sabreType,
            sabreDescription = e.sabreDescription,
            sabreHitCount = e.sabreHitCount,
            sabreConfidenceThumbs = e.sabreConfidenceThumbs,
            linkedCameraId = e.linkedCameraId,
            mrcdConfirmed = e.mrcdConfirmed
        )

        fun fromJson(obj: JSONObject): BackupAlertHistoryDto {
            val peakBars = obj.optInt("peakBars", 1)
            val maxBars = obj.optInt("maxBars", 8).coerceAtLeast(1)
            val defaultPeakTen = AlertEncounter.computePeakStrengthTen(peakBars, maxBars)
            return BackupAlertHistoryDto(
                id = obj.optString("id", ""),
                source = obj.optString("source", AlertSource.RADAR.name),
                lat = obj.optDouble("lat", Double.NaN),
                lng = obj.optDouble("lng", Double.NaN),
                endLat = obj.optNullableDouble("endLat"),
                endLng = obj.optNullableDouble("endLng"),
                bearingDeg = obj.optNullableDouble("bearingDeg"),
                roadName = obj.optString("roadName", ""),
                occurredAtMs = obj.optLong("occurredAtMs", 0L),
                startedAtMs = obj.optLong("startedAtMs", obj.optLong("occurredAtMs", 0L)),
                endedAtMs = obj.optLong("endedAtMs", obj.optLong("occurredAtMs", 0L)),
                radarBand = obj.optNullableString("radarBand"),
                frequencyGhz = obj.optNullableDouble("frequencyGhz"),
                initialBars = obj.optInt("initialBars", 1),
                peakBars = peakBars,
                maxBars = maxBars,
                peakStrengthTen = if (obj.has("peakStrengthTen") && !obj.isNull("peakStrengthTen")) {
                    obj.optInt("peakStrengthTen", defaultPeakTen)
                } else {
                    defaultPeakTen
                },
                excludedWeakSignal = obj.optBoolean("excludedWeakSignal", false),
                isBsmFlagged = obj.optBoolean("isBsmFlagged", false),
                travelDistanceMeters = obj.optDouble("travelDistanceMeters", 0.0).takeIf { it.isFinite() } ?: 0.0,
                tripSessionId = obj.optString("tripSessionId", ""),
                telemetryTickCount = obj.optInt("telemetryTickCount", 1).coerceAtLeast(1),
                isInstantOn = obj.optBoolean("isInstantOn", false),
                direction = obj.optNullableString("direction"),
                endDirection = obj.optNullableString("endDirection"),
                durationMs = obj.optLong("durationMs", 0L),
                speedMph = obj.optDouble("speedMph", 0.0).takeIf { it.isFinite() } ?: 0.0,
                speedLimitMph = obj.optNullableInt("speedLimitMph"),
                sabreCorroborated = obj.optBoolean("sabreCorroborated", false),
                tagsCsv = obj.optString("tagsCsv", ""),
                aiConfidence = obj.optNullableDouble("aiConfidence"),
                aiExplanation = obj.optNullableString("aiExplanation"),
                aiTagged = obj.optBoolean("aiTagged", false),
                sabreType = obj.optNullableString("sabreType"),
                sabreDescription = obj.optString("sabreDescription", ""),
                sabreHitCount = obj.optInt("sabreHitCount", 1).coerceAtLeast(1),
                sabreConfidenceThumbs = obj.optInt("sabreConfidenceThumbs", 1).coerceAtLeast(1),
                linkedCameraId = obj.optNullableString("linkedCameraId"),
                mrcdConfirmed = obj.optBoolean("mrcdConfirmed", false)
            )
        }
    }
}

data class BackupMuteZoneDto(
    val id: String,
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
    val createdAtMs: Long = 0L,
    val suppressCameraCallout: Boolean = true,
    val linkedCameraId: String? = null,
    val mrcdConfirmed: Boolean = false
) {
    fun toEntity(): AutoMuteZoneEntity = AutoMuteZoneEntity(
        id = id,
        source = source,
        lat = lat,
        lng = lng,
        radiusMeters = radiusMeters.coerceIn(60.0, 800.0),
        radarBand = radarBand,
        frequencyGhz = frequencyGhz,
        frequencyToleranceGhz = frequencyToleranceGhz.coerceAtLeast(0.005),
        bearingDeg = bearingDeg,
        headingToleranceDeg = headingToleranceDeg.coerceIn(15.0, 120.0),
        matchHeading = matchHeading,
        lastMatchedAtMs = lastMatchedAtMs,
        sabreType = sabreType,
        roadName = roadName,
        origin = origin,
        hitCount = hitCount.coerceAtLeast(1),
        enabled = enabled,
        createdAtMs = createdAtMs,
        suppressCameraCallout = suppressCameraCallout,
        linkedCameraId = linkedCameraId,
        mrcdConfirmed = mrcdConfirmed
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("source", source)
        put("lat", lat)
        put("lng", lng)
        put("radiusMeters", radiusMeters)
        radarBand?.let { put("radarBand", it) }
        frequencyGhz?.let { put("frequencyGhz", it) }
        put("frequencyToleranceGhz", frequencyToleranceGhz)
        bearingDeg?.let { put("bearingDeg", it) }
        put("headingToleranceDeg", headingToleranceDeg)
        put("matchHeading", matchHeading)
        lastMatchedAtMs?.let { put("lastMatchedAtMs", it) }
        sabreType?.let { put("sabreType", it) }
        put("roadName", roadName)
        put("origin", origin)
        put("hitCount", hitCount)
        put("enabled", enabled)
        put("createdAtMs", createdAtMs)
        put("suppressCameraCallout", suppressCameraCallout)
        linkedCameraId?.let { put("linkedCameraId", it) }
        put("mrcdConfirmed", mrcdConfirmed)
    }

    companion object {
        fun fromEntity(z: AutoMuteZoneEntity): BackupMuteZoneDto = BackupMuteZoneDto(
            id = z.id,
            source = z.source,
            lat = z.lat,
            lng = z.lng,
            radiusMeters = z.radiusMeters,
            radarBand = z.radarBand,
            frequencyGhz = z.frequencyGhz,
            frequencyToleranceGhz = z.frequencyToleranceGhz,
            bearingDeg = z.bearingDeg,
            headingToleranceDeg = z.headingToleranceDeg,
            matchHeading = z.matchHeading,
            lastMatchedAtMs = z.lastMatchedAtMs,
            sabreType = z.sabreType,
            roadName = z.roadName,
            origin = z.origin,
            hitCount = z.hitCount,
            enabled = z.enabled,
            createdAtMs = z.createdAtMs,
            suppressCameraCallout = z.suppressCameraCallout,
            linkedCameraId = z.linkedCameraId,
            mrcdConfirmed = z.mrcdConfirmed
        )

        fun fromJson(obj: JSONObject): BackupMuteZoneDto = BackupMuteZoneDto(
            id = obj.optString("id", ""),
            source = obj.optString("source", AlertSource.RADAR.name),
            lat = obj.optDouble("lat", Double.NaN),
            lng = obj.optDouble("lng", Double.NaN),
            radiusMeters = obj.optDouble("radiusMeters", 180.0).takeIf { it.isFinite() } ?: 180.0,
            radarBand = obj.optNullableString("radarBand"),
            frequencyGhz = obj.optNullableDouble("frequencyGhz"),
            frequencyToleranceGhz = obj.optDouble("frequencyToleranceGhz", 0.010).takeIf { it.isFinite() } ?: 0.010,
            bearingDeg = obj.optNullableDouble("bearingDeg"),
            headingToleranceDeg = obj.optDouble("headingToleranceDeg", 45.0).takeIf { it.isFinite() } ?: 45.0,
            matchHeading = obj.optBoolean("matchHeading", false),
            lastMatchedAtMs = obj.optNullableLong("lastMatchedAtMs"),
            sabreType = obj.optNullableString("sabreType"),
            roadName = obj.optString("roadName", ""),
            origin = obj.optString("origin", AutoMuteOrigin.MANUAL_HEATMAP.name),
            hitCount = obj.optInt("hitCount", 1).coerceAtLeast(1),
            enabled = obj.optBoolean("enabled", true),
            createdAtMs = obj.optLong("createdAtMs", 0L),
            suppressCameraCallout = obj.optBoolean("suppressCameraCallout", true),
            linkedCameraId = obj.optNullableString("linkedCameraId"),
            mrcdConfirmed = obj.optBoolean("mrcdConfirmed", false)
        )
    }
}

data class BackupRejectedSuggestionDto(
    val fingerprintKey: String,
    val lat: Double,
    val lng: Double,
    val radarBand: String,
    val frequencyGhz: Double? = null,
    val roadName: String = "",
    val rejectedAtMs: Long = 0L
) {
    fun toEntity(): RejectedSuggestionEntity = RejectedSuggestionEntity(
        fingerprintKey = fingerprintKey,
        lat = lat,
        lng = lng,
        radarBand = radarBand,
        frequencyGhz = frequencyGhz,
        roadName = roadName,
        rejectedAtMs = rejectedAtMs
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("fingerprintKey", fingerprintKey)
        put("lat", lat)
        put("lng", lng)
        put("radarBand", radarBand)
        frequencyGhz?.let { put("frequencyGhz", it) }
        put("roadName", roadName)
        put("rejectedAtMs", rejectedAtMs)
    }

    companion object {
        fun fromEntity(r: RejectedSuggestionEntity): BackupRejectedSuggestionDto = BackupRejectedSuggestionDto(
            fingerprintKey = r.fingerprintKey,
            lat = r.lat,
            lng = r.lng,
            radarBand = r.radarBand,
            frequencyGhz = r.frequencyGhz,
            roadName = r.roadName,
            rejectedAtMs = r.rejectedAtMs
        )

        fun fromJson(obj: JSONObject): BackupRejectedSuggestionDto = BackupRejectedSuggestionDto(
            fingerprintKey = obj.optString("fingerprintKey", ""),
            lat = obj.optDouble("lat", Double.NaN),
            lng = obj.optDouble("lng", Double.NaN),
            radarBand = obj.optString("radarBand", RadarBand.K.name),
            frequencyGhz = obj.optNullableDouble("frequencyGhz"),
            roadName = obj.optString("roadName", ""),
            rejectedAtMs = obj.optLong("rejectedAtMs", 0L)
        )
    }
}

data class HeatmapBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val alerts: List<BackupAlertHistoryDto> = emptyList(),
    val autoMuteZones: List<BackupMuteZoneDto> = emptyList(),
    val rejectedSuggestions: List<BackupRejectedSuggestionDto> = emptyList()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

data class MergeBackupPlan(
    val newAlerts: List<AlertHistoryEntity>,
    val newZones: List<AutoMuteZoneEntity>,
    val newRejected: List<RejectedSuggestionEntity>,
    val skippedAlerts: Int,
    val skippedZones: Int,
    val skippedRejected: Int
) {
    val totalImported: Int get() = newAlerts.size + newZones.size + newRejected.size
    val totalSkipped: Int get() = skippedAlerts + skippedZones + skippedRejected

    fun summaryMessage(): String {
        return "Merged ${newAlerts.size} alerts, ${newZones.size} mute zones" +
            if (totalSkipped > 0) " ($totalSkipped duplicates skipped)" else ""
    }
}

/**
 * Versioned JSON serializer and merge-and-deduplicate importer for RadarHUD
 * heatmap encounters, SABRE history, geofenced mute zones, and rejected suggestions.
 */
object HeatmapBackupCodec {

    private const val ALERT_DEDUPE_DISTANCE_METERS = 15.0
    private const val ALERT_DEDUPE_TIME_WINDOW_MS = 5_000L
    private const val ZONE_DEDUPE_DISTANCE_METERS = 60.0

    fun encodeBackup(
        alerts: List<AlertHistoryEntity>,
        zones: List<AutoMuteZoneEntity>,
        rejected: List<RejectedSuggestionEntity>,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val root = JSONObject()
        root.put("schemaVersion", HeatmapBackupPayload.CURRENT_SCHEMA_VERSION)
        root.put("exportedAtMs", exportedAtMs)

        val alertsArr = JSONArray()
        alerts.forEach { alertsArr.put(BackupAlertHistoryDto.fromEntity(it).toJson()) }
        root.put("alerts", alertsArr)

        val zonesArr = JSONArray()
        zones.forEach { zonesArr.put(BackupMuteZoneDto.fromEntity(it).toJson()) }
        root.put("autoMuteZones", zonesArr)

        val rejectedArr = JSONArray()
        rejected.forEach { rejectedArr.put(BackupRejectedSuggestionDto.fromEntity(it).toJson()) }
        root.put("rejectedSuggestions", rejectedArr)

        return root.toString(2)
    }

    fun decodeBackup(rawJson: String): Result<HeatmapBackupPayload> {
        return runCatching {
            require(rawJson.isNotBlank()) { "Backup file is empty" }
            val root = JSONObject(rawJson)
            val schemaVersion = root.optInt("schemaVersion", HeatmapBackupPayload.CURRENT_SCHEMA_VERSION)
            require(schemaVersion >= 1) { "Unsupported backup schema version: $schemaVersion" }
            val exportedAtMs = root.optLong("exportedAtMs", 0L)

            val alertsArr = root.optJSONArray("alerts")
            val alerts = buildList {
                if (alertsArr != null) {
                    for (i in 0 until alertsArr.length()) {
                        alertsArr.optJSONObject(i)?.let { add(BackupAlertHistoryDto.fromJson(it)) }
                    }
                }
            }

            val zonesArr = root.optJSONArray("autoMuteZones")
            val zones = buildList {
                if (zonesArr != null) {
                    for (i in 0 until zonesArr.length()) {
                        zonesArr.optJSONObject(i)?.let { add(BackupMuteZoneDto.fromJson(it)) }
                    }
                }
            }

            val rejectedArr = root.optJSONArray("rejectedSuggestions")
            val rejected = buildList {
                if (rejectedArr != null) {
                    for (i in 0 until rejectedArr.length()) {
                        rejectedArr.optJSONObject(i)?.let { add(BackupRejectedSuggestionDto.fromJson(it)) }
                    }
                }
            }

            HeatmapBackupPayload(
                schemaVersion = schemaVersion,
                exportedAtMs = exportedAtMs,
                alerts = alerts,
                autoMuteZones = zones,
                rejectedSuggestions = rejected
            )
        }
    }

    /**
     * Merges incoming backup payload with existing local Room records, deduplicating by
     * primary key and spatial/RF proximity while enforcing safety invariants (never imports
     * Ka/Laser/POP mute zones or BSM-flagged alerts).
     */
    fun planMergeAndDeduplicate(
        existingAlerts: List<AlertHistoryEntity>,
        existingZones: List<AutoMuteZoneEntity>,
        existingRejected: List<RejectedSuggestionEntity>,
        payload: HeatmapBackupPayload
    ): MergeBackupPlan {
        val seenAlertIds = existingAlerts.mapTo(HashSet(existingAlerts.size)) { it.id }
        val combinedAlerts = ArrayList<AlertHistoryEntity>(existingAlerts)
        val newAlerts = ArrayList<AlertHistoryEntity>()
        var skippedAlerts = 0

        for (dto in payload.alerts) {
            if (dto.id.isBlank() || !AlertDatabaseRepository.isValidCoordinate(dto.lat, dto.lng)) {
                skippedAlerts++
                continue
            }
            if (dto.isBsmFlagged) {
                skippedAlerts++
                continue
            }
            if (!seenAlertIds.add(dto.id)) {
                skippedAlerts++
                continue
            }
            val entity = dto.toEntity().let { row ->
                if (row.peakStrengthTen !in 1..10) {
                    row.copy(peakStrengthTen = AlertEncounter.computePeakStrengthTen(row.peakBars, row.maxBars))
                } else {
                    row
                }
            }
            val isNearDuplicate = combinedAlerts.any { existing ->
                existing.source == entity.source &&
                    existing.radarBand == entity.radarBand &&
                    existing.sabreType == entity.sabreType &&
                    abs(existing.occurredAtMs - entity.occurredAtMs) <= ALERT_DEDUPE_TIME_WINDOW_MS &&
                    AheadFilter.haversineMeters(
                        LatLngPoint(existing.lat, existing.lng),
                        LatLngPoint(entity.lat, entity.lng)
                    ) <= ALERT_DEDUPE_DISTANCE_METERS
            }
            if (isNearDuplicate) {
                skippedAlerts++
                continue
            }
            newAlerts.add(entity)
            combinedAlerts.add(entity)
        }

        val seenZoneIds = existingZones.mapTo(HashSet(existingZones.size)) { it.id }
        val combinedZones = ArrayList<AutoMuteZoneEntity>(existingZones)
        val newZones = ArrayList<AutoMuteZoneEntity>()
        var skippedZones = 0

        for (dto in payload.autoMuteZones) {
            if (dto.id.isBlank() || !AlertDatabaseRepository.isValidCoordinate(dto.lat, dto.lng)) {
                skippedZones++
                continue
            }
            if (dto.source == AlertSource.RADAR.name) {
                val band = dto.radarBand?.let { name -> RadarBand.entries.firstOrNull { it.name == name } }
                if (band == null || !AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(band)) {
                    skippedZones++
                    continue
                }
            }
            if (!seenZoneIds.add(dto.id)) {
                skippedZones++
                continue
            }
            val entity = dto.toEntity()
            val isSpatialDuplicate = combinedZones.any { existing ->
                existing.source == entity.source &&
                    existing.radarBand == entity.radarBand &&
                    existing.sabreType == entity.sabreType &&
                    existing.matchHeading == entity.matchHeading &&
                    AheadFilter.haversineMeters(
                        LatLngPoint(existing.lat, existing.lng),
                        LatLngPoint(entity.lat, entity.lng)
                    ) <= ZONE_DEDUPE_DISTANCE_METERS &&
                    (existing.frequencyGhz == null || entity.frequencyGhz == null ||
                        RadarSignalIntelligence.frequenciesMatch(existing.frequencyGhz, entity.frequencyGhz, 0.015))
            }
            if (isSpatialDuplicate) {
                skippedZones++
                continue
            }
            newZones.add(entity)
            combinedZones.add(entity)
        }

        val seenRejectedKeys = existingRejected.mapTo(HashSet(existingRejected.size)) { it.fingerprintKey }
        val newRejected = ArrayList<RejectedSuggestionEntity>()
        var skippedRejected = 0

        for (dto in payload.rejectedSuggestions) {
            if (dto.fingerprintKey.isBlank() || !seenRejectedKeys.add(dto.fingerprintKey)) {
                skippedRejected++
                continue
            }
            newRejected.add(dto.toEntity())
        }

        return MergeBackupPlan(
            newAlerts = newAlerts,
            newZones = newZones,
            newRejected = newRejected,
            skippedAlerts = skippedAlerts,
            skippedZones = skippedZones,
            skippedRejected = skippedRejected
        )
    }
}

private fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key).takeIf { it.isNotEmpty() }
}

private fun JSONObject.optNullableDouble(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val v = optDouble(key, Double.NaN)
    return v.takeIf { it.isFinite() }
}

private fun JSONObject.optNullableInt(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return optInt(key)
}

private fun JSONObject.optNullableLong(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return optLong(key)
}
