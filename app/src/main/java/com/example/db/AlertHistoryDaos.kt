package com.example.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AlertHistoryDao {
    @Query("SELECT * FROM alert_history ORDER BY occurredAtMs DESC")
    fun observeAllAlerts(): Flow<List<AlertHistoryEntity>>

    @Query("SELECT * FROM alert_history ORDER BY occurredAtMs DESC")
    suspend fun getAllAlerts(): List<AlertHistoryEntity>

    @Query("SELECT * FROM alert_history WHERE occurredAtMs >= :cutoffMs ORDER BY occurredAtMs DESC")
    fun observeAlertsSince(cutoffMs: Long): Flow<List<AlertHistoryEntity>>

    @Query("SELECT * FROM alert_history WHERE source = :source AND occurredAtMs >= :cutoffMs ORDER BY occurredAtMs DESC")
    fun observeAlertsBySourceSince(source: String, cutoffMs: Long): Flow<List<AlertHistoryEntity>>

    @Query("SELECT * FROM alert_history WHERE source = :source AND occurredAtMs >= :cutoffMs ORDER BY occurredAtMs DESC")
    suspend fun getAlertsBySourceSince(source: String, cutoffMs: Long): List<AlertHistoryEntity>

    @Query("SELECT * FROM alert_history WHERE occurredAtMs >= :cutoffMs ORDER BY occurredAtMs DESC")
    suspend fun getAlertsSince(cutoffMs: Long): List<AlertHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlert(entity: AlertHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlerts(entities: List<AlertHistoryEntity>)

    @Query("DELETE FROM alert_history WHERE id = :alertId")
    suspend fun deleteAlertById(alertId: String): Int

    @Query("DELETE FROM alert_history WHERE id IN (:alertIds)")
    suspend fun deleteAlertsByIds(alertIds: List<String>): Int

    @Query("DELETE FROM alert_history WHERE occurredAtMs < :cutoffMs")
    suspend fun deleteExpiredBefore(cutoffMs: Long): Int

    @Query("DELETE FROM alert_history WHERE source = :source")
    suspend fun deleteAllBySource(source: String)

    @Query("DELETE FROM alert_history")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM alert_history")
    suspend fun countAll(): Int
}

@Dao
interface AutoMuteZoneDao {
    @Query("SELECT * FROM auto_mute_zones ORDER BY createdAtMs DESC")
    fun observeAllZones(): Flow<List<AutoMuteZoneEntity>>

    @Query("SELECT * FROM auto_mute_zones ORDER BY createdAtMs DESC")
    suspend fun getAllZones(): List<AutoMuteZoneEntity>

    @Query("SELECT * FROM auto_mute_zones WHERE id = :zoneId LIMIT 1")
    suspend fun getById(zoneId: String): AutoMuteZoneEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertZone(zone: AutoMuteZoneEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertZones(zones: List<AutoMuteZoneEntity>)

    @Query("UPDATE auto_mute_zones SET enabled = :enabled WHERE id = :zoneId")
    suspend fun setZoneEnabled(zoneId: String, enabled: Boolean)

    @Query("UPDATE auto_mute_zones SET matchHeading = :matchHeading, headingToleranceDeg = :headingToleranceDeg WHERE id = :zoneId")
    suspend fun updateZoneHeadingMatch(zoneId: String, matchHeading: Boolean, headingToleranceDeg: Double)

    @Query("UPDATE auto_mute_zones SET radiusMeters = :radiusMeters WHERE id = :zoneId")
    suspend fun updateZoneRadius(zoneId: String, radiusMeters: Double)

    @Query("UPDATE auto_mute_zones SET lastMatchedAtMs = :matchedAtMs, hitCount = hitCount + 1 WHERE id = :zoneId")
    suspend fun touchZoneMatched(zoneId: String, matchedAtMs: Long)

    @Query(
        "UPDATE auto_mute_zones " +
            "SET mrcdConfirmed = 1, " +
            "linkedCameraId = COALESCE(:linkedCameraId, linkedCameraId), " +
            "lastMatchedAtMs = :matchedAtMs, " +
            "hitCount = hitCount + 1 " +
            "WHERE id = :zoneId"
    )
    suspend fun markZoneMrcdConfirmed(zoneId: String, linkedCameraId: String?, matchedAtMs: Long)

    @Query("UPDATE auto_mute_zones SET suppressCameraCallout = :suppressCameraCallout WHERE id = :zoneId")
    suspend fun updateZoneSuppressCameraCallout(zoneId: String, suppressCameraCallout: Boolean)

    @Query("DELETE FROM auto_mute_zones WHERE id = :zoneId")
    suspend fun deleteZone(zoneId: String)

    @Query("DELETE FROM auto_mute_zones")
    suspend fun deleteAll()
}

@Dao
interface RejectedSuggestionDao {
    @Query("SELECT * FROM rejected_suggestions ORDER BY rejectedAtMs DESC")
    fun observeAllRejected(): Flow<List<RejectedSuggestionEntity>>

    @Query("SELECT * FROM rejected_suggestions ORDER BY rejectedAtMs DESC")
    suspend fun getAllRejected(): List<RejectedSuggestionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRejected(entity: RejectedSuggestionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRejectedBatch(entities: List<RejectedSuggestionEntity>)

    @Query("DELETE FROM rejected_suggestions")
    suspend fun deleteAll()
}

@Dao
interface RouteBreadcrumbDao {
    @Query("SELECT * FROM route_breadcrumbs ORDER BY recordedAtMs ASC, id ASC")
    suspend fun getAllSegments(): List<RouteBreadcrumbEntity>

    @Query("SELECT * FROM route_breadcrumbs WHERE recordedAtMs >= :cutoffMs ORDER BY recordedAtMs DESC, id DESC LIMIT :limit")
    suspend fun getRecentSince(cutoffMs: Long, limit: Int = 12_000): List<RouteBreadcrumbEntity>

    @Query("SELECT COUNT(*) FROM route_breadcrumbs WHERE recordedAtMs >= :cutoffMs")
    suspend fun countSince(cutoffMs: Long): Int

    @Query("SELECT COUNT(*) FROM route_breadcrumbs")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegment(entity: RouteBreadcrumbEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegments(entities: List<RouteBreadcrumbEntity>)

    @Query("DELETE FROM route_breadcrumbs WHERE recordedAtMs < :cutoffMs")
    suspend fun pruneBefore(cutoffMs: Long): Int

    @Query(
        "DELETE FROM route_breadcrumbs WHERE id IN (" +
            "SELECT id FROM route_breadcrumbs ORDER BY recordedAtMs ASC, id ASC LIMIT :count" +
            ")"
    )
    suspend fun deleteOldestSegments(count: Int): Int

    @Query("DELETE FROM route_breadcrumbs")
    suspend fun deleteAll()
}

@Dao
interface TrafficCameraDao {
    @Query("SELECT * FROM traffic_cameras ORDER BY updatedAtMs DESC")
    suspend fun getAllCameras(): List<TrafficCameraEntity>

    @Query("SELECT * FROM traffic_cameras ORDER BY updatedAtMs DESC")
    fun observeAllCameras(): Flow<List<TrafficCameraEntity>>

    @Query("SELECT COUNT(*) FROM traffic_cameras")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCameras(cameras: List<TrafficCameraEntity>)

    @Query("DELETE FROM traffic_cameras WHERE source = 'OSM'")
    suspend fun deleteOsmCameras()

    @androidx.room.Transaction
    suspend fun replaceOsmCameras(cameras: List<TrafficCameraEntity>) {
        deleteOsmCameras()
        if (cameras.isNotEmpty()) {
            upsertCameras(cameras)
        }
    }

    @androidx.room.Transaction
    suspend fun mergeOsmCameras(cameras: List<TrafficCameraEntity>) {
        if (cameras.isEmpty()) return
        cameras.chunked(500).forEach { chunk ->
            upsertCameras(chunk)
        }
    }

    @Query("DELETE FROM traffic_cameras WHERE updatedAtMs < :cutoffMs")
    suspend fun pruneOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM traffic_cameras")
    suspend fun deleteAll()
}

@Dao
interface GpsLossMuteZoneDao {
    @Query("SELECT * FROM gps_loss_mute_zones ORDER BY createdAtMs DESC")
    fun observeAllZones(): Flow<List<GpsLossMuteZoneEntity>>

    @Query("SELECT * FROM gps_loss_mute_zones ORDER BY createdAtMs DESC")
    suspend fun getAllZones(): List<GpsLossMuteZoneEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertZone(zone: GpsLossMuteZoneEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertZones(zones: List<GpsLossMuteZoneEntity>)

    @Query("UPDATE gps_loss_mute_zones SET enabled = :enabled WHERE id = :zoneId")
    suspend fun setZoneEnabled(zoneId: String, enabled: Boolean)

    @Query("UPDATE gps_loss_mute_zones SET lastTriggeredAtMs = :triggeredAtMs, hitCount = hitCount + 1 WHERE id = :zoneId")
    suspend fun touchZoneTriggered(zoneId: String, triggeredAtMs: Long)

    @Query("DELETE FROM gps_loss_mute_zones WHERE id = :zoneId")
    suspend fun deleteZone(zoneId: String)

    @Query("DELETE FROM gps_loss_mute_zones")
    suspend fun deleteAll()
}

@Dao
interface PerformanceRunDao {
    @Query("SELECT * FROM performance_runs ORDER BY recordedAtMs DESC LIMIT :limit")
    suspend fun getRecentRuns(limit: Int = 100): List<PerformanceRunEntity>

    @Query("SELECT * FROM performance_runs ORDER BY recordedAtMs DESC")
    suspend fun getAllRuns(): List<PerformanceRunEntity>

    @Query("SELECT * FROM performance_runs ORDER BY recordedAtMs DESC")
    fun observeAllRuns(): Flow<List<PerformanceRunEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRun(entity: PerformanceRunEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRuns(entities: List<PerformanceRunEntity>)

    @Query("DELETE FROM performance_runs WHERE metricType IN (:metricNames)")
    suspend fun deleteByMetricTypes(metricNames: List<String>)

    @Query("DELETE FROM performance_runs WHERE metricType IN (:metricNames) AND vehicleId = :vehicleId")
    suspend fun deleteByMetricTypesAndVehicle(metricNames: List<String>, vehicleId: String)

    @Query("DELETE FROM performance_runs WHERE vehicleId = :vehicleId")
    suspend fun deleteByVehicleId(vehicleId: String)

    @Query("DELETE FROM performance_runs WHERE vehicleId IN (:vehicleIds)")
    suspend fun deleteByVehicleIds(vehicleIds: List<String>)

    @Query("DELETE FROM performance_runs")
    suspend fun deleteAll()
}

@Dao
interface LearnedRoadControlDao {
    @Query("SELECT * FROM learned_road_controls ORDER BY lastSeenAtMs DESC")
    fun observeAll(): Flow<List<LearnedRoadControlEntity>>

    @Query("SELECT * FROM learned_road_controls ORDER BY lastSeenAtMs DESC")
    suspend fun getAll(): List<LearnedRoadControlEntity>

    @Query("SELECT * FROM learned_road_controls WHERE userLocked = 1 OR userDeleted = 1 ORDER BY lastSeenAtMs DESC")
    suspend fun getCuratedControls(): List<LearnedRoadControlEntity>

    @Query("SELECT * FROM learned_road_controls WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): LearnedRoadControlEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LearnedRoadControlEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<LearnedRoadControlEntity>)

    @Query("UPDATE learned_road_controls SET status = :status, lastSeenAtMs = :updatedAtMs WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, updatedAtMs: Long)

    @Query("UPDATE learned_road_controls SET controlType = :controlType, lastSeenAtMs = :updatedAtMs WHERE id = :id")
    suspend fun updateControlType(id: String, controlType: String, updatedAtMs: Long)

    @Query("UPDATE learned_road_controls SET status = 'CONFIRMED', userLocked = 1, userDeleted = 0, lastSeenAtMs = :updatedAtMs WHERE id = :id")
    suspend fun confirmAndLock(id: String, updatedAtMs: Long): Int

    @Query("UPDATE learned_road_controls SET controlType = :controlType, status = 'CONFIRMED', userLocked = 1, userDeleted = 0, lastSeenAtMs = :updatedAtMs WHERE id = :id")
    suspend fun switchTypeAndLock(id: String, controlType: String, updatedAtMs: Long): Int

    @Query("UPDATE learned_road_controls SET status = 'DISMISSED', userDeleted = 1, lastSeenAtMs = :updatedAtMs WHERE id = :id")
    suspend fun markUserDeleted(id: String, updatedAtMs: Long): Int

    @Query("DELETE FROM learned_road_controls WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM learned_road_controls")
    suspend fun deleteAll()
}

@Dao
interface ImportedTrafficCameraDao {
    @Query("SELECT * FROM imported_traffic_cameras ORDER BY importedAtMs DESC")
    fun observeAll(): Flow<List<ImportedTrafficCameraEntity>>

    @Query("SELECT * FROM imported_traffic_cameras ORDER BY importedAtMs DESC")
    suspend fun getAll(): List<ImportedTrafficCameraEntity>

    @Query("SELECT COUNT(*) FROM imported_traffic_cameras")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(cameras: List<ImportedTrafficCameraEntity>)

    @Query("DELETE FROM imported_traffic_cameras")
    suspend fun deleteAll()

    @androidx.room.Transaction
    suspend fun upsertAll(cameras: List<ImportedTrafficCameraEntity>) {
        if (cameras.isNotEmpty()) {
            cameras.chunked(500).forEach { chunk ->
                insertAll(chunk)
            }
        }
    }

    @androidx.room.Transaction
    suspend fun replaceAll(cameras: List<ImportedTrafficCameraEntity>) {
        deleteAll()
        if (cameras.isNotEmpty()) {
            cameras.chunked(500).forEach { chunk ->
                insertAll(chunk)
            }
        }
    }
}


