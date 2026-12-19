package com.example.heatmap

import com.example.db.AlertDatabaseRepository
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.GpsLossMuteZoneEntity
import com.example.db.ImportedTrafficCameraEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.RejectedSuggestionEntity
import com.example.db.TrafficCameraEntity
import com.example.sabre.AheadFilter
import com.example.service.RoadControlLearningEngine
import com.example.state.AlertEncounter
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.TrafficCameraType
import com.example.uniden.RadarSignalIntelligence
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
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

data class BackupGpsLossMuteZoneDto(
    val id: String,
    val label: String = "",
    val entryLat: Double,
    val entryLng: Double,
    val radiusMeters: Double = 150.0,
    val hitCount: Int = 1,
    val enabled: Boolean = true,
    val createdAtMs: Long = 0L,
    val lastTriggeredAtMs: Long? = null
) {
    fun toEntity(): GpsLossMuteZoneEntity = GpsLossMuteZoneEntity(
        id = id,
        label = label,
        entryLat = entryLat,
        entryLng = entryLng,
        radiusMeters = (if (radiusMeters.isFinite()) radiusMeters else 150.0).coerceIn(30.0, 1_000.0),
        hitCount = hitCount.coerceAtLeast(1),
        enabled = enabled,
        createdAtMs = createdAtMs.coerceAtLeast(0L),
        lastTriggeredAtMs = lastTriggeredAtMs
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("entryLat", entryLat)
        put("entryLng", entryLng)
        put("radiusMeters", radiusMeters)
        put("hitCount", hitCount)
        put("enabled", enabled)
        put("createdAtMs", createdAtMs)
        lastTriggeredAtMs?.let { put("lastTriggeredAtMs", it) }
    }

    companion object {
        fun fromEntity(z: GpsLossMuteZoneEntity): BackupGpsLossMuteZoneDto = BackupGpsLossMuteZoneDto(
            id = z.id,
            label = z.label,
            entryLat = z.entryLat,
            entryLng = z.entryLng,
            radiusMeters = z.radiusMeters,
            hitCount = z.hitCount,
            enabled = z.enabled,
            createdAtMs = z.createdAtMs,
            lastTriggeredAtMs = z.lastTriggeredAtMs
        )

        fun fromJson(obj: JSONObject): BackupGpsLossMuteZoneDto {
            val lat = obj.optNullableDouble("entryLat") ?: obj.optDouble("lat", Double.NaN)
            val lng = obj.optNullableDouble("entryLng") ?: obj.optDouble("lng", Double.NaN)
            return BackupGpsLossMuteZoneDto(
                id = obj.optString("id", ""),
                label = obj.optString("label", ""),
                entryLat = lat,
                entryLng = lng,
                radiusMeters = obj.optDouble("radiusMeters", 150.0).takeIf { it.isFinite() } ?: 150.0,
                hitCount = obj.optInt("hitCount", 1).coerceAtLeast(1),
                enabled = obj.optBoolean("enabled", true),
                createdAtMs = obj.optLong("createdAtMs", 0L),
                lastTriggeredAtMs = obj.optNullableLong("lastTriggeredAtMs")
            )
        }
    }
}

