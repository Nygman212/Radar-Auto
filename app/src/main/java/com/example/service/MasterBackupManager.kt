package com.example.service

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.room.withTransaction
import com.example.BuildConfig
import com.example.auto.CarHardwareSnoopLogger
import com.example.db.RadarAlertDatabase
import com.example.heatmap.encounterDataStore
import com.example.heatmap.sabreHistoryDataStore
import com.example.lockout.lockoutDataStore
import com.example.state.FavoriteDestinationsStore
import com.example.state.RadarAppState
import com.example.state.RecentDestinationsStore
import com.example.state.RoadControlType
import com.example.state.SettingsStore
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.state.VehicleProfileJsonCodec
import com.example.state.VehicleStripeStyle
import com.example.state.favoriteDestinationsDataStore
import com.example.state.radarSettingsDataStore
import com.example.state.recentDestinationsDataStore
import com.example.theme.CockpitThemePersistenceCodec
import com.example.theme.CockpitThemeRepository
import com.example.theme.CockpitThemeSpec
import com.example.theme.CockpitThemeState
import com.example.trip.TripSummaryStore
import com.example.trip.tripHistoryDataStore
import com.example.uniden.DetectorAdapterPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Summary returned by [MasterBackupManager.exportMasterBackup] and
 * [MasterBackupManager.restoreMasterBackup] detailing item counts and cross-package metadata.
 */
data class MasterBackupSummary(
    val manifest: MasterBackupManifest,
    val targetApplicationId: String = manifest.sourceApplicationId,
    val apiKeysTransferredCount: Int = 0,
    val filesDirEntriesCount: Int = 0,
    val importedTrafficCamerasCount: Int = 0,
    val rejectedSuggestionsCount: Int = 0
) {
    val crossPackageRestore: Boolean
        get() = manifest.sourceApplicationId.isNotBlank() &&
            targetApplicationId.isNotBlank() &&
            manifest.sourceApplicationId != targetApplicationId

    val vehiclesCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_VEHICLES] ?: 0

    val trafficCamerasCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_TRAFFIC_CAMERAS] ?: 0

    val osmRoadControlNodesCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_OSM_ROAD_CONTROL_NODES] ?: 0

    val learnedRoadControlsCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_LEARNED_ROAD_CONTROLS] ?: 0

    val alertHistoryCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_ALERT_HISTORY] ?: 0

    val lockoutZonesCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_LOCKOUT_ZONES] ?: 0

    val gpsLossZonesCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_GPS_LOSS_ZONES] ?: 0

    val breadcrumbsCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_BREADCRUMBS] ?: 0

    val performanceRunsCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_PERFORMANCE_RUNS] ?: 0

    val savedTripsCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_SAVED_TRIPS] ?: 0

    val favoritesCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_FAVORITES] ?: 0

    val customThemesCount: Int
        get() = manifest.countsSummary[MasterBackupCodec.COUNT_CUSTOM_THEMES] ?: 0
}

/**
 * Full-fidelity streaming Master App Backup & Restore engine operating strictly on `Dispatchers.IO`
 * with an `8 KB` streaming buffer, fail-closed staging validation, cross-package support,
 * transactional 9-table Room v7 restoration, 7-store DataStore hydration, 3-file SharedPreferences
 * restoration (excluding osmdroid path prefs), optional Keystore API key migration, and atomic
 * `filesDir` sidecar/theme/telemetry replacement.
 */
object MasterBackupManager {

    const val STREAM_BUFFER_BYTES: Int = 8 * 1024
    const val MAX_UNCOMPRESSED_RESTORE_BYTES: Long = 200L * 1024L * 1024L
    const val MAX_VAULT_MIGRATION_BYTES: Long = 1L * 1024L * 1024L
    const val ROOM_RESTORE_CHUNK_SIZE: Int = 500
    internal const val FILES_DIR_RESTORE_STAGE_PREFIX: String = ".mb_restore_"

    private const val STAGE_PARENT_DIR_NAME: String = "master_restore_stage"
    private const val CRASH_RING_BUFFER_FILE_NAME: String = "radarhud_crash_ring_buffer.json"
    private const val OSM_CAMERA_SYNC_REL_PATH: String = "camera_logs/osm_camera_sync.log"
    private const val THEMES_DIR_NAME: String = "themes"
    private const val TELEMETRY_LOGS_DIR_NAME: String = "telemetry_logs"
    private const val CAMERA_LOGS_DIR_NAME: String = "camera_logs"
    private const val OSM_CAMERA_SYNC_FILE_NAME: String = "osm_camera_sync.log"

    private const val DATASTORE_SETTINGS: String = "radar_hud_settings"
    private const val DATASTORE_FAVORITES: String = "radar_hud_favorite_destinations"
    private const val DATASTORE_RECENTS: String = "radar_hud_recent_destinations"
    private const val DATASTORE_TRIPS: String = "radar_trip_history"
    private const val DATASTORE_ENCOUNTERS: String = "radar_alert_encounters"
    private const val DATASTORE_SABRE_HISTORY: String = "sabre_alert_history"
    private const val DATASTORE_LOCKOUTS: String = "radar_geo_lockouts"

    private const val PREF_KEY_VEHICLE_PROFILES_JSON: String = "vehicle_profiles_json"
    private const val PREF_KEY_FORGOTTEN_VEHICLE_PRESET_IDS: String = "forgotten_vehicle_preset_ids"
    private const val PREF_KEY_GARAGE_INITIALIZED: String = "garage_initialized"
    private const val PREF_KEY_VEHICLE_AVATAR_MODEL: String = "vehicle_avatar_model"
    private const val PREF_KEY_VEHICLE_PAINT_COLOR: String = "vehicle_paint_color"
    private const val PREF_KEY_VEHICLE_STRIPE_STYLE: String = "vehicle_stripe_style"
    private const val PREF_KEY_INSTALLED_CUSTOM_THEMES_JSON: String = "installed_custom_themes_json"
    private const val PREF_KEY_FAVORITE_DESTINATIONS_JSON: String = "favorite_destinations_json"
    private const val PREF_KEY_TRIP_HISTORY_JSON: String = "trip_history_json"

    private const val SHARED_PREFS_ROOM_MIGRATION: String = "radarhud_room_migration"
    private const val SHARED_PREFS_ADAPTER_LEGACY_ALIAS: String = "radar_detector_adapter_prefs"
    private const val SHARED_PREFS_DB_MIGRATIONS_ALIAS: String = "radarhud_db_migrations"
    private const val EXCLUDED_OSMDROID_PREFS_NAME: String = "osmdroid_prefs"

    private const val ZIP_LOC_SIGNATURE: Int = 0x04034B50
    private const val ZIP_CEN_SIGNATURE: Int = 0x02014B50
    private const val ZIP_EOCD_SIGNATURE: Int = 0x06054B50
    private const val MAX_ZIP_ENTRIES: Int = 10_000

    private val CANONICAL_SHARED_PREFS_NAMES: List<String> = listOf(
        DetectorAdapterPrefs.PREFS_FILE_NAME,
        CarHardwareSnoopLogger.SNOOP_PREFS_NAME,
        SHARED_PREFS_ROOM_MIGRATION
    )

    private val OPTIONAL_ALIAS_SHARED_PREFS_NAMES: List<String> = listOf(
        SHARED_PREFS_ADAPTER_LEGACY_ALIAS,
        SHARED_PREFS_DB_MIGRATIONS_ALIAS
    )

    private val ALLOWED_SHARED_PREFS_RESTORE_NAMES: Set<String> =
        (CANONICAL_SHARED_PREFS_NAMES + OPTIONAL_ALIAS_SHARED_PREFS_NAMES).toSet()

    private val operationMutex = Mutex()

    @Volatile
    internal var databaseOverrideForTest: RadarAlertDatabase? = null

    fun defaultBackupFileName(nowMs: Long = System.currentTimeMillis()): String {
        val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return "RadarHUD_MasterBackup_${sdf.format(Date(nowMs))}.zip"
    }

    /**
     * Sweeps orphaned `.mb_restore_` directories under `context.filesDir` (and any leftover
     * `cacheDir/master_restore_stage` scratch tree) on `Dispatchers.IO` under [operationMutex].
     */
    suspend fun sweepOrphanedRestoreStagesOnStartup(context: Context): Int =
        withContext(Dispatchers.IO) {
            operationMutex.withLock {
                val appContext = resolveAppContext(context)
                runCatching {
                    val cacheStageRoot = File(appContext.cacheDir, STAGE_PARENT_DIR_NAME)
                    if (cacheStageRoot.exists() || Files.isSymbolicLink(cacheStageRoot.toPath())) {
                        deleteStageEntryNoFollow(cacheStageRoot)
                    }
                }
                sweepOrphanedFilesDirRestoreStages(filesDir = appContext.filesDir)
            }
        }

    /**
     * Streams a complete Master Backup `.zip` archive to [outputStream] on `Dispatchers.IO`.
     */
    suspend fun exportMasterBackup(
        context: Context,
        outputStream: OutputStream,
        includeApiKeys: Boolean = true
    ): Result<MasterBackupSummary> = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                val appContext = resolveAppContext(context)
                sweepOrphanedFilesDirRestoreStages(filesDir = appContext.filesDir)
                SettingsStore.flushPendingLastSeenAaViewport(appContext)

                val dataStoreEntries = collectAllDataStores(appContext)
                val sharedPrefsEntries = collectAllowedSharedPreferences(appContext)
                val db = resolveDatabase(appContext)
                val roomSnapshot = collectRoomSnapshot(db)

