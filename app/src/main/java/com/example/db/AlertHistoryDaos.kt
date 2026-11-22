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