data class BackupLearnedRoadControlDto(
    val id: String,
    val controlType: String,
    val latitude: Double,
    val longitude: Double,
    val headingDeg: Double? = null,
    val roadName: String? = null,
    val stopCount: Int = 1,
    val passThroughCount: Int = 0,
    val avgStopDurationMs: Long = 0L,
    val distinctTripIdsCsv: String = "",
    val status: String = LearnedRoadControlEntity.STATUS_CANDIDATE,
    val createdAtMs: Long = 0L,
    val lastSeenAtMs: Long = 0L,
    val userLocked: Boolean = false,
    val userDeleted: Boolean = false,
    val source: String = if (userLocked) SOURCE_USER_LOCKED else SOURCE_LEARNED
) {
    fun normalizedControlTypeOrNull(): String? = when (controlType.trim().uppercase(Locale.US)) {
        LearnedRoadControlEntity.TYPE_STOP_SIGN -> LearnedRoadControlEntity.TYPE_STOP_SIGN
        LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT -> LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT
        else -> null
    }

    fun toEntity(): LearnedRoadControlEntity {
        val resolvedType = normalizedControlTypeOrNull() ?: LearnedRoadControlEntity.TYPE_STOP_SIGN
        val rawStatus = status.trim().uppercase(Locale.US)
        val resolvedStatus = when {
            userDeleted -> LearnedRoadControlEntity.STATUS_DISMISSED
            userLocked -> LearnedRoadControlEntity.STATUS_CONFIRMED
            rawStatus == LearnedRoadControlEntity.STATUS_CONFIRMED -> LearnedRoadControlEntity.STATUS_CONFIRMED
            rawStatus == LearnedRoadControlEntity.STATUS_DISMISSED -> LearnedRoadControlEntity.STATUS_DISMISSED
            else -> LearnedRoadControlEntity.STATUS_CANDIDATE
        }
        val cleanTripIds = if (distinctTripIdsCsv.isBlank()) {
            ""
        } else {
            LearnedRoadControlEntity.encodeTripIds(distinctTripIdsCsv.split(','))
        }
        return LearnedRoadControlEntity(
            id = id,
            controlType = resolvedType,
            latitude = latitude,
            longitude = longitude,
            headingDeg = headingDeg?.takeIf { it.isFinite() },
            roadName = roadName?.takeIf { it.isNotBlank() },
            stopCount = stopCount.coerceAtLeast(0),
            passThroughCount = passThroughCount.coerceAtLeast(0),
            avgStopDurationMs = avgStopDurationMs.coerceAtLeast(0L),
            distinctTripIdsCsv = cleanTripIds,
            status = resolvedStatus,
            createdAtMs = createdAtMs.coerceAtLeast(0L),
            lastSeenAtMs = lastSeenAtMs.coerceAtLeast(0L),
            userLocked = userLocked,
            userDeleted = userDeleted
        )
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("controlType", controlType)
        put("latitude", latitude)
        put("longitude", longitude)
        headingDeg?.takeIf { it.isFinite() }?.let { put("headingDeg", it) }
        roadName?.takeIf { it.isNotBlank() }?.let { put("roadName", it) }
        put("stopCount", stopCount)
        put("passThroughCount", passThroughCount)
        put("avgStopDurationMs", avgStopDurationMs)
        put("distinctTripIdsCsv", distinctTripIdsCsv)
        put("status", status)
        put("createdAtMs", createdAtMs)
        put("lastSeenAtMs", lastSeenAtMs)
        put("userLocked", userLocked)
        put("userDeleted", userDeleted)
        put("source", source)
    }

    companion object {
        const val SOURCE_USER_LOCKED = "USER_LOCKED"
        const val SOURCE_LEARNED = "LEARNED"

        fun fromEntity(e: LearnedRoadControlEntity): BackupLearnedRoadControlDto = BackupLearnedRoadControlDto(
            id = e.id,
            controlType = e.controlType,
            latitude = e.latitude,
            longitude = e.longitude,
            headingDeg = e.headingDeg,
            roadName = e.roadName,
            stopCount = e.stopCount,
            passThroughCount = e.passThroughCount,
            avgStopDurationMs = e.avgStopDurationMs,
            distinctTripIdsCsv = e.distinctTripIdsCsv,
            status = e.status,
            createdAtMs = e.createdAtMs,
            lastSeenAtMs = e.lastSeenAtMs,
            userLocked = e.userLocked,
            userDeleted = e.userDeleted,
            source = if (e.userLocked) SOURCE_USER_LOCKED else SOURCE_LEARNED
        )

        fun fromJson(obj: JSONObject): BackupLearnedRoadControlDto {
            val lat = obj.optNullableDouble("latitude") ?: obj.optDouble("lat", Double.NaN)
            val lng = obj.optNullableDouble("longitude") ?: obj.optDouble("lng", Double.NaN)
            val rawSource = obj.optNullableString("source")
            val userLocked = if (obj.has("userLocked") && !obj.isNull("userLocked")) {
                obj.optBoolean("userLocked", false)
            } else {
                rawSource.equals(SOURCE_USER_LOCKED, ignoreCase = true)
            }
            val userDeleted = obj.optBoolean("userDeleted", false)
            val resolvedSource = rawSource ?: if (userLocked) SOURCE_USER_LOCKED else SOURCE_LEARNED
            val createdAt = obj.optLong("createdAtMs", 0L)
            val lastSeen = obj.optLong("lastSeenAtMs", createdAt)
            val defaultStatus = when {
                userDeleted -> LearnedRoadControlEntity.STATUS_DISMISSED
                userLocked -> LearnedRoadControlEntity.STATUS_CONFIRMED
                else -> LearnedRoadControlEntity.STATUS_CANDIDATE
            }
            return BackupLearnedRoadControlDto(
                id = obj.optString("id", ""),
                controlType = obj.optString("controlType", ""),
                latitude = lat,
                longitude = lng,
                headingDeg = obj.optNullableDouble("headingDeg"),
                roadName = obj.optNullableString("roadName"),
                stopCount = obj.optInt("stopCount", 0).coerceAtLeast(0),
                passThroughCount = obj.optInt("passThroughCount", 0).coerceAtLeast(0),
                avgStopDurationMs = obj.optLong("avgStopDurationMs", 0L).coerceAtLeast(0L),
                distinctTripIdsCsv = obj.optString("distinctTripIdsCsv", ""),
                status = obj.optString("status", defaultStatus),
                createdAtMs = createdAt,
                lastSeenAtMs = lastSeen,
                userLocked = userLocked,
                userDeleted = userDeleted,
                source = resolvedSource
            )
        }
    }
}

