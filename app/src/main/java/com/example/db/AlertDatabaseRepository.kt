package com.example.db

import android.content.Context
import com.example.heatmap.AlertEncounterStore
import com.example.heatmap.SabreAlertHistoryStore
import com.example.lockout.LockoutStore
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.GeoLockoutRule
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreHistoricalAlert
import com.example.state.sanitizeFrequencyMhzForBand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Offline-first SQLite (Room) repository for RadarHUD's persistent alert history
 * (Uniden R8 + SABRE), permanent remembered Geofenced Auto-Mute Zones, and rejected suggestions.
 *
 * Full history is retained indefinitely so 7d, 30d, 90d, and All-time Heatmap filters
 * operate over complete local history without silent data expiration.
 */
class AlertDatabaseRepository(
    private val database: RadarAlertDatabase,
    private val appContext: Context? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val alertDao: AlertHistoryDao = database.alertHistoryDao()
    private val zoneDao: AutoMuteZoneDao = database.autoMuteZoneDao()
    private val rejectedDao: RejectedSuggestionDao = database.rejectedSuggestionDao()
    private val learnedRoadControlDao: LearnedRoadControlDao = database.learnedRoadControlDao()
    private val importedTrafficCameraDao: ImportedTrafficCameraDao = database.importedTrafficCameraDao()
    private val migrationMutex = Mutex()
    @Volatile private var migrationChecked = false
    @Volatile private var lastPruneAtMs = 0L
    @Volatile var cachedAutoMuteZones: List<AutoMuteZoneEntity> = emptyList()
        private set

    companion object {
        const val RETENTION_DAYS: Long = 30L
        val RETENTION_MS: Long = TimeUnit.DAYS.toMillis(RETENTION_DAYS)
        private const val PRUNE_THROTTLE_MS = 60L * 60L * 1_000L
        private const val MIGRATION_PREFS = "radarhud_room_migration"
        private const val KEY_LEGACY_MIGRATED_V1 = "legacy_datastore_migrated_v1"

        @Volatile
        private var singleton: AlertDatabaseRepository? = null

        fun getInstance(context: Context): AlertDatabaseRepository {
            return singleton ?: synchronized(this) {
                singleton ?: AlertDatabaseRepository(
                    database = RadarAlertDatabase.getInstance(context),
                    appContext = context.applicationContext
                ).also { singleton = it }
            }
        }

        fun cutoffFor(nowMs: Long): Long = (nowMs - RETENTION_MS).coerceAtLeast(0L)

        internal fun isValidCoordinate(lat: Double, lng: Double): Boolean {
            return lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0
        }
    }

    /** Full retained alert history (no automatic 30-day truncation). */
    val allAlertsFlow: Flow<List<AlertHistoryEntity>> = alertDao
        .observeAllAlerts()
        .distinctUntilChanged()

    val allRadarEncountersFlow: Flow<List<AlertEncounter>> = allAlertsFlow
        .map { rows ->
            rows.mapNotNull { it.toAlertEncounter() }
                .filter { it.band != RadarBand.UNKNOWN }
        }
        .distinctUntilChanged()

    val allSabreHistoryFlow: Flow<List<SabreHistoricalAlert>> = allAlertsFlow
        .map { rows -> rows.mapNotNull { it.toSabreHistoricalAlert() } }
        .distinctUntilChanged()

    /** Aliases preserved for existing callers; now expose full retained history. */
    val rollingAlertsFlow: Flow<List<AlertHistoryEntity>> = allAlertsFlow

    val rollingRadarEncountersFlow: Flow<List<AlertEncounter>> = allRadarEncountersFlow

    val rollingSabreHistoryFlow: Flow<List<SabreHistoricalAlert>> = allSabreHistoryFlow

    val autoMuteZonesFlow: Flow<List<AutoMuteZoneEntity>> = zoneDao
        .observeAllZones()
        .distinctUntilChanged()
        .onEach { cachedAutoMuteZones = it }

    val geoLockoutRulesFlow: Flow<List<GeoLockoutRule>> = autoMuteZonesFlow
        .map { zones -> zones.mapNotNull { it.toGeoLockoutRule() } }
        .distinctUntilChanged()

    val rejectedSuggestionsFlow: Flow<List<RejectedSuggestionEntity>> = rejectedDao
        .observeAllRejected()
        .distinctUntilChanged()

    /**
     * One-time non-destructive import of legacy DataStore radar encounters, SABRE history,
     * and GPS lockout rules into local SQLite. Preserves full history indefinitely.
     */
    suspend fun ensureInitializedAndMigrated(nowMs: Long = clock()) {
        if (!migrationChecked && appContext != null) {
            migrationMutex.withLock {
                if (!migrationChecked) {
                    withContext(Dispatchers.IO) {
                        val prefs = appContext.getSharedPreferences(MIGRATION_PREFS, Context.MODE_PRIVATE)
                        if (!prefs.getBoolean(KEY_LEGACY_MIGRATED_V1, false)) {
                            runCatching {
                                val legacyEncounters = runCatching {
                                    AlertEncounterStore(appContext).encountersFlow.first()
                                }.getOrDefault(emptyList())
                                val legacySabre = runCatching {
                                    SabreAlertHistoryStore(appContext).historyFlow.first()
                                }.getOrDefault(emptyList())
                                val legacyLockouts = runCatching {
                                    LockoutStore(appContext).lockoutsFlow.first()
                                }.getOrDefault(emptyList())

                                val importedAlerts = buildList {
                                    legacyEncounters.forEach { enc ->
                                        if (isValidCoordinate(enc.lat, enc.lng)) {
                                            add(AlertHistoryEntity.fromAlertEncounter(enc))
                                        }
                                    }
                                    legacySabre.forEach { sabre ->
                                        if (isValidCoordinate(sabre.lat, sabre.lng)) {
                                            add(AlertHistoryEntity.fromSabreHistoricalAlert(sabre))
                                        }
                                    }
                                }
                                if (importedAlerts.isNotEmpty()) {
                                    alertDao.upsertAlerts(importedAlerts)
                                }

                                val importedZones = legacyLockouts
                                    .filter { isValidCoordinate(it.lat, it.lng) }
                                    .map {
                                        AutoMuteZoneEntity.fromGeoLockoutRule(
                                            rule = it,
                                            origin = AutoMuteOrigin.LEGACY_MIGRATED
                                        )
                                    }
                                if (importedZones.isNotEmpty()) {
                                    zoneDao.upsertZones(importedZones)
                                }
                            }
                            prefs.edit().putBoolean(KEY_LEGACY_MIGRATED_V1, true).apply()
                        }
                    }
                    migrationChecked = true
                }
            }
        }
    }

    /**
     * Explicit opt-in prune for legacy callers/manual maintenance.
     * Automatic background expiration is disabled so 90d and All filters keep full history.
     */
    suspend fun pruneExpiredAlerts(nowMs: Long = clock(), force: Boolean = false): Int {
        if (!force && (nowMs - lastPruneAtMs) < PRUNE_THROTTLE_MS) return 0
        lastPruneAtMs = nowMs
        val cutoff = cutoffFor(nowMs)
        return withContext(Dispatchers.IO) {
            alertDao.deleteExpiredBefore(cutoff)
        }
    }

    private fun sanitizeEncounterForPersistence(encounter: AlertEncounter): AlertEncounter? {
        if (encounter.band == RadarBand.UNKNOWN) return null
        if (!isValidCoordinate(encounter.lat, encounter.lng)) return null
        if (encounter.isJunked || encounter.isBsmFlagged || encounter.isMovingFollowSource) return null
        val rawFreqMhz = encounter.frequencyMhz ?: Bogey.normalizeGhzToMhz(encounter.frequencyGhz)
        val validFreqMhz = sanitizeFrequencyMhzForBand(encounter.band, rawFreqMhz)
        val validFreqGhz = validFreqMhz?.let { Bogey.mhzToGhz(it) }
        return if (validFreqMhz == encounter.frequencyMhz && validFreqGhz == encounter.frequencyGhz) {
            encounter
        } else {
            encounter.copy(
                frequencyMhz = validFreqMhz,
                frequencyGhz = validFreqGhz
            )
        }
    }

    suspend fun recordRadarEncounter(encounter: AlertEncounter, nowMs: Long = clock()) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        val clean = sanitizeEncounterForPersistence(encounter) ?: return
        withContext(Dispatchers.IO) {
            alertDao.upsertAlert(AlertHistoryEntity.fromAlertEncounter(clean))
        }
    }

    suspend fun updateRadarEncounters(encounters: List<AlertEncounter>) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        if (encounters.isEmpty()) return
        val entities = encounters
            .mapNotNull { sanitizeEncounterForPersistence(it) }
            .map { AlertHistoryEntity.fromAlertEncounter(it) }
        if (entities.isEmpty()) return
        withContext(Dispatchers.IO) {
            alertDao.upsertAlerts(entities)
        }
    }

    suspend fun recordSabreAlerts(alerts: List<RoadAlert>, nowMs: Long = clock()): Boolean {
        return recordSabreAlertsDeltaCount(alerts, nowMs) > 0
    }

    internal suspend fun recordSabreAlertsDeltaCount(alerts: List<RoadAlert>, nowMs: Long = clock()): Int {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return 0
        }
        val valid = alerts.filter { isValidCoordinate(it.lat, it.lng) }
        if (valid.isEmpty()) return 0
        val upsertedCount = withContext(Dispatchers.IO) {
            val existing = alertDao.getAlertsBySourceSince(AlertSource.SABRE.name, 0L)
                .mapNotNull { it.toSabreHistoricalAlert() }
            val (_, changedRows) = SabreAlertHistoryStore.mergeIncomingAlertsDelta(
                existing = existing,
                incoming = valid,
                nowMs = nowMs
            )
            val entities = changedRows
                .filter { isValidCoordinate(it.lat, it.lng) }
                .map { AlertHistoryEntity.fromSabreHistoricalAlert(it) }
            if (entities.isNotEmpty()) {
                alertDao.upsertAlerts(entities)
            }
            entities.size
        }
        return upsertedCount
    }

    suspend fun deleteAlertById(alertId: String): Int {
        if (alertId.isBlank()) return 0
        return withContext(Dispatchers.IO) {
            alertDao.deleteAlertById(alertId)
        }
    }

    suspend fun deleteAlertsByIds(alertIds: List<String>): Int {
        val cleanIds = alertIds.filter { it.isNotBlank() }.distinct()
        if (cleanIds.isEmpty()) return 0
        return withContext(Dispatchers.IO) {
            var deleted = 0
            cleanIds.chunked(250).forEach { chunk ->
                deleted += alertDao.deleteAlertsByIds(chunk)
            }
            deleted
        }
    }

    suspend fun saveAutoMuteZone(zone: AutoMuteZoneEntity) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        if (!isValidCoordinate(zone.lat, zone.lng)) return
        withContext(Dispatchers.IO) {
            zoneDao.upsertZone(zone)
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun saveGeoLockoutRule(
        rule: GeoLockoutRule,
        origin: AutoMuteOrigin = if (rule.isAutoLearned) AutoMuteOrigin.SUGGESTION_ACCEPTED else AutoMuteOrigin.LIVE_LOCKOUT
    ) {
        saveAutoMuteZone(AutoMuteZoneEntity.fromGeoLockoutRule(rule, origin))
    }

    suspend fun toggleAutoMuteZone(zoneId: String) {
        withContext(Dispatchers.IO) {
            val existing = zoneDao.getById(zoneId) ?: return@withContext
            zoneDao.setZoneEnabled(zoneId, !existing.enabled)
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun setAutoMuteZoneEnabled(zoneId: String, enabled: Boolean) {
        withContext(Dispatchers.IO) {
            zoneDao.setZoneEnabled(zoneId, enabled)
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun updateAutoMuteZoneHeadingMatch(
        zoneId: String,
        matchHeading: Boolean,
        headingToleranceDeg: Double = 45.0
    ) {
        withContext(Dispatchers.IO) {
            zoneDao.updateZoneHeadingMatch(zoneId, matchHeading, headingToleranceDeg.coerceIn(15.0, 120.0))
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun updateAutoMuteZoneRadius(zoneId: String, radiusMeters: Double) {
        withContext(Dispatchers.IO) {
            zoneDao.updateZoneRadius(zoneId, radiusMeters.coerceIn(60.0, 800.0))
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun touchAutoMuteZoneMatched(zoneId: String, matchedAtMs: Long = clock()) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        withContext(Dispatchers.IO) {
            zoneDao.touchZoneMatched(zoneId, matchedAtMs)
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun markAutoMuteZoneMrcdConfirmed(
        zoneId: String,
        linkedCameraId: String?,
        matchedAtMs: Long = clock()
    ) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        withContext(Dispatchers.IO) {
            zoneDao.markZoneMrcdConfirmed(zoneId, linkedCameraId, matchedAtMs)
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun updateAutoMuteZoneSuppressCameraCallout(
        zoneId: String,
        suppressCameraCallout: Boolean
    ) {
        withContext(Dispatchers.IO) {
            zoneDao.updateZoneSuppressCameraCallout(zoneId, suppressCameraCallout)
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun deleteAutoMuteZone(zoneId: String) {
        withContext(Dispatchers.IO) {
            zoneDao.deleteZone(zoneId)
            cachedAutoMuteZones = zoneDao.getAllZones()
        }
    }

    suspend fun clearAllAutoMuteZones() {
        withContext(Dispatchers.IO) {
            zoneDao.deleteAll()
            cachedAutoMuteZones = emptyList()
        }
    }

    suspend fun rejectSuggestion(entity: RejectedSuggestionEntity) {
        withContext(Dispatchers.IO) {
            rejectedDao.upsertRejected(entity)
        }
    }

    suspend fun clearRejectedSuggestions() {
        withContext(Dispatchers.IO) {
            rejectedDao.deleteAll()
        }
    }

    suspend fun clearRadarAlerts() {
        withContext(Dispatchers.IO) {
            alertDao.deleteAllBySource(AlertSource.RADAR.name)
        }
    }

    suspend fun clearSabreAlerts() {
        withContext(Dispatchers.IO) {
            alertDao.deleteAllBySource(AlertSource.SABRE.name)
        }
    }

    suspend fun clearAllAlerts() {
        withContext(Dispatchers.IO) {
            alertDao.deleteAll()
        }
    }

    suspend fun getAllAlertsSnapshot(): List<AlertHistoryEntity> {
        return withContext(Dispatchers.IO) {
            alertDao.getAllAlerts()
        }
    }

    suspend fun getRollingAlertsSnapshot(nowMs: Long = clock()): List<AlertHistoryEntity> {
        return withContext(Dispatchers.IO) {
            alertDao.getAlertsSince(cutoffFor(nowMs))
        }
    }

    suspend fun getRadarEncountersSince(cutoffMs: Long): List<AlertEncounter> {
        return withContext(Dispatchers.IO) {
            alertDao.getAlertsSince(cutoffMs)
                .mapNotNull { it.toAlertEncounter() }
                .filter { it.band != RadarBand.UNKNOWN }
        }
    }

    suspend fun getAllZonesSnapshot(): List<AutoMuteZoneEntity> {
        return withContext(Dispatchers.IO) {
            zoneDao.getAllZones().also { cachedAutoMuteZones = it }
        }
    }

    suspend fun getAllRejectedSnapshot(): List<RejectedSuggestionEntity> {
        return withContext(Dispatchers.IO) {
            rejectedDao.getAllRejected()
        }
    }

    suspend fun upsertImportedRecords(
        alerts: List<AlertHistoryEntity>,
        zones: List<AutoMuteZoneEntity>,
        rejected: List<RejectedSuggestionEntity>
    ) {
        withContext(Dispatchers.IO) {
            if (alerts.isNotEmpty()) {
                alertDao.upsertAlerts(alerts.filter { isValidCoordinate(it.lat, it.lng) })
            }
            if (zones.isNotEmpty()) {
                zoneDao.upsertZones(zones.filter { isValidCoordinate(it.lat, it.lng) })
                cachedAutoMuteZones = zoneDao.getAllZones()
            }
            if (rejected.isNotEmpty()) {
                rejectedDao.upsertRejectedBatch(rejected)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Learned Road Controls (Personal Stop Signs & Traffic Lights)
    // -------------------------------------------------------------------------

    fun observeLearnedRoadControls(): Flow<List<LearnedRoadControlEntity>> =
        learnedRoadControlDao.observeAll().distinctUntilChanged()

    suspend fun getLearnedRoadControlsSnapshot(): List<LearnedRoadControlEntity> =
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.getAll()
        }

    suspend fun upsertLearnedRoadControl(entity: LearnedRoadControlEntity) {
        if (!isValidCoordinate(entity.latitude, entity.longitude)) return
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.upsert(entity)
        }
    }

    suspend fun updateRoadControlStatus(
        id: String,
        status: String,
        updatedAtMs: Long = clock()
    ) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.updateStatus(id, status, updatedAtMs)
        }
    }

    suspend fun updateRoadControlType(
        id: String,
        controlType: String,
        updatedAtMs: Long = clock()
    ) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.updateControlType(id, controlType, updatedAtMs)
        }
    }

    suspend fun deleteRoadControl(id: String) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.deleteById(id)
        }
    }

    suspend fun clearAllLearnedRoadControls() {
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.deleteAll()
        }
    }

    // -------------------------------------------------------------------------
    // User-Imported Traffic Cameras (GeoJSON / JSON / CSV)
    // -------------------------------------------------------------------------

    fun observeImportedCameras(): Flow<List<ImportedTrafficCameraEntity>> =
        importedTrafficCameraDao.observeAll().distinctUntilChanged()

    suspend fun replaceImportedCameras(cameras: List<ImportedTrafficCameraEntity>) {
        val valid = cameras.filter { isValidCoordinate(it.latitude, it.longitude) }
        withContext(Dispatchers.IO) {
            importedTrafficCameraDao.replaceAll(valid)
        }
    }

    suspend fun getImportedCameras(): List<ImportedTrafficCameraEntity> =
        withContext(Dispatchers.IO) {
            importedTrafficCameraDao.getAll()
        }

    suspend fun clearImportedCameras() {
        withContext(Dispatchers.IO) {
            importedTrafficCameraDao.deleteAll()
        }
    }
}