                val snapshottedCounts = deriveSnapshottedDataStoreCounts(
                    dataStoreEntries = dataStoreEntries,
                    activeProfileId = RadarAppState.activeVehicleProfile.value.id
                )
                val osmNodesFile = File(
                    appContext.filesDir,
                    RoadControlLearningEngine.OSM_ROAD_CONTROLS_CACHE_FILENAME
                )
                val osmRoadControlNodesCount =
                    RoadControlLearningEngine.countPersistedExternalNodes(osmNodesFile)

                val countsSummary = LinkedHashMap<String, Int>(12).apply {
                    put(MasterBackupCodec.COUNT_VEHICLES, snapshottedCounts.vehiclesCount)
                    put(MasterBackupCodec.COUNT_TRAFFIC_CAMERAS, roomSnapshot.trafficCameras.size)
                    put(MasterBackupCodec.COUNT_OSM_ROAD_CONTROL_NODES, osmRoadControlNodesCount)
                    put(MasterBackupCodec.COUNT_LEARNED_ROAD_CONTROLS, roomSnapshot.learnedRoadControls.size)
                    put(MasterBackupCodec.COUNT_ALERT_HISTORY, roomSnapshot.alertHistory.size)
                    put(MasterBackupCodec.COUNT_LOCKOUT_ZONES, roomSnapshot.autoMuteZones.size)
                    put(MasterBackupCodec.COUNT_GPS_LOSS_ZONES, roomSnapshot.gpsLossMuteZones.size)
                    put(MasterBackupCodec.COUNT_BREADCRUMBS, roomSnapshot.routeBreadcrumbs.size)
                    put(MasterBackupCodec.COUNT_PERFORMANCE_RUNS, roomSnapshot.performanceRuns.size)
                    put(MasterBackupCodec.COUNT_SAVED_TRIPS, snapshottedCounts.savedTripsCount)
                    put(MasterBackupCodec.COUNT_FAVORITES, snapshottedCounts.favoritesCount)
                    put(MasterBackupCodec.COUNT_CUSTOM_THEMES, snapshottedCounts.customThemesCount)
                }

                val sourceAppId = resolveApplicationId(appContext)
                val manifest = MasterBackupManifest(
                    schemaId = MasterBackupCodec.SCHEMA_ID,
                    schemaVersion = MasterBackupCodec.SCHEMA_VERSION,
                    exportedAtMs = System.currentTimeMillis(),
                    sourceApplicationId = sourceAppId,
                    versionCode = BuildConfig.VERSION_CODE,
                    versionName = BuildConfig.VERSION_NAME,
                    includesApiKeys = includeApiKeys,
                    countsSummary = countsSummary
                )

                val vaultPayloadJson: String? = if (includeApiKeys) {
                    ApiKeyVault.ensureInitialized(appContext)
                    ApiKeyVault.exportMigrationPayloadJson()
                } else {
                    null
                }
                val exportedApiKeysCount = if (includeApiKeys) {
                    countConfiguredVaultKeys()
                } else {
                    0
                }

                val filesToStream = collectEligibleFilesDirEntries(appContext.filesDir)
                val ioBuffer = ByteArray(STREAM_BUFFER_BYTES)

                ZipOutputStream(BufferedOutputStream(NonClosingOutputStream(outputStream), STREAM_BUFFER_BYTES)).use { zos ->
                    // 1. manifest.json
                    writeTextZipEntry(zos, MasterBackupCodec.ENTRY_MANIFEST) { writer ->
                        MasterBackupCodec.writeManifest(writer, manifest)
                    }

                    // 2. datastores.json
                    writeTextZipEntry(zos, MasterBackupCodec.ENTRY_DATASTORES) { writer ->
                        MasterBackupCodec.writeNamedStoreMap(writer, dataStoreEntries)
                    }

                    // 3. shared_prefs.json
                    writeTextZipEntry(zos, MasterBackupCodec.ENTRY_SHARED_PREFS) { writer ->
                        MasterBackupCodec.writeNamedStoreMap(writer, sharedPrefsEntries)
                    }

                    // 4. room_v7_full.json (streamed directly to zip entry)
                    writeTextZipEntry(zos, MasterBackupCodec.ENTRY_ROOM_V7_FULL) { writer ->
                        MasterBackupCodec.writeRoomSnapshot(writer, roomSnapshot)
                    }

                    // 5. Optional vault_migration.json
                    if (vaultPayloadJson != null) {
                        writeTextZipEntry(zos, MasterBackupCodec.ENTRY_VAULT_MIGRATION) { writer ->
                            writer.write(vaultPayloadJson)
                            writer.flush()
                        }
                    }

                    // 6. files_dir/<relPath> streamed with 8 KB buffer
                    for ((relPath, sourceFile) in filesToStream) {
                        if (!sourceFile.isFile) continue
                        val zipEntryName = MasterBackupCodec.FILES_DIR_PREFIX + relPath
                        zos.putNextEntry(ZipEntry(zipEntryName))
                        FileInputStream(sourceFile).use { fis ->
                            while (true) {
                                val read = fis.read(ioBuffer)
                                if (read <= 0) break
                                zos.write(ioBuffer, 0, read)
                            }
                        }
                        zos.closeEntry()
                    }
                    zos.finish()
                    zos.flush()
                }
                outputStream.flush()