data class BackupTrafficCameraDto(
    val id: String,
    val cameraType: String,
    val lat: Double,
    val lng: Double,
    val bearingDeg: Double? = null,
    val speedLimitMph: Int? = null,
    val roadName: String = "",
    val source: String = "Imported",
    val timestampMs: Long = 0L,
    val tableOrigin: String = ORIGIN_TRAFFIC_CAMERAS
) {
    fun canonicalCameraType(): String = normalizeCanonicalCameraType(cameraType)

    fun resolvedTableOrigin(): String = when (tableOrigin.trim().lowercase(Locale.US)) {
        ORIGIN_IMPORTED_TRAFFIC_CAMERAS -> ORIGIN_IMPORTED_TRAFFIC_CAMERAS
        ORIGIN_TRAFFIC_CAMERAS -> ORIGIN_TRAFFIC_CAMERAS
        else -> inferTableOriginFromSource(source)
    }

    fun toTrafficCameraEntity(): TrafficCameraEntity = TrafficCameraEntity(
        id = id,
        cameraType = canonicalCameraType(),
        lat = lat,
        lng = lng,
        bearingDeg = bearingDeg?.takeIf { it.isFinite() },
        speedLimitMph = speedLimitMph?.takeIf { it > 0 },
        roadName = roadName,
        source = source.ifBlank { "DRIVER" },
        updatedAtMs = timestampMs.coerceAtLeast(0L)
    )

    fun toImportedCameraEntity(): ImportedTrafficCameraEntity {
        val importedType = when (canonicalCameraType()) {
            TrafficCameraType.RED_LIGHT_CAMERA.name -> ImportedTrafficCameraEntity.TYPE_RED_LIGHT
            TrafficCameraType.COMBINED.name -> ImportedTrafficCameraEntity.TYPE_COMBINED
            else -> ImportedTrafficCameraEntity.TYPE_SPEED
        }
        return ImportedTrafficCameraEntity(
            id = id,
            cameraType = importedType,
            latitude = lat,
            longitude = lng,
            headingDeg = bearingDeg?.takeIf { it.isFinite() },
            speedLimitMph = speedLimitMph?.takeIf { it > 0 },
            roadName = roadName.takeIf { it.isNotBlank() },
            sourceLabel = source.ifBlank { "Imported" },
            importedAtMs = timestampMs.coerceAtLeast(0L)
        )
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("cameraType", cameraType)
        put("lat", lat)
        put("lng", lng)
        bearingDeg?.takeIf { it.isFinite() }?.let { put("bearingDeg", it) }
        speedLimitMph?.takeIf { it > 0 }?.let { put("speedLimitMph", it) }
        put("roadName", roadName)
        put("source", source)
        put("timestampMs", timestampMs)
        put("tableOrigin", resolvedTableOrigin())
    }

    companion object {
        const val ORIGIN_TRAFFIC_CAMERAS = "traffic_cameras"
        const val ORIGIN_IMPORTED_TRAFFIC_CAMERAS = "imported_traffic_cameras"

        fun normalizeCanonicalCameraType(rawType: String): String {
            val upper = rawType.trim().uppercase(Locale.US)
            return when (upper) {
                ImportedTrafficCameraEntity.TYPE_RED_LIGHT,
                TrafficCameraType.RED_LIGHT_CAMERA.name -> TrafficCameraType.RED_LIGHT_CAMERA.name
                ImportedTrafficCameraEntity.TYPE_COMBINED,
                TrafficCameraType.COMBINED.name -> TrafficCameraType.COMBINED.name
                ImportedTrafficCameraEntity.TYPE_SPEED,
                TrafficCameraType.SPEED_CAMERA.name -> TrafficCameraType.SPEED_CAMERA.name
                else -> TrafficCameraType.entries.firstOrNull { it.name == upper }?.name
                    ?: TrafficCameraType.SPEED_CAMERA.name
            }
        }

        private fun inferTableOriginFromSource(source: String): String {
            val upper = source.trim().uppercase(Locale.US)
            return if (
                HeatmapBackupCodec.isOsmOverpassSource(upper) ||
                upper == "SABRE" ||
                upper == "DETECTOR_GPS" ||
                upper == "DRIVER"
            ) {
                ORIGIN_TRAFFIC_CAMERAS
            } else {
                ORIGIN_IMPORTED_TRAFFIC_CAMERAS
            }
        }

        fun fromTrafficCameraEntity(e: TrafficCameraEntity): BackupTrafficCameraDto = BackupTrafficCameraDto(
            id = e.id,
            cameraType = e.cameraType,
            lat = e.lat,
            lng = e.lng,
            bearingDeg = e.bearingDeg,
            speedLimitMph = e.speedLimitMph,
            roadName = e.roadName,
            source = e.source,
            timestampMs = e.updatedAtMs,
            tableOrigin = ORIGIN_TRAFFIC_CAMERAS
        )

        fun fromImportedCameraEntity(e: ImportedTrafficCameraEntity): BackupTrafficCameraDto = BackupTrafficCameraDto(
            id = e.id,
            cameraType = e.cameraType,
            lat = e.latitude,
            lng = e.longitude,
            bearingDeg = e.headingDeg,
            speedLimitMph = e.speedLimitMph,
            roadName = e.roadName.orEmpty(),
            source = e.sourceLabel,
            timestampMs = e.importedAtMs,
            tableOrigin = ORIGIN_IMPORTED_TRAFFIC_CAMERAS
        )

        fun fromJson(obj: JSONObject): BackupTrafficCameraDto {
            val lat = obj.optNullableDouble("lat") ?: obj.optDouble("latitude", Double.NaN)
            val lng = obj.optNullableDouble("lng") ?: obj.optDouble("longitude", Double.NaN)
            val bearing = obj.optNullableDouble("bearingDeg") ?: obj.optNullableDouble("headingDeg")
            val source = obj.optNullableString("source") ?: obj.optNullableString("sourceLabel") ?: "Imported"
            val ts = obj.optNullableLong("timestampMs")
                ?: obj.optNullableLong("updatedAtMs")
                ?: obj.optNullableLong("importedAtMs")
                ?: 0L
            val origin = obj.optNullableString("tableOrigin") ?: inferTableOriginFromSource(source)
            return BackupTrafficCameraDto(
                id = obj.optString("id", ""),
                cameraType = obj.optString("cameraType", TrafficCameraType.SPEED_CAMERA.name),
                lat = lat,
                lng = lng,
                bearingDeg = bearing,
                speedLimitMph = obj.optNullableInt("speedLimitMph"),
                roadName = obj.optString("roadName", ""),
                source = source,
                timestampMs = ts,
                tableOrigin = origin
            )
        }
    }
}

enum class BackupExportMode(val wireValue: String) {
    CURATED("curated"),
    FULL("full");

    companion object {
        fun fromWireValue(raw: String?, includeAutoLearnedAndCachedOsm: Boolean): BackupExportMode {
            return when (raw?.trim()?.lowercase(Locale.US)) {
                "full" -> FULL
                "curated" -> CURATED
                else -> if (includeAutoLearnedAndCachedOsm) FULL else CURATED
            }
        }
    }
}

data class HeatmapBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val alerts: List<BackupAlertHistoryDto> = emptyList(),
    val autoMuteZones: List<BackupMuteZoneDto> = emptyList(),
    val rejectedSuggestions: List<BackupRejectedSuggestionDto> = emptyList(),
    val gpsLossMuteZones: List<BackupGpsLossMuteZoneDto> = emptyList(),
    val learnedRoadControls: List<BackupLearnedRoadControlDto> = emptyList(),
    val trafficCameras: List<BackupTrafficCameraDto> = emptyList(),
    val includeAutoLearnedAndCachedOsm: Boolean = false,
    val exportMode: String = if (includeAutoLearnedAndCachedOsm) {
        BackupExportMode.FULL.wireValue
    } else {
        BackupExportMode.CURATED.wireValue
    }
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

