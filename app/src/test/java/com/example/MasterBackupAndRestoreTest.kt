package com.example

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.auto.CarHardwareSnoopLogger
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.GpsLossMuteZoneEntity
import com.example.db.ImportedTrafficCameraEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.PerformanceRunEntity
import com.example.db.RadarAlertDatabase
import com.example.db.RejectedSuggestionEntity
import com.example.db.RouteBreadcrumbEntity
import com.example.db.TrafficCameraEntity
import com.example.heatmap.encounterDataStore
import com.example.heatmap.sabreHistoryDataStore
import com.example.lockout.lockoutDataStore
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsMasterBackupCard
import com.example.service.ApiKeyVault
import com.example.service.MasterBackupCodec
import com.example.service.MasterBackupManager
import com.example.service.MasterBackupManifest
import com.example.service.MasterBackupSummary
import com.example.state.AppThemeMode
import com.example.state.favoriteDestinationsDataStore
import com.example.state.radarSettingsDataStore
import com.example.state.recentDestinationsDataStore
import com.example.trip.tripHistoryDataStore
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.DetectorAdapterPrefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MasterBackupAndRestoreTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var testDb: RadarAlertDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        testDb = Room.inMemoryDatabaseBuilder(app, RadarAlertDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        MasterBackupManager.databaseOverrideForTest = testDb
        ApiKeyVault.ensureInitialized(app)
        ApiKeyVault.clearGeminiApiKey()
        ApiKeyVault.clearTomTomApiKey()
        ApiKeyVault.setOverpassApiKey(null)
        ApiKeyVault.customKeys().toList().forEach { ApiKeyVault.removeCustomKey(it.id) }
    }

    @After
    fun tearDown() {
        MasterBackupManager.databaseOverrideForTest = null
        if (::testDb.isInitialized) {
            testDb.close()
        }
        ApiKeyVault.clearGeminiApiKey()
        ApiKeyVault.clearTomTomApiKey()
        ApiKeyVault.setOverpassApiKey(null)
        ApiKeyVault.customKeys().toList().forEach { ApiKeyVault.removeCustomKey(it.id) }
    }

    @Test
    fun codec_pathTraversalSymlinkAndFilesDirAllowlist_enforcesZeroTrustSecurity() {
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath(""))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("   "))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("/manifest.json"))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("manifest.json/"))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("../manifest.json"))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("files_dir/../../shared_prefs/evil.xml"))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("files_dir\\themes\\pack.json"))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("C:manifest.json"))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("files_dir/./theme.json"))
        assertNull(MasterBackupCodec.sanitizeArchiveSubpath("files_dir/bad\u0000name.json"))

        assertEquals("manifest.json", MasterBackupCodec.sanitizeArchiveSubpath("manifest.json"))
        assertEquals(
            "files_dir/themes/neon/theme.json",
            MasterBackupCodec.sanitizeArchiveSubpath("files_dir/themes/neon/theme.json")
        )

        // UNIX S_IFLNK (0xA000) in upper 16 bits of externalFileAttributes must be flagged
        val symlinkAttr = (0xA1FF) shl 16
        val regularFileAttr = (0x81A4) shl 16
        assertTrue(MasterBackupCodec.isUnixSymlinkExternalAttr(symlinkAttr))
        assertFalse(MasterBackupCodec.isUnixSymlinkExternalAttr(regularFileAttr))

        // files_dir relative path allowlist
        assertTrue(MasterBackupCodec.isAllowedFilesDirRelativePath("osm_road_controls_cache.json"))
        assertTrue(MasterBackupCodec.isAllowedFilesDirRelativePath("ignored_stop_signs.json"))
        assertTrue(MasterBackupCodec.isAllowedFilesDirRelativePath("themes/custom_1/theme.json"))
        assertTrue(MasterBackupCodec.isAllowedFilesDirRelativePath("telemetry_logs/segment_001.jsonl"))
        assertTrue(MasterBackupCodec.isAllowedFilesDirRelativePath("camera_logs/osm_camera_sync.log"))

        assertFalse(MasterBackupCodec.isAllowedFilesDirRelativePath("osm_road_controls_cache.json.tmp"))
        assertFalse(MasterBackupCodec.isAllowedFilesDirRelativePath("radarhud_crash_ring_buffer.json"))
        assertFalse(MasterBackupCodec.isAllowedFilesDirRelativePath("vault/encrypted_keys.json"))
        assertFalse(MasterBackupCodec.isAllowedFilesDirRelativePath("datastore/radar_hud_settings.preferences_pb"))
        assertFalse(MasterBackupCodec.isAllowedFilesDirRelativePath("camera_logs/other.log"))
        assertFalse(MasterBackupCodec.isAllowedFilesDirRelativePath("arbitrary_binary.bin"))
    }

    @Test
    fun codec_typedPrefsFloatDoubleCrossPackageManifestAndProtectedRadarLockouts() {
        val floatSamples = listOf(0.0f, -0.0f, Float.MIN_VALUE, Float.MAX_VALUE, 1.15f, Float.NaN)
        for (sample in floatSamples) {
            val entry = MasterBackupCodec.toTypedPrefEntry("f_key", sample)
            assertNotNull(entry)
            val json = MasterBackupCodec.encodeNamedStoreMap(mapOf("test_store" to listOf(entry!!)))
            val decoded = MasterBackupCodec.decodeNamedStoreMap(json).getValue("test_store").single()
            val runtimeVal = MasterBackupCodec.toRuntimeValue(decoded) as Float
            assertEquals(sample.toBits(), runtimeVal.toBits())
        }

        val doubleSamples = listOf(0.0, -0.0, Double.MIN_VALUE, Double.MAX_VALUE, 41.033987654321, Double.NaN)
        for (sample in doubleSamples) {
            val entry = MasterBackupCodec.toTypedPrefEntry("d_key", sample)
            assertNotNull(entry)
            val json = MasterBackupCodec.encodeNamedStoreMap(mapOf("test_store" to listOf(entry!!)))
            val decoded = MasterBackupCodec.decodeNamedStoreMap(json).getValue("test_store").single()
            val runtimeVal = MasterBackupCodec.toRuntimeValue(decoded) as Double
            assertEquals(sample.toBits(), runtimeVal.toBits())
        }

        // Cross-package manifest acceptance (e.g., v8k2m -> v8k2n)
        val crossManifest = MasterBackupManifest(
            exportedAtMs = 1_750_000_000_000L,
            sourceApplicationId = "com.aistudio.radarhud.v8k2m",
            versionCode = 113,
            versionName = "1.13",
            includesApiKeys = true,
            countsSummary = mapOf(MasterBackupCodec.COUNT_VEHICLES to 3)
        )
        val validated = MasterBackupCodec.validateManifestForRestore(
            manifest = crossManifest,
            targetApplicationId = "com.aistudio.radarhud.v8k2n"
        )
        val summary = MasterBackupSummary(
            manifest = validated,
            targetApplicationId = "com.aistudio.radarhud.v8k2n"
        )
        assertTrue(summary.crossPackageRestore)
        assertEquals(3, summary.vehiclesCount)

        // Protected KA / LASER / POP RADAR lockouts must be stripped on restore while K, X, MRCD, & SABRE remain
        val zones = listOf(
            AutoMuteZoneEntity(id = "z_k", source = AlertSource.RADAR.name, lat = 41.0, lng = -73.7, radarBand = "K"),
            AutoMuteZoneEntity(id = "z_mrcd", source = AlertSource.RADAR.name, lat = 41.1, lng = -73.7, radarBand = "MRCD"),
            AutoMuteZoneEntity(id = "z_ka", source = AlertSource.RADAR.name, lat = 41.2, lng = -73.7, radarBand = "KA"),
            AutoMuteZoneEntity(id = "z_laser", source = AlertSource.RADAR.name, lat = 41.3, lng = -73.7, radarBand = "LASER"),
            AutoMuteZoneEntity(id = "z_pop", source = AlertSource.RADAR.name, lat = 41.4, lng = -73.7, radarBand = "POP"),
            AutoMuteZoneEntity(id = "z_sabre", source = AlertSource.SABRE.name, lat = 41.5, lng = -73.7, sabreType = "POLICE")
        )
        val sanitized = MasterBackupCodec.sanitizeAutoMuteZonesForRestore(zones)
        assertEquals(listOf("z_k", "z_mrcd", "z_sabre"), sanitized.map { it.id })
    }

    @Test
    fun manager_fullEndToEndRoundTrip_all9RoomTablesChunkingDataStoresSharedPrefsFilesDirAndApiKeys() = runBlocking {
        // 1. Seed all 9 Room v7 tables (including 525 alert_history rows to exercise >500 chunked inserts)
        val seededAlerts = (1..525).map { idx ->
            AlertHistoryEntity(
                id = "alert_$idx",
                source = AlertSource.RADAR.name,
                lat = 41.0 + idx * 0.0001,
                lng = -73.7 - idx * 0.0001,
                occurredAtMs = 1_750_000_000_000L + idx,
                startedAtMs = 1_750_000_000_000L,
                endedAtMs = 1_750_000_000_000L + idx,
                radarBand = if (idx % 2 == 0) "KA" else "K",
                frequencyGhz = 34.700,
                peakBars = 6,
                roadName = "I-684 N"
            )
        }
        testDb.alertHistoryDao().upsertAlerts(seededAlerts)

        testDb.autoMuteZoneDao().upsertZones(
            listOf(
                AutoMuteZoneEntity(
                    id = "zone_k_1",
                    source = AlertSource.RADAR.name,
                    lat = 41.05,
                    lng = -73.75,
                    radarBand = "K",
                    frequencyGhz = 24.150,
                    origin = AutoMuteOrigin.LIVE_LOCKOUT.name,
                    roadName = "Main St"
                ),
                AutoMuteZoneEntity(
                    id = "zone_illegal_ka",
                    source = AlertSource.RADAR.name,
                    lat = 41.06,
                    lng = -73.76,
                    radarBand = "KA"
                )
            )
        )

        testDb.rejectedSuggestionDao().upsertRejectedBatch(
            listOf(
                RejectedSuggestionEntity(
                    fingerprintKey = "fp_k_24120",
                    lat = 41.07,
                    lng = -73.77,
                    radarBand = "K",
                    frequencyGhz = 24.120,
                    roadName = "Market St"
                )
            )
        )

        val nowMs = System.currentTimeMillis()
        testDb.routeBreadcrumbDao().insertSegments(
            listOf(
                RouteBreadcrumbEntity(
                    startLat = 41.01,
                    startLng = -73.71,
                    endLat = 41.02,
                    endLng = -73.72,
                    corridorKey = "c1>c2|h1",
                    recordedAtMs = nowMs - 60_000L,
                    tripSessionId = "trip_1"
                )
            )
        )

        testDb.trafficCameraDao().upsertCameras(
            listOf(
                TrafficCameraEntity(
                    id = "cam_osm_1",
                    cameraType = "SPEED_CAMERA",
                    lat = 41.08,
                    lng = -73.78,
                    speedLimitMph = 45,
                    roadName = "Route 22"
                )
            )
        )

        testDb.gpsLossMuteZoneDao().upsertZones(
            listOf(
                GpsLossMuteZoneEntity(
                    id = "garage_1",
                    label = "Underground Deck",
                    entryLat = 41.09,
                    entryLng = -73.79,
                    radiusMeters = 120.0
                )
            )
        )

        testDb.performanceRunDao().insertRuns(
            listOf(
                PerformanceRunEntity(
                    id = "run_0_60",
                    metricType = "ZERO_TO_SIXTY_MPH",
                    value = 3.65,
                    startSpeedMph = 0.0,
                    endSpeedMph = 60.0,
                    peakSpeedMph = 62.4,
                    recordedAtMs = nowMs - 30_000L,
                    tripSessionId = "trip_1",
                    vehicleId = "mach_e_gt",
                    vehicleName = "Mach-E GT"
                )
            )
        )

        testDb.learnedRoadControlDao().upsertAll(
            listOf(
                LearnedRoadControlEntity(
                    id = "rc_stop_1",
                    controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
                    latitude = 41.10,
                    longitude = -73.80,
                    roadName = "Oak Ave",
                    stopCount = 4,
                    status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                    userLocked = true
                )
            )
        )

        testDb.importedTrafficCameraDao().insertAll(
            listOf(
                ImportedTrafficCameraEntity(
                    id = "imp_cam_1",
                    cameraType = ImportedTrafficCameraEntity.TYPE_RED_LIGHT,
                    latitude = 41.11,
                    longitude = -73.81,
                    roadName = "Broadway"
                )
            )
        )

        // 2. Seed DataStores and SharedPreferences (including osmdroid_prefs exclusion check)
        val customSettingKey = stringPreferencesKey("backup_test_marker")
        val customFloatKey = floatPreferencesKey("top_hud_font_scale")
        app.radarSettingsDataStore.edit { prefs ->
            prefs[customSettingKey] = "expected_settings_marker"
            prefs[customFloatKey] = 1.30f
        }
        app.favoriteDestinationsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("fav_marker")] = "home_slot"
        }
        app.recentDestinationsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("recent_marker")] = "airport_slot"
        }
        app.tripHistoryDataStore.edit { prefs ->
            prefs[intPreferencesKey("trip_count_marker")] = 7
        }
        app.encounterDataStore.edit { prefs ->
            prefs[booleanPreferencesKey("encounter_migrated")] = true
        }
        app.sabreHistoryDataStore.edit { prefs ->
            prefs[stringPreferencesKey("sabre_marker")] = "sabre_ok"
        }
        app.lockoutDataStore.edit { prefs ->
            prefs[stringPreferencesKey("lockout_marker")] = "lockout_ok"
        }

        app.getSharedPreferences(DetectorAdapterPrefs.PREFS_FILE_NAME, Context.MODE_PRIVATE)
            .edit().putString("last_mac", "AA:BB:CC:DD:EE:FF").commit()
        app.getSharedPreferences(CarHardwareSnoopLogger.SNOOP_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean("snoop_user_enabled", true).commit()
        app.getSharedPreferences("radarhud_room_migration", Context.MODE_PRIVATE)
            .edit().putBoolean("migrated_v7", true).commit()
        app.getSharedPreferences("osmdroid_prefs", Context.MODE_PRIVATE)
            .edit().putString("osmdroid.basePath", "/old/package/cache").commit()

        // 3. Seed filesDir sidecars, themes, telemetry_logs, camera_logs, and crash ring buffer
        val filesDir = app.filesDir
        filesDir.mkdirs()
        File(filesDir, "ignored_stop_signs.json").writeText("[\"stop_99\"]", StandardCharsets.UTF_8)
        File(filesDir, "radarhud_crash_ring_buffer.json").writeText("{\"crashes\":[]}", StandardCharsets.UTF_8)
        val themeFile = File(filesDir, "themes/night_runner/theme.json").apply {
            parentFile?.mkdirs()
            writeText("{\"id\":\"night_runner\",\"name\":\"Night Runner\"}", StandardCharsets.UTF_8)
        }
        val telemetryFile = File(filesDir, "telemetry_logs/seg_01.jsonl").apply {
            parentFile?.mkdirs()
            writeText("{\"gLat\":0.42}\n", StandardCharsets.UTF_8)
        }
        val cameraLogFile = File(filesDir, "camera_logs/osm_camera_sync.log").apply {
            parentFile?.mkdirs()
            writeText("2026-12-25 SYNC OK\n", StandardCharsets.UTF_8)
        }

        // 4. Seed ApiKeyVault
        ApiKeyVault.setTomTomApiKey("tt_live_secret_key_123456")
        ApiKeyVault.addCustomKey("My Overpass Mirror", "custom_mirror_token_9876")

        // Verify export with includeApiKeys = false omits vault_migration.json
        val noKeyOut = ByteArrayOutputStream()
        val noKeyExport = MasterBackupManager.exportMasterBackup(
            context = app,
            outputStream = noKeyOut,
            includeApiKeys = false
        )
        assertTrue(noKeyExport.isSuccess)
        assertFalse(readZipEntryNames(noKeyOut.toByteArray()).contains(MasterBackupCodec.ENTRY_VAULT_MIGRATION))
        assertFalse(
            String(noKeyOut.toByteArray(), StandardCharsets.ISO_8859_1).contains("osmdroid_prefs")
        )

        // Export full backup with includeApiKeys = true
        val fullOut = ByteArrayOutputStream()
        val exportSummary = MasterBackupManager.exportMasterBackup(
            context = app,
            outputStream = fullOut,
            includeApiKeys = true
        ).getOrThrow()
        assertEquals(525, exportSummary.alertHistoryCount)
        assertEquals(2, exportSummary.apiKeysTransferredCount)
        val exportedBytes = fullOut.toByteArray()
        assertTrue(readZipEntryNames(exportedBytes).contains(MasterBackupCodec.ENTRY_VAULT_MIGRATION))

        // Rewrite manifest sourceApplicationId inside zip to verify cross-package restore end-to-end
        val crossPkgZipBytes = rewriteManifestSourcePackageInZip(
            zipBytes = exportedBytes,
            newSourceAppId = "com.aistudio.radarhud.previousbuild"
        )

        // 5. Wipe live state & plant stale files + distinct target osmdroid_prefs
        testDb.alertHistoryDao().deleteAll()
        testDb.autoMuteZoneDao().deleteAll()
        testDb.rejectedSuggestionDao().deleteAll()
        testDb.routeBreadcrumbDao().deleteAll()
        testDb.trafficCameraDao().deleteAll()
        testDb.gpsLossMuteZoneDao().deleteAll()
        testDb.performanceRunDao().deleteAll()
        testDb.learnedRoadControlDao().deleteAll()
        testDb.importedTrafficCameraDao().deleteAll()

        app.radarSettingsDataStore.edit { it.clear() }
        app.favoriteDestinationsDataStore.edit { it.clear() }
        app.recentDestinationsDataStore.edit { it.clear() }
        app.tripHistoryDataStore.edit { it.clear() }
        app.encounterDataStore.edit { it.clear() }
        app.sabreHistoryDataStore.edit { it.clear() }
        app.lockoutDataStore.edit { it.clear() }

        app.getSharedPreferences(DetectorAdapterPrefs.PREFS_FILE_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("osmdroid_prefs", Context.MODE_PRIVATE)
            .edit().putString("osmdroid.basePath", "/new/package/keep_me").commit()

        ApiKeyVault.clearTomTomApiKey()
        ApiKeyVault.customKeys().toList().forEach { ApiKeyVault.removeCustomKey(it.id) }
        assertNull(ApiKeyVault.inAppTomTomApiKey())

        themeFile.delete()
        telemetryFile.delete()
        cameraLogFile.delete()
        File(filesDir, "ignored_stop_signs.json").delete()
        val staleSidecar = File(filesDir, "stale_unwanted_sidecar.json").apply {
            writeText("{\"stale\":true}", StandardCharsets.UTF_8)
        }
        val staleTheme = File(filesDir, "themes/obsolete_pack/old.json").apply {
            parentFile?.mkdirs()
            writeText("{}", StandardCharsets.UTF_8)
        }
        File(filesDir, "radarhud_crash_ring_buffer.json")
            .writeText("{\"crashes\":[\"preserve_local_ring\"]}", StandardCharsets.UTF_8)

        // 6. Restore from cross-package Master Backup .zip
        val restoreSummary = MasterBackupManager.restoreMasterBackup(
            context = app,
            inputStream = ByteArrayInputStream(crossPkgZipBytes),
            restoreApiKeysIfPresent = true
        ).getOrThrow()

        assertTrue(restoreSummary.crossPackageRestore)
        assertEquals("com.aistudio.radarhud.previousbuild", restoreSummary.manifest.sourceApplicationId)
        assertEquals(2, restoreSummary.apiKeysTransferredCount)

        // Verify all 9 Room tables restored (and illegal KA auto-mute lockout filtered out!)
        assertEquals(525, testDb.alertHistoryDao().getAllAlerts().size)
        val restoredZones = testDb.autoMuteZoneDao().getAllZones()
        assertEquals(listOf("zone_k_1"), restoredZones.map { it.id })
        assertEquals(1, testDb.rejectedSuggestionDao().getAllRejected().size)
        assertEquals(1, testDb.routeBreadcrumbDao().getAllSegments().size)
        assertEquals(1, testDb.trafficCameraDao().getAllCameras().size)
        assertEquals(1, testDb.gpsLossMuteZoneDao().getAllZones().size)
        assertEquals(1, testDb.performanceRunDao().getAllRuns().size)
        assertEquals(1, testDb.learnedRoadControlDao().getAll().size)
        assertEquals(1, testDb.importedTrafficCameraDao().getAll().size)

        // Verify all 7 DataStores restored
        assertEquals(
            "expected_settings_marker",
            app.radarSettingsDataStore.data.first()[customSettingKey]
        )
        assertEquals(
            1.30f.toBits(),
            app.radarSettingsDataStore.data.first()[customFloatKey]?.toBits()
        )
        assertEquals("home_slot", app.favoriteDestinationsDataStore.data.first()[stringPreferencesKey("fav_marker")])
        assertEquals("airport_slot", app.recentDestinationsDataStore.data.first()[stringPreferencesKey("recent_marker")])
        assertEquals(7, app.tripHistoryDataStore.data.first()[intPreferencesKey("trip_count_marker")])
        assertEquals(true, app.encounterDataStore.data.first()[booleanPreferencesKey("encounter_migrated")])
        assertEquals("sabre_ok", app.sabreHistoryDataStore.data.first()[stringPreferencesKey("sabre_marker")])
        assertEquals("lockout_ok", app.lockoutDataStore.data.first()[stringPreferencesKey("lockout_marker")])

        // Verify SharedPreferences restored AND osmdroid_prefs excluded
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            app.getSharedPreferences(DetectorAdapterPrefs.PREFS_FILE_NAME, Context.MODE_PRIVATE)
                .getString("last_mac", null)
        )
        assertEquals(
            "/new/package/keep_me",
            app.getSharedPreferences("osmdroid_prefs", Context.MODE_PRIVATE)
                .getString("osmdroid.basePath", null)
        )

        // Verify ApiKeyVault restored
        assertEquals("tt_live_secret_key_123456", ApiKeyVault.inAppTomTomApiKey())
        assertEquals(1, ApiKeyVault.customKeys().size)
        assertEquals("My Overpass Mirror", ApiKeyVault.customKeys().single().name)

        // Verify filesDir sidecars, themes, telemetry, camera log, stale pruning, & crash ring preservation
        assertEquals("[\"stop_99\"]", File(filesDir, "ignored_stop_signs.json").readText(StandardCharsets.UTF_8))
        assertTrue(themeFile.isFile)
        assertTrue(telemetryFile.isFile)
        assertTrue(cameraLogFile.isFile)
        assertFalse(staleSidecar.exists())
        assertFalse(staleTheme.exists())
        assertEquals(
            "{\"crashes\":[\"preserve_local_ring\"]}",
            File(filesDir, "radarhud_crash_ring_buffer.json").readText(StandardCharsets.UTF_8)
        )

        // Verify staging directory under cacheDir was cleaned up
        val stageRoot = File(app.cacheDir, "master_restore_stage")
        assertTrue(!stageRoot.exists() || stageRoot.listFiles().isNullOrEmpty())
    }

    @Test
    fun manager_failClosedAtomicity_rejectsCorruptZipSlipAndSymlinkWithoutMutatingLiveState() = runBlocking {
        // Seed live sentinel state in Room, DataStore, and filesDir
        testDb.trafficCameraDao().upsertCameras(
            listOf(
                TrafficCameraEntity(
                    id = "sentinel_cam",
                    cameraType = "SPEED_CAMERA",
                    lat = 40.75,
                    lng = -73.98,
                    roadName = "Sentinel Ave"
                )
            )
        )
        val sentinelKey = stringPreferencesKey("sentinel_pref")
        app.radarSettingsDataStore.edit { it[sentinelKey] = "untouched" }
        val sentinelSidecar = File(app.filesDir, "sentinel_sidecar.json").apply {
            parentFile?.mkdirs()
            writeText("{\"sentinel\":1}", StandardCharsets.UTF_8)
        }

        // Case A: Truncated / corrupt non-zip payload
        val corruptRes = MasterBackupManager.restoreMasterBackup(
            context = app,
            inputStream = ByteArrayInputStream("not_a_valid_zip_archive_payload_at_all".toByteArray())
        )
        assertTrue(corruptRes.isFailure)

        // Case B: Zip-Slip traversal entry (`../escaped.json`)
        val zipSlipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("../escaped.json"))
                zos.write("{}".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()
        val zipSlipRes = MasterBackupManager.restoreMasterBackup(
            context = app,
            inputStream = ByteArrayInputStream(zipSlipBytes)
        )
        assertTrue(zipSlipRes.isFailure)

        // Case C: Crafted Central Directory UNIX Symlink externalFileAttributes (0xA1FF0000)
        val normalZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry(MasterBackupCodec.ENTRY_MANIFEST))
                zos.write("{}".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()
        val symlinkZip = injectSymlinkModeIntoFirstCentralDirEntry(normalZip)
        val symlinkRes = MasterBackupManager.restoreMasterBackup(
            context = app,
            inputStream = ByteArrayInputStream(symlinkZip)
        )
        assertTrue(symlinkRes.isFailure)

        // Confirm live Room, DataStore, and filesDir sentinel data were NOT touched
        assertEquals(listOf("sentinel_cam"), testDb.trafficCameraDao().getAllCameras().map { it.id })
        assertEquals("untouched", app.radarSettingsDataStore.data.first()[sentinelKey])
        assertEquals("{\"sentinel\":1}", sentinelSidecar.readText(StandardCharsets.UTF_8))
        val stageRoot = File(app.cacheDir, "master_restore_stage")
        assertTrue(!stageRoot.exists() || stageRoot.listFiles().isNullOrEmpty())
    }

    @Test
    fun ui_settingsMasterBackupCard_enforcesMotionLockAndDisplaysRestoreConfirmationDialog() {
        val viewModel = RadarHudViewModel(app)
        var passengerPromptCalls = 0
        var exportLaunchedName: String? = null
        var restorePickerLaunched = 0
        var motionLocked by mutableStateOf(true)

        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                SettingsMasterBackupCard(
                    viewModel = viewModel,
                    isMotionLocked = motionLocked,
                    onRequirePassengerConfirm = { passengerPromptCalls++ },
                    onLaunchExportOverride = { exportLaunchedName = it },
                    onLaunchRestoreOverride = { restorePickerLaunched++ }
                )
            }
        }

        // While motion-locked (> 5 mph without passenger override), actions must request passenger confirm
        composeRule.onNodeWithTag("master_backup_export_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("master_backup_restore_button").assertIsDisplayed().performClick()
        assertEquals(2, passengerPromptCalls)
        assertNull(exportLaunchedName)
        assertEquals(0, restorePickerLaunched)

        // Unlock (parked or passenger override confirmed)
        composeRule.runOnIdle {
            motionLocked = false
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("master_backup_export_button").performClick()
        assertNotNull(exportLaunchedName)
        assertTrue(exportLaunchedName!!.startsWith("RadarHUD_MasterBackup_"))
        assertTrue(exportLaunchedName!!.endsWith(".zip"))

        composeRule.onNodeWithTag("master_backup_restore_button").performClick()
        composeRule.onNodeWithTag("master_backup_confirm_restore_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("master_backup_confirm_restore_button").performClick()
        assertEquals(1, restorePickerLaunched)
    }

    private fun readZipEntryNames(zipBytes: ByteArray): Set<String> {
        val names = LinkedHashSet<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                names.add(entry.name)
                zis.closeEntry()
            }
        }
        return names
    }

    private fun rewriteManifestSourcePackageInZip(
        zipBytes: ByteArray,
        newSourceAppId: String
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            ZipOutputStream(out).use { zos ->
                val buf = ByteArray(4096)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    zos.putNextEntry(ZipEntry(entry.name))
                    if (entry.name == MasterBackupCodec.ENTRY_MANIFEST) {
                        val rawManifest = zis.readBytes().toString(StandardCharsets.UTF_8)
                        val parsed = MasterBackupCodec.readManifest(StringReader(rawManifest))
                        val sw = StringWriter()
                        MasterBackupCodec.writeManifest(
                            sw,
                            parsed.copy(sourceApplicationId = newSourceAppId)
                        )
                        zos.write(sw.toString().toByteArray(StandardCharsets.UTF_8))
                    } else {
                        while (true) {
                            val r = zis.read(buf)
                            if (r <= 0) break
                            zos.write(buf, 0, r)
                        }
                    }
                    zos.closeEntry()
                    zis.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }

    private fun injectSymlinkModeIntoFirstCentralDirEntry(zipBytes: ByteArray): ByteArray {
        val copy = zipBytes.copyOf()
        for (i in 0..(copy.size - 46)) {
            val sig = (copy[i].toInt() and 0xFF) or
                ((copy[i + 1].toInt() and 0xFF) shl 8) or
                ((copy[i + 2].toInt() and 0xFF) shl 16) or
                ((copy[i + 3].toInt() and 0xFF) shl 24)
            if (sig == 0x02014B50) {
                // externalFileAttributes at offset +38..+41 (little-endian); upper 16 bits = 0xA1FF (S_IFLNK)
                copy[i + 40] = 0xFF.toByte()
                copy[i + 41] = 0xA1.toByte()
                return copy
            }
        }
        throw IllegalStateException("Central Directory signature not found in test zip.")
    }
}