                Result.success(
                    MasterBackupSummary(
                        manifest = manifest,
                        targetApplicationId = sourceAppId,
                        apiKeysTransferredCount = exportedApiKeysCount,
                        filesDirEntriesCount = filesToStream.size,
                        importedTrafficCamerasCount = roomSnapshot.importedTrafficCameras.size,
                        rejectedSuggestionsCount = roomSnapshot.rejectedSuggestions.size
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                Result.failure(err)
            }
        }
    }

    /**
     * Validates and restores a Master Backup `.zip` archive from [inputStream] on `Dispatchers.IO`.
     * Fails closed during temporary staging before mutating any live database, DataStore,
     * SharedPreferences, Keystore vault, or `filesDir` files.
     */
    suspend fun restoreMasterBackup(
        context: Context,
        inputStream: InputStream,
        restoreApiKeysIfPresent: Boolean = true
    ): Result<MasterBackupSummary> = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val appContext = resolveAppContext(context)
            val stageRootParent = File(appContext.cacheDir, STAGE_PARENT_DIR_NAME)
            val stageDir = File(stageRootParent, "stage_${UUID.randomUUID()}")
            val filesStageDirName = "${FILES_DIR_RESTORE_STAGE_PREFIX}${UUID.randomUUID()}"
            val filesStageDir = File(appContext.filesDir, filesStageDirName)
            try {
                sweepOrphanedFilesDirRestoreStages(
                    filesDir = appContext.filesDir,
                    activeStageDirName = filesStageDirName
                )
                if (!appContext.filesDir.exists() && !appContext.filesDir.mkdirs() && !appContext.filesDir.isDirectory) {
                    throw IllegalStateException("Unable to access application filesDir for restore staging.")
                }
                if (stageDir.exists()) {
                    stageDir.deleteRecursively()
                }
                if (!stageDir.mkdirs() && !stageDir.isDirectory) {
                    throw IllegalStateException("Unable to create restore staging directory.")
                }
                if (filesStageDir.exists() || Files.isSymbolicLink(filesStageDir.toPath())) {
                    deleteStageEntryNoFollow(filesStageDir)
                }
                if (!filesStageDir.mkdirs() && !filesStageDir.isDirectory) {
                    throw IllegalStateException("Unable to create filesDir restore staging directory.")
                }

                // Phase 1: Stream & validate .zip into isolated staging dirs (fail closed)
                val staged = stageAndValidateBackupArchive(
                    appContext = appContext,
                    inputStream = inputStream,
                    stageDir = stageDir,
                    filesStageDir = filesStageDir,
                    restoreApiKeysIfPresent = restoreApiKeysIfPresent
                )

                // Phase 2.1: Install staged filesDir entries FIRST, then prune stale unreferenced files SECOND
                val restoredFilesCount = commitStagedFilesDirContent(
                    filesDir = appContext.filesDir,
                    stagedFilesDirRoot = staged.stagedFilesDir
                )

                // Phase 2.2: Transactional clear + 500-row chunked insert across all 9 Room v7 tables
                val db = resolveDatabase(appContext)
                val safeAutoMuteZones = MasterBackupCodec.sanitizeAutoMuteZonesForRestore(
                    staged.roomSnapshot.autoMuteZones
                )
                db.withTransaction {
                    db.alertHistoryDao().deleteAll()
                    db.autoMuteZoneDao().deleteAll()
                    db.rejectedSuggestionDao().deleteAll()
                    db.routeBreadcrumbDao().deleteAll()
                    db.trafficCameraDao().deleteAll()
                    db.gpsLossMuteZoneDao().deleteAll()
                    db.performanceRunDao().deleteAll()
                    db.learnedRoadControlDao().deleteAll()
                    db.importedTrafficCameraDao().deleteAll()

                    staged.roomSnapshot.alertHistory
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.alertHistoryDao().upsertAlerts(it) }

                    safeAutoMuteZones
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.autoMuteZoneDao().upsertZones(it) }

                    staged.roomSnapshot.rejectedSuggestions
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.rejectedSuggestionDao().upsertRejectedBatch(it) }

                    staged.roomSnapshot.routeBreadcrumbs
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.routeBreadcrumbDao().insertSegments(it) }

                    staged.roomSnapshot.trafficCameras
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.trafficCameraDao().upsertCameras(it) }

                    staged.roomSnapshot.gpsLossMuteZones
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.gpsLossMuteZoneDao().upsertZones(it) }

                    staged.roomSnapshot.performanceRuns
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.performanceRunDao().insertRuns(it) }

                    staged.roomSnapshot.learnedRoadControls
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.learnedRoadControlDao().upsertAll(it) }

                    staged.roomSnapshot.importedTrafficCameras
                        .chunked(ROOM_RESTORE_CHUNK_SIZE)
                        .forEach { db.importedTrafficCameraDao().insertAll(it) }
                }

                // Phase 2.3: Restore all 7 DataStore<Preferences>, 3 SharedPreferences, and optional API Key Vault
                restoreAllDataStores(appContext, staged.dataStoreEntries)
                restoreAllowedSharedPreferences(appContext, staged.sharedPrefsEntries)

                val restoredApiKeysCount = if (restoreApiKeysIfPresent && staged.vaultPayloadJson != null) {
                    ApiKeyVault.ensureInitialized(appContext)
                    ApiKeyVault.restoreMigrationPayloadJson(staged.vaultPayloadJson)
                } else {
                    0
                }

                // Phase 2.4: Rehydrate RadarAppState across Settings, Favorites, Recents, Trips, Themes, & Road Controls
                val settingsStore = SettingsStore(appContext)
                settingsStore.flushPendingViewportAndRehydrateAfterRestore()

                val restoredFavorites = FavoriteDestinationsStore(appContext).favoriteDestinationsFlow.first()
                RadarAppState.updateFavoriteDestinations(restoredFavorites)

                val restoredRecents = RecentDestinationsStore(appContext).recentDestinationsFlow.first()
                RadarAppState.updateRecentDestinations(restoredRecents)

                val restoredTrips = TripSummaryStore(appContext).tripHistoryFlow.first()

                val hydratedThemeState = CockpitThemeRepository(appContext, settingsStore).hydrate()

                val restoredOsmFile = File(
                    appContext.filesDir,
                    RoadControlLearningEngine.OSM_ROAD_CONTROLS_CACHE_FILENAME
                )
                val restoredNodesOrNull =
                    RoadControlLearningEngine.loadPersistedExternalNodesOrNull(restoredOsmFile)
                if (restoredNodesOrNull != null) {
                    rehydrateOsmRoadControlsInMemory(appContext, restoredNodesOrNull)
                }

                RadarAppState.updateGpsLossZones(
                    staged.roomSnapshot.gpsLossMuteZones.map { it.toModel() }
                )
                val roadControlPartition = RoadControlLearningEngine.partitionManualRoadControlOverrides(
                    staged.roomSnapshot.learnedRoadControls
                )
                val restoredLearnedModels = buildList(
                    roadControlPartition.activeOverrides.size + roadControlPartition.tombstones.size
                ) {
                    for (entity in roadControlPartition.activeOverrides) {
                        add(RoadControlLearningEngine.toDomainModel(entity))
                    }
                    for (entity in roadControlPartition.tombstones) {
                        add(RoadControlLearningEngine.toDomainModel(entity))
                    }
                }
                RadarAppState.updateLearnedRoadControls(restoredLearnedModels)

                RadarAppState.updateTrafficCameras(
                    staged.roomSnapshot.trafficCameras.map { it.toModel() }
                )

                val restoreNowMs = System.currentTimeMillis()
                val renderedBreadcrumbs = RouteBreadcrumbRepository.aggregateSegments(
                    entities = staged.roomSnapshot.routeBreadcrumbs,
                    nowMs = restoreNowMs
                )
                val activeBreadcrumbCount = staged.roomSnapshot.routeBreadcrumbs.count {
                    it.recordedAtMs >= restoreNowMs - RouteBreadcrumbRepository.RETENTION_MS
                }
                RadarAppState.updateBreadcrumbs7Day(
                    segments = renderedBreadcrumbs,
                    rawCount = activeBreadcrumbCount
                )

                runCatching {
                    val restoredRunModels = staged.roomSnapshot.performanceRuns.mapNotNull { it.toModel() }
                    if (restoredRunModels.isEmpty()) {
                        RadarAppState.updatePerformanceSummary(com.example.state.PerformanceSummaryState())
                    } else {
                        val lastTripId = settingsStore.getLastPerformanceTripSessionId()
                        val perfEngine = PerformanceTelemetryEngine().apply {
                            setUseMetricUnits(RadarAppState.settings.value.useMetricUnits)
                            seedPersistedRuns(
                                runs = restoredRunModels,
                                lastTripSessionId = lastTripId,
                                holdAsLastTrip = true
                            )
                        }
                        RadarAppState.updatePerformanceSummary(perfEngine.buildSummary())
                    }
                }

                runCatching {
                    val (trip1, trip2) = settingsStore.getPersistedTelemetryBuckets()
                    RadarAppState.seedPersistedTelemetryBuckets(trip1 = trip1, trip2 = trip2)
                }

                runCatching {
                    val telemetryRepo = TelemetryLogRepository(appContext)
                    try {
                        RadarAppState.updateTelemetryLogStorageStats(telemetryRepo.refreshStatsSync())
                    } finally {
                        telemetryRepo.shutdown()
                    }
                }

                val targetAppId = resolveApplicationId(appContext)
                val effectiveCounts = LinkedHashMap(staged.manifest.countsSummary).apply {
                    put(
                        MasterBackupCodec.COUNT_VEHICLES,
                        RadarAppState.vehicleProfiles.value.size
                    )
                    put(
                        MasterBackupCodec.COUNT_TRAFFIC_CAMERAS,
                        staged.roomSnapshot.trafficCameras.size
                    )
                    put(
                        MasterBackupCodec.COUNT_OSM_ROAD_CONTROL_NODES,
                        restoredNodesOrNull?.size ?: 0
                    )
                    put(
                        MasterBackupCodec.COUNT_LEARNED_ROAD_CONTROLS,
                        staged.roomSnapshot.learnedRoadControls.size
                    )
                    put(
                        MasterBackupCodec.COUNT_ALERT_HISTORY,
                        staged.roomSnapshot.alertHistory.size
                    )
                    put(
                        MasterBackupCodec.COUNT_LOCKOUT_ZONES,
                        safeAutoMuteZones.size
                    )
                    put(
                        MasterBackupCodec.COUNT_GPS_LOSS_ZONES,
                        staged.roomSnapshot.gpsLossMuteZones.size
                    )
                    put(
                        MasterBackupCodec.COUNT_BREADCRUMBS,
                        staged.roomSnapshot.routeBreadcrumbs.size
                    )
                    put(
                        MasterBackupCodec.COUNT_PERFORMANCE_RUNS,
                        staged.roomSnapshot.performanceRuns.size
                    )
                    put(
                        MasterBackupCodec.COUNT_SAVED_TRIPS,
                        restoredTrips.size
                    )
                    put(
                        MasterBackupCodec.COUNT_FAVORITES,
                        restoredFavorites.size
                    )
                    put(
                        MasterBackupCodec.COUNT_CUSTOM_THEMES,
                        hydratedThemeState.customThemes.size
                    )
                }

                Result.success(
                    MasterBackupSummary(
                        manifest = staged.manifest.copy(countsSummary = effectiveCounts),
                        targetApplicationId = targetAppId,
                        apiKeysTransferredCount = restoredApiKeysCount,
                        filesDirEntriesCount = restoredFilesCount,
                        importedTrafficCamerasCount = staged.roomSnapshot.importedTrafficCameras.size,
                        rejectedSuggestionsCount = staged.roomSnapshot.rejectedSuggestions.size
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                Result.failure(err)
            } finally {
                runCatching { deleteStageEntryNoFollow(filesStageDir) }
                runCatching { stageDir.deleteRecursively() }
                runCatching {
                    val remaining = stageRootParent.listFiles()
                    if (remaining != null && remaining.isEmpty()) {
                        stageRootParent.delete()
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal Staging & Archive Validation (Fail-Closed)
    // -------------------------------------------------------------------------

    private data class StagedRestorePayload(
        val manifest: MasterBackupManifest,
        val dataStoreEntries: Map<String, List<TypedPrefEntry>>,
        val sharedPrefsEntries: Map<String, List<TypedPrefEntry>>,
        val roomSnapshot: RoomV7BackupSnapshot,
        val vaultPayloadJson: String?,
        val stagedFilesDir: File
    )

    private fun stageAndValidateBackupArchive(
        appContext: Context,
        inputStream: InputStream,
        stageDir: File,
        filesStageDir: File,
        restoreApiKeysIfPresent: Boolean
    ): StagedRestorePayload {
        val archiveFile = File(stageDir, "_incoming_backup.zip")
        val contentDir = File(stageDir, "content")
        if (!contentDir.mkdirs() && !contentDir.isDirectory) {
            throw IllegalStateException("Unable to create restore content staging directory.")
        }
        if (Files.isSymbolicLink(filesStageDir.toPath())) {
            throw IllegalArgumentException("Symbolic link detected at filesDir staging root.")
        }

        val ioBuffer = ByteArray(STREAM_BUFFER_BYTES)
        var compressedBytes = 0L
        FileOutputStream(archiveFile).use { fos ->
            BufferedOutputStream(fos, STREAM_BUFFER_BYTES).use { bos ->
                while (true) {
                    val read = inputStream.read(ioBuffer)
                    if (read <= 0) break
                    compressedBytes += read.toLong()
                    if (compressedBytes > MAX_UNCOMPRESSED_RESTORE_BYTES) {
                        throw IllegalArgumentException(
                            "Backup archive exceeds the 200 MB maximum size cap."
                        )
                    }
                    bos.write(ioBuffer, 0, read)
                }
                bos.flush()
            }
        }
        require(compressedBytes >= 22L) {
            "Backup archive is empty or truncated."
        }

        // Inspect ZIP magic + Central Directory headers for ZIP64 sentinels, symlinks, allowlist, & traversal
        validateZipCentralDirectoryNoSymlinksOrTraversal(archiveFile)

        val canonicalContentRoot = contentDir.canonicalPath
        val canonicalFilesStageRoot = filesStageDir.canonicalPath
        var totalUncompressedBytes = 0L
        var entryCount = 0

        ZipInputStream(BufferedInputStream(FileInputStream(archiveFile), STREAM_BUFFER_BYTES)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                require(entryCount <= MAX_ZIP_ENTRIES) {
                    "Backup archive exceeds maximum permitted entry count ($MAX_ZIP_ENTRIES)."
                }

                val rawName = entry.name
                if (entry.isDirectory) {
                    val trimmedDir = if (rawName.endsWith("/")) rawName.dropLast(1) else rawName
                    val cleanDir = if (trimmedDir.isEmpty()) {
                        null
                    } else {
                        MasterBackupCodec.sanitizeArchiveSubpath(trimmedDir)
                    }
                    if (cleanDir == null) {
                        throw IllegalArgumentException("Backup archive contains unsafe directory entry '$rawName'.")
                    }
                    validateAllowedArchiveDirectoryPath(cleanDir)
                    zis.closeEntry()
                    continue
                }

                val cleanPath = MasterBackupCodec.sanitizeArchiveSubpath(rawName)
                    ?: throw IllegalArgumentException("Backup archive contains unsafe entry path '$rawName'.")

                validateAllowedArchiveEntryPath(cleanPath)

                val isFilesDirEntry = cleanPath.startsWith(MasterBackupCodec.FILES_DIR_PREFIX)
                val outFile = if (isFilesDirEntry) {
                    val relFilesPath = cleanPath.removePrefix(MasterBackupCodec.FILES_DIR_PREFIX)
                    File(filesStageDir, relFilesPath)
                } else {
                    File(contentDir, cleanPath)
                }
                val expectedCanonicalRoot = if (isFilesDirEntry) {
                    canonicalFilesStageRoot
                } else {
                    canonicalContentRoot
                }
                val stageBoundary = if (isFilesDirEntry) filesStageDir else contentDir

                val outCanonical = outFile.canonicalPath
                if (!outCanonical.startsWith(expectedCanonicalRoot + File.separator)) {
                    throw IllegalArgumentException("Archive entry '$rawName' escaped staging directory.")
                }
                outFile.parentFile?.let { parent ->
                    if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                        throw IllegalStateException("Unable to create parent directory for '$cleanPath'.")
                    }
                    var cursor: File? = parent
                    while (cursor != null && cursor != stageBoundary) {
                        if (Files.isSymbolicLink(cursor.toPath())) {
                            throw IllegalArgumentException("Symbolic link parent detected for '$cleanPath'.")
                        }
                        cursor = cursor.parentFile
                    }
                }

                FileOutputStream(outFile).use { fos ->
                    val bos = BufferedOutputStream(fos, STREAM_BUFFER_BYTES)
                    while (true) {
                        val read = zis.read(ioBuffer)
                        if (read <= 0) break
                        totalUncompressedBytes += read.toLong()
                        if (totalUncompressedBytes > MAX_UNCOMPRESSED_RESTORE_BYTES) {
                            throw IllegalArgumentException(
                                "Backup archive exceeds the 200 MB maximum uncompressed cap."
                            )
                        }
                        bos.write(ioBuffer, 0, read)
                    }
                    bos.flush()
                    fos.flush()
                    if (isFilesDirEntry) {
                        runCatching { fos.fd.sync() }
                    }
                }
                zis.closeEntry()

                if (Files.isSymbolicLink(outFile.toPath())) {
                    throw IllegalArgumentException("Symbolic link detected after extracting '$cleanPath'.")
                }
            }
        }

        // Remove raw compressed copy now that validated extraction succeeded
        runCatching { archiveFile.delete() }

        val manifestFile = File(contentDir, MasterBackupCodec.ENTRY_MANIFEST)
        require(manifestFile.isFile) {
            "Archive is not a RadarHUD Master Backup (missing ${MasterBackupCodec.ENTRY_MANIFEST})."
        }
        val dataStoresFile = File(contentDir, MasterBackupCodec.ENTRY_DATASTORES)
        require(dataStoresFile.isFile) {
            "Master Backup archive is incomplete (missing ${MasterBackupCodec.ENTRY_DATASTORES})."
        }
        val sharedPrefsFile = File(contentDir, MasterBackupCodec.ENTRY_SHARED_PREFS)
        require(sharedPrefsFile.isFile) {
            "Master Backup archive is incomplete (missing ${MasterBackupCodec.ENTRY_SHARED_PREFS})."
        }
        val roomFile = File(contentDir, MasterBackupCodec.ENTRY_ROOM_V7_FULL)
        require(roomFile.isFile) {
            "Master Backup archive is incomplete (missing ${MasterBackupCodec.ENTRY_ROOM_V7_FULL})."
        }

        val manifest = try {
            BufferedReader(
                InputStreamReader(FileInputStream(manifestFile), StandardCharsets.UTF_8),
                STREAM_BUFFER_BYTES
            ).use { reader ->
                val parsed = MasterBackupCodec.readManifest(reader)
                MasterBackupCodec.validateManifestForRestore(
                    manifest = parsed,
                    targetApplicationId = resolveApplicationId(appContext)
                )
            }
        } finally {
            runCatching { manifestFile.delete() }
        }

        val dataStoreEntries = try {
            BufferedReader(
                InputStreamReader(FileInputStream(dataStoresFile), StandardCharsets.UTF_8),
                STREAM_BUFFER_BYTES
            ).use { reader ->
                MasterBackupCodec.readNamedStoreMap(reader)
            }
        } finally {
            runCatching { dataStoresFile.delete() }
        }

        val rawSharedPrefsEntries = try {
            BufferedReader(
                InputStreamReader(FileInputStream(sharedPrefsFile), StandardCharsets.UTF_8),
                STREAM_BUFFER_BYTES
            ).use { reader ->
                MasterBackupCodec.readNamedStoreMap(reader)
            }
        } finally {
            runCatching { sharedPrefsFile.delete() }
        }
        val filteredSharedPrefsEntries = LinkedHashMap<String, List<TypedPrefEntry>>()
        for ((prefsName, list) in rawSharedPrefsEntries) {
            if (isExcludedSharedPrefsName(prefsName)) continue
            if (prefsName in ALLOWED_SHARED_PREFS_RESTORE_NAMES) {
                filteredSharedPrefsEntries[prefsName] = list
            }
        }

        val roomSnapshot = try {
            BufferedReader(
                InputStreamReader(FileInputStream(roomFile), StandardCharsets.UTF_8),
                STREAM_BUFFER_BYTES
            ).use { reader ->
                MasterBackupCodec.readRoomSnapshot(reader)
            }
        } finally {
            runCatching { roomFile.delete() }
        }

        val vaultFile = File(contentDir, MasterBackupCodec.ENTRY_VAULT_MIGRATION)
        val vaultJson = try {
            if (restoreApiKeysIfPresent && vaultFile.isFile) {
                require(vaultFile.length() <= MAX_VAULT_MIGRATION_BYTES) {
                    "${MasterBackupCodec.ENTRY_VAULT_MIGRATION} exceeds the 1 MB maximum size cap."
                }
                val text = vaultFile.readText(StandardCharsets.UTF_8).trim()
                require(text.startsWith("{") && text.endsWith("}")) {
                    "Corrupt ${MasterBackupCodec.ENTRY_VAULT_MIGRATION} payload in backup archive."
                }
                text
            } else {
                null
            }
        } finally {
            if (vaultFile.exists()) {
                runCatching { vaultFile.delete() }
            }
        }

        return StagedRestorePayload(
            manifest = manifest,
            dataStoreEntries = dataStoreEntries,
            sharedPrefsEntries = filteredSharedPrefsEntries,
            roomSnapshot = roomSnapshot,
            vaultPayloadJson = vaultJson,
            stagedFilesDir = filesStageDir
        )
    }

    private fun validateAllowedArchiveEntryPath(cleanPath: String) {
        when {
            cleanPath == MasterBackupCodec.ENTRY_MANIFEST -> return
            cleanPath == MasterBackupCodec.ENTRY_DATASTORES -> return
            cleanPath == MasterBackupCodec.ENTRY_SHARED_PREFS -> return
            cleanPath == MasterBackupCodec.ENTRY_ROOM_V7_FULL -> return
            cleanPath == MasterBackupCodec.ENTRY_VAULT_MIGRATION -> return
            cleanPath.startsWith(MasterBackupCodec.FILES_DIR_PREFIX) -> {
                val rel = cleanPath.removePrefix(MasterBackupCodec.FILES_DIR_PREFIX)
                require(MasterBackupCodec.isAllowedFilesDirRelativePath(rel)) {
                    "Disallowed files_dir entry path '$cleanPath' in backup archive."
                }
            }
            else -> throw IllegalArgumentException(
                "Unexpected entry '$cleanPath' in RadarHUD Master Backup archive."
            )
        }
    }

    private fun validateAllowedArchiveDirectoryPath(cleanDirPath: String) {
        require(!cleanDirPath.endsWith(".tmp", ignoreCase = true)) {
            "Disallowed temporary directory entry '$cleanDirPath' in backup archive."
        }
        val allowed = cleanDirPath == "files_dir" ||
            cleanDirPath == "files_dir/$THEMES_DIR_NAME" ||
            cleanDirPath.startsWith("files_dir/$THEMES_DIR_NAME/") ||
            cleanDirPath == "files_dir/$TELEMETRY_LOGS_DIR_NAME" ||
            cleanDirPath.startsWith("files_dir/$TELEMETRY_LOGS_DIR_NAME/") ||
            cleanDirPath == "files_dir/$CAMERA_LOGS_DIR_NAME"
        require(allowed) {
            "Unexpected directory entry '$cleanDirPath' in RadarHUD Master Backup archive."
        }
    }

    internal fun validateZipCentralDirectoryNoSymlinksOrTraversal(archiveFile: File) {
        RandomAccessFile(archiveFile, "r").use { raf ->
            val fileLen = raf.length()
            require(fileLen >= 22L) { "Backup archive is too small to be a valid .zip file." }

            raf.seek(0L)
            val magic = readLittleEndianInt(raf)
            require(magic == ZIP_LOC_SIGNATURE || magic == ZIP_EOCD_SIGNATURE) {
                "Selected file is not a valid .zip archive."
            }

            val tailLen = minOf(fileLen, 65_557L).toInt()
            val tailStart = fileLen - tailLen.toLong()
            val tail = ByteArray(tailLen)
            raf.seek(tailStart)
            raf.readFully(tail)

            var eocdIdx = -1
            for (i in (tailLen - 22) downTo 0) {
                if (littleEndianInt(tail, i) == ZIP_EOCD_SIGNATURE) {
                    val commentLen = littleEndianUInt16(tail, i + 20)
                    if (i + 22 + commentLen == tailLen || eocdIdx == -1) {
                        eocdIdx = i
                        if (i + 22 + commentLen == tailLen) break
                    }
                }
            }
            require(eocdIdx >= 0) {
                "Corrupt .zip archive: missing End of Central Directory record."
            }

            val diskEntries = littleEndianUInt16(tail, eocdIdx + 8)
            val totalEntries = littleEndianUInt16(tail, eocdIdx + 10)
            val cdSize = littleEndianUInt32(tail, eocdIdx + 12)
            val cdOffset = littleEndianUInt32(tail, eocdIdx + 16)
            val eocdAbsOffset = tailStart + eocdIdx.toLong()

            require(
                diskEntries != 0xFFFF &&
                    totalEntries != 0xFFFF &&
                    cdSize != 0xFFFF_FFFFL &&
                    cdOffset != 0xFFFF_FFFFL
            ) {
                "ZIP64 archives are not supported for RadarHUD Master Backup restore."
            }
            require(totalEntries <= MAX_ZIP_ENTRIES) {
                "Backup archive exceeds maximum entry count ($MAX_ZIP_ENTRIES)."
            }
            require(cdOffset >= 0L && cdSize >= 0L && cdOffset + cdSize <= eocdAbsOffset) {
                "Corrupt .zip Central Directory offsets."
            }

            raf.seek(cdOffset)
            var consumed = 0L
            val hdr = ByteArray(46)
            var nameBuffer = ByteArray(256)
            var seenEntries = 0
            while (consumed + 46L <= cdSize) {
                seenEntries++
                require(seenEntries <= MAX_ZIP_ENTRIES) {
                    "Backup archive exceeds maximum entry count ($MAX_ZIP_ENTRIES)."
                }
                raf.readFully(hdr)
                val cenSig = littleEndianInt(hdr, 0)
                require(cenSig == ZIP_CEN_SIGNATURE) {
                    "Corrupt .zip Central Directory header signature."
                }
                val nameLen = littleEndianUInt16(hdr, 28)
                val extraLen = littleEndianUInt16(hdr, 30)
                val commentLen = littleEndianUInt16(hdr, 32)
                val externalAttr = littleEndianInt(hdr, 38)

                val entryRecordBytes = 46L + nameLen.toLong() + extraLen.toLong() + commentLen.toLong()
                require(consumed + entryRecordBytes <= cdSize) {
                    "Truncated .zip Central Directory entry."
                }

                if (nameLen > nameBuffer.size) {
                    var nextCap = nameBuffer.size
                    while (nextCap < nameLen) {
                        nextCap = nextCap shl 1
                    }
                    nameBuffer = ByteArray(nextCap)
                }
                if (nameLen > 0) {
                    raf.readFully(nameBuffer, 0, nameLen)
                }
                val entryName = String(nameBuffer, 0, nameLen, StandardCharsets.UTF_8)

                if (MasterBackupCodec.isUnixSymlinkExternalAttr(externalAttr)) {
                    throw IllegalArgumentException(
                        "Backup archive contains a symbolic link ('$entryName'), which is prohibited."
                    )
                }
                val isDirEntry = entryName.endsWith("/")
                val normalizedForCheck = if (isDirEntry) entryName.dropLast(1) else entryName
                val cleanSubpath = if (normalizedForCheck.isEmpty()) {
                    null
                } else {
                    MasterBackupCodec.sanitizeArchiveSubpath(normalizedForCheck)
                }
                if (cleanSubpath == null) {
                    throw IllegalArgumentException(
                        "Backup archive contains unsafe entry path '$entryName'."
                    )
                }
                if (isDirEntry) {
                    validateAllowedArchiveDirectoryPath(cleanSubpath)
                } else {
                    validateAllowedArchiveEntryPath(cleanSubpath)
                }

                val skipBytes = (extraLen + commentLen).toLong()
                skipFully(raf, skipBytes)
                consumed += entryRecordBytes
            }
            require(consumed == cdSize) {
                "Corrupt .zip Central Directory size mismatch (consumed $consumed of $cdSize bytes)."
            }
        }
    }

    // -------------------------------------------------------------------------
    // DataStores & SharedPreferences Collection / Restoration
    // -------------------------------------------------------------------------

    private fun allAppDataStores(appContext: Context): List<Pair<String, DataStore<Preferences>>> = listOf(
        DATASTORE_SETTINGS to appContext.radarSettingsDataStore,
        DATASTORE_FAVORITES to appContext.favoriteDestinationsDataStore,
        DATASTORE_RECENTS to appContext.recentDestinationsDataStore,
        DATASTORE_TRIPS to appContext.tripHistoryDataStore,
        DATASTORE_ENCOUNTERS to appContext.encounterDataStore,
        DATASTORE_SABRE_HISTORY to appContext.sabreHistoryDataStore,
        DATASTORE_LOCKOUTS to appContext.lockoutDataStore
    )

    private suspend fun collectAllDataStores(
        appContext: Context
    ): Map<String, List<TypedPrefEntry>> {
        val out = LinkedHashMap<String, List<TypedPrefEntry>>(7)
        for ((storeName, store) in allAppDataStores(appContext)) {
            val prefsMap = store.data.first().asMap()
            val rawByStringKey = LinkedHashMap<String, Any?>(prefsMap.size)
            for ((prefKey, prefVal) in prefsMap) {
                rawByStringKey[prefKey.name] = prefVal
            }
            out[storeName] = MasterBackupCodec.toTypedPrefEntries(rawByStringKey)
        }
        return out
    }

    private suspend fun restoreAllDataStores(
        appContext: Context,
        restoredStores: Map<String, List<TypedPrefEntry>>
    ) {
        for ((storeName, store) in allAppDataStores(appContext)) {
            val targetEntries = restoredStores[storeName].orEmpty()
            store.edit { prefs ->
                prefs.clear()
                for (entry in targetEntries) {
                    applyTypedEntryToDataStore(prefs, entry)
                }
            }
        }
    }

    private fun applyTypedEntryToDataStore(
        prefs: MutablePreferences,
        entry: TypedPrefEntry
    ) {
        val value = MasterBackupCodec.toRuntimeValue(entry)
        when (entry.type) {
            MasterBackupCodec.TYPE_BOOLEAN ->
                prefs[booleanPreferencesKey(entry.key)] = value as Boolean
            MasterBackupCodec.TYPE_INT ->
                prefs[intPreferencesKey(entry.key)] = value as Int
            MasterBackupCodec.TYPE_LONG ->
                prefs[longPreferencesKey(entry.key)] = value as Long
            MasterBackupCodec.TYPE_FLOAT ->
                prefs[floatPreferencesKey(entry.key)] = value as Float
            MasterBackupCodec.TYPE_DOUBLE ->
                prefs[doublePreferencesKey(entry.key)] = value as Double
            MasterBackupCodec.TYPE_STRING ->
                prefs[stringPreferencesKey(entry.key)] = value as String
            MasterBackupCodec.TYPE_STRING_SET -> {
                @Suppress("UNCHECKED_CAST")
                prefs[stringSetPreferencesKey(entry.key)] = value as Set<String>
            }
        }
    }

    private fun isExcludedSharedPrefsName(name: String): Boolean {
        return name.equals(EXCLUDED_OSMDROID_PREFS_NAME, ignoreCase = true) ||
            name.lowercase(Locale.US).contains("osmdroid")
    }

    private fun collectAllowedSharedPreferences(
        appContext: Context
    ): Map<String, List<TypedPrefEntry>> {
        val out = LinkedHashMap<String, List<TypedPrefEntry>>()
        for (prefsName in CANONICAL_SHARED_PREFS_NAMES) {
            if (isExcludedSharedPrefsName(prefsName)) continue
            val prefs = appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            out[prefsName] = MasterBackupCodec.toTypedPrefEntries(prefs.all)
        }
        for (aliasName in OPTIONAL_ALIAS_SHARED_PREFS_NAMES) {
            if (isExcludedSharedPrefsName(aliasName)) continue
            val prefs = appContext.getSharedPreferences(aliasName, Context.MODE_PRIVATE)
            val all = prefs.all
            if (all.isNotEmpty()) {
                out[aliasName] = MasterBackupCodec.toTypedPrefEntries(all)
            }
        }
        return out
    }

    private fun restoreAllowedSharedPreferences(
        appContext: Context,
        restoredSharedPrefs: Map<String, List<TypedPrefEntry>>
    ) {
        val namesToApply = LinkedHashSet<String>().apply {
            addAll(CANONICAL_SHARED_PREFS_NAMES)
            for (name in restoredSharedPrefs.keys) {
                if (!isExcludedSharedPrefsName(name) && name in ALLOWED_SHARED_PREFS_RESTORE_NAMES) {
                    add(name)
                }
            }
        }
        for (prefsName in namesToApply) {
            if (isExcludedSharedPrefsName(prefsName)) continue
            val prefs = appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            editor.clear()
            val entries = restoredSharedPrefs[prefsName].orEmpty()
            for (entry in entries) {
                applyTypedEntryToSharedPrefsEditor(editor, entry)
            }
            editor.commit()
        }
    }

    private fun applyTypedEntryToSharedPrefsEditor(
        editor: SharedPreferences.Editor,
        entry: TypedPrefEntry
    ) {
        val value = MasterBackupCodec.toRuntimeValue(entry)
        when (entry.type) {
            MasterBackupCodec.TYPE_BOOLEAN -> editor.putBoolean(entry.key, value as Boolean)
            MasterBackupCodec.TYPE_INT -> editor.putInt(entry.key, value as Int)
            MasterBackupCodec.TYPE_LONG -> editor.putLong(entry.key, value as Long)
            MasterBackupCodec.TYPE_FLOAT -> editor.putFloat(entry.key, value as Float)
            MasterBackupCodec.TYPE_STRING -> editor.putString(entry.key, value as String)
            MasterBackupCodec.TYPE_STRING_SET -> {
                @Suppress("UNCHECKED_CAST")
                editor.putStringSet(entry.key, value as Set<String>)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Room v7 Full Snapshot Collection
    // -------------------------------------------------------------------------

    private suspend fun collectRoomSnapshot(db: RadarAlertDatabase): RoomV7BackupSnapshot {
        return RoomV7BackupSnapshot(
            alertHistory = db.alertHistoryDao().getAllAlerts(),
            autoMuteZones = db.autoMuteZoneDao().getAllZones(),
            rejectedSuggestions = db.rejectedSuggestionDao().getAllRejected(),
            routeBreadcrumbs = db.routeBreadcrumbDao().getAllSegments(),
            trafficCameras = db.trafficCameraDao().getAllCameras(),
            gpsLossMuteZones = db.gpsLossMuteZoneDao().getAllZones(),
            performanceRuns = db.performanceRunDao().getAllRuns(),
            learnedRoadControls = db.learnedRoadControlDao().getAll(),
            importedTrafficCameras = db.importedTrafficCameraDao().getAll()
        )
    }

    // -------------------------------------------------------------------------
    // filesDir Streaming Export & Atomic Replacement
    // -------------------------------------------------------------------------

    private fun collectEligibleFilesDirEntries(filesDir: File): List<Pair<String, File>> {
        if (!filesDir.isDirectory) return emptyList()
        val collected = ArrayList<Pair<String, File>>()

        // 1. Root filesDir/*.json sidecars (skipping *.tmp and radarhud_crash_ring_buffer.json)
        filesDir.listFiles()?.forEach { child ->
            if (child.isFile && !Files.isSymbolicLink(child.toPath())) {
                val name = child.name
                if (name.endsWith(".json", ignoreCase = true) &&
                    !name.endsWith(".tmp", ignoreCase = true) &&
                    !name.equals(CRASH_RING_BUFFER_FILE_NAME, ignoreCase = true) &&
                    MasterBackupCodec.isAllowedFilesDirRelativePath(name)
                ) {
                    collected.add(name to child)
                }
            }
        }

        // 2. filesDir/themes/**
        collectDirectoryTreeFiles(
            baseFilesDir = filesDir,
            subDir = File(filesDir, THEMES_DIR_NAME),
            out = collected
        )

        // 3. filesDir/telemetry_logs/**
        collectDirectoryTreeFiles(
            baseFilesDir = filesDir,
            subDir = File(filesDir, TELEMETRY_LOGS_DIR_NAME),
            out = collected
        )

        // 4. filesDir/camera_logs/osm_camera_sync.log
        val osmCameraLog = File(File(filesDir, CAMERA_LOGS_DIR_NAME), OSM_CAMERA_SYNC_FILE_NAME)
        if (osmCameraLog.isFile && !Files.isSymbolicLink(osmCameraLog.toPath())) {
            collected.add(OSM_CAMERA_SYNC_REL_PATH to osmCameraLog)
        }

        collected.sortBy { it.first }
        return collected
    }

    private fun collectDirectoryTreeFiles(
        baseFilesDir: File,
        subDir: File,
        out: MutableList<Pair<String, File>>
    ) {
        if (!subDir.isDirectory || Files.isSymbolicLink(subDir.toPath())) return
        val basePath = baseFilesDir.toPath()
        subDir.walkTopDown()
            .onEnter { dir -> !Files.isSymbolicLink(dir.toPath()) }
            .forEach { f ->
                if (f.isFile && !Files.isSymbolicLink(f.toPath()) && !f.name.endsWith(".tmp", ignoreCase = true)) {
                    val rel = basePath.relativize(f.toPath()).toString().replace(File.separatorChar, '/')
                    if (MasterBackupCodec.isAllowedFilesDirRelativePath(rel)) {
                        out.add(rel to f)
                    }
                }
            }
    }

    internal fun commitStagedFilesDirContent(
        filesDir: File,
        stagedFilesDirRoot: File
    ): Int {
        if (!filesDir.exists()) {
            filesDir.mkdirs()
        }
        val ioBuffer = ByteArray(STREAM_BUFFER_BYTES)
        var restoredCount = 0

        // Collect all valid staged relative paths
        val stagedByRelPath = LinkedHashMap<String, File>()
        if (stagedFilesDirRoot.isDirectory && !Files.isSymbolicLink(stagedFilesDirRoot.toPath())) {
            val stagedBase = stagedFilesDirRoot.toPath()
            stagedFilesDirRoot.walkTopDown()
                .onEnter { dir -> !Files.isSymbolicLink(dir.toPath()) }
                .forEach { f ->
                    if (f.isFile && !Files.isSymbolicLink(f.toPath())) {
                        val rel = stagedBase.relativize(f.toPath()).toString().replace(File.separatorChar, '/')
                        if (MasterBackupCodec.isAllowedFilesDirRelativePath(rel)) {
                            stagedByRelPath[rel] = f
                        }
                    }
                }
        }

        // 1. Install FIRST: atomically move each fsynced staged file onto filesDir (falling back to atomicCopyFile)
        for ((relPath, stagedFile) in stagedByRelPath) {
            val targetFile = File(filesDir, relPath)
            installStagedFileAtomically(stagedFile, targetFile, ioBuffer)
            restoredCount++
        }

        // 2. Prune SECOND: remove unreferenced root .json sidecars (preserving crash ring buffer),
        // stale themes/ and telemetry_logs/ entries, and unreferenced camera_logs/osm_camera_sync.log
        filesDir.listFiles()?.forEach { existing ->
            val name = existing.name
            if (!name.startsWith(FILES_DIR_RESTORE_STAGE_PREFIX) &&
                existing.isFile &&
                name.endsWith(".json", ignoreCase = true) &&
                !name.equals(CRASH_RING_BUFFER_FILE_NAME, ignoreCase = true) &&
                name !in stagedByRelPath
            ) {
                runCatching { existing.delete() }
            }
        }

        pruneManagedDirectoryNotInSet(
            baseFilesDir = filesDir,
            managedSubDir = File(filesDir, THEMES_DIR_NAME),
            keepRelPaths = stagedByRelPath.keys
        )
        pruneManagedDirectoryNotInSet(
            baseFilesDir = filesDir,
            managedSubDir = File(filesDir, TELEMETRY_LOGS_DIR_NAME),
            keepRelPaths = stagedByRelPath.keys
        )
        if (OSM_CAMERA_SYNC_REL_PATH !in stagedByRelPath) {
            val existingCameraLog = File(File(filesDir, CAMERA_LOGS_DIR_NAME), OSM_CAMERA_SYNC_FILE_NAME)
            if (existingCameraLog.isFile) {
                runCatching { existingCameraLog.delete() }
            }
        }

        return restoredCount
    }

    private fun pruneManagedDirectoryNotInSet(
        baseFilesDir: File,
        managedSubDir: File,
        keepRelPaths: Set<String>
    ) {
        if (!managedSubDir.isDirectory || Files.isSymbolicLink(managedSubDir.toPath())) return
        val basePath = baseFilesDir.toPath()
        managedSubDir.walkBottomUp().forEach { node ->
            if (node == managedSubDir) return@forEach
            if (Files.isSymbolicLink(node.toPath())) {
                runCatching { Files.deleteIfExists(node.toPath()) }
            } else if (node.isFile) {
                val rel = basePath.relativize(node.toPath()).toString().replace(File.separatorChar, '/')
                if (rel !in keepRelPaths) {
                    runCatching { node.delete() }
                }
            } else if (node.isDirectory) {
                runCatching { node.delete() }
            }
        }
    }

    internal fun installStagedFileAtomically(
        stagedFile: File,
        targetFile: File,
        fallbackCopyBuffer: ByteArray
    ) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            if (!parent.mkdirs() && !parent.isDirectory) {
                throw IllegalStateException("Unable to create parent directory for '${targetFile.name}'.")
            }
        }
        try {
            Files.move(
                stagedFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: IOException) {
            atomicCopyFile(stagedFile, targetFile, fallbackCopyBuffer)
        }
    }

    /**
     * Sweeps orphaned `.mb_restore_` entries under [filesDir], unlinking symbolic links without
     * recursion via [Files.deleteIfExists] and deleting matching `.mb_restore_` directories
     * excluding [activeStageDirName] when their age is at least [minAgeMs].
     */
    internal fun sweepOrphanedFilesDirRestoreStages(
        filesDir: File,
        activeStageDirName: String? = null,
        minAgeMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        if (!filesDir.exists() || Files.isSymbolicLink(filesDir.toPath()) || !filesDir.isDirectory) {
            return 0
        }
        val children = filesDir.listFiles() ?: return 0
        val effectiveMinAgeMs = minAgeMs.coerceAtLeast(0L)
        var sweptCount = 0
        for (child in children) {
            val name = child.name
            if (!name.startsWith(FILES_DIR_RESTORE_STAGE_PREFIX)) continue
            if (activeStageDirName != null && name == activeStageDirName) continue
            val path = child.toPath()
            if (Files.isSymbolicLink(path)) {
                if (runCatching { Files.deleteIfExists(path) }.getOrDefault(false)) {
                    sweptCount++
                }
                continue
            }
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue
            if (effectiveMinAgeMs > 0L) {
                val lastModMs = runCatching {
                    Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()
                }.getOrElse { child.lastModified() }
                if (nowMs - lastModMs < effectiveMinAgeMs) {
                    continue
                }
            }
            if (deleteStageEntryNoFollow(child)) {
                sweptCount++
            }
        }
        return sweptCount
    }

    private fun deleteStageEntryNoFollow(entry: File): Boolean {
        val path = entry.toPath()
        if (Files.isSymbolicLink(path)) {
            return runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            val children = entry.listFiles()
            var allChildrenDeleted = true
            if (children != null) {
                for (child in children) {
                    if (!deleteStageEntryNoFollow(child)) {
                        allChildrenDeleted = false
                    }
                }
            }
            val dirDeleted = runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
            return allChildrenDeleted && (dirDeleted || !Files.exists(path, LinkOption.NOFOLLOW_LINKS))
        }
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
        }
        return false
    }

    private fun atomicCopyFile(source: File, target: File, buffer: ByteArray) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileInputStream(source).use { fis ->
                FileOutputStream(tmpFile).use { fos ->
                    while (true) {
                        val read = fis.read(buffer)
                        if (read <= 0) break
                        fos.write(buffer, 0, read)
                    }
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Throwable) {
                try {
                    Files.move(
                        tmpFile.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: Throwable) {
                    if (target.exists()) {
                        target.delete()
                    }
                    if (!tmpFile.renameTo(target)) {
                        throw IllegalStateException("Failed replacing '${target.name}' during restore.")
                    }
                }
            }
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    internal data class SnapshottedDataStoreCounts(
        val vehiclesCount: Int,
        val favoritesCount: Int,
        val savedTripsCount: Int,
        val customThemesCount: Int
    )

    /**
     * Derives `vehicles`, `favorites`, `savedTrips`, and `customThemes` manifest counts directly
     * from the already-snapshotted [dataStoreEntries] map (running [VehicleProfileClassifier.ensureBaseProfiles]
     * on `"radar_hud_settings"` without mutating [RadarAppState] or re-reading DataStore `.first()`).
     */
    internal fun deriveSnapshottedDataStoreCounts(
        dataStoreEntries: Map<String, List<TypedPrefEntry>>,
        activeProfileId: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SnapshottedDataStoreCounts {
        val settingsEntries = dataStoreEntries[DATASTORE_SETTINGS]
        val favoritesEntries = dataStoreEntries[DATASTORE_FAVORITES]
        val tripsEntries = dataStoreEntries[DATASTORE_TRIPS]

        val vehicleProfilesJson = settingsEntries.findStringPref(PREF_KEY_VEHICLE_PROFILES_JSON)
        val forgottenPresetIdsRaw = settingsEntries.findStringPref(PREF_KEY_FORGOTTEN_VEHICLE_PRESET_IDS)
        val garageInitializedFlag = settingsEntries.findBooleanPref(PREF_KEY_GARAGE_INITIALIZED) == true
        val legacyAvatarModelRaw = settingsEntries.findStringPref(PREF_KEY_VEHICLE_AVATAR_MODEL)
        val legacyPaintColorRaw = settingsEntries.findStringPref(PREF_KEY_VEHICLE_PAINT_COLOR)
        val legacyStripeStyleRaw = settingsEntries.findStringPref(PREF_KEY_VEHICLE_STRIPE_STYLE)
        val installedCustomThemesJson = settingsEntries.findStringPref(PREF_KEY_INSTALLED_CUSTOM_THEMES_JSON)
        val favoritesJson = favoritesEntries.findStringPref(PREF_KEY_FAVORITE_DESTINATIONS_JSON)
        val tripsJson = tripsEntries.findStringPref(PREF_KEY_TRIP_HISTORY_JSON)

        val useOrgJson = isOrgJsonFunctional()

        val vehiclesCount = runCatching {
            val legacyModel = VehicleAvatarModel.fromStorageName(legacyAvatarModelRaw)
            val legacyColor = legacyPaintColorRaw?.let { VehiclePaintColor.fromStorageName(it) }
            val legacyStripe = VehicleStripeStyle.normalizeForModel(
                model = legacyModel,
                stripe = VehicleStripeStyle.fromStorageName(legacyStripeStyleRaw)
            )
            val decodedProfiles = if (useOrgJson) {
                VehicleProfileJsonCodec.decode(vehicleProfilesJson)
            } else {
                decodeVehicleProfilesPureJvmFallback(vehicleProfilesJson)
            }
            val forgottenIds = SettingsStore.decodeForgottenPresetIdsPure(forgottenPresetIdsRaw)
            val alreadyInitialized = garageInitializedFlag ||
                !vehicleProfilesJson.isNullOrBlank() ||
                !forgottenPresetIdsRaw.isNullOrBlank()
            VehicleProfileClassifier.ensureBaseProfiles(
                stored = decodedProfiles,
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe,
                forgottenPresetIds = forgottenIds,
                nowMs = nowMs,
                activeProfileId = activeProfileId,
                isGarageInitialized = alreadyInitialized
            ).size
        }.getOrDefault(0)

        val favoritesCount = runCatching {
            if (useOrgJson) {
                FavoriteDestinationsStore.deserialize(favoritesJson).size
            } else {
                countFavoritesPureJvmFallback(favoritesJson)
            }
        }.getOrDefault(0)

        val savedTripsCount = runCatching {
            if (useOrgJson) {
                TripSummaryStore.deserializeTrips(tripsJson).size
            } else {
                countSavedTripsPureJvmFallback(tripsJson)
            }
        }.getOrDefault(0)

        val customThemesCount = runCatching {
            if (useOrgJson) {
                CockpitThemeState(
                    customThemes = CockpitThemePersistenceCodec.decodeCustomThemes(installedCustomThemesJson)
                ).normalized().customThemes.size
            } else {
                countCustomThemesPureJvmFallback(installedCustomThemesJson)
            }
        }.getOrDefault(0)

        return SnapshottedDataStoreCounts(
            vehiclesCount = vehiclesCount,
            favoritesCount = favoritesCount,
            savedTripsCount = savedTripsCount,
            customThemesCount = customThemesCount
        )
    }

    private fun List<TypedPrefEntry>?.findStringPref(key: String): String? {
        if (this == null) return null
        for (i in indices) {
            val entry = this[i]
            if (entry.key == key && entry.type == MasterBackupCodec.TYPE_STRING) {
                return entry.stringValue
            }
        }
        return null
    }

    private fun List<TypedPrefEntry>?.findBooleanPref(key: String): Boolean? {
        if (this == null) return null
        for (i in indices) {
            val entry = this[i]
            if (entry.key == key && entry.type == MasterBackupCodec.TYPE_BOOLEAN) {
                return when (entry.stringValue.trim().lowercase(Locale.US)) {
                    "true" -> true
                    "false" -> false
                    else -> null
                }
            }
        }
        return null
    }

    private fun isOrgJsonFunctional(): Boolean =
        try {
            org.json.JSONArray("[]")
            true
        } catch (_: Throwable) {
            false
        }

    private fun decodeVehicleProfilesPureJvmFallback(rawJson: String?): Map<String, VehicleProfile> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return try {
            val jr = MasterBackupCodec.JsonTokenReader(StringReader(rawJson))
            val out = LinkedHashMap<String, VehicleProfile>()
            var idx = 0
            jr.forEachArrayElement {
                if (jr.peekNextNonWhitespaceChar() != '{') {
                    jr.skipValue()
                } else {
                    var id = ""
                    var displayName = ""
                    var avatarModelRaw: String? = null
                    var paintColorRaw: String? = null
                    var stripeStyleRaw: String? = null
                    var bluetoothAddress: String? = null
                    var bluetoothName: String? = null
                    var carMake: String? = null
                    var carModel: String? = null
                    var isBuiltInPreset = false
                    var isRentalGuest = false
                    var sortOrder: Int? = null
                    var lastConnectedAtMs = 0L
                    jr.forEachObjectField { field ->
                        when (field) {
                            "id" -> id = jr.readNullableString().orEmpty().trim()
                            "displayName" -> displayName = jr.readNullableString().orEmpty().trim()
                            "avatarModel" -> avatarModelRaw = jr.readNullableString()
                            "paintColor" -> paintColorRaw = jr.readNullableString()
                            "stripeStyle", "stripeColor" -> if (stripeStyleRaw.isNullOrBlank()) {
                                stripeStyleRaw = jr.readNullableString()
                            } else {
                                jr.skipValue()
                            }
                            "bluetoothAddress" -> bluetoothAddress = jr.readNullableString()?.trim()?.ifEmpty { null }
                            "bluetoothName" -> bluetoothName = jr.readNullableString()?.trim()?.ifEmpty { null }
                            "carMake" -> carMake = jr.readNullableString()?.trim()?.ifEmpty { null }
                            "carModel" -> carModel = jr.readNullableString()?.trim()?.ifEmpty { null }
                            "isBuiltInPreset" -> isBuiltInPreset = if (jr.tryConsumeNull()) false else jr.readBoolean()
                            "isRentalGuest" -> isRentalGuest = if (jr.tryConsumeNull()) false else jr.readBoolean()
                            "sortOrder" -> sortOrder = jr.readNullableInt()
                            "lastConnectedAtMs" -> lastConnectedAtMs = (jr.readNullableLong() ?: 0L).coerceAtLeast(0L)
                            else -> jr.skipValue()
                        }
                    }
                    if (id.isNotEmpty()) {
                        val model = VehicleAvatarModel.fromStorageName(avatarModelRaw)
                        val paint = paintColorRaw?.let { VehiclePaintColor.fromStorageName(it) }
                            ?: VehiclePaintColor.VELOCITY_BLUE
                        val stripe = VehicleStripeStyle.normalizeForModel(
                            model = model,
                            stripe = VehicleStripeStyle.fromStorageName(stripeStyleRaw)
                        )
                        val resolvedName = displayName.ifEmpty {
                            if (id == VehicleProfile.DEFAULT_STANDALONE_ID) {
                                VehicleProfile.DEFAULT_STANDALONE_LABEL
                            } else {
                                VehicleProfile.defaultDisplayNameForModel(model)
                            }
                        }
                        out[id] = VehicleProfile(
                            id = id,
                            displayName = resolvedName,
                            avatarModel = model,
                            paintColor = paint,
                            stripeStyle = stripe,
                            bluetoothAddress = bluetoothAddress,
                            bluetoothName = bluetoothName,
                            carMake = carMake,
                            carModel = carModel,
                            isBuiltInPreset = isBuiltInPreset,
                            isRentalGuest = isRentalGuest,
                            sortOrder = sortOrder ?: idx,
                            lastConnectedAtMs = lastConnectedAtMs
                        )
                    }
                }
                idx++
            }
            jr.ensureFullyConsumed()
            out
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun countFavoritesPureJvmFallback(rawJson: String?): Int {
        if (rawJson.isNullOrBlank()) return 0
        return try {
            val jr = MasterBackupCodec.JsonTokenReader(StringReader(rawJson))
            var count = 0
            jr.forEachArrayElement {
                if (jr.peekNextNonWhitespaceChar() != '{') {
                    jr.skipValue()
                } else {
                    var destName = ""
                    var label = ""
                    jr.forEachObjectField { field ->
                        when (field) {
                            "destName" -> destName = jr.readNullableString().orEmpty()
                            "label" -> label = jr.readNullableString().orEmpty()
                            else -> jr.skipValue()
                        }
                    }
                    if (destName.ifBlank { label }.isNotBlank()) {
                        count++
                    }
                }
            }
            jr.ensureFullyConsumed()
            count
        } catch (_: Throwable) {
            0
        }
    }

    private fun countSavedTripsPureJvmFallback(rawJson: String?): Int {
        if (rawJson.isNullOrBlank()) return 0
        return try {
            val jr = MasterBackupCodec.JsonTokenReader(StringReader(rawJson))
            val pinnedById = LinkedHashMap<String, Boolean>()
            jr.forEachArrayElement {
                if (jr.peekNextNonWhitespaceChar() != '{') {
                    jr.skipValue()
                } else {
                    var id = ""
                    var isPinned = false
                    jr.forEachObjectField { field ->
                        when (field) {
                            "id" -> id = jr.readNullableString().orEmpty()
                            "isPinned" -> isPinned = if (jr.tryConsumeNull()) false else jr.readBoolean()
                            else -> jr.skipValue()
                        }
                    }
                    if (id.isNotBlank() && !pinnedById.containsKey(id)) {
                        pinnedById[id] = isPinned
                    }
                }
            }
            jr.ensureFullyConsumed()
            val pinnedCount = pinnedById.values.count { it }
            val unpinnedCount = pinnedById.size - pinnedCount
            val remainingUnpinnedCapacity = (TripSummaryStore.MAX_SAVED_TRIPS - pinnedCount).coerceAtLeast(0)
            pinnedCount + minOf(unpinnedCount, remainingUnpinnedCapacity)
        } catch (_: Throwable) {
            0
        }
    }

    private fun countCustomThemesPureJvmFallback(rawJson: String?): Int {
        if (rawJson.isNullOrBlank()) return 0
        return try {
            val jr = MasterBackupCodec.JsonTokenReader(StringReader(rawJson))
            val validIds = LinkedHashSet<String>()
            jr.forEachArrayElement {
                if (jr.peekNextNonWhitespaceChar() != '{') {
                    jr.skipValue()
                } else {
                    var id = ""
                    var schemaVersion = CockpitThemeSpec.CURRENT_SCHEMA_VERSION
                    jr.forEachObjectField { field ->
                        when (field) {
                            "id" -> id = jr.readNullableString().orEmpty().trim()
                            "schemaVersion" -> schemaVersion = jr.readNullableInt()
                                ?: CockpitThemeSpec.CURRENT_SCHEMA_VERSION
                            else -> jr.skipValue()
                        }
                    }
                    if (schemaVersion == CockpitThemeSpec.CURRENT_SCHEMA_VERSION &&
                        CockpitThemeSpec.isValidCustomThemeId(id)
                    ) {
                        validIds.add(id)
                    }
                }
            }
            jr.ensureFullyConsumed()
            minOf(validIds.size, CockpitThemeSpec.MAX_CUSTOM_THEMES)
        } catch (_: Throwable) {
            0
        }
    }

    private suspend fun rehydrateOsmRoadControlsInMemory(
        appContext: Context,
        restoredOsmNodes: List<ExternalRoadControlNode>
    ) {
        RadarAppState.updateCachedOsmRoadControls(
            restoredOsmNodes.map { it.toCachedOsmRoadControl() }
        )
        var lightCount = 0
        var stopCount = 0
        for (node in restoredOsmNodes) {
            when (node.controlType) {
                RoadControlType.TRAFFIC_LIGHT -> lightCount++
                RoadControlType.STOP_SIGN -> stopCount++
            }
        }
        val persistedLastSyncMs = runCatching {
            appContext.radarSettingsDataStore.data.first()[longPreferencesKey("road_control_last_sync_ms")] ?: 0L
        }.getOrDefault(0L)
        SettingsStore.updateRoadControlCacheSyncState { current ->
            if (current.isSyncing) {
                current
            } else {
                current.copy(
                    cachedTrafficLightCount = lightCount,
                    cachedStopSignCount = stopCount,
                    lastSyncEpochMs = persistedLastSyncMs.coerceAtLeast(0L)
                )
            }
        }
    }

    private fun countConfiguredVaultKeys(): Int {
        val snap = ApiKeyVault.state.value
        return (if (snap.hasInAppGeminiKey) 1 else 0) +
            (if (snap.hasInAppTomTomKey) 1 else 0) +
            (if (snap.hasInAppOverpassKey) 1 else 0) +
            snap.customKeys.size
    }

    private fun resolveAppContext(context: Context): Context =
        runCatching { context.applicationContext }.getOrNull() ?: context

    private fun resolveApplicationId(appContext: Context): String =
        runCatching { appContext.packageName }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: BuildConfig.APPLICATION_ID

    private fun resolveDatabase(appContext: Context): RadarAlertDatabase =
        databaseOverrideForTest ?: RadarAlertDatabase.getInstance(appContext)

    private inline fun writeTextZipEntry(
        zos: ZipOutputStream,
        entryName: String,
        writeBlock: (java.io.Writer) -> Unit
    ) {
        zos.putNextEntry(ZipEntry(entryName))
        BufferedWriter(
            OutputStreamWriter(NonClosingOutputStream(zos), StandardCharsets.UTF_8),
            STREAM_BUFFER_BYTES
        ).use { writer ->
            writeBlock(writer)
            writer.flush()
        }
        zos.closeEntry()
    }

    private class NonClosingOutputStream(delegate: OutputStream) : FilterOutputStream(delegate) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
        }

        override fun close() {
            out.flush()
        }
    }

    private fun readLittleEndianInt(raf: RandomAccessFile): Int {
        val b0 = raf.read()
        val b1 = raf.read()
        val b2 = raf.read()
        val b3 = raf.read()
        if ((b0 or b1 or b2 or b3) < 0) throw EOFException("Unexpected EOF in zip header.")
        return (b0 and 0xFF) or
            ((b1 and 0xFF) shl 8) or
            ((b2 and 0xFF) shl 16) or
            ((b3 and 0xFF) shl 24)
    }

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun littleEndianUInt16(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun littleEndianUInt32(bytes: ByteArray, offset: Int): Long {
        return littleEndianInt(bytes, offset).toLong() and 0xFFFF_FFFFL
    }

    private fun skipFully(raf: RandomAccessFile, count: Long) {
        if (count <= 0L) return
        val target = raf.filePointer + count
        require(target <= raf.length()) { "Truncated .zip Central Directory entry." }
        raf.seek(target)
    }
}