data class MergeBackupPlan(
    val newAlerts: List<AlertHistoryEntity>,
    val newZones: List<AutoMuteZoneEntity>,
    val newRejected: List<RejectedSuggestionEntity>,
    val skippedAlerts: Int,
    val skippedZones: Int,
    val skippedRejected: Int,
    val newGpsLossZones: List<GpsLossMuteZoneEntity> = emptyList(),
    val roadControlsToUpsert: List<LearnedRoadControlEntity> = emptyList(),
    val newTrafficCameras: List<TrafficCameraEntity> = emptyList(),
    val newImportedTrafficCameras: List<ImportedTrafficCameraEntity> = emptyList(),
    val skippedGpsLossZones: Int = 0,
    val skippedRoadControls: Int = 0,
    val skippedTrafficCameras: Int = 0,
    val roadControlsAdded: Int = 0,
    val roadControlsUpdated: Int = 0
) {
    val gpsLossZonesAdded: Int get() = newGpsLossZones.size
    val roadControlsMerged: Int get() = roadControlsToUpsert.size
    val trafficCamerasAdded: Int get() = newTrafficCameras.size + newImportedTrafficCameras.size

    val totalImported: Int
        get() = newAlerts.size +
            newZones.size +
            newRejected.size +
            gpsLossZonesAdded +
            roadControlsMerged +
            trafficCamerasAdded

    val totalSkipped: Int
        get() = skippedAlerts +
            skippedZones +
            skippedRejected +
            skippedGpsLossZones +
            skippedRoadControls +
            skippedTrafficCameras

    fun summaryMessage(): String {
        val parts = buildList {
            add("${newAlerts.size} alerts")
            add("${newZones.size} mute zones")
            if (gpsLossZonesAdded > 0) add("$gpsLossZonesAdded GPS-loss zones")
            if (roadControlsMerged > 0) add("$roadControlsMerged road controls")
            if (trafficCamerasAdded > 0) add("$trafficCamerasAdded traffic cameras")
        }
        val skippedSuffix = if (totalSkipped > 0) " ($totalSkipped duplicates skipped)" else ""
        return "Merged ${parts.joinToString(", ")}$skippedSuffix"
    }
}

/**
 * Versioned JSON serializer and merge-and-deduplicate importer for RadarHUD Room v7 data:
 * heatmap encounters, SABRE history, geofenced mute zones, rejected suggestions,
 * GPS-loss mute zones, learned road controls, and persisted traffic cameras.
 *
 * Strictly excludes API keys / secrets (`ApiKeyVault`).
 */
object HeatmapBackupCodec {

    private const val ALERT_DEDUPE_DISTANCE_METERS = 15.0
    private const val ALERT_DEDUPE_TIME_WINDOW_MS = 5_000L
    private const val ZONE_DEDUPE_DISTANCE_METERS = 60.0
    private const val GPS_LOSS_ZONE_DEDUPE_DISTANCE_METERS = 50.0
    private const val ROAD_CONTROL_DEDUPE_DISTANCE_METERS =
        RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
    private const val CAMERA_DEDUPE_DISTANCE_METERS = 35.0

    fun isOsmOverpassSource(source: String?): Boolean {
        val normalized = source?.trim()?.uppercase(Locale.US) ?: return false
        return normalized == "OSM" || normalized == "OSM_OVERPASS" || normalized == "OVERPASS"
    }

    /**
     * Pure-JVM predicate identifying legacy passive `CANDIDATE` rows excluded from backup export
     * and restore/merge after the Phase 11.20A passive-learning clean cut.
     */
    fun isLegacyPassiveRoadControlCandidate(entity: LearnedRoadControlEntity): Boolean {
        return AlertDatabaseRepository.isLegacyPassiveCandidate(entity)
    }

    /**
     * Pure-JVM export filter for road controls:
     * - Preserves 0-pass manual pins (`stopCount = 0`, `userLocked = true`, `userDeleted = false`)
     *   and user tombstones (`userDeleted = true`) in Curated mode.
     * - Strictly excludes legacy passive `CANDIDATE` rows in both Curated and Full modes.
     */
    fun filterRoadControlsForBackupExport(
        learnedRoadControls: List<LearnedRoadControlEntity>,
        includeAutoLearnedAndCachedOsm: Boolean = false
    ): List<LearnedRoadControlEntity> {
        return if (includeAutoLearnedAndCachedOsm) {
            learnedRoadControls.filterNot { isLegacyPassiveRoadControlCandidate(it) }
        } else {
            learnedRoadControls.filter {
                (it.userLocked || it.userDeleted) && !isLegacyPassiveRoadControlCandidate(it)
            }
        }
    }

    /**
     * Pure-JVM DTO round-trip helper verifying 0-pass manual pins and tombstones survive
     * entity -> DTO -> entity conversion losslessly without touching Android `org.json`.
     */
    fun roundTripRoadControlDto(entity: LearnedRoadControlEntity): LearnedRoadControlEntity {
        return BackupLearnedRoadControlDto.fromEntity(entity).toEntity()
    }

    fun encodeBackup(
        alerts: List<AlertHistoryEntity>,
        zones: List<AutoMuteZoneEntity>,
        rejected: List<RejectedSuggestionEntity>,
        exportedAtMs: Long = System.currentTimeMillis(),
        gpsLossMuteZones: List<GpsLossMuteZoneEntity> = emptyList(),
        learnedRoadControls: List<LearnedRoadControlEntity> = emptyList(),
        trafficCameras: List<TrafficCameraEntity> = emptyList(),
        importedTrafficCameras: List<ImportedTrafficCameraEntity> = emptyList(),
        includeAutoLearnedAndCachedOsm: Boolean = false
    ): String {
        val root = JSONObject()
        val exportMode = if (includeAutoLearnedAndCachedOsm) {
            BackupExportMode.FULL.wireValue
        } else {
            BackupExportMode.CURATED.wireValue
        }
        root.put("schemaVersion", HeatmapBackupPayload.CURRENT_SCHEMA_VERSION)
        root.put("exportedAtMs", exportedAtMs)
        root.put("includeAutoLearnedAndCachedOsm", includeAutoLearnedAndCachedOsm)
        root.put("exportMode", exportMode)

        val alertsArr = JSONArray()
        alerts.forEach { alertsArr.put(BackupAlertHistoryDto.fromEntity(it).toJson()) }
        root.put("alerts", alertsArr)

        val zonesArr = JSONArray()
        zones.forEach { zonesArr.put(BackupMuteZoneDto.fromEntity(it).toJson()) }
        root.put("autoMuteZones", zonesArr)

        val rejectedArr = JSONArray()
        rejected.forEach { rejectedArr.put(BackupRejectedSuggestionDto.fromEntity(it).toJson()) }
        root.put("rejectedSuggestions", rejectedArr)

        val gpsLossArr = JSONArray()
        gpsLossMuteZones.forEach { gpsLossArr.put(BackupGpsLossMuteZoneDto.fromEntity(it).toJson()) }
        root.put("gpsLossMuteZones", gpsLossArr)

        val filteredRoadControls = filterRoadControlsForBackupExport(
            learnedRoadControls = learnedRoadControls,
            includeAutoLearnedAndCachedOsm = includeAutoLearnedAndCachedOsm
        )
        val roadControlsArr = JSONArray()
        filteredRoadControls.forEach {
            roadControlsArr.put(BackupLearnedRoadControlDto.fromEntity(it).toJson())
        }
        root.put("learnedRoadControls", roadControlsArr)

        val filteredTrafficCameras = if (includeAutoLearnedAndCachedOsm) {
            trafficCameras
        } else {
            trafficCameras.filterNot { isOsmOverpassSource(it.source) }
        }
        val filteredImportedCameras = if (includeAutoLearnedAndCachedOsm) {
            importedTrafficCameras
        } else {
            importedTrafficCameras.filterNot { isOsmOverpassSource(it.sourceLabel) }
        }
        val camerasArr = JSONArray()
        filteredTrafficCameras.forEach {
            camerasArr.put(BackupTrafficCameraDto.fromTrafficCameraEntity(it).toJson())
        }
        filteredImportedCameras.forEach {
            camerasArr.put(BackupTrafficCameraDto.fromImportedCameraEntity(it).toJson())
        }
        root.put("trafficCameras", camerasArr)

        return root.toString(2)
    }

    fun decodeBackup(rawJson: String): Result<HeatmapBackupPayload> {
        return runCatching {
            require(rawJson.isNotBlank()) { "Backup file is empty" }
            val root = JSONObject(rawJson)
            val schemaVersion = root.optInt("schemaVersion", 1)
            require(schemaVersion >= 1) { "Unsupported backup schema version: $schemaVersion" }
            val exportedAtMs = root.optLong("exportedAtMs", 0L)
            val rawExportMode = root.optNullableString("exportMode")
            val includeFlag = if (root.has("includeAutoLearnedAndCachedOsm") && !root.isNull("includeAutoLearnedAndCachedOsm")) {
                root.optBoolean("includeAutoLearnedAndCachedOsm", false)
            } else {
                rawExportMode.equals(BackupExportMode.FULL.wireValue, ignoreCase = true)
            }
            val resolvedExportMode = BackupExportMode.fromWireValue(rawExportMode, includeFlag).wireValue

            val alerts = decodeArrayDefensively(root.optJSONArray("alerts")) {
                BackupAlertHistoryDto.fromJson(it)
            }
            val zones = decodeArrayDefensively(root.optJSONArray("autoMuteZones")) {
                BackupMuteZoneDto.fromJson(it)
            }
            val rejected = decodeArrayDefensively(root.optJSONArray("rejectedSuggestions")) {
                BackupRejectedSuggestionDto.fromJson(it)
            }
            val gpsLossZones = decodeArrayDefensively(root.optJSONArray("gpsLossMuteZones")) {
                BackupGpsLossMuteZoneDto.fromJson(it)
            }
            val roadControls = decodeArrayDefensively(root.optJSONArray("learnedRoadControls")) {
                BackupLearnedRoadControlDto.fromJson(it)
            }
            val cameras = buildList {
                addAll(
                    decodeArrayDefensively(root.optJSONArray("trafficCameras")) {
                        BackupTrafficCameraDto.fromJson(it)
                    }
                )
                // Defensively support legacy/alternate key if present in external backups
                val legacyImported = root.optJSONArray("importedTrafficCameras")
                if (legacyImported != null) {
                    addAll(
                        decodeArrayDefensively(legacyImported) { obj ->
                            val parsed = BackupTrafficCameraDto.fromJson(obj)
                            if (obj.has("tableOrigin") && !obj.isNull("tableOrigin")) {
                                parsed
                            } else {
                                parsed.copy(tableOrigin = BackupTrafficCameraDto.ORIGIN_IMPORTED_TRAFFIC_CAMERAS)
                            }
                        }
                    )
                }
            }

            HeatmapBackupPayload(
                schemaVersion = schemaVersion,
                exportedAtMs = exportedAtMs,
                alerts = alerts,
                autoMuteZones = zones,
                rejectedSuggestions = rejected,
                gpsLossMuteZones = gpsLossZones,
                learnedRoadControls = roadControls,
                trafficCameras = cameras,
                includeAutoLearnedAndCachedOsm = includeFlag,
                exportMode = resolvedExportMode
            )
        }
    }

    private inline fun <T> decodeArrayDefensively(
        array: JSONArray?,
        crossinline parser: (JSONObject) -> T
    ): List<T> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val itemObj = array.optJSONObject(i) ?: continue
                runCatching { parser(itemObj) }.getOrNull()?.let { add(it) }
            }
        }
    }

    /**
     * Merges incoming backup payload with existing local Room v7 records, deduplicating by
     * primary key and spatial/RF proximity while enforcing safety invariants (never imports
     * Ka/Laser/POP mute zones or BSM-flagged alerts) and 3-tier road-control conflict rules.
     */
    fun planMergeAndDeduplicate(
        existingAlerts: List<AlertHistoryEntity>,
        existingZones: List<AutoMuteZoneEntity>,
        existingRejected: List<RejectedSuggestionEntity>,
        payload: HeatmapBackupPayload,
        existingGpsLossZones: List<GpsLossMuteZoneEntity> = emptyList(),
        existingRoadControls: List<LearnedRoadControlEntity> = emptyList(),
        existingTrafficCameras: List<TrafficCameraEntity> = emptyList(),
        existingImportedTrafficCameras: List<ImportedTrafficCameraEntity> = emptyList()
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

        val (newGpsLossZones, skippedGpsLossZones) = planGpsLossZonesMerge(
            existingZones = existingGpsLossZones,
            incomingDtos = payload.gpsLossMuteZones
        )
        val roadControlMerge = planRoadControlsMerge(
            existingControls = existingRoadControls,
            incomingDtos = payload.learnedRoadControls
        )
        val cameraMerge = planTrafficCamerasMerge(
            existingTrafficCameras = existingTrafficCameras,
            existingImportedTrafficCameras = existingImportedTrafficCameras,
            incomingDtos = payload.trafficCameras
        )

        return MergeBackupPlan(
            newAlerts = newAlerts,
            newZones = newZones,
            newRejected = newRejected,
            skippedAlerts = skippedAlerts,
            skippedZones = skippedZones,
            skippedRejected = skippedRejected,
            newGpsLossZones = newGpsLossZones,
            roadControlsToUpsert = roadControlMerge.controlsToUpsert,
            newTrafficCameras = cameraMerge.newTrafficCameras,
            newImportedTrafficCameras = cameraMerge.newImportedTrafficCameras,
            skippedGpsLossZones = skippedGpsLossZones,
            skippedRoadControls = roadControlMerge.skippedCount,
            skippedTrafficCameras = cameraMerge.skippedCount,
            roadControlsAdded = roadControlMerge.addedCount,
            roadControlsUpdated = roadControlMerge.updatedCount
        )
    }

    private fun planGpsLossZonesMerge(
        existingZones: List<GpsLossMuteZoneEntity>,
        incomingDtos: List<BackupGpsLossMuteZoneDto>
    ): Pair<List<GpsLossMuteZoneEntity>, Int> {
        val seenIds = existingZones.mapTo(HashSet(existingZones.size)) { it.id }
        val combined = ArrayList<GpsLossMuteZoneEntity>(existingZones)
        val added = ArrayList<GpsLossMuteZoneEntity>()
        var skipped = 0

        for (dto in incomingDtos) {
            if (dto.id.isBlank() || !AlertDatabaseRepository.isValidCoordinate(dto.entryLat, dto.entryLng)) {
                skipped++
                continue
            }
            if (dto.id in seenIds) {
                skipped++
                continue
            }
            val entity = dto.toEntity()
            val incomingPt = LatLngPoint(entity.entryLat, entity.entryLng)
            val isSpatialDuplicate = combined.any { existing ->
                val dist = AheadFilter.haversineMeters(
                    LatLngPoint(existing.entryLat, existing.entryLng),
                    incomingPt
                )
                val minRadius = minOf(existing.radiusMeters, entity.radiusMeters)
                dist <= GPS_LOSS_ZONE_DEDUPE_DISTANCE_METERS ||
                    (dist <= minRadius * 0.4 && abs(existing.radiusMeters - entity.radiusMeters) <= 50.0)
            }
            if (isSpatialDuplicate) {
                skipped++
                continue
            }
            seenIds.add(entity.id)
            combined.add(entity)
            added.add(entity)
        }
        return added to skipped
    }

    data class RoadControlBackupMergeResult(
        val controlsToUpsert: List<LearnedRoadControlEntity>,
        val addedCount: Int,
        val updatedCount: Int,
        val skippedCount: Int
    )

    /**
     * Pure-JVM convenience overload merging incoming [LearnedRoadControlEntity] records through
     * [BackupLearnedRoadControlDto] conversion and [planRoadControlsMerge] without `org.json`.
     */
    fun mergeRoadControlsForBackup(
        existingControls: List<LearnedRoadControlEntity>,
        incomingControls: List<LearnedRoadControlEntity>
    ): RoadControlBackupMergeResult {
        return planRoadControlsMerge(
            existingControls = existingControls,
            incomingDtos = incomingControls.map { BackupLearnedRoadControlDto.fromEntity(it) }
        )
    }

    /**
     * Pure-JVM merge planner for `learned_road_controls` with 25 m spatial matching, legacy
     * `CANDIDATE` clean-cut exclusion, 0-pass manual pin preservation, and timestamp-ordered
     * resurrection vs. tombstone conflict precedence:
     * - Clean-cut: legacy passive `CANDIDATE` rows (`status == CANDIDATE && !userLocked && !userDeleted`)
     *   in incoming backups are skipped cleanly without throwing so devices never re-ingest passive noise.
     * - Tier 1: Explicit user edits (`userDeleted` / `DISMISSED` tombstone or `userLocked`) always
     *   beat passive rows and replace stale local `CANDIDATE` rows in place.
     * - Tier 2: Explicit vs. explicit -> newer `lastSeenAtMs` wins (a newer resurrection with
     *   `userLocked = true, userDeleted = false` beats an older tombstone, and a newer tombstone
     *   beats an older active pin); on timestamp tie, tombstone (`userDeleted`) beats `userLocked`;
     *   if flags and timestamps match, keep local for strict idempotency.
     * - Tier 3: Passive `CONFIRMED` vs. passive `CONFIRMED` -> non-destructive merge.
     */
    fun planRoadControlsMerge(
        existingControls: List<LearnedRoadControlEntity>,
        incomingDtos: List<BackupLearnedRoadControlDto>
    ): RoadControlBackupMergeResult {
        val existingIds = existingControls.mapTo(HashSet(existingControls.size)) { it.id }
        val working = ArrayList<LearnedRoadControlEntity>(existingControls)
        val upsertsById = LinkedHashMap<String, LearnedRoadControlEntity>()
        var skipped = 0

        for (dto in incomingDtos) {
            if (dto.id.isBlank() ||
                !AlertDatabaseRepository.isValidCoordinate(dto.latitude, dto.longitude) ||
                dto.normalizedControlTypeOrNull() == null
            ) {
                skipped++
                continue
            }
            val incoming = dto.toEntity()
            if (isLegacyPassiveRoadControlCandidate(incoming)) {
                skipped++
                continue
            }
            val matchIndex = findMatchingRoadControlIndex(working, incoming)
            if (matchIndex < 0) {
                working.add(incoming)
                upsertsById[incoming.id] = incoming
                continue
            }

            val current = working[matchIndex]
            val resolved = resolveRoadControlConflict(current = current, incoming = incoming)
            if (resolved == null || resolved == current) {
                skipped++
            } else {
                working[matchIndex] = resolved
                upsertsById[resolved.id] = resolved
            }
        }

        val toUpsert = upsertsById.values.toList()
        val addedCount = toUpsert.count { it.id !in existingIds }
        val updatedCount = toUpsert.size - addedCount
        return RoadControlBackupMergeResult(
            controlsToUpsert = toUpsert,
            addedCount = addedCount,
            updatedCount = updatedCount,
            skippedCount = skipped
        )
    }

    private fun findMatchingRoadControlIndex(
        working: List<LearnedRoadControlEntity>,
        incoming: LearnedRoadControlEntity
    ): Int {
        val byId = working.indexOfFirst { it.id == incoming.id }
        if (byId >= 0) return byId

        val incomingPt = LatLngPoint(incoming.latitude, incoming.longitude)
        var bestNonCandidateIdx = -1
        var bestNonCandidateDist = Double.MAX_VALUE
        var bestCandidateIdx = -1
        var bestCandidateDist = Double.MAX_VALUE

        for (i in working.indices) {
            val candidate = working[i]
            val dist = AheadFilter.haversineMeters(
                LatLngPoint(candidate.latitude, candidate.longitude),
                incomingPt
            )
            if (!dist.isFinite() || dist > ROAD_CONTROL_DEDUPE_DISTANCE_METERS) continue
            if (isLegacyPassiveRoadControlCandidate(candidate)) {
                if (dist < bestCandidateDist) {
                    bestCandidateDist = dist
                    bestCandidateIdx = i
                }
            } else if (dist < bestNonCandidateDist) {
                bestNonCandidateDist = dist
                bestNonCandidateIdx = i
            }
        }
        return if (bestNonCandidateIdx >= 0) bestNonCandidateIdx else bestCandidateIdx
    }

    private fun resolveRoadControlConflict(
        current: LearnedRoadControlEntity,
        incoming: LearnedRoadControlEntity
    ): LearnedRoadControlEntity? {
        // Stale local passive CANDIDATE row is always upgraded/replaced cleanly by any valid incoming row
        if (isLegacyPassiveRoadControlCandidate(current)) {
            return incoming.copy(
                id = current.id,
                roadName = incoming.roadName?.takeIf { it.isNotBlank() } ?: current.roadName,
                headingDeg = incoming.headingDeg ?: current.headingDeg,
                createdAtMs = minPositiveTimestamp(current.createdAtMs, incoming.createdAtMs)
            )
        }

        val currentTombstone = RoadControlLearningEngine.isTombstoneEntity(current)
        val incomingTombstone = RoadControlLearningEngine.isTombstoneEntity(incoming)
        val currentExplicit = currentTombstone || current.userLocked
        val incomingExplicit = incomingTombstone || incoming.userLocked

        // Tier 1: Explicit user intent (tombstone or userLocked) beats passive rows
        if (currentExplicit && !incomingExplicit) {
            return null
        }
        if (!currentExplicit && incomingExplicit) {
            return incoming.copy(
                id = current.id,
                status = if (incomingTombstone) {
                    LearnedRoadControlEntity.STATUS_DISMISSED
                } else {
                    LearnedRoadControlEntity.STATUS_CONFIRMED
                },
                userDeleted = incomingTombstone,
                userLocked = incoming.userLocked,
                roadName = incoming.roadName?.takeIf { it.isNotBlank() } ?: current.roadName,
                headingDeg = incoming.headingDeg ?: current.headingDeg,
                stopCount = if (incomingTombstone) incoming.stopCount else maxOf(current.stopCount, incoming.stopCount),
                passThroughCount = if (incomingTombstone) {
                    incoming.passThroughCount
                } else {
                    maxOf(current.passThroughCount, incoming.passThroughCount)
                },
                distinctTripIdsCsv = unionTripIdsCsv(current, incoming),
                createdAtMs = minPositiveTimestamp(current.createdAtMs, incoming.createdAtMs)
            )
        }

        // Tier 2: Explicit user edit vs. explicit user edit (timestamp-ordered resurrection/tombstone precedence)
        if (currentExplicit && incomingExplicit) {
            return when {
                incoming.lastSeenAtMs > current.lastSeenAtMs -> incoming.copy(
                    id = current.id,
                    status = if (incomingTombstone) {
                        LearnedRoadControlEntity.STATUS_DISMISSED
                    } else {
                        LearnedRoadControlEntity.STATUS_CONFIRMED
                    },
                    userDeleted = incomingTombstone,
                    userLocked = if (incomingTombstone) incoming.userLocked else true,
                    roadName = incoming.roadName?.takeIf { it.isNotBlank() } ?: current.roadName,
                    headingDeg = incoming.headingDeg ?: current.headingDeg,
                    createdAtMs = minPositiveTimestamp(current.createdAtMs, incoming.createdAtMs)
                )
                current.lastSeenAtMs > incoming.lastSeenAtMs -> null
                // Timestamp tie: tombstone beats userLocked
                incomingTombstone && !currentTombstone -> incoming.copy(
                    id = current.id,
                    status = LearnedRoadControlEntity.STATUS_DISMISSED,
                    userDeleted = true,
                    roadName = incoming.roadName?.takeIf { it.isNotBlank() } ?: current.roadName,
                    headingDeg = incoming.headingDeg ?: current.headingDeg,
                    createdAtMs = minPositiveTimestamp(current.createdAtMs, incoming.createdAtMs)
                )
                // Same flags & timestamps (or local already tombstoned): keep local for strict idempotency
                else -> null
            }
        }

        // Tier 3: Passive CONFIRMED vs. passive CONFIRMED non-destructive merge
        val currentRank = passiveStatusRank(current.status)
        val incomingRank = passiveStatusRank(incoming.status)
        val mergedStatus = if (incomingRank > currentRank) incoming.status else current.status
        val mergedType = if (incomingRank > currentRank) incoming.controlType else current.controlType
        val mergedAvgStopDurationMs = when {
            incoming.lastSeenAtMs > current.lastSeenAtMs && incoming.avgStopDurationMs > 0L ->
                incoming.avgStopDurationMs
            current.avgStopDurationMs > 0L -> current.avgStopDurationMs
            else -> incoming.avgStopDurationMs
        }
        return current.copy(
            controlType = mergedType,
            headingDeg = current.headingDeg ?: incoming.headingDeg,
            roadName = current.roadName?.takeIf { it.isNotBlank() } ?: incoming.roadName?.takeIf { it.isNotBlank() },
            stopCount = maxOf(current.stopCount, incoming.stopCount),
            passThroughCount = maxOf(current.passThroughCount, incoming.passThroughCount),
            avgStopDurationMs = mergedAvgStopDurationMs,
            distinctTripIdsCsv = unionTripIdsCsv(current, incoming),
            status = mergedStatus,
            createdAtMs = minPositiveTimestamp(current.createdAtMs, incoming.createdAtMs),
            lastSeenAtMs = maxOf(current.lastSeenAtMs, incoming.lastSeenAtMs)
        )
    }

    private fun passiveStatusRank(status: String): Int = when (status.trim().uppercase(Locale.US)) {
        LearnedRoadControlEntity.STATUS_CONFIRMED -> 2
        LearnedRoadControlEntity.STATUS_CANDIDATE -> 1
        else -> 0
    }

    private fun unionTripIdsCsv(
        first: LearnedRoadControlEntity,
        second: LearnedRoadControlEntity
    ): String {
        val merged = LinkedHashSet<String>()
        merged.addAll(first.distinctTripIds())
        merged.addAll(second.distinctTripIds())
        return if (merged.isEmpty()) "" else LearnedRoadControlEntity.encodeTripIds(merged)
    }

    private fun minPositiveTimestamp(a: Long, b: Long): Long = when {
        a > 0L && b > 0L -> minOf(a, b)
        a > 0L -> a
        b > 0L -> b
        else -> 0L
    }

    private data class CanonicalCameraKey(
        val id: String,
        val canonicalType: String,
        val lat: Double,
        val lng: Double
    )

    private data class TrafficCameraMergeResult(
        val newTrafficCameras: List<TrafficCameraEntity>,
        val newImportedTrafficCameras: List<ImportedTrafficCameraEntity>,
        val skippedCount: Int
    )

    private fun planTrafficCamerasMerge(
        existingTrafficCameras: List<TrafficCameraEntity>,
        existingImportedTrafficCameras: List<ImportedTrafficCameraEntity>,
        incomingDtos: List<BackupTrafficCameraDto>
    ): TrafficCameraMergeResult {
        val totalExisting = existingTrafficCameras.size + existingImportedTrafficCameras.size
        val seenIds = HashSet<String>(totalExisting)
        val combined = ArrayList<CanonicalCameraKey>(totalExisting)

        existingTrafficCameras.forEach { cam ->
            seenIds.add(cam.id)
            combined.add(
                CanonicalCameraKey(
                    id = cam.id,
                    canonicalType = BackupTrafficCameraDto.normalizeCanonicalCameraType(cam.cameraType),
                    lat = cam.lat,
                    lng = cam.lng
                )
            )
        }
        existingImportedTrafficCameras.forEach { cam ->
            seenIds.add(cam.id)
            combined.add(
                CanonicalCameraKey(
                    id = cam.id,
                    canonicalType = BackupTrafficCameraDto.normalizeCanonicalCameraType(cam.cameraType),
                    lat = cam.latitude,
                    lng = cam.longitude
                )
            )
        }

        val newTrafficCameras = ArrayList<TrafficCameraEntity>()
        val newImportedCameras = ArrayList<ImportedTrafficCameraEntity>()
        var skipped = 0

        for (dto in incomingDtos) {
            if (dto.id.isBlank() || !AlertDatabaseRepository.isValidCoordinate(dto.lat, dto.lng)) {
                skipped++
                continue
            }
            if (dto.id in seenIds) {
                skipped++
                continue
            }
            val canonicalType = dto.canonicalCameraType()
            val incomingPt = LatLngPoint(dto.lat, dto.lng)
            val isNearDuplicate = combined.any { existing ->
                existing.canonicalType == canonicalType &&
                    AheadFilter.haversineMeters(
                        LatLngPoint(existing.lat, existing.lng),
                        incomingPt
                    ) <= CAMERA_DEDUPE_DISTANCE_METERS
            }
            if (isNearDuplicate) {
                skipped++
                continue
            }
            seenIds.add(dto.id)
            combined.add(CanonicalCameraKey(dto.id, canonicalType, dto.lat, dto.lng))
            if (dto.resolvedTableOrigin() == BackupTrafficCameraDto.ORIGIN_IMPORTED_TRAFFIC_CAMERAS) {
                newImportedCameras.add(dto.toImportedCameraEntity())
            } else {
                newTrafficCameras.add(dto.toTrafficCameraEntity())
            }
        }

        return TrafficCameraMergeResult(
            newTrafficCameras = newTrafficCameras,
            newImportedTrafficCameras = newImportedCameras,
            skippedCount = skipped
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
